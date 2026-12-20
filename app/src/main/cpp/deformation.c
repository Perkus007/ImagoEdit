#include "resample.h"
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>

#define PHASE 1024
#define TAPS 48

static pthread_once_t once = PTHREAD_ONCE_INIT;
static float kernel[3 * PHASE + 1];

static void init_kernel(void) {
    for (int i = 0; i <= 3 * PHASE; ++i) kernel[i] = (float)lanczos3((double)i / PHASE);
}

typedef struct {
    float weight[TAPS];
    size_t offset[TAPS];
    int count;
} Filter;

static void weights(Filter* f, float x, float scale, int length, size_t stride) {
    x = fminf(fmaxf(x, 0.f), (float)(length - 1));
    float radius = 3.f * scale;
    float step = fmaxf(1.f, 2.f * radius / TAPS);
    float first = step == 1.f ? floorf(x - radius) + 1.f : x - radius + 0.5f * step;
    float sum = 0.f;
    int n = 0;
    for (; n < TAPS; ++n) {
        float p = first + (float)n * step;
        if (p >= x + radius) break;
        int i = (int)fminf(fmaxf(p + 0.5f, 0.f), (float)(length - 1));
        int phase = (int)(fabsf(p - x) * ((float)PHASE / scale) + 0.5f);
        f->offset[n] = (size_t)i * stride;
        f->weight[n] = kernel[phase < 3 * PHASE ? phase : 3 * PHASE];
        sum += f->weight[n];
    }
    f->count = n;
    float norm = 1.f / sum;
    for (int i = 0; i < n; ++i) f->weight[i] *= norm;
}

typedef struct {
    const uint8_t* pixels;
    int w, h;
    size_t stride;
} Source;

static void sample(const Source* src, uint8_t* dst, float u, float v, float sx, float sy, float coverage) {
    Filter x, y;
    weights(&x, u, sx, src->w, 4);
    weights(&y, v, sy, src->h, src->stride);
    float rgba[4] = {0};
    for (int j = 0; j < y.count; ++j) {
        const uint8_t* row = src->pixels + y.offset[j];
        float line[4] = {0};
        for (int i = 0; i < x.count; ++i) {
            const uint8_t* p = row + x.offset[i];
            for (int c = 0; c < 4; ++c) line[c] += x.weight[i] * (float)p[c];
        }
        for (int c = 0; c < 4; ++c) rgba[c] += line[c] * y.weight[j];
    }
    dst[3] = rounded(coverage * rgba[3], 255);
    for (int c = 0; c < 3; ++c) dst[c] = rounded(coverage * rgba[c], dst[3]);
}

typedef struct { double x, y; } Point;
typedef struct {
    const float* xy;
    int n, left, top;
    double scale;
} Mesh;

static Point vertex(const Mesh* mesh, int i) {
    return (Point){((double)mesh->xy[2*i] - mesh->left) * mesh->scale,
                   ((double)mesh->xy[2*i+1] - mesh->top) * mesh->scale};
}

typedef struct {
    uint64_t* coverage;
    int* triangle;
    int width, first, end;
    const float* z;
    int stride;
} Band;

// Same centroid priority and tie order as Deformation.orderTriangles.
static float depth(const Band* band, int id) {
    const float* z = band->z + id / 2;
    return z[0] + z[band->stride + 1] + z[(id & 1) ? band->stride : 1];
}

// Sorted endpoints give adjacent triangles exactly complementary sample spans.
static int cut(Point a, Point b, double y, int limit) {
    double x = a.x + (y - a.y) * (b.x - a.x) / (b.y - a.y);
    return (int)ceil(fmin(fmax(x * 8.0 - 0.5, 0.0), (double)limit));
}

static void cover(const Band* band, Point a, Point b, Point c, int id) {
    if (a.y > b.y) { Point t = a; a = b; b = t; }
    if (b.y > c.y) { Point t = b; b = c; c = t; }
    if (a.y > b.y) { Point t = a; a = b; b = t; }
    if (c.y <= band->first || a.y >= band->end ||
        (b.x - a.x) * (c.y - a.y) == (c.x - a.x) * (b.y - a.y)) return;
    int start = (int)floor(fmax(a.y, band->first));
    int end = (int)ceil(fmin(c.y, band->end));
    int limit = band->width * 8;
    for (int y = start; y < end; ++y) {
        int row = (y - band->first) * band->width;
        for (int j = 0; j < 8; ++j) {
            double at = y + (j + 0.5) / 8.0;
            if (at < a.y || at >= c.y) continue;
            int l = cut(a, c, at, limit);
            int r = at < b.y ? cut(a, b, at, limit) : cut(b, c, at, limit);
            if (r < l) { int tmp = l; l = r; r = tmp; }
            if (l == r) continue;
            for (int x = l >> 3; x * 8 < r; ++x) {
                int lo = l > x * 8 ? l - x * 8 : 0;
                int hi = r < x * 8 + 8 ? r - x * 8 : 8;
                uint64_t span = (uint64_t)((1u << hi) - (1u << lo)) << (8 * j);
                int k = row + x;
                uint64_t covered = band->coverage[k];
                uint64_t total = covered | span;
                // Prefer the center sample, otherwise the first covered sample at the silhouette.
                const uint64_t center = UINT64_C(1) << 36;
                uint64_t owner = (total & center) ? center : total & -total;
                if ((span & owner) && (!(covered & owner) || depth(band, id) >= depth(band, band->triangle[k]))) {
                    band->triangle[k] = id;
                }
                band->coverage[k] = total;
            }
        }
    }
}

