package com.perkus.imagoedit.ui.editor

import android.graphics.BlendMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.ui.common.AppIcons
import kotlinx.coroutines.flow.first

@Stable
internal class MoveState(val layerIndex: Int, source: Drawn, cw: Int, ch: Int, private val initial: ContentTransform) :
    LayerPlacementState<Triple<ContentTransform, Int, GridShape>>(source.layer.id, cw, ch, initial, source.layer.opacity), BackgroundPreview {
    private val initialOpacity = source.layer.opacity
    private val grid = DeformationGrid(initial, cw, ch) { transform }
    private val raster = DeformationPreview(source, grid.original, cw, ch)
    private var moving by mutableStateOf(false)
    var deforming by mutableStateOf(false)
        private set
    val canDeform = !initial.box.empty
    val changed get() = transform != initial || opacity != initialOpacity || grid.changed

    override val originalSize get() = grid.shape.bounds.run { Size(width(), height()) }

    override var step: Triple<ContentTransform, Int, GridShape>
        get() = Triple(transform, opacity, grid.shape)
        set(v) {
            transform = v.first
            opacity = v.second
            grid.shape = v.third
        }

    fun toggleGrid() {
        preciseMove = false
        deforming = !deforming
    }

    override fun togglePreciseMove() {
        deforming = false
        super.togglePreciseMove()
    }

    override fun doubleTap() {
        if (!deforming) super.doubleTap()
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
        grid.drag(mode, before?.third?.points ?: return start, p - p0, snap)
        return start
    }

    override fun finish() {
        before?.let { if (it.third != grid.shape) transform = grid.refit(transform) }
        super.finish()
    }

    override fun cancel() {
        moving = false
        super.cancel()
    }

    override fun drawHandles(scope: DrawScope, s: Float) {
        if (deforming) with(grid) { scope.drawGrid(s) } else super.drawHandles(scope, s)
    }

    override suspend fun preview() {
        snapshotFlow { deforming }.first { it }
        raster.preview()
    }

    override fun DrawScope.drawContent(s: Float, blend: BlendMode, zooming: Boolean) =
        raster.draw(drawContext.canvas.nativeCanvas, grid, s, alpha, blend, moving || zooming)

    fun bake() = if (grid.changed) raster.bake(grid.surface, grid.shift) else null
}

@Composable
internal fun MoveOverlay(s: MoveState, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    if (s.preciseMove) FrameNudges(s, if (s.expanded) 2 else 1)
    FramePanel(s, Modifier.align(Alignment.BottomCenter), extra = {
        Row(Modifier.weight(1f, fill = false).width(panelRowWidth(4)), Arrangement.SpaceBetween) {
            RotatableFrameButtons(s)
            ToggleBtn(AppIcons.Grid, s.deforming, enabled = s.canDeform, onClick = s::toggleGrid)
        }
    }, extraFields = { LayerPlacementFields(s) }, onCancel = onCancel, onConfirm = onConfirm)
}
