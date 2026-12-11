#include <android/bitmap.h>
#include <jni.h>
#include <limits.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>

#pragma clang fp contract(off)

enum { COARSE_SWEEPS = 50, MAX_CYCLES = 30, FULL = 255 * 255 };
static const float SETTLED = 0.02f;

// Row storage runs from start to the next row's start, beginning at file-box column left.
typedef struct { int32_t start, left; } Row;
typedef struct { int y, x, end; } Run;

typedef struct Grid {
    int w, h, count;
    const Row *rows;
    Row *owned_rows;
    Run *runs;
    float *v, *rhs;
    struct Grid *coarse;
} Grid;

static int min_i(int a, int b) { return a < b ? a : b; }
static int max_i(int a, int b) { return a > b ? a : b; }

static int index_at(const Row *rows, int y, int x) {
    return rows[y].start + (x - rows[y].left);
}

static void release_grid(Grid *g) {
    if (g->coarse) {
        release_grid(g->coarse);
        free(g->coarse);
    }
    free(g->owned_rows);
    free(g->runs);
    free(g->v);
    free(g->rhs);
}

static int build_grid(Grid *g, const uint8_t *mask) {
    const Row *rows = g->rows;
    size_t cells = (size_t)rows[g->h].start;
    for (int y = 0; y < g->h; y++) {
        for (int i = rows[y].start; i < rows[y + 1].start; i++)
            if (mask[i] && (i == rows[y].start || !mask[i - 1])) g->count++;
    }
    if (!g->count) return 1;
    if ((size_t)g->count > SIZE_MAX / sizeof(Run)) return 0;
    g->runs = malloc((size_t)g->count * sizeof(Run));
    g->v = calloc(cells, sizeof(float));
    if (g->owned_rows) g->rhs = calloc(cells, sizeof(float));
    if (!g->runs || !g->v || (g->owned_rows && !g->rhs)) return 0;
    int n = 0;
    for (int y = 0; y < g->h; y++) {
        int i = rows[y].start, end = rows[y + 1].start;
        while (i < end) {
            if (!mask[i]) { i++; continue; }
            int first = i++;
            while (i < end && mask[i]) i++;
            g->runs[n++] = (Run){y, rows[y].left + (first - rows[y].start), rows[y].left + (i - rows[y].start)};
        }
    }
    if (g->w == 1 && g->h == 1) return 1;

    Grid *c = g->coarse = calloc(1, sizeof(Grid));
    if (!c) return 0;
    c->w = (g->w + 1) / 2;
    c->h = (g->h + 1) / 2;
    Row *sub = c->owned_rows = calloc((size_t)c->h + 1, sizeof(Row));
    if (!sub) return 0;
    c->rows = sub;
    // Include every coarse neighbour the finer rows can read during bilinear prolongation.
    int size = 0;
    for (int y = 0; y < c->h; y++) {
        int left = c->w, end = 0;
        for (int fy = max_i(0, 2*y - 1); fy < min_i(g->h, 2*y + 3); fy++) {
            int width = rows[fy + 1].start - rows[fy].start;
            if (!width) continue;
            left = min_i(left, max_i(0, rows[fy].left / 2 - 1));
            end = max_i(end, min_i(c->w, (rows[fy].left + width + 1) / 2 + 1));
        }
        sub[y] = (Row){size, left};
        size += max_i(0, end - left);
    }
    sub[c->h].start = size;
    uint8_t *submask = calloc((size_t)size, 1);
    if (!submask) return 0;
    for (int k = 0; k < g->count; k++) {
        Run r = g->runs[k];
        for (int x = r.x; x < r.end; x++) submask[index_at(sub, r.y / 2, x / 2)]++;
    }
    for (int y = 0; y < c->h; y++) {
        int height = min_i(2, g->h - 2*y);
        for (int i = sub[y].start; i < sub[y + 1].start; i++) {
            int x = sub[y].left + (i - sub[y].start);
            submask[i] = submask[i] == height * min_i(2, g->w - 2*x);
        }
    }
    int ok = build_grid(c, submask);
    free(submask);
    if (ok && !c->count) {
        release_grid(c);
        free(c);
        g->coarse = NULL;
    }
    return ok;
}

// Offsets between packed rows apply throughout an active run, including its one-cell rim.
typedef struct { int up, down, has_up, has_down; } Neighbours;

static inline Neighbours neighbours(const Grid *g, int y) {
    int base = index_at(g->rows, y, 0);
    return (Neighbours){y ? index_at(g->rows, y - 1, 0) - base : 0,
                        y + 1 < g->h ? index_at(g->rows, y + 1, 0) - base : 0,
                        y > 0, y + 1 < g->h};
}

static inline float around(const Grid *g, Neighbours n, int i, int x) {
    const float *v = g->v;
    float s = x ? v[i - 1] : 0.f;
    if (x + 1 < g->w) s += v[i + 1];
    if (n.has_up) s += v[i + n.up];
    if (n.has_down) s += v[i + n.down];
    return s;
}

