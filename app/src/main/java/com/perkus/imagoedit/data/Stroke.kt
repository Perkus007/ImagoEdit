package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.BitmapShader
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
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

const val PATCH = "patch"

/** Mask tile under every patch tile: the patch replaces those px. One shared immutable instance */
private val cutOut: Bitmap by lazy { blankMaskTile().apply { eraseColor(Color.BLACK) }.copy(Bitmap.Config.ALPHA_8, false) ?: throw OutOfMemoryError() }

/** Clone source: the layer's own px [dx], [dy] file px off, as before the stroke; [heal] — healing brush */
class Clone(val dx: Int, val dy: Int, val heal: Boolean)

/** [layer] — Layer.id; [file] — its pixels at the start; [color] null — erases when no other pixel operation is set. [xy] — dab centers and [r] — file px;
[area] — the selection at the start. [select] — Selection brush: canvas px, [layer] — the active one, joined to the selection. [figure] — Fill/Stroke, Transition (erases): covers in place of dabs.
[onNewLayer] — paints above [layer] on a separate layer. [blur] — Gaussian σ in file px; [filter] — an effect or [DetailFilter]
applied to the layer's px; [recolor], [relight], then [tone] — Correction: the layer's px (filtered) through them. [edges] — each dab cut to its center's
area of [layer]'s px (EdgePx) by this tolerance (Edges); null — not */
class Stroke(val layer: Long, val file: String?, val space: Rgb, val color: Ink?, val xy: FloatArray = FloatArray(0), val r: Float = 0f, val hardness: Float = 1f, val flow: Float = 1f,
    val opacity: Float = 1f, val area: Selection?, val clone: Clone? = null, val select: Region.Op? = null, val figure: Figure? = null,
    val blur: Float = 0f, val tone: Tone? = null, val recolor: Recolor? = null, val relight: Relight? = null,
    val filter: FilterOn? = null, val edges: IntRange? = null, val onNewLayer: Boolean = false) {
    /** Puts px, not only erases */
    val paints get() = color != null || clone != null || blur > 0f || tone != null || recolor != null || relight != null || filter != null
}

/** Fill/Stroke side; name is persisted */
enum class StrokeSide { Outside, Center, Inside }

/** Fill/Stroke coverage, canvas px: [path] filled, or with a [side] its outline stroked [width] px on that side, corners [sharp] (mitered) or round.
[shader] — covers by its alpha (Transition); a new one per draw: threads don't share it */
class Figure(val path: Path, val side: StrokeSide? = null, val width: Float = 0f, val sharp: Boolean = true, val shader: (() -> Shader)? = null) {
    private val radius = if (side == StrokeSide.Center) width / 2 else width

    private fun stroked(p: Paint) = p.apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * radius
        strokeJoin = if (sharp) Paint.Join.MITER else Paint.Join.ROUND
        strokeMiter = MITER
    }

    private val band by lazy { Path().also { stroked(Paint()).getFillPath(path, it) } }

    @Suppress("DEPRECATION") // computeBounds(RectF) is API 34+
    private val bounds by lazy {
        RectF().also { (if (side == null || side == StrokeSide.Inside) path else band).computeBounds(it, true) }
    }

    fun reach() = RectF(bounds)

    @Suppress("DEPRECATION")
    internal fun previewReach() = RectF().also {
        path.computeBounds(it, true)
        if (side != StrokeSide.Inside) {
            val spread = radius * (if (sharp) MITER else 1f)
            it.inset(-spread, -spread)
        }
    }

    /** Bake reuses the widened path across tiles; preview strokes at the current raster scale. */
    fun draw(c: Canvas, p: Paint, preview: Boolean = false) {
        p.style = Paint.Style.FILL
        if (shader != null) p.shader = shader.invoke()
        if (side == null) return c.drawPath(path, p)
        c.withSave {
            if (side == StrokeSide.Inside) clipPath(path) else if (side == StrokeSide.Outside) clipOutPath(path)
            if (preview) drawPath(path, stroked(p)) else drawPath(band, p)
        }
    }
}

