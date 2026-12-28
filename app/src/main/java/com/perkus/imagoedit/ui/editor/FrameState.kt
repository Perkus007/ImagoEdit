package com.perkus.imagoedit.ui.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.MAX_SIDE
import com.perkus.imagoedit.data.RADIANS_PER_DEGREE
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val MAX_FRAME_SIZE = 4f * MAX_SIDE
private val HIT = 8.dp

// 8 маркеров по часовой от левого верхнего: (sx, sy) → (sx·w/2, sy·h/2) в осях рамки; чётные — углы
private val DIR = intArrayOf(-1, -1, 0, -1, 1, -1, 1, 0, 1, 1, 0, 1, -1, 1, -1, 0)

internal fun ContentTransform.xAxis() = Offset(cos(angle * RADIANS_PER_DEGREE), sin(angle * RADIANS_PER_DEGREE))

private fun ContentTransform.pointAt(sx: Float, sy: Float): Offset {
    val u = xAxis()
    val x = sx * w / 2
    val y = sy * h / 2
    return Offset(cx + u.x * x - u.y * y, cy + u.y * x + u.x * y)
}

internal fun ContentTransform.handlePoint(i: Int) = pointAt(DIR[2 * i].toFloat(), DIR[2 * i + 1].toFloat())

private data class AxisMove(val delta: Float, val snappedToCenter: Boolean = false)

private fun moveAxis(lo: Float, hi: Float, size: Float, delta: Float, snap: Float, guide: Boolean): AxisMove {
    if (snap > 0f) {
        val toStart = -lo
        val toEnd = size - hi
        val toEdge = if (abs(toStart - delta) <= abs(toEnd - delta)) toStart else toEnd
        val toMiddle = ((size - (hi - lo)) / 2).roundToInt() - lo
        val toCanvas = if (abs(toMiddle - delta) < abs(toEdge - delta)) toMiddle else toEdge
        val distance = abs(toCanvas - delta)
        if (guide && snapsToGuide(delta, snap, distance)) return AxisMove(0f)
        if (distance <= snap) return AxisMove(toCanvas, toCanvas == toMiddle)
    }
    return AxisMove((lo + delta).roundToInt() - lo)
}

/** Room along an axis for a side growing from anchor [a] toward [s]; s = 0 — both ways */
private fun room(s: Int, a: Float, size: Float) = when {
    s > 0 -> size - a
    s < 0 -> a
    else -> 2 * minOf(a, size - a)
}

/** An unrotated frame that fits: moved onto the canvas, top-left on whole px */
private fun ContentTransform.inCanvas(cw: Int, ch: Int): ContentTransform {
    val x = (cx - w / 2).roundToInt().coerceIn(0, cw - w.roundToInt())
    val y = (cy - h / 2).roundToInt().coerceIn(0, ch - h.roundToInt())
    return copy(cx = x + w / 2, cy = y + h / 2)
}

enum class FrameField(val suffix: String = "") { X, Y, W, H, ANGLE("°") }

enum class FrameAction { MOVE, RESIZE, ROTATE }

/** Persisted toggles under [tool]'s keys: snapping and the unfolded row */
@Stable
class FrameOptions(settings: AppSettings, tool: String) {
    val snapOff = BoolOption(settings, "$tool.snapOff", false)
    val expanded = BoolOption(settings, "$tool.expanded", false)
}

/** A frame [transform] on the [cw]×[ch] canvas: 8 handles, move, X/Y/W/H fields. [min] — the least side; [inside] — an unrotated frame stays on the canvas, whole px */
@Stable
sealed class FrameState<S>(protected val cw: Int, protected val ch: Int, initial: ContentTransform, freeResize: Boolean, private val min: Float, private val inside: Boolean, private val moveGuides: Boolean) : CanvasTool<S>() {
    var transform by mutableStateOf(initial)
        protected set
    var freeResize by mutableStateOf(freeResize)
    open val canFlipAndToggleRatio get() = true
    override var snapOff by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var preciseMove by mutableStateOf(false)
        protected set
    var dragAction by mutableStateOf<FrameAction?>(null)
        private set

    private var start = initial
    private var startBounds = initial.bounds()
    private var dragTarget = DRAG_MOVE

    abstract fun setField(f: FrameField, v: Float)

    open fun togglePreciseMove() { preciseMove = !preciseMove }

    fun nudge(dx: Float, dy: Float) = hold { transform = limited(transform.copy(cx = transform.cx + dx, cy = transform.cy + dy)) }

    fun restoreFrameOptions(o: FrameOptions) {
        snapOff = o.snapOff.value
        expanded = o.expanded.value
    }

    fun saveFrameOptions(o: FrameOptions) {
        o.snapOff.value = snapOff
        o.expanded.value = expanded
    }

    protected fun limited(r: ContentTransform) = if (inside) r.inCanvas(cw, ch) else r

