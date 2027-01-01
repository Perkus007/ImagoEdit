package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace.Rgb
import android.graphics.Rect
import android.graphics.fonts.FontStyle
import android.text.Layout
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import com.perkus.imagoedit.data.AppFont
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.DEFAULT_FONT
import com.perkus.imagoedit.data.EnumOption
import com.perkus.imagoedit.data.FloatOption
import com.perkus.imagoedit.data.Fonts
import com.perkus.imagoedit.data.Ink
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.MAX_SIDE
import com.perkus.imagoedit.data.SAFE_PIXELS
import com.perkus.imagoedit.data.TEXT_REF
import com.perkus.imagoedit.data.TextLayout
import com.perkus.imagoedit.data.bitmap
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val DEFAULT_SIZE = 100f // px холста
private const val FAVORITES_SEP = '/' // в именах файлов его не бывает

/** name is persisted. Start/End follow the paragraph's direction */
enum class TextAlignment(val layout: Layout.Alignment) {
    Start(Layout.Alignment.ALIGN_NORMAL),
    Center(Layout.Alignment.ALIGN_CENTER),
    End(Layout.Alignment.ALIGN_OPPOSITE)
}

/** Persisted: TextState takes them on opening, save gives them back */
@Stable
class TextOptions(private val settings: AppSettings) {
    val color = ColorOptions(settings, "text.color")
    val picker = FontPickerState(settings)
    val align = EnumOption(settings, "text.align", TextAlignment.entries)
    val size = FloatOption(settings, "text.size", 1f..MAX_FRAME_SIZE, DEFAULT_SIZE)
    val angle = FloatOption(settings, "text.angle", -180f..180f, 0f)
    val opacity = IntOption(settings, "text.opacity", 0..MAX_OPACITY, MAX_OPACITY)
    val weight = IntOption(settings, "text.weight", FontStyle.FONT_WEIGHT_MIN..FontStyle.FONT_WEIGHT_MAX, FontStyle.FONT_WEIGHT_NORMAL)
    val slant = IntOption(settings, "text.slant", -30..30, 0)
    val spacing = IntOption(settings, "text.spacing", -30..100, 0) // % кегля
    val lineSpacing = IntOption(settings, "text.lineSpacing", -50..100, 0)
    val snapOff = BoolOption(settings, "text.snapOff", false)
    var font = settings.string("text.font") ?: DEFAULT_FONT // AppFont.key
        set(v) { field = v; settings.setString("text.font", v) }
    var text = settings.string("text.text").orEmpty()
        set(v) { field = v; settings.setString("text.text", v) }
    var favorites by mutableStateOf(settings.string("text.favorites")?.split(FAVORITES_SEP)?.filter { it.isNotEmpty() }.orEmpty()) // AppFont.key
        private set

    fun toggleFavorite(key: String) {
        favorites = if (key in favorites) favorites - key else favorites + key
        settings.setString("text.favorites", favorites.joinToString(FAVORITES_SEP.toString()))
    }
}

/** [weight] is kept as set, each font clamps it (AppFont.at) */
data class TextContent(val text: String, val font: AppFont, val weight: Int, val align: TextAlignment, val spacing: Int, val lineSpacing: Int, val slant: Int) {
    val typeface get() = font.at(weight)

    /** A new one per call: a TextLayout is one thread's. Blank → [placeholder]'s */
    fun layout(placeholder: String = "") = TextLayout(text.ifBlank { placeholder }, typeface, align.layout, spacing / 100f, lineSpacing / 100f, slant)
}

private fun TextOptions.last(fonts: Fonts) = TextContent(text, fonts.find(font), weight.value, align.value, spacing.value, lineSpacing.value, slant.value)

private fun initialTextFrame(cw: Int, ch: Int, l: TextLayout, o: TextOptions): ContentTransform {
    val k = o.size.value / TEXT_REF
    return ContentTransform(cw / 2f, ch / 2f, l.w * k, l.h * k, o.angle.value)
}

