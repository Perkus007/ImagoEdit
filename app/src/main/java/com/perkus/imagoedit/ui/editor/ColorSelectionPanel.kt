package com.perkus.imagoedit.ui.editor

import android.graphics.BitmapShader
import android.graphics.ColorSpace.Rgb
import android.graphics.Matrix
import android.graphics.Shader
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.Ink
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.bitmap
import com.perkus.imagoedit.data.json
import com.perkus.imagoedit.data.readRgb
import com.perkus.imagoedit.data.srgb
import com.perkus.imagoedit.data.toOpacity
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.AppSlider
import com.perkus.imagoedit.ui.common.LocalFrame
import com.perkus.imagoedit.ui.common.NumField
import com.perkus.imagoedit.ui.common.consumeTaps
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.common.rememberBounds
import com.perkus.imagoedit.ui.common.rememberCheckerBrush
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SmallShape
import com.perkus.imagoedit.ui.theme.TranslucentGray
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private const val COLS = 12
private const val ROWS = 3
private const val SAVED = COLS - 2 // строку начинает кнопка сохранения в 2 ячейки
private const val LOUPE_ZOOM = 4f
private val CELL = 32.dp // и высота строки ползунка
private val GAP = 8.dp
private val WIDE = CELL * 2 + GAP // 2 ячейки
private val PANEL_W = GAP + CELL * COLS + GAP * (COLS - 1) + GAP + CELL + GAP // одинакова в обоих режимах
private val PANEL_H = GAP + CELL * ROWS + GAP * (ROWS - 1) + GAP
private val FIELD_W = 48.dp // вмещает «360°»
private val LOUPE_R = 64.dp
private val LOUPE_LIFT = 20.dp
private val CROSS = 16.dp
private val CROSS_GAP = 4.dp // выбираемый пиксель не закрыт
private val LINE = Modifier.height(CELL).wrapContentHeight()

/** Palette rows 2–3: rainbow, grays, placeholders */
private val PRESETS = listOf(
    0xFFFF0000, 0xFFFF7F00, 0xFFFFFF00, 0xFF00FF00, 0xFF00BFFF, 0xFF0000FF, 0xFF8B00FF, 0xFFFFFFFF, 0xFFC0C0C0, 0xFF6B6B6B, 0xFF2A2A2A, 0xFF000000,
    0xFF005F73, 0xFFFF6F61, 0xFF1B365D, 0xFF009B77, 0xFF800020, 0xFFA78BFA, 0xFFE2725B, 0xFF3EB489, 0xFFE5A93B, 0xFFB76E79, 0xFF00E1FF, 0xFFFFE4C4
).map { Ink(it.toInt(), srgb) }.chunked(COLS)

/** The picture under the pipette; points in the host Box's coordinates */
interface PipetteSource {
    fun DrawScope.drawAround(focus: Offset, zoom: Float)
    fun pickColor(p: Offset, space: Rgb, picked: (Ink, Offset) -> Unit)

    /** Canvas px */
    fun canvasAt(p: Offset): Offset
}

private fun Ink.display(): Brush = if (space.isSrgb) SolidColor(Color(bytes)) else ShaderBrush(shader)

internal data class Hsv(val hue: Float, val sat: Float, val bright: Float, val space: Rgb) {
    val ink = Ink(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat / 100f, bright / 100f)), space)

    fun withColor(color: Ink): Hsv {
        val v = FloatArray(3)
        android.graphics.Color.colorToHSV(color.bytes, v)
        return Hsv(if (v[1] == 0f) hue else v[0], if (v[2] == 0f) sat else v[1] * 100f, v[2] * 100f, color.space)
    }
}

@Stable
class ColorOptions(private val settings: AppSettings, private val key: String, default: Int = android.graphics.Color.RED) {
    var target by mutableStateOf(srgb)
    internal var original by mutableStateOf(loadColor(default))
        private set
    private val converted by derivedStateOf { original.ink.inSpace(target) }
    internal val hsv by derivedStateOf {
        if (target == original.space) original else original.withColor(ink(target))
    }
    var saved by mutableStateOf(loadSaved())
        private set
    var picked by mutableStateOf<Offset?>(null)

