package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace.Rgb
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation
import com.perkus.imagoedit.data.BLUR_EXACT
import com.perkus.imagoedit.data.Blurred
import com.perkus.imagoedit.data.Clone
import com.perkus.imagoedit.data.Dab
import com.perkus.imagoedit.data.DabTile
import com.perkus.imagoedit.data.EdgePx
import com.perkus.imagoedit.data.Edges
import com.perkus.imagoedit.data.Feather
import com.perkus.imagoedit.data.Ink
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.MaskOverlay
import com.perkus.imagoedit.data.MaskPaints
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.Stroke
import com.perkus.imagoedit.data.TILE
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.bitmap
import com.perkus.imagoedit.data.canvasToFile
import com.perkus.imagoedit.data.clampPad
import com.perkus.imagoedit.data.dabSpacing
import com.perkus.imagoedit.data.drawMasked
import com.perkus.imagoedit.data.drawTiles
import com.perkus.imagoedit.data.fileH
import com.perkus.imagoedit.data.fileToCanvas
import com.perkus.imagoedit.data.fileW
import com.perkus.imagoedit.data.hasImage
import com.perkus.imagoedit.data.keepPaint
import com.perkus.imagoedit.data.levelFor
import com.perkus.imagoedit.data.patchTile
import com.perkus.imagoedit.data.renderer
import com.perkus.imagoedit.data.rgb
import com.perkus.imagoedit.data.saveClipLayer
import com.perkus.imagoedit.data.tilePaint
import com.perkus.imagoedit.data.tilesAlong
import com.perkus.imagoedit.data.toFile
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val MAX_PIECES = 32
private val RING_W = 1.dp
private val MARK_ARM = 8.dp
private val MARK_W = 2.dp
private const val MAX_BLUR = 20f // максимальная σ размытия, dp; по квадрату

/** An inverting cross at ([x], [y]), screen px: the Stamp's source mark, the cursor's. One path: DIFFERENCE isn't applied twice where the lines cross */
fun DrawScope.drawCross(x: Float, y: Float) {
    val a = MARK_ARM.toPx()
    drawInvertedPath(MARK_W) { cross(x, y, x - a, y - a, x + a, y + a) }
}

/** Blur preview on the [w]×[h] raster, σ [sigma] file px. */
private class LiveBlur(val sigma: Float, private val gaussian: Blurred, private val render: (Bitmap, Int, Int) -> Unit,
    private val space: Rgb, private val w: Int, private val h: Int) {
    private val cols = tilesAlong(w, 0)
    val px = arrayOfNulls<Bitmap>(cols * tilesAlong(h, 0))
    private val padding by lazy(LazyThreadSafetyMode.NONE) { ByteArray(4 * TILE * TILE) }

    fun covered(k: Int) {
        if (px[k] != null) return
        val x = k % cols * TILE
        val y = k / cols * TILE
        val out = space.patchTile()
        gaussian.into(out, x, y, render)
        if (x + TILE > w || y + TILE > h) out.clampPad(minOf(TILE, w - x), minOf(TILE, h - y), padding)
        px[k] = out
    }
}

private class PreviewTile(val bitmap: Bitmap) {
    var dirty = true
}

private class ColorPreview(val layer: Layer, val source: Bitmap?, val mask: LayerMask?, val patch: Tiles?, val level: Int, val filter: Boolean, val canvasW: Int, val canvasH: Int) {
    private val unit = 1 shl minOf(level, MAX_PREVIEW_LEVEL)
    private val rasterW = minOf(source?.width ?: layer.fileW, (layer.fileW / unit).coerceAtLeast(1))
    private val rasterH = minOf(source?.height ?: layer.fileH, (layer.fileH / unit).coerceAtLeast(1))
    val px = layer.fileW.toFloat() / rasterW
    val py = layer.fileH.toFloat() / rasterH
    val raster = layer.toFile(Rect(0, 0, canvasW, canvasH)).let { inFile ->
        Rect(
            floor(minOf(0f, inFile.left) / px).toInt(),
            floor(minOf(0f, inFile.top) / py).toInt(),
            rasterW + ceil(maxOf(0f, inFile.right - layer.fileW) / px).toInt(),
            rasterH + ceil(maxOf(0f, inFile.bottom - layer.fileH) / py).toInt()
        )
    }
    val tiles = HashMap<Pair<Int, Int>, PreviewTile>()
    val canvas = Canvas()
}

