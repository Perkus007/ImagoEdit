package com.perkus.imagoedit.ui.editor

import android.graphics.RectF
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.Feedback
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.AppSlider
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.DISABLED_ALPHA
import com.perkus.imagoedit.ui.common.LABELED_SLIDER_W
import com.perkus.imagoedit.ui.common.NumField
import com.perkus.imagoedit.ui.common.SliderRow
import com.perkus.imagoedit.ui.common.consumeTaps
import com.perkus.imagoedit.ui.common.doubleTapped
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.BtnGreen
import com.perkus.imagoedit.ui.theme.Red
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SmallShape
import kotlin.math.roundToInt

const val PANEL_ANIM_DURATION_MS = 300 // шеврон, ряды, уход и выезд панелей
val PANEL_ANIM = tween<Float>(PANEL_ANIM_DURATION_MS)
private val PANEL_RESIZE = tween<IntSize>(PANEL_ANIM_DURATION_MS)

/** Slides by its own height and fades */
val PANEL_IN = slideInVertically(tween(PANEL_ANIM_DURATION_MS)) { it } + fadeIn(PANEL_ANIM)
val PANEL_OUT = slideOutVertically(tween(PANEL_ANIM_DURATION_MS)) { it } + fadeOut(PANEL_ANIM)

/** As wide as [buttons] ToolBtns 16dp apart: rows kept flush */
fun rowWidth(buttons: Int) = 32.dp * buttons + 16.dp * (buttons - 1)

/** A tool's bottom panel: [buttons]; [more] — a row always under them; [expanded] unfolds [unfolded], then [fields] [fieldsGap] apart. With [onExpand] a chevron toggles it,
leading [buttons] if [chevronTop], else [more]. Each slot its own recomposition scope */
@Composable
fun BottomPanel(expanded: Boolean, onExpand: (() -> Unit)?, modifier: Modifier, buttons: @Composable RowScope.() -> Unit, more: (@Composable RowScope.() -> Unit)? = null,
    unfolded: (@Composable RowScope.() -> Unit)? = null, chevronTop: Boolean = more == null, fieldsGap: Dp = 8.dp, fields: @Composable RowScope.() -> Unit) {
    val rot = animateFloatAsState(targetValue = if (expanded) 180f else 0f, animationSpec = PANEL_ANIM, label = "chevron")
    val chevron = @Composable { if (onExpand != null) ToolBtn(AppIcons.ChevronUp, rotation = { rot.value }, onClick = onExpand) }

    Column(
        modifier = modifier
            .toolPanel()
            .clip(SmallShape)
            .background(BarBg)
            .padding(horizontal = 8.dp)
            .consumeTaps(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.height(BAR_H), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            if (chevronTop) chevron()
            buttons()
        }
        more?.let {
            Row(Modifier.height(BAR_H), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                if (!chevronTop) chevron()
                it()
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(PANEL_RESIZE) + fadeIn(PANEL_ANIM),
            exit = shrinkVertically(PANEL_RESIZE) + fadeOut(PANEL_ANIM)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                unfolded?.let { Row(Modifier.height(BAR_H), Arrangement.spacedBy(16.dp), Alignment.CenterVertically, content = it) }
                Row(Modifier.height(BAR_H), Arrangement.spacedBy(fieldsGap), Alignment.CenterVertically, content = fields)
            }
        }
    }
}

/** A frame tool's panel: chevron, [extra], ratio lock, snapping, Undo/Redo, Cancel, ✓; [more] — a row under them; the chevron unfolds [unfolded], then X, Y, W, H, [extraFields].
The frame is read ONLY in the fields: gestures recompose only that row */
@Composable
fun FramePanel(s: FrameState<*>, modifier: Modifier, extra: @Composable RowScope.() -> Unit = {}, extraFields: @Composable RowScope.() -> Unit = {}, fieldsGap: Dp = 8.dp,
    more: (@Composable RowScope.() -> Unit)? = null, unfolded: (@Composable RowScope.() -> Unit)? = null, afterSnap: @Composable () -> Unit = {}, onCancel: () -> Unit, onConfirm: () -> Unit) =
    BottomPanel(s.expanded, { s.expanded = !s.expanded }, modifier, buttons = {
        extra()
        FrameButtons(s, afterSnap)
        ConfirmButtons(onCancel, onConfirm)
    }, more = more, unfolded = unfolded, chevronTop = true, fieldsGap = fieldsGap) {
        FrameFields(s)
        extraFields()
    }

