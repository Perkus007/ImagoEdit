package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.data.ChannelLevels
import com.perkus.imagoedit.data.ChannelLevels.Companion.MAX
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.GradientTrack
import com.perkus.imagoedit.ui.common.SLIDER_THUMB_SIZE
import com.perkus.imagoedit.ui.common.SliderThumb
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SmallShape
import kotlin.math.abs
import kotlin.math.roundToInt

private val colors = listOf(Color.White, Color.Red, Color.Green, Color.Blue)
private val inputTrack = SolidColor(BtnGray)
private val outputTracks = colors.map { Brush.horizontalGradient(listOf(Color.Black, it)) }

@Composable
internal fun LevelsPanel(s: CorrectionState, modifier: Modifier) {
    val channel = s.channel
    BottomToolPanel(modifier, primaryRow = {
        Row(Modifier.weight(1f), Arrangement.spacedBy(PANEL_PADDING)) {
            colors.forEachIndexed { i, color ->
                Box(Modifier.size(PANEL_BUTTON_SIZE).plainClickable { s.channel = i }.padding(2.dp).clip(SmallShape)
                    .then(if (channel == i) Modifier.border(3.dp, Color.White, SmallShape) else Modifier).drawBehind {
                        if (i != 0) drawRect(color) else {
                            val stripe = Size(size.width, size.height / 3)
                            repeat(3) { drawRect(colors[it + 1], Offset(0f, it * stripe.height), stripe) }
                        }
                    })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(PANEL_BUTTON_SIZE)) {
            ToolBtn(AppIcons.RotateCcwFour) { s.levels.fill(ChannelLevels.neutral) }
            ToolBtn(AppIcons.RotateOne) { s.levels[channel] = ChannelLevels.neutral }
        }
    }, secondaryRow = {
        LevelsSlider(s, channel, input = true)
    }, fields = {
        LevelsSlider(s, channel, input = false)
    })
}

private fun ChannelLevels.position(input: Boolean, index: Int): Float = when (index) {
    0 -> (if (input) black else low).toFloat()
    1 -> (if (input) white else high).toFloat()
    else -> white - (white - black) * (mid.toFloat() / MAX)
}

@Composable
private fun LevelsSlider(s: CorrectionState, channel: Int, input: Boolean) {
    val count = if (input) 3 else 2
    Box(Modifier.width(512.dp).fillMaxHeight().pointerInput(s, channel, input) {
        val diameter = SLIDER_THUMB_SIZE.roundToPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val width = size.width - diameter
            if (width < diameter * (count - 1)) return@awaitEachGesture
            fun fractionUp(part: Int, total: Int) = (part * MAX + total - 1) / total
            val gap = fractionUp(diameter, width)
            val start = s.levels[channel]
            fun distance(i: Int) = down.position.x - diameter / 2f - start.position(input, i) * width / MAX
            val index = (0 until count).minBy { abs(distance(it)) }
            val span = start.white - start.black
            val limit = when {
                !input -> minOf(gap, start.high - start.low)
                index == 2 -> minOf(MAX / 2, fractionUp(gap, span))
                else -> minOf(span, fractionUp(gap, minOf(start.mid, MAX - start.mid).coerceAtLeast(1)))
            }
            val dx = distance(index)
            val onThumb = abs(dx) <= diameter / 2f
            val grab = if (onThumb) dx else 0f
            fun move(x: Float) {
                val v = s.levels[channel]
                val position = ((x - grab - diameter / 2f) / width).coerceIn(0f, 1f) * MAX
                val step = position.roundToInt()
                s.levels[channel] = when {
                    !input && index == 0 -> v.copy(low = minOf(step, v.high - limit))
                    !input -> v.copy(high = maxOf(step, v.low + limit))
                    index == 0 -> v.copy(black = minOf(step, v.white - limit))
                    index == 1 -> v.copy(white = maxOf(step, v.black + limit))
                    else -> v.copy(mid = ((v.white - position) * MAX / span).roundToInt().coerceIn(limit, MAX - limit))
                }
            }
            if (!onThumb) move(down.position.x)
            drag(down.id) { move(it.position.x); it.consume() }
        }
    }, contentAlignment = Alignment.Center) {
        val track = Modifier.padding(horizontal = SLIDER_THUMB_SIZE / 2)
        Box(track) { GradientTrack(if (input) inputTrack else outputTracks[channel]) }
        if (input) Spacer(Modifier.matchParentSize().then(track).drawBehind {
            val levels = s.levels[channel]
            val start = size.width * levels.black / MAX
            val end = size.width * levels.white / MAX
            drawRect(ScreenBg, size = Size(start, size.height))
            drawRect(ScreenBg, Offset(end, 0f), Size(size.width - end, size.height))
        })
        repeat(count) { index ->
            SliderThumb(Modifier.align { size, space, _ ->
                val x = s.levels[channel].position(input, index) * (space.width - size.width) / MAX
                IntOffset(x.roundToInt(), (space.height - size.height) / 2)
            })
        }
    }
}