/** A stroke's live ALPHA_8 coverage in layer [on]'s file px (as aimed), [k] tile px per file px, tile 0 at tile px ([ox], [oy]): the grid covers the canvas, past the layer too;
[color] null — erases, unless [clone] or [blur]; [clip], [feather] — the selection, file px; [toFile] — canvas px → file px; [select] — the Selection brush's.
[edges] — cuts the dabs by layer [from]'s px: [on]'s, the Selection brush's — the active one's. Edge-aware or not solid Dab's [tiles] come from their [visits] */
private class Live(val on: Layer, val from: Long, val space: Rgb, val color: Ink?, val clone: Clone?, val k: Float, val ox: Int, val oy: Int, val cols: Int, val rows: Int, val opacity: Float,
    val clip: Path?, val feather: Feather?, val toFile: Matrix, val select: Region.Op?, val blur: LiveBlur?, val edges: Edges?, val damage: RectF?) {
    val tiles = arrayOfNulls<Bitmap>(cols * rows)
    val visits = arrayOfNulls<DabTile>(cols * rows)
    private val stale = BooleanArray(tiles.size)
    private var staleTiles = IntArray(minOf(16, tiles.size))
    private var staleCount = 0
    val bounds = RectF() // the dabs' reach, file px

    fun visited(k: Int) {
        if (stale[k]) return
        if (staleCount == staleTiles.size) staleTiles = staleTiles.copyOf(minOf(staleTiles.size * 2, tiles.size))
        staleTiles[staleCount++] = k
        stale[k] = true
    }

    fun upload() {
        while (staleCount > 0) {
            val k = staleTiles[staleCount - 1]
            tiles[k]?.copyPixelsFromBuffer(ByteBuffer.wrap(visits[k]!!.alpha))
            stale[k] = false
            staleCount--
        }
    }

    /** Grid tiles [t] onto [c], file px */
    fun draw(c: Canvas, t: Array<Bitmap?>, paint: Paint, r: RectF, blank: Paint? = null) = c.drawTiles(t, cols, 1f / k, paint, r, blank, ox / k, oy / k)

    fun onto(l: Layer) = if (on.file == l.file) null else on.fileToCanvas().apply { postConcat(l.canvasToFile()) }

    fun reaches(area: RectF, l: Layer, local: RectF): Boolean {
        local.set(area)
        onto(l)?.let { to -> Matrix().apply { to.invert(this) }.mapRect(local) }
        val halo = 1f / k
        local.inset(-halo, -halo)
        if (!local.intersect(bounds)) return false
        val x0 = floor((local.left * k - ox) / TILE).toInt().coerceAtLeast(0)
        val x1 = floor((local.right * k - ox) / TILE).toInt().coerceAtMost(cols - 1)
        val y0 = floor((local.top * k - oy) / TILE).toInt().coerceAtLeast(0)
        val y1 = floor((local.bottom * k - oy) / TILE).toInt().coerceAtMost(rows - 1)
        for (y in y0..y1) for (x in x0..x1) if (tiles[y * cols + x] != null) return true
        return false
    }
}

