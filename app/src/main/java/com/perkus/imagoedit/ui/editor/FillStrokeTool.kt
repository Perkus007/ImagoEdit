package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withScale
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.EnumOption
import com.perkus.imagoedit.data.Figure
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.Stroke
import com.perkus.imagoedit.data.StrokeSide
import com.perkus.imagoedit.data.asPath
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

private const val MAX_WIDTH = 512 // px холста
private const val DEFAULT_WIDTH = 10 // px холста
private const val PREVIEW_PAD = 64 // screen px kept around the viewport for panning
private const val OVERVIEW_EDGE = 2048f
private const val OVERVIEW_PIXELS = 2_097_152f

/** name is persisted */
enum class FillMode { Stroke, Fill }

/** Persisted at once. A centered stroke is only even wide: an odd one would half-cover px around a whole-px outline */
@Stable
class FillStrokeOptions(settings: AppSettings) {
    val color = ColorOptions(settings, "fill.color")
    val opacity = IntOption(settings, "fill.opacity", 0..MAX_OPACITY, MAX_OPACITY)
    val mode = EnumOption(settings, "fill.mode", FillMode.entries, FillMode.Fill)
    val width = IntOption(settings, "fill.width", 0..MAX_WIDTH, DEFAULT_WIDTH)
    val side = EnumOption(settings, "fill.side", StrokeSide.entries, StrokeSide.Inside)
    val roundCorners = BoolOption(settings, "fill.roundCorners", false)

    init { setWidth(width.value) }

    fun setWidth(v: Int) { width.value = if (side.value == StrokeSide.Center) v + v % 2 else v }

    fun setSide(s: StrokeSide) {
        side.value = s
        setWidth(width.value)
    }
}

