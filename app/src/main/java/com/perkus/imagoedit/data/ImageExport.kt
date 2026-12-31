package com.perkus.imagoedit.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.PorterDuff
import android.content.ContentValues
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.webkit.MimeTypeMap
import android.os.Environment
import androidx.annotation.Keep
import androidx.core.graphics.createBitmap
import com.radzivon.bartoshyk.avif.coder.AvSpeed
import com.radzivon.bartoshyk.avif.coder.AvifChromaSubsampling
import com.radzivon.bartoshyk.avif.coder.AvifEncodingOptions
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreciseMode
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

const val EXPORT_MIN_QUALITY = 10 // %
private const val EXPORT_DIR = "ImagoEdit"
val EXPORT_PATH = "${Environment.DIRECTORY_PICTURES}/$EXPORT_DIR"
private val BAD_NAME_CHARS = Regex("[\\\\/:*?\"<>|]")

/** Labels are proper names, not localized */
enum class ExportFormat(val label: String, val ext: String, val mime: String, val hasQuality: Boolean = true) {
    JPEG("JPEG", "jpg", "image/jpeg"), PNG("PNG", "png", "image/png", false), WEBP("WebP", "webp", "image/webp"), AVIF("AVIF", "avif", "image/avif"),
    PSD("PSD", "psd", "image/vnd.adobe.photoshop", false)
}

/** AVIF is always lossy: avif-coder's lossless mode writes a YCgCo matrix Samsung's decoder can't open. [fullChroma] — 4:4:4 for JPEG and AVIF, below 100% 4:2:0 */
data class ExportSettings(val format: ExportFormat = ExportFormat.PNG, val quality: Int = 100) {
    val lossless get() = !format.hasQuality || (format == ExportFormat.WEBP && quality == 100)
    val fullChroma get() = quality == 100
}

data class PublishedExport(val uri: Uri, val displayName: String)
class ExportError(val format: ExportFormat, cause: Throwable) : RuntimeException(cause)

/** [first] — bottom visible layer: its color space goes into the file */
internal fun Project.canvasBitmap(first: Bitmap?) = createBitmap(width, height, Bitmap.Config.ARGB_8888, true, first?.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB))

private fun Bitmap.isFullyOpaque(): Boolean {
    val row = IntArray(width)
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        for (v in row) if ((v ushr 24) != 0xFF) return false
    }
    return true
}

private fun ProjectStore.composite(p: Project, fmt: ExportFormat): Bitmap {
    val paints = MaskPaints() // integer offsets: 1:1 copy
    var out: Bitmap? = null
    try {
        p.layers.filter { it.visible && it.hasImage }.forEach { l ->
            // One layer at a time from its files: peak memory = canvas + one layer with its mask and patch
            val bmp = l.file?.let { decodeLayer(p, l) }
            var mask: LayerMask? = null
            var patch: Tiles? = null
            try {
                mask = readMask(p, l)
                patch = readPatch(p, l, bmp)
                Canvas(out ?: p.canvasBitmap(bmp).also { out = it }).drawLayer(l, bmp, mask, patch, paints)
            } finally { bmp?.recycle(); mask?.recycle(); patch?.recycle() }
        }
        return (out ?: p.canvasBitmap(null)).apply {
            // JPEG's white goes under the result: blend modes see only the layers below
            if (fmt == ExportFormat.JPEG) Canvas(this).drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER)
            // No transparent px → no alpha in the file. Checked by px: hasAlpha is always true for baked layers
            if (fmt == ExportFormat.JPEG || isFullyOpaque()) setHasAlpha(false)
        }
    } catch (e: Throwable) {
        out?.recycle()
        throw e
    }
}

/** WebP defaults to sRGB without ICC and recycles the bitmap after copying its pixels. */
@Keep
private object Encoders {
    init { System.loadLibrary("imagoedit") }
    external fun jpeg(bitmap: Bitmap, quality: Int, fullChroma: Boolean, icc: ByteArray, fd: Int)
    external fun webp(bitmap: Bitmap, quality: Int, lossless: Boolean, icc: ByteArray?, fd: Int)
}