static inline float around_four(const Grid *g, Neighbours n, int i) {
    const float *v = g->v;
    return v[i - 1] + v[i + 1] + v[i + n.up] + v[i + n.down];
}

static inline int degree(const Grid *g, Neighbours n, int x) {
    return n.has_up + n.has_down + (x > 0) + (x + 1 < g->w);
}

static float smooth(Grid *g, int measure) {
    float most = 0.f;
    for (int color = 0; color < 2; color++) {
        for (int k = 0; k < g->count; k++) {
            Run r = g->runs[k];
            Neighbours n = neighbours(g, r.y);
            int interior = n.has_up && n.has_down && r.x > 0 && r.end < g->w;
            int x = r.x + ((r.x + r.y + color) & 1);
            int i = index_at(g->rows, r.y, x);
            for (; x < r.end; x += 2, i += 2) {
                float b = g->rhs ? g->rhs[i] : 0.f;
                float next;
                if (interior) next = (around_four(g, n, i) - b) * 0.25f;
                else {
                    int d = degree(g, n, x);
                    if (!d) continue;
                    next = (around(g, n, i, x) - b) / (float)d;
                }
                if (measure) {
                    float change = fabsf(next - g->v[i]);
                    if (change > most) most = change;
                }
                g->v[i] = next;
            }
        }
    }
    return most;
}

static inline float residual(const Grid *g, Neighbours n, int i, int x) {
    return (g->rhs ? g->rhs[i] : 0.f) - around(g, n, i, x) + (float)degree(g, n, x) * g->v[i];
}

static void restrict_grid(const Grid *g, Grid *c) {
    for (int k = 0; k < c->count; k++) {
        Run r = c->runs[k];
        for (int y = 2*r.y; y < min_i(g->h, 2*r.y + 2); y++) {
            Neighbours n = neighbours(g, y);
            int i = index_at(g->rows, y, 2*r.x), ci = index_at(c->rows, r.y, r.x);
            for (int x = 2*r.x; x < 2*r.end; x += 2, i += 2, ci++) {
                float b = (y & 1) ? c->rhs[ci] : 0.f;
                b += residual(g, n, i, x);
                if (x + 1 < g->w) b += residual(g, n, i + 1, x + 1);
                c->rhs[ci] = b;
                c->v[ci] = 0.f;
            }
        }
    }
}

static float prolong(Grid *g, const Grid *c, int measure) {
    float most = 0.f;
    for (int k = 0; k < g->count; k++) {
        Run r = g->runs[k];
        int cy = r.y / 2, ny = max_i(0, min_i(c->h - 1, cy + ((r.y & 1) ? 1 : -1)));
        int row = index_at(c->rows, cy, 0), near = index_at(c->rows, ny, 0);
        int i = index_at(g->rows, r.y, r.x);
        for (int x = r.x; x < r.end; x++, i++) {
            int cx = x / 2, nx = max_i(0, min_i(c->w - 1, cx + ((x & 1) ? 1 : -1)));
            float e = 0.5625f * c->v[row + cx] + 0.1875f * (c->v[row + nx] + c->v[near + cx]) + 0.0625f * c->v[near + nx];
            g->v[i] += e;
            if (measure && fabsf(e) > most) most = fabsf(e);
        }
    }
    return most;
}

static float cycle(Grid *g, int measure) {
    Grid *c = g->coarse;
    if (!c) {
        // A sweep that changes no value is an exact fixed point for the remaining sweeps.
        for (int k = 1; k < COARSE_SWEEPS; k++) if (smooth(g, 1) == 0.f) return 0.f;
        return smooth(g, measure);
    }
    smooth(g, 0);
    smooth(g, 0);
    restrict_grid(g, c);
    cycle(c, 0);
    float moved = prolong(g, c, measure);
    for (int k = 0; k < 2; k++) {
        float change = smooth(g, measure);
        if (change > moved) moved = change;
    }
    return moved;
}

static void fail(JNIEnv *env, const char *message) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass ex = (*env)->FindClass(env, "java/io/IOException");
    if (ex) (*env)->ThrowNew(env, ex, message);
}

