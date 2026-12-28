package com.perkus.imagoedit.ui.editor

import android.graphics.BlendMode
import android.graphics.Rect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.toOpacity
import kotlin.math.roundToInt

data class PlacementStep<C>(val transform: ContentTransform, val opacity: Int, val content: C, val shape: GridShape)

@Stable
sealed class LayerPlacementState<C>(val layerId: Long, cw: Int, ch: Int, initial: ContentTransform, initialOpacity: Int, initialContent: C, private val sourceRect: Rect? = null) :
    RotatableFrameState<PlacementStep<C>>(cw, ch, initial), BackgroundPreview {
    private fun sourceBounds() = sourceRect ?: Rect(0, 0, transform.w.roundToInt().coerceAtLeast(1), transform.h.roundToInt().coerceAtLeast(1))
    internal val grid = DeformationGrid(sourceBounds(), cw, ch) { transform }
    internal abstract val raster: DeformationPreview?
    internal open val readyRaster get() = raster
    protected var moving by mutableStateOf(false)
        private set
    var deforming by mutableStateOf(false)
        private set
    open val canDeform get() = !empty
    override val canFlipAndToggleRatio get() = !deforming
    var content by mutableStateOf(initialContent)
        protected set
    var opacity by mutableIntStateOf(initialOpacity)
        protected set
    val alpha get() = opacity / MAX_OPACITY.toFloat()

    override var step: PlacementStep<C>
        get() = PlacementStep(transform, opacity, content, grid.shape)
        set(v) {
            transform = v.transform
            opacity = v.opacity
            content = v.content
            grid.shape = v.shape
            if (!canDeform) deforming = false
        }

    fun toggleGrid() {
        if (!deforming && sourceRect == null && !grid.changed) grid.shape = GridShape.initial(sourceBounds())
        preciseMove = false
        deforming = !deforming
    }

    override fun togglePreciseMove() {
        deforming = false
        super.togglePreciseMove()
    }

    override fun hitHandle(p: Offset, scale: Float, d: Density) =
        if (deforming) grid.hit(p, scale, d) else super.hitHandle(p, scale, d)

    override fun action(mode: Int) = if (deforming && mode != DRAG_MOVE) null else super.action(mode)

    override fun dragged(mode: Int, start: ContentTransform, p0: Offset, p: Offset, thr: Float): ContentTransform {
        moving = true
        if (!deforming) return super.dragged(mode, start, p0, p, thr)
        val snap = if (snapOff) 0f else thr
        snappedToCenter = !snapOff
        if (mode == DRAG_MOVE) {
            val move = grid.move(p - p0, snap)
            if (!snapOff && move != Offset.Zero) pivot = grid.from
            return start.copy(cx = start.cx + move.x, cy = start.cy + move.y)
        }
        grid.drag(mode, before?.shape?.points ?: return start, p - p0, snap)
        return start
    }

    override fun finish() {
        before?.let { if (it.shape != grid.shape) transform = grid.refit(transform) }
        super.finish()
    }

    override fun cancel() {
        moving = false
        super.cancel()
    }

    override fun drawHandles(scope: DrawScope, s: Float) {
        if (deforming) with(grid) { scope.drawGrid(s) } else super.drawHandles(scope, s)
    }

    internal fun DrawScope.drawContent(s: Float, blend: BlendMode, zooming: Boolean): Boolean =
        empty || readyRaster?.draw(drawContext.canvas.nativeCanvas, grid, s, alpha, blend, moving || zooming) == true || drawPlain(s)

    protected open fun DrawScope.drawPlain(s: Float) = false

    internal fun bake() = if (grid.changed) raster?.bake(grid.surface, grid.shift) else null

    protected abstract val originalSize: Size

    private var fitted: ContentTransform? = null // the last fit: rounding makes a refit of it unstable, so it's compared as is

    /** [w]×[h] centered, the bounds' left/top on whole px (as center snapping) */
    private fun centered(w: Float, h: Float): ContentTransform {
        val b = transform.copy(cx = 0f, cy = 0f, w = w, h = h).bounds()
        return transform.copy(cx = (cw / 2f + b.left).roundToInt() - b.left, cy = (ch / 2f + b.top).roundToInt() - b.top, w = w, h = h)
    }

    /** The bounds fit into the canvas, sides on whole px; on the last fit — the original size. Both centered, angle and flips kept */
    override fun doubleTap() {
        if (empty || deforming) return
        val original = originalSize
        hold {
            transform = if (transform == fitted) centered(original.width, original.height) else {
                val b = transform.bounds()
                val k = minOf(cw / b.width(), ch / b.height())
                centered((transform.w * k).roundToInt().toFloat().coerceAtLeast(MIN_ROTATABLE_FRAME_SIDE), (transform.h * k).roundToInt().toFloat().coerceAtLeast(MIN_ROTATABLE_FRAME_SIDE)).also { fitted = it }
            }
        }
    }

    fun setOpacity(value: Float) = edit { opacity = value.toOpacity() }

    fun slideOpacity(value: Int) = hold { opacity = value }
}
