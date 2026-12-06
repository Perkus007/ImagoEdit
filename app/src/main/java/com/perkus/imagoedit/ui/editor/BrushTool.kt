package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import com.perkus.imagoedit.data.BLUR_EXACT
import com.perkus.imagoedit.data.Blurred
import com.perkus.imagoedit.data.Clone
import com.perkus.imagoedit.data.Dab
import com.perkus.imagoedit.data.EdgePx
import com.perkus.imagoedit.data.Edges
import com.perkus.imagoedit.data.Feather
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.MaskOverlay
import com.perkus.imagoedit.data.MaskPaints
import com.perkus.imagoedit.data.SMEAR_MAX
import com.perkus.imagoedit.data.SMEAR_STEP
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.Smear
import com.perkus.imagoedit.data.Smeared
import com.perkus.imagoedit.data.Stroke
import com.perkus.imagoedit.data.TILE
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.blankLike
import com.perkus.imagoedit.data.blankMaskTile
import com.perkus.imagoedit.data.canvasToFile
import com.perkus.imagoedit.data.clampPad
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
import com.perkus.imagoedit.data.saveClipLayer
import com.perkus.imagoedit.data.tilePaint
import com.perkus.imagoedit.data.tilesAlong
import com.perkus.imagoedit.data.toFile
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val SPACING = 0.05f // доля диаметра
private const val MIN_STEP = 0.5f // px файла
private const val MAX_PIECES = 32
private val RING_W = 1.dp
private val MARK_ARM = 8.dp
private val MARK_W = 2.dp
private const val MAX_BLUR = 20f // максимальная σ размытия, dp; по квадрату
private const val SMEAR_PUSH = 1f // сдвиг пикселей при «Смещении» 100%, диаметров; по квадрату

// DIFFERENCE: visible on any color
private val ringPaint = Paint().apply { style = Paint.Style.STROKE; isAntiAlias = false; color = Color.WHITE; blendMode = BlendMode.DIFFERENCE }
private val ringPath = Path()

/** An inverting cross at ([x], [y]), screen px: the Stamp's source mark, the cursor's. One path: DIFFERENCE isn't applied twice where the lines cross */
fun DrawScope.drawCross(x: Float, y: Float) {
    val a = MARK_ARM.toPx()
    ringPath.rewind()
    ringPath.moveTo(x - a, y)
    ringPath.lineTo(x + a, y)
    ringPath.moveTo(x, y - a)
    ringPath.lineTo(x, y + a)
    ringPaint.strokeWidth = MARK_W.toPx()
    drawContext.canvas.nativeCanvas.drawPath(ringPath, ringPaint)
}

/** Blur preview on [Live]'s [w]×[h] raster, σ [sigma] file px. [smeared] can be reused by the bake. */
private class LiveBlur(val sigma: Float, private val gaussian: Blurred?, val smear: Smear?, private val render: (Bitmap, Int, Int) -> Unit,
    private val like: Bitmap?, private val w: Int, private val h: Int,
    val smeared: Smeared?, reducedSmear: Boolean) {
    private val cols = tilesAlong(w, 0)
    val px = arrayOfNulls<Bitmap>(cols * tilesAlong(h, 0))
    val mixedCoverage = if (reducedSmear) arrayOfNulls<Bitmap>(px.size) else null
    private val coverageDirty = if (reducedSmear) BooleanArray(px.size) else null
    private val padding by lazy(LazyThreadSafetyMode.NONE) { ByteArray(4 * TILE * TILE) }

    private fun tile(k: Int) = px[k] ?: patchTile(like).also { px[k] = it }

    fun covered(k: Int) {
        coverageDirty?.set(k, true)
        if (gaussian == null || px[k] != null) return
        val x = k % cols * TILE
        val y = k / cols * TILE
        val out = tile(k)
        gaussian.into(out, x, y, render)
        if (x + TILE > w || y + TILE > h) out.clampPad(minOf(TILE, w - x), minOf(TILE, h - y), padding)
    }

    fun upload(tiles: Array<Bitmap?>) {
        val s = smear ?: return
        val masks = mixedCoverage
        for (k in px.indices) {
            val coverage = tiles[k] ?: continue
            if (!s.dirty[k] && px[k] != null && coverageDirty?.get(k) != true) continue
            val x = k % cols * TILE
            val y = k / cols * TILE
            if (masks != null) {
                val mixed = masks[k] ?: blankMaskTile().apply { setHasMipMap(true) }.also { masks[k] = it }
                s.previewInto(tile(k), x, y, coverage, mixed)
            } else s.into(tile(k), x, y)
            coverageDirty?.set(k, false)
        }
    }

    fun recycle() { smear?.recycle() }
}

