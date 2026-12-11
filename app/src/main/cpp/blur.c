#include <android/bitmap.h>
#include <jni.h>
#include <limits.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#pragma clang fp contract(off)

#define BOXES 3

/* A box sum fits in int even when its whole window is 255. */
static inline int valid_box_sigmas(float sx, float sy) {
    const int limit = (INT_MAX / UINT8_MAX - 3) / 2;
    return sx >= 0.f && sx < (float) limit && sy >= 0.f && sy < (float) limit;
}

/* Three boxes have variance r(r + 1). Widen one at a time, interpolating in sigma. */
static void box_radii(float sigma, float radii[BOXES]) {
    float variance = sigma * sigma;
    int whole = (int) ((sqrtf(1.f + 4.f * variance) - 1.f) / 2.f);
    float r = (float) whole, next = (float) (whole + 1);
    float base = r * next, increment = 2.f * next / BOXES;
    for (int i = 0; i < BOXES; i++) {
        float lo = base + (float) (BOXES - 1 - i) * increment;
        float hi = lo + increment;
        radii[i] = r + (variance <= lo ? 0.f : variance >= hi ? 1.f : (sigma - sqrtf(lo)) / (sqrtf(hi) - sqrtf(lo)));
    }
}

static inline void box_weights(float radius, int r, float* inner, float* edge) {
    int width = 2 * r + 1;
    float weight = (radius - (float) r) / (float) (width + 2);
    *edge = weight;
    *inner = (1.f - 2.f * weight) / (float) width;
}

static void box(const uint8_t* src, uint8_t* dst, int lines, int len, size_t step, size_t next, float radius) {
    int r = (int) radius;
    float inner, edge;
    box_weights(radius, r, &inner, &edge);
    size_t last = (size_t) (len - 1) * step;
    int initial = r < len ? r : len - 1;
    for (int line = 0; line < lines; line++) {
        size_t start = (size_t) line * next;
        for (int c = 0; c < 4; c++) {
            const uint8_t* s = src + start + c;
            uint8_t* d = dst + start + c;
            int sum = (r + 1) * s[0] + (r - initial) * s[last];
            for (int i = 1; i <= initial; i++) sum += s[i * step];
            int left = s[0];
            for (int i = 0; i < len; i++) {
                int right = s[i < len - r - 1 ? (i + r + 1) * step : last];
                d[i * step] = (uint8_t) ((float) sum * inner + (float) (left + right) * edge + 0.5f);
                left = s[i > r ? (i - r) * step : 0];
                sum += right - left;
            }
        }
    }
}

JNIEXPORT void JNICALL Java_com_perkus_imagoedit_data_Kernels_gaussianBlur(JNIEnv* env, jobject thiz, jobject bitmap, jfloat sx, jfloat sy) {
    if (sx == 0.f && sy == 0.f) return;
    AndroidBitmapInfo info;
    if (!valid_box_sigmas(sx, sy) || AndroidBitmap_getInfo(env, bitmap, &info)
        || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || !info.width || !info.height || info.height > INT_MAX
        || info.width > info.stride / 4 || info.height > SIZE_MAX / info.stride) {
        if (!(*env)->ExceptionCheck(env))
            (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalArgumentException"), "Invalid Gaussian blur bitmap or sigma");
        return;
    }
    uint8_t* scratch = malloc((size_t) info.stride * info.height);
    if (!scratch) {
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/OutOfMemoryError"), "Cannot allocate Gaussian blur buffer");
        return;
    }
    void* pixels;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels)) {
        free(scratch);
        if (!(*env)->ExceptionCheck(env))
            (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), "Cannot access Gaussian blur bitmap");
        return;
    }

    float rx[BOXES], ry[BOXES];
    box_radii(sx, rx);
    box_radii(sy, ry);
    uint8_t* src = pixels;
    uint8_t* dst = scratch;
    int w = (int) info.width, h = (int) info.height;
    for (int i = 0; i < BOXES; i++) {
        if (rx[i] > 0.f) {
            box(src, dst, h, w, 4, info.stride, rx[i]);
            uint8_t* previous = src;
            src = dst;
            dst = previous;
        }
        if (ry[i] > 0.f) {
            box(src, dst, w, h, info.stride, 4, ry[i]);
            uint8_t* previous = src;
            src = dst;
            dst = previous;
        }
    }
    if (src == scratch) {
        for (uint32_t y = 0; y < info.height; y++) {
            size_t at = (size_t) y * info.stride;
            memcpy((uint8_t*) pixels + at, src + at, 4u * info.width);
        }
    }
    free(scratch);
    if (AndroidBitmap_unlockPixels(env, bitmap) && !(*env)->ExceptionCheck(env))
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), "Cannot release Gaussian blur bitmap");
}

