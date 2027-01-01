package com.perkus.imagoedit.ui.editor

import android.graphics.BlendMode
import android.graphics.ColorSpace.Rgb
import android.graphics.Path
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.HistoricalChange
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import com.perkus.imagoedit.data.Blend
import com.perkus.imagoedit.data.Ink
import com.perkus.imagoedit.data.LayerOverlay
import com.perkus.imagoedit.data.LayerStack
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.bitmap
import com.perkus.imagoedit.data.fileH
import com.perkus.imagoedit.data.fileW
import com.perkus.imagoedit.data.hasImage
import com.perkus.imagoedit.data.saveClipLayer
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.SIDEBAR_W
import com.perkus.imagoedit.ui.common.drawChecker
import com.perkus.imagoedit.ui.common.rememberCheckerBrush
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.SmallShape
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.nio.ByteBuffer
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

private const val PCT = 100f // 1.0 = 100%
private const val MIN_SCALE = 1f / PCT // zoomPct 0 = плашка скрыта
class Viewport {
    private var fit = 1f
    private var area = Rect.Zero
    var scale by mutableFloatStateOf(1f) // screen px per canvas px
        private set
    var offset by mutableStateOf(Offset.Zero) // canvas top-left on screen
        private set
    var zoomPct by mutableIntStateOf(0) // > 0 only while zooming: badge shown

    /** [area] — between the bars; the canvas keeps [margin] from its edges */
    fun fitInto(area: Rect, margin: Float, canvasW: Int, canvasH: Int) {
        this.area = area.deflate(margin)
        refit(canvasW, canvasH)
    }

    /** Into the last area: also for a new canvas size */
    fun refit(canvasW: Int, canvasH: Int) {
        fit = minOf(area.width / canvasW, area.height / canvasH).coerceAtLeast(MIN_SCALE)
        scale = fit
        offset = Offset(centered(area.left, area.width, canvasW * fit), centered(area.top, area.height, canvasH * fit))
    }

    /** Start of [len] centered in [room] from [from], both ends ≥ ¼ px off screen px centers: an edge on a center is a tie the screen and an offscreen layer
    (a stroke's, drawMasked) may break apart — a 1 px line */
    private fun centered(from: Float, room: Float, len: Float): Float {
        val f = len - floor(len)
        val a = if (f <= 0.5f) -f / 2 else (1 - f) / 2
        return (from + (room - len) / 2 - a).roundToInt() + a
    }

    fun pinch(zoom: Float, centroid: Offset, pan: Offset) {
        val s = (scale * zoom).coerceIn(maxOf(fit / 4, MIN_SCALE), maxOf(fit, 32f))
        offset = centroid - (centroid - offset) * (s / scale) + pan
        scale = s
        zoomPct = (s * PCT).roundToInt()
    }
}

/** Shown layers around the hot one */
enum class Part { Below, Hot, Above }

