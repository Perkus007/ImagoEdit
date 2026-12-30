package com.perkus.imagoedit.ui.common

import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.Grey
import com.perkus.imagoedit.ui.theme.LightFieldBg
import com.perkus.imagoedit.ui.theme.LightFieldBorder
import com.perkus.imagoedit.ui.theme.SideBarBg
import com.perkus.imagoedit.ui.theme.TranslucentGray
import kotlin.math.roundToInt

val SIDEBAR_W = 80.dp
val BAR_H = 40.dp // верхняя полоса, ряд кнопок, сторона IconBtn
private val FIELD_W = 56.dp // вмещает «100px»
private val FIELD_SHAPE = RoundedCornerShape(4.dp)
private val GRADIENT_TRACK_H = 16.dp
internal val SLIDER_THUMB_SIZE = 28.dp
val LABELED_SLIDER_W = 200.dp // одной длины во всех строках окна; своя длина ползунка панели
private val BUSY_SHADOW_OFFSET = 1.dp
private val BUSY_SHADOW_BLUR = 2.dp
const val DISABLED_ALPHA = 0.3f // неактивная кнопка и пункт меню
internal val MenuItemShape = RoundedCornerShape(4.dp)
private val MENU_LIST_H = 260.dp // ~6.5 пунктов: обрезанный снизу подсказывает прокрутку
private val BAR_GAP = 2.dp
private val THUMB_W = 4.dp
internal val BAR_ROOM = THUMB_W + BAR_GAP * 2
private val THUMB_MIN = 24.dp

@Composable
fun Bar(modifier: Modifier = Modifier, arrangement: Arrangement.Horizontal = Arrangement.spacedBy(16.dp), content: @Composable RowScope.() -> Unit) = Row(modifier.fillMaxWidth().background(BarBg).height(BAR_H), arrangement, Alignment.CenterVertically, content = content)
private val titleFont = FontFamily(Font(R.font.roboto_slab_variable, weight = FontWeight.Black,
    variationSettings = FontVariation.Settings(FontVariation.weight(400))))

@Composable
fun AppTitle(modifier: Modifier = Modifier, text: String = stringResource(R.string.app_name)) =
    Text(text, modifier, fontSize = 22.sp, fontStyle = FontStyle.Italic,
        fontFamily = titleFont, fontWeight = FontWeight.Black)
@Composable
fun SideBar(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier.width(SIDEBAR_W).fillMaxHeight().background(SideBarBg), content = content)
@Composable
fun IconBtn(icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) = IconButton(onClick, Modifier.size(BAR_H), enabled = enabled) { Icon(icon, null, Modifier.size(24.dp)) }
/** Display only: the caller's container toggles */
@Composable
fun AppSwitch(checked: Boolean) = Switch(
    checked, null, colors = SwitchDefaults.colors(
        checkedThumbColor = BtnGray, checkedTrackColor = Color.White, checkedBorderColor = Color.White,
        uncheckedThumbColor = Color.White, uncheckedTrackColor = BtnGray, uncheckedBorderColor = BtnGray
    )
)

/** White while [active] */
@Composable
fun MenuBtn(icon: ImageVector, active: Boolean, onClick: (anchor: Rect) -> Unit) {
    val bounds = rememberBounds()
    CompositionLocalProvider(LocalContentColor provides if (active) Color.Black else LocalContentColor.current) {
        Box(Modifier.trackBounds(bounds).then(if (active) Modifier.background(Color.White, CircleShape) else Modifier)) {
            IconBtn(icon) { onClick(bounds.rect) }
        }
    }
}

