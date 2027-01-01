package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.DISABLED_ALPHA
import com.perkus.imagoedit.ui.common.LocalFrame
import com.perkus.imagoedit.ui.common.TextInputDialog
import com.perkus.imagoedit.ui.common.anchored
import com.perkus.imagoedit.ui.common.consumeTaps
import com.perkus.imagoedit.ui.common.rememberBounds
import com.perkus.imagoedit.ui.common.tapToDismiss
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.BarBg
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
        Row(Modifier.width(ROW_W), Arrangement.spacedBy(PANEL_BUTTON_GAP), Alignment.CenterVertically) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                ColorBtn(s.options.color, ColorOpacity({ s.opacity }, s::finish, s::slideOpacity), picture, onPopup, Modifier, PANEL_BUTTON_SIZE)
                TextField(s, onType, Modifier.weight(1f))
                FontField(s, onPopup, Modifier.weight(1f))
            }
            ConfirmButtons(onCancel, onConfirm)
        }
    }, secondaryRow = {
        ToolBtn(AppIcons.Settings, enabled = !s.deforming) { s.settingsOpen = true }
        AlignButton(s, onPopup)
        RotatableFrameButtons(s)
        DeformationButton(s)
        FrameButtons(s)
    }, fieldsGap = FIELDS_GAP) {
        FrameFields(s)
        LayerPlacementFields(s)
    }

@Composable
private fun AlignButton(s: TextState, onPopup: (OpenPopup?) -> Unit) {
    val bounds = rememberBounds()
    ToolBtn(s.content.align.icon, Modifier.trackBounds(bounds), enabled = !s.deforming) {
        val anchor = bounds.rect
        onPopup(OpenPopup(ToolPopup.TextAlign, anchor) {
            DisposableEffect(s) { onDispose { s.finish() } }
            Box(Modifier.fillMaxSize().tapToDismiss { onPopup(null) })
            Row(Modifier.anchored(anchor, LocalFrame.current) { a, w, h ->
                Offset(a.center.x - w / 2f, a.top - h - PANEL_GAP.toPx())
            }.clip(SmallShape).background(BarBg).consumeTaps().padding(8.dp), Arrangement.spacedBy(8.dp)) {
                TextAlignment.entries.forEach { a ->
                    ToggleBtn(a.icon, a == s.content.align) { s.slide(s.content.copy(align = a)) }
                }
            }
        })
    }
}

internal fun Modifier.textPanelField(s: TextState, onClick: () -> Unit) =
    height(PANEL_BUTTON_SIZE).alpha(if (s.deforming) DISABLED_ALPHA else 1f).clip(SmallShape).background(ScreenBg)
        .clickable(interactionSource = null, indication = null, enabled = !s.deforming, onClick = onClick)

@Composable
private fun TextField(s: TextState, onClick: () -> Unit, modifier: Modifier) =
    Box(modifier.textPanelField(s, onClick).padding(horizontal = 8.dp), Alignment.CenterStart) {
        Text(if (s.empty) stringResource(R.string.text) else s.content.text, color = if (s.empty) Grey else Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
private fun TypePanel(s: TextState) {
    BottomToolPanel(Modifier.padding(horizontal = 32.dp).fillMaxWidth(), primaryRow = {
        s.content.font.weights?.let { weights ->
            PanelSlider({ FieldIcon(AppIcons.Boldness) }, s.weight, weights, Modifier.weight(1f),
                "", resetValue = s.options.weight.default, onChange = { s.slide(s.content.copy(weight = it)) })
        }
        PanelSlider({ FieldIcon(AppIcons.HandleBottomRight) }, s.content.slant, s.options.slant.range, Modifier.weight(1f),
            "°", resetValue = s.options.slant.default, onChange = { s.slide(s.content.copy(slant = it)) })
    }, secondaryRow = {
        PanelSlider({ FieldIcon(AppIcons.VerticalArrows, Modifier.rotate(90f)) }, s.content.spacing, s.options.spacing.range, Modifier.weight(1f),
            "%", resetValue = s.options.spacing.default, onChange = { s.slide(s.content.copy(spacing = it)) })
        PanelSlider({ FieldIcon(AppIcons.VerticalArrows) }, s.content.lineSpacing, s.options.lineSpacing.range, Modifier.weight(1f),
            "%", resetValue = s.options.lineSpacing.default, onChange = { s.slide(s.content.copy(lineSpacing = it)) })
    })
}