/** The canvas rect layer [l] must cover for the stroke to land whole, its reach taken within canvas and selection: a figure's ∪ its own; painting dabs
include the pixels sampled by Gaussian blur and grow the layer to the whole canvas ∪ its own. null — it already covers the stroke */
fun Stroke.room(l: Layer, cw: Int, ch: Int): Rect? {
    val reach = figure?.reach() ?: if (!paints) return null else RectF().apply {
        val m = r + 3 * blur
        for (i in 0 until xy.size / 2) union(xy[2 * i] - m, xy[2 * i + 1] - m, xy[2 * i] + m, xy[2 * i + 1] + m)
        l.fileToCanvas().mapRect(this)
    }
    val need = Rect().also { reach.roundOut(it) }
    val own = Rect(l.x, l.y, l.x + l.w, l.y + l.h)
    if (!need.intersect(0, 0, cw, ch) || area?.let { need.intersect(it.reach.bounds) } == false || own.contains(need)) return null
    return (if (figure == null) Rect(0, 0, cw, ch) else need).apply { union(own) }
}

/** The same stroke on [to], whose px lie where [from]'s did (room grew it): file px ([xy], [clone]) carried over. */
fun Stroke.rebased(from: Layer, to: Layer): Stroke {
    val m = from.fileToCanvas().apply { postConcat(to.canvasToFile()) }
    val p = xy.copyOf().also { m.mapPoints(it) }
    val c = clone?.let { cl -> floatArrayOf(cl.dx.toFloat(), cl.dy.toFloat()).let { v -> m.mapVectors(v); Clone(v[0].roundToInt(), v[1].roundToInt(), cl.heal) } }
    return Stroke(layer, to.file, space, color, p, r, hardness, flow, opacity, area, c, select, figure, blur, tone = tone, recolor = recolor, relight = relight, filter = filter,
        edges = edges, onNewLayer = onNewLayer)
}

private const val TIP_LUT = 1024 // ступени профиля по квадрату расстояния до центра даба
private const val MASK_EDGE = 64f // px уменьшенной маски мягкого мазка на спад края даба: грубее — край при растяжении неточен
private const val HELD = 128 // покрытие, с которого кисть выделения берёт пиксель
private const val SOFT_FLOW = 0.98 // мягкая кисть при 100% краски кладёт не весь центр за один даб, набираясь в мазке

internal fun dabSpacing(r: Float, accumulates: Boolean = true): Float {
    val spacing = maxOf(0.05f, 0.25f / r)
    return if (accumulates) minOf(spacing, 0.25f) else spacing
}

internal fun dabCore(hardness: Float, flow: Float, spacing: Float): Float {
    if (spacing == 0f) return hardness
    // Translucent deposits fade across three dab intervals at maximum hardness.
    val maxCore = if (flow >= 1f) 1f else (1f - 6f * spacing).coerceAtLeast(0f)
    val h2 = hardness * hardness
    return maxCore * h2 * h2 * hardness
}

/** Coverage at [y] radii from the center, with [core] the radius of the dense part. */
internal fun tip(y: Float, core: Float, accumulates: Boolean, hardness: Float): Float {
    if (y <= core) return 1f
    if (y >= 1f) return 0f
    val t = (1f - y) / (1f - core)
    if (!accumulates) return t * t * (3f - 2f * t)
    val smooth = t * t * t * (t * (6f * t - 15f) + 10f)
    if (hardness >= 1f) return smooth
    val broad = t * (2f - t)
    return broad + (smooth - broad) * hardness
}

internal class DabTile(accumulates: Boolean) {
    val state = FloatArray(TILE * TILE * (if (accumulates) 1 else 2))
    val alpha = ByteArray(TILE * TILE)
}

/** Zero [spacing] takes the maximum within each continuous visit. */
internal class Dab(val hardness: Float, val flow: Float, val spacing: Float = 0f) {
    val accumulates = spacing > 0f
    val solid = hardness >= 1f && flow >= 1f
    private val core = dabCore(hardness, flow, spacing)
    private val paint = tilePaint().apply { isAntiAlias = accumulates }
    private val strength = if (accumulates) {
        val soft = 1.0 - (1.0 - flow * SOFT_FLOW).pow(spacing.toDouble())
        val full = 1.0 - (1.0 - flow).pow(spacing.toDouble())
        (soft + (full - soft) * hardness * hardness).toFloat()
    } else flow
    private val lut = FloatArray(TIP_LUT + 1)
    private var lutR = 0f

    /** A [solid] dab onto [c] */
    fun draw(c: Canvas, x: Float, y: Float, r: Float) = c.drawCircle(x, y, r, paint)

    fun visit(x: Float, y: Float, px: Float, py: Float, r: Float, bx: Int, by: Int, tile: DabTile, cut: Edges?) =
        Kernels.visit(x, y, px, py, r, bx, by, TILE, accumulates, lut(r), tile.state, tile.alpha,
            cut?.mask, cut?.x0 ?: 0, cut?.y0 ?: 0, cut?.mw ?: 0, cut?.mh ?: 0)