/** Fill/Stroke on layer [l]: Fill — what [sel] selects (null — the canvas), Stroke — its outline (null — the layer's [pixels]' outline, none — the canvas's).
Previewed live (drawPreview), ✓ paints partial fills and strokes on a new layer above the target. */
@Stable
class FillStrokeState(l: Layer, val options: FillStrokeOptions, private val cw: Int, private val ch: Int, private val sel: Selection?, pixels: Selection? = null) :
    StrokeTool, BackgroundPreview {
    val layer = l.id
    private val file = l.file
    private val canvas = Rect(0, 0, cw, ch).asPath()
    private val partialFill = sel?.let { Region(0, 0, cw, ch).op(it.core, Region.Op.DIFFERENCE) } == true
    private val filled = Figure(sel?.outline ?: canvas) // the preview's fill, a soft edge aside
    private val outline = sel?.let { it.drawn ?: it.outline } ?: pixels?.outline ?: canvas
    private val rect = RectF().takeIf { outline.isRect(it) }
    private val sharp = rect != null || (sel?.let { it.drawn != null } ?: (pixels?.region?.isRect != false))
    private val rotatedRect by lazy {
        val points = sel?.drawn?.approximate(0.01f) ?: return@lazy null
        // (fraction, x, y) × 5: one closed contour with four edges.
        if (points.size != 15 || (3..12 step 3).any { points[it] <= points[it - 3] }) return@lazy null
        val origin = Offset(points[1], points[2])
        val across = Offset(points[4], points[5]) - origin
        val opposite = Offset(points[7], points[8]) - origin
        val down = Offset(points[10], points[11]) - origin
        val end = Offset(points[13], points[14])
        val w = across.getDistance()
        val h = down.getDistance()
        if (end != origin || w == 0f || h == 0f || (opposite - across - down).getDistance() > 0.01f ||
            abs(across.x * down.x + across.y * down.y) > w * h * 0.0001f) return@lazy null
        val toCanvas = Matrix().apply {
            setValues(floatArrayOf(across.x / w, down.x / h, origin.x, across.y / w, down.y / h, origin.y, 0f, 0f, 1f))
        }
        RectF(0f, 0f, w, h) to toCanvas
    }
    val canRoundCorners get() = rect != null || rotatedRect != null

    private val paint = Paint()
    private val seen = RectF()

    private val isFill get() = options.mode.value == FillMode.Fill
    val onNewLayer get() = !isFill || partialFill

    /** null — 0 px wide */
    private val stroked by derivedStateOf {
        val width = options.width.value.toFloat()
        if (width == 0f) return@derivedStateOf null
        val side = options.side.value
        if (options.roundCorners.value) {
            val rotated = if (rect == null) rotatedRect else null
            val bounds = rect ?: rotated?.first
            if (bounds != null) {
                val outset = when (side) {
                    StrokeSide.Outside -> width
                    StrokeSide.Center -> width / 2f
                    StrokeSide.Inside -> 0f
                }
                val outer = RectF(bounds).apply { inset(-outset, -outset) }
                val inner = RectF(outer).apply { inset(width, width) }
                val outerRadius = minOf(2f * width, minOf(outer.width(), outer.height()) / 2f)
                val innerRadius = outerRadius - width
                return@derivedStateOf Figure(Path().apply {
                    addRoundRect(outer, outerRadius, outerRadius, Path.Direction.CW)
                    if (!inner.isEmpty) addRoundRect(inner, innerRadius, innerRadius, Path.Direction.CCW)
                    rotated?.second?.let { transform(it) }
                })
            }
        }
        Figure(outline, side, width, sharp)
    }

    private data class View(val offset: Offset, val scale: Float, val size: Size)
    private data class Request(val figure: Figure, val view: View?)
    private class Raster(val bitmap: Bitmap, val bounds: RectF, val scale: Float)
    private data class Preview(val figure: Figure, val reach: RectF, val whole: Raster, val detail: Raster? = null)
    private val requests = MutableStateFlow<Request?>(null)
    private var preview by mutableStateOf<Preview?>(null)

    override suspend fun preview() {
        if (canRoundCorners) return
        try {
            requests.collect { r ->
                if (r == null) {
                    preview = null
                    return@collect
                }
                val frame = preview?.takeIf { it.figure === r.figure } ?: withContext(Dispatchers.Default) { overview(r) }
                preview = frame
                val v = r.view
                if (frame != null && v != null && v.scale != frame.whole.scale && requests.value == r) {
                    val detail = withContext(Dispatchers.Default) {
                        val clip = Rect(-PREVIEW_PAD, -PREVIEW_PAD, v.size.width.toInt() + PREVIEW_PAD, v.size.height.toInt() + PREVIEW_PAD)
                        raster(frame.figure, frame.reach, v.scale, v.offset, clip)
                    }
                    preview = frame.copy(detail = detail)
                }
            }
        } finally { preview = null }
    }

    private fun overview(r: Request): Preview? {
        val b = r.figure.previewReach()
        if (!b.intersect(0f, 0f, cw.toFloat(), ch.toFloat())) return null
        val v = r.view
        val s = minOf(v?.scale ?: 1f, OVERVIEW_EDGE / maxOf(b.width(), b.height()), sqrt(OVERVIEW_PIXELS / (b.width() * b.height())))
        return raster(r.figure, b, s, v?.takeIf { it.scale == s }?.offset ?: Offset.Zero)?.let { Preview(r.figure, b, it) }
    }

    private fun raster(figure: Figure, reach: RectF, s: Float, offset: Offset, clip: Rect? = null): Raster? {
        val [x, y] = offset
        val b = RectF(reach.left * s + x, reach.top * s + y, reach.right * s + x, reach.bottom * s + y)
        val at = Rect().also { b.roundOut(it); it.inset(-1, -1) }
        if (clip != null && !at.intersect(clip)) return null
        val mask = createBitmap(at.width(), at.height(), Bitmap.Config.ALPHA_8)
        Canvas(mask).run {
            translate(x - at.left, y - at.top)
            scale(s, s)
            figure.draw(this, Paint(Paint.ANTI_ALIAS_FLAG), preview = true)
        }
        b.set((at.left - x) / s, (at.top - y) / s, (at.right - x) / s, (at.bottom - y) / s)
        return Raster(mask, b, s)
    }

    /** null — nothing. A fill covers the canvas, the selection limits it */
    override fun stroke(): Stroke? = (if (isFill) Figure(canvas) else stroked)?.let {
        Stroke(layer, file, options.color.value.toArgb(), opacity = options.opacity.value / MAX_OPACITY.toFloat(), area = sel.takeIf { isFill },
            figure = it, onNewLayer = onNewLayer)
    }

    /** Within the canvas, using Normal for a separate layer and the target's blend for a whole-canvas fill. */
    fun DrawScope.drawPreview(alpha: Float, blend: BlendMode, offset: Offset, scale: Float, zooming: Boolean) {
        val filling = isFill
        val s = (if (filling) filled else stroked) ?: run { requests.value = null; return }
        val cached = if (filling || canRoundCorners) {
            requests.value = null
            null
        } else {
            val last = requests.value
            val v = last?.view
            if (zooming) {
                if (last?.figure !== s || v != null) requests.value = Request(s, null)
            } else if (last?.figure !== s || v == null || v.scale != scale || v.size != size ||
                abs(v.offset.x - offset.x) > PREVIEW_PAD / 2 || abs(v.offset.y - offset.y) > PREVIEW_PAD / 2) {
                requests.value = Request(s, View(offset, scale, size))
            }
            val frame = preview?.takeIf { it.figure.side == s.side } ?: return
            seen.set(-offset.x / scale, -offset.y / scale, (size.width - offset.x) / scale, (size.height - offset.y) / scale)
            if (!seen.intersect(frame.reach)) return
            frame.detail?.takeIf { scale != frame.whole.scale && it.bounds.contains(seen) } ?: frame.whole
        }
        paint.color = options.color.value.toArgb()
        val separate = onNewLayer
        paint.alpha = ((if (separate) 1f else alpha) * options.opacity.value / MAX_OPACITY * 255).roundToInt()
        paint.blendMode = if (separate) BlendMode.SRC_OVER else blend
        paint.isAntiAlias = !filling
        drawContext.canvas.nativeCanvas.withScale(scale, scale) {
            clipRect(0, 0, cw, ch)
            if (cached != null) {
                drawBitmap(cached.bitmap, null, cached.bounds, paint)
            } else {
                val f = sel?.feather?.takeIf { filling }
                if (f != null) f.draw(this, paint) else s.draw(this, paint, preview = true)
            }
        }
    }
}
