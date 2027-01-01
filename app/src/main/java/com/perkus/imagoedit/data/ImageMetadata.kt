package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.DataInputStream
import java.io.IOException
import kotlin.math.roundToInt

private fun density(x: Double, y: Double): String? {
    if (x !in 0.01..1e8 || y !in 0.01..1e8) return null
    return if (x == y) "${x.roundToInt()} ppi" else "${x.roundToInt()} × ${y.roundToInt()} ppi"
}

internal fun Bitmap?.hasImageGainmap() = Build.VERSION.SDK_INT >= 34 && this?.hasGainmap() == true

internal fun ProjectTree.Entry.fileFacts(bitmap: Bitmap?, onComplete: ((ImageFacts) -> Unit)? = null): ImageFacts {
    val header = source().header()
    val format = header.mime.substringAfter('/').uppercase()
    val bytes = totalBytes()
    var facts = ImageFacts(format, bytes, header.size.width, header.size.height,
        alpha = bitmap?.hasAlpha()).withSpace(header.colorSpace)
    var complete = true
    try {
        DataInputStream(input().buffered()).use { input ->
            facts = when (format) {
                "JPEG" -> input.jpeg(facts)
                "PNG" -> input.png(facts.copy(compression = "Lossless"))
                "WEBP" -> input.webp(facts)
                "GIF" -> input.gif(facts.copy(compression = "Lossless"))
                "AVIF", "HEIC", "HEIF" -> input.isoImage(facts, bytes)
                "BMP", "X-MS-BMP" -> {
                    input.skipFully(14)
                    val headerSize = Integer.reverseBytes(input.readInt())
                    input.skipFully(if (headerSize == 12) 6 else 10)
                    val depth = input.le16()
                    val indexed = depth in 1..8
                    val compression = when (if (headerSize >= 40) input.le32() else 0L) {
                        0L, 3L, 6L -> "Uncompressed"
                        1L, 2L, 5L -> "Lossless"
                        4L -> "Lossy"
                        else -> null
                    }
                    var ppi: String? = null
                    if (headerSize >= 40) {
                        input.skipFully(4)
                        ppi = density(input.le32() * 0.0254, input.le32() * 0.0254)
                    }
                    facts.copy(format = "BMP", compression = compression, model = if (indexed) "indexed" else "RGB",
                        bits = if (depth in 24..32) 8 else depth.takeIf { indexed }, channel = "uint", exif = false, density = ppi)
                }
                else -> facts
            }
        }
    } catch (_: IOException) { complete = false }
    if (bitmap.hasImageGainmap()) facts = facts.copy(range = "HDR")
    if (facts.exif != false) {
        try {
            val exif = input().use { ExifInterface(it) }
            val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0).takeIf { it in 1..8 }
            val scale = when (exif.getAttributeInt(ExifInterface.TAG_RESOLUTION_UNIT, 2)) {
                2 -> 1.0
                3 -> 2.54
                else -> 0.0
            }
            val ppi = density(exif.getAttributeDouble(ExifInterface.TAG_X_RESOLUTION, 0.0) * scale,
                exif.getAttributeDouble(ExifInterface.TAG_Y_RESOLUTION, 0.0) * scale)
            facts = facts.copy(orientation = orientation, density = ppi ?: facts.density,
                exif = facts.exif ?: (orientation != null || ppi != null || exif.hasAttribute(ExifInterface.TAG_MAKE)
                    || exif.hasAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)))
        } catch (_: IOException) { return facts.copy(exif = null) }
    }
    if (complete) onComplete?.invoke(facts)
    return facts
}

private fun DataInputStream.skipFully(count: Long) {
    var left = count
    while (left > 0) {
        val n = skip(left)
        if (n == 0L) readUnsignedByte()
        left -= maxOf(1L, n)
    }
}

private fun DataInputStream.tag(n: Int) = String(ByteArray(n).also { readFully(it) }, Charsets.US_ASCII)
private fun DataInputStream.le16() = readUnsignedByte() or (readUnsignedByte() shl 8)
private fun DataInputStream.le32() = Integer.reverseBytes(readInt()).toLong() and 0xffffffffL