@Composable
fun FrameButtons(s: FrameState<*>, afterSnap: @Composable () -> Unit = {}) {
    ToolBtn(if (s.free) AppIcons.UnlinkVertical else AppIcons.LinkVertical) { s.free = !s.free }
    SnapHistoryButtons(s, afterSnap)
}

@Composable
fun SnapHistoryButtons(s: CanvasTool<*>, afterSnap: @Composable () -> Unit = {}) {
    ToolBtn(if (s.snapOff) AppIcons.MagnetOff else AppIcons.MagnetOn) { s.snapOff = !s.snapOff }
    afterSnap()
    ToolBtn(AppIcons.StepBack, enabled = s.canUndo) { Feedback.tap(); s.undo() }
    ToolBtn(AppIcons.StepForward, enabled = s.canRedo) { Feedback.tap(); s.redo() }
}

@Composable
fun ConfirmButtons(onCancel: () -> Unit, onConfirm: () -> Unit) {
    CancelBtn(onCancel)
    ConfirmBtn(onConfirm)
}

@Composable
fun CancelBtn(onClick: () -> Unit) = ToolBtn(AppIcons.Cancel, bg = Red, onClick = onClick)

@Composable
fun ConfirmBtn(onClick: () -> Unit) = ToolBtn(AppIcons.Check, bg = BtnGreen, onClick = onClick)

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
    FrameField.OPACITY -> 0f
}

@Composable
private fun FieldLabel(f: FrameField, colon: Boolean) {
    val label = when (f) {
        FrameField.X -> "X"
        FrameField.Y -> "Y"
        FrameField.W -> stringResource(R.string.size_w)
        FrameField.H -> stringResource(R.string.size_h)
        FrameField.ANGLE -> return FieldIcon(AppIcons.Angle)
        FrameField.OPACITY -> return FieldIcon(AppIcons.Opacity)
    }
    FieldText(if (colon) "$label:" else label)
}

@Composable
fun FrameParam(f: FrameField, value: Float, onApply: ((Float) -> Unit)? = null) = PanelField(value, { FieldLabel(f, onApply == null) }, f.suffix, onApply)

/** X, Y — the bounds' top-left; W, H — the frame's sides */
@Composable
fun FrameFields(s: FrameState<*>) {
    val t = s.t
    val b = t.bounds()
    for (f in FRAME_FIELDS) FrameParam(f, t.field(f, b)) { s.setField(f, it) }
}

@Composable
fun FrameActionFields(s: FrameState<*>, action: FrameAction) {
    val fields = when (action) {
        FrameAction.MOVE -> MOVE_FIELDS
        FrameAction.RESIZE -> RESIZE_FIELDS
        FrameAction.ROTATE -> ROTATE_FIELDS
    }
    val t = s.t
    val b = t.bounds()
    for (f in fields) FrameParam(f, t.field(f, b))
}

/** A weight/fill [modifier] stretches it (size comes after and yields). Disabled — translucent as a whole */
@Composable
fun ToolBtn(icon: ImageVector, modifier: Modifier = Modifier, tint: Color = Color.White, bg: Color = Color.Transparent, enabled: Boolean = true, rotation: () -> Float = { 0f },
    indication: Indication? = LocalIndication.current, onClick: () -> Unit
) = Box(modifier.size(32.dp).alpha(if (enabled) 1f else DISABLED_ALPHA).clip(SmallShape).background(bg).clickable(interactionSource = null, indication = indication, enabled = enabled, onClick = onClick),
    Alignment.Center) {
    // Read in the draw phase: the chevron animation doesn't recompose
    Icon(icon, null, Modifier.size(24.dp).graphicsLayer { rotationZ = rotation() }, tint)
}