/** A live tile's visits (Dab.visit): [out] — the coverage its bitmap gets */
private class Visited {
    val acc = ByteArray(TILE * TILE)
    val cur = ByteArray(TILE * TILE)
    val out = ByteArray(TILE * TILE)
}

private class PreviewTile(val bitmap: Bitmap) {
    var dirty = true
}

private class ColorPreview(val layer: Layer, val source: Bitmap, val level: Int, val filter: Boolean, val canvasW: Int, val canvasH: Int) {
    private val unit = 1 shl minOf(level, MAX_PREVIEW_LEVEL)
    private val rasterW = minOf(source.width, (layer.fileW / unit).coerceAtLeast(1))
    private val rasterH = minOf(source.height, (layer.fileH / unit).coerceAtLeast(1))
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
private class Live(val on: Layer, val from: Long, val color: Int?, val clone: Clone?, val k: Float, val ox: Int, val oy: Int, val cols: Int, val rows: Int, val opacity: Float,
    val clip: Path?, val feather: Feather?, val toFile: Matrix, val select: Region.Op?, val blur: LiveBlur?, val edges: Edges?, val damage: RectF?) {
    val tiles = arrayOfNulls<Bitmap>(cols * rows)
    val visits = arrayOfNulls<Visited>(cols * rows)
    private val stale = BooleanArray(cols * rows) // visits not in their tiles yet: put once a frame, not a dab
    val bounds = RectF() // the dabs' reach, file px

    fun visited(k: Int) { stale[k] = true }

    /** Flush coverage and preview together, including the last dabs before handing the stroke to the bake. */
    fun upload() {
        for (k in stale.indices) if (stale[k]) {
            stale[k] = false
            tiles[k]?.copyPixelsFromBuffer(ByteBuffer.wrap(visits[k]!!.out))
        }
        blur?.upload(tiles)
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
class BrushTool(private val o: ToolOptions, private val idle: () -> Boolean, private val onStroke: (Stroke, () -> Unit) -> Unit) : MaskOverlay {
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
        val bias = if (blurs) b[BrushParam.Bias].value / 100f else 0f
        val blurAmount = if (blurs) b[BrushParam.Blur].value / 100f else 0f
        if (blurs && bias == 0f && blurAmount == 0f) return
        val pull = bias * bias * SMEAR_PUSH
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
        // Smudge: dabs ≤ SMEAR_STEP apart in the bake's raster (the finest)
        val spacing = maxOf(2 * SPACING, MIN_STEP / r).let { if (pull > 0f) minOf(it, SMEAR_STEP / minOf(r, SMEAR_MAX)) else it }
        step = spacing * r
        val hard = b[BrushParam.Hardness].value / 100f
        val flow = b[BrushParam.Paint].value / 100f
        if (dab.let { it == null || it.hardness != hard || it.flow != flow }) dab = Dab(hard, flow)
        prevX = Float.NaN
        prevY = Float.NaN
        val aware = cut?.takeIf { b.edges.value && it.layer.hasImage }
        val k = when {
            aware != null -> 1f
            pull > 0f -> minOf(1f, SMEAR_MAX / r)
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
        val lm = layerMask
        val lp = layerPatch
        val blur = if (blurs) {
            // Its own canvas: the bake may go on with a handed smudge
            val render = l.renderer(lb, lm, lp, k, ox = ox, oy = oy)
            val fileSigma = toFile.mapRadius(MAX_BLUR * blurAmount * blurAmount * density)
            val smear = if (pull > 0f) Smear(lw, lh, r * k, hard, pull, fileSigma * k, lb, k < 1f, render) else null
            val gaussian = if (smear == null) Blurred(lw, lh, fileSigma * k, BLUR_EXACT) else null
            // At the bake's raster (Stroke.bake: ks, from file px 0) the bake takes the smudge as is
            val smeared = smear?.takeIf { k == minOf(1f, SMEAR_MAX / r) && ox == 0 && oy == 0 }?.let { Smeared(it, lm, lp) }
            LiveBlur(fileSigma, gaussian, smear, render, lb, lw, lh, smeared, reducedSmear = smear != null && k < 1f)
        } else null
        // Over the px the bake reads: an Eraser's layer doesn't grow (Stroke.room), past it its edge px repeat. The Selection brush's: on the canvas
        val edges = aware?.let {
            val t = b.edgeTolerance
            if (tool == Tool.Eraser) Edges(0, 0, l.fileW, l.fileH, k, t, it.bmp, it.renderer(back, k)) else Edges(ox, oy, lw, lh, k, t, it.bmp, it.renderer(back, k, ox, oy))
        }
        val opacity = b[BrushParam.Opacity].value / 100f
        val damage = if (opacity > 0f && flow > 0f && lb?.colorSpace?.isSrgb == false) RectF() else null
        cur = Live(l, if (selects) cut?.layer?.id ?: 0 else l.id, if (tool == Tool.Drawing) o.color.value.toArgb() else null, clone, k, ox, oy, cols, rows, opacity, clip,
            sel?.feather, back, if (selects) o.selection.mode.value.op else null, blur, edges, damage)
        curArea = sel
        count = 0
        pt[0] = p.x
        pt[1] = p.y
        toFile.mapPoints(pt)
        startX = pt[0]
        startY = pt[1]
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
        val lb = s.blur
        if (count == 0 && lb?.smear != null && lb.sigma == 0f) return cancel()
        if (count == 0) put(startX, startY) else walk(lastX, lastY)
        s.upload()
        cur = null
        ring = Offset.Unspecified
        if (s.clone != null) {
            shift = curShift
            mark = touch + curShift
        }
        version++
        onStroke(Stroke(s.from, s.on.file, s.color, xy.copyOf(2 * count), r, d.hardness, d.flow, s.opacity, curArea, s.clone, s.select,
            blur = lb?.sigma ?: 0f, smudge = lb?.smear?.pull, smeared = lb?.smeared, edges = s.edges?.tolerance)) { drop(s) }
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
        val n = ((hypot(cx - endX, cy - endY) + hypot(x - cx, y - cy)) / step).toInt().coerceIn(1, MAX_PIECES)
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
        var px = xy[2 * count - 2]
        var py = xy[2 * count - 1]
        var d = hypot(x - px, y - py)
        while (d >= step) {
            px += (x - px) * step / d
            py += (y - py) * step / d
            put(px, py)
            d -= step
        }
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
        val e = s.edges?.takeIf { c0 <= c1 && r0 <= r1 }?.also { it.cut(lx, ly, lr) }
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
                val v = s.visits[k] ?: Visited().also { s.visits[k] = it }
                d.visit(lx, ly, prevX, prevY, lr, bx, by, TILE, TILE, TILE, v.acc, v.cur, v.out, e)
                s.visited(k)
            }
            b?.covered(k)
        }
        prevX = lx
        prevY = ly
        b?.smear?.dab(lx - s.ox, ly - s.oy)
    }

    /** ARGB tiles aren't recycled: the last frame may still draw them */
    private fun drop(s: Live) {
        shown.remove(s)
        if (colorPreview?.layer?.id == s.on.id) colorPreview = null
        for (t in s.tiles) if (t != null) { t.eraseColor(Color.TRANSPARENT); spare += t }
        s.blur?.recycle()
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
        if (source != null && shown.any { it.on.id == l.id && it.damage != null && (it.color != null || it.blur != null) }) {
            drawColorPreview(c, l, filter, source, mask, patch, level)
        } else {
            drawStrokes(c, l, filter, bmp, mask, patch, k, level)
        }
    }

    /** Blend in the layer's color space before the canvas converts the preview to the display's. */
    private fun drawColorPreview(c: Canvas, l: Layer, filter: Boolean, source: Bitmap, mask: LayerMask?, patch: Tiles?, level: Int) {
        val preview = colorPreview?.takeIf {
            it.layer == l && it.source === source && it.level == level && it.filter == filter && it.canvasW == canvasW && it.canvasH == canvasH
        } ?: ColorPreview(l, source, level, filter, canvasW, canvasH).also { colorPreview = it }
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
        c.save()
        c.clipRect(bounds)
        bounds.forPreviewTiles(sx, sy) { x, y ->
            tilePixels.set(x * TILE, y * TILE, (x + 1) * TILE, (y + 1) * TILE)
            if (!tilePixels.intersect(preview.raster)) return@forPreviewTiles
            cell.set(tilePixels.left * px, tilePixels.top * py, tilePixels.right * px, tilePixels.bottom * py)
            // The sampling border belongs only between tiles. At the raster edge the bitmap clamps to its last pixel.
            tilePixels.inset(-1, -1)
            tilePixels.intersect(preview.raster)
            padded.set(tilePixels.left * px, tilePixels.top * py, tilePixels.right * px, tilePixels.bottom * py)
            val key = x to y
            val tile = preview.tiles[key] ?: run {
                if (shown.none { it.on.id == l.id && it.damage != null && it.reaches(padded, l, local) }) return@forPreviewTiles
                PreviewTile(source.blankLike(tilePixels.width(), tilePixels.height())).also { preview.tiles[key] = it }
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
            c.save()
            c.clipRect(cell)
            c.drawBitmap(tile.bitmap, null, padded, replacePreview)
            c.restore()
        }
        c.restore()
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
            val paint = if (ink == null && from == null) erasePaint else colorPaint.apply { if (ink != null) color = ink }
            paint.isFilterBitmap = filter
            paint.alpha = (s.opacity * 255).roundToInt()
            c.save()
            onto?.let { c.concat(it) }
            s.clip?.let { c.clipPath(it) }
            when {
                lb != null -> {
                    c.clipRect(s.bounds)
                    val cover = lb.mixedCoverage ?: s.tiles
                    c.layered(s, paint, filter, tiles = cover)
                    addPaint.alpha = paint.alpha
                    c.layered(s, addPaint, filter, tiles = cover) { resultPaint.isFilterBitmap = filter; s.draw(this, lb.px, resultPaint, rect); true }
                }
                s.feather == null && from == null -> s.draw(c, s.tiles, paint, rect)
                from == null -> c.layered(s, paint, filter, ink ?: Color.BLACK)
                else -> {
                    c.clipRect(s.bounds)
                    c.layered(s, paint, filter) {
                        save()
                        translate(-from.dx.toFloat(), -from.dy.toFloat())
                        onto?.let { concat(Matrix().apply { it.invert(this) }) }
                        drawMasked(bmp, l.fileW, l.fileH, mask, patch, k, 255, filter, sourcePaints, level = level)
                        restore()
                        true
                    }
                }
            }
            c.restore()
        }
    }

    /** A layer put by [paint]: [tiles] × soft edge in [color], or × what [source] draws (returns true) */
    private inline fun Canvas.layered(s: Live, paint: Paint, filter: Boolean, color: Int = Color.BLACK, tiles: Array<Bitmap?> = s.tiles,
        source: Canvas.() -> Boolean = { false }) {
        saveClipLayer(paint)
        val sourced = source()
        if (sourced && isHardwareAccelerated) {
            keepTiles.isFilterBitmap = filter
            s.draw(this, tiles, keepTiles, rect, clearPaint)
        } else {
            // Software DST_IN needs an alpha source over the entire clip.
            if (sourced) saveClipLayer(keepTiles)
            coverPaint.color = color
            coverPaint.isFilterBitmap = filter
            s.draw(this, tiles, coverPaint, rect)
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
        c.save()
        c.translate(offset.x, offset.y)
        c.scale(scale, scale)
        c.clipRect(0f, 0f, cw.toFloat(), ch.toFloat())
        for (i in shown.indices) shown[i].let { if (it.select != null) { it.upload(); it.draw(c, it.tiles, invertPaint, rect) } }
        c.restore()
        // One path: DIFFERENCE isn't applied twice where the rings meet — the cursor's stroke has both in one place
        ringPath.rewind()
        val p = ring
        if (!p.isUnspecified) ringPath.addCircle(p.x, p.y, ringR, Path.Direction.CW)
        val at = cursor?.takeUnless { it.isUnspecified || picks }
        if (at != null) ringPath.addCircle(at.x, at.y, radius(density), Path.Direction.CW)
        ringPaint.strokeWidth = RING_W.toPx()
        c.drawPath(ringPath, ringPaint)
        if (tool != Tool.Stamp || cursor != null && at == null) return
        val s = shift
        val m = if (at != null && s != null) (at - offset) / scale + s else mark
        if (m.isUnspecified) return
        drawCross(offset.x + m.x * scale, offset.y + m.y * scale)
    }
}
