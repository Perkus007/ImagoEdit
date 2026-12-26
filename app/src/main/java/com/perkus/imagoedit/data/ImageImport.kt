package com.perkus.imagoedit.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

const val IO_BUFFER = 1 shl 16 // блок записи на общую память (FUSE)
private const val REGION_PIXELS = 8_000_000

class BadImageSize(val width: Int, val height: Int) : RuntimeException()

/** An import over the canvas limits: [size] as is, [fit] reduced; imported only once the user agrees */
class TooLarge(val size: Size, val fit: Size) : RuntimeException()

/** A new layer awaiting placement at [index]. [rest] is the layer below after a cut and its new rasters. */
class PendingImage(val layer: Layer, val bitmap: Bitmap, val index: Int, val rest: Pair<Layer, List<Tiles>>? = null) {
    val isCut get() = rest != null
    val start = ContentTransform.initial(contentBox(bitmap, bitmap.width, bitmap.height).oriented(layer.orient), layer.x, layer.y, layer.w, layer.h)
}

/** Software pixels, EXIF orientation applied; [header] may set a target size */
fun ImageDecoder.Source.decodeImage(mutable: Boolean = false, header: (ImageDecoder, Size) -> Unit = { _, _ -> }): Bitmap =
    ImageDecoder.decodeBitmap(this) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.isMutableRequired = mutable
        header(d, info.size)
    }

/** Reduced in proportion to MAX_SIDE and MAX_PIXELS; within them — as is. Too small then → BadImageSize */
fun fitted(s: Size): Size {
    val k = minOf(1.0, MAX_SIDE.toDouble() / maxOf(s.width, s.height), sqrt(MAX_PIXELS.toDouble() / (s.width.toLong() * s.height)))
    // + 1e-6: the limiting side gets MAX_SIDE exactly despite rounding in k
    val fit = if (k == 1.0) s else Size((s.width * k + 1e-6).toInt(), (s.height * k + 1e-6).toInt())
    if (minOf(fit.width, fit.height) < MIN_SIDE) throw BadImageSize(s.width, s.height)
    return fit
}

private class Header(val size: Size, val mime: String) : RuntimeException()

/** Only the header is read (decoding stops there): the size, EXIF orientation applied */
private fun ImageDecoder.Source.header(): Header = try {
    ImageDecoder.decodeBitmap(this) { _, info, _ -> throw Header(info.size, info.mimeType) }
    throw IllegalStateException()
} catch (h: Header) {
    h
}

fun ContentResolver.imageSize(uri: Uri): Size = ImageDecoder.createSource(this, uri).header().size

private fun ProjectStore.importResized(src: File, header: Header, target: Size): Pair<Layer, Bitmap> {
    val large = header.size.width.toLong() * header.size.height > SAFE_PIXELS
    @Suppress("DEPRECATION")
    val regions = if (large && header.mime in setOf("image/jpeg", "image/png", "image/webp")) {
        try { BitmapRegionDecoder.newInstance(src.path, false) } catch (_: IOException) { null }
    } else null
    var result: Bitmap? = null
    try {
        val exif = if (regions == null) 1 else try {
            ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
        } catch (_: IOException) { null }
        val orient = when (exif) { 2 -> 4; 3 -> 2; 4 -> 6; 5 -> 7; 6 -> 1; 7 -> 5; 8 -> 3; else -> 0 }
        val decoder = regions?.takeIf { exif != null && (orient == 0 || header.mime == "image/jpeg") &&
            orientW(orient, it.width, it.height) == header.size.width &&
            orientH(orient, it.width, it.height) == header.size.height }
        val placement = if (decoder != null) orient else 0
        val width = orientW(placement, target.width, target.height)
        val height = orientH(placement, target.width, target.height)
        val original = if (decoder != null) Size(decoder.width, decoder.height) else header.size
        val dx = original.width.toDouble() / width
        val dy = original.height.toDouble() / height
        val radius = 3.0 * maxOf(1.0, dy)
        // WebP rounds the crop origin down to an even row, including for slices within one filter footprint.
        val rowAlignment = if (decoder != null && header.mime == "image/webp") 2 else 1
        val sourceRows = if (decoder == null) original.height else
            (REGION_PIXELS / original.width / rowAlignment).coerceAtLeast(1) * rowAlignment
        val band = if (decoder == null) height else ((sourceRows - 2 * radius) / dy).toInt().coerceIn(1, height)
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        for (y in 0 until height step band) {
            val end = minOf(y + band, height)
            val top = floor((y + 0.5) * dy - 0.5 - radius).toInt().coerceAtLeast(0) / rowAlignment * rowAlignment
            val bottom = ceil((end - 0.5) * dy + 0.5 + radius).toInt().coerceAtMost(original.height)
            val slice = if (band == 1) sourceRows else bottom - top
            val sums = if (slice < bottom - top) FloatArray(width * 4) else null
            for (start in top until bottom step slice) {
                val stop = start + minOf(slice, bottom - start)
                val decoded = if (decoder == null) ImageDecoder.createSource(src).decodeImage() else
                    decoder.decodeRegion(Rect(0, start, original.width, stop), options) ?: throw IOException("Cannot decode image region")
                try {
                    decoded.withLanczosPixels { pixels ->
                        val out = result ?: pixels.blankLike(width, height).also {
                            if (decoder == null || header.mime == "image/jpeg") it.setHasAlpha(pixels.hasAlpha())
                            result = it
                        }
                        Kernels.lanczos(pixels, out, 0.0, y * dy - top, dx, dy, y, end - y, start - top, bottom - top, sums)
                    }
                } finally { decoded.recycle() }
            }
        }
        return writeLayer(checkNotNull(result), Rect(0, 0, target.width, target.height), placement)
    } catch (e: Throwable) {
        result?.recycle()
        throw e
    } finally { regions?.recycle() }
}

/** A layer at (0, 0) and its pixels: the original copied byte-for-byte, unless reduced or 16-bit — then its 8-bit pixels (a layer's file decodes exactly to them).
[size] null: as is, over the limits → TooLarge; else decoded at [size] (the image's proportions, within the limits) */
fun ProjectStore.importImage(resolver: ContentResolver, uri: Uri, size: Size?): Pair<Layer, Bitmap> {
    val src = scratch(resolver, uri)
    try {
        if (size != null) {
            val header = ImageDecoder.createSource(src).header()
            if (size != header.size) return importResized(src, header, size)
        }
        val img = ImageDecoder.createSource(src).decodeImage { _, s ->
            if (size == null) fitted(s).also { if (it != s) throw TooLarge(s, it) }
        }
        val bmp = if (img.config != Bitmap.Config.RGBA_F16) img else (img.copy(Bitmap.Config.ARGB_8888, false) ?: throw OutOfMemoryError()).also { img.recycle() }
        return if (bmp === img) Layer(stage(src, resolver.getType(uri)), w = bmp.width, h = bmp.height) to bmp
        else writeLayer(bmp, Rect(0, 0, bmp.width, bmp.height))
    } finally { src.delete() }
}

internal fun ProjectStore.scratch(resolver: ContentResolver, uri: Uri): File {
    val file = File.createTempFile("import_", ".tmp", cacheDir)
    try {
        val limit = minOf(2L shl 30, storage.getAllocatableBytes(storage.getUuidForPath(cacheDir)) / 2)
        (resolver.openInputStream(uri) ?: throw IOException("Cannot open import")).use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(IO_BUFFER)
                var size = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > limit) throw IOException("Import exceeds cache limit")
                    out.write(buffer, 0, n)
                }
            }
        }
        return file
    } catch (e: Throwable) {
        file.delete()
        throw e
    }
}
