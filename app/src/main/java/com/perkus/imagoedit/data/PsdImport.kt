package com.perkus.imagoedit.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ColorSpace.Rgb
import android.graphics.Rect
import android.net.Uri
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.roundToInt

class BadPsdSize(val width: Int, val height: Int) : RuntimeException()

internal class ImportedPsd(
    val project: Project,
    val bitmaps: List<Bitmap?>,
    val tiles: List<Tiles>,
    val suggestedName: String?
)

private const val MODE_BITMAP = 0
private const val MODE_GRAYSCALE = 1
private const val MODE_INDEXED = 2
private const val MODE_RGB = 3
private const val MODE_CMYK = 4
private const val MODE_DUOTONE = 8
private const val MODE_LAB = 9

private fun Rgb.encodingTable(): IntArray {
    val encode = oetf
    return IntArray(4096) { (encode.applyAsDouble(it / 4095.0) * 255).roundToInt().coerceIn(0, 255) }
}

private val SRGB_LUT = srgb.encodingTable()

private fun String.toBlend(): Blend = when (this) {
    "dark" -> Blend.DARKEN
    "mul " -> Blend.MULTIPLY
    "lite" -> Blend.LIGHTEN
    "scrn" -> Blend.SCREEN
    "over" -> Blend.OVERLAY
    "sLit" -> Blend.SOFT_LIGHT
    "diff" -> Blend.DIFFERENCE
    "smud" -> Blend.EXCLUSION
    "colr" -> Blend.COLOR
    else -> Blend.NORMAL
}