/** A popover menu row. [indication] = null for one-shot actions; [lead] — 24dp, gets the text color */
@Composable
fun MenuItem(text: String, selected: Boolean = false, enabled: Boolean = true, indication: Indication? = LocalIndication.current, onClick: () -> Unit, lead: @Composable (Color) -> Unit) {
    val color = Color.Black.copy(alpha = if (enabled) 1f else DISABLED_ALPHA)
    Row(
        Modifier.fillMaxWidth().clip(MenuItemShape).then(if (selected) Modifier.background(TranslucentGray) else Modifier)
            .clickable(interactionSource = null, indication = indication, enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically
    ) {
        lead(color)
        Text(text, color = color, fontSize = 14.sp, maxLines = 1)
    }
}

@Composable
fun MenuList(modifier: Modifier = Modifier, maxHeight: Dp = MENU_LIST_H, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Column(
        modifier.heightIn(max = maxHeight).scrollbar(scroll).verticalScroll(scroll, overscrollEffect = null),
        Arrangement.spacedBy(4.dp), content = content
    )
}

/** Read in the draw phase: scrolling doesn't recompose. Rows of one height */
fun Modifier.scrollbar(s: LazyListState) = drawWithContent {
    drawContent()
    val info = s.layoutInfo
    val row = info.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: return@drawWithContent
    drawThumb(s.firstVisibleItemIndex * row + s.firstVisibleItemScrollOffset, row * info.totalItemsCount, BAR_GAP)
}

/** Draw in the card’s reserved left padding, outside the scrolling content. */
internal fun Modifier.scrollbar(s: ScrollState) = drawWithContent {
    drawContent()
    drawThumb(s.value.toFloat(), size.height + s.maxValue, BAR_GAP - BAR_ROOM)
}

private fun DrawScope.drawThumb(scrolled: Float, all: Float, leftInset: Dp) {
    if (all <= size.height) return
    val w = THUMB_W.toPx()
    val len = maxOf(size.height * size.height / all, THUMB_MIN.toPx()).coerceAtMost(size.height)
    val x = leftInset.toPx()
    val y = scrolled / (all - size.height) * (size.height - len)
    drawRoundRect(Grey, Offset(x, y.coerceIn(0f, size.height - len)), Size(w, len), CornerRadius(w / 2))
}

internal val LocalBusyOperations = staticCompositionLocalOf<MutableIntState> { error("ScreenFrame missing") }

@Composable
internal fun ReportBusyOperation() {
    val operations = LocalBusyOperations.current
    DisposableEffect(operations) {
        operations.intValue++
        onDispose { operations.intValue-- }
    }
}

@Composable
internal fun BusyOverlay(label: String = stringResource(R.string.busy), action: @Composable () -> Unit = {}) {
    if (LocalBusyOperations.current.intValue == 0 || !LocalWindowInfo.current.isWindowFocused) return
    Box(Modifier.fillMaxSize().consumeTaps(), Alignment.Center) {
        val shadow = with(LocalDensity.current) { Shadow(Color.Black, Offset(BUSY_SHADOW_OFFSET.toPx(), BUSY_SHADOW_OFFSET.toPx()), BUSY_SHADOW_BLUR.toPx()) }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Color.White)
            Text(label, color = Color.White, fontSize = 14.sp, style = TextStyle(shadow = shadow))
            action()
        }
    }
}

fun Modifier.consumeTaps() = pointerInput(Unit) { detectTapGestures { } }

/** The element shows its state only by its own colors; no extra objects per element */
fun Modifier.plainClickable(onClick: () -> Unit) = clickable(interactionSource = null, indication = null, onClick = onClick)

/** Downs consumed by the card are skipped. Keyed by the lambda: pointerInput(Unit) would keep the first [onDismiss] */
fun Modifier.tapToDismiss(onDismiss: () -> Unit) = pointerInput(onDismiss) { awaitEachGesture { awaitFirstDown().consume(); onDismiss() } }

/** Press → [onDismiss] without consuming: the touch also reaches the siblings below. Keep it composed for the screen's lifetime, never inside the overlay it dismisses:
removing it mid-gesture cancels their gesture too */
fun Modifier.dismissOnPress(onDismiss: () -> Unit): Modifier = this then DismissOnPressElement(onDismiss)

private data class DismissOnPressElement(val onDismiss: () -> Unit) : ModifierNodeElement<DismissOnPressNode>() {
    override fun create() = DismissOnPressNode(onDismiss)
    override fun update(node: DismissOnPressNode) { node.onDismiss = onDismiss }
    override fun InspectorInfo.inspectableProperties() {
        name = "dismissOnPress"
        properties["onDismiss"] = onDismiss
    }
}