    fun visits(xy: FloatArray, ranges: IntArray, rangeEnd: Int, s: Float, r: Float, bx: Int, by: Int, bw: Int, bh: Int, tile: DabTile) =
        Kernels.visits(xy, ranges, rangeEnd, s, r, bx, by, bw, bh, TILE, accumulates, lut(r), tile.state, tile.alpha)

    private fun lut(r: Float): FloatArray {
        if (r != lutR) {
            val dense = if (accumulates || core >= 1f) core else minOf(core, (1 - 1 / r).coerceAtLeast(0f))
            for (i in lut.indices) lut[i] = strength * tip(sqrt(i.toFloat() / TIP_LUT), dense, accumulates, hardness)
            lutR = r
        }
        return lut
    }
}

private class DabRanges(first: Int, end: Int = first + 1) {
    var bounds = intArrayOf(first, end, 0, 0)
        private set
    var size = 2
        private set

    fun add(i: Int) {
        if (bounds[size - 1] == i) bounds[size - 1] = i + 1
        else {
            if (size == bounds.size) bounds = bounds.copyOf(size * 2)
            bounds[size++] = i
            bounds[size++] = i + 1
        }
    }
}

/** Tile by tile: dabs (Dab: visits) or the figure into a draft (× soft selection edge), the draft onto the tile with [opacity]: the draft builds up to it, never past.
Clone — the layer's own px through the draft; healing — toward the healed px (Heal.kt); blur, filter — lerp toward the blurred or filtered layer,
recolor, relight, tone — toward the layer (filtered) through them (recolor, relight alone: only tiles with px they change).
Painting, cloning, blurring → patch (a new tile starts as base × mask, the mask tile becomes cutOut); erasing → patch where it has a tile, else mask.
[cut] — the px [edges] cut the dabs by. null — nothing reaches the layer; else the new mask and patch */
fun Stroke.bake(l: Layer, base: Bitmap?, mask: LayerMask?, patch: Tiles?, maskId: String, patchId: String, cut: EdgePx?): Pair<LayerMask?, Tiles?>? {
    if (opacity <= 0f || flow <= 0f) return null
    val w = l.fileW
    val h = l.fileH
    val cols = tilesAlong(w, 0)
    val rows = tilesAlong(h, 0)
    val dabCount = xy.size / 2
    val touched = BooleanArray(cols * rows)
    for (i in 0 until dabCount) {
        val x = xy[2 * i]
        val y = xy[2 * i + 1]
        if (x + r > 0f && y + r > 0f && x - r < w && y - r < h) touched.mark(cols, rows, x - r, y - r, x + r, y + r)
    }
    val toFile = l.canvasToFile()
    figure?.reach()?.let { toFile.mapRect(it); touched.mark(cols, rows, it.left, it.top, it.right, it.bottom) }
    val rects = area?.reach?.rects(toFile)
    if (rects != null) {
        val inside = BooleanArray(touched.size).apply { mark(cols, rows, rects) }
        for (k in touched.indices) touched[k] = touched[k] && inside[k]
    }
    val ink = color
    val from = clone
    val patched = patch?.levels?.get(0)
    val erased = mask?.levels?.get(0)
    val clip = rects?.let { Path().apply { for (k in it.indices step 4) addRect(it[k].toFloat(), it[k + 1].toFloat(), it[k + 2].toFloat(), it[k + 3].toFloat(), Path.Direction.CW) } }
    val feather = area?.feather
    val keep = keepPaint()
    // Soft dabs go into a mask ms (2⁻ⁿ) px per file px, stretched: their edge falls off over MASK_EDGE..2·MASK_EDGE of its px. Edge-aware ones — at full size,
    // their coverage made once for all tiles
    val aware = cut?.takeIf { edges != null && it.layer.hasImage }
    val spacing = if (dabCount > 0 && blur == 0f && select == null) dabSpacing(r) else 0f
    val falloff = (1f - dabCore(hardness, flow, spacing)) * r
    val ms = if (aware != null) 1f else run { var s = 1f; while (falloff * s / 2 >= MASK_EDGE) s /= 2; s }
    val edged = if (aware != null && edges != null) edgeCover(w, h, aware.space, aware.renderer(toFile, 1f), xy, r, Dab(hardness, flow, spacing), edges) else null
    val stretch = tilePaint().apply { isFilterBitmap = true }
    val tileDabs = if (edged == null && from?.heal != true && dabCount > 0) arrayOfNulls<DabRanges>(touched.size) else null
    if (tileDabs != null) {
        val side = TILE * ms
        val rs = r * ms
        // Match the rounding and one mask pixel around the coarse bitmap in cover().
        val pad = if (ms == 1f) 0f else 1f
        for (i in 0 until dabCount) {
            val x = xy[2 * i] * ms
            val y = xy[2 * i + 1] * ms
            val c0 = floor((floor(x - rs) - pad) / side).toInt().coerceAtLeast(0)
            val c1 = ceil((ceil(x + rs) + pad) / side).toInt().coerceAtMost(cols)
            val r0 = floor((floor(y - rs) - pad) / side).toInt().coerceAtLeast(0)
            val r1 = ceil((ceil(y + rs) + pad) / side).toInt().coerceAtMost(rows)
            for (ty in r0 until r1) for (tx in c0 until c1) {
                val k = ty * cols + tx
                if (!touched[k]) continue
                val dabs = tileDabs[k]
                if (dabs == null) tileDabs[k] = DabRanges(i) else dabs.add(i)
            }
        }
    }
    val healingDabs = if (from?.heal == true && edged == null && dabCount > 0) DabRanges(0, dabCount) else null

    /** One thread's drawing state (see parallel) */
    class Worker {
        private val dc = Canvas()
        private val cc = Canvas()
        private var coarse: Bitmap? = null
        private val mp = MaskPaints()
        private val dab = Dab(hardness, flow, spacing)
        private val figurePaint = Paint().apply { isAntiAlias = true }
        private var scratch: Bitmap? = null
        private val coverage by lazy(LazyThreadSafetyMode.NONE) { DabTile(dab.accumulates) }
        private var block: Bitmap? = null
        private val plain = tilePaint()
        private val rect = RectF()
        val src = Canvas()
        val keepDraft = keepPaint()
        val draft = blankMaskTile()
        val joinedHere by lazy(LazyThreadSafetyMode.NONE) { ByteArray(TILE * TILE) } // Recolor's Joined.at

        /** The source the draft lets through */
        fun under() = scratch ?: space.patchTile().also { scratch = it }

        /** The layer before the stroke from file px ([x], [y]) */
        fun render(into: Bitmap, x: Int, y: Int) = src.composite(into, x, y, base, w, h, mask, patch, mp)

        /** Dabs reaching [left]..[right] × [top]..[bottom] of [c] (ALPHA_8), [s] px per file px */
        private fun laid(c: Canvas, left: Int, top: Int, right: Int, bottom: Int, s: Float, dabs: DabRanges?) {
            if (edged != null) return c.drawTiles(edged.levels[0], edged.cols(0), 1f, plain, rect)
            if (dabs == null) return
            val ranges = dabs.bounds
            val rs = r * s
            if (dab.solid) {
                for (j in 0 until dabs.size step 2) for (i in ranges[j] until ranges[j + 1]) {
                    val x = xy[2 * i] * s
                    val y = xy[2 * i + 1] * s
                    if (x + rs > left && y + rs > top && x - rs < right && y - rs < bottom) dab.draw(c, x, y, rs)
                }
                return
            }
            val b = block ?: blankMaskTile().also { block = it }
            for (by in top until bottom step TILE) for (bx in left until right step TILE) {
                // Past the region the block stays clear: no dab is put there
                dab.visits(xy, ranges, dabs.size, s, rs, bx, by, minOf(TILE, right - bx), minOf(TILE, bottom - by), coverage)
                b.copyPixelsFromBuffer(ByteBuffer.wrap(coverage.alpha))
                c.drawBitmap(b, bx.toFloat(), by.toFloat(), null)
            }
        }

        /** Coverage into [into] (ALPHA_8) from file px ([x0], [y0]) */
        fun cover(into: Bitmap, x0: Int, y0: Int) {
            into.eraseColor(Color.TRANSPARENT)
            dc.setBitmap(into)
            dc.translate(-x0.toFloat(), -y0.toFloat())
            if (clip != null) dc.clipPath(clip) // whole-px rects: no AA needed
            val dabs = healingDabs ?: tileDabs?.get(y0 / TILE * cols + x0 / TILE)
            if (ms == 1f) laid(dc, x0, y0, x0 + into.width, y0 + into.height, 1f, dabs)
            else if (dabs != null) {
                // 1 px around: the stretch has no seams between tiles
                val ox = floor(x0 * ms).toInt() - 1
                val oy = floor(y0 * ms).toInt() - 1
                val mw = ceil((x0 + into.width) * ms).toInt() + 1 - ox
                val mh = ceil((y0 + into.height) * ms).toInt() + 1 - oy
                val m = coarse?.takeIf { it.width == mw && it.height == mh } ?: createBitmap(mw, mh, Bitmap.Config.ALPHA_8).also { coarse?.recycle(); coarse = it }
                m.eraseColor(Color.TRANSPARENT)
                cc.setBitmap(m)
                cc.translate(-ox.toFloat(), -oy.toFloat())
                laid(cc, ox, oy, ox + mw, oy + mh, ms, dabs)
                dc.drawBitmap(m, null, RectF(ox / ms, oy / ms, (ox + mw) / ms, (oy + mh) / ms), stretch)
            }
            if (figure != null) dc.withClip(0, 0, w, h) {
                concat(toFile)
                figure.draw(this, figurePaint)
            }
            if (feather != null) { dc.concat(toFile); feather.draw(dc, keep) }
        }

        /** The dabs onto [c] by [paint] */
        fun dabs(c: Canvas, x0: Int, y0: Int, paint: Paint) {
            cover(draft, x0, y0)
            c.drawBitmap(draft, x0.toFloat(), y0.toFloat(), paint)
        }

        fun recycle() { coarse?.recycle(); scratch?.recycle(); draft.recycle(); block?.recycle() }
    }
    val workers = arrayOfNulls<Worker>(WORKERS)
    fun worker(i: Int) = workers[i] ?: Worker().also { workers[i] = it }
    val filtered = if (blur > 0f) Blurred(w, h, blur, BLUR_EXACT) else filter?.invoke(w, h, toFile)

    return try {
        val first = worker(0)
        // A figure's or edge-aware dabs' reach may hold tiles they miss: only covered ones become patch tiles
        if (figure != null || edged != null && from?.heal != true) {
            val probe = blankMaskTile()
            val blank = blankMaskTile()
            for (k in touched.indices) if (touched[k]) { first.cover(probe, k % cols * TILE, k / cols * TILE); touched[k] = !probe.sameAs(blank) }
            probe.recycle()
            blank.recycle()
        }
        // A tile kept as it was stays out of the patch: no RAM, file or history weight. Contiguous: only px joined to the seeds, over the selection's bounds;
        // Highlights, Shadows: by the surroundings within them
        val rendered = { wk: Int, x: Int, y: Int -> worker(wk).run {
            under().also { if (filtered == null) render(it, x, y) else filtered.into(it, x, y, ::render) }
        } }
        val joined = recolor?.joined(area.fileRect(l), toFile, rendered)
        val around = relight?.takeIf { it.local }?.let { surroundings(area.fileRect(l), rendered) }
        fun adjusted(wk: Int, x: Int, y: Int, probe: Boolean): Bitmap? {
            val only = joined?.let {
                val bytes = worker(wk).joinedHere
                if (!it.at(x, y, bytes)) return null
                bytes
            }
            val under = rendered(wk, x, y)
            val dst = under.takeUnless { probe }
            val swapped = recolor?.swap(under, dst, only) == true
            val lit = relight?.adjust(under, dst, x, y, 1, around) == true
            return under.takeIf { !probe || swapped || lit }
        }
        if (tone == null && filtered == null && (recolor != null || relight != null)) {
            val at = touched.indices.filter { touched[it] }
            parallel(at.size) { wk, i ->
                val k = at[i]
                val x = k % cols * TILE
                val y = k / cols * TILE
                touched[k] = adjusted(wk, x, y, probe = true) != null
            }
        }
        val heal = if (from?.heal == true) (healed(w, h, rects, ms, touched, first::cover, first::render) ?: return null) else null
        val toPatch = BooleanArray(touched.size) { touched[it] && (paints || patched?.get(it) != null) }
        val toMask = BooleanArray(touched.size) { touched[it] && base != null && patched?.get(it) == null }
        if (toPatch.none { it } && toMask.none { it }) return null
        val a = (opacity * 255).roundToInt()
        // onMask: e + (1 − e)·opacity·stroke
        val onPatch = Paint().apply { ink?.applyTo(this); alpha = a; if (!paints) xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
        val onMask = Paint().apply { alpha = a }
        val fromFile = if (tone != null || recolor != null || relight != null || filtered is DetailFilter) l.fileToCanvas() else null
        val replace = tilePaint().apply { blendMode = BlendMode.SRC }
        val takeOut = Paint().apply { alpha = a; xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
        val addIn = tilePaint().apply { alpha = a; xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
        val copy = tilePaint()
        val cut = tilePaint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
        val p = if (toPatch.none { it }) patch else patch.edited(patchId, w, h, toPatch) { wk, old, x0, y0 ->
            val v = worker(wk)
            tileDrawn(old, {
                space.patchTile().also { t ->
                    if (base != null) Canvas(t).run {
                        drawBitmap(base, -x0.toFloat(), -y0.toFloat(), copy)
                        erased?.get(y0 / TILE * cols + x0 / TILE)?.let { drawBitmap(it, 0f, 0f, cut) }
                    }
                }
            }, x0, y0, w, h) {
                when {
                    heal != null -> Unit
                    fromFile != null -> {
                        val under = adjusted(wk, x0, y0, probe = false) ?: return@tileDrawn
                        if (area == null && tone == null) it.drawBitmap(under, x0.toFloat(), y0.toFloat(), replace)
                        else it.replaceSelected(area, toFile, fromFile, tone) { c -> c.drawBitmap(under, x0.toFloat(), y0.toFloat(), copy) }
                    }
                    from != null || filtered != null -> {
                        val under = if (from == null) rendered(wk, x0, y0)
                            else v.under().also { u -> v.render(u, x0 + from.dx, y0 + from.dy) }
                        // Skia's software canvas draws an ALPHA_8 bitmap as coverage (DST_IN keeps everything): the draft goes in as a shader over a rect
                        v.cover(v.draft, x0, y0)
                        v.keepDraft.shader = BitmapShader(v.draft, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                        v.src.setBitmap(under)
                        v.src.drawRect(0f, 0f, TILE.toFloat(), TILE.toFloat(), v.keepDraft)
                        if (from == null) it.drawBitmap(v.draft, x0.toFloat(), y0.toFloat(), takeOut)
                        it.drawBitmap(under, x0.toFloat(), y0.toFloat(), if (from == null) addIn else onPatch)
                    }
                    else -> v.dabs(it, x0, y0, onPatch)
                }
            }.also { heal?.into(it, x0, y0, a) }
        }
        val m = if (toMask.none { it }) mask else mask.edited(maskId, w, h, toMask) { wk, old, x0, y0 ->
            if (paints) cutOut else tileDrawn(old, ::blankMaskTile, x0, y0, w, h) { worker(wk).dabs(it, x0, y0, onMask) }
        }
        m to p
    } finally { workers.forEach { it?.recycle() }; edged?.recycle() }
}

/** A [select] stroke joined to [base] on whole px: those its dabs hold at least half — whose centers they hold; [edges] — each dab cut to its center's area of
[cut]. Off the main thread */
fun Stroke.selected(cw: Int, ch: Int, base: Selection?, cut: EdgePx?): Selection? {
    val combine = select ?: return base
    val b = RectF()
    for (i in 0 until xy.size / 2) b.union(xy[2 * i] - r, xy[2 * i + 1] - r, xy[2 * i] + r, xy[2 * i + 1] + r)
    val at = Rect(floor(b.left).toInt(), floor(b.top).toInt(), ceil(b.right).toInt(), ceil(b.bottom).toInt())
    // Off the canvas: a new shape deselects, a joined one changes nothing
    if (!at.intersect(0, 0, cw, ch)) return if (combine == Region.Op.REPLACE) null else base
    val cover = createBitmap(at.width(), at.height(), Bitmap.Config.ALPHA_8)
    Canvas(cover).run {
        translate(-at.left.toFloat(), -at.top.toFloat())
        if (edges != null && cut?.layer?.hasImage == true) {
            val t = edgeCover(cw, ch, cut.space, cut.renderer(Matrix(), 1f), xy, r, Dab(hardness, flow), edges)
            drawTiles(t.levels[0], t.cols(0), 1f, tilePaint(), RectF())
            t.recycle()
        } else {
            val p = Paint().apply { isAntiAlias = false }
            for (i in 0 until xy.size / 2) drawCircle(xy[2 * i], xy[2 * i + 1], r, p)
        }
    }
    val drawn = cover.alphaRegion(at.left, at.top, HELD)
    cover.recycle()
    return Region(base?.region ?: Region()).apply { op(drawn, combine) }.toSelection()
}
