package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.ColorSpace
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal class LayerInfo(
    val layer: Layer, val facts: ImageFacts, val bitmap: Bitmap?, val ram: RasterUsage,
    val disk: RasterUsage, val transparent: Boolean
)

internal suspend fun Layer.hasTransparency(bitmap: Bitmap?, mask: LayerMask?, patch: Tiles?): Boolean {
    if (opacity < MAX_OPACITY || bitmap == null && patch == null) return true
    if (bitmap?.hasAlpha() == false && mask == null && patch == null) return false
    val context = currentCoroutineContext()
    val row = IntArray(fileW)
    val tmp = IntArray(TILE)
    for (y in 0 until fileH) {
        context.ensureActive()
        readLine(bitmap, mask, patch, row, 0, y, true, row.size, tmp)
        if (row.any { it ushr 24 < 255 }) return true
    }
    return false
}

internal data class ImageFacts(
    val format: String?, val bytes: Long?, val width: Int, val height: Int,
    val orientation: Int? = null, val density: String? = null, val model: String? = null,
    val space: String? = null, val bits: Int? = null, val channel: String? = null,
    val range: String? = null, val transfer: String? = null, val white: String? = null,
    val alpha: Boolean? = null, val alphaType: String? = null,
    val sampling: String? = null, val icc: Boolean? = null, val exif: Boolean? = null,
    val compression: String? = null
) {
    val channels: Int? get() {
        val color = when (model) {
            "gray", "indexed" -> 1
            "RGB", "YCbCr" -> 3
            "CMYK" -> 4
            else -> return null
        }
        return alpha?.let { if (it && alphaType != "key" && alphaType != "indexed") color + 1 else color }
    }
    val megapixels get() = width.toLong() * height / 1_000_000.0
    val ratio: String? get() {
        if (width <= 0 || height <= 0) return null
        var a = width
        var b = height
        while (b > 0) {
            val r = a % b
            a = b
            b = r
        }
        return "${width / a}:${height / a}"
    }

    internal fun json() = JSONObject().apply {
        fun field(key: String, value: Any?) { put(key, value ?: JSONObject.NULL) }
        field("format", format)
        field("compression", compression)
        field("channels", channels)
        field("bytes", bytes)
        put("width", width).put("height", height).put("megapixels", megapixels)
        field("ratio", ratio)
        field("orientation", orientation)
        field("density", density)
        field("model", model)
        field("space", space)
        field("bitsPerChannel", bits)
        field("channel", channel)
        field("range", range)
        field("transfer", transfer)
        field("white", white)
        field("alpha", alpha)
        field("alphaType", alphaType)
        field("sampling", sampling)
        field("icc", icc)
        field("exif", exif)
    }
}

internal fun ImageFacts.withSpace(color: ColorSpace?): ImageFacts {
    val rgb = color as? ColorSpace.Rgb ?: return this
    val name = rgb.name
    val curve = when {
        rgb.isSrgb || rgb == ColorSpace.get(ColorSpace.Named.DISPLAY_P3) -> "sRGB"
        name.contains("PQ", true) -> "PQ"
        name.contains("HLG", true) -> "HLG"
        name.contains("linear", true) -> "Linear"
        rgb == ColorSpace.get(ColorSpace.Named.BT709) -> "BT.709"
        rgb == ColorSpace.get(ColorSpace.Named.BT2020) -> "BT.2020"
        else -> rgb.transferParameters?.takeIf { it.d == 0.0 && it.a == 1.0 && it.b == 0.0 }?.let { "γ ${it.g}" }
    }
    val xy = rgb.whitePoint
    return copy(space = if (rgb.isSrgb) "sRGB" else name, transfer = curve,
        range = when (curve) { "PQ", "HLG" -> "HDR"; null -> null; else -> "SDR" },
        white = if (kotlin.math.abs(xy[0] - 0.3127f) < 0.001f && kotlin.math.abs(xy[1] - 0.329f) < 0.001f) "D65"
            else "x=${xy[0]}, y=${xy[1]}")
}

internal data class FactInputs(val image: ImageFacts?, val width: Int, val height: Int, val extraBytes: Long, val transparent: Boolean, val tiles: Boolean, val profile: ColorSpace.Rgb? = null)

internal fun Layer.factInputs(project: Project, image: ImageFacts?, extraBytes: Long) =
    if (image == null) FactInputs(null, w.takeIf { it > 0 } ?: project.width, h.takeIf { it > 0 } ?: project.height,
        extraBytes, true, patch != null, rgb(null))
    else FactInputs(image, orientW(orient, image.width, image.height), orientH(orient, image.width, image.height),
        extraBytes, mask != null || patch != null || opacity < MAX_OPACITY, false)

internal fun FactInputs.currentFacts(): ImageFacts {
    if (image == null) return ImageFacts(if (tiles) "Tiles" else "No file", extraBytes, width, height,
        model = "RGB", bits = 8, channel = "uint", alpha = true, alphaType = "premultiplied",
        sampling = "N/A", compression = "N/A", exif = false).withSpace(profile)
    return image.copy(width = width, height = height,
        sampling = image.sampling ?: when (image.model) {
            "RGB", "gray", "indexed", "CMYK" -> "N/A"
            else -> null
        },
        bytes = image.bytes?.plus(extraBytes), alpha = if (transparent) true else image.alpha,
        alphaType = if (transparent) "premultiplied" else image.alphaType)
}