private class DismissOnPressNode(var onDismiss: () -> Unit) : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass == PointerEventPass.Main && pointerEvent.changes.any { it.changedToDownIgnoreConsumed() }) onDismiss()
    }
    override fun onCancelPointerInput() {}
    override fun sharePointerInputWithSiblings() = true
}

/** Not state: read only on click */
class Bounds { var rect = Rect.Zero }

@Composable
fun rememberBounds() = remember { Bounds() }

fun Modifier.trackBounds(b: Bounds) = onGloballyPositioned { b.rect = it.boundsInWindow() }

/** A quick double tap → [action]; [key] — what it depends on: pointerInput(Unit) would keep the first */
fun Modifier.doubleTapped(key: Any?, action: () -> Unit) = pointerInput(key) { detectTapGestures(onDoubleTap = { action() }) }

/** [onChange] while dragging, [onFinished] on release; NumPad ✓ → [onApply]; [onReset] — a quick double tap on the [label]. With a label the slider is fixed-width:
rows line up */
@Composable
fun SliderRow(value: Int, range: IntRange, suffix: String, label: String? = null, onFinished: (() -> Unit)? = null, onReset: (() -> Unit)? = null, onChange: (Int) -> Unit,
    onApply: (Float) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        label?.let { Text(it, Modifier.weight(1f).then(if (onReset != null) Modifier.doubleTapped(onReset, onReset) else Modifier), fontSize = 14.sp, textAlign = TextAlign.End, maxLines = 1) }
        SliderField(value, suffix, onApply)
        AppSlider(value, onChange, range, (if (label != null) Modifier.width(LABELED_SLIDER_W) else Modifier.weight(1f)).height(32.dp), onFinished = onFinished)
    }

/** A slider's number field on a light card; NumPad ✓ → [onApply] */
@Composable
fun SliderField(value: Int, suffix: String, onApply: (Float) -> Unit) =
    NumField(value.toString(), Modifier.width(FIELD_W).background(LightFieldBg, FIELD_SHAPE).border(1.dp, LightFieldBorder, FIELD_SHAPE), PaddingValues(4.dp), suffix, fontSize = 16.sp, lineHeight = 16.sp, onApply = onApply)

@Composable
internal fun SliderThumb(modifier: Modifier = Modifier, color: Color = BtnGray) =
    Box(modifier.size(SLIDER_THUMB_SIZE).background(color, CircleShape).border(2.dp, Color.White, CircleShape))

@Composable
internal fun GradientTrack(gradient: Brush, under: Brush? = null) =
    Box(Modifier.fillMaxWidth().height(GRADIENT_TRACK_H).then(if (under != null) Modifier.background(under, CircleShape) else Modifier).background(gradient, CircleShape))

/** [gradient] replaces the track; it spans the thumb center's travel: the color under the thumb matches */
@Composable
fun AppSlider(value: Number, onChange: (Int) -> Unit, range: IntRange, modifier: Modifier = Modifier, enabled: Boolean = true, onFinished: (() -> Unit)? = null, gradient: Brush? = null,
              under: Brush? = null) {
    val colors = SliderDefaults.colors(thumbColor = BtnGray, activeTrackColor = BtnGray, inactiveTrackColor = BtnGray)
    val state = remember(range) { SliderState(value.toFloat(), trackRange = range.first.toFloat()..range.last.toFloat()) }
    state.value = value.toFloat()
    Slider(
        state = state, onValueChange = { onChange(it.roundToInt()) }, modifier = modifier, enabled = enabled, onValueChangeFinished = onFinished, colors = colors,
        thumb = { SliderThumb(color = if (enabled) colors.thumbColor else colors.disabledThumbColor) },
        track = {
            if (gradient != null) GradientTrack(gradient, under)
            else SliderDefaults.Track(it, enabled = enabled, colors = colors, drawStopIndicator = null, thumbTrackGapSize = 0.dp)
        }
    )
}
