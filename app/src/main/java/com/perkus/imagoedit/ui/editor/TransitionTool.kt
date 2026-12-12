package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withMatrix
import androidx.core.graphics.withTranslation
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.EnumOption
import com.perkus.imagoedit.data.Figure
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.LayerOverlay
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.RADIANS_PER_DEGREE
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.Stroke
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.asPath
import com.perkus.imagoedit.data.canvasToFile
import com.perkus.imagoedit.data.keepPaint
import com.perkus.imagoedit.data.saveClipLayer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

// points: Linear — 0 и 1; Radial — центр, конец первой полуоси (радиус), конец второй (форма)
private const val CENTER = 2
private const val RADIUS = 3
private const val SIDE = 4
private const val MIN_AXIS = 1f // px холста: короче полуось не задаёт направление
private val POINT_HIT = 16.dp // радиус касания точки
private val HALO_W = 3.dp // тёмная подложка линий: видны на любом фоне
private val guidePaint = Paint().apply { isAntiAlias = true } // main thread only

/** name is persisted */
enum class TransitionMode { Linear, Radial }

/** Persisted at once. Opacity, %: [startOpacity] — at point 1 / the center, [endOpacity] — at point 2 / the edge */
@Stable
class TransitionOptions(settings: AppSettings) {
    val mode = EnumOption(settings, "transition.mode", TransitionMode.entries)
    val snapOff = BoolOption(settings, "transition.snapOff", false)
    val startOpacity = IntOption(settings, "transition.start", 0..MAX_OPACITY, MAX_OPACITY)
    val endOpacity = IntOption(settings, "transition.end", 0..MAX_OPACITY, 0)

    fun opacity(start: Boolean) = if (start) startOpacity else endOpacity
}

/** [points], canvas px: Linear — 0 (start), 1 (end); Radial — CENTER, RADIUS (the first semi-axis' end), SIDE (the second's, perpendicular) */
data class TransitionStep(val mode: TransitionMode, val startOpacity: Int, val endOpacity: Int, val points: List<Offset>)

private fun erased(opacity: Int) = ((MAX_OPACITY - opacity) * 255f / MAX_OPACITY).roundToInt() shl 24

private fun Offset.dot(o: Offset) = x * o.x + y * o.y

/** Turned 90° */
private val Offset.normal get() = Offset(-y, x)

