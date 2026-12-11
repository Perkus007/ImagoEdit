#include <android/bitmap.h>
#include <jni.h>
#include <limits.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct {
    int first, count;
    size_t offset;
} Span;

typedef struct {
    Span* spans;
    float* weights;
    int length, widest;
} Axis;

static double lanczos3(double x) {
    if (x == 0.0) return 1.0;
    if (fabs(x) >= 3.0) return 0.0;
    double a = 3.14159265358979323846 * x;
    return sin(a) * sin(a / 3.0) / (a * a / 3.0);
}

static int edge(int64_t i, int length) {
    return i < 0 ? 0 : i >= length ? length - 1 : (int)i;
}

static int plan(Axis* axis, int src, int dst, double origin, double step) {
    axis->length = dst;
    axis->spans = calloc((size_t)dst, sizeof(Span));
    if (!axis->spans) return 0;
    double scale = fmax(1.0, step), radius = 3.0 * scale;
    size_t total = 0;
    for (int i = 0; i < dst; ++i) {
        double center = origin + (i + 0.5) * step - 0.5;
        int first, last;
        if (center + radius <= 0.0) first = last = 0;
        else if (center - radius >= src - 1.0) first = last = src - 1;
        else if (scale == 1.0 && center == floor(center)) first = last = edge((int64_t)center, src);
        else {
            first = edge((int64_t)ceil(center - radius), src);
            last = edge((int64_t)floor(center + radius), src);
        }
        int count = last - first + 1;
        if ((size_t)count > SIZE_MAX / sizeof(float) - total) return 0;
        axis->spans[i] = (Span){first, count, total};
        total += count;
        if (count > axis->widest) axis->widest = count;
    }
    axis->weights = calloc(total, sizeof(float));
    if (!axis->weights) return 0;
    for (int i = 0; i < dst; ++i) {
        Span s = axis->spans[i];
        float* weights = axis->weights + s.offset;
        if (s.count == 1) { weights[0] = 1.f; continue; }
        double center = origin + (i + 0.5) * step - 0.5;
        int64_t start = (int64_t)ceil(center - radius), end = (int64_t)floor(center + radius);
        double sum = 0.0, left = 0.0, right = 0.0;
        for (int64_t k = start; k <= end; ++k) {
            double weight = lanczos3(((double)k - center) / scale);
            if (k <= s.first) left += weight;
            else if (k >= s.first + s.count - 1) right += weight;
            else weights[k - s.first] = (float)weight;
            sum += weight;
        }
        weights[0] = (float)left;
        weights[s.count - 1] = (float)right;
        float norm = (float)(1.0 / sum);
        for (int j = 0; j < s.count; ++j) weights[j] *= norm;
    }
    return 1;
}

static void filter_line(const Axis* axis, int start, int count, const uint8_t* line, size_t stride, int channels, float* out) {
    for (int i = 0; i < count; ++i) {
        Span s = axis->spans[start + i];
        const float* w = axis->weights + s.offset;
        const uint8_t* p = line + (size_t)s.first * stride;
        float r = 0, g = 0, b = 0, a = 0;
        if (channels == 1) {
            for (int j = 0; j < s.count; ++j) a += w[j] * (float)p[(size_t)j * stride];
        } else {
            for (int j = 0; j < s.count; ++j) {
                const uint8_t* v = p + (size_t)j * stride;
                r += w[j] * (float)v[0]; g += w[j] * (float)v[1]; b += w[j] * (float)v[2]; a += w[j] * (float)v[3];
            }
            *out++ = r; *out++ = g; *out++ = b;
        }
        *out++ = a;
    }
}

static uint8_t rounded(float value, uint8_t max) {
    if (value <= 0.f) return 0;
    if (value >= (float)max) return max;
    int whole = (int)value;
    return (uint8_t)(whole + (value - (float)whole >= 0.5f));
}