static void box_float(const float* src, float* dst, int lines, int len, size_t step, size_t next, float radius) {
    int r = (int) radius;
    float inner, edge;
    box_weights(radius, r, &inner, &edge);
    size_t last = (size_t) (len - 1) * step;
    int initial = r < len ? r : len - 1;
    for (int line = 0; line < lines; line++, src += next, dst += next) {
        float sum = (float) (r + 1) * src[0] + (float) (r - initial) * src[last];
        for (int i = 1; i <= initial; i++) sum += src[i * step];
        float left = src[0];
        for (int i = 0; i < len; i++) {
            float right = src[i < len - r - 1 ? (i + r + 1) * step : last];
            dst[i * step] = sum * inner + (left + right) * edge;
            left = src[i > r ? (i - r) * step : 0];
            sum += right - left;
        }
    }
}

static float* blur_plane(float* src, float* scratch, int w, int h, const float rx[BOXES], const float ry[BOXES]) {
    for (int i = 0; i < BOXES; i++) {
        if (rx[i] > 0.f) {
            box_float(src, scratch, h, w, 1, w, rx[i]);
            float* swap = src;
            src = scratch;
            scratch = swap;
        }
        if (ry[i] > 0.f) {
            box_float(src, scratch, w, h, w, 1, ry[i]);
            float* swap = src;
            src = scratch;
            scratch = swap;
        }
    }
    return src;
}

static inline float sample_plane(const float* p, size_t left, size_t top, size_t right, size_t bottom, float fx, float fy) {
    float a = p[top + left] + fx * (p[top + right] - p[top + left]);
    float b = p[bottom + left] + fx * (p[bottom + right] - p[bottom + left]);
    return a + fy * (b - a);
}

static inline float rounding_noise(uint32_t x, uint32_t y) {
    uint32_t h = (x * 0x9e3779b9u) ^ (y * 0x85ebca6bu);
    h = (h ^ (h >> 16)) * 0x7feb352du;
    h = (h ^ (h >> 15)) * 0x846ca68bu;
    return (float) ((h ^ (h >> 16)) >> 16) * (1.f / 65536.f);
}

static inline uint32_t glow_alpha(float a, float gain, float noise) {
    float scaled = a * gain;
    return scaled >= 255.f ? 255u : scaled > 0.f ? (uint32_t) (scaled + noise) : 0;
}

