package com.perkus.imagoedit.ui.editor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.EnumOption
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.AppSwitch
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.MenuItem
import com.perkus.imagoedit.ui.common.SIDEBAR_W
import com.perkus.imagoedit.ui.common.SliderRow
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.common.rememberBounds
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.SmallShape
import com.perkus.imagoedit.ui.theme.TranslucentGray
import kotlin.math.floor
import kotlin.math.roundToInt

private const val UNFOLD_MS = 150 // короче анимаций панелей: палец уже ведёт по списку
private val TIP_SHAPE = RoundedCornerShape(4.dp)
internal val TOOL_BUTTON_TOP_PADDING = Modifier.padding(top = 8.dp)
private val SECTION_GAP = 8.dp
private val MORE_ICON = 16.dp // стрелка «есть ниже» в углу панели: меньше поля сбоку круглых кнопок, не заслоняет их

/** name is persisted */
enum class Tool(val icon: ImageVector, val title: Int) {
    Selection(AppIcons.RectangleDashed, R.string.tool_selection), Drawing(AppIcons.Brush, R.string.tool_drawing), Stamp(AppIcons.Stamp, R.string.tool_stamp),
    Eraser(AppIcons.Eraser, R.string.tool_eraser), Blur(AppIcons.Droplet, R.string.tool_blur)
}

interface ToolStyle {
    val icon: ImageVector
    val title: Int
}

/** A drag from the active tool unfolds the others at once; release over one selects it, only the finger's height counts. A tap toggles the list */
@Composable
fun ToolSidebar(options: EditorToolOptions, picture: PipetteSource, select: SelectTool, popup: ToolPopup?, onPopup: (OpenPopup) -> Unit, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth()) {
    val haptic = LocalHapticFeedback.current
    val tool = options.tool
    val current = tool.value
    val others = remember(current) { Tool.entries - current }
    var picking by remember { mutableStateOf(false) }
    var hover by remember { mutableIntStateOf(-1) } // index in others, -1 = none
    // Read in the draw phase
    val unfold = animateFloatAsState(if (picking) 1f else 0f, if (picking) tween(UNFOLD_MS) else snap(), label = "tools")

    // plainClickable outside pointerInput: the drag consumes its moves first, so a drag doesn't toggle the list
    ToolCell(current, true, Modifier.plainClickable { hover = -1; picking = !picking }.pointerInput(tool, others) {
        detectVerticalDragGestures(
            onDragStart = { hover = -1; picking = true },
            onDragEnd = { picking = false; others.getOrNull(hover)?.let { tool.value = it } },
            onDragCancel = { picking = false }
        ) { change, _ ->
            // others[i] spans (i + 1)·height .. (i + 2)·height; above the list floor gives ≤ -1
            val i = (floor(change.position.y / size.height).toInt() - 1).takeIf { it in others.indices } ?: -1
            if (i != hover) { hover = i; if (i >= 0) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick) }
        }
    })
    if (picking) Column(Modifier.graphicsLayer { scaleY = unfold.value; transformOrigin = TransformOrigin(0.5f, 0f) }) {
        others.forEachIndexed { i, t -> ToolCell(t, i == hover, Modifier.plainClickable { picking = false; tool.value = t }, tip = i == hover) }
    } else Box(Modifier.weight(1f).fillMaxWidth()) {
        val scroll = rememberScrollState()
        Column(
            // padding inside the scroll: at its end the last section stays SECTION_GAP above Undo/Redo
            Modifier.fillMaxWidth().verticalScroll(scroll, overscrollEffect = null).padding(bottom = SECTION_GAP), Arrangement.spacedBy(SECTION_GAP),
            Alignment.CenterHorizontally
        ) { // each child a section
            when (current) {
                Tool.Selection -> SelectionPanel(options.selection, select, popup, onPopup)
                Tool.Drawing -> {
                    BrushBtn(options.drawing, popup, onPopup, drawing = true)
                    ColorBtn(options.color, ColorOpacity(options.drawing[BrushParam.Opacity]), picture, onPopup, TOOL_BUTTON_TOP_PADDING)
                    EdgesCell(options.drawing, popup, onPopup)
                }
                Tool.Stamp -> StampPanel(options.stamp, popup, onPopup)
                Tool.Eraser -> {
                    BrushBtn(options.eraser, popup, onPopup)
                    EdgesCell(options.eraser, popup, onPopup)
                }
                Tool.Blur -> BrushBtn(options.blur, popup, onPopup)
            }
        }
        // More below: drawn while the panel scrolls down, read in the draw phase
        Icon(AppIcons.Backspace, null, Modifier.align(Alignment.BottomEnd).size(MORE_ICON).rotate(-90f).drawWithContent { if (scroll.canScrollForward) drawContent() })
    }
}

