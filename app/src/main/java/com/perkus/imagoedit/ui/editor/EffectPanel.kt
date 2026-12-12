package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.ANGLES
import com.perkus.imagoedit.data.FloatOption
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.PERCENT
import com.perkus.imagoedit.data.RADIANS_PER_DEGREE
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.Bounds
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.TranslucentGray
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal val effectTiles = listOf(Effect.GaussianBlur, Effect.MotionBlur, Effect.ReplaceColor, Effect.Shadow, Effect.Glow)

private const val TICK_STEP = 15 // °, риски круга
private const val KNOB_IN = 0.55f // кружок ручки, доля её радиуса
private val DIAL_R = 48.dp // круг с рисками
private val NEAR = 32.dp // от круга: дальше — шаг 10°
private val FAR = 96.dp // от круга: дальше — шаг 45°
private val DIAL_BG = Color(0xE61C1C1C)
private val MOTION_LABELS = listOf(R.string.angle, R.string.tool_blur)
private val SHADOW_LABELS = listOf(R.string.angle, R.string.tool_blur, R.string.offset, R.string.opacity)
private val GLOW_LABELS = listOf(R.string.tool_blur, R.string.intensity, R.string.opacity)

@Composable
internal fun EffectOverlay(s: EffectState, picture: PipetteSource, open: ToolPopup?, onPopup: (OpenPopup?) -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) {
    val dial = remember { AngleDial() }
    Box(Modifier.fillMaxSize().onGloballyPositioned { dial.origin = it.positionInWindow() }) {
        SlidingToolPanel(hidden = open == ToolPopup.Color) {
            val width = Modifier.width(IntrinsicSize.Max)
            when (s) {
                is ReplaceColorState -> ReplaceColorPanel(s.options, picture, onPopup, width, onConfirm)
                is FilterEffectState -> when (s.kind) {
                    Effect.GaussianBlur -> GaussianPanel(s.options, width, onConfirm)
                    Effect.MotionBlur -> MotionPanel(s.options, dial, width, onConfirm)
                    Effect.Shadow -> ShadowPanel(s.options, dial, picture, onPopup, width, onCancel, onConfirm)
                    Effect.Glow -> GlowPanel(s.options, picture, onPopup, width, onConfirm)
                }
            }
        }
        DialOverlay(dial)
    }
}

@Composable
private fun GaussianPanel(o: EffectOptions, modifier: Modifier, onConfirm: () -> Unit) = BottomToolPanel(modifier, primaryRow = {
    EffectSlider(R.string.tool_blur, listOf(R.string.tool_blur), o.blur)
    ConfirmBtn(onConfirm)
})

@Composable
private fun MotionPanel(o: EffectOptions, dial: AngleDial, modifier: Modifier, onConfirm: () -> Unit) = BottomToolPanel(modifier, primaryRow = {
    AngleRow(o.motionAngle, MOTION_LABELS, dial)
    Spacer(Modifier.weight(1f))
    ConfirmBtn(onConfirm)
}, secondaryRow = { EffectSlider(R.string.tool_blur, MOTION_LABELS, o.motion) })

/** Two pages, the arrows turn them. Row 1: angle and color | offset; ↑, ✓. Row 2: blur | opacity; ↓, Cancel */
@Composable
private fun ShadowPanel(o: EffectOptions, dial: AngleDial, picture: PipetteSource, onPopup: (OpenPopup?) -> Unit, modifier: Modifier, onCancel: () -> Unit,
    onConfirm: () -> Unit) {
    val page = remember { mutableIntStateOf(0) }
    BottomToolPanel(modifier, primaryRow = {
        PagedRow(page, up = true) {
            if (it == 0) {
                AngleRow(o.shadowAngle, SHADOW_LABELS, dial)
                ColorBtn(o.shadowColor, ColorOpacity(o.shadowOpacity), picture, onPopup, Modifier, PANEL_BUTTON_SIZE)
            } else EffectSlider(R.string.offset, SHADOW_LABELS, o.shadowOffset, "px")
        }
        ConfirmBtn(onConfirm)
    }, secondaryRow = {
        PagedRow(page, up = false) { if (it == 0) EffectSlider(R.string.tool_blur, SHADOW_LABELS, o.shadowBlur) else EffectSlider(R.string.opacity, SHADOW_LABELS, o.shadowOpacity) }
        CancelBtn(onCancel)
    })
}

@Composable
private fun GlowPanel(o: EffectOptions, picture: PipetteSource, onPopup: (OpenPopup?) -> Unit, modifier: Modifier, onConfirm: () -> Unit) =
    BottomToolPanel(modifier, primaryRow = {
        EffectSlider(R.string.tool_blur, GLOW_LABELS, o.glowBlur)
        ColorBtn(o.glowColor, null, picture, onPopup, Modifier, PANEL_BUTTON_SIZE)
    }, secondaryRow = {
        EffectSlider(R.string.intensity, GLOW_LABELS, o.glowIntensity)
        ToolBtn(if (o.glowInside.value) AppIcons.HalftoneDouble else AppIcons.HalftoneSingle) { o.glowInside.value = !o.glowInside.value }
    }, fieldsGap = 16.dp) {
        EffectSlider(R.string.opacity, GLOW_LABELS, o.glowOpacity)
        ConfirmBtn(onConfirm)
    }

