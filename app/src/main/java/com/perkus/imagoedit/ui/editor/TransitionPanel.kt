package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.PopoverCard
import com.perkus.imagoedit.ui.common.SliderRow
import com.perkus.imagoedit.ui.common.consumeTaps
import com.perkus.imagoedit.ui.common.rememberCheckerBrush
import kotlin.math.roundToInt

private val STRIP_W = 200.dp
private val STRIP_H = 16.dp
private val CHECKER = 4.dp
private val PANEL_W = STRIP_W + PANEL_BUTTON_GAP + panelRowWidth(7) + PANEL_PADDING * 2
/** One row: the opacity strip, the mode (shows the current one, switches), Inversion, snapping, Undo/Redo, Cancel, ✓ */
@Composable
fun TransitionOverlay(s: TransitionState, onPopup: (OpenPopup) -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    SlidingToolPanel {
        val o = s.options
        BottomToolPanel(primaryRow = {
            OpacityStrip(s, onPopup)
            ToolBtn(if (o.mode.value == TransitionMode.Linear) AppIcons.Linear else AppIcons.Radial, onClick = s::switchMode)
            ToolBtn(AppIcons.ArrowRightLeft, onClick = s::invert)
            SnapHistoryButtons(s)
            ConfirmButtons(onCancel, onConfirm)
        })
    }
}

private fun IntOption.red() = Color.Red.copy(alpha = value / MAX_OPACITY.toFloat())

/** Red by opacity over a checker from the start to the end; the buttons at its ends open their sliders. Read in the draw phase: follows the slider */
@Composable
private fun OpacityStrip(s: TransitionState, onPopup: (OpenPopup) -> Unit) = Box(Modifier.width(STRIP_W).height(PANEL_BUTTON_SIZE), Alignment.Center) {
    val o = s.options
    val checker = rememberCheckerBrush(CHECKER)
    Box(Modifier.fillMaxWidth().padding(horizontal = PANEL_BUTTON_SIZE / 2).height(STRIP_H).drawBehind {
        drawRect(checker)
        drawRect(Brush.horizontalGradient(listOf(o.startOpacity.red(), o.endOpacity.red())))
    })
    for (start in listOf(true, false)) {
        RoundBtn(null, false, Modifier.align(if (start) Alignment.CenterStart else Alignment.CenterEnd).background(checker, CircleShape),
            fill = { o.opacity(start).red() }, size = PANEL_BUTTON_SIZE) {
            onPopup(OpenPopup(ToolPopup.Opacity, it) { OpacityPopover(s, start) })
        }
    }
}

/** Over the panel, as wide */
@Composable
private fun OpacityPopover(s: TransitionState, start: Boolean) =
    PopoverCard(Modifier.fillMaxSize().padding(bottom = BAR_H + PANEL_GAP).wrapContentSize(Alignment.BottomCenter).consumeTaps().width(PANEL_W)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(stringResource(R.string.opacity), fontSize = 14.sp, maxLines = 1)
            val opacity = s.options.opacity(start)
            SliderRow(opacity.value, opacity.range, "%", onFinished = s::finish, onChange = { s.slideOpacity(start, it) }) {
                s.setOpacity(start, it.roundToInt())
            }
        }
    }
