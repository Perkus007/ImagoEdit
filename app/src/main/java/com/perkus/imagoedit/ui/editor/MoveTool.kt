package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.MAX_OPACITY

/** Move or place a layer at [layerIndex]. */
@Stable
class MoveState(val layerIndex: Int, layerId: Long, cw: Int, ch: Int, private val initial: ContentTransform, private val initialOpacity: Int = MAX_OPACITY) :
    LayerPlacementState<Pair<ContentTransform, Int>>(layerId, cw, ch, initial, initialOpacity) {
    val changed get() = transform != initial || opacity != initialOpacity

    override val originalSize get() = Size(initial.w, initial.h)

    override var step: Pair<ContentTransform, Int>
        get() = transform to opacity
        set(v) {
            transform = v.first
            opacity = v.second
        }
}

/** Angle and opacity are read ONLY in their fields: gestures recompose only that row */
@Composable
fun MoveOverlay(s: MoveState, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    if (s.preciseMove) FrameNudges(s, if (s.expanded) 2 else 1)
    FramePanel(s, Modifier.align(Alignment.BottomCenter), extra = { RotatableFrameButtons(s) },
        extraFields = { LayerPlacementFields(s) }, onCancel = onCancel, onConfirm = onConfirm)
}