private fun Bitmap.writeExportPng(out: OutputStream) {
    val srgb = colorSpace?.isSrgb == true
    val header = ByteBuffer.allocate(8)
    var remaining = 8L // PNG signature, then chunk payload + CRC
    var keep = true
    var type = ""
    writePng(object : OutputStream() {
        private val single = ByteArray(1)
        override fun write(b: Int) {
            single[0] = b.toByte()
            write(single, 0, 1)
        }

        override fun write(bytes: ByteArray, off: Int, len: Int) {
            var pos = off
            val end = off + len
            while (pos < end) {
                if (remaining == 0L) {
                    val n = minOf(header.remaining(), end - pos)
                    header.put(bytes, pos, n)
                    pos += n
                    if (header.hasRemaining()) return
                    remaining = header.getInt(0).toLong() + 4
                    if (remaining < 4) throw IOException("Invalid PNG chunk length")
                    type = if (header.getInt(4) == 0x49444154) "IDAT" else String(header.array(), 4, 4, Charsets.US_ASCII)
                    keep = when (type) {
                        "IHDR", "PLTE", "tRNS", "IDAT", "IEND" -> true
                        "iCCP", "gAMA", "cHRM", "cICP", "mDCV", "cLLI" -> !srgb
                        else -> false
                    }
                    if (keep) out.write(header.array())
                    header.clear()
                }
                val n = minOf(remaining, (end - pos).toLong()).toInt()
                if (keep) out.write(bytes, pos, n)
                pos += n
                remaining -= n
                if (remaining == 0L && srgb && type == "IHDR") {
                    // sRGB, perceptual intent, CRC
                    out.write(ByteBuffer.allocate(13).putInt(1).putInt(0x73524742).put(0).putInt(0xAECE1CE9.toInt()).array())
                }
            }
        }
    })
    if (type != "IEND" || remaining != 0L || header.position() != 0) throw IOException("Incomplete PNG")
}

