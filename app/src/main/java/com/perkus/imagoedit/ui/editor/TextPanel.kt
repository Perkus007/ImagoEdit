package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.TextInputDialog
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.common.rememberBounds
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.Grey
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SmallShape

private const val ROWS = 2 // пока третий свёрнут
private val ROW_W = panelRowWidth(11)
private val PANEL_W = ROW_W + PANEL_PADDING * 2
private val SPACING_LABEL = AnnotatedString("A → B") // без перевода
private val WEIGHT_LABEL = buildAnnotatedString { // без перевода
    for (w in listOf(FontWeight.Thin, FontWeight.Black)) withStyle(SpanStyle(fontWeight = w)) { append('A') }
}
private val FIELDS_GAP = 16.dp

private val TextAlignment.icon
    get() = when (this) {
        TextAlignment.Start -> AppIcons.TextAlignJustifyStart
        TextAlignment.Center -> AppIcons.TextAlignJustifyCenter
        TextAlignment.End -> AppIcons.TextAlignJustifyEnd
    }

private val TextState.panelRows get() = if (expanded) ROWS + 1 else ROWS

/** [onPopup] null closes the popover. Slides away while the text dialog, color panel or font list is open */
@Composable
fun TextOverlay(s: TextState, picture: PipetteSource, open: ToolPopup?, onPopup: (OpenPopup?) -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    var typing by remember { mutableStateOf(false) }
    val away = typing || open == ToolPopup.Color || open == ToolPopup.Font
    if (s.preciseMove && !away) FrameNudges(s, s.panelRows)
    SlidingToolPanel(hidden = away) {
        TextPanel(s, picture, open, onPopup, { typing = true }, onCancel, onConfirm)
    }
    if (typing) TextInputDialog(s.content.text, { typing = false }, newLines = true) { s.setText(it); typing = false }
}

@Composable
private fun TextPanel(s: TextState, picture: PipetteSource, open: ToolPopup?, onPopup: (OpenPopup?) -> Unit, onType: () -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) =
    BottomToolPanel(expanded = s.expanded, onExpand = { s.expanded = !s.expanded }, primaryRow = {
        // 16dp apart as row 2's: each over one of them
        Row(Modifier.width(ROW_W), Arrangement.spacedBy(PANEL_BUTTON_GAP), Alignment.CenterVertically) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                ColorBtn(s.options.color, ColorOpacity({ s.opacity }, s::finish, s::slideOpacity), picture, onPopup, Modifier, PANEL_BUTTON_SIZE)
                TextField(s, onType, Modifier.weight(1f))
                FontField(s, onPopup, Modifier.weight(1f))
            }
            TypeBtn(s, open == ToolPopup.Type, onPopup)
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
private fun TypeBtn(s: TextState, open: Boolean, onPopup: (OpenPopup?) -> Unit) {
    val bounds = rememberBounds()
    ToggleBtn(AppIcons.Settings, open, Modifier.trackBounds(bounds)) {
        onPopup(OpenPopup(ToolPopup.Type, bounds.rect) { TypePopover(s) })
    }
}

/** Letter spacing, then a variable font's weight */
@Composable
private fun TypePopover(s: TextState) =
    PanelPopover(BAR_H * s.panelRows, PANEL_W) {
        PopoverSlider(SPACING_LABEL, s.content.spacing, s.options.spacing.range, "%", s::finish, s::slideSpacing, resettable = true, onApply = s::setSpacing)
        s.content.font.weights?.let { r -> PopoverSlider(WEIGHT_LABEL, s.weight, r, "", s::finish, s::slideWeight, onApply = s::setWeight) }
    }
