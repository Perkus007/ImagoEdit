#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <android/bitmap.h>
#include <avif/avif.h>
#include <errno.h>
#include <jni.h>
#include <sched.h>
#include <string.h>
#include <unistd.h>
#include "aom_notice.h"
#include "resample.h"

JNIEXPORT jstring JNICALL
Java_com_perkus_imagoedit_data_Kernels_aomLicense(JNIEnv *env, jobject self) {
    return (*env)->NewStringUTF(env, aom_notice);
}

JNIEXPORT void JNICALL
Java_com_perkus_imagoedit_data_Kernels_writeAvif(JNIEnv *env, jobject self, jobject bitmap,
                                                jint fd, jint quality, jboolean alpha, jbyteArray icc) {
    AndroidBitmapInfo info;
    avifImage *image = NULL;
    avifEncoder *encoder = NULL;
    avifRWData output = AVIF_DATA_EMPTY;
    const char *error = "Invalid AVIF input";
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || !valid_bitmap(&info, 4) ||
        quality < 0 || quality > 100) goto done;

    image = avifImageCreate(info.width, info.height, 8,
                            quality >= 90 ? AVIF_PIXEL_FORMAT_YUV444 : AVIF_PIXEL_FORMAT_YUV420);
    error = "AVIF allocation failed";
    if (!image) goto done;
    image->yuvRange = AVIF_RANGE_FULL;
    image->matrixCoefficients = AVIF_MATRIX_COEFFICIENTS_BT709;
    if (icc) {
        jsize size = (*env)->GetArrayLength(env, icc);
        if (avifRWDataRealloc(&image->icc, size) != AVIF_RESULT_OK) goto done;
        (*env)->GetByteArrayRegion(env, icc, 0, size, (jbyte *)image->icc.data);
        if ((*env)->ExceptionCheck(env)) goto done;
    } else {
        image->colorPrimaries = AVIF_COLOR_PRIMARIES_BT709;
        image->transferCharacteristics = AVIF_TRANSFER_CHARACTERISTICS_SRGB;
    }

    avifRGBImage rgb;
    avifRGBImageSetDefaults(&rgb, image);
    rgb.format = AVIF_RGB_FORMAT_RGBA;
    rgb.rowBytes = info.stride;
    rgb.ignoreAlpha = !alpha;
    rgb.alphaPremultiplied = alpha;
    void *pixels;
    error = "Cannot lock AVIF bitmap";
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) goto done;
    rgb.pixels = pixels;
    avifResult result = avifImageRGBToYUV(image, &rgb);
    AndroidBitmap_unlockPixels(env, bitmap);
    if (result != AVIF_RESULT_OK) {
        error = avifResultToString(result);
        goto done;
    }

    error = "AVIF encoder allocation failed";
    encoder = avifEncoderCreate();
    if (!encoder) goto done;
    encoder->speed = 3;
    cpu_set_t cpus;
    long threads = sched_getaffinity(0, sizeof(cpus), &cpus) == 0
                   ? CPU_COUNT(&cpus) : sysconf(_SC_NPROCESSORS_ONLN);
    encoder->maxThreads = threads > 0 ? (int)threads : 1;
    encoder->autoTiling = AVIF_FALSE;
    encoder->quality = quality;
    encoder->qualityAlpha = AVIF_QUALITY_LOSSLESS;
    result = avifEncoderWrite(encoder, image, &output);
    if (result != AVIF_RESULT_OK) {
        error = avifResultToString(result);
        goto done;
    }
    error = "Empty AVIF output";
    if (!output.size) goto done;
    for (size_t pos = 0; pos < output.size;) {
        size_t count = output.size - pos;
        ssize_t n = write(fd, output.data + pos, count > SSIZE_MAX ? SSIZE_MAX : count);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            error = n < 0 ? strerror(errno) : "Short AVIF write";
            goto done;
        }
        pos += (size_t)n;
    }
    error = NULL;
done:
    avifRWDataFree(&output);
    if (encoder) avifEncoderDestroy(encoder);
    if (image) avifImageDestroy(image);
    if (error && !(*env)->ExceptionCheck(env)) {
        jclass exception = (*env)->FindClass(env, "java/io/IOException");
        if (exception) (*env)->ThrowNew(env, exception, error);
    }
}
