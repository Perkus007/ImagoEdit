package com.perkus.imagoedit.ui.editor

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.data.Feedback
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.AppSlider
import com.perkus.imagoedit.ui.common.DISABLED_ALPHA
import com.perkus.imagoedit.ui.common.NumField
import com.perkus.imagoedit.ui.common.doubleTapped
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.common.rememberBounds
import com.perkus.imagoedit.ui.common.rememberCheckerBrush
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.BtnGreen
import com.perkus.imagoedit.ui.theme.Grey
import com.perkus.imagoedit.ui.theme.Red
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SmallShape
import com.perkus.imagoedit.ui.theme.TranslucentGray
import kotlin.math.roundToInt

private const val ICON_K = 0.64f // иконка круглой кнопки от её размера: 32 dp при 50
private const val LIGHT = 0.18f // яркость цвета (luminance), выше которой иконка на нём чёрная: контраст с чёрным и белым равен
private val ROUND_BTN = 50.dp
private val CHECKER = 4.dp // клетка шахматки под цветом кнопки
private val PAGE_ANIM = tween<IntOffset>(PANEL_ANIM_DURATION_MS)
internal val TAB_STYLE = TextStyle(fontSize = 14.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
private val TAB_PAD = 4.dp
private val TAB_GAP = 8.dp
private val INFO_ICON = 20.dp

internal fun tabInsets(info: Boolean) = if (info) TAB_GAP * 3 + INFO_ICON else TAB_PAD * 2

@Composable
internal fun PanelTab(
    title: Int, on: Boolean, modifier: Modifier, onInfo: (() -> Unit)? = null,
    alignment: Alignment.Horizontal = if (onInfo == null) Alignment.CenterHorizontally else Alignment.End, onClick: () -> Unit
) = Row(
    modifier.fillMaxHeight().clip(SmallShape)
        .then(if (on) Modifier.background(Color.White) else Modifier.border(1.dp, Grey, SmallShape))
        .plainClickable(onClick).padding(horizontal = if (onInfo != null) TAB_GAP else TAB_PAD, vertical = TAB_PAD),
    Arrangement.spacedBy(TAB_GAP, alignment), Alignment.CenterVertically
) {
    val color = if (on) Color.Black else Color.White
    Text(stringResource(title), Modifier.weight(1f, fill = false), color, style = LocalTextStyle.current.merge(TAB_STYLE))
    if (onInfo != null) Icon(AppIcons.Info, null, Modifier.size(INFO_ICON).plainClickable(onInfo), color)
}

/** [fill] is read in the draw phase; [onLongClick] null — none, no system haptic: Feedback follows the app's settings */
@Composable
fun RoundBtn(icon: ImageVector?, active: Boolean, modifier: Modifier = Modifier, fill: () -> Color = { if (active) Color.White else Color.Transparent }, size: Dp = ROUND_BTN,
    onLongClick: (() -> Unit)? = null, tint: Color = if (active) Color.Black else Color.White, onClick: (anchor: Rect) -> Unit) {
    val bounds = rememberBounds()
    Box(
        modifier.trackBounds(bounds).size(size).clip(CircleShape).drawBehind { drawRect(fill()) }.border(1.dp, TranslucentGray, CircleShape)
            .combinedClickable(interactionSource = null, indication = null, onLongClick = onLongClick, hapticFeedbackEnabled = false) { onClick(bounds.rect) },
        Alignment.Center
    ) { icon?.let { Icon(it, null, Modifier.size(size * ICON_K), tint) } }
}

/** Opens the color panel. Filled with the color at [opacity] over a checker, read in the draw phase: follows the panel without recomposition. [icon] over it —
black or white, whichever stands out on the color (then read in composition) */
@Composable
fun ColorBtn(o: ColorOptions, opacity: ColorOpacity?, source: PipetteSource, onOpen: (OpenPopup) -> Unit, modifier: Modifier = Modifier, size: Dp = ROUND_BTN,
    onLongClick: (() -> Unit)? = null, icon: ImageVector? = null) =
    RoundBtn(icon, false, modifier.background(rememberCheckerBrush(CHECKER), CircleShape).drawBehind {
        drawCircle(o.brush, alpha = opacity.alpha)
    }, size = size, onLongClick = onLongClick,
        tint = if (icon != null && o.contrastColor.luminance() > LIGHT) Color.Black else Color.White) { onOpen(colorPopup(o, opacity, source, it)) }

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

/** A weight/fill [modifier] stretches it (size comes after and yields). Disabled — translucent as a whole */
@Composable
fun ToolBtn(icon: ImageVector, modifier: Modifier = Modifier, tint: Color = Color.White, bg: Color = Color.Transparent, enabled: Boolean = true, rotation: () -> Float = { 0f },
    indication: Indication? = LocalIndication.current, onClick: () -> Unit
) = Box(modifier.size(PANEL_BUTTON_SIZE).alpha(if (enabled) 1f else DISABLED_ALPHA).clip(SmallShape).background(bg).clickable(interactionSource = null, indication = indication, enabled = enabled, onClick = onClick),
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

/** [label] (double tap applies [resetValue] when set), field (NumPad ✓ → [onApply]) and slider ([onChange], released → [onFinished]): the rest of the row,
300 dp in a row sized by its content */
@Composable
fun PanelSlider(label: @Composable () -> Unit, value: Int, range: IntRange, modifier: Modifier, suffix: String = "px", resetValue: Int? = null,
    onFinished: (() -> Unit)? = null, onChange: (Int) -> Unit, onApply: (Int) -> Unit = { onChange(it.coerceIn(range)); onFinished?.invoke() }) =
    PanelSlider(label, value.toFloat(), range, modifier, suffix, resetValue, onFinished, onChange) { onApply(it.roundToInt()) }

@Composable
fun PanelSlider(label: @Composable () -> Unit, value: Float, range: IntRange, modifier: Modifier, suffix: String = "px", resetValue: Int? = null,
    onFinished: (() -> Unit)? = null, onChange: (Int) -> Unit, onApply: (Float) -> Unit) =
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(if (resetValue != null) Modifier.doubleTapped(onApply) { onApply(resetValue.toFloat()) } else Modifier) { label() }
        PanelField(value, {}, suffix, onApply)
        AppSlider(value, onChange, range, Modifier.weight(1f).width(PANEL_SLIDER_WIDTH).height(PANEL_BUTTON_SIZE), onFinished = onFinished)
    }

@Composable
fun FieldText(text: String, color: Color = Color.White) = Text(text, color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold)

@Composable
fun FieldIcon(icon: ImageVector, modifier: Modifier = Modifier) = Icon(icon, null, modifier.size(20.dp), Color.White)

/** A row of a two-page panel: the next page comes from below, the previous from above */
@Composable
fun RowScope.PagedRow(page: MutableIntState, up: Boolean, content: @Composable RowScope.(page: Int) -> Unit) {
    AnimatedContent(page.intValue, Modifier.weight(1f).clipToBounds(), {
        val next = targetState > initialState
        slideInVertically(PAGE_ANIM) { if (next) it else -it } togetherWith slideOutVertically(PAGE_ANIM) { if (next) -it else it }
    }, label = "page") { p -> Row(horizontalArrangement = Arrangement.spacedBy(PANEL_BUTTON_GAP), verticalAlignment = Alignment.CenterVertically) { content(p) } }
    ToolBtn(AppIcons.Back, enabled = (page.intValue > 0) == up, rotation = { if (up) 90f else -90f }) { page.intValue = if (up) 0 else 1 }
}

/** [label] as wide as the widest of [labels]. [resettable] enables double-tap reset to zero. */
@Composable
fun RowScope.AlignedSlider(label: Int, labels: List<Int>, value: Int, range: IntRange, suffix: String = "%", resettable: Boolean = true, set: (Int) -> Unit) =
    PanelSlider({ AlignedLabel(label, labels) }, value, range, Modifier.weight(1f), suffix, if (resettable) 0 else null, onChange = set, onApply = set)

/** [label] as wide as the widest of [labels], at its end: next to the field */
@Composable
fun AlignedLabel(label: Int, labels: List<Int>) = Box(contentAlignment = Alignment.CenterEnd) { labels.forEach { FieldText(stringResource(it), if (it == label) Color.White else Color.Transparent) } }