/** Matrix/TRC ICC v4 profile, built like Skia's. The canvas space is RGB with a parametric curve: createBitmap requires it */
internal fun Bitmap.icc(): ByteArray {
    val cs = colorSpace as ColorSpace.Rgb
    fun ByteBuffer.fixed(vararg v: Double) = apply { v.forEach { putInt((it * 65536).roundToInt()) } } // s15Fixed16
    fun tag(type: String, size: Int, body: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(size).put(type.toByteArray()).putInt(0).apply(body).array()
    fun text(s: String) = tag("mluc", 28 + 2 * s.length) { putInt(1).putInt(12).put("enUS".toByteArray()).putInt(2 * s.length).putInt(28).put(s.toByteArray(Charsets.UTF_16BE)) }
    fun xyz(vararg v: Double) = tag("XYZ ", 20) { fixed(*v) }
    val d50 = doubleArrayOf(0.9642, 1.0, 0.8249)
    val m = (ColorSpace.adapt(cs, ColorSpace.ILLUMINANT_D50) as ColorSpace.Rgb).transform.map { it.toDouble() } // RGB → XYZ D50, by columns
    val t = cs.transferParameters!!
    val trc = tag("para", 40) { putShort(4).putShort(0).fixed(t.g, t.a, t.b, t.c, t.d, t.e, t.f) }
    val tags = listOf("desc" to text(cs.name), "cprt" to text("CC0"), "wtpt" to xyz(*d50),
        "rXYZ" to xyz(m[0], m[1], m[2]), "gXYZ" to xyz(m[3], m[4], m[5]), "bXYZ" to xyz(m[6], m[7], m[8]), "rTRC" to trc, "gTRC" to trc, "bTRC" to trc)
    val data = tags.map { it.second }.distinct() // the three curves share one copy
    val offsets = data.runningFold(128 + 4 + 12 * tags.size) { o, d -> o + ((d.size + 3) and 3.inv()) } // 4-byte aligned
    return ByteBuffer.allocate(offsets.last()).apply {
        putInt(offsets.last()).putInt(0).putInt(0x04300000).put("mntrRGB XYZ ".toByteArray()).putShort(2026).putShort(1).putShort(1)
        position(36); put("acsp".toByteArray())
        position(68); fixed(*d50)
        position(128); putInt(tags.size)
        tags.forEach { pair -> put(pair.first.toByteArray()).putInt(offsets[data.indexOf(pair.second)]).putInt(pair.second.size) }
        data.forEachIndexed { i, d -> position(offsets[i]); put(d) }
    }.array()
}

fun ProjectStore.exportImage(ctx: Context, p: Project, s: ExportSettings, checkActive: () -> Unit): PublishedExport = try {
    checkActive()
    val resolver = ctx.contentResolver
    val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val fmt = s.format
    val base = p.name.replace(BAD_NAME_CHARS, "_").trim().trimStart('.').ifEmpty { "export" }
    val mime = if (fmt == ExportFormat.PSD && MimeTypeMap.getSingleton().getMimeTypeFromExtension("psd") == "image/x-photoshop")
        "image/x-photoshop" else fmt.mime
    val values = ContentValues().apply {
        put(MediaColumns.DISPLAY_NAME, "$base.${fmt.ext}")
        put(MediaColumns.MIME_TYPE, mime)
        put(MediaColumns.RELATIVE_PATH, "$EXPORT_PATH/")
        put(MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(collection, values) ?: throw IOException(EXPORT_PATH)
    val id = ContentUris.parseId(uri)
    check(id > 0 && ContentUris.withAppendedId(collection, id) == uri)
    fun inspect(pending: Int): String {
        val fields = arrayOf(MediaColumns.DISPLAY_NAME, MediaColumns.RELATIVE_PATH, MediaColumns.IS_PENDING, MediaColumns.MIME_TYPE)
        return resolver.query(uri, fields, null, null, null)?.use { c ->
            check(c.moveToFirst() && c.count == 1 && c.getInt(2) == pending)
            val name = c.getString(0)
            if (c.getString(1) != "$EXPORT_PATH/" || !name.endsWith(".${fmt.ext}", true) || c.getString(3) != mime)
                throw IOException("$EXPORT_PATH/$name")
            name
        } ?: throw IOException(EXPORT_PATH)
    }

    var published = false
    try {
        inspect(1)
        val bmp = if (fmt == ExportFormat.PSD) null else composite(p, fmt)
        try {
            checkActive()
            if (fmt == ExportFormat.JPEG || fmt == ExportFormat.WEBP) {
                val pixels = checkNotNull(bmp)
                (resolver.openFileDescriptor(uri, "w") ?: throw IOException(EXPORT_PATH)).use { fd ->
                    if (fmt == ExportFormat.JPEG) Encoders.jpeg(pixels, s.quality, s.fullChroma, pixels.icc(), fd.fd)
                    else Encoders.webp(pixels, s.quality, s.lossless, if (pixels.colorSpace?.isSrgb == true) null else pixels.icc(), fd.fd)
                }
            } else {
                (resolver.openOutputStream(uri, "w") ?: throw IOException(EXPORT_PATH)).buffered(IO_BUFFER).use { out ->
                    when (fmt) {
                        ExportFormat.PSD -> writePsd(p, out, ctx.cacheDir)
                        ExportFormat.PNG -> checkNotNull(bmp).writeExportPng(out)
                        ExportFormat.AVIF -> out.write(Coder().encodeAvif(checkNotNull(bmp), options = AvifEncodingOptions(
                            quality = s.quality, preciseMode = PreciseMode.LOSSY, speed = AvSpeed.SLOW,
                            chromaSubsampling = if (s.fullChroma) AvifChromaSubsampling.YUV444 else AvifChromaSubsampling.AUTO
                        )).also { check(it.isNotEmpty()) })
                    }
                }
            }
        } finally { bmp?.recycle() }
        checkActive()
        val publish = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
        if (resolver.update(uri, publish, null, null) != 1) throw IOException(EXPORT_PATH)
        published = true
        PublishedExport(uri, inspect(0))
    } catch (e: Throwable) {
        if (!published) runCatching { check(resolver.delete(uri, "${MediaColumns.IS_PENDING} = 1", null) == 1) }
            .onFailure { e.addSuppressed(it) }
        throw e
    }
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Throwable) {
    throw ExportError(s.format, e)
}
