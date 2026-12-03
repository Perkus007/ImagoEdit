package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

private val SIG_8BPS = byteArrayOf('8'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(), 'S'.code.toByte())
private val SIG_8BIM = byteArrayOf('8'.code.toByte(), 'B'.code.toByte(), 'I'.code.toByte(), 'M'.code.toByte())

private fun Blend.psdKey(): ByteArray = when (this) {
    Blend.NORMAL -> "norm"
    Blend.DARKEN -> "dark"
    Blend.MULTIPLY -> "mul "
    Blend.LIGHTEN -> "lite"
    Blend.SCREEN -> "scrn"
    Blend.OVERLAY -> "over"
    Blend.SOFT_LIGHT -> "sLit"
    Blend.DIFFERENCE -> "diff"
    Blend.EXCLUSION -> "smud"
    Blend.COLOR -> "colr"
}.toByteArray(Charsets.US_ASCII)

private class PsdLayerMeta(
    val name: String,
    val layerId: Int,
    val top: Int,
    val left: Int,
    val bottom: Int,
    val right: Int,
    val channels: List<Pair<Int, Long>>,
    val blendKey: ByteArray,
    val opacity: Int,
    val flags: Int,
    val maskRect: Rect?
)

private fun Rect.oriented(orient: Int, fw: Int, fh: Int): Rect {
    val f = RectF(this)
    orientMatrix(orient, fw, fh).mapRect(f)
    return Rect().also { f.round(it) }
}

private fun packBits(src: ByteArray, len: Int, dst: ByteArray): Int {
    var i = 0
    var o = 0
    while (i < len) {
        val b = src[i]
        var run = 1
        while (i + run < len && run < 128 && src[i + run] == b) run++
        if (run >= 3) {
            dst[o++] = (1 - run).toByte()
            dst[o++] = b
            i += run
        } else {
            val litStart = i
            i += run
            while (i < len && i - litStart < 128) {
                if (i + 2 < len && src[i] == src[i + 1] && src[i] == src[i + 2]) break
                i++
            }
            val litLen = i - litStart
            dst[o++] = (litLen - 1).toByte()
            System.arraycopy(src, litStart, dst, o, litLen)
            o += litLen
        }
    }
    return o
}

private fun writeRleChannel(raf: RandomAccessFile, w: Int, h: Int, rowBuf: ByteArray, rleBuf: ByteArray, ioBuf: ByteArray, fillRow: (Int) -> Unit): Long {
    val start = raf.filePointer
    if (w <= 0 || h <= 0) {
        raf.writeShort(0)
        return 2L
    }
    raf.writeShort(1)
    val countsPos = raf.filePointer
    val counts = ByteArray(h * 2)
    raf.write(counts)
    var pos = 0
    fun flush() { if (pos > 0) { raf.write(ioBuf, 0, pos); pos = 0 } }
    for (y in 0 until h) {
        fillRow(y)
        val n = packBits(rowBuf, w, rleBuf)
        counts[y * 2] = (n ushr 8).toByte()
        counts[y * 2 + 1] = n.toByte()
        if (pos + n > ioBuf.size) {
            flush()
            if (n > ioBuf.size) raf.write(rleBuf, 0, n)
            else { System.arraycopy(rleBuf, 0, ioBuf, 0, n); pos = n }
        } else {
            System.arraycopy(rleBuf, 0, ioBuf, pos, n)
            pos += n
        }
    }
    flush()
    val end = raf.filePointer
    raf.seek(countsPos)
    raf.write(counts)
    raf.seek(end)
    val len = end - start
    if (len > 0xFFFFFFFFL) throw IOException("PSD channel is too large")
    return len
}

/** Reads an oriented scanline slice [ox0]..<[ox0]+[len] at row [oy] into [px] */
private fun readOrientedPixels(
    bmp: Bitmap?, mask: LayerMask?, patch: Tiles?, orient: Int, fw: Int, fh: Int,
    ox0: Int, oy: Int, len: Int, px: IntArray, tmp: IntArray
) {
    val flip = orient >= 4
    val r = orient and 3
    val alongX = (r and 1) == 0
    val reverse = when (r) { 0 -> flip; 1 -> true; 2 -> !flip; else -> false }
    val fixed = when (r) {
        0 -> oy
        1 -> if (flip) fw - 1 - oy else oy
        2 -> fh - 1 - oy
        else -> if (flip) oy else fw - 1 - oy
    }
    val start = if (reverse) (if (alongX) fw else fh) - (ox0 + len) else ox0
    readLine(bmp, mask, patch, px, if (alongX) start else fixed, if (alongX) fixed else start, alongX, len, tmp)
    if (reverse) {
        var a = 0
        var b = len - 1
        while (a < b) {
            val t = px[a]; px[a] = px[b]; px[b] = t
            a++; b--
        }
    }
}

