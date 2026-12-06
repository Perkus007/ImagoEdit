package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import kotlin.math.ceil
import kotlin.math.floor

internal class Healed(private val box: Rect, private val rows: IntBuffer, private val mask: ByteBuffer, private val px: ByteBuffer) {
    fun into(t: Bitmap, x0: Int, y0: Int, opacity: Int) =
        Kernels.healInto(t, x0 - box.left, y0 - box.top, opacity, rows, mask, px)
}

private class CoverageRow(val left: Int, val alpha: ByteArray) {
    fun covers(x: Int): Boolean {
        val i = x - left
        return i in alpha.indices && alpha[i].toInt() != 0
    }
}

/** Off the main thread. Poisson cloning: in the covered area Ω — the source plus a membrane harmonic in Ω, meeting the layer on Ω's rim: the source's texture takes
the surroundings' tone with no seam (the layer's edge is no rim). Keeps only covered tiles in [touched]. Channels are solved one by one */
internal fun Stroke.healed(w: Int, h: Int, rects: IntArray?, maskScale: Float, touched: BooleanArray, cover: (Bitmap, Int, Int) -> Unit,
    render: (Bitmap, Int, Int) -> Unit, base: Bitmap?): Healed? {
    val c = clone ?: return null
    if (touched.none { it }) return null
    var left = Float.MAX_VALUE
    var top = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    var bottom = -Float.MAX_VALUE
    for (i in 0 until xy.size / 2) {
        left = minOf(left, xy[2 * i])
        right = maxOf(right, xy[2 * i])
        top = minOf(top, xy[2 * i + 1])
        bottom = maxOf(bottom, xy[2 * i + 1])
    }
    val box = Rect(floor(left - r).toInt() - 1, floor(top - r).toInt() - 1, ceil(right + r).toInt() + 1, ceil(bottom + r).toInt() + 1)
    if (!box.intersect(0, 0, w, h)) return null
    if (rects != null) {
        val s = Rect()
        for (k in rects.indices step 4) s.union(rects[k], rects[k + 1], rects[k + 2], rects[k + 3])
        s.inset(-1, -1)
        if (!box.intersect(s)) return null
    }
    val bw = box.width()
    val bh = box.height()
    val bands = (bh + TILE - 1) / TILE
    val bandLeft = IntArray(bands) { bw }
    val bandEnd = IntArray(bands)
    // Include the support of the bilinear stretch used by Stroke.cover for large soft tips.
    val reach = r + 1f / maskScale + 1f
    for (i in xy.indices step 2) {
        val x = xy[i] - box.left
        val y = xy[i + 1] - box.top
        val l = floor(x - reach).toInt().coerceAtLeast(0)
        val e = ceil(x + reach).toInt().coerceAtMost(bw)
        if (l >= e) continue
        val first = floor(y - reach).toInt().coerceIn(0, bh)
        val end = ceil(y + reach).toInt().coerceIn(0, bh)
        if (first >= end) continue
        for (b in first / TILE..(end - 1) / TILE) {
            bandLeft[b] = minOf(bandLeft[b], l)
            bandEnd[b] = maxOf(bandEnd[b], e)
        }
    }
    val covered = arrayOfNulls<CoverageRow>(bh)
    val lefts = IntArray(bh) { bw }
    val ends = IntArray(bh)
    var scratch = ByteArray(0)
    for (b in 0 until bands) {
        val bx = bandLeft[b]
        val by = b * TILE
        val width = bandEnd[b] - bx
        if (width <= 0) continue
        val height = minOf(TILE, bh - by)
        val a = createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val stride = a.rowBytes
        try {
            if (scratch.size < stride * height) scratch = ByteArray(stride * height)
            cover(a, box.left + bx, box.top + by)
            a.copyPixelsToBuffer(ByteBuffer.wrap(scratch))
        } finally { a.recycle() }
        for (dy in 0 until height) {
            val start = dy * stride
            var x = 0
            while (x < width && scratch[start + x].toInt() == 0) x++
            if (x == width) continue
            var end = width
            while (scratch[start + end - 1].toInt() == 0) end--
            val y = by + dy
            covered[y] = CoverageRow(bx + x, scratch.copyOfRange(start + x, start + end))
            for (row in maxOf(0, y - 1)..minOf(bh - 1, y + 1)) {
                lefts[row] = minOf(lefts[row], maxOf(0, bx + x - 1))
                ends[row] = maxOf(ends[row], minOf(bw, bx + end + 1))
            }
        }
    }
    val cols = tilesAlong(w, 0)
    for (k in touched.indices) if (touched[k]) {
        val x = k % cols * TILE - box.left
        val y = k / cols * TILE - box.top
        touched[k] = (maxOf(0, y) until minOf(bh, y + TILE)).any { row ->
            val span = covered[row] ?: return@any false
            val start = maxOf(0, x - span.left)
            val end = minOf(span.alpha.size, x + TILE - span.left)
            (start until end).any { span.alpha[it].toInt() != 0 }
        }
    }
    if (touched.none { it }) return null
    // Each packed row holds the stroke and its four-neighbour rim.
    val rows = ByteBuffer.allocateDirect((bh + 1) * 2 * Int.SIZE_BYTES).order(ByteOrder.nativeOrder()).asIntBuffer()
    var cells = 0
    for (y in 0 until bh) {
        rows.put(cells).put(lefts[y])
        cells += (ends[y] - lefts[y]).coerceAtLeast(0)
    }
    rows.put(cells).put(0).rewind()
    val mask = ByteBuffer.allocateDirect(cells)
    for (y in 0 until bh) covered[y]?.let { row ->
        mask.position(rows[2 * y] + row.left - lefts[y])
        mask.put(row.alpha)
    }
    val px = ByteBuffer.allocateDirect(Math.multiplyExact(cells, 4))
    var rim = IntArray(2048)
    var used = 0
    val tile = patchTile(base)
    val raw = ByteArray(TILE * TILE * 4)
    val buf = ByteBuffer.wrap(raw)
    try {
        for (by in 0 until bh step TILE) {
            val bottomRow = minOf(by + TILE, bh)
            var first = bw
            var end = 0
            for (y in by until bottomRow) {
                first = minOf(first, lefts[y])
                end = maxOf(end, ends[y])
            }
            for (bx in first / TILE * TILE until end step TILE) {
                render(tile, box.left + bx + c.dx, box.top + by + c.dy)
                buf.rewind()
                tile.copyPixelsToBuffer(buf)
                for (y in by until bottomRow) {
                    val x = maxOf(bx, lefts[y])
                    val stop = minOf(bx + TILE, ends[y])
                    if (x >= stop) continue
                    px.position((rows[2 * y] + x - lefts[y]) * 4)
                    px.put(raw, ((y - by) * TILE + x - bx) * 4, (stop - x) * 4)
                }
                var drawn = false
                for (y in by until bottomRow) {
                    val row = covered[y]
                    val up = covered.getOrNull(y - 1)
                    val down = covered.getOrNull(y + 1)
                    for (x in maxOf(bx, lefts[y]) until minOf(bx + TILE, ends[y])) {
                        if (row?.covers(x) == true || !(row?.covers(x - 1) == true || row?.covers(x + 1) == true ||
                                up?.covers(x) == true || down?.covers(x) == true)) continue
                        if (!drawn) {
                            render(tile, box.left + bx, box.top + by)
                            buf.rewind()
                            tile.copyPixelsToBuffer(buf)
                            drawn = true
                        }
                        if (used == rim.size) rim = rim.copyOf(Math.multiplyExact(used, 2))
                        val j = ((y - by) * TILE + x - bx) * 4
                        rim[used++] = rows[2 * y] + x - lefts[y]
                        rim[used++] = (raw[j].toInt() and 255) or ((raw[j + 1].toInt() and 255) shl 8) or
                            ((raw[j + 2].toInt() and 255) shl 16) or ((raw[j + 3].toInt() and 255) shl 24)
                    }
                }
            }
        }
    } finally { tile.recycle() }
    mask.rewind()
    px.rewind()
    Kernels.heal(bw, bh, rows, mask, px, rim, used)
    return Healed(box, rows, mask, px)
}