JNIEXPORT jboolean JNICALL Java_com_perkus_imagoedit_data_Kernels_glowBlur(JNIEnv* env, jobject thiz, jobject src, jobject out, jobject inside,
    jint x0, jint y0, jint left, jint top, jint width, jint height, jfloat sigma, jfloat gain, jboolean contour) {
    AndroidBitmapInfo si, oi, ii;
    void *sp = NULL, *op = NULL, *ip = NULL;
    float* planes = NULL;
    uint32_t covered = 0;
    const char* error = "java/lang/IllegalArgumentException";
    if (width <= 0 || height <= 0 || AndroidBitmap_getInfo(env, src, &si) || AndroidBitmap_getInfo(env, out, &oi)
        || si.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || oi.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || !si.width || !si.height || si.width > INT_MAX || si.height > INT_MAX
        || (inside && (AndroidBitmap_getInfo(env, inside, &ii) || ii.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || ii.width != oi.width || ii.height != oi.height))) goto done;

    int w = (int) si.width, h = (int) si.height;
    float scale_x = (float) w / (float) width, scale_y = (float) h / (float) height;
    float sx = sigma * scale_x, sy = sigma * scale_y;
    if (!valid_box_sigmas(sx, sy) || !(gain >= 0.f && isfinite(gain))) goto done;

    int count = inside || contour ? 3 : 2;
    error = "java/lang/OutOfMemoryError";
    if ((size_t) w > SIZE_MAX / sizeof(float) / count / h) goto done;
    size_t area = (size_t) w * h;
    planes = malloc(count * area * sizeof(float));
    if (!planes) goto done;
    error = "java/lang/IllegalStateException";
    if (AndroidBitmap_lockPixels(env, src, &sp) || AndroidBitmap_lockPixels(env, out, &op)
        || (inside && AndroidBitmap_lockPixels(env, inside, &ip))) goto done;
    float* mean = planes;
    float* scratch = planes + area;
    float* moment = count == 3 ? planes + 2 * area : NULL;
    for (int y = 0; y < h; y++) {
        const uint8_t* row = (const uint8_t*) sp + (size_t) y * si.stride;
        for (int x = 0; x < w; x++, row += 4) {
            size_t at = (size_t) y * w + x;
            mean[at] = row[3];
            if (moment) moment[at] = row[0];
        }
    }
    float rx[BOXES], ry[BOXES];
    box_radii(sx, rx);
    box_radii(sy, ry);
    mean = blur_plane(mean, scratch, w, h, rx, ry);
    if (moment) moment = blur_plane(moment, mean == scratch ? planes : scratch, w, h, rx, ry);

    for (int y = top < 0 ? 0 : top; (uint32_t) y < oi.height && y - top < height; y++) {
        float by = fminf((float) (h - 1), fmaxf(0.f, ((float) (y - top) + 0.5f) * scale_y - 0.5f));
        int yb = (int) by;
        float fy = by - (float) yb;
        size_t upper = (size_t) yb * w, lower = yb + 1 < h ? upper + w : upper;
        uint32_t* o = (uint32_t*) ((uint8_t*) op + (size_t) y * oi.stride);
        uint32_t* i = ip ? (uint32_t*) ((uint8_t*) ip + (size_t) y * ii.stride) : NULL;
        for (int x = left < 0 ? 0 : left; (uint32_t) x < oi.width && x - left < width; x++) {
            float bx = fminf((float) (w - 1), fmaxf(0.f, ((float) (x - left) + 0.5f) * scale_x - 0.5f));
            int xl = (int) bx, xr = xl + 1 < w ? xl + 1 : xl;
            float fx = bx - (float) xl;
            float a = sample_plane(mean, xl, upper, xr, lower, fx, fy);
            float noise = rounding_noise((uint32_t) x0 + x, (uint32_t) y0 + y);
            float variance = moment ? 255.f * sample_plane(moment, xl, upper, xr, lower, fx, fy) - a * a : 0.f;
            o[x] = glow_alpha(contour ? 2.f * variance / 255.f : a, gain, noise) << 24;
            if (i) {
                uint32_t alpha = glow_alpha(a > 0.f ? variance / a : 0.f, gain, noise);
                i[x] = alpha << 24;
                covered |= alpha;
            }
        }
    }
    error = NULL;
done:
    if (ip) AndroidBitmap_unlockPixels(env, inside);
    if (op) AndroidBitmap_unlockPixels(env, out);
    if (sp) AndroidBitmap_unlockPixels(env, src);
    free(planes);
    if (error && !(*env)->ExceptionCheck(env)) (*env)->ThrowNew(env, (*env)->FindClass(env, error), "Cannot render glow mask");
    return covered ? JNI_TRUE : JNI_FALSE;
}