private fun checkPsdSize(w: Long, h: Long, checkMin: Boolean = true) {
    if ((checkMin && (w < MIN_SIDE || h < MIN_SIDE)) || w > MAX_SIDE || h > MAX_SIDE || w * h > MAX_PIXELS) {
        throw BadPsdSize(w.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), h.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}

private fun baseChannelCount(mode: Int): Int = when (mode) {
    MODE_BITMAP, MODE_GRAYSCALE, MODE_INDEXED, MODE_DUOTONE -> 1
    MODE_RGB, MODE_LAB -> 3
    MODE_CMYK -> 4
    else -> throw IOException("Unsupported PSD color mode: $mode")
}

private fun bytesPerRow(width: Int, depth: Int): Int = when (depth) {
    1 -> (width + 7) ushr 3
    8 -> width
    16 -> width shl 1
    32 -> width shl 2
    else -> throw IOException("Unsupported PSD depth: $depth")
}

private fun sample8(buf: ByteArray, x: Int, depth: Int, encode: IntArray? = null): Int = when (depth) {
    1 -> if (((buf[x ushr 3].toInt() ushr (7 - (x and 7))) and 1) == 0) 255 else 0
    8 -> buf[x].toInt() and 0xFF
    16 -> {
        val o = x shl 1
        val v = ((buf[o].toInt() and 0xFF) shl 8) or (buf[o + 1].toInt() and 0xFF)
        (v * 255 + 32768) / 65535
    }
    32 -> {
        val o = x shl 2
        val bits = ((buf[o].toInt() and 0xFF) shl 24) or
                ((buf[o + 1].toInt() and 0xFF) shl 16) or
                ((buf[o + 2].toInt() and 0xFF) shl 8) or
                (buf[o + 3].toInt() and 0xFF)
        val f = Float.fromBits(bits)
        val v = if (f.isNaN()) 0f else f.coerceIn(0f, 1f)
        encode?.get((v * 4095f).roundToInt()) ?: (v * 255f).roundToInt()
    }
    else -> 0
}

private fun labToRgb(l8: Int, a8: Int, b8: Int): Int {
    val fy = (l8 * 100f / 255f + 16f) / 116f
    val fx = (a8 - 128f) / 500f + fy
    val fz = fy - (b8 - 128f) / 200f
    fun invF(t: Float) = if (t > 6f / 29f) t * t * t else (t - 4f / 29f) * (108f / 841f)
    val x = 0.96422f * invF(fx)
    val y = invF(fy)
    val z = 0.82521f * invF(fz)
    fun toSrgb(u: Float): Int {
        val c = u.coerceIn(0f, 1f)
        return SRGB_LUT[(c * 4095f).roundToInt()]
    }
    val r = toSrgb(3.133856f * x - 1.6168667f * y - 0.4906146f * z)
    val g = toSrgb(-0.9787684f * x + 1.9161415f * y + 0.0334540f * z)
    val b = toSrgb(0.0719453f * x - 0.2289914f * y + 1.4052427f * z)
    return (r shl 16) or (g shl 8) or b
}

private class StreamReader(file: File, private val length: Long) : Closeable {
    private val inp = BufferedInputStream(FileInputStream(file), IO_BUFFER)
    private val data = DataInputStream(inp)
    var pos = 0L
        private set

    private fun advance(n: Long) {
        if (n < 0L || pos + n > length) throw EOFException("Unexpected end of PSD file")
        pos += n
    }

    fun readUByte(): Int {
        advance(1L)
        return data.readUnsignedByte()
    }

    fun readShort(): Short {
        advance(2L)
        return data.readShort()
    }

    fun readUShort(): Int {
        advance(2L)
        return data.readUnsignedShort()
    }

    fun readInt(): Int {
        advance(4L)
        return data.readInt()
    }

    fun readUInt32(): Long = readInt().toLong() and 0xFFFFFFFFL

    fun readBytes(n: Int): ByteArray {
        advance(n.toLong())
        return ByteArray(n).also { data.readFully(it) }
    }

    fun readTag4(): String = String(readBytes(4), Charsets.US_ASCII)

    fun skipExact(n: Long) {
        if (n < 0L || pos + n > length) throw EOFException("Unexpected end of PSD file")
        var left = n
        while (left > 0L) {
            val s = inp.skip(left)
            if (s > 0L) {
                left -= s
                pos += s
            } else {
                if (inp.read() == -1) throw EOFException("Unexpected end of PSD file")
                left--
                pos++
            }
        }
    }

    fun forEachTaggedBlock(end: Long, onBlock: (key: String, len: Long, blockEnd: Long) -> Boolean) {
        while (pos < end) {
            var b = readUByte()
            while (b == 0 && pos < end) b = readUByte()
            if (b == 0 || pos + 11L > end) break
            val sig = buildString(4) {
                append(b.toChar())
                repeat(3) { append(readUByte().toChar()) }
            }
            if (sig != "8BIM" && sig != "8B64") break
            val key = readTag4()
            val blockLen = readUInt32()
            val blockEnd = pos + blockLen
            if (blockEnd > end) throw IOException("Invalid PSD tagged block length")
            if (!onBlock(key, blockLen, blockEnd)) break
            skipExact(blockEnd - pos)
        }
    }

    override fun close() = data.close()
}

private class PsdChannelInfo(val id: Int, val dataLength: Long, var offset: Long = 0L)

private class PsdMaskInfo(
    val top: Int,
    val left: Int,
    val bottom: Int,
    val right: Int,
    val defaultColor: Int,
    val flags: Int
) {
    val w: Long get() = right.toLong() - left.toLong()
    val h: Long get() = bottom.toLong() - top.toLong()
}

private class PsdLayerRecord(
    val origIndex: Int,
    val top: Int,
    val left: Int,
    val bottom: Int,
    val right: Int,
    val channels: List<PsdChannelInfo>,
    val blendKey: String,
    val opacity: Int,
    val clipping: Int,
    val visible: Boolean,
    val mask: PsdMaskInfo?,
    val realMask: PsdMaskInfo?,
    val sectionType: Int?,
    val fillOpacity: Int,
    val lyid: Int?
) {
    val lw: Long get() = right.toLong() - left.toLong()
    val lh: Long get() = bottom.toLong() - top.toLong()
}

private class ChannelRowReader(
    file: File,
    offset: Long,
    dataLength: Long,
    private val width: Int,
    height: Int,
    private val depth: Int,
    compositeCompression: Int? = null,
    compositeRowCounts: IntArray? = null
) : Closeable {
    private val rowBytes = bytesPerRow(width, depth)
    private val fis = FileInputStream(file).apply { channel.position(offset) }
    private val inp = DataInputStream(BufferedInputStream(fis, 16384))
    private val compression: Int
    private val rowCounts: IntArray?
    private var rleBuf: ByteArray? = null
    private var inf: Inflater? = null
    private var inBuf: ByteArray? = null
    private var compLeft = 0L
    private var predTmp: ByteArray? = null
    private var skipBuf: ByteArray? = null
    private var rowIndex = 0

    init {
        try {
            if (compositeCompression != null) {
                compression = compositeCompression
                rowCounts = compositeRowCounts
            } else {
                if (dataLength < 2L) throw IOException("Truncated PSD channel")
                compression = inp.readUnsignedShort()
                rowCounts = if (compression == 1) IntArray(height) { inp.readUnsignedShort() } else null
            }
            when (compression) {
                0 -> Unit
                1 -> rleBuf = ByteArray(rowCounts!!.maxOrNull() ?: 0)
                2, 3 -> {
                    if (compositeCompression != null) throw IOException("Unsupported composite compression: $compression")
                    inf = Inflater()
                    inBuf = ByteArray(16384)
                    compLeft = dataLength - 2L
                    if (compression == 3 && depth == 32) predTmp = ByteArray(rowBytes)
                }
                else -> throw IOException("Unsupported PSD compression: $compression")
            }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    fun readRow(out: ByteArray) {
        when (compression) {
            0 -> inp.readFully(out, 0, rowBytes)
            1 -> {
                val len = rowCounts!![rowIndex++]
                if (len == 0) {
                    out.fill(0, 0, rowBytes)
                    return
                }
                val buf = rleBuf!!
                inp.readFully(buf, 0, len)
                unpackPackBits(buf, len, out, rowBytes)
            }
            2, 3 -> {
                inflateRow(out)
                if (compression == 3) undoPredictor(out)
            }
        }
    }

    fun skipRow() {
        when (compression) {
            0 -> skipFully(rowBytes)
            1 -> skipFully(rowCounts!![rowIndex++])
            2, 3 -> inflateRow(skipBuf ?: ByteArray(rowBytes).also { skipBuf = it })
        }
    }

    private fun skipFully(n: Int) {
        var left = n
        while (left > 0) {
            val s = inp.skipBytes(left)
            if (s > 0) left -= s
            else {
                inp.readByte()
                left--
            }
        }
    }

    private fun inflateRow(out: ByteArray) {
        val inf = inf!!
        val inBuf = inBuf!!
        var filled = 0
        while (filled < rowBytes) {
            if (inf.finished()) throw EOFException("Truncated PSD zlib stream")
            if (inf.needsInput()) {
                if (compLeft <= 0L) throw EOFException("Truncated PSD zlib stream")
                val chunk = minOf(compLeft, inBuf.size.toLong()).toInt()
                inp.readFully(inBuf, 0, chunk)
                compLeft -= chunk
                inf.setInput(inBuf, 0, chunk)
            }
            val n = inf.inflate(out, filled, rowBytes - filled)
            if (n == 0 && inf.needsDictionary()) throw IOException("Unsupported PSD zlib dictionary")
            filled += n
        }
    }

    private fun undoPredictor(row: ByteArray) {
        when (depth) {
            8 -> {
                var acc = 0
                for (x in 0 until width) {
                    acc = (acc + (row[x].toInt() and 0xFF)) and 0xFF
                    row[x] = acc.toByte()
                }
            }
            16 -> {
                var acc = 0
                for (x in 0 until width) {
                    val o = x shl 1
                    val v = ((row[o].toInt() and 0xFF) shl 8) or (row[o + 1].toInt() and 0xFF)
                    acc = (acc + v) and 0xFFFF
                    row[o] = (acc ushr 8).toByte()
                    row[o + 1] = acc.toByte()
                }
            }
            32 -> {
                var acc = 0
                for (i in 0 until rowBytes) {
                    acc = (acc + (row[i].toInt() and 0xFF)) and 0xFF
                    row[i] = acc.toByte()
                }
                val tmp = predTmp!!
                System.arraycopy(row, 0, tmp, 0, rowBytes)
                val w2 = width * 2
                val w3 = width * 3
                for (x in 0 until width) {
                    val o = x shl 2
                    row[o] = tmp[x]
                    row[o + 1] = tmp[width + x]
                    row[o + 2] = tmp[w2 + x]
                    row[o + 3] = tmp[w3 + x]
                }
            }
        }
    }

    override fun close() {
        inf?.end()
        inp.close()
    }
}

private fun unpackPackBits(rle: ByteArray, rleLen: Int, out: ByteArray, rowBytes: Int) {
    var i = 0
    var o = 0
    while (i < rleLen && o < rowBytes) {
        val n = rle[i++].toInt()
        when {
            n >= 0 -> {
                val count = n + 1
                if (i + count > rleLen) throw EOFException("Truncated PSD RLE scanline")
                val copy = minOf(count, rowBytes - o)
                System.arraycopy(rle, i, out, o, copy)
                i += count
                o += copy
            }
            n != -128 -> {
                val count = 1 - n
                if (i >= rleLen) throw EOFException("Truncated PSD RLE scanline")
                val b = rle[i++]
                val fillLen = minOf(count, rowBytes - o)
                out.fill(b, o, o + fillLen)
                o += fillLen
            }
        }
    }
    if (o < rowBytes) out.fill(0, o, rowBytes)
}

private fun parseLayerSection(stream: StreamReader, limitEnd: Long): Pair<Boolean, List<PsdLayerRecord>> {
    val rawCount = stream.readShort()
    val hasCompositeAlpha = rawCount < 0
    val count = abs(rawCount.toInt())
    val records = ArrayList<PsdLayerRecord>(count)
    for (origIndex in 0 until count) {
        val top = stream.readInt()
        val left = stream.readInt()
        val bottom = stream.readInt()
        val right = stream.readInt()
        if (right.toLong() < left.toLong() || bottom.toLong() < top.toLong()) throw IOException("Invalid PSD layer bounds")
        val chCount = stream.readUShort()
        val channels = List(chCount) { PsdChannelInfo(stream.readShort().toInt(), stream.readUInt32()) }
        val blendSig = stream.readTag4()
        if (blendSig != "8BIM" && blendSig != "8B64") throw IOException("Invalid PSD layer signature")
        val blendKey = stream.readTag4()
        val opacity = stream.readUByte()
        val clipping = stream.readUByte()
        val flags = stream.readUByte()
        stream.skipExact(1L)
        val extraLen = stream.readUInt32()
        val extraEnd = stream.pos + extraLen
        if (extraEnd > limitEnd) throw IOException("Invalid PSD layer extra length")

        val maskSize = stream.readUInt32()
        val maskEnd = stream.pos + maskSize
        if (maskEnd > extraEnd) throw IOException("Invalid PSD mask data length")
        var mask: PsdMaskInfo? = null
        var realMask: PsdMaskInfo? = null
        if (maskSize >= 18L) {
            val mTop = stream.readInt()
            val mLeft = stream.readInt()
            val mBottom = stream.readInt()
            val mRight = stream.readInt()
            val mDefault = if (stream.readUByte() > 127) 255 else 0
            val mFlags = stream.readUByte()
            mask = PsdMaskInfo(mTop, mLeft, mBottom, mRight, mDefault, mFlags)
            if (maskSize >= 36L) {
                val rFlags = stream.readUByte()
                val rDefault = if (stream.readUByte() > 127) 255 else 0
                val rTop = stream.readInt()
                val rLeft = stream.readInt()
                val rBottom = stream.readInt()
                val rRight = stream.readInt()
                realMask = PsdMaskInfo(rTop, rLeft, rBottom, rRight, rDefault, rFlags)
            }
        }
        stream.skipExact(maskEnd - stream.pos)

        val rangesLen = stream.readUInt32()
        if (stream.pos + rangesLen > extraEnd) throw IOException("Invalid PSD blending ranges")
        stream.skipExact(rangesLen)

        val nameLen = stream.readUByte()
        val namePad = (4 - (1 + nameLen) % 4) % 4
        stream.skipExact((nameLen + namePad).toLong())

        var sectionType: Int? = null
        var fillOpacity = 255
        var lyid: Int? = null
        stream.forEachTaggedBlock(extraEnd) { key, blockLen, _ ->
            when (key) {
                "lsct", "lsdk" -> if (blockLen >= 4L) {
                    val t = stream.readInt()
                    if (t in 1..3 || sectionType == null) sectionType = t
                }
                "iOpa" -> if (blockLen >= 1L) fillOpacity = stream.readUByte()
                "lyid" -> if (blockLen >= 4L) lyid = stream.readInt()
            }
            true
        }
        stream.skipExact(extraEnd - stream.pos)

        records += PsdLayerRecord(
            origIndex = origIndex,
            top = top,
            left = left,
            bottom = bottom,
            right = right,
            channels = channels,
            blendKey = blendKey,
            opacity = opacity,
            clipping = clipping,
            visible = (flags and 0x02) == 0,
            mask = mask,
            realMask = realMask,
            sectionType = sectionType,
            fillOpacity = fillOpacity,
            lyid = lyid
        )
    }

    var offset = stream.pos
    for (rec in records) {
        for (ch in rec.channels) {
            ch.offset = offset
            offset += ch.dataLength
        }
    }
    if (offset > limitEnd) throw IOException("PSD channel data exceeds section bounds")
    return hasCompositeAlpha to records
}

private fun PsdLayerRecord.resolveActiveMask(): Pair<PsdMaskInfo, PsdChannelInfo?>? {
    fun pick(m: PsdMaskInfo?, chId: Int): Pair<PsdMaskInfo, PsdChannelInfo?>? {
        if (m == null || (m.flags and 0x02) != 0) return null
        val ch = channels.firstOrNull { it.id == chId }
        return if (ch != null || m.w <= 0L || m.h <= 0L) m to ch else null
    }
    return pick(mask, -2) ?: pick(realMask, -3)
}

private class ClipBase(val layer: Layer, val bitmap: Bitmap?, val mask: LayerMask?)

private fun decodeBitmap(
    width: Int,
    height: Int,
    doc: PsdDocument,
    colorReaders: Array<ChannelRowReader?>,
    alphaReader: ChannelRowReader?,
    whiteMatted: Boolean,
    clipBase: ClipBase? = null,
    layerTop: Int = 0,
    layerLeft: Int = 0
): Pair<Bitmap, Boolean>? {
    val depth = doc.depth
    val palette = doc.palette
    val rowBytes = bytesPerRow(width, depth)
    val chBufs = Array(colorReaders.size) { i -> if (colorReaders[i] != null) ByteArray(rowBytes) else null }
    val alphaBuf = if (alphaReader != null) ByteArray(rowBytes) else null
    val argbRow = IntArray(width)

    val baseLayer = clipBase?.layer
    val baseBmp = clipBase?.bitmap
    val baseMask = clipBase?.mask
    val baseRow = if (baseBmp != null) IntArray(width) else null
    val tileTmp = if (baseBmp != null) IntArray(TILE) else null
    val clipX0 = if (baseLayer != null) maxOf(0, baseLayer.x - layerLeft) else 0
    val clipX1 = if (baseLayer != null) minOf(width, baseLayer.x + baseLayer.w - layerLeft) else 0

    val bmp = srgb.bitmap(width, height)
    var anyVisible = false
    var anyTransparent = false
    try {
        for (y in 0 until height) {
            val baseY = if (baseLayer != null) layerTop + y - baseLayer.y else -1
            val hasBaseRow = baseBmp != null && baseLayer != null && baseY in 0 until baseLayer.h && clipX0 < clipX1
            if (clipBase != null && !hasBaseRow) {
                for (r in colorReaders) r?.skipRow()
                alphaReader?.skipRow()
                anyTransparent = true
                continue
            }

            for (k in colorReaders.indices) {
                colorReaders[k]?.readRow(chBufs[k]!!)
            }
            alphaReader?.readRow(alphaBuf!!)

            if (hasBaseRow) {
                readLine(baseBmp, baseMask, null, baseRow!!, layerLeft + clipX0 - baseLayer.x, baseY, true, clipX1 - clipX0, tileTmp!!)
            }

            for (x in 0 until width) {
                var a = if (alphaBuf != null) sample8(alphaBuf, x, depth) else 255
                var r = 0
                var g = 0
                var b = 0
                when (doc.colorMode) {
                    MODE_BITMAP, MODE_GRAYSCALE, MODE_DUOTONE -> {
                        val v = chBufs[0]?.let { sample8(it, x, depth, doc.encode) } ?: 0
                        r = v; g = v; b = v
                    }
                    MODE_INDEXED -> {
                        val idx = chBufs[0]?.let { it[x].toInt() and 0xFF } ?: 0
                        if (palette != null) {
                            r = palette[idx].toInt() and 0xFF
                            g = palette[256 + idx].toInt() and 0xFF
                            b = palette[512 + idx].toInt() and 0xFF
                        }
                        if (alphaBuf == null && doc.transparentIndex == idx) a = 0
                    }
                    MODE_RGB -> {
                        r = chBufs[0]?.let { sample8(it, x, depth, doc.encode) } ?: 0
                        g = chBufs[1]?.let { sample8(it, x, depth, doc.encode) } ?: 0
                        b = chBufs[2]?.let { sample8(it, x, depth, doc.encode) } ?: 0
                    }
                    MODE_CMYK -> {
                        val c = chBufs[0]?.let { sample8(it, x, depth) } ?: 255
                        val m = chBufs[1]?.let { sample8(it, x, depth) } ?: 255
                        val yv = chBufs[2]?.let { sample8(it, x, depth) } ?: 255
                        val k = chBufs[3]?.let { sample8(it, x, depth) } ?: 255
                        r = (c * k + 127) / 255
                        g = (m * k + 127) / 255
                        b = (yv * k + 127) / 255
                    }
                    MODE_LAB -> {
                        val l = chBufs[0]?.let { sample8(it, x, depth) } ?: 0
                        val la = chBufs[1]?.let { sample8(it, x, depth) } ?: 128
                        val lb = chBufs[2]?.let { sample8(it, x, depth) } ?: 128
                        val rgb = labToRgb(l, la, lb)
                        r = (rgb ushr 16) and 0xFF
                        g = (rgb ushr 8) and 0xFF
                        b = rgb and 0xFF
                    }
                }
                if (whiteMatted) {
                    if (a in 1..254) {
                        r = ((r * 255 - 255 * (255 - a) + a / 2) / a).coerceIn(0, 255)
                        g = ((g * 255 - 255 * (255 - a) + a / 2) / a).coerceIn(0, 255)
                        b = ((b * 255 - 255 * (255 - a) + a / 2) / a).coerceIn(0, 255)
                    } else if (a == 0) {
                        r = 0; g = 0; b = 0
                    }
                }
                if (clipBase != null) {
                    a = if (x in clipX0 until clipX1) {
                        val baseA = baseRow!![x - clipX0] ushr 24
                        (a * baseA + 127) / 255
                    } else 0
                }
                doc.remap?.let {
                    r = it[0][r]
                    g = it[1][g]
                    b = it[2][b]
                }
                if (a != 0) anyVisible = true
                if (a != 255) anyTransparent = true
                argbRow[x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            bmp.setPixels(argbRow, 0, width, 0, y, width, 1)
        }
        if (!anyVisible) {
            bmp.recycle()
            return null
        }
        // setPixels treats ints as sRGB. Attach the actual profile only after writing the encoded channels.
        @Suppress("UsePropertyAccessSyntax")
        if (!doc.space.isSrgb) bmp.setColorSpace(doc.space)
        return bmp to anyTransparent
    } catch (e: Throwable) {
        bmp.recycle()
        throw e
    }
}

private fun ProjectStore.buildLayerMask(
    file: File,
    lLeft: Int,
    lTop: Int,
    lw: Int,
    lh: Int,
    depth: Int,
    mask: PsdMaskInfo,
    maskCh: PsdChannelInfo?
): LayerMask? {
    val invert = (mask.flags and 0x04) != 0
    val visOutside = if (invert) 255 - mask.defaultColor else mask.defaultColor
    val erasedOutside = 255 - visOutside
    val mw = mask.w.toInt()
    val mh = mask.h.toInt()
    val overlapX0 = maxOf(0, mask.left - lLeft)
    val overlapX1 = minOf(lw, mask.right - lLeft)
    val hasOverlap = maskCh != null && mw > 0 && mh > 0 && overlapX0 < overlapX1 && mask.bottom > lTop && mask.top < lTop + lh
    if (erasedOutside == 0 && !hasOverlap) return null

    val cols = tilesAlong(lw, 0)
    val rows = tilesAlong(lh, 0)
    val tiles = arrayOfNulls<Bitmap>(cols * rows)
    val bufs = Array(cols) { ByteArray(TILE * TILE) }
    val reader = if (hasOverlap) ChannelRowReader(file, maskCh.offset, maskCh.dataLength, mw, mh, depth) else null

    try {
        if (reader != null) {
            repeat(minOf(maxOf(0, lTop - mask.top), mh)) { reader.skipRow() }
        }
        val maskRowBuf = if (reader != null) ByteArray(bytesPerRow(mw, depth)) else null
        for (tr in 0 until rows) {
            val y0 = tr * TILE
            val y1 = minOf(lh, y0 + TILE)
            for (tc in 0 until cols) bufs[tc].fill(erasedOutside.toByte())
            for (fy in y0 until y1) {
                val my = lTop + fy - mask.top
                if (reader != null && maskRowBuf != null && my in 0 until mh) {
                    reader.readRow(maskRowBuf)
                    val rowOff = (fy - y0) * TILE
                    for (fx in overlapX0 until overlapX1) {
                        val mx = lLeft + fx - mask.left
                        var vis = sample8(maskRowBuf, mx, depth)
                        if (invert) vis = 255 - vis
                        bufs[fx / TILE][rowOff + (fx % TILE)] = (255 - vis).toByte()
                    }
                }
            }
            for (tc in 0 until cols) {
                val b = bufs[tc]
                val vw = minOf(TILE, lw - tc * TILE)
                val vh = y1 - y0
                val anyNonZero = erasedOutside != 0 || run {
                    val limit = vh * TILE
                    var i = 0
                    while (i < limit && b[i].toInt() == 0) i++
                    i < limit
                }
                if (anyNonZero) {
                    b.clampPad(vw, vh, 1)
                    tiles[tr * cols + tc] = blankMaskTile().apply { copyPixelsFromBuffer(ByteBuffer.wrap(b)) }
                }
            }
        }
    } catch (e: Throwable) {
        tiles.forEach { it?.recycle() }
        throw e
    } finally {
        reader?.close()
    }
    return built(stagedName(MASK), lw, lh, tiles)
}

private fun ContentResolver.psdName(uri: Uri) = displayName(uri)?.trim()?.replace(Regex("(?i)\\.psd$"), "")?.trim()?.ifEmpty { null }

private class PsdCompositeHeader(
    val compression: Int,
    val rowCounts: IntArray?,
    val dataOffset: Long
)

private fun readIccRgb(bytes: ByteArray, depth: Int): Pair<Rgb, Array<IntArray>?>? {
    val data = ByteBuffer.wrap(bytes)
    val size = data.getInt(0)
    fun signature(at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
    if (size !in 132..bytes.size || signature(36) != "acsp" || signature(16) != "RGB " || signature(20) != "XYZ ") return null
    val count = data.getInt(128)
    if (count !in 6..minOf(4096, (size - 132) / 12)) return null
    fun tag(name: String): ByteBuffer? {
        for (i in 0 until count) {
            val entry = 132 + i * 12
            if (signature(entry) != name) continue
            val start = data.getInt(entry + 4)
            val length = data.getInt(entry + 8)
            if (start !in (132 + count * 12)..size || length !in 12..(size - start)) return null
            return ByteBuffer.wrap(bytes, start, length).slice()
        }
        return null
    }
    fun ByteBuffer.fixed(at: Int) = getInt(at) / 65536.0
    fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 65535
    val matrix = FloatArray(9)
    val curves = ArrayList<ByteBuffer>(3)
    for ([i, channel] in "rgb".withIndex()) {
        val xyz = tag("${channel}XYZ") ?: return null
        if (xyz.limit() < 20 || signature(xyz.arrayOffset()) != "XYZ ") return null
        for (j in 0..2) matrix[i * 3 + j] = xyz.fixed(8 + j * 4).toFloat()
        curves += tag("${channel}TRC") ?: return null
    }
    fun gamma(g: Double) = Rgb.TransferParameters(1.0, 0.0, 0.0, 0.0, g)
    fun parameters(trc: ByteBuffer): Rgb.TransferParameters? = when (signature(trc.arrayOffset())) {
        "curv" -> {
            val n = trc.getInt(8)
            require(n in 0..((trc.limit() - 12) / 2))
            when (n) {
                0 -> gamma(1.0)
                1 -> gamma(trc.u16(12) / 256.0)
                else -> null
            }
        }
        "para" -> {
            val kind = trc.u16(8)
            val values = requireNotNull(intArrayOf(1, 3, 4, 5, 7).getOrNull(kind))
            require(trc.limit() >= 12 + 4 * values)
            val p = DoubleArray(7) { if (it < values) trc.fixed(12 + 4 * it) else 0.0 }
            require(p[0] > 0 && (kind == 0 || p[1] > 0))
            when (kind) {
                0 -> gamma(p[0])
                1, 2 -> Rgb.TransferParameters(p[1], p[2], 0.0, maxOf(0.0, -p[2] / p[1]), p[3], p[3], p[0])
                else -> Rgb.TransferParameters(p[1], p[2], p[3], p[4], p[5], p[6], p[0])
            }
        }
        else -> throw IllegalArgumentException("Unsupported ICC curve")
    }
    return try {
        val params = curves.map(::parameters)
        var curve = params.first().takeIf { first -> params.all { it == first } }
        var remap: Array<IntArray>? = null
        if (curve == null) {
            // Android RGB has one parametric TRC. Keep the primaries and re-encode other curves once.
            val linear = Array(3) { c ->
                val param = params[c]
                if (param != null) {
                    val fn = Rgb("ICC channel", matrix, param).eotf
                    DoubleArray(256) { fn.applyAsDouble(it / 255.0) }
                } else {
                    val t = curves[c]
                    val last = t.getInt(8) - 1
                    DoubleArray(256) { i ->
                        val x = i * last / 255.0
                        val k = minOf(x.toInt(), last - 1)
                        val a = t.u16(12 + 2 * k)
                        (a + (t.u16(14 + 2 * k) - a) * (x - k)) / 65535.0
                    }
                }
            }
            val standard = ColorSpace.Named.entries.firstNotNullOfOrNull { named ->
                val rgb = ColorSpace.get(named) as? Rgb ?: return@firstNotNullOfOrNull null
                val fn = rgb.eotf
                rgb.transferParameters?.takeIf {
                    linear.all { row -> row.indices.all { abs(row[it] - fn.applyAsDouble(it / 255.0)) < 0.0001 } }
                }
            }
            curve = standard ?: srgb.transferParameters!!
            if (standard == null && depth != 32) {
                remap = Array(3) { c -> IntArray(256) { SRGB_LUT[(linear[c][it] * 4095).roundToInt().coerceIn(0, 4095)] } }
            }
        }
        val rgb = ColorSpace.match(matrix, curve) as? Rgb ?: Rgb("PSD RGB", matrix, curve)
        if (rgb.inverseTransform.all(Float::isFinite) && rgb.primaries.all(Float::isFinite) && rgb.whitePoint.all(Float::isFinite)) rgb to remap else null
    } catch (_: IllegalArgumentException) { null }
}

private class PsdDocument(
    val width: Int,
    val height: Int,
    val headerChannels: Int,
    val baseChannels: Int,
    val depth: Int,
    val colorMode: Int,
    profile: Pair<Rgb, Array<IntArray>?>?,
    val palette: ByteArray?,
    val transparentIndex: Int?,
    val rawActiveIndex: Int?,
    val selectedLayerId: Int?,
    val hasCompositeAlpha: Boolean,
    val records: List<PsdLayerRecord>,
    val composite: PsdCompositeHeader?
) {
    val space = profile?.first ?: srgb
    val remap = profile?.second
    val encode = if (depth == 32 && !space.isSrgb) space.encodingTable() else SRGB_LUT
}

private class EffectiveRecord(
    val rec: PsdLayerRecord,
    val visible: Boolean,
    val opacityPct: Int,
    val blend: Blend
)

private class GroupState(val visible: Boolean, val opacity: Int)

private fun parsePsd(file: File): PsdDocument {
    val fileLen = file.length()
    StreamReader(file, fileLen).use { stream ->
        if (stream.readTag4() != "8BPS") throw IOException("Not a PSD file")
        val version = stream.readUShort()
        if (version != 1) throw IOException("Unsupported PSD version: $version")
        stream.skipExact(6L)
        val headerChannels = stream.readUShort()
        val h = stream.readUInt32()
        val w = stream.readUInt32()
        val depth = stream.readUShort()
        val colorMode = stream.readUShort()

        checkPsdSize(w, h)
        val width = w.toInt()
        val height = h.toInt()

        val baseChannels = baseChannelCount(colorMode)
        val depthOk = when (colorMode) {
            MODE_BITMAP -> depth == 1
            MODE_INDEXED -> depth == 8
            MODE_GRAYSCALE, MODE_DUOTONE, MODE_RGB -> depth == 8 || depth == 16 || depth == 32
            MODE_CMYK, MODE_LAB -> depth == 8 || depth == 16
            else -> false
        }
        if (!depthOk) throw IOException("Unsupported PSD depth $depth for color mode $colorMode")
        if (headerChannels < baseChannels) throw IOException("Invalid PSD channel count: $headerChannels")

        val colorDataLen = stream.readUInt32()
        val palette = if (colorMode == MODE_INDEXED) {
            if (colorDataLen < 768L) throw IOException("Invalid PSD indexed palette")
            stream.readBytes(768).also { stream.skipExact(colorDataLen - 768L) }
        } else {
            stream.skipExact(colorDataLen)
            null
        }

        var profile: Pair<Rgb, Array<IntArray>?>? = null
        var transparentIndex: Int? = null
        var rawActiveIndex: Int? = null
        var selectedLayerId: Int? = null
        val resourcesLen = stream.readUInt32()
        val resourcesEnd = stream.pos + resourcesLen
        while (stream.pos + 4L <= resourcesEnd) {
            if (stream.readTag4() != "8BIM") break
            val id = stream.readUShort()
            val nameLen = stream.readUByte()
            stream.skipExact((nameLen + ((1 + nameLen) and 1)).toLong())
            val dataSize = stream.readUInt32()
            val dataEnd = minOf(stream.pos + dataSize, resourcesEnd)
            when (id) {
                1024 -> if (stream.pos + 2L <= dataEnd) rawActiveIndex = stream.readUShort()
                1039 -> if ((colorMode == MODE_RGB || colorMode == MODE_INDEXED) && dataSize == dataEnd - stream.pos && dataSize in 132L..4_194_304L) {
                    profile = readIccRgb(stream.readBytes(dataSize.toInt()), depth)
                }
                1047 -> if (stream.pos + 2L <= dataEnd) transparentIndex = stream.readUShort()
                1069 -> if (stream.pos + 6L <= dataEnd) {
                    val count = stream.readUShort()
                    if (count > 0) selectedLayerId = stream.readInt()
                }
            }
            val nextPos = minOf(dataEnd + (dataSize and 1L), resourcesEnd)
            stream.skipExact(nextPos - stream.pos)
        }
        stream.skipExact(resourcesEnd - stream.pos)

        var hasCompositeAlpha = false
        var records = emptyList<PsdLayerRecord>()
        var section5Offset = fileLen
        if (stream.pos + 4L <= fileLen) {
            val section4Len = stream.readUInt32()
            val section4End = stream.pos + section4Len
            if (section4End > fileLen) throw IOException("Invalid PSD layer section length")
            section5Offset = section4End
            if (section4Len >= 4L) {
                val layerInfoLen = stream.readUInt32()
                val layerInfoEnd = stream.pos + layerInfoLen
                if (layerInfoEnd > section4End) throw IOException("Invalid PSD layer info length")
                if (layerInfoLen >= 2L) {
                    val layerSection = parseLayerSection(stream, layerInfoEnd)
                    hasCompositeAlpha = layerSection.first
                    records = layerSection.second
                }
                if (records.isEmpty() && stream.pos < section4End) {
                    stream.skipExact(layerInfoEnd - stream.pos)
                    if (stream.pos + 4L <= section4End) {
                        val globalMaskLen = stream.readUInt32()
                        if (globalMaskLen <= section4End - stream.pos) {
                            stream.skipExact(globalMaskLen)
                            stream.forEachTaggedBlock(section4End) { key, blockLen, blockEnd ->
                                if ((key == "Lr16" || key == "Lr32" || key == "Layr") && blockLen >= 2L) {
                                    val layerSection = parseLayerSection(stream, blockEnd)
                                    hasCompositeAlpha = layerSection.first
                                    records = layerSection.second
                                    false
                                } else true
                            }
                        }
                    }
                }
            }
        }

        // Validate every non-empty layer and active mask before decoding pixel data
        for (rec in records) {
            if (rec.sectionType in 1..3) continue
            if (rec.lw > 0L && rec.lh > 0L) {
                checkPsdSize(rec.lw, rec.lh)
                val activeMask = rec.resolveActiveMask()?.first
                if (activeMask != null) {
                    if (activeMask.w < 0L || activeMask.h < 0L) throw IOException("Invalid PSD mask bounds")
                    checkPsdSize(activeMask.w, activeMask.h, checkMin = false)
                }
            }
        }

        val composite = if (records.isEmpty() && section5Offset + 2L <= fileLen) {
            stream.skipExact(section5Offset - stream.pos)
            val compression = stream.readUShort()
            val rowCounts = when (compression) {
                0 -> null
                1 -> IntArray(headerChannels * height) { stream.readUShort() }
                else -> throw IOException("Unsupported PSD composite compression: $compression")
            }
            PsdCompositeHeader(compression, rowCounts, stream.pos)
        } else null

        return PsdDocument(
            width, height, headerChannels, baseChannels, depth, colorMode, profile,
            palette, transparentIndex, rawActiveIndex, selectedLayerId,
            hasCompositeAlpha, records, composite
        )
    }
}

private fun flattenLayers(records: List<PsdLayerRecord>): List<EffectiveRecord> {
    val effective = ArrayList<EffectiveRecord>()
    val groupStack = ArrayList<GroupState>()
    for (i in records.lastIndex downTo 0) {
        val rec = records[i]
        when (rec.sectionType) {
            1, 2 -> groupStack.add(GroupState(rec.visible, rec.opacity))
            3 -> if (groupStack.isNotEmpty()) groupStack.removeAt(groupStack.lastIndex)
            else -> {
                val vis = rec.visible && groupStack.all { it.visible }
                var op = if (rec.fillOpacity < 255) (rec.opacity * rec.fillOpacity + 127) / 255 else rec.opacity
                for (g in groupStack) op = (op * g.opacity + 127) / 255
                val opacityPct = ((op * MAX_OPACITY + 127) / 255).coerceIn(0, MAX_OPACITY)
                effective += EffectiveRecord(rec, vis, opacityPct, rec.blendKey.toBlend())
            }
        }
    }
    effective.reverse()
    return effective
}

private fun ProjectStore.decodeLayers(
    src: File,
    doc: PsdDocument,
    outLayers: MutableList<Layer>,
    outBitmaps: MutableList<Bitmap?>,
    createdFiles: MutableList<String>,
    createdBitmaps: MutableList<Bitmap>,
    createdTiles: MutableList<Tiles>
): Int {
    val effective = flattenLayers(doc.records)
    var clipBase: ClipBase? = null

    for (eff in effective) {
        val rec = eff.rec
        val isClipped = rec.clipping == 1 && clipBase != null
        val effVisible = eff.visible && (!isClipped || clipBase.layer.visible)
        val lw = rec.lw.toInt()
        val lh = rec.lh.toInt()
        val hasColorOrAlpha = rec.channels.any { it.id in 0 until doc.baseChannels || it.id == -1 }

        var outLayer = Layer(visible = effVisible, opacity = eff.opacityPct, blend = eff.blend, profile = doc.space.stored)
        var outBmp: Bitmap? = null
        var outMask: LayerMask? = null

        if (lw > 0 && lh > 0 && hasColorOrAlpha && (!isClipped || clipBase.bitmap != null)) {
            val readers = ArrayList<ChannelRowReader>(doc.baseChannels + 1)
            try {
                fun openCh(id: Int) = rec.channels.firstOrNull { it.id == id }?.let { ch ->
                    ChannelRowReader(src, ch.offset, ch.dataLength, lw, lh, doc.depth).also { readers += it }
                }
                val colorReaders = Array(doc.baseChannels) { openCh(it) }
                val alphaReader = openCh(-1)
                val decoded = decodeBitmap(
                    lw, lh, doc,
                    colorReaders, alphaReader, whiteMatted = false,
                    clipBase = if (isClipped) clipBase else null,
                    layerTop = rec.top, layerLeft = rec.left
                )
                if (decoded != null) {
                    val bmp = decoded.first
                    val anyTransparent = decoded.second
                    if (!anyTransparent) bmp.setHasAlpha(false)
                    val layerWithBitmap = writeLayer(bmp, Rect(rec.left, rec.top, rec.right, rec.bottom))
                    val written = layerWithBitmap.first
                    val keptBmp = layerWithBitmap.second
                    createdFiles += written.file!!
                    createdBitmaps += keptBmp
                    val activeMask = rec.resolveActiveMask()
                    if (activeMask != null) {
                        outMask = buildLayerMask(src, rec.left, rec.top, lw, lh, doc.depth, activeMask.first, activeMask.second)
                        if (outMask != null) createdTiles += outMask
                    }
                    outLayer = written.copy(visible = effVisible, opacity = eff.opacityPct, blend = eff.blend, mask = outMask?.id)
                    outBmp = keptBmp
                }
            } finally {
                readers.forEach { it.close() }
            }
        }

        outLayers += outLayer
        outBitmaps += outBmp
        if (rec.clipping == 0) clipBase = ClipBase(outLayer, outBmp, outMask)
    }

    return when {
        doc.selectedLayerId != null -> effective.indexOfFirst { it.rec.lyid == doc.selectedLayerId }.takeIf { it >= 0 }
        doc.rawActiveIndex != null -> effective.indexOfFirst { it.rec.origIndex == doc.rawActiveIndex }.takeIf { it >= 0 }
            ?: effective.indexOfLast { it.rec.origIndex <= doc.rawActiveIndex }.takeIf { it >= 0 }
        else -> null
    } ?: outLayers.lastIndex
}

private fun ProjectStore.decodeComposite(src: File, doc: PsdDocument): Pair<Layer, Bitmap>? {
    val comp = doc.composite ?: return null
    val hasAlpha = doc.hasCompositeAlpha && doc.headerChannels > doc.baseChannels
    val neededChannels = if (hasAlpha) doc.baseChannels + 1 else doc.baseChannels
    val rawChBytes = doc.height.toLong() * bytesPerRow(doc.width, doc.depth)
    var curOffset = comp.dataOffset
    val chOffsets = LongArray(neededChannels) { c ->
        curOffset.also {
            curOffset += if (comp.compression == 1) {
                val base = c * doc.height
                var sum = 0L
                for (y in 0 until doc.height) sum += comp.rowCounts!![base + y]
                sum
            } else rawChBytes
        }
    }
    val readers = ArrayList<ChannelRowReader>(neededChannels)
    try {
        fun openCh(c: Int) = ChannelRowReader(
            src, chOffsets[c], 0L, doc.width, doc.height, doc.depth,
            comp.compression, comp.rowCounts?.copyOfRange(c * doc.height, (c + 1) * doc.height)
        ).also { readers += it }

        val colorReaders = Array<ChannelRowReader?>(doc.baseChannels) { openCh(it) }
        val alphaReader = if (hasAlpha) openCh(doc.baseChannels) else null
        val decoded = decodeBitmap(
            doc.width, doc.height, doc,
            colorReaders, alphaReader, whiteMatted = hasAlpha
        ) ?: return null
        val bmp = decoded.first
        val anyTransparent = decoded.second
        if (!anyTransparent) bmp.setHasAlpha(false)
        return writeLayer(bmp, Rect(0, 0, doc.width, doc.height))
    } finally {
        readers.forEach { it.close() }
    }
}

internal fun ProjectStore.importPsd(resolver: ContentResolver, uri: Uri): ImportedPsd {
    val suggestedName = resolver.psdName(uri)
    val src = scratch(resolver, uri)
    val createdFiles = ArrayList<String>()
    val createdBitmaps = ArrayList<Bitmap>()
    val createdTiles = ArrayList<Tiles>()
    try {
        val doc = parsePsd(src)
        val outLayers = ArrayList<Layer>()
        val outBitmaps = ArrayList<Bitmap?>()

        val activeIdx = if (doc.records.isNotEmpty()) {
            decodeLayers(src, doc, outLayers, outBitmaps, createdFiles, createdBitmaps, createdTiles)
        } else {
            decodeComposite(src, doc)?.let { compositeLayer ->
                val written = compositeLayer.first
                val keptBmp = compositeLayer.second
                createdFiles += written.file!!
                createdBitmaps += keptBmp
                outLayers += written
                outBitmaps += keptBmp
            }
            0
        }

        if (outLayers.isEmpty()) {
            outLayers += Layer(profile = doc.space.stored)
            outBitmaps += null
        }
        val id = System.currentTimeMillis()
        return ImportedPsd(
            Project(id, "", doc.width, doc.height, id, outLayers, active = activeIdx.coerceIn(0, outLayers.lastIndex)),
            outBitmaps, createdTiles, suggestedName
        )
    } catch (e: Throwable) {
        createdBitmaps.forEach { it.recycle() }
        createdTiles.forEach { it.recycle() }
        discardStaged(createdFiles)
        throw e
    } finally {
        src.delete()
    }
}