/** Drawing, Eraser, Stamp and Blur on the active layer ([aim]), and the Selection brush over the canvas; screen px. Dabs start past touch slop or on lift: a pinch leaves nothing.
Points are joined by quadratic curves; live tiles at about screen resolution (edge-aware ones at full: as baked); on release [onStroke] bakes at full resolution off the main thread.
Live state is read in the draw phase.
Stamp: a pick places the source mark; the first stroke after it fixes the offset, the next keep it. [idle] — no overlay open: a press that closes one isn't a stroke.
«С учётом краёв» (BrushOptions.edges): each dab cut to its center's area of the active layer's px without own edge-aware paint (EdgePx) */
@Stable
class BrushTool(private val o: EditorToolOptions, private val idle: () -> Boolean, private val onStroke: (Stroke, () -> Unit) -> Unit) : MaskOverlay {
    private var layer by mutableStateOf<Layer?>(null) // read by has() in the draw phase
    private var cut: EdgePx? = null // the active layer's px edge-aware dabs are cut by
    private var tool by mutableStateOf(Tool.Eraser)
    private val fileM = Matrix() // file px → canvas px
    private var sel: Selection? = null
    private var clip: Path? = null // file px; a soft one's whole rect
    private var layerBmp: Bitmap? = null
    private var layerMask: LayerMask? = null
    private var layerPatch: Tiles? = null
    private var canvasW = 0
    private var canvasH = 0

    /** [l] — the active layer as Layer.paintable, [b], [m], [p] — its pixels, mask, patch, [c] — its px edge-aware dabs are cut by; the Selection tool paints
    the canvas as a layer, id 0: not clipped by the selection. [cw]×[ch] — the canvas */
    fun aim(l: Layer?, s: Selection?, t: Tool, b: Bitmap?, m: LayerMask?, p: Tiles?, c: EdgePx?, cw: Int, ch: Int) {
        val on = if (t == Tool.Selection) Layer(w = cw, h = ch, id = 0) else l
        val area = s.takeUnless { t == Tool.Selection }
        if (on != null && (on != layer || area !== sel)) {
            fileM.set(on.fileToCanvas())
            clip = area?.let { (it.feather?.let { f -> Path().apply { addRect(RectF(f.bounds), Path.Direction.CW) } } ?: Path(it.outline)).apply { transform(on.canvasToFile()) } }
        }
        layer = on
        cut = c
        sel = area
        tool = t
        layerBmp = b
        layerMask = m
        layerPatch = p
        canvasW = cw
        canvasH = ch
    }

    private var version by mutableIntStateOf(0)
    private var ring by mutableStateOf(Offset.Unspecified) // the finger during a stroke
    private var ringR = 0f

    // Stamp, canvas px: the picked source, the fixed offset (null — the next stroke fixes it), the current stroke's
    private var source: Offset? = null
    private var shift: Offset? = null
    private var curShift = Offset.Zero
    private var mark by mutableStateOf(Offset.Unspecified) // moves only once a stroke really starts
    private var markWas = Offset.Unspecified // restored on a pinch
    private var picking = false
    private var touch = Offset.Zero // canvas px
    private var viewOffset = Offset.Zero
    private var viewScale = 1f

    private val shown = ArrayList<Live>() // unbaked, the current one last
    private var cur: Live? = null
    private var curArea: Selection? = null
    private val spare = ArrayList<Bitmap>()
    private val canvas = Canvas()
    private val toFile = Matrix()
    private val pt = FloatArray(2)
    private var xy = FloatArray(1024) // file px
    private var count = 0
    private var startX = 0f // file px
    private var startY = 0f
    private var lastX = 0f // the next curve's control
    private var lastY = 0f
    private var endX = 0f // midpoint before the last point
    private var endY = 0f
    private var r = 0f // file px
    private var step = 0f
    private var walkX = 0f
    private var walkY = 0f
    private var untilDab = 0.0
    private var dab: Dab? = null
    private var prevX = Float.NaN // the dab before, tile px
    private var prevY = Float.NaN
    private val erasePaint = tilePaint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    private val colorPaint = tilePaint()
    private val coverPaint = tilePaint()
    private val keepTiles = tilePaint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val clearPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val featherPaint = keepPaint().apply { isFilterBitmap = true }
    private val addPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val resultPaint = tilePaint()
    private val sourcePaints = MaskPaints()
    private val previewPaints = MaskPaints()
    private val replacePreview = tilePaint().apply { blendMode = BlendMode.SRC }
    private var colorPreview: ColorPreview? = null
    private val invertPaint = tilePaint().apply { isFilterBitmap = false; color = Color.WHITE; blendMode = BlendMode.DIFFERENCE } // whole px, as the selection will be
    private val rect = RectF()

