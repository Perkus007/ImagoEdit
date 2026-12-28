package com.perkus.imagoedit.ui.editor

import android.graphics.Rect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.ui.common.AppIcons
import kotlinx.coroutines.flow.first

@Stable
internal class MoveState(val layerIndex: Int, source: Drawn, cw: Int, ch: Int, private val initial: ContentTransform) :
    LayerPlacementState<Unit>(source.layer.id, cw, ch, initial, source.layer.opacity, Unit, Rect().also { initial.bounds().round(it) }) {
    private val initialOpacity = source.layer.opacity
    override val raster = DeformationPreview(source, grid.original, cw, ch)
    override val canDeform = !initial.box.empty
    val changed get() = transform != initial || opacity != initialOpacity || grid.changed
    override val originalSize get() = grid.shape.bounds.run { Size(width(), height()) }

    override suspend fun preview() {
        snapshotFlow { deforming }.first { it }
        raster.preview()
    }
}

@Composable
internal fun DeformationButton(s: LayerPlacementState<*>) =
    ToggleBtn(AppIcons.Grid, s.deforming, enabled = s.canDeform, onClick = s::toggleGrid)

@Composable
internal fun MoveOverlay(s: MoveState, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    if (s.preciseMove) FrameNudges(s, if (s.expanded) 2 else 1)
    FramePanel(s, Modifier.align(Alignment.BottomCenter), fieldsGap = 16.dp, extra = {
        Row(Modifier.weight(1f, fill = false).width(panelRowWidth(4)), Arrangement.SpaceBetween) {
            RotatableFrameButtons(s)
            DeformationButton(s)
        }
    }, extraFields = { LayerPlacementFields(s) }, onCancel = onCancel, onConfirm = onConfirm)
}