private fun DataInputStream.isoImage(base: ImageFacts, size: Long): ImageFacts {
    var info = base.copy(channel = "uint")
    var codec = false
    var boxesLeft = 4096
    fun boxes(length: Long, parent: String) {
        var left = length
        while (left >= 8 && --boxesLeft > 0) {
            val shortSize = readInt().toLong() and 0xffffffffL
            val type = tag(4)
            val header = if (shortSize == 1L) 16 else 8
            val total = when (shortSize) { 0L -> left; 1L -> readLong(); else -> shortSize }
            if (total < header || total > left) throw IOException("Invalid image box")
            left -= total
            val n = total - header
            val used = when {
                type == "meta" && parent == "" && n >= 4 -> {
                    skipFully(4)
                    info = info.copy(icc = false, exif = false)
                    boxes(n - 4, type)
                    return
                }
                type == "iprp" && parent == "meta" || type == "ipco" && parent == "iprp" -> {
                    boxes(n, type)
                    continue
                }
                type == "iinf" && parent == "meta" && n >= 8 -> {
                    val prefix = if (readUnsignedByte() == 0) 6L else 8L
                    skipFully(prefix - 1)
                    boxes(n - prefix, type)
                    continue
                }
                type == "infe" && parent == "iinf" && n >= 12 -> {
                    val version = readUnsignedByte()
                    val offset = if (version == 3) 10 else 8
                    if (version in 2..3 && n >= offset + 4) {
                        skipFully(offset - 1L)
                        if (tag(4) == "Exif") info = info.copy(exif = true)
                        offset + 4
                    } else 1
                }
                parent != "ipco" -> 0
                type == "colr" && n >= 4 -> {
                    when (tag(4)) {
                        "prof", "rICC" -> info = info.copy(icc = true)
                        "nclx" -> if (n >= 11) {
                            skipFully(2)
                            val transfer = readUnsignedShort()
                            if (transfer == 16 || transfer == 18) info = info.copy(range = "HDR", transfer = if (transfer == 16) "PQ" else "HLG")
                            skipFully(n - 8)
                            continue
                        }
                    }
                    4
                }
                type == "pixi" && n >= 6 && info.bits == null -> {
                    skipFully(5)
                    info = info.copy(bits = readUnsignedByte())
                    6
                }
                type == "auxC" && n >= 5 -> {
                    skipFully(4)
                    val count = minOf(n - 4, 96).toInt()
                    val aux = tag(count).substringBefore('\u0000')
                    if (aux.endsWith(":alpha") || aux.endsWith("auxid:1")) info = info.copy(alpha = true)
                    4 + count
                }
                !codec && (type == "av1C" && n >= 3 || type == "hvcC" && n >= 18) -> {
                    val av1 = type == "av1C"
                    skipFully(if (av1) 2 else 16)
                    val flags = readUnsignedByte()
                    val chroma = if (av1) when {
                        flags and 16 != 0 -> 0
                        flags and 8 == 0 -> 3
                        flags and 4 == 0 -> 2
                        else -> 1
                    } else flags and 3
                    val bits = if (!av1) 8 + (readUnsignedByte() and 7)
                        else if (flags and 64 == 0) 8 else if (flags and 32 == 0) 10 else 12
                    info = info.copy(bits = bits, model = if (chroma == 0) "gray" else "YCbCr",
                        sampling = when (chroma) { 1 -> "4:2:0"; 2 -> "4:2:2"; 3 -> "4:4:4"; else -> null })
                    codec = chroma != 0
                    if (av1) 3 else 18
                }
                else -> 0
            }
            skipFully(n - used)
        }
        skipFully(left)
    }
    boxes(size, "")
    return info
}

private fun DataInputStream.jpeg(base: ImageFacts): ImageFacts {
    skipFully(2)
    var info = base.copy(alpha = false, channel = "uint", icc = false, exif = false)
    while (readUnsignedByte() == 0xff) {
        var marker = readUnsignedByte()
        while (marker == 0xff) marker = readUnsignedByte()
        if (marker == 0xda || marker == 0xd9) break
        val length = readUnsignedShort() - 2
        if (length < 0) break
        val bytes = ByteArray(minOf(length, 18))
        readFully(bytes)
        skipFully((length - bytes.size).toLong())
        fun u(i: Int) = bytes[i].toInt() and 255
        fun word(i: Int) = u(i) * 256 + u(i + 1)
        when (marker) {
            0xe0 -> if (length >= 12 && String(bytes, 0, 5, Charsets.US_ASCII) == "JFIF\u0000") {
                val k = when (u(7)) { 1 -> 1.0; 2 -> 2.54; else -> 0.0 }
                info = info.copy(density = density(word(8) * k, word(10) * k))
            }
            0xe1 -> if (length >= 6 && String(bytes, 0, 6, Charsets.US_ASCII) == "Exif\u0000\u0000") info = info.copy(exif = true)
            0xe2 -> if (length >= 12 && String(bytes, 0, 12, Charsets.US_ASCII) == "ICC_PROFILE\u0000") info = info.copy(icc = true)
            in 0xc0..0xcf -> if (marker != 0xc4 && marker != 0xc8 && marker != 0xcc && length >= 6 && length >= 6 + 3 * u(5)) {
                val channels = u(5)
                val model = when (channels) {
                    1 -> "gray"
                    3 -> if (u(6) == 82 && u(9) == 71 && u(12) == 66) "RGB" else "YCbCr"
                    4 -> "CMYK"
                    else -> null
                }
                val sampling = if (model == "YCbCr" && u(10) == u(13)) when {
                    u(7) == u(10) -> "4:4:4"
                    u(10) != 0x11 -> null
                    else -> when (u(7)) { 0x22 -> "4:2:0"; 0x21 -> "4:2:2"; 0x12 -> "4:4:0"; 0x41 -> "4:1:1"; else -> null }
                } else null
                val lossless = marker and 3 == 3
                info = info.copy(bits = u(0), model = model, sampling = sampling, compression = if (lossless) "Lossless" else "Lossy")
            }
        }
    }
    return info
}

