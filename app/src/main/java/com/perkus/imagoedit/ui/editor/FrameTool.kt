package com.perkus.imagoedit.ui.editor

import android.graphics.Paint
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.MAX_SIDE
import com.perkus.imagoedit.ui.theme.BarBg
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

const val MOVE = -1 // жест «перенос»; 0..7 — маркер размера
const val IDLE = -2 // жест не трогает рамку
const val DEG = 0.017453292f
const val MAX_SIZE = 4f * MAX_SIDE // и предел X/Y
private const val MAX_TOOL_STEPS = 100 // шаги Undo инструмента, только RAM

private val HANDLE_HALF = 5.dp
val HANDLE_LINE = 1.dp
private val HIT = 8.dp // радиус касания маркера
private val SNAP = 6.dp // порог прилипания, экранные dp
val overlayPaint = Paint().apply { isAntiAlias = false } // один на все кадры

// 8 маркеров по часовой от левого верхнего: (sx, sy) → (sx·w/2, sy·h/2) в осях рамки; чётные — углы
private val DIR = intArrayOf(-1, -1, 0, -1, 1, -1, 1, 0, 1, 1, 0, 1, -1, 1, -1, 0)

fun ContentTransform.dir() = Offset(cos(angle * DEG), sin(angle * DEG))

private fun ContentTransform.at(sx: Float, sy: Float): Offset {
    val u = dir()
    val x = sx * w / 2
    val y = sy * h / 2
    return Offset(cx + u.x * x - u.y * y, cy + u.y * x + u.x * y)
}

fun ContentTransform.handle(i: Int) = at(DIR[2 * i].toFloat(), DIR[2 * i + 1].toFloat())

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

enum class FrameField(val suffix: String = "") { X, Y, W, H, ANGLE("°"), OPACITY("%") }

enum class FrameAction { MOVE, RESIZE, ROTATE }

/** Persisted toggles under [tool]'s keys: snapping and the unfolded row */
@Stable
class FrameOptions(settings: AppSettings, tool: String) {
    val snapOff = BoolOption(settings, "$tool.snapOff", false)
    val expanded = BoolOption(settings, "$tool.expanded", false)
}

/** A tool with its own panel: canvas gestures (CanvasView), its overlay, snapping, the session's own Undo/Redo. [S] — a step (the whole state, compared by value) */
@Stable
abstract class CanvasTool<S> {
    abstract var snapOff: Boolean

    /** The whole state: Undo/Redo saves and restores it */
    protected abstract var step: S

    private val past = mutableStateListOf<S>()
    private val future = mutableStateListOf<S>()

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    private var before: S? = null
    protected var p0 = Offset.Zero // the touch, canvas px
    protected var scale = 1f
    protected var thr = 0f // snapping threshold, canvas px

    protected var pivot by mutableStateOf(Offset.Unspecified)
    protected var snappedToCenter by mutableStateOf(false)

    internal fun DrawScope.drawGuides(s: Float, cw: Int, ch: Int) {
        if (!snapOff) drawSnapGuides(pivot, snappedToCenter, s, cw * s, ch * s)
    }

    private fun record(before: S) {
        if (before == step) return
        future.clear()
        past.add(before)
        if (past.size > MAX_TOOL_STEPS) past.removeAt(0)
    }

    /** One step */
    protected fun edit(change: () -> Unit) {
        val before = step
        change()
        record(before)
    }

    /** Part of one under way (a gesture, a slider drag): recorded by finish */
    protected fun hold(change: () -> Unit = {}) {
        if (before == null) before = step
        change()
    }

    fun undo() = travel(past, future)

    fun redo() = travel(future, past)

    private fun travel(from: MutableList<S>, to: MutableList<S>) {
        val s = from.removeLastOrNull() ?: return
        to.add(step)
        step = s
    }

    /** The gesture type is fixed by the touch; [down] — screen px from the canvas origin */
    open fun begin(down: Offset, scale: Float, d: Density) {
        hold()
        p0 = down / scale
        this.scale = scale
        thr = with(d) { SNAP.toPx() } / scale
    }

    /** [p] — screen px from the canvas origin */
    abstract fun drag(p: Offset)

    /** One step per gesture */
    open fun finish() {
        before?.let { record(it) }
        before = null
        cancel()
    }

    open fun cancel() {
        pivot = Offset.Unspecified
        snappedToCenter = false
    }

    /** A quick second tap, inside its gesture: a change made via hold, recorded by finish */
    open fun doubleTap() {}

    /** The canvas origin at (0, 0), [s] screen px per canvas px; [zooming] — two-finger zoom is active */
    abstract fun DrawScope.drawOverlay(s: Float, zooming: Boolean)
}

/** A frame [t] on the [cw]×[ch] canvas: 8 handles, move, X/Y/W/H fields. [min] — the least side; [inside] — an unrotated frame stays on the canvas, whole px */
@Stable
abstract class FrameState<S>(protected val cw: Int, protected val ch: Int, initial: ContentTransform, free: Boolean, private val min: Float, private val inside: Boolean, private val moveGuides: Boolean) : CanvasTool<S>() {
    var t by mutableStateOf(initial)
        protected set
    var free by mutableStateOf(free)
    override var snapOff by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var action by mutableStateOf<FrameAction?>(null)
        private set

    private var start = initial
    private var startBounds = initial.bounds()
    private var mode = MOVE

