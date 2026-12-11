package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import com.perkus.imagoedit.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private const val BLUR_MAX = 0.05f // σ размытия на 100%: доля средней стороны холста √(w·h)
private const val STREAK_MAX = 0.15f // длина направленного размытия на 100%: доля средней стороны холста
private const val GLOW_GAIN = 4f // усиление непрозрачности свечения на 100% интенсивности
private const val REACH_SIGMAS = 3.5f // охват размытия в σ: три бокса и растянутая уменьшенная копия
const val MAX_OFFSET = 100 // смещение тени, px холста
val ANGLES = -180..180

/** The carousel's; ReplaceColor — CorrectionTool's (Correction.kt Recolor), the rest — filters */
enum class Effect(override val title: Int, override val image: Int) : CarouselItem {
    GaussianBlur(R.string.effect_gaussian_blur, R.drawable.effect_gaussian_blur),
    MotionBlur(R.string.effect_motion_blur, R.drawable.effect_motion_blur),
    ReplaceColor(R.string.correction_replace_color, R.drawable.correction_replace_color),
    Shadow(R.string.effect_shadow, R.drawable.effect_shadow),
    Glow(R.string.effect_glow, R.drawable.effect_glow)
}

/** [pct] of [max]·[side], squared: fine steps at the low end */
private fun share(pct: Float, side: Float, max: Float) = (pct / MAX_PCT).let { it * it } * max * side

/** Gaussian blur's σ in canvas px; [side] is √(w·h). */
fun blurSigma(pct: Float, side: Float) = (pct / MAX_PCT) * BLUR_MAX * side

fun castSigma(pct: Int, side: Float) = share(pct.toFloat(), side, BLUR_MAX)

/** Directional blur's length, canvas px */
fun streakLength(pct: Float, side: Float) = share(pct, side, STREAK_MAX)

/** How far a blur of σ [sigma] spreads, px */
fun blurReach(sigma: Float) = ceil(REACH_SIGMAS * sigma).toInt() + 1

fun glowGain(pct: Int) = GLOW_GAIN * pct / MAX_PCT

/** [deg]° clockwise from +x (canvas px, y down) as a unit vector */
fun angleVector(deg: Int) = Math.toRadians(deg.toDouble()).let { floatArrayOf(cos(it).toFloat(), sin(it).toFloat()) }

/** Makes tile (x0, y0) of a raster into out from the raster render draws from (x, y) into a bitmap (the calling thread's). Tiles may be made on several
threads at once */
fun interface Filter {
    fun into(out: Bitmap, x0: Int, y0: Int, render: (Bitmap, Int, Int) -> Unit)
}

/** An effect's Filter for a w×h raster, m — canvas px → its px: the baked layer's file, the preview's smaller copy */
typealias FilterOn = (w: Int, h: Int, m: Matrix) -> Filter

/** Canvas vector ([x], [y]) in raster px */
private fun Matrix.vector(x: Float, y: Float) = floatArrayOf(x, y).also { mapVectors(it) }

/** Raster px per canvas px */
private fun Matrix.scale() = vector(1f, 0f).let { hypot(it[0], it[1]) }

fun gaussian(sigma: Float): FilterOn = { w, h, m -> Blurred(w, h, sigma * m.scale(), BLUR_EXACT) }

/** [length] canvas px along [deg]° */
fun streak(deg: Int, length: Float): FilterOn = { w, h, m ->
    val d = angleVector(deg).let { m.vector(it[0], it[1]) }
    val k = hypot(d[0], d[1])
    if (k > 0f) Streaked(w, h, d[0] / k, d[1] / k, length * k) else Streaked(w, h, 1f, 0f, 0f)
}

/** Shadow and glow blur the selected layer alpha. Inner glow also blurs its second moment. */
internal class CastShape(w: Int, h: Int, private val m: Matrix, sigma: Float, private val sel: Selection?, val inner: Boolean) {
    val contour = inner && sel != null
    private val spread = sigma * m.scale()
    // Transparent surroundings at the raster edge, aligned to the blur's downsampling grid.
    private val pad = if (inner && spread > 0f) ((blurReach(spread) + TILE - 1) / TILE) * TILE else 0
    private val blurred = Blurred(w + 2 * pad, h + 2 * pad, spread, BLUR_EXACT)

    fun into(out: Bitmap, inside: Bitmap?, x0: Int, y0: Int, glowGain: Float?, render: (Bitmap, Int, Int) -> Unit): Boolean {
        val selected: (Bitmap, Int, Int) -> Unit = { px, x, y ->
            val left = x - pad
            val top = y - pad
            render(px, left, top)
            if (sel != null) Canvas(px).run {
                translate(-left.toFloat(), -top.toFloat())
                keepSelected(sel, m, true)
            }
            if (inner) Kernels.glowAlphaMoments(px)
        }
        if (glowGain != null) return blurred.glowInto(out, inside, x0 + pad, y0 + pad, glowGain, contour, selected)
        blurred.into(out, x0 + pad, y0 + pad, selected)
        return false
    }
}

