package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.StrokeSide
import com.perkus.imagoedit.ui.common.AppIcons

private const val BUTTONS = 9
private val ROW_W = panelRowWidth(BUTTONS)

private val FillMode.icon
    get() = when (this) {
        FillMode.Stroke -> AppIcons.Square
        FillMode.Fill -> AppIcons.PaintBucket
    }

private val StrokeSide.icon
    get() = when (this) {
        StrokeSide.Outside -> AppIcons.OutlineExternal
        StrokeSide.Center -> AppIcons.OutlineCenter
        StrokeSide.Inside -> AppIcons.OutlineInternal
    }

/** Stroke unfolds the width slider. Away while the color panel is open */
@Composable
fun FillStrokeOverlay(s: FillStrokeState, picture: PipetteSource, open: ToolPopup?, onPopup: (OpenPopup?) -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    SlidingToolPanel(hidden = open == ToolPopup.Color) {
        val o = s.options
        val stroke = o.mode.value == FillMode.Stroke
        BottomToolPanel(expanded = stroke, primaryRow = {
            BoxWithConstraints {
                val gap = ((maxWidth - PANEL_BUTTON_SIZE * BUTTONS) / (BUTTONS - 1)).coerceIn(0.dp, PANEL_BUTTON_GAP)
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(gap), Alignment.CenterVertically) {
                    ColorBtn(o.color, ColorOpacity(o.opacity), picture, onPopup, Modifier, PANEL_BUTTON_SIZE)
                    FillMode.entries.forEach { m -> ToggleBtn(m.icon, m == o.mode.value) { o.mode.value = m } }
                    StrokeSide.entries.forEach { d -> ToggleBtn(d.icon, stroke && d == o.side.value, enabled = stroke) { o.setSide(d) } }
                    ToolBtn(if (o.roundCorners.value) AppIcons.CornerRadius else AppIcons.SharpCorner, enabled = stroke && s.canRoundCorners) {
                        o.roundCorners.value = !o.roundCorners.value
                    }
                    ConfirmButtons(onCancel, onConfirm)
                }
            }
        }) {
            PanelSlider({ FieldText(stringResource(R.string.width)) }, o.width.value, o.width.range, Modifier.width(ROW_W), onChange = o::setWidth, onApply = o::setWidth)
        }
    }
}