    abstract fun setField(f: FrameField, v: Float)

    fun nudge(dx: Float, dy: Float) = edit { t = limited(t.copy(cx = t.cx + dx, cy = t.cy + dy)) }

    fun restore(o: FrameOptions) {
        snapOff = o.snapOff.value
        expanded = o.expanded.value
    }

    fun keep(o: FrameOptions) {
        o.snapOff.value = snapOff
        o.expanded.value = expanded
    }

    protected fun limited(r: ContentTransform) = if (inside) r.inCanvas(cw, ch) else r

    /** The opposite handle stays fixed. For a locked ratio, both dimensions follow the same scale. */
    protected fun resizedTo(from: ContentTransform, i: Int, target: Offset, snap: Float): ContentTransform = with(from) {
        val sx = DIR[2 * i]
        val sy = DIR[2 * i + 1]
        val anchor = at(-sx.toFloat(), -sy.toFloat())
        val u = dir()
        val v = Offset(-u.y, u.x)
        val diagonal = u * (sx * w) + v * (sy * h)
        val offset = target - anchor
        var k = if (free) 1f else (offset.x * diagonal.x + offset.y * diagonal.y) / diagonal.getDistanceSquared()
        val raw = if (free) target else anchor + diagonal * k
        val ortho = snap > 0f && axisAligned
        val width = cw.toFloat()
        val height = ch.toFloat()
        val horizontal = abs(u.x) > 0.5f
        val x = if (ortho && (if (horizontal) sx else sy) != 0) snapTarget(raw.x, width, snap) else null
        val y = if (ortho && (if (horizontal) sy else sx) != 0) snapTarget(raw.y, height, snap) else null
        val nw: Float
        val nh: Float
        if (free) {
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
        val w2 = nw.coerceIn(min, MAX_SIZE).roundToInt().toFloat()
        val h2 = nh.coerceIn(min, MAX_SIZE).roundToInt().toFloat()
        val center = anchor + u * (sx * w2 / 2) + v * (sy * h2 / 2)
        val result = limited(copy(cx = center.x, cy = center.y, w = w2, h = h2))
        // Side lengths are quantized to canvas pixels after snapping.
        snappedToCenter = (x == width / 2 || y == height / 2) &&
            hasCenterSnap(x, y, result.handle(i), width, height, rounding = 0.5f)
        result
    }

    /** [p] — screen px from the canvas origin; overlapping handle zones — the nearest wins */
    protected open fun hit(p: Offset, scale: Float, d: Density): Int {
        val r = with(d) { HIT.toPx() }
        var best = MOVE
        var near = r
        for (i in 0..7) {
            val dist = (p - t.handle(i) * scale).getDistance()
            if (dist < near) { near = dist; best = i }
        }
        return best
    }

    /** From the START frame and absolute points, canvas px: errors don't accumulate, snapping doesn't stick */
    protected open fun dragged(mode: Int, start: ContentTransform, p0: Offset, p: Offset, thr: Float): ContentTransform {
        val snap = if (snapOff) 0f else thr
        if (mode != MOVE) return resizedTo(start, mode, p + start.handle(mode) - p0, snap)
        val x = moveAxis(startBounds.left, startBounds.right, cw.toFloat(), p.x - p0.x, snap, moveGuides)
        val y = moveAxis(startBounds.top, startBounds.bottom, ch.toFloat(), p.y - p0.y, snap, moveGuides)
        snappedToCenter = x.snappedToCenter || y.snappedToCenter
        return limited(start.copy(cx = start.cx + x.delta, cy = start.cy + y.delta))
    }

    protected open fun action(mode: Int): FrameAction? = when (mode) {
        IDLE -> null
        MOVE -> FrameAction.MOVE
        else -> FrameAction.RESIZE
    }

    override fun begin(down: Offset, scale: Float, d: Density) {
        super.begin(down, scale, d)
        start = t
        mode = hit(down, scale, d)
        if (mode == MOVE) startBounds = start.bounds()
    }

    override fun drag(p: Offset) {
        if (mode == IDLE) return
        action = action(mode)
        t = dragged(mode, start, p0, p / scale, thr)
        if (mode == MOVE && moveGuides && !snapOff && !pivot.isSpecified && (t.cx != start.cx || t.cy != start.cy)) {
            pivot = Offset(start.cx, start.cy)
        }
    }

    override fun cancel() {
        action = null
        super.cancel()
    }
}

/** Native canvas: Compose draws anti-aliased only */
fun DrawScope.drawHandles(t: ContentTransform, s: Float) {
    val line = HANDLE_LINE.toPx()
    val half = HANDLE_HALF.toPx()
    val c = drawContext.canvas.nativeCanvas
    for (i in 0..7) {
        val h = t.handle(i) * s
        overlayPaint.fill(android.graphics.Color.WHITE)
        c.drawRect(h.x - half, h.y - half, h.x + half, h.y + half, overlayPaint)
        overlayPaint.outline(line)
        c.drawRect(h.x - half, h.y - half, h.x + half, h.y + half, overlayPaint)
    }
}

fun Paint.fill(argb: Int) {
    style = Paint.Style.FILL
    color = argb
}

fun Paint.outline(width: Float) {
    style = Paint.Style.STROKE
    strokeWidth = width
    color = BarBg.toArgb()
}
