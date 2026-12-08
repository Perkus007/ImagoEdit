package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.nio.ByteBuffer
import kotlin.math.ceil

const val BLUR_EXACT = 8f // σ при запекании (и наибольший живой), px: шире — в уменьшенной копии
private const val CELLS = TILE / 4 // поле 3σ, px растра, с которого окрестность плитки берётся из общих ячеек: её прямой рендер уже ≥ 2,25 плитки

/** A [w]×[h] raster, Gaussian-blurred by σ [sigma] (raster px) tile by tile, raster edge repeated; σ over [limit] — in a copy 2ⁿ× smaller, stretched back.
3σ ≥ CELLS: the copy comes from cells — TILE blocks drawn once each and halved, shared by the tiles around; else each tile draws its surroundings itself.
Tiles may be made on several threads at once */
class Blurred(private val w: Int, private val h: Int, private val sigma: Float, private val limit: Float) : Filter {
    private val n = run { var n = 0; while (TILE shr n > 1 && sigma / (1 shl n) > limit) n++; n }
    private val cols = (w + TILE - 1) / TILE
    private val cells = if (3 * sigma >= CELLS) arrayOfNulls<ByteArray>(cols * ((h + TILE - 1) / TILE)) else null
    private val locks = Array(cells?.size ?: 0) { Any() } // a cell is made once, the others wait for it
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** [out] (TILE²) gets tile ([x0], [y0]) of the raster [render] draws (the calling thread's) */
    override fun into(out: Bitmap, x0: Int, y0: Int, render: (Bitmap, Int, Int) -> Unit) {
        renderBlur(out, x0, y0, render) { b, a ->
            Kernels.gaussianBlur(b, sigma * b.width / a.width(), sigma * b.height / a.height())
            Canvas(out).drawBitmap(b, null, RectF(a).apply { offset(-x0.toFloat(), -y0.toFloat()) }, paint)
        }
    }

    internal fun glowInto(out: Bitmap, inside: Bitmap?, x0: Int, y0: Int, gain: Float, contour: Boolean, render: (Bitmap, Int, Int) -> Unit): Boolean {
        inside?.eraseColor(Color.TRANSPARENT)
        var covered = false
        renderBlur(out, x0, y0, render) { b, a ->
            covered = Kernels.glowBlur(b, out, inside, x0, y0, a.left - x0, a.top - y0, a.width(), a.height(), sigma, gain, contour)
        }
        return covered
    }

    private inline fun renderBlur(out: Bitmap, x0: Int, y0: Int, noinline render: (Bitmap, Int, Int) -> Unit, draw: (Bitmap, Rect) -> Unit) {
        val a = Rect() // raster px the copy covers
        val c = cells
        val b = if (c == null) around(out, x0, y0, a, render) else gathered(c, out, x0, y0, a, render)
        out.eraseColor(Color.TRANSPARENT)
        if (b == null) return
        try { draw(b, a) } finally { b.recycle() }
    }

    /** The tile's surroundings drawn at full size, halved while σ is over the limit */
    private fun around(out: Bitmap, x0: Int, y0: Int, a: Rect, render: (Bitmap, Int, Int) -> Unit): Bitmap? {
        val m = ceil(3 * sigma).toInt()
        a.set(x0 - m, y0 - m, x0 + TILE + m, y0 + TILE + m)
        if (!a.intersect(0, 0, w, h)) return null
        val src = out.blankLike(a.width(), a.height())
        render(src, a.left, a.top)
        val s = src.halveWhile({ sigma * it.width / a.width() > limit }, { sigma * it.height / a.height() > limit })
        if (s !== src) src.recycle()
        return if (s.isMutable) s else (s.copy(Bitmap.Config.ARGB_8888, true) ?: throw OutOfMemoryError()).also { s.recycle() }
    }

    /** The tile's surroundings 2ⁿ× smaller, from [cells]; [out] is drawn in meanwhile */
    private fun gathered(cells: Array<ByteArray?>, out: Bitmap, x0: Int, y0: Int, a: Rect, render: (Bitmap, Int, Int) -> Unit): Bitmap? {
        val c = TILE shr n
        val m = ceil(3 * sigma / (1 shl n)).toInt()
        val g = Rect((x0 shr n) - m, (y0 shr n) - m, (x0 shr n) + c + m, (y0 shr n) + c + m)
        if (!g.intersect(0, 0, (w + (1 shl n) - 1) shr n, (h + (1 shl n) - 1) shr n)) return null
        val gw = g.width()
        val px = ByteArray(4 * gw * g.height())
        for (y in g.top until g.bottom) {
            var x = g.left
            while (x < g.right) {
                val run = minOf(g.right - x, c - x % c)
                System.arraycopy(cell(cells, y / c * cols + x / c, out, render), 4 * (y % c * c + x % c), px, 4 * ((y - g.top) * gw + x - g.left), 4 * run)
                x += run
            }
        }
        a.set(g.left shl n, g.top shl n, g.right shl n, g.bottom shl n)
        return out.blankLike(gw, g.height()).apply { copyPixelsFromBuffer(ByteBuffer.wrap(px)) }
    }

    /** Block [k] drawn into [scratch] (TILE²), edge px repeated past the raster (the halved edge isn't faded), halved n times */
    private fun cell(cells: Array<ByteArray?>, k: Int, scratch: Bitmap, render: (Bitmap, Int, Int) -> Unit): ByteArray = synchronized(locks[k]) {
        cells[k] ?: run {
            val x = k % cols * TILE
            val y = k / cols * TILE
            render(scratch, x, y)
            val vw = minOf(TILE, w - x)
            val vh = minOf(TILE, h - y)
            if (vw < TILE || vh < TILE) scratch.clampPad(vw, vh, ByteArray(4 * TILE * TILE))
            val s = scratch.halveWhile({ it.width > TILE shr n }, { it.height > TILE shr n })
            ByteArray(s.byteCount).also { s.copyPixelsToBuffer(ByteBuffer.wrap(it)); if (s !== scratch) s.recycle(); cells[k] = it }
        }
    }
}