    private val brush get() = when (tool) {
        Tool.Drawing -> o.drawing
        Tool.Stamp -> o.stamp.brush
        Tool.Selection -> o.selection.brush
        Tool.Blur -> o.blur
        Tool.Eraser -> o.eraser
    }

    /** The ring's radius at the aimed tool's brush size, screen px */
    fun radius(density: Float) = brush[BrushParam.Size].value * density / 2

    /** This press or the next picks the Stamp's source: a point, no ring */
    val picks get() = picking || tool == Tool.Stamp && (o.stamp.source || source == null)

    fun begin(p: Offset, offset: Offset, scale: Float, density: Float) {
        if (!idle()) return
        viewOffset = offset
        viewScale = scale
        val at = (p - offset) / scale
        touch = at
        markWas = mark
        val stamp = tool == Tool.Stamp
        if (picks) {
            picking = true
            return
        }
        val l = layer
        val selects = tool == Tool.Selection
        if (l == null || !l.visible || tool != Tool.Drawing && !selects && !l.hasImage) return
        val b = brush
        val blurs = tool == Tool.Blur
        val blurAmount = if (blurs) b[BrushParam.Blur].value / 100f else 0f
        if (blurs && blurAmount == 0f) return
        val back = Matrix().also { fileM.invert(it) }
        val clone = if (!stamp) null else {
            val d = shift ?: ((source ?: return) - at).let { Offset(it.x.roundToInt().toFloat(), it.y.roundToInt().toFloat()) }
            curShift = d
            pt[0] = d.x
            pt[1] = d.y
            back.mapVectors(pt)
            Clone(pt[0].roundToInt(), pt[1].roundToInt(), o.stamp.style.value == StampStyle.Healing)
        }
        toFile.set(fileM)
        toFile.postScale(scale, scale)
        toFile.postTranslate(offset.x, offset.y)
        toFile.invert(toFile)
        ringR = radius(density)
        r = toFile.mapRadius(ringR)
        val drawing = tool == Tool.Drawing
        val interval = dabSpacing(r, b.accumulates)
        step = interval * 2 * r
        val spacing = if (b.accumulates) interval else 0f
        val hard = b[BrushParam.Hardness].value / 100f
        val flow = b[BrushParam.Paint].value / 100f
        if (dab.let { it == null || it.hardness != hard || it.flow != flow || it.spacing != spacing }) dab = Dab(hard, flow, spacing)
        prevX = Float.NaN
        prevY = Float.NaN
        val aware = cut?.takeIf { b.edges.value && it.layer.hasImage }
        val k = when {
            aware != null -> 1f
            blurs -> 1f / (1 shl levelFor(scale)) // same power-of-two reductions as Blurred
            else -> minOf(1f, scale)
        }
        // The canvas too, in file px: a stroke past the layer grows it (Stroke.room)
        val grid = RectF(0f, 0f, canvasW.toFloat(), canvasH.toFloat()).apply { back.mapRect(this); union(0f, 0f, l.fileW.toFloat(), l.fileH.toFloat()) }
        val ox = floor(grid.left * k).toInt()
        val oy = floor(grid.top * k).toInt()
        val lw = ceil(grid.right * k).toInt() - ox
        val lh = ceil(grid.bottom * k).toInt() - oy
        val cols = tilesAlong(lw, 0)
        val rows = tilesAlong(lh, 0)
        val lb = layerBmp
        val space = l.rgb(lb)
        val blur = if (blurs) {
            val render = l.renderer(lb, layerMask, layerPatch, k, ox = ox, oy = oy)
            val fileSigma = toFile.mapRadius(MAX_BLUR * blurAmount * blurAmount * density)
            LiveBlur(fileSigma, Blurred(lw, lh, fileSigma * k, BLUR_EXACT), render, space, lw, lh)
        } else null
        // Over the px the bake reads: an Eraser's layer doesn't grow (Stroke.room), past it its edge px repeat. The Selection brush's: on the canvas
        val edges = aware?.let {
            val t = b.edgeTolerance
            if (tool == Tool.Eraser) Edges(0, 0, l.fileW, l.fileH, k, t, it.space, it.renderer(back, k)) else Edges(ox, oy, lw, lh, k, t, it.space, it.renderer(back, k, ox, oy))
        }
        val opacity = b[BrushParam.Opacity].value / 100f
        val damage = if (!selects && opacity > 0f && flow > 0f) RectF() else null
        cur = Live(l, if (selects) cut?.layer?.id ?: 0 else l.id, space, if (drawing) o.color.ink(space) else null, clone, k, ox, oy, cols, rows, opacity, clip,
            sel?.feather, back, if (selects) o.selection.mode.value.op else null, blur, edges, damage)
        curArea = sel
        count = 0
        pt[0] = p.x
        pt[1] = p.y
        toFile.mapPoints(pt)
        startX = pt[0]
        startY = pt[1]
        walkX = startX
        walkY = startY
        untilDab = step.toDouble()
    }

