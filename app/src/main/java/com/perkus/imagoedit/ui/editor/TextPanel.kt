package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.TextInputDialog
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.theme.Grey
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SmallShape

private const val ROWS = 2 // пока третий свёрнут
private val ROW_W = panelRowWidth(11)
private val FIELDS_GAP = 16.dp

private val TextAlignment.icon
    get() = when (this) {
        TextAlignment.Start -> AppIcons.TextAlignJustifyStart
        TextAlignment.Center -> AppIcons.TextAlignJustifyCenter
        TextAlignment.End -> AppIcons.TextAlignJustifyEnd
    }

private val TextState.panelRows get() = if (expanded) ROWS + 1 else ROWS

/** [onPopup] null closes the popover. */
@Composable
fun TextOverlay(s: TextState, picture: PipetteSource, open: ToolPopup?, onPopup: (OpenPopup?) -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    var typing by remember { mutableStateOf(false) }
    val away = typing || open == ToolPopup.Color || open == ToolPopup.Font || s.settingsOpen
    if (s.preciseMove && !away) FrameNudges(s, s.panelRows)
    SlidingToolPanel(hidden = away) {
        TextPanel(s, picture, onPopup, { typing = true }, onCancel, onConfirm)
    }
    SlidingToolPanel(hidden = !s.settingsOpen) { TypePanel(s) }
    if (typing) TextInputDialog(s.content.text, { typing = false }, newLines = true) { s.setText(it); typing = false }
}

@Composable
private fun TextPanel(s: TextState, picture: PipetteSource, onPopup: (OpenPopup?) -> Unit, onType: () -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) =
    BottomToolPanel(expanded = s.expanded, onExpand = { s.expanded = !s.expanded }, primaryRow = {
        // 16dp apart as row 2's: each over one of them
        Row(Modifier.width(ROW_W), Arrangement.spacedBy(PANEL_BUTTON_GAP), Alignment.CenterVertically) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                ColorBtn(s.options.color, ColorOpacity({ s.opacity }, s::finish, s::slideOpacity), picture, onPopup, Modifier, PANEL_BUTTON_SIZE)
                TextField(s, onType, Modifier.weight(1f))
                FontField(s, onPopup, Modifier.weight(1f))
            }
            ToolBtn(AppIcons.Settings) { s.settingsOpen = true }
            ConfirmButtons(onCancel, onConfirm)
        }
    }, secondaryRow = {
        AlignButtons(s)
        RotatableFrameButtons(s)
        FrameButtons(s)
    }, fieldsGap = FIELDS_GAP) {
        FrameFields(s)
        LayerPlacementFields(s)
    }

@Composable
private fun AlignButtons(s: TextState) = TextAlignment.entries.forEach { a -> ToggleBtn(a.icon, a == s.content.align) { s.setAlign(a) } }

@Composable
private fun TextField(s: TextState, onClick: () -> Unit, modifier: Modifier) =
    Box(modifier.height(PANEL_BUTTON_SIZE).clip(SmallShape).background(ScreenBg).plainClickable(onClick).padding(horizontal = 8.dp), Alignment.CenterStart) {
        Text(if (s.empty) stringResource(R.string.text) else s.content.text, color = if (s.empty) Grey else Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
private fun TypePanel(s: TextState) {
    val weights = s.content.font.weights
    val weightRow: (@Composable RowScope.() -> Unit)? = if (weights == null) null else {
        {
            PanelSlider({ FieldIcon(AppIcons.Boldness) }, s.weight, weights, Modifier.weight(1f),
                "", resetValue = s.options.weight.default, onFinished = s::finish, onChange = s::slideWeight)
        }
    }
    val spacingRow: @Composable RowScope.() -> Unit = {
        PanelSlider({ FieldIcon(AppIcons.VerticalArrows, Modifier.rotate(90f)) }, s.content.spacing, s.options.spacing.range, Modifier.weight(1f),
            "%", resetValue = s.options.spacing.default, onFinished = s::finish, onChange = s::slideSpacing)
    }
    BottomToolPanel(Modifier.width(ROW_W + PANEL_PADDING * 2), primaryRow = weightRow ?: spacingRow,
        secondaryRow = if (weightRow != null) spacingRow else null) {
        PanelSlider({ FieldIcon(AppIcons.VerticalArrows) }, s.content.lineSpacing, s.options.lineSpacing.range, Modifier.weight(1f),
            "%", resetValue = s.options.lineSpacing.default, onFinished = s::finish, onChange = s::slideLineSpacing)
    }
}