    /** The opposite handle stays fixed. For a locked ratio, both dimensions follow the same scale. */
    protected fun resizedTo(from: ContentTransform, i: Int, target: Offset, snap: Float): ContentTransform = with(from) {
        val sx = DIR[2 * i]
        val sy = DIR[2 * i + 1]
        val anchor = pointAt(-sx.toFloat(), -sy.toFloat())
        val u = xAxis()
        val v = Offset(-u.y, u.x)
        val diagonal = u * (sx * w) + v * (sy * h)
        val offset = target - anchor
        var k = if (freeResize) 1f else (offset.x * diagonal.x + offset.y * diagonal.y) / diagonal.getDistanceSquared()
        val raw = if (freeResize) target else anchor + diagonal * k
        val ortho = snap > 0f && axisAligned
        val width = cw.toFloat()
        val height = ch.toFloat()
        val horizontal = abs(u.x) > 0.5f
        val x = if (ortho && (if (horizontal) sx else sy) != 0) snapTarget(raw.x, width, snap) else null
        val y = if (ortho && (if (horizontal) sy else sx) != 0) snapTarget(raw.y, height, snap) else null
        val nw: Float
        val nh: Float
        if (freeResize) {
            val tx = x ?: target.x
            val ty = y ?: target.y
            val dx = (if (inside) tx.coerceIn(0f, width) else tx) - anchor.x
            val dy = (if (inside) ty.coerceIn(0f, height) else ty) - anchor.y
            nw = if (sx != 0) sx * (dx * u.x + dy * u.y) else w
            nh = if (sy != 0) sy * (dx * v.x + dy * v.y) else h
        } else {
            val dx = (x ?: raw.x) - raw.x
            val dy = (y ?: raw.y) - raw.y
            if (dx != 0f && (dy == 0f || abs(dx) <= abs(dy))) k += dx / diagonal.x
            else if (dy != 0f) k += dy / diagonal.y
            if (inside) k = k.coerceIn(maxOf(min / w, min / h), minOf(room(sx, anchor.x, width) / w, room(sy, anchor.y, height) / h))
            nw = w * k
            nh = h * k
        }
        val w2 = nw.coerceIn(min, MAX_FRAME_SIZE).roundToInt().toFloat()
        val h2 = nh.coerceIn(min, MAX_FRAME_SIZE).roundToInt().toFloat()
        val center = anchor + u * (sx * w2 / 2) + v * (sy * h2 / 2)
        val result = limited(copy(cx = center.x, cy = center.y, w = w2, h = h2))
        // Side lengths are quantized to canvas pixels after snapping.
        snappedToCenter = (x == width / 2 || y == height / 2) &&
            hasCenterSnap(x, y, result.handlePoint(i), width, height, rounding = 0.5f)
        result
    }

    /** [p] — screen px from the canvas origin; overlapping handle zones — the nearest wins */
    protected open fun hit(p: Offset, scale: Float, d: Density): Int =
        if (preciseMove) DRAG_MOVE else hitHandle(p, scale, d)

    protected open fun hitHandle(p: Offset, scale: Float, d: Density): Int =
        nearestHandle(0..7, p, with(d) { HIT.toPx() }) { transform.handlePoint(it) * scale } ?: DRAG_MOVE

    /** From the START frame and absolute points, canvas px: errors don't accumulate, snapping doesn't stick */
    protected open fun dragged(mode: Int, start: ContentTransform, p0: Offset, p: Offset, thr: Float): ContentTransform {
        val snap = if (snapOff) 0f else thr
        if (mode != DRAG_MOVE) return resizedTo(start, mode, p + start.handlePoint(mode) - p0, snap)
        val x = moveAxis(startBounds.left, startBounds.right, cw.toFloat(), p.x - p0.x, snap, moveGuides)
        val y = moveAxis(startBounds.top, startBounds.bottom, ch.toFloat(), p.y - p0.y, snap, moveGuides)
        snappedToCenter = x.snappedToCenter || y.snappedToCenter
        return limited(start.copy(cx = start.cx + x.delta, cy = start.cy + y.delta))
    }

    protected open fun action(mode: Int): FrameAction? = when (mode) {
        DRAG_NONE -> null
        DRAG_MOVE -> FrameAction.MOVE
        else -> FrameAction.RESIZE
    }

    override fun begin(down: Offset, scale: Float, d: Density) {
        super.begin(down, scale, d)
        start = transform
        dragTarget = hit(down, scale, d)
        if (dragTarget == DRAG_MOVE) startBounds = start.bounds()
    }

    override fun drag(p: Offset) {
        val target = dragTarget
        if (target == DRAG_NONE) return
        dragAction = action(target)
        transform = dragged(target, start, p0, p / scale, thr)
        if (target == DRAG_MOVE && moveGuides && !snapOff && !pivot.isSpecified && (transform.cx != start.cx || transform.cy != start.cy)) {
            pivot = Offset(start.cx, start.cy)
        }
    }

    override fun cancel() {
        dragAction = null
        super.cancel()
    }
}

internal fun DrawScope.drawFrameHandles(transform: ContentTransform, s: Float) {
    for (i in 0..7) drawHandle(transform.handlePoint(i) * s)
}