    fun drag(p: Offset) {
        touch = (p - viewOffset) / viewScale
        if (picking) { mark = touch; return }
        val s = cur ?: return
        ring = p
        if (s.clone != null) mark = touch + curShift
        val n = count
        if (count == 0) {
            put(startX, startY)
            lastX = startX
            lastY = startY
            endX = startX
            endY = startY
        }
        pt[0] = p.x
        pt[1] = p.y
        toFile.mapPoints(pt)
        curve(lastX, lastY, (lastX + pt[0]) / 2, (lastY + pt[1]) / 2)
        lastX = pt[0]
        lastY = pt[1]
        if (count != n) version++
    }

    fun finish() {
        if (picking) {
            picking = false
            source = touch
            mark = touch
            shift = null
            o.stamp.source = false
            return
        }
        val s = cur ?: return
        val d = dab ?: return
        if (count == 0) put(startX, startY) else walk(lastX, lastY)
        s.upload()
        cur = null
        ring = Offset.Unspecified
        if (s.clone != null) {
            shift = curShift
            mark = touch + curShift
        }
        version++
        onStroke(Stroke(s.from, s.on.file, s.space, s.color, xy.copyOf(2 * count), r, d.hardness, d.flow, s.opacity, curArea, s.clone, s.select,
            blur = s.blur?.sigma ?: 0f, edges = s.edges?.tolerance)) { drop(s) }
    }

    fun cancel() {
        if (picking) { picking = false; mark = markWas; return }
        val s = cur ?: return
        cur = null
        ring = Offset.Unspecified
        if (s.clone != null) mark = markWas
        drop(s)
    }

    /** Quadratic curve from (endX, endY) via ([cx], [cy]) to ([x], [y]) in step-long pieces */
    private fun curve(cx: Float, cy: Float, x: Float, y: Float) {
        val n = ((hypot(cx - endX, cy - endY) + hypot(x - cx, y - cy)) / step).toInt().coerceIn(if (dab?.accumulates == true) 2 else 1, MAX_PIECES)
        for (i in 1..n) {
            val t = i.toFloat() / n
            val u = 1 - t
            walk(u * u * endX + 2 * u * t * cx + t * t * x, u * u * endY + 2 * u * t * cy + t * t * y)
        }
        endX = x
        endY = y
    }

    /** Dabs every step toward ([x], [y]); the remainder carries over */
    private fun walk(x: Float, y: Float) {
        if (dab?.accumulates != true) {
            walkX = xy[2 * count - 2]
            walkY = xy[2 * count - 1]
            untilDab = step.toDouble()
        }
        val dx = x.toDouble() - walkX
        val dy = y.toDouble() - walkY
        val length = hypot(dx, dy)
        while (untilDab <= length) {
            val t = untilDab / length
            put((walkX + dx * t).toFloat(), (walkY + dy * t).toFloat())
            untilDab += step
        }
        untilDab -= length
        walkX = x
        walkY = y
    }