static int resample(const Axis* x, const Axis* y, const uint8_t* src, size_t pixel, size_t line,
                    uint8_t* dst, size_t out_pixel, size_t out_line, int channels,
                    int first_row, int past_row, float* partial, int finish) {
    const int budget = 262144; // floats in the intermediate row cache
    int width = budget / channels / y->widest;
    if (width < 32) width = 32;
    if (width > x->length) width = x->length;
    int pitch = width * channels;
    int slots = budget / pitch;
    if (slots > y->widest) slots = y->widest;
    float* cache = malloc((size_t)slots * pitch * sizeof(float));
    float* sum = malloc((size_t)pitch * sizeof(float));
    int* tags = malloc((size_t)slots * sizeof(int));
    if (cache && sum && tags) {
        for (int x0 = 0; x0 < x->length;) {
            int n = x->length - x0 < width ? x->length - x0 : width;
            for (int k = 0; k < slots; ++k) tags[k] = -1;
            for (int i = 0; i < y->length; ++i) {
                Span s = y->spans[i];
                size_t bytes = (size_t)n * channels * sizeof(float);
                float* saved = partial ? partial + ((size_t)i * x->length + x0) * channels : NULL;
                if (saved) memcpy(sum, saved, bytes);
                else memset(sum, 0, bytes);
                int start = first_row > s.first ? first_row : s.first;
                int end = past_row < s.first + s.count ? past_row : s.first + s.count;
                for (int row = start; row < end; ++row) {
                    int k = row % slots;
                    float* filtered = cache + (size_t)k * pitch;
                    if (tags[k] != row) {
                        filter_line(x, x0, n, src + (size_t)(row - first_row) * line, pixel, channels, filtered);
                        tags[k] = row;
                    }
                    float w = y->weights[s.offset + (row - s.first)];
                    for (int c = 0; c < n * channels; ++c) sum[c] += w * filtered[c];
                }
                if (!finish) { memcpy(saved, sum, bytes); continue; }
                uint8_t* out = dst + (size_t)i * out_line + (size_t)x0 * out_pixel;
                for (int j = 0; j < n; ++j) {
                    uint8_t* p = out + (size_t)j * out_pixel;
                    if (channels == 1) p[0] = rounded(sum[j], 255);
                    else {
                        const float* v = sum + 4 * j;
                        p[3] = rounded(v[3], 255);
                        for (int c = 0; c < 3; ++c) p[c] = rounded(v[c], p[3]);
                    }
                }
            }
            x0 += n;
        }
    }
    int ok = cache && sum && tags;
    free(tags); free(sum); free(cache);
    return ok;
}

static int valid_bitmap(const AndroidBitmapInfo* info, int channels) {
    return info->width && info->height && info->height <= INT_MAX && info->width <= INT_MAX &&
           info->width <= info->stride / channels && info->height <= SIZE_MAX / info->stride;
}

JNIEXPORT void JNICALL Java_com_perkus_imagoedit_data_Kernels_lanczos(JNIEnv* env, jobject self, jobject src, jobject dst,
        jdouble left, jdouble top, jdouble dx, jdouble dy, jint dst_y, jint rows, jint src_y, jint src_height, jfloatArray sums) {
    AndroidBitmapInfo si, di;
    Axis x = {0}, y = {0};
    void *sp = NULL, *dp = NULL;
    jfloat* partial = NULL;
    const char* error = "Invalid Lanczos bitmap or sampling area";
    if (AndroidBitmap_getInfo(env, src, &si) || AndroidBitmap_getInfo(env, dst, &di) || si.format != di.format) goto done;
    int channels = si.format == ANDROID_BITMAP_FORMAT_A_8 ? 1 : 4;
    if ((channels == 4 && si.format != ANDROID_BITMAP_FORMAT_RGBA_8888) ||
        !valid_bitmap(&si, channels) || !valid_bitmap(&di, channels) ||
        dst_y < 0 || rows <= 0 || rows > (int)di.height - dst_y ||
        src_y < 0 || src_height < (int)si.height || src_y > src_height - (int)si.height ||
        (!sums && src_height != (int)si.height) ||
        (sums && (int64_t)rows * di.width * channels > (*env)->GetArrayLength(env, sums)) ||
        !isfinite(left) || !isfinite(top) || !(dx > 0 && dx <= INT_MAX && dy > 0 && dy <= INT_MAX)) goto done;
    error = "Cannot allocate Lanczos filter";
    int src_width = (int)si.width, dst_width = (int)di.width;
    if (!plan(&x, src_width, dst_width, left, dx) || !plan(&y, src_height, rows, top, dy)) goto done;
    error = "Cannot access Lanczos bitmap pixels";
    if (AndroidBitmap_lockPixels(env, src, &sp) || AndroidBitmap_lockPixels(env, dst, &dp)) goto done;
    if (sums && !(partial = (*env)->GetFloatArrayElements(env, sums, NULL))) goto done;
    uint8_t* out = (uint8_t*)dp + (size_t)dst_y * di.stride;
    int past = src_y + (int)si.height;
    int ok = !sums && dy > 1 && dx < 1
        ? resample(&y, &x, sp, si.stride, channels, out, di.stride, channels, channels, 0, src_width, NULL, 1)
        : resample(&x, &y, sp, channels, si.stride, out, channels, di.stride, channels, src_y, past, partial, past == src_height);
    error = ok ? NULL : "Cannot allocate Lanczos row cache";
done:
    free(y.weights); free(y.spans); free(x.weights); free(x.spans);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (partial) (*env)->ReleaseFloatArrayElements(env, sums, partial, 0);
    if (dp && AndroidBitmap_unlockPixels(env, dst)) {
        error = "Cannot release Lanczos output";
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    if (sp && AndroidBitmap_unlockPixels(env, src)) error = "Cannot release Lanczos input";
    if (error) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        jclass type = (*env)->FindClass(env, "java/io/IOException");
        if (type) (*env)->ThrowNew(env, type, error);
    }
}
