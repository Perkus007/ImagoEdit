package com.perkus.imagoedit.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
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
import kotlin.math.pow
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

private val SRGB_LUT = IntArray(4096) { i ->
    val u = i / 4095f
    val s = if (u <= 0.0031308f) u * 12.92f else 1.055f * u.pow(1f / 2.4f) - 0.055f
    (s * 255f).roundToInt().coerceIn(0, 255)
}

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

private fun checkPsdSize(w: Long, h: Long) {
    if (w < MIN_SIDE || h < MIN_SIDE || w > MAX_SIDE || h > MAX_SIDE || w * h > MAX_PIXELS) {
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

private fun sample8(buf: ByteArray, x: Int, depth: Int, linearColor: Boolean): Int = when (depth) {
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
        if (linearColor) SRGB_LUT[(v * 4095f).roundToInt()] else (v * 255f).roundToInt()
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
    val r = toSrgb(3.1338561f * x - 1.6168667f * y - 0.4906146f * z)
    val g = toSrgb(-0.9787684f * x + 1.9161415f * y + 0.0334540f * z)
    val b = toSrgb(0.0719453f * x - 0.2289914f * y + 1.4052427f * z)
    return (r shl 16) or (g shl 8) or b
}

private class StreamReader(file: File, private val length: Long) : Closeable {
    private val inp = BufferedInputStream(FileInputStream(file), IO_BUFFER)
    private val data = DataInputStream(inp)
    var pos = 0L
        private set

    fun readUByte(): Int {
        if (pos + 1L > length) throw EOFException("Unexpected end of PSD file")
        pos += 1L
        return data.readUnsignedByte()
    }

    fun readShort(): Short {
        if (pos + 2L > length) throw EOFException("Unexpected end of PSD file")
        pos += 2L
        return data.readShort()
    }

    fun readUShort(): Int {
        if (pos + 2L > length) throw EOFException("Unexpected end of PSD file")
        pos += 2L
        return data.readUnsignedShort()
    }

    fun readInt(): Int {
        if (pos + 4L > length) throw EOFException("Unexpected end of PSD file")
        pos += 4L
        return data.readInt()
    }

    fun readUInt32(): Long = readInt().toLong() and 0xFFFFFFFFL

    fun readBytes(n: Int): ByteArray {
        if (n < 0 || pos + n.toLong() > length) throw EOFException("Unexpected end of PSD file")
        return ByteArray(n).also {
            data.readFully(it)
            pos += n.toLong()
        }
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
)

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
    private val rleBuf: ByteArray?
    private val inf: Inflater?
    private val inBuf: ByteArray?
    private var compLeft = 0L
    private val predTmp: ByteArray?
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
                0 -> {
                    rleBuf = null; inf = null; inBuf = null; predTmp = null
                }
                1 -> {
                    rleBuf = ByteArray(rowCounts!!.maxOrNull() ?: 0)
                    inf = null; inBuf = null; predTmp = null
                }
                2, 3 -> {
                    if (compositeCompression != null) throw IOException("Unsupported composite compression: $compression")
                    rleBuf = null
                    inf = Inflater()
                    inBuf = ByteArray(16384)
                    compLeft = dataLength - 2L
                    predTmp = if (compression == 3 && depth == 32) ByteArray(rowBytes) else null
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
                inp.readFully(rleBuf!!, 0, len)
                unpackPackBits(rleBuf, len, out, rowBytes)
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
        var groupBlendKey: String? = null
        var fillOpacity = 255
        var lyid: Int? = null

        while (stream.pos < extraEnd) {
            var b = stream.readUByte()
            while (b == 0 && stream.pos < extraEnd) b = stream.readUByte()
            if (b == 0 || stream.pos + 11L > extraEnd) break
            val sig = buildString(4) {
                append(b.toChar())
                repeat(3) { append(stream.readUByte().toChar()) }
            }
            if (sig != "8BIM" && sig != "8B64") break
            val key = stream.readTag4()
            val blockLen = stream.readUInt32()
            val blockEnd = stream.pos + blockLen
            if (blockEnd > extraEnd) throw IOException("Invalid PSD tagged block length")
            when (key) {
                "lsct", "lsdk" -> if (blockLen >= 4L) {
                    val t = stream.readInt()
                    if (t in 1..3 || sectionType == null) sectionType = t
                    if (blockLen >= 12L && stream.readTag4() == "8BIM") {
                        groupBlendKey = stream.readTag4()
                    }
                }
                "iOpa" -> if (blockLen >= 1L) fillOpacity = stream.readUByte()
                "lyid" -> if (blockLen >= 4L) lyid = stream.readInt()
            }
            stream.skipExact(blockEnd - stream.pos)
        }
        stream.skipExact(extraEnd - stream.pos)

        records += PsdLayerRecord(
            origIndex = origIndex,
            top = top,
            left = left,
            bottom = bottom,
            right = right,
            channels = channels,
            blendKey = groupBlendKey?.takeIf { sectionType in 1..2 } ?: blendKey,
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
    val m = mask
    if (m != null && (m.flags and 0x02) == 0) {
        val ch = channels.firstOrNull { it.id == -2 }
        if (ch != null || m.right <= m.left || m.bottom <= m.top) return m to ch
    }
    val rm = realMask
    if (rm != null && (rm.flags and 0x02) == 0) {
        val ch = channels.firstOrNull { it.id == -3 }
        if (ch != null || rm.right <= rm.left || rm.bottom <= rm.top) return rm to ch
    }
    return null
}

private fun decodeBitmap(
    file: File,
    width: Int,
    height: Int,
    depth: Int,
    colorMode: Int,
    palette: ByteArray?,
    transparentIndex: Int?,
    colorReaders: Array<ChannelRowReader?>,
    alphaReader: ChannelRowReader?,
    whiteMatted: Boolean,
    clipBase: Triple<Layer, Bitmap?, LayerMask?>? = null,
    layerTop: Int = 0,
    layerLeft: Int = 0
): Pair<Bitmap, Boolean>? {
    val rowBytes = bytesPerRow(width, depth)
    val chBufs = Array(colorReaders.size) { i -> if (colorReaders[i] != null) ByteArray(rowBytes) else null }
    val alphaBuf = if (alphaReader != null) ByteArray(rowBytes) else null
    val argbRow = IntArray(width)

    val baseLayer = clipBase?.first
    val baseBmp = clipBase?.second
    val baseMask = clipBase?.third
    val baseRow = if (baseBmp != null) IntArray(width) else null
    val tileTmp = if (baseBmp != null) IntArray(TILE) else null
    val clipX0 = if (baseLayer != null) maxOf(0, baseLayer.x - layerLeft) else 0
    val clipX1 = if (baseLayer != null) minOf(width, baseLayer.x + baseLayer.w - layerLeft) else 0

    val bmp = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    var anyVisible = false
    var anyTransparent = false
    try {
        for (y in 0 until height) {
            for (k in colorReaders.indices) {
                colorReaders[k]?.readRow(chBufs[k]!!)
            }
            alphaReader?.readRow(alphaBuf!!)

            val baseY = if (baseLayer != null) layerTop + y - baseLayer.y else -1
            val hasBaseRow = baseBmp != null && baseLayer != null && baseY in 0 until baseLayer.h && clipX0 < clipX1
            if (hasBaseRow) {
                readLine(baseBmp, baseMask, null, baseRow!!, layerLeft + clipX0 - baseLayer!!.x, baseY, true, clipX1 - clipX0, tileTmp!!)
            }

            for (x in 0 until width) {
                var a = if (alphaBuf != null) sample8(alphaBuf, x, depth, false) else 255
                var r = 0
                var g = 0
                var b = 0
                when (colorMode) {
                    MODE_BITMAP, MODE_GRAYSCALE, MODE_DUOTONE -> {
                        val v = chBufs[0]?.let { sample8(it, x, depth, true) } ?: 0
                        r = v; g = v; b = v
                    }
                    MODE_INDEXED -> {
                        val idx = chBufs[0]?.let { it[x].toInt() and 0xFF } ?: 0
                        if (palette != null) {
                            r = palette[idx].toInt() and 0xFF
                            g = palette[256 + idx].toInt() and 0xFF
                            b = palette[512 + idx].toInt() and 0xFF
                        }
                        if (alphaBuf == null && transparentIndex == idx) a = 0
                    }
                    MODE_RGB -> {
                        r = chBufs[0]?.let { sample8(it, x, depth, true) } ?: 0
                        g = chBufs[1]?.let { sample8(it, x, depth, true) } ?: 0
                        b = chBufs[2]?.let { sample8(it, x, depth, true) } ?: 0
                    }
                    MODE_CMYK -> {
                        val c = chBufs[0]?.let { sample8(it, x, depth, false) } ?: 255
                        val m = chBufs[1]?.let { sample8(it, x, depth, false) } ?: 255
                        val yv = chBufs[2]?.let { sample8(it, x, depth, false) } ?: 255
                        val k = chBufs[3]?.let { sample8(it, x, depth, false) } ?: 255
                        r = (c * k + 127) / 255
                        g = (m * k + 127) / 255
                        b = (yv * k + 127) / 255
                    }
                    MODE_LAB -> {
                        val l = chBufs[0]?.let { sample8(it, x, depth, false) } ?: 0
                        val la = chBufs[1]?.let { sample8(it, x, depth, false) } ?: 128
                        val lb = chBufs[2]?.let { sample8(it, x, depth, false) } ?: 128
                        val rgb = labToRgb(l, la, lb)
                        r = (rgb ushr 16) and 0xFF
                        g = (rgb ushr 8) and 0xFF
                        b = rgb and 0xFF
                    }
                }
                if (whiteMatted && a in 1..254) {
                    r = ((r * 255 - 255 * (255 - a) + a / 2) / a).coerceIn(0, 255)
                    g = ((g * 255 - 255 * (255 - a) + a / 2) / a).coerceIn(0, 255)
                    b = ((b * 255 - 255 * (255 - a) + a / 2) / a).coerceIn(0, 255)
                } else if (whiteMatted && a == 0) {
                    r = 0; g = 0; b = 0
                }
                if (clipBase != null) {
                    a = if (hasBaseRow && x in clipX0 until clipX1) {
                        val baseA = baseRow!![x - clipX0] ushr 24
                        (a * baseA + 127) / 255
                    } else 0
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
    val mw = (mask.right.toLong() - mask.left.toLong()).toInt()
    val mh = (mask.bottom.toLong() - mask.top.toLong()).toInt()
    val overlapX0 = maxOf(0, mask.left - lLeft)
    val overlapX1 = minOf(lw, mask.right - lLeft)
    val overlapY = mask.bottom > lTop && mask.top < lTop + lh
    if (erasedOutside == 0 && (maskCh == null || mw <= 0 || mh <= 0 || overlapX0 >= overlapX1 || !overlapY)) return null

    val cols = tilesAlong(lw, 0)
    val rows = tilesAlong(lh, 0)
    val tiles = arrayOfNulls<Bitmap>(cols * rows)
    val tileBytes = TILE * TILE
    val bufs = Array(cols) { ByteArray(tileBytes) }

    val reader = if (maskCh != null && mw > 0 && mh > 0 && overlapX0 < overlapX1 && overlapY) {
        ChannelRowReader(file, maskCh.offset, maskCh.dataLength, mw, mh, depth)
    } else null

    try {
        var maskY = 0
        val firstMaskY = maxOf(0, lTop - mask.top)
        if (reader != null) {
            while (maskY < firstMaskY && maskY < mh) {
                reader.skipRow()
                maskY++
            }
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
                    maskY++
                    val rowOff = (fy - y0) * TILE
                    for (fx in overlapX0 until overlapX1) {
                        val mx = lLeft + fx - mask.left
                        var vis = sample8(maskRowBuf, mx, depth, false)
                        if (invert) vis = 255 - vis
                        bufs[fx / TILE][rowOff + (fx % TILE)] = (255 - vis).toByte()
                    }
                }
            }
            for (tc in 0 until cols) {
                val b = bufs[tc]
                val vw = minOf(TILE, lw - tc * TILE)
                val vh = y1 - y0
                var anyNonZero = erasedOutside != 0
                if (!anyNonZero) {
                    for (y in 0 until vh) {
                        val off = y * TILE
                        for (x in 0 until vw) {
                            if (b[off + x].toInt() != 0) {
                                anyNonZero = true
                                break
                            }
                        }
                        if (anyNonZero) break
                    }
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

private fun ContentResolver.psdName(uri: Uri): String? {
    val raw = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: uri.lastPathSegment?.substringAfterLast('/')
    return raw?.trim()?.replace(Regex("(?i)\\.psd$"), "")?.trim()?.ifEmpty { null }
}

private class EffectiveRecord(
    val rec: PsdLayerRecord,
    val visible: Boolean,
    val opacity: Int,
    val blend: Blend
)

private class GroupState(val visible: Boolean, val opacity: Int)

internal fun ProjectStore.importPsd(resolver: ContentResolver, uri: Uri): ImportedPsd {
    val suggestedName = resolver.psdName(uri)
    val src = newStaged("psd")
    val createdFiles = ArrayList<String>()
    val createdBitmaps = ArrayList<Bitmap>()
    val createdTiles = ArrayList<Tiles>()
    try {
        resolver.openInputStream(uri)?.use { inp -> src.outputStream().use { inp.copyTo(it, IO_BUFFER) } }
            ?: throw IOException("Cannot open PSD file")

        val fileLen = src.length()
        val width: Int
        val height: Int
        val headerChannels: Int
        val depth: Int
        val colorMode: Int
        var palette: ByteArray? = null
        var transparentIndex: Int? = null
        var rawActiveIndex: Int? = null
        var selectedLayerId: Int? = null
        var hasCompositeAlpha = false
        var records = emptyList<PsdLayerRecord>()
        var section5Offset = fileLen

        StreamReader(src, fileLen).use { stream ->
            if (stream.readTag4() != "8BPS") throw IOException("Not a PSD file")
            val version = stream.readUShort()
            if (version != 1) throw IOException("Unsupported PSD version: $version")
            stream.skipExact(6L)
            headerChannels = stream.readUShort()
            val h = stream.readUInt32()
            val w = stream.readUInt32()
            depth = stream.readUShort()
            colorMode = stream.readUShort()

            checkPsdSize(w, h)
            width = w.toInt()
            height = h.toInt()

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
            if (colorMode == MODE_INDEXED) {
                if (colorDataLen < 768L) throw IOException("Invalid PSD indexed palette")
                palette = stream.readBytes(768)
                stream.skipExact(colorDataLen - 768L)
            } else {
                stream.skipExact(colorDataLen)
            }

            val resourcesLen = stream.readUInt32()
            val resourcesEnd = stream.pos + resourcesLen
            while (stream.pos + 4L <= resourcesEnd) {
                val sig = stream.readTag4()
                if (sig != "8BIM") break
                val id = stream.readUShort()
                val nameLen = stream.readUByte()
                val namePad = (1 + nameLen) and 1
                stream.skipExact((nameLen + namePad).toLong())
                val dataSize = stream.readUInt32()
                val dataEnd = minOf(stream.pos + dataSize, resourcesEnd)
                when (id) {
                    1024 -> if (dataSize >= 2L) rawActiveIndex = stream.readUShort()
                    1047 -> if (dataSize >= 2L) transparentIndex = stream.readUShort()
                    1069 -> if (dataSize >= 6L) {
                        val count = stream.readUShort()
                        if (count > 0 && stream.pos + 4L <= dataEnd) selectedLayerId = stream.readInt()
                    }
                }
                val padded = dataSize + (dataSize and 1L)
                stream.skipExact(minOf(dataEnd - stream.pos + (padded - dataSize), resourcesEnd - stream.pos))
            }
            stream.skipExact(resourcesEnd - stream.pos)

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
                        val (compAlpha, parsed) = parseLayerSection(stream, layerInfoEnd)
                        hasCompositeAlpha = compAlpha
                        records = parsed
                    }
                    if (records.isEmpty() && stream.pos < section4End) {
                        stream.skipExact(layerInfoEnd - stream.pos)
                        if (stream.pos + 4L <= section4End) {
                            val globalMaskLen = stream.readUInt32()
                            if (globalMaskLen <= section4End - stream.pos) {
                                stream.skipExact(globalMaskLen)
                                while (stream.pos < section4End) {
                                    var b = stream.readUByte()
                                    while (b == 0 && stream.pos < section4End) b = stream.readUByte()
                                    if (b == 0 || stream.pos + 11L > section4End) break
                                    val sig = buildString(4) {
                                        append(b.toChar())
                                        repeat(3) { append(stream.readUByte().toChar()) }
                                    }
                                    if (sig != "8BIM" && sig != "8B64") break
                                    val key = stream.readTag4()
                                    val blockLen = stream.readUInt32()
                                    val blockEnd = stream.pos + blockLen
                                    if (blockEnd > section4End) throw IOException("Invalid PSD document block length")
                                    if ((key == "Lr16" || key == "Lr32" || key == "Layr") && blockLen >= 2L) {
                                        val (compAlpha, parsed) = parseLayerSection(stream, blockEnd)
                                        hasCompositeAlpha = compAlpha
                                        records = parsed
                                        break
                                    }
                                    stream.skipExact(blockEnd - stream.pos)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Validate every non-empty layer and active mask before decoding pixel data
        for (rec in records) {
            if (rec.sectionType in 1..3) continue
            val lw = rec.lw
            val lh = rec.lh
            if (lw > 0L && lh > 0L) {
                checkPsdSize(lw, lh)
                val activeMask = rec.resolveActiveMask()?.first
                if (activeMask != null) {
                    val mw = activeMask.right.toLong() - activeMask.left.toLong()
                    val mh = activeMask.bottom.toLong() - activeMask.top.toLong()
                    if (mw < 0L || mh < 0L) throw IOException("Invalid PSD mask bounds")
                    if (mw > MAX_SIDE || mh > MAX_SIDE || mw * mh > MAX_PIXELS) {
                        throw BadPsdSize(mw.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), mh.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    }
                }
            }
        }

        val outLayers = ArrayList<Layer>()
        val outBitmaps = ArrayList<Bitmap?>()

        if (records.isNotEmpty()) {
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
                        effective += EffectiveRecord(rec, vis, op, rec.blendKey.toBlend())
                    }
                }
            }
            effective.reverse()

            val baseChannels = baseChannelCount(colorMode)
            var clipBase: Triple<Layer, Bitmap?, LayerMask?>? = null
            val keptOrigIndices = ArrayList<Int>(effective.size)
            val keptLyids = ArrayList<Int?>(effective.size)

            for (eff in effective) {
                val rec = eff.rec
                val opacityPct = ((eff.opacity * MAX_OPACITY + 127) / 255).coerceIn(0, MAX_OPACITY)
                val isClipped = rec.clipping == 1 && clipBase != null
                val effVisible = eff.visible && (!isClipped || clipBase!!.first.visible)
                val lw = rec.lw.toInt()
                val lh = rec.lh.toInt()
                val hasColorOrAlpha = rec.channels.any { it.id in 0 until baseChannels || it.id == -1 }

                var outLayer = Layer(visible = effVisible, opacity = opacityPct, blend = eff.blend)
                var outBmp: Bitmap? = null
                var outMask: LayerMask? = null

                if (lw > 0 && lh > 0 && hasColorOrAlpha && (!isClipped || clipBase?.second != null)) {
                    val readers = ArrayList<ChannelRowReader>(baseChannels + 1)
                    try {
                        val colorReaders = Array(baseChannels) { c ->
                            rec.channels.firstOrNull { it.id == c }?.let { ch ->
                                ChannelRowReader(src, ch.offset, ch.dataLength, lw, lh, depth).also { readers += it }
                            }
                        }
                        val alphaReader = rec.channels.firstOrNull { it.id == -1 }?.let { ch ->
                            ChannelRowReader(src, ch.offset, ch.dataLength, lw, lh, depth).also { readers += it }
                        }
                        val decoded = decodeBitmap(
                            src, lw, lh, depth, colorMode, palette, transparentIndex,
                            colorReaders, alphaReader, whiteMatted = false,
                            clipBase = if (isClipped) clipBase else null,
                            layerTop = rec.top, layerLeft = rec.left
                        )
                        if (decoded != null) {
                            val (bmp, anyTransparent) = decoded
                            if (!anyTransparent) bmp.setHasAlpha(false)
                            val (written, keptBmp) = writeLayer(bmp, Rect(rec.left, rec.top, rec.right, rec.bottom))
                            createdFiles += written.file!!
                            createdBitmaps += keptBmp
                            val activeMask = rec.resolveActiveMask()
                            if (activeMask != null) {
                                outMask = buildLayerMask(src, rec.left, rec.top, lw, lh, depth, activeMask.first, activeMask.second)
                                if (outMask != null) createdTiles += outMask
                            }
                            outLayer = written.copy(visible = effVisible, opacity = opacityPct, blend = eff.blend, mask = outMask?.id)
                            outBmp = keptBmp
                        }
                    } finally {
                        readers.forEach { it.close() }
                    }
                }

                outLayers += outLayer
                outBitmaps += outBmp
                keptOrigIndices += rec.origIndex
                keptLyids += rec.lyid
                if (rec.clipping == 0) clipBase = Triple(outLayer, outBmp, outMask)
            }

            if (outLayers.isEmpty()) {
                outLayers += Layer()
                outBitmaps += null
            }
            val activeIdx = when {
                selectedLayerId != null -> keptLyids.indexOf(selectedLayerId).takeIf { it >= 0 }
                rawActiveIndex != null -> keptOrigIndices.indexOf(rawActiveIndex).takeIf { it >= 0 }
                    ?: keptOrigIndices.indexOfLast { it <= rawActiveIndex }.takeIf { it >= 0 }
                else -> null
            } ?: outLayers.lastIndex

            val id = System.currentTimeMillis()
            return ImportedPsd(
                Project(id, "", width, height, id, outLayers, active = activeIdx.coerceIn(0, outLayers.lastIndex)),
                outBitmaps, createdTiles, suggestedName
            )
        } else {
            val baseChannels = baseChannelCount(colorMode)
            val hasAlpha = hasCompositeAlpha && headerChannels > baseChannels
            if (section5Offset + 2L <= fileLen) {
                val compression: Int
                val rowCounts: IntArray?
                val dataOffset: Long
                StreamReader(src, fileLen).use { s5 ->
                    s5.skipExact(section5Offset)
                    compression = s5.readUShort()
                    if (compression == 1) {
                        rowCounts = IntArray(headerChannels * height) { s5.readUShort() }
                        dataOffset = s5.pos
                    } else if (compression == 0) {
                        rowCounts = null
                        dataOffset = s5.pos
                    } else {
                        throw IOException("Unsupported PSD composite compression: $compression")
                    }
                }
                val readers = ArrayList<ChannelRowReader>(baseChannels + 1)
                try {
                    val rawChBytes = height.toLong() * bytesPerRow(width, depth)
                    var curOffset = dataOffset
                    val chOffsets = LongArray(headerChannels)
                    for (c in 0 until headerChannels) {
                        chOffsets[c] = curOffset
                        curOffset += if (compression == 1) {
                            var sum = 0L
                            val base = c * height
                            for (y in 0 until height) sum += rowCounts!![base + y]
                            sum
                        } else rawChBytes
                    }
                    val colorReaders = Array<ChannelRowReader?>(baseChannels) { c ->
                        ChannelRowReader(
                            src, chOffsets[c], 0L, width, height, depth, compression,
                            rowCounts?.copyOfRange(c * height, (c + 1) * height)
                        ).also { readers += it }
                    }
                    val alphaReader = if (hasAlpha) {
                        ChannelRowReader(
                            src, chOffsets[baseChannels], 0L, width, height, depth, compression,
                            rowCounts?.copyOfRange(baseChannels * height, (baseChannels + 1) * height)
                        ).also { readers += it }
                    } else null

                    val decoded = decodeBitmap(
                        src, width, height, depth, colorMode, palette, transparentIndex,
                        colorReaders, alphaReader, whiteMatted = hasAlpha
                    )
                    if (decoded != null) {
                        val (bmp, anyTransparent) = decoded
                        if (!anyTransparent) bmp.setHasAlpha(false)
                        val (written, keptBmp) = writeLayer(bmp, Rect(0, 0, width, height))
                        createdFiles += written.file!!
                        createdBitmaps += keptBmp
                        outLayers += written
                        outBitmaps += keptBmp
                    }
                } finally {
                    readers.forEach { it.close() }
                }
            }
            if (outLayers.isEmpty()) {
                outLayers += Layer()
                outBitmaps += null
            }
            val id = System.currentTimeMillis()
            return ImportedPsd(
                Project(id, "", width, height, id, outLayers, active = 0),
                outBitmaps, emptyList(), suggestedName
            )
        }
    } catch (e: Throwable) {
        createdBitmaps.forEach { it.recycle() }
        createdTiles.forEach { it.recycle() }
        discardStaged(createdFiles)
        throw e
    } finally {
        src.delete()
    }
}