@Composable
private fun ToolCell(tool: Tool, active: Boolean, modifier: Modifier = Modifier, tip: Boolean = false) =
    Box(modifier.fillMaxWidth().heightIn(min = BAR_H).then(if (active) Modifier.background(Color.White) else Modifier), Alignment.Center) {
        val color = if (active) Color.Black else LocalContentColor.current
        Column(Modifier.padding(top = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(tool.icon, null, Modifier.size(24.dp), color)
            PanelLabel(stringResource(tool.title), color)
        }
        // The tip starts past the side bar's edge; measured unbounded: not squeezed to the cell
        if (tip) Text(
            stringResource(tool.title),
            Modifier.align(Alignment.CenterStart).offset(x = SIDEBAR_W + PANEL_GAP).wrapContentWidth(Alignment.Start, unbounded = true).background(Color.White, TIP_SHAPE).padding(4.dp),
            color = Color.Black, fontSize = 14.sp, maxLines = 1
        )
    }

/** softWrap off + Ellipsis forces a single line: multi-line needs softWrap on */
@Composable
fun PanelLabel(text: String, color: Color = Color.Unspecified, maxLines: Int = 1) = Text(text, Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), color, fontSize = 12.sp, lineHeight = 12.sp, textAlign = TextAlign.Center, maxLines = maxLines, softWrap = maxLines > 1, overflow = TextOverflow.Ellipsis)

@Composable
fun <E> StyleBtn(o: EnumOption<E>, open: ToolPopup?, onOpen: (OpenPopup) -> Unit) where E : Enum<E>, E : ToolStyle {
    val bounds = rememberBounds()
    val active = open == ToolPopup.Styles
    CompositionLocalProvider(LocalContentColor provides if (active) Color.Black else Color.White) {
        Row(
            Modifier.fillMaxWidth().padding(start = 2.dp, top = 8.dp, end = 2.dp, bottom = 2.dp).trackBounds(bounds).clip(SmallShape).background(if (active) Color.White else Color.Transparent).border(1.dp, TranslucentGray, SmallShape).plainClickable {
                onOpen(OpenPopup(ToolPopup.Styles, bounds.rect) { o.entries.forEach { s -> MenuItem(s, s == o.value) { o.value = s } } })
            }.padding(vertical = 6.dp),
            Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), Alignment.CenterVertically
        ) {
            Icon(o.value.icon, null, Modifier.size(24.dp))
            Text(stringResource(R.string.select_style), fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
fun MenuItem(s: ToolStyle, selected: Boolean = false, enabled: Boolean = true, indication: Indication? = LocalIndication.current, onClick: () -> Unit) =
    MenuItem(stringResource(s.title), selected, enabled, indication, onClick) { Icon(s.icon, null, Modifier.size(24.dp), it) }

@Composable
fun PopupBtn(kind: ToolPopup, icon: ImageVector, open: ToolPopup?, onOpen: (OpenPopup) -> Unit, content: @Composable () -> Unit) =
    RoundBtn(icon, open == kind, TOOL_BUTTON_TOP_PADDING) { onOpen(OpenPopup(kind, it, content = content)) }

/** [set] — a new value, [o]'s by default; a quick double tap on the label sets o's default */
@Composable
fun ParamRow(label: String, o: IntOption, suffix: String = "", set: (Int) -> Unit = { o.value = it }) =
    SliderRow(o.value, o.range, suffix, label, onReset = { set(o.default) }, onChange = set) { set(it.roundToInt()) }

@Composable
fun SwitchCell(o: BoolOption, label: String) = Column(
    Modifier.fillMaxWidth().padding(top = 8.dp).toggleable(o.value, interactionSource = null, indication = null, role = Role.Switch) { o.value = it },
    horizontalAlignment = Alignment.CenterHorizontally
) {
    AppSwitch(o.value)
    PanelLabel(label, maxLines = 2)
}