/** Reads an oriented mask scanline slice as PSD mask values (255 = visible, 0 = hidden) */
private fun readOrientedMask(
    mask: LayerMask, orient: Int, fw: Int, fh: Int,
    ox0: Int, oy: Int, len: Int, out: ByteArray, tmp: IntArray
) {
    val flip = orient >= 4
    val r = orient and 3
    val alongX = (r and 1) == 0
    val reverse = when (r) { 0 -> flip; 1 -> true; 2 -> !flip; else -> false }
    val fixed = when (r) {
        0 -> oy
        1 -> if (flip) fw - 1 - oy else oy
        2 -> fh - 1 - oy
        else -> if (flip) oy else fw - 1 - oy
    }
    val start = if (reverse) (if (alongX) fw else fh) - (ox0 + len) else ox0
    val x0 = if (alongX) start else fixed
    val y0 = if (alongX) fixed else start
    val cols = mask.cols(0)
    var i = 0
    while (i < len) {
        val fx = if (alongX) x0 + i else x0
        val fy = if (alongX) y0 else y0 + i
        val run = minOf(len - i, TILE - (if (alongX) fx else fy) % TILE)
        val tile = mask.levels[0][fy / TILE * cols + fx / TILE]
        if (tile == null) {
            for (j in 0 until run) out[if (reverse) len - 1 - (i + j) else i + j] = 0xFF.toByte()
        } else {
            if (alongX) tile.getPixels(tmp, 0, run, fx % TILE, fy % TILE, run, 1)
            else tile.getPixels(tmp, 0, 1, fx % TILE, fy % TILE, 1, run)
            for (j in 0 until run) {
                val erased = tmp[j] ushr 24
                out[if (reverse) len - 1 - (i + j) else i + j] = (255 - erased).toByte()
            }
        }
        i += run
    }
}

private fun DataOutputStream.writeUnicodeString(s: String) {
    writeInt(s.length)
    write(s.toByteArray(Charsets.UTF_16BE))
}

private fun DataOutputStream.writeResource(id: Int, data: ByteArray) {
    write(SIG_8BIM)
    writeShort(id)
    writeShort(0)
    writeInt(data.size)
    write(data)
    if ((data.size and 1) != 0) writeByte(0)
}

private fun buildImageResources(activeIndex: Int, icc: ByteArray): ByteArray {
    val bos = ByteArrayOutputStream()
    val out = DataOutputStream(bos)

    val resInfo = ByteArrayOutputStream(16).also { b ->
        DataOutputStream(b).apply {
            writeInt(72 shl 16); writeShort(1); writeShort(1)
            writeInt(72 shl 16); writeShort(1); writeShort(1)
        }
    }.toByteArray()
    out.writeResource(1005, resInfo)

    out.writeResource(1024, byteArrayOf((activeIndex ushr 8).toByte(), activeIndex.toByte()))
    out.writeResource(1039, icc)

    val versionInfo = ByteArrayOutputStream().also { b ->
        DataOutputStream(b).apply {
            writeInt(1)
            writeByte(1)
            writeUnicodeString("ImagoEdit")
            writeUnicodeString("ImagoEdit")
            writeInt(1)
        }
    }.toByteArray()
    out.writeResource(1057, versionInfo)

    val selIds = ByteArrayOutputStream(6).also { b ->
        DataOutputStream(b).apply {
            writeShort(1)
            writeInt(activeIndex + 1)
        }
    }.toByteArray()
    out.writeResource(1069, selIds)

    return bos.toByteArray()
}