    fun ink(space: Rgb) = if (space == target) converted else original.ink.inSpace(space)

    internal fun edit(v: Hsv) {
        original = v
        settings.setString("$key.hsv", JSONArray().put(v.hue.toDouble()).put(v.sat.toDouble()).put(v.bright.toDouble()).put(v.space.json()).toString())
    }

    private fun loadColor(default: Int): Hsv {
        settings.string("$key.hsv")?.let { text ->
            val a = JSONArray(text)
            return Hsv(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getJSONObject(3).readRgb())
        }
        val v = Hsv(0f, 0f, 0f, srgb).withColor(Ink(default, srgb))
        return Hsv(settings.float("$key.hue", v.hue).coerceIn(0f, 360f), settings.float("$key.sat", v.sat).coerceIn(0f, 100f),
            settings.float("$key.bright", v.bright).coerceIn(0f, 100f), srgb)
    }

    fun choose(color: Ink) = edit(hsv.withColor(color))

    internal val brush by derivedStateOf { converted.display() }
    internal val contrastColor by derivedStateOf { Color(converted.inSpace(srgb).bytes) }

    fun save() {
        saved = listOf(original.ink) + saved.dropLast(1)
        settings.setString("$key.saved", JSONArray(saved.map { JSONObject().put("bytes", it.bytes).put("rgb", it.space.json()) }).toString())
    }

    private fun loadSaved(): List<Ink> {
        val text = settings.string("$key.saved").orEmpty()
        if (text.startsWith("[")) {
            val a = JSONArray(text)
            return List(SAVED) { i -> a.getJSONObject(i).let { Ink(it.getInt("bytes"), it.getJSONObject("rgb").readRgb()) } }
        }
        val legacy = text.split(',')
        return List(SAVED) { Ink(legacy.getOrNull(it)?.toIntOrNull() ?: android.graphics.Color.WHITE, srgb) }
    }
}

/** The tool's own opacity, % (0..MAX_OPACITY), shown by the panel: [slide] while dragging, then [finish] — one change */
class ColorOpacity(val value: () -> Int, val finish: () -> Unit = {}, val slide: (Int) -> Unit) {
    constructor(o: IntOption) : this({ o.value }, slide = { o.value = it })
}

/** Slides up to the host Box's bottom on opening, down on closing (ToolPopover). [opacity] null — no opacity slider */
fun colorPopup(o: ColorOptions, opacity: ColorOpacity?, source: PipetteSource, anchor: Rect) =
    slidingPopup(ToolPopup.Color, anchor) { ColorSelectionPanel(o, opacity, source, it) }

/** The mode resets to the palette, the third slider to brightness on each opening. Pipette: press its button and slide onto the picture — the loupe follows, release picks the color */
@Composable
private fun ColorSelectionPanel(o: ColorOptions, opacity: ColorOpacity?, source: PipetteSource, shown: MutableTransitionState<Boolean>) {
    var sliders by remember { mutableStateOf(false) }
    val showOpacity = remember { mutableStateOf(false) } // in place of brightness
    var picking by remember { mutableStateOf(false) }
    val at = remember { mutableStateOf(Offset.Zero) } // read only in layout and draw
    val bounds = rememberBounds()
    val density = LocalDensity.current
    val frame = LocalFrame.current
    val host = Offset(frame.getLeft(density, LocalLayoutDirection.current).toFloat(), frame.getTop(density).toFloat())
    AnimatedVisibility(shown, Modifier.fillMaxSize().wrapContentSize(Alignment.BottomCenter), PANEL_IN, PANEL_OUT) {
        // Hidden, not removed while picking: leaving composition would cancel the gesture
        Row(Modifier.alpha(if (picking) 0f else 1f).size(PANEL_W, PANEL_H).clip(SmallShape).background(BarBg).consumeTaps().padding(GAP), Arrangement.spacedBy(GAP)) {
            Box(Modifier.weight(1f)) { if (sliders) Sliders(o, opacity, showOpacity) else Palette(o, opacity) }
            Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
                // Not clickable: its tap detector would consume the down first
                Box(Modifier.size(CELL).trackBounds(bounds).pointerInput(o, source, host) {
                    awaitEachGesture {
                        val down = awaitFirstDown().also { it.consume() }
                        val origin = bounds.rect.topLeft - host
                        at.value = origin + down.position
                        picking = true
                        try {
                            if (drag(down.id) { at.value = origin + it.position; it.consume() }) {
                                source.pickColor(at.value, o.target) { color, point -> o.choose(color); o.picked = point }
                            }
                        } finally { picking = false }
                    }
                }, Alignment.Center) { Icon(AppIcons.Pipette, null, Modifier.size(24.dp), Color.White) }
                ModeBtn(AppIcons.Slider, sliders) { sliders = true }
                ModeBtn(AppIcons.Grip, !sliders) { sliders = false }
            }
        }
    }
    if (picking) Loupe(at, source)
}