/** What CanvasView shows; hoisted for the pipette. [size], [layers], [checker] hold the latest composition's values: the color panel may keep its instance */
@Stable
class CanvasPicture(private val size: State<IntSize>, private val layers: State<List<Drawn>>, private val levels: Levels, private val preview: LayerPreview,
    private val checker: State<Brush>, private val strokes: BrushTool, val vp: Viewport) : PipetteSource {
    private val isolated = Paint()
    private val fillPaint = android.graphics.Paint()
    private val software = CanvasDrawScope()
    private var screen: LayerStack? = null
    private var loupe: LayerStack? = null

    private fun profiled(tool: EditorTool?): Boolean {
        val shown = layers.value
        return shown.needsRgbStack || (tool is RasterPreview || tool is FillStrokeState || tool is LayerPlacementState<*>) && shown.singleOrNull()?.space?.isSrgb == false
    }
    val canvasW get() = size.value.width
    val canvasH get() = size.value.height

    fun DrawScope.drawBoard(offset: Offset, scale: Float) = translate(offset.x, offset.y) { drawChecker(checker.value, canvasW * scale, canvasH * scale) }

    /** Not shown → all are below it */
    fun range(part: Part, hot: Long?, tool: EditorTool?): IntRange {
        val shown = layers.value
        if (profiled(tool)) return if (part == Part.Hot) shown.indices else IntRange.EMPTY
        val h = hot?.let { id -> shown.indexOfFirst { it.layer.id == id }.takeIf { it >= 0 } } ?: shown.size
        return when (part) {
            Part.Below -> 0 until h
            Part.Hot -> h until minOf(h + 1, shown.size)
            Part.Above -> h + 1 until shown.size
        }
    }

    /** Draws the layer stack with any placement, mask or Fill/Stroke preview. */
    fun DrawScope.drawLayers(offset: Offset, scale: Float, range: IntRange, tool: EditorTool? = null, canvasPreview: Boolean = false) {
        val shown = layers.value
        val placement = tool as? LayerPlacementState<*>
        val overlay = tool as? LayerOverlay
        if (range.isEmpty()) return
        val display = drawContext.canvas
        val clip = if (profiled(tool)) display.nativeCanvas.clipBounds else null
        val stack = if (clip == null) {
            if (canvasPreview) screen = null else loupe = null
            null
        } else {
            if (clip.isEmpty) return
            val cached = if (canvasPreview) screen else loupe
            val stack = cached?.takeIf { it.width == clip.width() && it.height == clip.height() } ?: LayerStack(clip.width(), clip.height())
            if (canvasPreview) screen = stack else loupe = stack
            stack.reset(shown.mapTo(mutableSetOf()) { it.space })
            stack
        }
        val origin = if (clip == null) offset else offset - Offset(clip.left.toFloat(), clip.top.toFloat())
        for (i in range) {
            val d = shown[i]
            val l = d.layer
            val placed = placement?.takeIf { l.id == it.layerId }
            val fill = (tool as? FillStrokeState)?.takeIf { l.id == it.layer }
            val opacity = placed?.alpha ?: preview.alpha(l.id, l.opacity)
            val blend = preview.blend(l.id, l.blend).mode
            val live = strokes.takeIf { it.has(l.id) } ?: overlay?.takeIf { l.id == it.layer }
            if (!l.hasImage && placed == null && fill == null && live == null) continue

            fun DrawScope.paint(mode: BlendMode, separate: Boolean) = translate(origin.x, origin.y) {
                if (separate) {
                    with(checkNotNull(fill)) { drawPreview(offset, scale, vp.zoomPct > 0) }
                    return@translate
                }
                if (placed?.run { drawContent(scale, mode, vp.zoomPct > 0) } == true) return@translate
                val whole = fill?.takeUnless { it.onNewLayer }
                val c = drawContext.canvas.nativeCanvas
                if (whole != null) c.saveClipLayer(fillPaint.apply {
                    alpha = (opacity * 255).roundToInt()
                    blendMode = mode
                })
                val copies = d.img?.let { levels[it.asAndroidBitmap()] }
                drawPlaced(d.img, l.fileW, l.fileH, placed?.transform ?: l.inPlace, scale, canvasW, canvasH, copies,
                    if (whole == null) opacity else 1f, l.orient, d.mask, d.patch, live, l, canvasPreview,
                    if (whole == null) mode else BlendMode.SRC_OVER)
                if (whole != null) {
                    with(whole) { drawPreview(offset, scale, vp.zoomPct > 0) }
                    c.restore()
                }
            }
            fun draw(mode: BlendMode, separate: Boolean) {
                if (stack == null) return paint(mode, separate)
                stack.draw(d.space, mode) { canvas, actual ->
                    software.draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(canvas), size) { paint(actual, separate) }
                }
            }
            draw(blend, false)
            if (fill?.onNewLayer == true) draw(BlendMode.SRC_OVER, true)
        }
        if (clip != null) stack?.show(display.nativeCanvas, clip.left.toFloat(), clip.top.toFloat())
    }

    /** A blend mode among [range]: such a layer must see the layers below it, not the checker */
    fun blends(range: IntRange = layers.value.indices) = range.any { i -> layers.value[i].layer.let { preview.blend(it.id, it.blend) } != Blend.NORMAL }

    override fun DrawScope.drawAround(focus: Offset, zoom: Float) {
        val o = focus + (vp.offset - focus) * zoom
        val s = vp.scale * zoom
        drawBoard(o, s)
        // Own layer (loupe-sized: bounds meet its clip) as on the canvas: blend modes see only the layers
        drawContext.canvas.withSaveLayer(Rect(o, Size(canvasW * s, canvasH * s)), isolated) { drawLayers(o, s, layers.value.indices) }
    }

    override fun canvasAt(p: Offset) = (p - vp.offset) / vp.scale

    override fun pickColor(p: Offset, space: Rgb, picked: (Ink, Offset) -> Unit) {
        val c = canvasAt(p)
        if (c.x < 0f || c.y < 0f || c.x >= canvasW || c.y >= canvasH) return
        sample(c, space)?.let { picked(it, c) }
    }

    private fun sample(c: Offset, space: Rgb): Ink? {
        val x = floor(c.x).toInt()
        val y = floor(c.y).toInt()
        val pixel = space.bitmap(1, 1)
        try {
            val stack = LayerStack(1, 1, pixel)
            for (d in layers.value) {
                val l = d.layer
                if (!l.hasImage || x !in l.x until l.x + l.w || y !in l.y until l.y + l.h) continue
                val shown = l.copy(opacity = preview.opacity(l.id, l.opacity), blend = preview.blend(l.id, l.blend))
                stack.add(shown, d.img?.asAndroidBitmap(), d.mask, d.patch, x, y)
            }
            stack.finish()
            val rgba = ByteArray(4)
            pixel.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
            val a = rgba[3].toInt() and 255
            if (a == 0) return null
            return Ink.from(FloatArray(3) { (rgba[it].toInt() and 255) / a.toFloat() }, space)
        } finally { pixel.recycle() }
    }
}