@Composable
private fun RowScope.EffectSlider(label: Int, labels: List<Int>, o: IntOption, suffix: String = "%") =
    AlignedSlider(label, labels, o.value, o.range, suffix, resettable = false) { o.value = it }

@Composable
private fun RowScope.EffectSlider(label: Int, labels: List<Int>, o: FloatOption) =
    PanelSlider({ AlignedLabel(label, labels) }, o.value, PERCENT, Modifier.weight(1f), "%", onChange = { o.value = it.toFloat() }) {
        o.value = (it * 100).roundToInt() / 100f
    }

/** The knob's dial, shown while [held]: the angle being set */
@Stable
private class AngleDial {
    var held by mutableStateOf<Int?>(null)
    var origin = Offset.Zero // the overlay's top-left, window px
    val knob = Bounds()
    val field = Bounds()
}

/** Any whole angle as one of ANGLES; those kept */
private fun wrapped(a: Int) = if (a in ANGLES) a else Math.floorMod(a + 180, 360) - 180

/** "Angle" with its field — the angle being set while the knob is held — and the knob */
@Composable
private fun AngleRow(o: IntOption, labels: List<Int>, dial: AngleDial) {
    Row(Modifier.trackBounds(dial.field), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        AlignedLabel(R.string.angle, labels)
        PanelField((dial.held ?: o.value).toFloat(), {}, "°") { o.value = wrapped(it.roundToInt()) }
    }
    AngleKnob(o.value, dial) { o.value = it }
}

/** Its needle at [value]°. A press shows the dial; the finger's direction from the center sets the angle — near the ring by 1°, farther off by 10°, then by 45°;
released → [onSet] */
@Composable
private fun AngleKnob(value: Int, dial: AngleDial, onSet: (Int) -> Unit) {
    val now by rememberUpdatedState(value)
    val set by rememberUpdatedState(onSet)
    Box(Modifier.size(PANEL_BUTTON_SIZE).trackBounds(dial.knob).pointerInput(dial) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val c = Offset(size.width / 2f, size.height / 2f)
            val near = (DIAL_R + NEAR).toPx()
            val far = (DIAL_R + FAR).toPx()
            val from = now
            dial.held = from
            try {
                val released = drag(down.id) { p ->
                    p.consume()
                    val v = p.position - c
                    val d = v.getDistance()
                    // Over the knob the direction jumps: kept
                    if (d > c.x) {
                        val step = if (d < near) 1 else if (d < far) 10 else 45
                        dial.held = (atan2(v.y, v.x) / RADIANS_PER_DEGREE / step).roundToInt() * step
                    }
                }
                dial.held?.takeIf { released && it != from }?.let(set)
            } finally { dial.held = null }
        }
    }.drawBehind { knob(center, size.minDimension / 2, dial.held ?: value) })
}

/** A dark disc with a gray hub, the needle from the hub toward [deg]° */
private fun DrawScope.knob(c: Offset, r: Float, deg: Int) {
    drawCircle(TranslucentGray, r, c)
    drawCircle(ScreenBg, r - 1.dp.toPx(), c)
    drawCircle(BtnGray, r * KNOB_IN, c)
    val u = Offset(cos(deg * RADIANS_PER_DEGREE), sin(deg * RADIANS_PER_DEGREE))
    drawLine(Color.White, c + u * (r * KNOB_IN), c + u * (r - 3.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
}

/** While the knob is held: the ring of ticks about it with the knob in the middle; the angle field stays uncovered */
@Composable
private fun DialOverlay(dial: AngleDial) {
    val a = dial.held ?: return
    Spacer(Modifier.fillMaxSize().drawBehind {
        val c = dial.knob.rect.center - dial.origin
        val f = dial.field.rect.translate(-dial.origin)
        clipRect(f.left, f.top, f.right, f.bottom, ClipOp.Difference) {
            val r = DIAL_R.toPx()
            drawCircle(DIAL_BG, r, c)
            for (t in 0 until 360 step TICK_STEP) {
                val u = Offset(cos(t * RADIANS_PER_DEGREE), sin(t * RADIANS_PER_DEGREE))
                val from = if (t % 90 == 0) 0.55f else if (t % 45 == 0) 0.7f else 0.8f
                drawLine(Color.White, c + u * (r * from), c + u * (r * 0.92f), (if (t % 45 == 0) 2.dp else 1.dp).toPx(), StrokeCap.Round)
            }
            knob(c, PANEL_BUTTON_SIZE.toPx() / 2, a)
        }
    })
}
