package com.perkus.imagoedit.ui.editor

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.Project
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.fileH
import com.perkus.imagoedit.data.fileW
import com.perkus.imagoedit.data.movedIndex
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.Bar
import com.perkus.imagoedit.ui.common.IconBtn
import com.perkus.imagoedit.ui.common.MenuBtn
import com.perkus.imagoedit.ui.common.SideBar
import com.perkus.imagoedit.ui.common.drawChecker
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.common.rememberCheckerBrush
import com.perkus.imagoedit.ui.theme.Grey
import com.perkus.imagoedit.ui.theme.SideBarBg
import kotlin.math.roundToInt

private val LAYER_H = 64.dp
private val THUMB = 48.dp
private val STROKE = 2.dp // обводка миниатюры и кнопки видимости
private val STROKE_RADIUS = 4.dp // по средней линии обводки скруглена и миниатюра
private val VIS_BTN_W = 16.dp // с обводкой
private val VIS_BTN_H = 51.dp // с обводкой
private val VIS_BTN_START = 3.dp
private val THUMB_INSET_START = VIS_BTN_START + VIS_BTN_W // миниатюра центрируется в остатке

private class LayerDrag(private val list: LazyListState, item: LazyListItemInfo, private val startY: Float) {
    val from = item.index
    private val cell = item.size.toFloat()
    private val height get() = list.layoutInfo.viewportSize.height
    private val grabY = startY - (height - item.offset - item.size)
    private val length = list.layoutInfo.totalItemsCount * cell
    var fingerY by mutableFloatStateOf(startY)

    // Reverse layout: index zero is at the bottom.
    private val bottom get() = height + list.firstVisibleItemScrollOffset + list.firstVisibleItemIndex * cell
    private val pointerTop get() = (fingerY - grabY).coerceIn(bottom - length, bottom - cell)
    private var landing by mutableStateOf<Float?>(null)
    val released by derivedStateOf { landing != null }
    val top get() = landing?.let { bottom - (it + 1f) * cell } ?: pointerTop
    private val position get() = landing ?: ((bottom - pointerTop) / cell - 1f)
    val target by derivedStateOf { position.roundToInt() }

    fun release() { landing = position }

    suspend fun settle() {
        if (position != target.toFloat()) animate(position, target.toFloat(), animationSpec = tween(500)) { value, _ -> landing = value }
    }

    val speed: Float get() {
        val edge = minOf(cell * 0.6f, height / 2f)
        val upper = minOf(startY, edge)
        val lower = maxOf(startY, height - edge)
        return when {
            fingerY < upper && list.canScrollForward -> (upper - fingerY) / edge
            fingerY > lower && list.canScrollBackward -> (lower - fingerY) / edge
            else -> 0f
        }.coerceIn(-1f, 1f) * cell * 8f
    }
    val scrolling by derivedStateOf { !released && speed != 0f }

    fun offset(slot: Int, i: Int): Float {
        val direction = if (i > from) 1f else -1f
        val t = (1.5f - 2f * direction * (i - position)).coerceIn(0f, 1f)
        return (slot - i + direction * t * t * (3f - 2f * t)) * cell
    }
}