private fun DataInputStream.png(base: ImageFacts): ImageFacts {
    skipFully(8)
    var info = base.copy(channel = "uint", icc = false, exif = false)
    while (true) {
        val length = readInt()
        val type = tag(4)
        if (length < 0 || type == "IEND") return info
        val used = when {
            type == "IHDR" && length == 13 -> {
                skipFully(8)
                val bits = readUnsignedByte()
                val mode = readUnsignedByte()
                val model = when (mode) { 0, 4 -> "gray"; 3 -> "indexed"; else -> "RGB" }
                val alpha = mode == 4 || mode == 6
                info = info.copy(bits = bits, model = model, alpha = alpha, alphaType = if (alpha) "straight" else null)
                10
            }
            type == "pHYs" && length == 9 -> {
                val ppi = density(readInt() * 0.0254, readInt() * 0.0254)
                if (readUnsignedByte() == 1) info = info.copy(density = ppi)
                9
            }
            type == "gAMA" && length == 4 -> {
                val gamma = readInt()
                if (gamma > 0 && info.transfer == null) info = info.copy(transfer = "γ ${100000.0 / gamma}")
                4
            }
            else -> {
                info = when (type) {
                    "tRNS" -> info.copy(alpha = true, alphaType = if (info.model == "indexed") "indexed" else "key")
                    "iCCP" -> info.copy(icc = true)
                    "eXIf" -> info.copy(exif = true)
                    else -> info
                }
                0
            }
        }
        skipFully(length.toLong() - used + 4)
    }
}

private fun DataInputStream.webp(base: ImageFacts): ImageFacts {
    skipFully(12)
    var info = base.copy(channel = "uint", bits = 8, exif = false, icc = false)
    while (true) {
        val type = tag(4)
        val n = le32()
        when (type) {
            "VP8X" -> {
                val flags = readUnsignedByte()
                info = info.copy(icc = flags and 32 != 0, exif = flags and 8 != 0, alpha = flags and 16 != 0,
                    alphaType = if (flags and 16 != 0) "straight" else null)
                if (flags and 2 != 0) return info
                skipFully(n - 1 + n % 2)
            }
            "VP8 " -> return info.copy(model = "YCbCr", compression = "Lossy", sampling = "4:2:0", alpha = info.alpha ?: false)
            "VP8L" -> {
                readUnsignedByte()
                val alpha = le32() and (1L shl 28) != 0L
                return info.copy(model = "RGB", compression = "Lossless", alpha = alpha, alphaType = if (alpha) "straight" else null)
            }
            else -> skipFully(n + n % 2)
        }
    }
}

private fun DataInputStream.gif(base: ImageFacts): ImageFacts {
    skipFully(10)
    fun depth(flags: Int) = if (flags and 128 == 0) null else (flags and 7) + 1
    var bits = depth(readUnsignedByte())
    skipFully(2L + (bits?.let { 3L shl it } ?: 0L))
    var alpha = false
    while (true) {
        when (readUnsignedByte()) {
            0x21 -> {
                val control = readUnsignedByte() == 0xf9
                while (true) {
                    val length = readUnsignedByte()
                    if (length == 0) break
                    if (control) alpha = readUnsignedByte() and 1 != 0
                    skipFully(length.toLong() - if (control) 1 else 0)
                }
            }
            0x2c -> {
                skipFully(8)
                bits = depth(readUnsignedByte()) ?: bits
                break
            }
            else -> break
        }
    }
    return base.copy(model = "indexed", bits = bits, channel = "uint",
        alpha = alpha, alphaType = if (alpha) "key" else null, exif = false)
}
