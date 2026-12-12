package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.MAX_FEATHER
import com.perkus.imagoedit.ui.common.AppIcons

private const val FOLDED = 2 // рядов, пока шеврон не раскрыл ряды 3 и 4
private const val UNFOLDED = 4
private val ROW_W = panelRowWidth(10) // вровень с рядом 1: 10 кнопок
@Composable
fun SelectionTransformOverlay(s: SelectionTransformState, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    if (s.preciseMove) FrameNudges(s, if (s.expanded) UNFOLDED else FOLDED)
    SlidingToolPanel {
        FramePanel(s, Modifier, extra = { RotatableFrameButtons(s) }, extraFields = { AngleField(s) }, fieldsGap = 16.dp, secondaryRow = {
            EdgeSlider(s, { FieldText(stringResource(R.string.expand)) }, s.edge.grow, SELECTION_GROW_RANGE, Modifier.width(ROW_W), resettable = true) { copy(grow = it) }
        }, expandedRow = {
            Row(Modifier.width(ROW_W), Arrangement.spacedBy(16.dp)) {
                EdgeSlider(s, { FieldIcon(AppIcons.Opacity, Modifier.rotate(180f)) }, s.edge.blur, 0..MAX_FEATHER, Modifier.weight(1f)) { copy(blur = it) }
                EdgeSlider(s, { FieldIcon(AppIcons.WaveToStraightLine) }, s.edge.smooth, 0..MAX_FEATHER, Modifier.weight(1f)) { copy(smooth = it) }
            }
        }, onCancel = onCancel, onConfirm = onConfirm)
    }
}

/** One edge value: [label], field and slider; [set] — the edge with it */
@Composable
private fun EdgeSlider(s: SelectionTransformState, label: @Composable () -> Unit, value: Int, range: IntRange, modifier: Modifier, resettable: Boolean = false, set: SelectionEdgeSettings.(Int) -> SelectionEdgeSettings) =
    PanelSlider(label, value, range, modifier, resettable = resettable, onFinished = s::finish, onChange = { s.slideEdge(s.edge.set(it)) }) { s.setEdgeSettings(s.edge.set(it)) }