/** Live text placed by the frame. Local undo includes the frame, opacity and content. */
@Stable
class TextState(val targetId: Long, layerId: Long, val space: Rgb, cw: Int, ch: Int, val options: TextOptions, val fonts: Fonts, private val placeholder: String, private val blocked: () -> Boolean) :
    LayerPlacementState<TextContent>(layerId, cw, ch, initialTextFrame(cw, ch, options.last(fonts).layout(placeholder), options),
        options.opacity.value, options.last(fonts)) {
    var settingsOpen by mutableStateOf(false)
    private val layout by derivedStateOf { content.layout(placeholder) }

    override val empty by derivedStateOf { content.text.isBlank() }

    private val opened = options.size.value / TEXT_REF // the frame's scale at opening

    private val widthFactor get() = grid.shape.bounds.width() / grid.original.width()
    private val heightFactor get() = grid.shape.bounds.height() / grid.original.height()
    override val originalSize get() = Size(layout.w * opened * widthFactor, layout.h * opened * heightFactor)

    /** Canvas px */
    val size get() = TEXT_REF * transform.h / layout.h / heightFactor

    private val color get() = options.color.ink(space)

    init { snapOff = options.snapOff.value }

    private data class Source(val content: TextContent, val color: Ink, val width: Int, val height: Int) {
        fun render(): Bitmap {
            val l = content.layout()
            val bitmap = color.space.bitmap(width, height)
            Canvas(bitmap).run {
                scale(width.toFloat() / l.w, height.toFloat() / l.h)
                l.draw(this, color)
            }
            return bitmap
        }
    }

    private val source by derivedStateOf(structuralEqualityPolicy()) {
        if (empty || (!deforming && !grid.changed)) null else {
            val frame = if (moving) before?.transform ?: transform else transform
            val w = frame.w / widthFactor
            val h = frame.h / heightFactor
            val k = minOf(1f, MAX_SIDE / maxOf(w, h), sqrt(SAFE_PIXELS / (w * h)))
            Source(content, color, (w * k).roundToInt().coerceAtLeast(1), (h * k).roundToInt().coerceAtLeast(1))
        }
    }

    override val raster by derivedStateOf { source?.let { DeformationPreview(cw, ch, it::render) } }
    override var readyRaster by mutableStateOf<DeformationPreview?>(null)
        private set

    override suspend fun preview() {
        snapshotFlow { raster }.collectLatest { next ->
            if (next == null) readyRaster = null else next.preview { readyRaster = next }
        }
    }

    internal fun render(): () -> Pair<Bitmap, Rect>? {
        bake()?.let { return it }
        val text = content
        val frame = transform
        val ink = color
        return { text.layout().render(frame, ink, cw, ch) }
    }

    override fun hit(p: Offset, scale: Float, d: Density) = if (blocked()) DRAG_NONE else super.hit(p, scale, d)

    fun setText(text: String) = edit { refit(content.copy(text = text)) }

    fun setFont(font: AppFont) = edit { refit(content.copy(font = font)) }

    val weight get() = content.font.weights?.let { content.weight.coerceIn(it) } ?: content.weight

    fun slide(c: TextContent) = hold {
        val initial = before
        if (initial != null && c == initial.content) step = initial else refit(c)
    }

    /** Keeps the frame's center, angle and stretch */
    private fun refit(c: TextContent) {
        val old = layout
        content = c
        transform = transform.copy(w = transform.w * layout.w / old.w, h = transform.h * layout.h / old.h)
    }

    fun save() {
        options.text = content.text
        options.font = content.font.key
        options.weight.value = content.weight
        options.slant.value = content.slant
        options.align.value = content.align
        options.spacing.value = content.spacing
        options.lineSpacing.value = content.lineSpacing
        options.size.value = size
        options.angle.value = transform.angle
        options.opacity.value = opacity
        options.snapOff.value = snapOff
    }

    /** As TextLayout.render bakes it; opacity applies to the text as a whole */
    override fun DrawScope.drawPlain(s: Float): Boolean {
        val l = layout
        val frame = transform
        clipRect(0f, 0f, cw * s, ch * s) {
            // ContentTransform.matrix's chain
            withTransform({
                translate(frame.cx * s, frame.cy * s)
                rotate(frame.angle, Offset.Zero)
                scale(frame.w * s / l.w * (if (frame.flipH) -1f else 1f), frame.h * s / l.h * (if (frame.flipV) -1f else 1f), Offset.Zero)
                translate(-l.w / 2f, -l.h / 2f)
            }) {
                val c = drawContext.canvas.nativeCanvas
                val a = (alpha * 255).roundToInt()
                if (a < 255) c.saveLayerAlpha(0f, 0f, l.w.toFloat(), l.h.toFloat(), a)
                l.draw(c, color)
                if (a < 255) c.restore()
            }
        }
        return true
    }
}