@Composable
private fun ModeBtn(icon: ImageVector, on: Boolean, onClick: () -> Unit) =
    ToggleBtn(icon, on, Modifier.size(CELL), null, onClick = onClick)

internal val ColorOpacity?.alpha get() = (this?.value?.invoke() ?: MAX_OPACITY) / MAX_OPACITY.toFloat()

private fun Modifier.colorFill(brush: Brush, alpha: Float = 1f) =
    background(brush, SmallShape, alpha).border(1.dp, TranslucentGray, SmallShape)

@Composable
private fun Modifier.colorFill(o: ColorOptions, opacity: ColorOpacity?) =
    background(rememberCheckerBrush(), SmallShape).colorFill(o.brush, opacity.alpha)

@Composable
private fun Palette(o: ColorOptions, opacity: ColorOpacity?) = Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
    Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
        val c = o.contrastColor.copy(alpha = opacity.alpha)
        val tint = if (c.compositeOver(Color.White).luminance() > 0.5f) Color.Black else Color.White
        Row(Modifier.size(WIDE, CELL).colorFill(o, opacity).plainClickable(o::save).padding(horizontal = GAP), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Icon(AppIcons.SavePlus, null, Modifier.size(24.dp), tint)
            Icon(AppIcons.Back, null, Modifier.size(24.dp).rotate(180f), tint)
        }
        o.saved.forEach { Swatch(o, it) }
    }
    PRESETS.forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(GAP)) { row.forEach { Swatch(o, it) } } }
}

@Composable
private fun Swatch(o: ColorOptions, ink: Ink) {
    val brush = remember(ink, o.target) { ink.inSpace(o.target).display() }
    Box(Modifier.size(CELL).colorFill(brush).plainClickable { o.choose(ink) })
}

/** [set] while dragging or typed, then [finish] */
private class ColorLine(val value: Int, val max: Int, val suffix: String, val gradient: Brush, val under: Brush? = null, val finish: () -> Unit = {}, val set: (Float) -> Unit)

@Composable
private fun Label(text: Int, color: Color = Color.White) = Text(stringResource(text), LINE, color, fontSize = 14.sp, maxLines = 1)

private fun Rgb.gradient(vararg stops: Int): Brush {
    if (isSrgb) return Brush.horizontalGradient(stops.map { Color(it) })
    val width = 255 * stops.lastIndex + 1
    val pixels = ByteBuffer.allocate(width * 4)
    val shifts = intArrayOf(16, 8, 0, 24)
    for (x in 0 until width) {
        val i = (x / 255).coerceAtMost(stops.lastIndex - 1)
        val t = x - i * 255
        for (shift in shifts) {
            val a = stops[i] ushr shift and 255
            val b = stops[i + 1] ushr shift and 255
            pixels.put(((a * (255 - t) + b * t + 127) / 255).toByte())
        }
    }
    val strip = bitmap(width, 1)
    pixels.rewind()
    strip.copyPixelsFromBuffer(pixels)
    return object : ShaderBrush() {
        override fun createShader(size: Size) = BitmapShader(strip, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(size.width / width, 1f) })
        }
    }
}