/** The erased part (1 − opacity) as alpha from the start to the end, clamped past them; Radial — over the ellipse from its center */
private fun TransitionStep.shader(): Shader {
    if (mode == TransitionMode.Linear) return LinearGradient(points[0].x, points[0].y, points[1].x, points[1].y, erased(startOpacity), erased(endOpacity), Shader.TileMode.CLAMP)
    val c = points[CENTER]
    val u = points[RADIUS] - c
    val m = Matrix().apply {
        setScale(u.getDistance().coerceAtLeast(MIN_AXIS), (points[SIDE] - c).getDistance().coerceAtLeast(MIN_AXIS))
        postRotate(atan2(u.y, u.x) / RADIANS_PER_DEGREE)
        postTranslate(c.x, c.y)
    }
    return RadialGradient(0f, 0f, 1f, erased(startOpacity), erased(endOpacity), Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
}

/** Transition on layer [l] (with an image): its opacity by a gradient within [sel] (null — all of it). Points are dragged one by one, a drag off them moves all.
Previewed in the layer (LayerOverlay), while points are dragged — as before the drag; ✓ erases it as a brush stroke. [blocked] — a touch then only closes a popover.
A step: mode, opacities, points */
@Stable
class TransitionState(l: Layer, val options: TransitionOptions, cw: Int, ch: Int, private val sel: Selection?, private val blocked: () -> Boolean) :
    CanvasTool<TransitionStep>(), StrokeTool, LayerOverlay {
    override val layer = l.id
    override val shows get() = true
    private val file = l.file
    private val width = cw.toFloat()
    private val height = ch.toFloat()
    private val rect = Rect(l.x, l.y, l.x + l.w, l.y + l.h)
    private val toFile = l.canvasToFile()

    // Around the layer's part on the canvas
    private var points by mutableStateOf(RectF(0f, 0f, width, height).run {
        intersect(RectF(rect))
        val r = minOf(width(), height()) / 4
        listOf(Offset(left + width() / 4, centerY()), Offset(right - width() / 4, centerY()), Offset(centerX(), centerY()), Offset(centerX() + r, centerY()), Offset(centerX(), centerY() - r))
    })
    private var held by mutableStateOf<TransitionStep?>(null) // the preview's during a drag
    private var dragStartPoints = points
    private var dragTarget = DRAG_NONE
    private val targetX = arrayOfNulls<Float>(points.size)
    private val targetY = arrayOfNulls<Float>(points.size)

    override var snapOff by options.snapOff::value

    override var step: TransitionStep
        get() = TransitionStep(options.mode.value, options.startOpacity.value, options.endOpacity.value, points)
        set(v) {
            options.mode.value = v.mode
            options.startOpacity.value = v.startOpacity
            options.endOpacity.value = v.endOpacity
            points = v.points
        }

    private val handles get() = if (options.mode.value == TransitionMode.Linear) 0..1 else CENTER..SIDE

    fun switchMode() = edit { options.mode.value = if (options.mode.value == TransitionMode.Linear) TransitionMode.Radial else TransitionMode.Linear }

    /** The points swap places: the opacities swap */
    fun invert() = edit {
        val start = options.startOpacity.value
        options.startOpacity.value = options.endOpacity.value
        options.endOpacity.value = start
    }

    /** A slider's drag: one step on finish */
    fun slideOpacity(start: Boolean, v: Int) = hold { options.opacity(start).value = v }

    fun setOpacity(start: Boolean, v: Int) = edit { options.opacity(start).value = v }

    override fun begin(down: Offset, scale: Float, d: Density) {
        super.begin(down, scale, d)
        dragStartPoints = points
        dragTarget = if (blocked()) DRAG_NONE else hit(down, with(d) { POINT_HIT.toPx() })
    }

    private fun hit(p: Offset, r: Float): Int =
        nearestHandle(handles, p, r) { points[it] * scale }?.takeUnless { it == CENTER } ?: DRAG_MOVE

    /** From the start points and absolute positions: snapping doesn't stick */
    override fun drag(p: Offset) {
        if (dragTarget == DRAG_NONE) return
        if (held == null) held = step
        val moving = if (dragTarget == DRAG_MOVE) handles else dragTarget..dragTarget
        val guide = !snapOff && dragTarget == DRAG_MOVE && options.mode.value == TransitionMode.Radial
        val d = p / scale - p0
        val shift = if (snapOff) Offset.Zero else snapShift(d, moving)
        val guideX = guide && snapsToGuide(d.x, thr, if (shift.x == 0f) Float.POSITIVE_INFINITY else abs(shift.x))
        val guideY = guide && snapsToGuide(d.y, thr, if (shift.y == 0f) Float.POSITIVE_INFINITY else abs(shift.y))
        val next = dragStartPoints.toMutableList()
        for (i in moving) {
            val from = dragStartPoints[i]
            val to = from + d + shift
            next[i] = Offset(if (guideX) from.x else to.x, if (guideY) from.y else to.y)
        }
        val c = dragStartPoints[CENTER]
        when (dragTarget) {
            RADIUS -> {
                val u = next[RADIUS] - c
                if (u.getDistance() < MIN_AXIS) { snappedToCenter = false; return }
                // The second semi-axis turns along and keeps its share of the first: a circle stays a circle
                val u0 = dragStartPoints[RADIUS] - c
                val k = (dragStartPoints[SIDE] - c).dot(u0.normal) / u0.getDistanceSquared()
                next[SIDE] = c + u.normal * k
            }
            // Only along the second axis: stays on the ellipse
            SIDE -> {
                val n = (dragStartPoints[RADIUS] - c).normal
                next[SIDE] = c + n * ((next[SIDE] - c).dot(n) / n.getDistanceSquared())
            }
        }
        points = next
        if (guide && next[CENTER] != c) pivot = c
        snappedToCenter = !snapOff && moving.any { hasCenterSnap(targetX[it], targetY[it], next[it], width, height) }
    }

    /** Each axis takes the nearest target of the moving points. An edge requires a corner or the middle of that edge. */
    private fun snapShift(d: Offset, moving: IntRange): Offset {
        var sx = 0f
        var sy = 0f
        for (i in moving) {
            val q = dragStartPoints[i] + d
            val x = snapTarget(q.x, width, thr)
            val y = snapTarget(q.y, height, thr)
            targetX[i] = x.takeIf { y != null || x == width / 2 }
            targetY[i] = y.takeIf { x != null || y == height / 2 }
            val dx = (targetX[i] ?: q.x) - q.x
            val dy = (targetY[i] ?: q.y) - q.y
            if (dx != 0f && (sx == 0f || abs(dx) < abs(sx))) sx = dx
            if (dy != 0f && (sy == 0f || abs(dy) < abs(sy))) sy = dy
        }
        return Offset(sx, sy)
    }

    override fun finish() {
        held = null
        super.finish()
    }

    /** null — nothing to erase */
    override fun stroke(): Stroke? {
        val v = step
        if (v.startOpacity == MAX_OPACITY && v.endOpacity == MAX_OPACITY) return null
        return Stroke(layer, file, null, area = sel, figure = Figure(rect.asPath(), shader = v::shader))
    }

    private val shade = Paint().apply { if (sel == null) xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    private val cut = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    private val keep = keepPaint().apply { isFilterBitmap = true }
    private val area = RectF(rect)
    private var shaded: TransitionStep? = null

    /** In its layer's offscreen, as the bake erases: the gradient by DST_OUT within the selection. Draw phase */
    override fun draw(c: Canvas, l: Layer, filter: Boolean, bmp: Bitmap?, mask: LayerMask?, patch: Tiles?, k: Float, level: Int, source: Bitmap?) {
        val v = held ?: step
        if (v != shaded) { shade.shader = v.shader(); shaded = v }
        c.withMatrix(toFile) {
            if (sel != null) {
                saveClipLayer(cut)
                val f = sel.feather
                if (f != null) clipRect(f.bounds) else clipPath(sel.outline)
            }
            drawRect(area, shade)
            if (sel != null) { sel.feather?.draw(this, keep); restore() }
        }
    }

    /** Native canvas: lines and the ellipse over a dark halo, then the points */
    override fun DrawScope.drawOverlay(s: Float, zooming: Boolean) {
        val c = drawContext.canvas.nativeCanvas
        val p = points
        val radial = options.mode.value == TransitionMode.Radial
        val from = p[if (radial) CENTER else 0] * s
        val to = p[if (radial) RADIUS else 1] * s
        val u = p[RADIUS] - p[CENTER]
        fun guides() {
            c.drawLine(from.x, from.y, to.x, to.y, guidePaint)
            if (!radial) return
            val a = u.getDistance() * s
            val b = (p[SIDE] - p[CENTER]).getDistance() * s
            c.withTranslation(from.x, from.y) {
                rotate(atan2(u.y, u.x) / RADIANS_PER_DEGREE)
                drawOval(-a, -b, a, b, guidePaint)
            }
        }
        guidePaint.setHandleOutline(HALO_W.toPx())
        guides()
        guidePaint.setHandleOutline(HANDLE_LINE_WIDTH.toPx())
        guidePaint.color = android.graphics.Color.WHITE
        guides()
        for (i in handles) drawHandle(p[i] * s)
    }
}
