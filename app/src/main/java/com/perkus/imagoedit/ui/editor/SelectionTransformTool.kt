package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.core.graphics.withTranslation
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.ContentBox
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.MAX_FEATHER
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.blurredEdge
import com.perkus.imagoedit.data.grownBounds
import com.perkus.imagoedit.data.grownEdge
import com.perkus.imagoedit.data.grownOutline
import com.perkus.imagoedit.data.smoothedOutline
import com.perkus.imagoedit.data.toCanvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

internal val SELECTION_GROW_RANGE = -512..1000
private const val PREVIEW_PIXELS = 1 shl 20 // предпросмотр считается в копии не больше стольких px
private val tintPaint = Paint().apply { color = 0x80FF0000.toInt(); isAntiAlias = false }
private val cutPaint = Paint().apply { isAntiAlias = false; isFilterBitmap = true; xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }

/** Before the frame, selection px: grown by [grow], smoothed by [smooth], edge blurred by [blur]; 0 — not */
data class SelectionEdgeSettings(val grow: Int = 0, val blur: Int = 0, val smooth: Int = 0)

/** Persisted: the frame's toggles and the last ✓'s edge — the next open starts from it */
@Stable
class SelectionTransformOptions(settings: AppSettings) {
    val frame = FrameOptions(settings, "transform")
    private val grow = IntOption(settings, "transform.grow", SELECTION_GROW_RANGE, 0)
    private val blur = IntOption(settings, "transform.blur", 0..MAX_FEATHER, 0)
    private val smooth = IntOption(settings, "transform.smooth", 0..MAX_FEATHER, 0)
    var edge: SelectionEdgeSettings
        get() = SelectionEdgeSettings(grow.value, blur.value, smooth.value)
        set(e) {
            grow.value = e.grow
            blur.value = e.blur
            smooth.value = e.smooth
        }
}

/** The selection after adjusting its edge, before the frame: outline and a soft edge's coverage with its canvas rect */
private class Edged(val outline: Path, val edge: Pair<Bitmap, Rect>?)

/** The canvas tinted outside what [cut] draws */
private fun DrawScope.drawOutside(offset: Offset, scale: Float, cw: Int, ch: Int, cut: android.graphics.Canvas.(Paint) -> Unit) {
    drawContext.canvas.nativeCanvas.withTranslation(offset.x, offset.y) {
        scale(scale, scale)
        drawRect(0f, 0f, cw.toFloat(), ch.toFloat(), tintPaint)
        cut(cutPaint)
    }
}

/** The selection [sel] changed by its [edge] and placed by the frame from its grown bounds ([sourceBounds]). A step: the frame and the edge */
@Stable
class SelectionTransformState(cw: Int, ch: Int, private val sel: Selection, private val options: SelectionTransformOptions) :
    RotatableFrameState<Pair<ContentTransform, SelectionEdgeSettings>>(cw, ch, sel.region.bounds.let { ContentTransform.initial(ContentBox(), it.left, it.top, it.width(), it.height()) }),
    SelectionPreview, BackgroundPreview {
    private val bounds = sel.region.bounds
    private val initialTransform = transform
    var edge by mutableStateOf(SelectionEdgeSettings())
        private set
    private val own = Edged(sel.outline, sel.feather?.let { it.alpha to it.bounds })
    private var shape by mutableStateOf(own)

    val changed get() = transform != initialTransform || edge != SelectionEdgeSettings()

    // [sourceBounds] for the growth it was found for: a drawn shape's takes a path op
    private var boundsGrowth = 0
    private var grownBounds = bounds

    // After boundsGrowth/grownBounds: applyEdge reads sourceBounds. The saved edge is the start, not a step
    init {
        restoreFrameOptions(options.frame)
        applyEdge(options.edge)
    }

    /** Where the selection grown by its growth lies */
    val sourceBounds: Rect
        get() {
            val g = edge.grow
            if (g != boundsGrowth) {
                grownBounds = sel.grownBounds(g)
                boundsGrowth = g
            }
            return grownBounds
        }

    override var step: Pair<ContentTransform, SelectionEdgeSettings>
        get() = transform to edge
        set(v) {
            transform = v.first
            edge = v.second
        }

    /** Each value within its limits: one step */
    fun setEdgeSettings(e: SelectionEdgeSettings) = edit { applyEdge(e) }

    /** A slider's drag: one step on finish */
    fun slideEdge(e: SelectionEdgeSettings) = hold { applyEdge(e) }

    /** A new growth moves the frame onto the grown bounds: the selection grows where it is */
    private fun applyEdge(e: SelectionEdgeSettings) {
        val old = sourceBounds
        edge = SelectionEdgeSettings(e.grow.coerceIn(SELECTION_GROW_RANGE), e.blur.coerceIn(0, MAX_FEATHER), e.smooth.coerceIn(0, MAX_FEATHER))
        sourceBounds.let { if (it != old) transform = transform.framing(old, it) }
    }

    fun saveFrame() = saveFrameOptions(options.frame)

    fun saveEdge() { options.edge = edge }

    /** While running: the shape for the latest edge on a copy ≤ PREVIEW_PIXELS; regrown only for a new growth, resmoothed only for a new growth or smoothing */
    override suspend fun preview() {
        var at = SelectionEdgeSettings()
        var grown = sel.outline
        var smoothed = grown
        snapshotFlow { edge }.conflate().collect { e ->
            shape = if (e == SelectionEdgeSettings()) own else withContext(Dispatchers.Default) {
                if (e.grow != at.grow) grown = if (e.grow == 0) sel.outline else sel.grownOutline(e.grow, PREVIEW_PIXELS)
                if (e.grow != at.grow || e.smooth != at.smooth) smoothed = if (e.smooth == 0) grown else grown.smoothedOutline(e.smooth, PREVIEW_PIXELS) ?: grown
                at = e
                Edged(smoothed, when {
                    e.blur > 0 -> smoothed.blurredEdge(e.blur, PREVIEW_PIXELS)
                    e.smooth > 0 -> null // smoothing makes the edge hard
                    else -> sel.grownEdge(grown, e.grow, PREVIEW_PIXELS)
                })
            }
        }
    }

    // The placed shape (outline, soft edge px → canvas px), rebuilt in the draw phase only when the frame, growth or shape changes
    private val placing = Matrix()
    private val edgePlacing = Matrix()
    private val placed = Path()
    private var builtT: ContentTransform? = null
    private var builtGrow = 0
    private var builtShape: Edged? = null

    private fun build(): Edged {
        val sh = shape
        val f = transform
        val g = edge.grow
        if (f !== builtT || g != builtGrow || sh !== builtShape) {
            val r = sourceBounds
            placing.set(f.matrix(r.width(), r.height(), 0))
            placing.preTranslate(-r.left.toFloat(), -r.top.toFloat())
            sh.outline.transform(placing, placed)
            sh.edge?.let { [b, at] -> edgePlacing.set(b.toCanvas(at)); edgePlacing.postConcat(placing) }
            builtT = f
            builtGrow = g
            builtShape = sh
        }
        return sh
    }

    override fun outline(s: Selection): Path {
        build()
        return placed
    }

    override fun DrawScope.drawPreview(s: Selection, offset: Offset, scale: Float, cw: Int, ch: Int) = drawOutside(offset, scale, cw, ch) { p ->
        val e = build().edge
        if (e == null) drawPath(placed, p) else drawBitmap(e.first, edgePlacing, p)
    }
}