/** Columns: the sliders start at one x whatever the label lengths. [showOpacity] — the third row is the tool's opacity in place of brightness; no [opacity] — no switch */
@Composable
private fun Sliders(o: ColorOptions, opacity: ColorOpacity?, showOpacity: MutableState<Boolean>) = Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
    var a by showOpacity
    val hsv = o.hsv
    val space = hsv.space
    Column(Modifier.fillMaxHeight(), Arrangement.SpaceBetween) {
        Box(Modifier.size(WIDE, CELL).colorFill(o, opacity))
        if (opacity != null) Row(Modifier.size(WIDE, CELL).background(Color.White, SmallShape).plainClickable { a = !a }.padding(horizontal = GAP), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Icon(if (a) AppIcons.Sun else AppIcons.Opacity, null, Modifier.size(24.dp), Color.Black)
            Icon(AppIcons.ArrowRightLeft, null, Modifier.size(24.dp), Color.Black)
        }
    }
    val pure = hsv.copy(sat = 100f, bright = 100f).ink.bytes
    val hues = remember(space) { space.gradient(*IntArray(7) { Hsv(60f * it % 360f, 100f, 100f, space).ink.bytes }) }
    val saturation = remember(space, pure) { space.gradient(android.graphics.Color.WHITE, pure) }
    val op = opacity?.takeIf { a }
    val lines = listOf(
        ColorLine(hsv.hue.roundToInt(), 360, "°", hues) { o.edit(o.hsv.copy(hue = it.coerceIn(0f, 360f))) },
        ColorLine(hsv.sat.roundToInt(), 100, "%", saturation) { o.edit(o.hsv.copy(sat = it.coerceIn(0f, 100f))) },
        if (op != null) {
            val fade = remember(hsv.ink) {
                val c = hsv.ink.bytes
                space.gradient(if (space.isSrgb) c and 0xFFFFFF else 0, c)
            }
            ColorLine(op.value(), MAX_OPACITY, "%", fade, rememberCheckerBrush(), op.finish) { op.slide(it.toOpacity()) }
        } else {
            val brightness = remember(space, pure) { space.gradient(android.graphics.Color.BLACK, pure) }
            ColorLine(hsv.bright.roundToInt(), 100, "%", brightness) { o.edit(o.hsv.copy(bright = it.coerceIn(0f, 100f))) }
        }
    )
    Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
        Label(R.string.color_hue)
        Label(R.string.color_saturation)
        // Both measured: the sliders don't shift on the swap
        Box {
            Label(R.string.color_brightness, if (a) Color.Transparent else Color.White)
            Label(R.string.opacity, if (a) Color.White else Color.Transparent)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
        lines.forEach { l -> NumField(l.value.toString(), LINE.width(FIELD_W).background(ScreenBg, SmallShape), PaddingValues(vertical = 4.dp), l.suffix, Color.White, 14.sp) { l.set(it); l.finish() } }
    }
    Column(Modifier.weight(1f), Arrangement.spacedBy(GAP)) {
        lines.forEach { l -> AppSlider(l.value, { l.set(it.toFloat()) }, 0..l.max, Modifier.fillMaxWidth().height(CELL), onFinished = l.finish, gradient = l.gradient, under = l.under) }
    }
}

/** [LOUPE_LIFT] above the finger; the crosshair marks the picked pixel */
@Composable
private fun Loupe(at: State<Offset>, source: PipetteSource) = Box(
    Modifier
        .offset { (at.value - Offset(LOUPE_R.toPx(), (LOUPE_LIFT + LOUPE_R * 2).toPx())).round() }
        .size(LOUPE_R * 2)
        .clip(CircleShape)
        .background(ScreenBg)
        .drawBehind {
            val f = at.value
            translate(center.x - f.x, center.y - f.y) { with(source) { drawAround(f, LOUPE_ZOOM) } }
            val inner = CROSS_GAP.toPx()
            val outer = CROSS.toPx()
            fun cross(c: Color, width: Float) = repeat(4) { rotate(90f * it) { drawLine(c, center + Offset(inner, 0f), center + Offset(outer, 0f), width, StrokeCap.Round) } }
            cross(Color.Black, 3.5.dp.toPx()) // dark outline: visible on any color
            cross(Color.White, 1.5.dp.toPx())
        }
        .border(1.dp, TranslucentGray, CircleShape)
)