@Composable
fun rememberCanvasPicture(vp: Viewport, canvasW: Int, canvasH: Int, layers: List<Drawn>, levels: Levels, preview: LayerPreview, strokes: BrushTool): CanvasPicture {
    val size = rememberUpdatedState(IntSize(canvasW, canvasH))
    val shown = rememberUpdatedState(layers)
    val checker = rememberUpdatedState(rememberCheckerBrush(8.dp))
    return remember { CanvasPicture(size, shown, levels, preview, checker, strokes, vp) }
}

/** A frame tool showing the selection it will make: the outside tinted, its outline replacing the existing outline */
interface SelectionPreview {
    /** In its own offscreen layer */
    fun DrawScope.drawPreview(s: Selection, offset: Offset, scale: Float, cw: Int, ch: Int)

    /** Canvas px; null — [s]'s own */
    fun outline(s: Selection): Path?
}

@Composable
fun CanvasView(
    picture: CanvasPicture, activeTool: EditorTool?, select: SelectTool?, brush: BrushTool?, selection: Selection?, activeLayerId: Long,
    onTap: (() -> Unit)?, cursor: CanvasCursor?, modifier: Modifier = Modifier
) {
    val tool = activeTool as? CanvasTool<*>
    val gestureTool = tool.takeIf { onTap == null }
    val bars = activeTool == null
    val density = LocalDensity.current
    val margin = with(density) { 24.dp.toPx() }
    // Bars overlay the canvas: fit is for the area between them
    val sideW = with(density) { SIDEBAR_W.toPx() }
    val topH = with(density) { BAR_H.toPx() }
    val vp = picture.vp
    val cw = picture.canvasW
    val ch = picture.canvasH
    // A new canvas size is fit before the frame is drawn
    DisposableEffect(cw, ch) {
        vp.refit(cw, ch)
        onDispose {}
    }
    val committed = rememberUpdatedState(selection)
    val hideOnZoom = tool is SelectionTransformState || tool is TextState || tool is TransitionState || tool is CropState
    fun outlinedSelection() = committed.value?.takeUnless { hideOnZoom && vp.zoomPct > 0 }
    val ants = remember { mutableIntStateOf(0) }
    // Marches only while an outline is shown
    LaunchedEffect(select, vp, hideOnZoom) {
        snapshotFlow { outlinedSelection() != null || select?.shape != null || select?.trace != null || select?.poly != null }
            .collectLatest { on -> if (on) while (true) { delay(ANTS_STEP_MS.milliseconds); ants.intValue++ } }
    }
    val placement = tool as? LayerPlacementState<*>
    val preview = tool as? SelectionPreview
    val hot = placement?.layerId ?: activeLayerId.takeIf { preview == null }
    val grabIcon = rememberVectorPainter(AppIcons.HandGrab)
    val clickIcon = rememberVectorPainter(AppIcons.MousePointerClick)

    fun CanvasCursor.aim(p: Offset, view: Size) = spots(p, view, bars, brush?.takeUnless { it.picks }?.radius(density.density) ?: 0f, density)

    Box(
        modifier
            .onSizeChanged { s -> vp.fitInto(Rect(sideW, topH, s.width - sideW, s.height.toFloat()), margin, picture.canvasW, picture.canvasH) }
            .pointerInput(activeTool, select, brush, onTap, cursor) {
                val slop = viewConfiguration.touchSlop
                val hit = CURSOR_HIT.toPx()
                var lastTap = 0L // a lone tap's release, uptime ms; 0 — none to pair with
                fun press(p: Offset) = Press(p, vp, gestureTool, select, brush, committed.value, this, slop)

                /** A pinch discards [t]; one that didn't move is a tap, the second of a quick pair — the tool's double tap */
                fun release(t: Press, pinched: Boolean, downAt: Long, upAt: Long) {
                    if (!pinched) t.finish()
                    val paired = downAt - lastTap <= viewConfiguration.doubleTapTimeoutMillis
                    lastTap = 0L
                    if (!pinched && !t.moving) if (paired && gestureTool != null) gestureTool.doubleTap() else { onTap?.invoke(); lastTap = upAt }
                }

                fun pinch(e: PointerEvent) {
                    vp.pinch(e.calculateZoom(), e.calculateCentroid(), e.calculatePan())
                    e.changes.forEach { it.consume() }
                }

                /** Till all fingers lift */
                suspend fun AwaitPointerEventScope.zoom() {
                    vp.zoomPct = (vp.scale * PCT).roundToInt()
                    try {
                        do {
                            val e = awaitPointerEvent()
                            if (e.changes.count { it.pressed } >= 2) pinch(e) else vp.zoomPct = 0
                        } while (e.changes.any { it.pressed })
                    } finally { vp.zoomPct = 0 }
                }

                /** The finger [down] holds the cursor's handle once past touchSlop (a second finger before that zooms); then a second finger on the click button presses
                at the cursor till either lifts, elsewhere — zooms */
                suspend fun AwaitPointerEventScope.steer(c: CanvasCursor, down: PointerInputChange) {
                    val view = size.toSize()
                    val place = { p: Offset -> c.aim(p, view).spot }
                    var t: Press? = null
                    var by = down.id // the press's finger
                    var downAt = 0L
                    var shown = false
                    try {
                        while (true) {
                            val e = awaitPointerEvent()
                            val hand = e.changes.firstOrNull { it.id == down.id }?.takeIf { it.pressed } ?: break
                            if (!shown) {
                                if (e.changes.any { it.changedToDownIgnoreConsumed() }) return zoom()
                                if ((hand.position - down.position).getDistance() <= slop) continue
                                shown = true
                            }
                            c.at = hand.position
                            val p = t
                            if (p != null) {
                                val f = e.changes.firstOrNull { it.id == by }
                                if (f != null && f.pressed) p.move(hand.position, hand.historical, place)
                                else { release(p, false, downAt, f?.uptimeMillis ?: hand.uptimeMillis); p.end(); t = null }
                            } else e.changes.firstOrNull { it.changedToDownIgnoreConsumed() }?.let { f ->
                                if ((f.position - c.aim(hand.position, view).click).getDistance() > hit) {
                                    c.at = Offset.Unspecified
                                    return zoom()
                                }
                                t = press(place(hand.position))
                                by = f.id
                                downAt = f.uptimeMillis
                            }
                            e.changes.forEach { it.consume() }
                        }
                        t?.let { release(it, false, downAt, currentEvent.changes[0].uptimeMillis) } // the handle let go first: the press ends with it
                    } finally {
                        t?.end()
                        c.at = Offset.Unspecified
                    }
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (cursor != null) {
                        steer(cursor, down)
                        return@awaitEachGesture
                    }
                    val t = press(down.position)
                    var multi = false // after a second finger single-finger input is ignored
                    try {
                        do {
                            val e = awaitPointerEvent()
                            if (e.changes.count { it.pressed } >= 2) {
                                if (!multi) t.cancel() // the discarded gesture vanishes as the pinch starts
                                multi = true
                                pinch(e)
                            } else {
                                vp.zoomPct = 0
                                val c = e.changes.firstOrNull { it.id == down.id }
                                if (!multi && c != null && c.pressed && t.move(c.position, c.historical)) c.consume()
                            }
                        } while (e.changes.any { it.pressed })
                        release(t, multi, down.uptimeMillis, currentEvent.changes[0].uptimeMillis)
                    } finally { vp.zoomPct = 0; t.end() } // also on cancellation; the tool's history step once per gesture
                }
            }
            .clipToBounds()
            // Read only in the draw phase: gestures don't recompose
            .drawBehind { with(picture) { drawBoard(vp.offset, vp.scale) } }
    ) {
        // With a blend mode all groups go into one offscreen: it sees only the layers below, not the checker
        Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = if (picture.blends()) CompositingStrategy.Offscreen else CompositingStrategy.Auto }) {
            // Each group its own layer: a stroke, move or opacity preview redraws the hot layer alone, the others stay Offscreen textures (not while zooming, nor empty,
            // nor the layers above with a blend mode: their own texture would hide the layers below)
            for (part in Part.entries) Spacer(Modifier.fillMaxSize()
                .graphicsLayer {
                    if (part != Part.Hot) compositingStrategy = if (vp.zoomPct == 0 && picture.range(part, hot, activeTool).let { !it.isEmpty() && (part == Part.Below || !picture.blends(it)) })
                        CompositingStrategy.Offscreen else CompositingStrategy.Auto
                }
                .drawBehind { with(picture) { drawLayers(vp.offset, vp.scale, range(part, hot, activeTool), activeTool, canvasPreview = true) } })
        }
        // Offscreen: the cut-out stays in it
        if (preview != null) Spacer(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawBehind {
            committed.value?.let { with(preview) { drawPreview(it, vp.offset, vp.scale, cw, ch) } }
        })
        // Own layer: a march step or a drag re-records only the overlays
        Spacer(Modifier.fillMaxSize().graphicsLayer {}.drawBehind {
            val s = vp.scale
            val phase = ants.intValue
            val shift = select?.shift?.toOffset() ?: Offset.Zero
            outlinedSelection()?.takeUnless { select?.replacing == true || brush?.replacing == true }?.let {
                drawAnts(preview?.outline(it) ?: it.outline, vp.offset + shift * s, s, phase)
            }
            gestureTool?.run {
                translate(vp.offset.x, vp.offset.y) {
                    drawOverlay(s, vp.zoomPct > 0)
                    drawGuides(s, cw, ch)
                }
            }
            select?.shape?.let { drawAnts(it.outline, vp.offset, s, phase) }
            select?.trace?.let { drawAnts(it, vp.offset, s, phase) }
            select?.poly?.let { drawAnts(it, vp.offset, s, phase) }
            // First vertex: a white ring with a dark rim
            select?.firstVertex?.let { v ->
                val c = vp.offset + v * s
                val ring = FIRST_R.toPx()
                drawCircle(Color.Black, ring, c, style = Stroke(3.dp.toPx()))
                drawCircle(Color.White, ring, c, style = Stroke(1.5.dp.toPx()))
            }
            val aimed = cursor?.takeIf { it.at.isSpecified }?.let { it.aim(it.at, size) }
            brush?.run { drawRing(vp.offset, s, cw, ch, cursor?.let { aimed?.spot ?: Offset.Unspecified }) }
            if (aimed != null) drawCursor(aimed, brush == null || brush.picks, grabIcon, clickIcon)
        })
        CanvasInfoBadge({ vp.zoomPct }, tool as? FrameState<*>, Modifier.align(Alignment.TopCenter).padding(top = BAR_H))
    }
}

