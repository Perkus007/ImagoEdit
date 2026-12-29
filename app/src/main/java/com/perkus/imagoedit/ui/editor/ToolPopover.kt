package com.perkus.imagoedit.ui.editor

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.LocalFrame
import com.perkus.imagoedit.ui.common.OpenerGuard
import com.perkus.imagoedit.ui.common.Popover
import com.perkus.imagoedit.ui.common.SIDEBAR_W
import com.perkus.imagoedit.ui.common.anchored

val PANEL_GAP = 4.dp // между панелью и подсказкой, окном настроек или меню
private val MENU_ICON_CENTER = 28.dp // отступ Popover 8 + отступ MenuItem 8 + половина иконки 12

/** [inBar]: a top bar menu; [own]: the content places itself, no card */
enum class ToolPopup(val inBar: Boolean = false, val own: Boolean = false) {
    Styles, Corners, Tolerance, Brush, Color(own = true), Font(own = true), TextAlign(own = true), Opacity(own = true), Edit(true), Selection(true), Memory(true), MoreTools(true)
}

/** [shown] — the content slides in and out by it */
class OpenPopup(val kind: ToolPopup, val anchor: Rect, val shown: MutableTransitionState<Boolean>? = null, val content: @Composable () -> Unit)

/** [p] — the open popup or null; closes by a press outside or Back. Card width = its widest row. One with [OpenPopup.shown] stays composed until slid away */
@Composable
fun ToolPopover(p: OpenPopup?, onDismiss: () -> Unit) {
    var sliding by remember { mutableStateOf<OpenPopup?>(null) }
    LaunchedEffect(p) {
        if (p?.shown != null) sliding = p
        sliding?.shown?.targetState = sliding === p
    }
    sliding?.takeIf { it.shown?.run { currentState || !isIdle } == true }?.let { s ->
        key(s) { if (s === p) OpenerGuard(s.anchor, onDismiss); s.content() }
    }
    if (p != null && p.shown == null) {
        if (p.kind.own) { OpenerGuard(p.anchor, onDismiss); p.content() }
        else {
            val placed = Modifier.placedFor(p, LocalFrame.current)
            val card = if (p.kind == ToolPopup.MoreTools) placed.verticalScroll(rememberScrollState(), overscrollEffect = null) else placed
            Popover(p.anchor, onDismiss, card) { p.content() }
        }
    }
}

private fun Modifier.placedFor(p: OpenPopup, frame: WindowInsets) = then(if (p.kind.inBar) Modifier.padding(end = SIDEBAR_W + PANEL_GAP) else Modifier).anchored(p.anchor, frame) { a, w, h ->
    if (p.kind == ToolPopup.Memory) Offset(a.center.x - w / 2f, a.bottom)
    else if (p.kind.inBar) Offset(a.center.x - MENU_ICON_CENTER.toPx(), a.bottom)
    else Offset((SIDEBAR_W + PANEL_GAP).toPx(), maxOf(a.center.y - h / 2f, (BAR_H + PANEL_GAP).toPx()))
}
