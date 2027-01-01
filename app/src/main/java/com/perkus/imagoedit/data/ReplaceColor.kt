package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.Rect
import kotlin.math.floor

/** Most samples (= kernels.c SAMPLES) */
const val SAMPLES = 5

/** Replace color: px near any of the samples [from] (ARGB, ≤ SAMPLES; each on its own) toward [to] at [opacity] (0 — erased), by [threshold] and [amount];
0..1. [seeds] — Contiguous: only px joined to these canvas px (null — any). Native (kernels.c): Oklab, shades and edges carried */
data class Recolor(val from: List<Int>, val to: Int, val opacity: Float, val threshold: Float, val amount: Float, val seeds: List<Point>?) {
    /** Changes nothing: a sample's px are carried as its shades */
    val idle get() = amount <= 0f || from.isEmpty() || opacity >= 1f && from.all { it == to }

    /** [src]'s px into [dst] (as large; null — only tells; may be [src]), only where [only] (null — all; a byte per px) isn't 0; true — some change. Any thread */
    fun swap(src: Bitmap, dst: Bitmap? = src, only: ByteArray? = null) = Kernels.replace(src, dst, from.toIntArray(), to, opacity, threshold, amount, only, src.colorTables)

    /** Contiguous (null — not): the px of [r] joined to [seeds]' px (their centers placed in r's px by [m]) through px it replaces at all, 4-connected. [render]
    gives the px from (x, y) in a TILE² bitmap of worker's (null — none there) */
    internal fun joined(r: Rect, m: Matrix, render: (worker: Int, x: Int, y: Int) -> Bitmap?): Joined? {
        val s = seeds ?: return null
        val at = FloatArray(2 * s.size) { i -> (if (i % 2 == 0) s[i / 2].x else s[i / 2].y) + 0.5f }.also { m.mapPoints(it) }
        val w = r.width()
        val h = r.height()
        val grid = ByteArray(w * h)
        val cols = (w + TILE - 1) / TILE
        val near = arrayOfNulls<ByteArray>(WORKERS)
        val samples = from.toIntArray()
        parallel(cols * ((h + TILE - 1) / TILE)) { wk, k ->
            val x = k % cols * TILE
            val y = k / cols * TILE
            val b = render(wk, r.left + x, r.top + y) ?: return@parallel
            val f = near[wk] ?: ByteArray(TILE * TILE).also { near[wk] = it }
            if (!Kernels.near(b, samples, threshold, f, b.colorTables)) return@parallel
            for (j in 0 until minOf(TILE, h - y)) System.arraycopy(f, j * TILE, grid, (y + j) * w + x, minOf(TILE, w - x))
        }
        for (i in at.indices step 2) {
            val x = floor(at[i]).toInt() - r.left
            val y = floor(at[i + 1]).toInt() - r.top
            if (x in 0 until w && y in 0 until h) grid.flood(w, y * w + x)
        }
        return Joined(r, grid)
    }
}

/** Contiguous's px of [r]: FILLED in [grid], a byte per px */
internal class Joined(private val r: Rect, private val grid: ByteArray) {
    /** [out] (TILE², a row TILE) gets 1 where the px from ([x], [y]) are joined, else 0; none → false */
    fun at(x: Int, y: Int, out: ByteArray): Boolean {
        out.fill(0)
        val w = r.width()
        val bx = x - r.left
        val by = y - r.top
        var any = false
        for (j in maxOf(0, -by) until minOf(TILE, r.height() - by)) {
            val row = (by + j) * w + bx
            for (i in maxOf(0, -bx) until minOf(TILE, w - bx)) if (grid[row + i] == FILLED) { out[j * TILE + i] = 1; any = true }
        }
        return any
    }
}