    private fun put(x: Float, y: Float) {
        val s = cur ?: return
        if (count == 0) shown += s
        if (2 * count + 2 > xy.size) xy = xy.copyOf(xy.size * 2)
        xy[2 * count] = x
        xy[2 * count + 1] = y
        count++
        s.bounds.union(x - r, y - r, x + r, y + r)
        s.damage?.union(x - r, y - r, x + r, y + r)
        val d = dab ?: return
        val lx = x * s.k
        val ly = y * s.k
        val lr = r * s.k
        val c0 = floor((lx - lr - s.ox) / TILE).toInt().coerceAtLeast(0)
        val c1 = floor((lx + lr - s.ox) / TILE).toInt().coerceAtMost(s.cols - 1)
        val r0 = floor((ly - lr - s.oy) / TILE).toInt().coerceAtLeast(0)
        val r1 = floor((ly + lr - s.oy) / TILE).toInt().coerceAtMost(s.rows - 1)
        val b = s.blur
        val e = s.edges?.takeIf { c0 <= c1 && r0 <= r1 }?.also { it.cut(lx, ly, lr, d.accumulates) }
        for (ty in r0..r1) for (tx in c0..c1) {
            val k = ty * s.cols + tx
            val bx = s.ox + tx * TILE
            val by = s.oy + ty * TILE
            // Mipmapped: full-size ones shrink on screen as smoothly as the baked layer's smaller copies
            val t = s.tiles[k] ?: (spare.removeLastOrNull() ?: createBitmap(TILE, TILE, Bitmap.Config.ALPHA_8).apply { setHasMipMap(true) }).also { s.tiles[k] = it }
            if (d.solid && e == null) {
                canvas.setBitmap(t)
                canvas.translate(-bx.toFloat(), -by.toFloat())
                d.draw(canvas, lx, ly, lr)
            } else {
                val v = s.visits[k] ?: DabTile(d.accumulates).also { s.visits[k] = it }
                d.visit(lx, ly, prevX, prevY, lr, bx, by, v, e)
                s.visited(k)
            }
            b?.covered(k)
        }
        prevX = lx
        prevY = ly
    }

    /** ARGB tiles aren't recycled: the last frame may still draw them */
    private fun drop(s: Live) {
        shown.remove(s)
        if (colorPreview?.layer?.id == s.on.id) colorPreview = null
        for (t in s.tiles) if (t != null) { t.eraseColor(Color.TRANSPARENT); spare += t }
        s.edges?.recycle()
        version++
    }

    /** A New-mode Selection brush stroke is shown: the selection it replaces is hidden meanwhile. Draw phase */
    val replacing: Boolean get() {
        version
        for (k in shown.indices) if (shown[k].select == Region.Op.REPLACE) return true
        return false
    }

    /** Reads [version] only for the aimed layer or one with strokes: cached groups in CanvasView aren't invalidated */
    fun has(id: Long): Boolean {
        var any = false
        for (k in shown.indices) if (shown[k].on.id == id) any = true
        if (any || id == layer?.id) version
        return any
    }

    /** As baking applies it; [filter] — the layer's. A clone copies the layer as shown ([bmp] … [level]). A blur lerps: DST_OUT the tiles, then ADD its result × the tiles.
    A stroke begun before an earlier one grew [l] (new file) is carried onto it, as the bake carries it */
    override fun draw(c: Canvas, l: Layer, filter: Boolean, bmp: Bitmap?, mask: LayerMask?, patch: Tiles?, k: Float, level: Int, source: Bitmap?) {
        cur?.takeIf { it.on.id == l.id }?.upload()
        if (c.isHardwareAccelerated && shown.any {
            it.on.id == l.id && it.damage != null && (it.color != null || !it.space.isSrgb && (it.blur != null || it.clone != null))
        }) {
            drawColorPreview(c, l, filter, source, mask, patch, level)
        } else {
            drawStrokes(c, l, filter, bmp, mask, patch, k, level)
        }
    }

