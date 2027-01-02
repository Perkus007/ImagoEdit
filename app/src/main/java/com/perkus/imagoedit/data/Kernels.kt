package com.perkus.imagoedit.data

import android.graphics.Bitmap
import androidx.annotation.Keep
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer

/** Native image processing and export */
@Keep
internal object Kernels {
    init { System.loadLibrary("imagoedit") }

    external fun writeAvif(bitmap: Bitmap, fd: Int, quality: Int, alpha: Boolean, icc: ByteArray?)
    external fun aomLicense(): String

    external fun deform(src: Bitmap, dst: Bitmap, mesh: FloatBuffer, divisions: Int, left: Int, top: Int, step: Int, first: Int, end: Int)

    /** [sums] carries the unrounded row if its source footprint spans multiple decoded strips. */
    external fun lanczos(src: Bitmap, dst: Bitmap, left: Double, top: Double, dx: Double, dy: Double, dstY: Int, rows: Int,
        srcY: Int = 0, srcHeight: Int = src.height, sums: FloatArray? = null)

    /** One dab into a square tile. [mask] is its optional edge-aware cut. */
    external fun visit(x: Float, y: Float, px: Float, py: Float, r: Float, bx: Int, by: Int, side: Int, drawing: Boolean, lut: FloatArray, state: FloatArray, out: ByteArray,
        mask: ByteArray?, mx: Int, my: Int, mw: Int, mh: Int)

    /** Edges.cut: [out] (a byte per px of [src]) gets the dab at ([x], [y]), radius [r], cut to its center's area — px fully like it up to [tolerance], not at all
    from [limit] — holes in it of up to [hole] px filled; [src] — premultiplied RGBA of the [w]×[h] raster px from ([x0], [y0]) */
    external fun edges(src: ByteArray, x0: Int, y0: Int, w: Int, h: Int, x: Float, y: Float, r: Float, antialias: Boolean, tolerance: Int, limit: Int, hole: Int, out: ByteArray)

    /** [ranges] up to [rangeEnd] holds start/end pairs of dab indices in [xy], ends exclusive. */
    external fun visits(xy: FloatArray, ranges: IntArray, rangeEnd: Int, s: Float, r: Float, bx: Int, by: Int, bw: Int, bh: Int, stride: Int,
        drawing: Boolean, lut: FloatArray, state: FloatArray, out: ByteArray)

    /** Average 2×2 pixels of [src] into quadrant ([dx], [dy]) of [dst]. Separate square buffers, [bpp] is 1 or 4. */
    external fun halveInto(src: ByteArray, dst: ByteArray, side: Int, bpp: Int, dx: Int, dy: Int)

    external fun readLine(src: Bitmap, x: Int, y: Int, horizontal: Boolean, out: IntArray, offset: Int, count: Int, source: ByteBuffer?, target: ByteBuffer?)

    external fun moveBackdrop(src: Bitmap, dst: Bitmap, cover: Bitmap, top: Int, normal: Boolean, source: ByteBuffer?, target: ByteBuffer?)

    external fun gaussianBlur(bitmap: Bitmap, sigmaX: Float, sigmaY: Float)

    external fun glowAlphaMoments(bitmap: Bitmap)

    external fun glowBlur(src: Bitmap, out: Bitmap, inside: Bitmap?, x0: Int, y0: Int, left: Int, top: Int, width: Int, height: Int,
        sigma: Float, gain: Float, contour: Boolean): Boolean

    external fun heal(w: Int, h: Int, rows: IntBuffer, mask: ByteBuffer, pixels: ByteBuffer, rim: IntArray, used: Int)

    external fun healInto(tile: Bitmap, x: Int, y: Int, opacity: Int, rows: IntBuffer, mask: ByteBuffer, pixels: ByteBuffer)

    /** Recolor.swap: [src]'s px (ARGB_8888) into [dst] (as large; null — only tells; may be src), only where [only] (null — all; a byte per px) isn't 0;
    [from] — 1..SAMPLES samples. true — some px change */
    external fun replace(src: Bitmap, dst: Bitmap?, from: IntArray, to: Int, opacity: Float, threshold: Float, amount: Float, only: ByteArray?, profile: ByteBuffer?): Boolean

    /** Recolor.joined: [out] (a byte per [src]'s px) gets MATCH where Recolor replaces the px at all, else 0; true — some */
    external fun near(src: Bitmap, from: IntArray, threshold: Float, out: ByteArray, profile: ByteBuffer?): Boolean

    /** Relight's: the luminance ratio Highlights and Shadows (−1..1) give a px by its surroundings' lightness */
    external fun gains(highlights: Float, shadows: Float): FloatArray

    /** Relight's: luminance by lightness after Whites and Blacks (−1..1) */
    external fun points(whites: Float, blacks: Float): FloatArray

    /** Relight.adjust: [src]'s px (ARGB_8888; its px (0, 0) at file px ([x], [y]), each [s] file px a side) into [dst] (as large; null — only tells; may be src):
    by [gains] at the surroundings' lightness, then [points], then [levels] (three 256-entry channel tables). true — some px change */
    external fun relight(src: Bitmap, dst: Bitmap?, x: Int, y: Int, s: Int, gains: FloatArray?, base: FloatArray?, cells: IntArray?, points: FloatArray?, levels: FloatArray?, profile: ByteBuffer?): Boolean

    /** Relight's Guide: [out] gets Σα, ΣαL, ΣαL² (L — lightness) of each of [src]'s cells 2ⁿ px a side (a row of them ⌈width / 2ⁿ⌉) over src's px
    [x0]..[x1) × [y0]..[y1), the rest 0 */
    external fun lightness(src: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int, n: Int, out: FloatArray, profile: ByteBuffer?)

    /** [out]'s px (i, j) — [src]'s (i + [m], j + m) through the unsharp mask of the luma, σ [sigma] px, [amount]×; src — out's px with m px
    (the kernel's radius, ≤ 16) about them */
    external fun sharpen(src: Bitmap, out: Bitmap, m: Int, sigma: Float, amount: Float, profile: ByteBuffer?)

    external fun grain(out: Bitmap, x0: Int, y0: Int, amount: Int)

    /** Streaked.into: [out]'s px (p, s) — x, y if [alongX], else y, x — from ([p0], [s0]) the box average of [src]'s px (p + k, s + r(p + k) − r(p)) for |k| ≤ [n],
    those at |k| = n + 1 weighing [edge]; [r] — r(i) from p0 − n − 1. src — rendered from ([pa], [sa]), its px clamped */
    external fun streak(src: Bitmap, out: Bitmap, alongX: Boolean, pa: Int, sa: Int, p0: Int, s0: Int, n: Int, edge: Float, r: IntArray)
}
