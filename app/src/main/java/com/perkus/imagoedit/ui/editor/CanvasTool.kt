package com.perkus.imagoedit.ui.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

internal const val DRAG_MOVE = -1
internal const val DRAG_NONE = -2
internal val POINT_HIT = 16.dp
private const val MAX_TOOL_STEPS = 100
private val SNAP = 6.dp

internal inline fun nearestHandle(indices: IntRange, point: Offset, radius: Float, position: (Int) -> Offset): Int? {
    var nearest: Int? = null
    var distance = radius
    for (i in indices) {
        val candidate = (point - position(i)).getDistance()
        if (candidate < distance) {
            distance = candidate
            nearest = i
        }
    }
    return nearest
}

/** A tool with its own panel: canvas gestures (CanvasView), its overlay, snapping, the session's own Undo/Redo. [S] — a step (the whole state, compared by value) */
@Stable
sealed class CanvasTool<S> : EditorTool {
    abstract var snapOff: Boolean

    /** The whole state: Undo/Redo saves and restores it */
    protected abstract var step: S

    private val past = mutableStateListOf<S>()
    private val future = mutableStateListOf<S>()

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    protected var before: S? = null
        private set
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