    /** Blend in the layer's color space before the canvas converts the preview to the display's. */
    private fun drawColorPreview(c: Canvas, l: Layer, filter: Boolean, source: Bitmap?, mask: LayerMask?, patch: Tiles?, level: Int) {
        val preview = colorPreview?.takeIf {
            it.layer == l && it.source === source && it.mask === mask && it.patch === patch && it.level == level && it.filter == filter && it.canvasW == canvasW && it.canvasH == canvasH
        } ?: ColorPreview(l, source, mask, patch, level, filter, canvasW, canvasH).also { colorPreview = it }
        val canvas = preview.canvas
        val px = preview.px
        val py = preview.py
        val sx = px * TILE
        val sy = py * TILE
        val k = 1f / minOf(px, py)
        val bounds = RectF()
        val changed = RectF()
        for (s in shown) {
            val damage = s.damage ?: continue
            if (s.on.id != l.id) continue
            val onto = s.onto(l)
            val reach = RectF(s.bounds)
            val halo = 1f / s.k
            reach.inset(-halo, -halo)
            onto?.mapRect(reach)
            bounds.union(reach)
            if (!damage.isEmpty) {
                damage.inset(-halo, -halo)
                onto?.mapRect(damage)
                changed.union(damage)
                damage.setEmpty()
            }
        }
        if (!changed.isEmpty) {
            changed.inset(-px, -py)
            changed.forPreviewTiles(sx, sy) { x, y -> preview.tiles[x to y]?.dirty = true }
        }
        if (!bounds.intersect(RectF(c.clipBounds))) return
        val cell = RectF()
        val padded = RectF()
        val local = RectF()
        val tilePixels = Rect()
        replacePreview.isFilterBitmap = filter
        c.withClip(bounds) {
            bounds.forPreviewTiles(sx, sy) { x, y ->
                tilePixels.set(x * TILE, y * TILE, (x + 1) * TILE, (y + 1) * TILE)
                if (!tilePixels.intersect(preview.raster)) return@forPreviewTiles
                cell.set(tilePixels.left * px, tilePixels.top * py, tilePixels.right * px, tilePixels.bottom * py)
                // The sampling border belongs only between tiles. At the raster edge the bitmap clamps to its last pixel.
                val raster = preview.raster
                tilePixels.set(maxOf(raster.left, tilePixels.left - 1), maxOf(raster.top, tilePixels.top - 1),
                    minOf(raster.right, tilePixels.right + 1), minOf(raster.bottom, tilePixels.bottom + 1))
                padded.set(tilePixels.left * px, tilePixels.top * py, tilePixels.right * px, tilePixels.bottom * py)
                val key = x to y
                val tile = preview.tiles[key] ?: run {
                    if (shown.none { it.on.id == l.id && it.damage != null && it.reaches(padded, l, local) }) return@forPreviewTiles
                    PreviewTile(l.rgb(source).bitmap(tilePixels.width(), tilePixels.height())).also { preview.tiles[key] = it }
                }
                if (tile.dirty) {
                    tile.bitmap.eraseColor(Color.TRANSPARENT)
                    canvas.setBitmap(tile.bitmap)
                    canvas.translate(-tilePixels.left.toFloat(), -tilePixels.top.toFloat())
                    canvas.scale(1f / px, 1f / py)
                    canvas.drawMasked(source, l.fileW, l.fileH, mask, patch, k, 255, filter, previewPaints, level = level)
                    drawStrokes(canvas, l, filter, source, mask, patch, k, level)
                    tile.dirty = false
                }
                c.withClip(cell) { drawBitmap(tile.bitmap, null, padded, replacePreview) }
            }
        }
    }

    private inline fun RectF.forPreviewTiles(sx: Float, sy: Float, visit: (x: Int, y: Int) -> Unit) {
        for (y in floor(top / sy).toInt() until ceil(bottom / sy).toInt()) {
            for (x in floor(left / sx).toInt() until ceil(right / sx).toInt()) visit(x, y)
        }
    }