/** One press on the canvas from [from], screen px — a finger's or the cursor's: [tool], [select] and [brush] begin their gestures (the Selection brush doesn't paint a touch
that moves the selection); moves past [slop] drag them */
private class Press(private val from: Offset, private val vp: Viewport, private val tool: CanvasTool<*>?, private val select: SelectTool?, brush: BrushTool?, sel: Selection?,
    d: Density, private val slop: Float) {
    private val painting: BrushTool?
    var moving = false // past touchSlop: a pinch start won't move things
        private set

    init {
        tool?.begin(from - vp.offset, vp.scale, d)
        select?.begin((from - vp.offset) / vp.scale, sel, with(d) { CLOSE_REACH.toPx() } / vp.scale)
        painting = brush?.takeUnless { select?.moves == true }
        painting?.begin(from, vp.offset, vp.scale, d.density)
    }

    /** To [p] placed by [at]; the brush gets [past] points before it too: a fast stroke keeps its curves. True — something is dragged */
    fun move(p: Offset, past: List<HistoricalChange>, at: (Offset) -> Offset = { it }): Boolean {
        val q = at(p)
        if (!moving && (q - from).getDistance() > slop) moving = true
        if (!moving || tool == null && select == null && painting == null) return false
        painting?.let { b -> for (h in past.indices) b.drag(at(past[h].position)); b.drag(q) }
        tool?.drag(q - vp.offset)
        select?.drag((q - vp.offset) / vp.scale)
        return true
    }

    fun cancel() { tool?.cancel(); select?.cancel(); painting?.cancel() }

    fun finish() { select?.finish(tap = !moving); painting?.finish() }

    /** Also on cancellation; the tool's history step once per gesture */
    fun end() { tool?.finish(); select?.cancel(); painting?.cancel() }
}

/** Read only here: a zoom step or frame drag recomposes only the badge */
@Composable
private fun CanvasInfoBadge(pct: () -> Int, frame: FrameState<*>?, modifier: Modifier) {
    val p = pct()
    val action = frame?.dragAction
    if (p > 0) CanvasBadge(modifier) { Text("$p%") }
    else if (frame != null && action != null) CanvasBadge(modifier) { FrameFields(frame, action) }
}

@Composable
private fun CanvasBadge(modifier: Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.background(BarBg.copy(alpha = 0.6f), SmallShape).padding(4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(color = Color.White, fontSize = 14.sp, lineHeight = 16.sp)) {
            content()
        }
    }