typedef struct {
    double u, v, ux, uy, vx, vy;
    float sx, sy;
} Mapping;

static Mapping inverse(const Mesh* mesh, int id, const Source* src) {
    int i = id / 2, stride = mesh->n + 1;
    Point a = vertex(mesh, i);
    Point b = vertex(mesh, i + (id & 1 ? stride : 1));
    Point c = vertex(mesh, i + stride + 1);
    Point dx = id & 1 ? (Point){c.x - b.x, c.y - b.y} : (Point){b.x - a.x, b.y - a.y};
    Point dy = id & 1 ? (Point){b.x - a.x, b.y - a.y} : (Point){c.x - b.x, c.y - b.y};
    double det = dx.x * dy.y - dx.y * dy.x;
    double w = (double)src->w / mesh->n, h = (double)src->h / mesh->n;
    double ux = w * dy.y / det, uy = -w * dy.x / det;
    double vx = -h * dx.y / det, vy = h * dx.x / det;
    return (Mapping){
        (i % stride) * w - 0.5 + (0.5 - a.x) * ux + (0.5 - a.y) * uy,
        (i / stride) * h - 0.5 + (0.5 - a.x) * vx + (0.5 - a.y) * vy,
        ux, uy, vx, vy,
        (float)fmin(src->w, fmax(1.0, hypot(ux, uy))),
        (float)fmin(src->h, fmax(1.0, hypot(vx, vy)))
    };
}

static void render(const Mesh* mesh, const Band* band, const Source* src, uint8_t* out, size_t stride) {
    int n = mesh->n;
    const float* ranges = band->z + (n + 1) * (n + 1);
    for (int j = 0; j < n; ++j) {
        if (((double)ranges[2*j] - mesh->top) * mesh->scale >= band->end ||
            ((double)ranges[2*j+1] - mesh->top) * mesh->scale <= band->first) continue;
        int i = j * (n + 1);
        Point a = vertex(mesh, i), d = vertex(mesh, i + n + 1);
        for (int col = 0; col < n; ++col, ++i) {
            Point b = vertex(mesh, i + 1), c = vertex(mesh, i + n + 2);
            if (!(a.y < band->first && b.y < band->first && c.y < band->first && d.y < band->first) &&
                !(a.y >= band->end && b.y >= band->end && c.y >= band->end && d.y >= band->end)) {
                cover(band, a, b, c, 2*i);
                cover(band, a, d, c, 2*i+1);
            }
            a = b;
            d = c;
        }
    }
    int last = -1;
    Mapping m = {0};
    for (int y = band->first; y < band->end; ++y) {
        uint8_t* row = out + (size_t)y * stride;
        for (int x = 0; x < band->width; ++x) {
            int k = (y - band->first) * band->width + x;
            uint64_t bits = band->coverage[k];
            if (!bits) continue;
            int id = band->triangle[k];
            if (id != last) { m = inverse(mesh, id, src); last = id; }
            float u = (float)(m.u + m.ux * x + m.uy * y);
            float v = (float)(m.v + m.vx * x + m.vy * y);
            float coverage = bits == UINT64_MAX ? 1.f : (float)__builtin_popcountll(bits) / 64.f;
            sample(src, row + 4 * x, u, v, m.sx, m.sy, coverage);
        }
    }
}

JNIEXPORT void JNICALL Java_com_perkus_imagoedit_data_Kernels_deform(JNIEnv* env, jobject self, jobject src, jobject dst,
        jobject vertices, jint n, jint left, jint top, jint step, jint first, jint end) {
    AndroidBitmapInfo si, di;
    void *sp = NULL, *dp = NULL;
    const float* xy = (*env)->GetDirectBufferAddress(env, vertices);
    Band band = {0};
    const char* error = "Invalid deformation mesh or bitmap";
    if (!xy || n < 1 || n > 768 || (*env)->GetDirectBufferCapacity(env, vertices) < 3 * (n + 1) * (n + 1) + 2 * n ||
        step < 1 || first < 0 || end <= first || AndroidBitmap_getInfo(env, src, &si) || AndroidBitmap_getInfo(env, dst, &di) ||
        si.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || di.format != si.format || !valid_bitmap(&si, 4) ||
        !valid_bitmap(&di, 4) || end > (int)di.height || di.width > INT_MAX / 8) goto done;
    size_t count = (size_t)(end - first) * di.width;
    if (count > SIZE_MAX / sizeof(uint64_t) || count > INT_MAX) goto done;
    error = "Cannot allocate deformation band";
    band = (Band){calloc(count, sizeof(uint64_t)), malloc(count * sizeof(int)), (int)di.width, first, end,
                  xy + 2 * (n + 1) * (n + 1), n + 1};
    if (!band.coverage || !band.triangle) goto done;
    error = "Cannot access deformation pixels";
    if (AndroidBitmap_lockPixels(env, src, &sp) || AndroidBitmap_lockPixels(env, dst, &dp)) goto done;
    pthread_once(&once, init_kernel);
    Mesh mesh = {xy, n, left, top, 1.0 / step};
    Source source = {sp, (int)si.width, (int)si.height, si.stride};
    render(&mesh, &band, &source, dp, di.stride);
    error = NULL;
done:
    free(band.triangle);
    free(band.coverage);
    if (dp && AndroidBitmap_unlockPixels(env, dst)) error = "Cannot release deformation output";
    if (sp && AndroidBitmap_unlockPixels(env, src)) error = "Cannot release deformation input";
    if (error && !(*env)->ExceptionCheck(env)) {
        jclass type = (*env)->FindClass(env, "java/io/IOException");
        if (type) (*env)->ThrowNew(env, type, error);
    }
}