/** RGB → [color], alpha × [gain], clamped: a shape's alpha drawn in the color */
fun castFilter(color: Int, gain: Float) = ColorMatrixColorFilter(floatArrayOf(
    0f, 0f, 0f, 0f, Color.red(color).toFloat(),
    0f, 0f, 0f, 0f, Color.green(color).toFloat(),
    0f, 0f, 0f, 0f, Color.blue(color).toFloat(),
    0f, 0f, 0f, gain, 0f))

private val behind = Paint().apply { blendMode = BlendMode.DST_OVER }

/** Casts [e] onto the layer, using [m] to map the selection to raster px. */
fun Canvas.cast(sel: Selection?, m: Matrix, contour: Boolean, e: (Canvas) -> Unit) {
    if (contour) return e(this)
    saveClipLayer(behind)
    e(this)
    if (sel != null) keepSelected(sel, m, true)
    restore()
    if (sel == null) return
    saveClipLayer(null)
    e(this)
    keepSelected(sel, m, false)
    restore()
}

/** Bakes shadow or glow, with the cast shape moved by ([dx], [dy]) canvas px and tinted by [color]. */
class Cast(private val sigma: Float, private val dx: Float, private val dy: Float, color: Int, opacity: Float, private val glowGain: Float?,
    private val sel: Selection?, inner: Boolean) {
    private val paint = Paint().apply { colorFilter = castFilter(color, opacity) } // only read: threads share it
    private val twoSided = inner && sigma > 0f
    private val insidePaint = if (twoSided && sel == null) Paint(paint).apply { blendMode = BlendMode.SRC_ATOP } else null

    fun filter(w: Int, h: Int, m: Matrix): Filter {
        val shape = CastShape(w, h, m, sigma, sel, twoSided)
        val d = m.vector(dx, dy)
        val ix = d[0].roundToInt()
        val iy = d[1].roundToInt()
        return Filter { out, x0, y0, render ->
            val e = out.blankLike(out.width, out.height)
            var inside: Bitmap? = null
            try {
                val b = if (insidePaint != null) out.blankLike(out.width, out.height).also { inside = it } else null
                val covered = shape.into(e, b, x0 - ix, y0 - iy, glowGain, render)
                render(out, x0, y0)
                Canvas(out).run {
                    translate(-x0.toFloat(), -y0.toFloat())
                    if (covered && b != null) drawBitmap(b, x0.toFloat(), y0.toFloat(), insidePaint)
                    cast(sel, m, shape.contour) { it.drawBitmap(e, x0.toFloat(), y0.toFloat(), paint) }
                }
            } finally {
                inside?.recycle()
                e.recycle()
            }
        }
    }
}

/** Directional blur of a [w]×[h] raster: each px the average of a [length] px stretch along unit ([ux], [uy]) through it, read by its digital line — whole px, nothing
resampled across it; the raster's edge repeated. Native (kernels.c) */
class Streaked(private val w: Int, private val h: Int, ux: Float, uy: Float, length: Float) : Filter {
    private val alongX = abs(ux) >= abs(uy)
    private val slope = if (alongX) (if (ux != 0f) uy / ux else 0f) else (if (uy != 0f) ux / uy else 0f) // px across per px along
    private val half = maxOf(0f, length) / 2 * maxOf(abs(ux), abs(uy)) // px along to each side
    private val n = half.toInt()
    private val edge = ((half - n) * 256).roundToInt() // the px past n: their share of 256
    private val reach = ceil((n + 1) * abs(slope)).toInt() + 1 // px across it reaches

    override fun into(out: Bitmap, x0: Int, y0: Int, render: (Bitmap, Int, Int) -> Unit) {
        val p0 = if (alongX) x0 else y0
        val s0 = if (alongX) y0 else x0
        val len = if (alongX) out.width else out.height
        val pa = maxOf(0, p0 - n - 1)
        val pb = minOf(if (alongX) w else h, p0 + len + n + 1)
        val sa = maxOf(0, s0 - reach)
        val sb = minOf(if (alongX) h else w, s0 + (if (alongX) out.height else out.width) + reach)
        if (pa >= pb || sa >= sb) return out.eraseColor(Color.TRANSPARENT)
        val src = out.blankLike(if (alongX) pb - pa else sb - sa, if (alongX) sb - sa else pb - pa)
        try {
            render(src, if (alongX) pa else sa, if (alongX) sa else pa)
            val r = IntArray(len + 2 * n + 2) { floor((p0 - n - 1 + it) * slope + 0.5f).toInt() }
            Kernels.streak(src, out, alongX, pa, sa, p0, s0, n, edge, r)
        } finally { src.recycle() }
    }
}
