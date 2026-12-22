package com.perkus.imagoedit.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.consumeTaps
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.SmallShape

const val PANEL_ANIM_DURATION_MS = 300 // шеврон, ряды, уход и выезд панелей
val PANEL_ANIM = tween<Float>(PANEL_ANIM_DURATION_MS)
internal val PANEL_RESIZE = tween<IntSize>(PANEL_ANIM_DURATION_MS)
private val PANEL_EXPAND = expandVertically(PANEL_RESIZE) + fadeIn(PANEL_ANIM)
private val PANEL_SHRINK = shrinkVertically(PANEL_RESIZE) + fadeOut(PANEL_ANIM)

/** Slides by its own height and fades */
val PANEL_IN = slideInVertically(tween(PANEL_ANIM_DURATION_MS)) { it } + fadeIn(PANEL_ANIM)
val PANEL_OUT = slideOutVertically(tween(PANEL_ANIM_DURATION_MS)) { it } + fadeOut(PANEL_ANIM)

internal val PANEL_BUTTON_SIZE = 32.dp
internal val PANEL_BUTTON_GAP = 16.dp
internal val PANEL_PADDING = 8.dp
internal val PANEL_SLIDER_WIDTH = 300.dp

internal fun panelRowWidth(buttons: Int) = PANEL_BUTTON_SIZE * buttons + PANEL_BUTTON_GAP * (buttons - 1)

@Composable
internal fun BoxScope.SlidingToolPanel(hidden: Boolean = false, content: @Composable () -> Unit) {
    val shown = remember { MutableTransitionState(false).apply { targetState = !hidden } }
    LaunchedEffect(hidden) { shown.targetState = !hidden }
    AnimatedVisibility(shown, Modifier.align(Alignment.BottomCenter), PANEL_IN, PANEL_OUT) { content() }
}

@Composable
internal fun PanelChevron(expanded: Boolean, onClick: () -> Unit) {
    val angle = animateFloatAsState(if (expanded) 180f else 0f, PANEL_ANIM, label = "chevron")
    ToolBtn(AppIcons.ChevronUp, rotation = { angle.value }, onClick = onClick)
}

@Composable
internal fun BottomToolPanel(
    modifier: Modifier = Modifier,
    expanded: Boolean = true,
    onExpand: (() -> Unit)? = null,
    primaryRow: @Composable RowScope.() -> Unit,
    secondaryRow: (@Composable RowScope.() -> Unit)? = null,
    expandedRow: (@Composable RowScope.() -> Unit)? = null,
    chevronTop: Boolean = secondaryRow == null,
    fieldsGap: Dp = 8.dp,
    fields: (@Composable RowScope.() -> Unit)? = null
) {
    val chevron = @Composable {
        if (onExpand != null) PanelChevron(expanded, onExpand)
    }
    Column(
        modifier.toolPanel().clip(SmallShape).background(BarBg).padding(horizontal = PANEL_PADDING).consumeTaps(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PanelRow {
            if (chevronTop) chevron()
            primaryRow()
        }
        if (secondaryRow != null) PanelRow {
            if (!chevronTop) chevron()
            secondaryRow()
        }
        if (fields != null) AnimatedVisibility(
            visible = expanded,
            enter = PANEL_EXPAND,
            exit = PANEL_SHRINK
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (expandedRow != null) PanelRow(content = expandedRow)
                PanelRow(gap = fieldsGap, content = fields)
            }
        }
    }
}

@Composable
private fun PanelRow(gap: Dp = PANEL_BUTTON_GAP, content: @Composable RowScope.() -> Unit) =
    Row(Modifier.height(BAR_H), Arrangement.spacedBy(gap), Alignment.CenterVertically, content = content)