JNIEXPORT void JNICALL Java_com_perkus_imagoedit_data_Kernels_heal(JNIEnv *env, jobject self, jint w, jint h,
    jobject rows, jobject cover, jobject pixels, jintArray boundary, jint used) {
    const Row *layout = (*env)->GetDirectBufferAddress(env, rows);
    const uint8_t *mask = (*env)->GetDirectBufferAddress(env, cover);
    uint8_t *px = (*env)->GetDirectBufferAddress(env, pixels);
    if (!layout || !mask || !px || w <= 0 || h <= 0 || (int64_t)w * h > INT_MAX ||
        (*env)->GetDirectBufferCapacity(env, rows) != 2 * ((int64_t)h + 1) ||
        used < 0 || used % 2 || used > (*env)->GetArrayLength(env, boundary)) {
        fail(env, "Invalid healing stroke");
        return;
    }
    int cells = layout[h].start;
    if (cells <= 0 || (*env)->GetDirectBufferCapacity(env, cover) != cells ||
        (*env)->GetDirectBufferCapacity(env, pixels) != 4 * (int64_t)cells) {
        fail(env, "Invalid healing raster");
        return;
    }
    Grid g = {.w = w, .h = h, .rows = layout};
    jint *rim = NULL;
    if (used) {
        if ((size_t)used <= SIZE_MAX / sizeof(jint)) rim = malloc((size_t)used * sizeof(jint));
        if (!rim) { fail(env, "Cannot allocate healing boundary"); return; }
        (*env)->GetIntArrayRegion(env, boundary, 0, used, rim);
        if ((*env)->ExceptionCheck(env)) goto done;
    }
    float boundary_count = (float)used * 0.5f;
    for (int ch = 0; used && ch < 4; ch++) {
        int low = 255, high = -255;
        float sum = 0.f;
        for (int j = 0; j < used; j += 2) {
            int d = (int)((uint32_t)rim[j + 1] >> (8*ch) & 255) - px[4*rim[j] + ch];
            low = min_i(low, d);
            high = max_i(high, d);
            sum += (float)d;
        }
        float mean = sum / boundary_count;
        if (low == high && mean == (float)low) {
            if (low) for (int i = 0; i < cells; i++) if (mask[i])
                px[4*i + ch] = (uint8_t)max_i(0, min_i(255, px[4*i + ch] + low));
            continue;
        }
        if (!g.runs && !build_grid(&g, mask)) {
            fail(env, "Cannot allocate healing grid");
            goto done;
        }
        for (int j = 0; j < used; j += 2)
            g.v[rim[j]] = (float)((int)((uint32_t)rim[j + 1] >> (8*ch) & 255) - px[4*rim[j] + ch]);
        for (int k = 0; k < g.count; k++) {
            Run r = g.runs[k];
            int i = index_at(layout, r.y, r.x);
            for (int x = r.x; x < r.end; x++, i++) g.v[i] = mean;
        }
        for (int k = 0; k < MAX_CYCLES; k++) if (cycle(&g, 1) < SETTLED) break;
        for (int k = 0; k < g.count; k++) {
            Run r = g.runs[k];
            int i = index_at(layout, r.y, r.x);
            for (int x = r.x; x < r.end; x++, i++) {
                float v = (float)px[4*i + ch] + g.v[i];
                int value = v <= 0.f ? 0 : v >= 255.f ? 255 : (int)v + (v - (float)(int)v >= 0.5f);
                px[4*i + ch] = (uint8_t)value;
            }
        }
    }
    for (int i = 0; i < cells; i++) if (mask[i]) {
        uint8_t *p = px + 4*i;
        for (int ch = 0; ch < 3; ch++) if (p[ch] > p[3]) p[ch] = p[3];
    }
done:
    free(rim);
    release_grid(&g);
}

JNIEXPORT void JNICALL Java_com_perkus_imagoedit_data_Kernels_healInto(JNIEnv *env, jobject self, jobject tile,
    jint x0, jint y0, jint opacity, jobject rows, jobject cover, jobject pixels) {
    const Row *layout = (*env)->GetDirectBufferAddress(env, rows);
    const uint8_t *mask = (*env)->GetDirectBufferAddress(env, cover);
    const uint8_t *px = (*env)->GetDirectBufferAddress(env, pixels);
    int h = (int)((*env)->GetDirectBufferCapacity(env, rows) / 2) - 1;
    AndroidBitmapInfo info;
    void *data;
    if (!layout || !mask || !px || AndroidBitmap_getInfo(env, tile, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || AndroidBitmap_lockPixels(env, tile, &data) != ANDROID_BITMAP_RESULT_SUCCESS) {
        fail(env, "Cannot access healing tile");
        return;
    }
    for (int y = max_i(0, y0); y < min_i(h, y0 + (int)info.height); y++) {
        int start = max_i(x0, layout[y].left);
        int end = min_i(x0 + (int)info.width, layout[y].left + (layout[y + 1].start - layout[y].start));
        if (start >= end) continue;
        uint8_t *dst = (uint8_t *)data + (size_t)(y - y0) * info.stride + (start - x0) * 4;
        int i = index_at(layout, y, start);
        for (int x = start; x < end; x++, i++, dst += 4) {
            int k = mask[i] * opacity;
            if (!k) continue;
            for (int ch = 0; ch < 4; ch++)
                dst[ch] = (uint8_t)((dst[ch] * (FULL - k) + px[4*i + ch] * k + FULL / 2) / FULL);
        }
    }
    if (AndroidBitmap_unlockPixels(env, tile) != ANDROID_BITMAP_RESULT_SUCCESS) fail(env, "Cannot release healing tile");
}