@Composable
fun LayersPanel(
    project: Project, bitmaps: List<ImageBitmap?>, masks: (Layer) -> LayerMask?, patches: (Layer) -> Tiles?,
    levels: Levels, selected: Int, listState: LazyListState, menuOpen: Boolean,
    onSelect: (Int) -> Unit, onToggleVisible: (Int) -> Unit, onMove: (from: Int, to: Int) -> Unit,
    onAdd: () -> Unit, onMenu: (anchor: Rect) -> Unit, modifier: Modifier = Modifier
) = SideBar(modifier) {
    val checker = rememberCheckerBrush(4.dp)
    val aspect = project.width.toFloat() / project.height
    var active by remember(listState, project.layers.size) { mutableStateOf<LayerDrag?>(null) }
    val haptic = LocalHapticFeedback.current
    val move by rememberUpdatedState(onMove)
    val drag = active
    val target = drag?.target ?: -1
    if (drag?.released == true) LaunchedEffect(drag) {
        drag.settle()
        if (active === drag) active = null
    } else if (drag?.scrolling == true) LaunchedEffect(drag) {
        listState.scroll(MutatePriority.UserInput) {
            var last = withFrameNanos { it }
            while (drag.scrolling) {
                val now = withFrameNanos { it }
                if (active !== drag || drag.released) break
                val seconds = ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                scrollBy(drag.speed * seconds)
                last = now
            }
        }
    }

    @Composable
    fun Item(i: Int, modifier: Modifier) {
        val layer = project.layers[i]
        LayerItem(layer, bitmaps.getOrNull(i), masks(layer), patches(layer), levels, aspect, project.width, project.height,
            i == selected, checker, modifier, { onToggleVisible(i) })
    }

    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(listState, project.layers.size) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val info = listState.layoutInfo
            val y = info.viewportSize.height - press.position.y
            val item = info.visibleItemsInfo.firstOrNull { y > it.offset && y <= it.offset + it.size } ?: return@awaitEachGesture
            val gesture = LayerDrag(listState, item, press.position.y)
            active = gesture
            try {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == press.id } ?: return@awaitEachGesture
                    change.consume()
                    if (!change.pressed) break
                    gesture.fingerY = change.position.y
                }
                gesture.release()
            } finally {
                if (!gesture.released) active = null
            }
            if (gesture.from != gesture.target) move(gesture.from, gesture.target)
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, reverseLayout = true, overscrollEffect = null) {
            items(project.layers.size) { slot ->
                if (slot == target) Spacer(Modifier.height(LAYER_H)) else {
                    // Keep the gap in the visible slots even when the original row has been recycled.
                    val i = if (drag == null) slot else movedIndex(slot, target, drag.from)
                    val index = if (drag?.released == true) slot else i
                    Item(index, Modifier.graphicsLayer { translationY = drag?.offset(slot, i) ?: 0f }.plainClickable { onSelect(index) })
                }
            }
        }
        if (drag != null) Item(if (drag.released) target else drag.from, Modifier.graphicsLayer { translationY = drag.top })
    }
    Bar(arrangement = Arrangement.Center) {
        MenuBtn(AppIcons.Layers, menuOpen, onMenu)
        IconBtn(AppIcons.Add, onClick = onAdd)
    }
}

@Composable
private fun LayerItem(layer: Layer, bitmap: ImageBitmap?, mask: LayerMask?, patch: Tiles?, levels: Levels, aspect: Float, canvasW: Int, canvasH: Int, selected: Boolean, checker: Brush, modifier: Modifier, onToggleVisible: () -> Unit) {
    Box(
        modifier.fillMaxWidth().height(LAYER_H)
            .then(if (selected) Modifier.background(Color.White) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.padding(start = THUMB_INSET_START).sizeIn(maxWidth = THUMB, maxHeight = THUMB).aspectRatio(aspect)
                .drawWithContent { drawContent()
                    drawRoundRect(Grey, cornerRadius = CornerRadius(STROKE_RADIUS.toPx()), style = Stroke(STROKE.toPx())) }
        ) {
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(STROKE_RADIUS)).drawBehind {
                // By the long side: the box's rounding moves the canvas edges under half a px
                val s = maxOf(size.width, size.height) / maxOf(canvasW, canvasH)
                drawChecker(checker, canvasW * s, canvasH * s)
                val copies = bitmap?.let { levels[it.asAndroidBitmap()] }
                drawPlaced(bitmap, layer.fileW, layer.fileH, layer.inPlace, s, canvasW, canvasH, copies, orient = layer.orient, mask = mask, patch = patch)
            })
        }
        Box(
            Modifier.align(Alignment.CenterStart).padding(start = VIS_BTN_START).size(VIS_BTN_W, VIS_BTN_H)
                .plainClickable(onToggleVisible)
                .drawBehind {
                    val w = STROKE.toPx()
                    val r = STROKE_RADIUS.toPx()
                    drawRoundRect(if (layer.visible) Color.White else SideBarBg, cornerRadius = CornerRadius(r))
                    drawRoundRect(Grey, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(r - w / 2), Stroke(w))
                }
        )
    }
}
