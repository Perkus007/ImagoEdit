package com.perkus.imagoedit.ui.editor

import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.Feedback
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.SmallShape
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlin.time.Duration.Companion.milliseconds

/** A frame tool's panel: chevron, [extra], ratio lock, snapping, Undo/Redo, Cancel, ✓; [secondaryRow] — a row under them; the chevron unfolds [expandedRow], then X, Y, W, H, [extraFields].
The frame is read ONLY in the fields: gestures recompose only that row */
@Composable
fun FramePanel(s: FrameState<*>, modifier: Modifier, extra: @Composable RowScope.() -> Unit = {}, extraFields: @Composable RowScope.() -> Unit = {}, fieldsGap: Dp = 8.dp,
    secondaryRow: (@Composable RowScope.() -> Unit)? = null, expandedRow: (@Composable RowScope.() -> Unit)? = null, afterSnap: @Composable () -> Unit = {}, onCancel: () -> Unit, onConfirm: () -> Unit) =
    BottomToolPanel(modifier, s.expanded, { s.expanded = !s.expanded }, primaryRow = {
        extra()
        FrameButtons(s, afterSnap)
        ConfirmButtons(onCancel, onConfirm)
    }, secondaryRow = secondaryRow, expandedRow = expandedRow, chevronTop = true, fieldsGap = fieldsGap) {
        FrameFields(s)
        extraFields()
    }

@Composable
fun FrameButtons(s: FrameState<*>, afterSnap: @Composable () -> Unit = {}) {
    ToolBtn(if (s.freeResize) AppIcons.UnlinkVertical else AppIcons.LinkVertical, enabled = s.canFlipAndToggleRatio) {
        s.freeResize = !s.freeResize
    }
    SnapHistoryButtons(s, afterSnap)
}

private val FRAME_FIELDS = listOf(FrameField.X, FrameField.Y, FrameField.W, FrameField.H)
private val MOVE_FIELDS = listOf(FrameField.X, FrameField.Y)
private val RESIZE_FIELDS = listOf(FrameField.W, FrameField.H)
private val ROTATE_FIELDS = listOf(FrameField.ANGLE)

private fun ContentTransform.field(f: FrameField, bounds: RectF) = when (f) {
    FrameField.X -> bounds.left
    FrameField.Y -> bounds.top
    FrameField.W -> w
    FrameField.H -> h
    FrameField.ANGLE -> angle
}

@Composable
private fun FieldLabel(f: FrameField, colon: Boolean) {
    val label = when (f) {
        FrameField.X -> "X"
        FrameField.Y -> "Y"
        FrameField.W -> stringResource(R.string.size_w)
        FrameField.H -> stringResource(R.string.size_h)
        FrameField.ANGLE -> return FieldIcon(AppIcons.Angle)
    }
    FieldText(if (colon) "$label:" else label)
}

@Composable
fun FrameValueField(f: FrameField, value: Float, onApply: ((Float) -> Unit)? = null) = PanelField(value, { FieldLabel(f, onApply == null) }, f.suffix, onApply)

@Composable
fun FrameFields(s: FrameState<*>, action: FrameAction? = null) {
    val fields = when (action) {
        null -> FRAME_FIELDS
        FrameAction.MOVE -> MOVE_FIELDS
        FrameAction.RESIZE -> RESIZE_FIELDS
        FrameAction.ROTATE -> ROTATE_FIELDS
    }
    val transform = s.transform
    val bounds = transform.bounds()
    for (field in fields) {
        val value = transform.field(field, bounds)
        if (action == null) FrameValueField(field, value) { s.setField(field, it) }
        else FrameValueField(field, value)
    }
}

@Composable
fun RotatableFrameButtons(s: RotatableFrameState<*>) {
    val enabled = s.canFlipAndToggleRatio
    ToolBtn(AppIcons.Inversion, enabled = enabled, rotation = { 90f }) { s.flip(horizontal = true) }
    ToolBtn(AppIcons.Inversion, enabled = enabled) { s.flip(horizontal = false) }
    PreciseMoveButton(s)
}

@Composable
fun PreciseMoveButton(s: FrameState<*>) {
    ToggleBtn(AppIcons.Arrows, s.preciseMove, onClick = s::togglePreciseMove)
}

@Composable
fun AngleField(s: RotatableFrameState<*>) = FrameValueField(FrameField.ANGLE, s.transform.angle) { s.setField(FrameField.ANGLE, it) }

@Composable
fun LayerPlacementFields(s: LayerPlacementState<*>) {
    AngleField(s)
    PanelField(s.opacity.toFloat(), { FieldIcon(AppIcons.Opacity) }, "%", s::setOpacity)
}

private val NUDGE_START_DELAY = 300.milliseconds
private val NUDGE_INTERVAL = 100.milliseconds
private const val NUDGE_FAST_AFTER = 5_000L
private const val NUDGE_FASTER_AFTER = 10_000L
private const val NUDGE_FASTEST_AFTER = 15_000L
private val NUDGE_FAST_INTERVAL = 40.milliseconds
private val NUDGE_FASTER_INTERVAL = 10.milliseconds
private val NUDGE_FASTEST_INTERVAL = 2.milliseconds

/** Above the tool's panel, [rows] of BAR_H */
@Composable
fun FrameNudges(s: FrameState<*>, rows: Int) = Box(Modifier.fillMaxSize().padding(4.dp)) {
    Nudge(s, 0f, -1f, 0f, Modifier.align(Alignment.TopCenter))
    Nudge(s, 0f, 1f, 180f, Modifier.align(Alignment.BottomCenter).padding(bottom = BAR_H * rows))
    Nudge(s, -1f, 0f, -90f, Modifier.align(Alignment.CenterStart))
    Nudge(s, 1f, 0f, 90f, Modifier.align(Alignment.CenterEnd))
}

@Composable
private fun Nudge(s: FrameState<*>, dx: Float, dy: Float, rotation: Float, modifier: Modifier) {
    val interaction = remember(s) { MutableInteractionSource() }
    var repeated by remember(s) { mutableStateOf(false) }

    LaunchedEffect(interaction) {
        interaction.interactions.filterIsInstance<PressInteraction>().collectLatest { event ->
            if (event is PressInteraction.Cancel) repeated = false
            if (event !is PressInteraction.Press) return@collectLatest
            val started = SystemClock.uptimeMillis()
            delay(NUDGE_START_DELAY)
            repeated = true
            Feedback.tap()
            try {
                while (true) {
                    s.nudge(dx, dy)

                    val held = SystemClock.uptimeMillis() - started
                    delay(when {
                        held >= NUDGE_FASTEST_AFTER -> NUDGE_FASTEST_INTERVAL
                        held >= NUDGE_FASTER_AFTER -> NUDGE_FASTER_INTERVAL
                        held >= NUDGE_FAST_AFTER -> NUDGE_FAST_INTERVAL
                        else -> NUDGE_INTERVAL
                    })
                }
            } finally {
                s.finish()
            }
        }
    }

    val button = if (dx == 0f) modifier.size(128.dp, 32.dp) else modifier.size(32.dp, 128.dp)
    Box(
        button.clip(SmallShape).background(BtnGray.copy(alpha = 0.6f))
            .clickable(interactionSource = interaction, indication = null) {
                if (!repeated) {
                    Feedback.tap()
                    s.nudge(dx, dy)
                    s.finish()
                }
                repeated = false
            },
        Alignment.Center
    ) {
        Icon(AppIcons.ChevronUp, null, Modifier.size(32.dp).rotate(rotation), Color.White)
    }
}