/** [on]: a black icon on white */
@Composable
fun ToggleBtn(icon: ImageVector, on: Boolean, modifier: Modifier = Modifier, indication: Indication? = LocalIndication.current, enabled: Boolean = true,
    rotation: () -> Float = { 0f }, onClick: () -> Unit) =
    ToolBtn(icon, modifier, if (on) Color.Black else Color.White, if (on) Color.White else Color.Transparent, enabled, rotation, indication, onClick)

private fun fmt(v: Float): String {
    val r = (v * 100).roundToInt() / 100f
    return if (r == r.toInt().toFloat()) r.toInt().toString() else r.toString()
}

/** NumPad ✓ → [onApply]; null — read-only text */
@Composable
fun PanelField(value: Float, label: @Composable () -> Unit, suffix: String = "", onApply: ((Float) -> Unit)? = null) =
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        label()
        if (onApply != null) NumField(
            fmt(value), Modifier.width(48.dp).background(ScreenBg, SmallShape), PaddingValues(vertical = 2.dp),
            suffix = suffix, color = Color.White, fontSize = 14.sp, onApply = onApply
        ) else Text(fmt(value) + suffix, color = Color.White, fontSize = 14.sp, lineHeight = 16.sp)
    }

/** [label] ([resettable]: a quick double tap → [onApply] 0), field (NumPad ✓ → [onApply]) and slider ([onChange], released → [onFinished]): the rest of the row,
LABELED_SLIDER_W in a row sized by its content */
@Composable
fun PanelSlider(label: @Composable () -> Unit, value: Int, range: IntRange, modifier: Modifier, suffix: String = "px", resettable: Boolean = false,
    onFinished: (() -> Unit)? = null, onChange: (Int) -> Unit, onApply: (Int) -> Unit) =
    PanelSlider(label, value.toFloat(), range, modifier, suffix, resettable, onFinished, onChange) { onApply(it.roundToInt()) }

@Composable
fun PanelSlider(label: @Composable () -> Unit, value: Float, range: IntRange, modifier: Modifier, suffix: String = "px", resettable: Boolean = false,
    onFinished: (() -> Unit)? = null, onChange: (Int) -> Unit, onApply: (Float) -> Unit) =
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.resetOnDoubleTap(resettable) { onApply(it.toFloat()) }) { label() }
        PanelField(value, {}, suffix, onApply)
        AppSlider(value, onChange, range, Modifier.weight(1f).width(LABELED_SLIDER_W).height(32.dp), onFinished = onFinished)
    }

/** On a popover card over a panel: an equal share of the row, the label hugs its text; [resettable] — as PanelSlider's */
@Composable
fun RowScope.PopoverSlider(label: AnnotatedString, value: Int, range: IntRange, suffix: String, onFinished: () -> Unit, onChange: (Int) -> Unit, resettable: Boolean = false,
    onApply: (Int) -> Unit) =
    Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(label, Modifier.resetOnDoubleTap(resettable, onApply), fontSize = 14.sp, maxLines = 1)
        SliderRow(value, range, suffix, onFinished = onFinished, onChange = onChange) { onApply(it.roundToInt()) }
    }

/** [onApply] 0 on a quick double tap */
private fun Modifier.resetOnDoubleTap(on: Boolean, onApply: (Int) -> Unit) = if (on) doubleTapped(onApply) { onApply(0) } else this

@Composable
fun FieldText(text: String, color: Color = Color.White) = Text(text, color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold)

@Composable
fun FieldIcon(icon: ImageVector, modifier: Modifier = Modifier) = Icon(icon, null, modifier.size(20.dp), Color.White)