    private fun drawStrokes(c: Canvas, l: Layer, filter: Boolean, bmp: Bitmap?, mask: LayerMask?, patch: Tiles?, k: Float, level: Int) {
        for (i in shown.indices) {
            val s = shown[i]
            if (s.on.id != l.id) continue
            val onto = s.onto(l)
            val ink = s.color
            val from = s.clone
            val lb = s.blur
            val paint = if (ink == null && from == null) erasePaint else colorPaint.apply { if (ink != null) ink.applyTo(this) else shader = null }
            paint.isFilterBitmap = filter
            paint.alpha = (s.opacity * 255).roundToInt()
            c.withSave {
                onto?.let { concat(it) }
                s.clip?.let { clipPath(it) }
                when {
                    lb != null -> {
                        clipRect(s.bounds)
                        layered(s, paint, filter)
                        addPaint.alpha = paint.alpha
                        layered(s, addPaint, filter) { resultPaint.isFilterBitmap = filter; s.draw(this, lb.px, resultPaint, rect); true }
                    }
                    s.feather == null && from == null -> s.draw(this, s.tiles, paint, rect)
                    from == null -> layered(s, paint, filter, ink)
                    else -> {
                        clipRect(s.bounds)
                        layered(s, paint, filter) {
                            withSave {
                                translate(-from.dx.toFloat(), -from.dy.toFloat())
                                onto?.let { concat(Matrix().apply { it.invert(this) }) }
                                drawMasked(bmp, l.fileW, l.fileH, mask, patch, k, 255, filter, sourcePaints, level = level)
                            }
                            true
                        }
                    }
                }
            }
        }
    }

    /** A layer put by [paint]: the stroke's coverage × soft edge in [color], or × what [source] draws (returns true) */
    private inline fun Canvas.layered(s: Live, paint: Paint, filter: Boolean, color: Ink? = null, source: Canvas.() -> Boolean = { false }) {
        saveClipLayer(paint)
        val sourced = source()
        if (sourced && isHardwareAccelerated) {
            keepTiles.isFilterBitmap = filter
            s.draw(this, s.tiles, keepTiles, rect, clearPaint)
        } else {
            // Software DST_IN needs an alpha source over the entire clip.
            if (sourced) saveClipLayer(keepTiles)
            if (color == null) coverPaint.shader = null else color.applyTo(coverPaint)
            coverPaint.isFilterBitmap = filter
            s.draw(this, s.tiles, coverPaint, rect)
            if (sourced) restore()
        }
        s.feather?.let { concat(s.toFile); it.draw(this, featherPaint) }
        restore()
    }

    /** Selection brush strokes inverted, the ring under the finger and the one at [cursor] — the virtual cursor's spot (Unspecified — no finger holds it; null — off),
    the Stamp's source mark: with the cursor only while it shows a ring, following it once the offset is fixed */
    fun DrawScope.drawRing(offset: Offset, scale: Float, cw: Int, ch: Int, cursor: Offset?) {
        val c = drawContext.canvas.nativeCanvas
        version
        c.withTranslation(offset.x, offset.y) {
            scale(scale, scale)
            clipRect(0f, 0f, cw.toFloat(), ch.toFloat())
            for (i in shown.indices) shown[i].let { if (it.select != null) { it.upload(); it.draw(this, it.tiles, invertPaint, rect) } }
        }
        // One path: DIFFERENCE isn't applied twice where the rings meet — the cursor's stroke has both in one place
        val p = ring
        val at = cursor?.takeUnless { it.isUnspecified || picks }
        drawInvertedPath(RING_W) {
            if (!p.isUnspecified) addCircle(p.x, p.y, ringR, Path.Direction.CW)
            if (at != null) addCircle(at.x, at.y, radius(density), Path.Direction.CW)
        }
        if (tool != Tool.Stamp || cursor != null && at == null) return
        val s = shift
        val m = if (at != null && s != null) (at - offset) / scale + s else mark
        if (m.isUnspecified) return
        drawCross(offset.x + m.x * scale, offset.y + m.y * scale)
    }
}