private fun buildLayerRecords(metas: List<PsdLayerMeta>): ByteArray {
    val bos = ByteArrayOutputStream()
    val out = DataOutputStream(bos)
    for (m in metas) {
        out.writeInt(m.top)
        out.writeInt(m.left)
        out.writeInt(m.bottom)
        out.writeInt(m.right)
        out.writeShort(m.channels.size)
        for ((chId, chLen) in m.channels) {
            out.writeShort(chId)
            out.writeInt(chLen.toInt())
        }
        out.write(SIG_8BIM)
        out.write(m.blendKey)
        out.writeByte(m.opacity)
        out.writeByte(0)
        out.writeByte(m.flags)
        out.writeByte(0)

        val extra = ByteArrayOutputStream().also { eb ->
            val eo = DataOutputStream(eb)
            val mr = m.maskRect
            if (mr == null) {
                eo.writeInt(0)
            } else {
                eo.writeInt(20)
                eo.writeInt(mr.top)
                eo.writeInt(mr.left)
                eo.writeInt(mr.bottom)
                eo.writeInt(mr.right)
                eo.writeByte(255)
                eo.writeByte(0)
                eo.writeShort(0)
            }
            eo.writeInt(0)

            val nameBytes = m.name.toByteArray(Charsets.US_ASCII)
            val nameLen = minOf(nameBytes.size, 31)
            eo.writeByte(nameLen)
            eo.write(nameBytes, 0, nameLen)
            repeat((4 - (1 + nameLen) % 4) % 4) { eo.writeByte(0) }

            eo.write(SIG_8BIM)
            eo.write("luni".toByteArray(Charsets.US_ASCII))
            eo.writeInt(4 + m.name.length * 2)
            eo.writeUnicodeString(m.name)

            eo.write(SIG_8BIM)
            eo.write("lyid".toByteArray(Charsets.US_ASCII))
            eo.writeInt(4)
            eo.writeInt(m.layerId)

            eo.write(SIG_8BIM)
            eo.write("iOpa".toByteArray(Charsets.US_ASCII))
            eo.writeInt(4)
            eo.writeByte(255)
            eo.writeByte(0)
            eo.writeByte(0)
            eo.writeByte(0)
        }.toByteArray()

        out.writeInt(extra.size)
        out.write(extra)
    }
    return bos.toByteArray()
}

