package com.perkus.imagoedit.ui.editor

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.data.Feedback
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.SmallShape
import kotlinx.coroutines.delay

private const val NUDGE_START_DELAY = 100L
private const val NUDGE_FAST_AFTER = 5_000L
private const val NUDGE_FASTER_AFTER = 10_000L
private const val NUDGE_FAST_INTERVAL = 40L
private const val NUDGE_FASTER_INTERVAL = 20L

/** Angle and opacity are read ONLY in their fields: gestures recompose only that row */
@Composable
fun MoveOverlay(s: MoveState, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    if (s.precise) Nudges(s, if (s.expanded) 2 else 1)
    FramePanel(s, Modifier.align(Alignment.BottomCenter), extra = { PlaceButtons(s) }, extraFields = { TurnFields(s) }, onCancel = onCancel, onConfirm = onConfirm)
}

@Composable
fun PlaceButtons(s: PlaceState<*>) {
    ToolBtn(AppIcons.Inversion, rotation = { 90f }) { s.flipH() }
    ToolBtn(AppIcons.Inversion) { s.flipV() }
    ToggleBtn(AppIcons.Arrows, s.precise) { s.precise = !s.precise }
}

@Composable
fun TurnFields(s: PlaceState<*>) {
    AngleField(s)
    FrameParam(FrameField.OPACITY, s.opacity.toFloat()) { s.setField(FrameField.OPACITY, it) }
}

@Composable
fun AngleField(s: PlaceState<*>) = FrameParam(FrameField.ANGLE, s.t.angle) { s.setField(FrameField.ANGLE, it) }

/** Above the tool's panel, [rows] of BAR_H */
@Composable
fun Nudges(s: FrameState<*>, rows: Int) = Box(Modifier.fillMaxSize().padding(4.dp)) {
    Nudge(128.dp, 32.dp, 0f, Modifier.align(Alignment.TopCenter)) { s.nudge(0f, -1f) }
    Nudge(128.dp, 32.dp, 180f, Modifier.align(Alignment.BottomCenter).padding(bottom = BAR_H * rows)) { s.nudge(0f, 1f) }
    Nudge(32.dp, 128.dp, -90f, Modifier.align(Alignment.CenterStart)) { s.nudge(-1f, 0f) }
    Nudge(32.dp, 128.dp, 90f, Modifier.align(Alignment.CenterEnd)) { s.nudge(1f, 0f) }
}

@Composable
private fun Nudge(w: Dp, h: Dp, rotation: Float, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val nudge by rememberUpdatedState(onClick)
    var repeated by remember { mutableStateOf(false) }

    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        repeated = false
        val started = SystemClock.uptimeMillis()
        delay(NUDGE_START_DELAY)
        while (true) {
            if (!repeated) Feedback.tap()
            nudge()
            repeated = true

            val held = SystemClock.uptimeMillis() - started
            val interval = when {
                held >= NUDGE_FASTER_AFTER -> NUDGE_FASTER_INTERVAL
                held >= NUDGE_FAST_AFTER -> NUDGE_FAST_INTERVAL
                else -> NUDGE_START_DELAY
            }
            val untilNextSpeed = when {
                held < NUDGE_FAST_AFTER -> NUDGE_FAST_AFTER - held
                held < NUDGE_FASTER_AFTER -> NUDGE_FASTER_AFTER - held
                else -> Long.MAX_VALUE
            }
            if (untilNextSpeed < interval) {
                delay(untilNextSpeed)
                delay(if (held < NUDGE_FAST_AFTER) NUDGE_FAST_INTERVAL else NUDGE_FASTER_INTERVAL)
            } else {
                delay(interval)
            }
        }
    }

    Box(
        modifier.size(w, h).clip(SmallShape).background(BtnGray.copy(alpha = 0.6f))
            .clickable(interactionSource = interaction, indication = null) {
                if (!repeated) {
                    Feedback.tap()
                    nudge()
                }
                repeated = false
            },
        Alignment.Center
    ) {
        Icon(AppIcons.ChevronUp, null, Modifier.size(32.dp).rotate(rotation), Color.White)
    }
}
