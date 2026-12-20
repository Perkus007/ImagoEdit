#pragma once

#include <android/bitmap.h>
#include <limits.h>
#include <math.h>
#include <stdint.h>

static double lanczos3(double x) {
    if (x == 0.0) return 1.0;
    if (fabs(x) >= 3.0) return 0.0;
    double a = 3.14159265358979323846 * x;
    return sin(a) * sin(a / 3.0) / (a * a / 3.0);
}

static uint8_t rounded(float value, uint8_t max) {
    if (value <= 0.f) return 0;
    if (value >= (float)max) return max;
    int whole = (int)value;
    return (uint8_t)(whole + (value - (float)whole >= 0.5f));
}

static int valid_bitmap(const AndroidBitmapInfo* info, int channels) {
    return info->width && info->height && info->height <= INT_MAX && info->width <= INT_MAX &&
           info->width <= info->stride / channels && info->height <= SIZE_MAX / info->stride;
}