private fun copyFileTo(src: File, out: DataOutputStream, buf: ByteArray) {
    src.inputStream().use { inp ->
        while (true) {
            val n = inp.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
    }
}

/** Writes a Photoshop-compatible 8-bit RGB PSD with layers, masks, blend modes, ICC profile, and white-matted composite */
internal fun ProjectStore.writePsd(p: Project, dst: File, cacheDir: File) {
    val layers = p.layers.ifEmpty { listOf(Layer()) }
    if (layers.size > Short.MAX_VALUE) throw IOException("Too many layers for PSD")
    val paints = MaskPaints()
    val tmp = ByteArray(TILE * 4)
    val tileTmp = IntArray(TILE)
    val ioBuf = ByteArray(IO_BUFFER)
    val scratch = File.createTempFile("psd_ch_", ".tmp", cacheDir)
    var merged: Bitmap? = null
    try {
        val metas = ArrayList<PsdLayerMeta>(layers.size)
        var channelsLen: Long
        RandomAccessFile(scratch, "rw").use { raf ->
            for ((index, l) in layers.withIndex()) {
                val bmp = l.file?.let { decodeLayer(p, l) }
                var mask: LayerMask? = null
                var patch: Tiles? = null
                try {
                    mask = readMask(p, l)
                    patch = readPatch(p, l, bmp)
                    if (l.visible && l.hasImage) {
                        val target = merged ?: p.canvasBitmap(bmp).also { merged = it }
                        Canvas(target).drawLayer(l, bmp, mask, patch, paints)
                    }

                    val fw = l.fileW
                    val fh = l.fileH
                    val patchOnly = bmp == null && patch != null
                    val orientedArea = when {
                        !l.hasImage || l.w <= 0 || l.h <= 0 -> null
                        patchOnly -> patch!!.bounds().takeUnless { it.isEmpty }?.oriented(l.orient, fw, fh)
                        else -> Rect(0, 0, l.w, l.h)
                    }

                    // Keep erase mask as a PSD raster mask only when no patch cutOut tiles exist
                    val userMask = if (bmp != null && mask != null && patch == null) mask else null
                    val maskOriented = userMask?.bounds()?.takeUnless { it.isEmpty }?.oriented(l.orient, fw, fh)
                    val maskCanvasRect = maskOriented?.let { Rect(l.x + it.left, l.y + it.top, l.x + it.right, l.y + it.bottom) }

                    val layerChannels = ArrayList<Pair<Int, Long>>(5)
                    val top: Int
                    val left: Int
                    val bottom: Int
                    val right: Int

                    if (orientedArea == null || orientedArea.isEmpty) {
                        top = 0; left = 0; bottom = 0; right = 0
                        for (chId in intArrayOf(-1, 0, 1, 2)) {
                            raf.writeShort(0)
                            layerChannels += chId to 2L
                        }
                    } else {
                        left = l.x + orientedArea.left
                        top = l.y + orientedArea.top
                        right = l.x + orientedArea.right
                        bottom = l.y + orientedArea.bottom
                        val lw = orientedArea.width()
                        val lh = orientedArea.height()
                        val px = IntArray(lw)
                        val rowBuf = ByteArray(lw)
                        val rleBuf = ByteArray(lw + (lw ushr 7) + 2)
                        val bakeMask = if (userMask == null) mask else null
                        val channelSpecs = intArrayOf(-1, 24, 0, 16, 1, 8, 2, 0)
                        for (k in channelSpecs.indices step 2) {
                            val chId = channelSpecs[k]
                            val shift = channelSpecs[k + 1]
                            val chLen = writeRleChannel(raf, lw, lh, rowBuf, rleBuf, ioBuf) { y ->
                                readOrientedPixels(bmp, bakeMask, patch, l.orient, fw, fh, orientedArea.left, orientedArea.top + y, lw, px, tileTmp)
                                for (x in 0 until lw) rowBuf[x] = (px[x] ushr shift).toByte()
                            }
                            layerChannels += chId to chLen
                        }
                    }

                    if (userMask != null && maskOriented != null) {
                        val mw = maskOriented.width()
                        val mh = maskOriented.height()
                        val mRow = ByteArray(mw)
                        val mRle = ByteArray(mw + (mw ushr 7) + 2)
                        val mLen = writeRleChannel(raf, mw, mh, mRow, mRle, ioBuf) { y ->
                            readOrientedMask(userMask, l.orient, fw, fh, maskOriented.left, maskOriented.top + y, mw, mRow, tileTmp)
                        }
                        layerChannels += -2 to mLen
                    }

                    metas += PsdLayerMeta(
                        name = "Layer ${index + 1}",
                        layerId = index + 1,
                        top = top,
                        left = left,
                        bottom = bottom,
                        right = right,
                        channels = layerChannels,
                        blendKey = l.blend.psdKey(),
                        opacity = l.alpha255,
                        flags = if (l.visible) 0 else 0x02,
                        maskRect = maskCanvasRect
                    )
                } finally {
                    bmp?.recycle()
                    mask?.recycle()
                    patch?.recycle()
                }
            }
            channelsLen = raf.filePointer
        }

        val comp = merged ?: p.canvasBitmap(null).also { merged = it }
        val activeIndex = p.active.coerceIn(0, metas.lastIndex)
        val resources = buildImageResources(activeIndex, comp.icc())
        val layerRecords = buildLayerRecords(metas)

        val layerInfoUnpadded = 2L + layerRecords.size + channelsLen
        val layerInfoPad = (layerInfoUnpadded and 1L).toInt()
        val layerInfoLen = layerInfoUnpadded + layerInfoPad
        val section4Len = 4L + layerInfoLen + 4L
        if (section4Len > 0xFFFFFFFFL) throw IOException("PSD file is too large")

        DataOutputStream(dst.outputStream().buffered(IO_BUFFER)).use { out ->
            // Section 1: File Header (26 bytes)
            out.write(SIG_8BPS)
            out.writeShort(1)
            out.write(ByteArray(6))
            out.writeShort(4)
            out.writeInt(p.height)
            out.writeInt(p.width)
            out.writeShort(8)
            out.writeShort(3)

            // Section 2: Color Mode Data
            out.writeInt(0)

            // Section 3: Image Resources
            out.writeInt(resources.size)
            out.write(resources)

            // Section 4: Layer and Mask Information
            out.writeInt(section4Len.toInt())
            out.writeInt(layerInfoLen.toInt())
            out.writeShort(-metas.size)
            out.write(layerRecords)
            copyFileTo(scratch, out, ioBuf)
            if (layerInfoPad != 0) out.writeByte(0)
            out.writeInt(0)

            // Section 5: Composite Image Data (RLE, planar RGBA with white-matted RGB)
            val cw = p.width
            val ch = p.height
            val compCounts = ShortArray(4 * ch)
            val compPx = IntArray(cw)
            val compRow = ByteArray(cw)
            val compRle = ByteArray(cw + (cw ushr 7) + 2)
            scratch.outputStream().buffered(IO_BUFFER).use { chOut ->
                for (channel in 0..3) {
                    val shift = when (channel) { 0 -> 16; 1 -> 8; 2 -> 0; else -> 24 }
                    for (y in 0 until ch) {
                        comp.getPixels(compPx, 0, cw, 0, y, cw, 1)
                        if (channel < 3) {
                            for (x in 0 until cw) {
                                val c = compPx[x]
                                val a = c ushr 24
                                val v = c ushr shift and 0xFF
                                compRow[x] = ((v * a + 255 * (255 - a) + 127) / 255).toByte()
                            }
                        } else {
                            for (x in 0 until cw) compRow[x] = (compPx[x] ushr 24).toByte()
                        }
                        val n = packBits(compRow, cw, compRle)
                        compCounts[channel * ch + y] = n.toShort()
                        chOut.write(compRle, 0, n)
                    }
                }
            }
            out.writeShort(1)
            for (c in compCounts) out.writeShort(c.toInt() and 0xFFFF)
            copyFileTo(scratch, out, ioBuf)
        }
    } finally {
        merged?.recycle()
        scratch.delete()
    }
}