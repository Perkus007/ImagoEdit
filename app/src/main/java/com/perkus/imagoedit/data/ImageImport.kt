package com.perkus.imagoedit.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace.Rgb
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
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

internal class ImportSpaceExceeded : IOException("Import exceeds cache limit")

/** An import over the canvas limits: [size] as is, [fit] reduced; imported only once the user agrees */
class TooLarge(val size: Size, val fit: Size) : RuntimeException()

/** A new layer awaiting placement at [index]. [rest] is the layer below after a cut and its new rasters. */
class PendingImage(val layer: Layer, val bitmap: Bitmap, val index: Int, val rest: Pair<Layer, List<Tiles>>? = null) {
    val isCut get() = rest != null
    val start = ContentTransform.initial(contentBox(bitmap, bitmap.width, bitmap.height).oriented(layer.orient), layer.x, layer.y, layer.w, layer.h)
}

/** EXIF orientation applied; [header] may set a target size */
fun ImageDecoder.Source.decodeImage(mutable: Boolean = false,
    header: (ImageDecoder, Size) -> Unit = { _, _ -> }): Bitmap =
    ImageDecoder.decodeBitmap(this) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.isMutableRequired = mutable
        header(d, info.size)
    }

internal fun Size.fitScale() = minOf(1.0, MAX_SIDE.toDouble() / maxOf(width, height), sqrt(MAX_PIXELS.toDouble() / (width.toLong() * height)))

internal fun Size.scaled(k: Double): Size {
    // + 1e-6: the limiting side gets MAX_SIDE exactly despite rounding in k
    val fit = if (k == 1.0) this else Size((width * k + 1e-6).toInt(), (height * k + 1e-6).toInt())
    if (minOf(fit.width, fit.height) < MIN_SIDE) throw BadImageSize(width, height)
    return fit
}

fun fitted(s: Size) = s.scaled(s.fitScale())

internal fun Layer.centered(width: Int, height: Int) = copy(x = (width - w) / 2, y = (height - h) / 2)

internal fun ContentResolver.displayName(uri: Uri) = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
    if (c.moveToFirst()) c.getString(0) else null
} ?: uri.lastPathSegment?.substringAfterLast('/')

internal class ImageHeader(info: ImageDecoder.ImageInfo) : RuntimeException() {
    val size = info.size
    val mime = info.mimeType
    val colorSpace = info.colorSpace
    val standard8Bit = (mime == "image/jpeg" || mime == "image/webp") && colorSpace?.isSrgb == true
}

/** Only the header is read (decoding stops there): the size, EXIF orientation applied */
internal fun ImageDecoder.Source.header(): ImageHeader = try {
    ImageDecoder.decodeBitmap(this) { _, info, _ -> throw ImageHeader(info) }
    throw IllegalStateException()
} catch (h: ImageHeader) {
    h
}

internal fun ContentResolver.imageHeader(uri: Uri) = ImageDecoder.createSource(this, uri).header()

fun ContentResolver.imageSize(uri: Uri): Size = imageHeader(uri).size

private fun ProjectStore.importResized(src: File, header: ImageHeader, target: Size, available: Long): Pair<Layer, Bitmap> {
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
        // Full decode may hold F16 and its ARGB copy together. Regions decode directly to ARGB.
        val scratch = available - 4L * width * height - 32L * (original.width.toLong() + original.height)
        if (original.width.toLong() * sourceRows > scratch / (if (decoder == null && !header.standard8Bit) 12 else 4)) throw OutOfMemoryError()
        val band = if (decoder == null) height else ((sourceRows - 2 * radius) / dy).toInt().coerceIn(1, height)
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = header.colorSpace as? Rgb
        }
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
fun ProjectStore.importImage(resolver: ContentResolver, uri: Uri, size: Size?, original: Size? = null, available: Long = Long.MAX_VALUE): Pair<Layer, Bitmap> {
    val src = scratch(resolver, uri)
    try {
        lateinit var mime: String
        val img = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(src)) { decoder, info, _ ->
                mime = info.mimeType
                val s = info.size
                if (original != null && s != original) throw IOException("Image dimensions changed")
                if (size == null) fitted(s).also { if (it != s) throw TooLarge(s, it) }
                else if (size != s) throw ImageHeader(info)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (h: ImageHeader) {
            return importResized(src, h, checkNotNull(size), available)
        }
        val bmp = img.argbPixels(recycleSource = true)
        try {
            if (bmp !== img) return writeLayer(bmp, Rect(0, 0, bmp.width, bmp.height))
            return Layer(stage(src, mime), w = bmp.width, h = bmp.height, profile = bmp.rgb.stored) to bmp
        } catch (e: Throwable) {
            bmp.recycle()
            throw e
        }
    } finally { src.delete() }
}

internal fun ProjectStore.scratch(resolver: ContentResolver, uri: Uri): File {
    val file = File.createTempFile("import_", ".tmp", cacheDir)
    try {
        val space = storage.getAllocatableBytes(storage.getUuidForPath(cacheDir)) / 2
        (resolver.openInputStream(uri) ?: throw IOException("Cannot open import")).use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(IO_BUFFER)
                var size = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > space) throw ImportSpaceExceeded()
                    if (size > (2L shl 30)) throw IOException("Import exceeds cache limit")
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
