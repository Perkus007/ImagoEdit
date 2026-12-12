package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.withClip
import androidx.core.graphics.withMatrix
import androidx.core.graphics.withTranslation
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.ANGLES
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.Cast
import com.perkus.imagoedit.data.CastShape
import com.perkus.imagoedit.data.Figure
import com.perkus.imagoedit.data.FilterOn
import com.perkus.imagoedit.data.FloatOption
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.LayerOverlay
import com.perkus.imagoedit.data.MAX_OFFSET
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.MAX_PCT
import com.perkus.imagoedit.data.PERCENT
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.Stroke
import com.perkus.imagoedit.data.TILE
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.WORKERS
import com.perkus.imagoedit.data.angleVector
import com.perkus.imagoedit.data.asPath
import com.perkus.imagoedit.data.blurReach
import com.perkus.imagoedit.data.blurSigma
import com.perkus.imagoedit.data.built
import com.perkus.imagoedit.data.canvasToFile
import com.perkus.imagoedit.data.cast
import com.perkus.imagoedit.data.castFilter
import com.perkus.imagoedit.data.castSigma
import com.perkus.imagoedit.data.drawTiles
import com.perkus.imagoedit.data.fileH
import com.perkus.imagoedit.data.fileRect
import com.perkus.imagoedit.data.fileToCanvas
import com.perkus.imagoedit.data.fileW
import com.perkus.imagoedit.data.gaussian
import com.perkus.imagoedit.data.glowGain
import com.perkus.imagoedit.data.hasImage
import com.perkus.imagoedit.data.levelCount
import com.perkus.imagoedit.data.parallel
import com.perkus.imagoedit.data.patchTile
import com.perkus.imagoedit.data.renderer
import com.perkus.imagoedit.data.replaceSelected
import com.perkus.imagoedit.data.room
import com.perkus.imagoedit.data.sampleTile
import com.perkus.imagoedit.data.streak
import com.perkus.imagoedit.data.streakLength
import com.perkus.imagoedit.data.tilePaint
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

internal sealed class Effect(val title: Int, val image: Int) {
    sealed class Filter(title: Int, image: Int) : Effect(title, image)

    data object GaussianBlur : Filter(R.string.effect_gaussian_blur, R.drawable.effect_gaussian_blur)
    data object MotionBlur : Filter(R.string.effect_motion_blur, R.drawable.effect_motion_blur)
    data object ReplaceColor : Effect(R.string.correction_replace_color, R.drawable.correction_replace_color)
    data object Shadow : Filter(R.string.effect_shadow, R.drawable.effect_shadow)
    data object Glow : Filter(R.string.effect_glow, R.drawable.effect_glow)
}

internal sealed interface EffectState : StrokeTool, LayerOverlay, BackgroundPreview

private const val GLOW_COLOR = 0xFFFFE066.toInt()
private val BLUR_PERCENT = 0f..MAX_PCT.toFloat()

/** Persisted at once */
@Stable
class EffectOptions(settings: AppSettings) {
    val blur = FloatOption(settings, "effect.blur.percent", BLUR_PERCENT, settings.int("effect.blur", 20).toFloat())
    val motion = FloatOption(settings, "effect.motion.percent", BLUR_PERCENT, settings.int("effect.motion", 30).toFloat())
    val motionAngle = IntOption(settings, "effect.motion.angle", ANGLES, 0)
    val shadowAngle = IntOption(settings, "effect.shadow.angle", ANGLES, 45)
    val shadowOffset = IntOption(settings, "effect.shadow.offset", 0..MAX_OFFSET, 10)
    val shadowBlur = IntOption(settings, "effect.shadow.blur", PERCENT, 20)
    val shadowOpacity = IntOption(settings, "effect.shadow.opacity", 0..MAX_OPACITY, 60)
    val shadowColor = ColorOptions(settings, "effect.shadow.color", android.graphics.Color.BLACK)
    val glowBlur = IntOption(settings, "effect.glow.blur", PERCENT, 25)
    val glowIntensity = IntOption(settings, "effect.glow.intensity", PERCENT, 50)
    val glowOpacity = IntOption(settings, "effect.glow.opacity", 0..MAX_OPACITY, MAX_OPACITY)
    val glowColor = ColorOptions(settings, "effect.glow.color", GLOW_COLOR)
    val glowInside = BoolOption(settings, "effect.glow.inside", false)
}

/** Blurs preview the bake's raster, with a whole-area frame and visible detail tiles. Shadow and Glow preview the selected shape and cast it while drawing. */
@Stable
internal class FilterEffectState(
    val kind: Effect.Filter, target: Drawn, val options: EffectOptions, private val sel: Selection?, private val cw: Int, private val ch: Int
) : RasterPreview(target), EffectState {
    private val side = sqrt(cw.toFloat() * ch)
    private val casts = kind == Effect.Shadow || kind == Effect.Glow
    private val glowInside get() = kind == Effect.Glow && options.glowInside.value

    /** File px sampled for Shadow and Glow. */
    private val region = if (!casts) Rect() else Rect(own).run {
        val margin = blurReach(castSigma(MAX_PCT, side)) + (if (kind == Effect.Shadow) MAX_OFFSET else 0)
        inset(-margin, -margin)
        if (!intersect(0, 0, cw, ch)) setEmpty()
        union(own)
        if (!intersect(-margin, -margin, cw + margin, ch + margin)) setEmpty()
        Rect().also { RectF(this).apply { toFile.mapRect(this) }.round(it) }
    }
    private val n = previewLevel(region)
    private val rw = (region.width() + (1 shl n) - 1) shr n
    private val rh = (region.height() + (1 shl n) - 1) shr n
    private val cols = (rw + TILE - 1) / TILE
    private val rows = (rh + TILE - 1) / TILE

    /** Canvas px → the preview's */
    private val toRaster = Matrix(toFile).apply {
        postTranslate(-region.left.toFloat(), -region.top.toFloat())
        postScale(1f / (1 shl n), 1f / (1 shl n))
    }

    private class CastFrame(val main: PreviewTiles, val inner: PreviewTiles?, val contour: Boolean) {
        fun recycle() { main.recycle(); inner?.recycle() }
    }
    private var shown by mutableStateOf<CastFrame?>(null)
    private val view = MutableStateFlow<PreviewRegion?>(null)
    private class BlurFrame(val grid: PreviewTiles, val toLayer: Matrix, val lastLevel: Int) {
        fun hasLevel(n: Int) = (minOf(n, lastLevel) - grid.at.level) in grid.px.levels.indices
    }
    private var overview by mutableStateOf<BlurFrame?>(null)
    private var blurred by mutableStateOf<BlurFrame?>(null)
    private val seen = Rect()

    override val shows get() = source.hasImage && (if (casts) shown != null else overview != null && setting().first > 0f)

    private fun Reader.draw(base: Array<Bitmap?>, bitmap: Bitmap, x: Int, y: Int) {
        bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
        canvas.setBitmap(bitmap)
        canvas.translate(-x.toFloat(), -y.toFloat())
        canvas.drawTiles(base, cols, 1f, copy, bounds)
    }

    private val copy = tilePaint() // workers' only
    private val replace = tilePaint().apply { blendMode = BlendMode.SRC }
    private val tinted = tilePaint()
    private val tintedInside = tilePaint().apply { blendMode = BlendMode.SRC_ATOP }
    private var tint: Pair<Int, Float>? = null // tinted's color and gain
    private val cell = RectF()
    private val clip = RectF(region)

    private fun color() = (if (kind == Effect.Shadow) options.shadowColor else options.glowColor).value.toArgb()

    private fun opacity() = (if (kind == Effect.Shadow) options.shadowOpacity else options.glowOpacity).value / MAX_OPACITY.toFloat()

    private fun glowStrength() = if (kind == Effect.Glow) glowGain(options.glowIntensity.value) else null

    /** Shadow's offset, canvas px */
    private fun shift() = if (kind != Effect.Shadow) floatArrayOf(0f, 0f) else angleVector(options.shadowAngle.value).also { it[0] *= options.shadowOffset.value; it[1] *= options.shadowOffset.value }

    /** σ or streak length in canvas px, and the streak angle. */
    private fun setting() = when (kind) {
        Effect.GaussianBlur -> blurSigma(options.blur.value, side) to 0
        Effect.MotionBlur -> streakLength(options.motion.value, side) to options.motionAngle.value
        Effect.Shadow -> castSigma(options.shadowBlur.value, side) to 0
        Effect.Glow -> castSigma(options.glowBlur.value, side) to 0
    }

    /** ✓; null — nothing to change */
    override fun stroke(): Stroke? {
        if (!source.hasImage) return null
        val [spread, angle] = setting()
        if (!casts && spread <= 0f) return null
        val f: FilterOn
        val reach: Rect
        when (kind) {
            Effect.GaussianBlur -> {
                f = gaussian(spread)
                reach = Rect(own).apply { blurReach(spread).let { inset(-it, -it) } }
            }
            Effect.MotionBlur -> {
                f = streak(angle, spread)
                reach = Rect(own).apply { (ceil(spread / 2).toInt() + 1).let { inset(-it, -it) } }
            }
            Effect.Shadow, Effect.Glow -> {
                val opacity = opacity()
                val gain = glowStrength()
                if (opacity <= 0f || gain == 0f) return null
                val shape = Rect(own).takeIf { sel == null || it.intersect(sel.reach.bounds) } ?: return null
                val d = shift()
                f = Cast(spread, d[0], d[1], color(), opacity, gain, sel, glowInside)::filter
                reach = shape.apply { offset(d[0].roundToInt(), d[1].roundToInt()); blurReach(spread).let { inset(-it, -it) } }
            }
        }
        return Stroke(layer, source.file, null, area = sel.takeUnless { casts }, figure = Figure(reach.asPath()), filter = f)
    }

    override suspend fun renderPreview() {
        if (casts && region.isEmpty) return
        var base: Array<Bitmap?>? = null
        var next: CastFrame? = null
        try {
            if (!casts) return previewBlurs()
            val b = withContext(Dispatchers.Default) { sampled().also { base = it } }
            var previous: Pair<Pair<Float, Boolean>, CastShape>? = null
            snapshotFlow {
                val sigma = setting().first
                (sigma to (glowInside && sigma > 0f)) to glowStrength()
            }.conflate().collect { [settings, glowGain] ->
                withContext(Dispatchers.Default) {
                    val [sigma, inside] = settings
                    val shape = previous?.takeIf { it.first == settings }?.second ?: CastShape(rw, rh, toRaster, sigma, sel, inside).also {
                        previous = settings to it
                    }
                    next = made(shape, glowGain, b)
                }
                val old = shown
                shown = next
                next = null
                old?.recycle()
            }
        } finally {
            next?.recycle()
            val g = shown
            shown = null
            g?.recycle()
            base?.forEach { it?.recycle() }
            val whole = overview
            overview = null
            whole?.grid?.recycle()
            val frame = blurred
            blurred = null
            frame?.grid?.recycle()
        }
    }

    private fun sampled(): Array<Bitmap?> {
        val tiles = arrayOfNulls<Bitmap>(cols * rows)
        parallel(tiles.size) { worker, index ->
            tiles[index] = reader(worker).sample(index % cols * TILE, index / cols * TILE, n, region)
        }
        return tiles
    }

    /** Cast masks and their smaller copies, built off the main thread. */
    private fun made(shape: CastShape, glowGain: Float?, base: Array<Bitmap?>): CastFrame {
        val out = arrayOfNulls<Bitmap>(base.size)
        val interior = if (shape.inner && !shape.contour) arrayOfNulls<Bitmap>(base.size) else null
        fun grid(tiles: Array<Bitmap?>) = built("", rw, rh, tiles)?.let { PreviewTiles(PreviewRegion(region, n), it, region.left.toFloat(), region.top.toFloat()) }
        var main: PreviewTiles? = null
        try {
            parallel(out.size) { wk, k ->
                val d = reader(wk)
                val x = k % cols * TILE
                val y = k / cols * TILE
                val b = patchTile(src)
                out[k] = b
                val insideTile = d.px.takeIf { interior != null }
                val covered = shape.into(b, insideTile, x, y, glowGain) { px, left, top -> d.draw(base, px, left, top) }
                if (interior != null && covered) {
                    interior[k] = d.px.copy(Bitmap.Config.ARGB_8888, true) ?: throw OutOfMemoryError()
                }
            }
            main = checkNotNull(grid(out))
            return CastFrame(main, interior?.let(::grid), shape.contour)
        } catch (e: Throwable) {
            if (main != null) main.recycle() else out.forEach { it?.recycle() }
            interior?.forEach { it?.recycle() }
            throw e
        }
    }

    private suspend fun previewBlurs() = snapshotFlow(::stroke).collectLatest { s ->
        suspend fun render(v: PreviewRegion?, publish: (BlurFrame?) -> Unit) {
            var next: BlurFrame? = null
            try {
                if (s != null) withContext(Dispatchers.Default) { next = blurGrid(s, v) }
                publish(next)
                next = null
            } finally { next?.grid?.recycle() }
        }

        render(null) { whole ->
            val old = overview
            val detail = blurred
            overview = whole
            blurred = null
            old?.grid?.recycle()
            detail?.grid?.recycle()
        }
        val whole = overview ?: return@collectLatest
        var completed: PreviewRegion? = null
        view.collectLatest { v ->
            if (v != null && !whole.hasLevel(v.level) && completed != v) render(v) { detail ->
                val old = blurred
                blurred = detail
                completed = v
                old?.grid?.recycle()
            }
        }
    }

    /** [v] is in canvas px; null covers the affected canvas. Both start with the bake's full-size tiles. */
    private suspend fun blurGrid(s: Stroke, v: PreviewRegion?): BlurFrame? {
        val ctx = currentCoroutineContext()
        val grown = s.room(source, cw, ch)
        val raster = grown?.let { source.copy(x = it.left, y = it.top, w = it.width(), h = it.height(), orient = 0) } ?: source
        val w = raster.fileW
        val h = raster.fileH
        val m = raster.canvasToFile()
        val back = raster.fileToCanvas()
        val bounds = Rect().also { RectF(v?.rect ?: Rect(0, 0, cw, ch)).apply { m.mapRect(this) }.round(it) }
        val selected = sel.fileRect(raster)
        if (!bounds.intersect(selected)) return null
        val lastLevel = levelCount(w, h) - 1
        val n = minOf(v?.level ?: previewLevel(bounds), lastLevel)
        val side = TILE shl n
        val tx = bounds.left / side
        val ty = bounds.top / side
        val cols = (bounds.right - 1) / side - tx + 1
        val rows = (bounds.bottom - 1) / side - ty + 1
        bounds.set(tx * side, ty * side, minOf(w, (tx + cols) * side), minOf(h, (ty + rows) * side))
        val tiles = arrayOfNulls<Bitmap>(cols * rows)
        val filter = checkNotNull(s.filter)(w, h, m)
        val renders = Array(minOf(WORKERS, tiles.size)) { source.renderer(src, srcMask, srcPatch, 1f, m.takeIf { grown != null }) }
        try {
            parallel(tiles.size) { wk, k ->
                val d = reader(wk)
                val render = renders[wk]
                while (d.levels.size <= n) d.levels.add(ByteArray(d.levels.first().size))
                val tile = patchTile(src)
                tiles[k] = tile
                tile.sampleTile(w, h, n, tx + k % cols, ty + k / cols, d.levels) { dst, x, y ->
                    ctx.ensureActive()
                    if (sel == null) filter.into(dst, x, y, render)
                    else {
                        render(dst, x, y)
                        if (selected.intersects(x, y, x + TILE, y + TILE)) {
                            filter.into(d.px, x, y, render)
                            d.canvas.setBitmap(dst)
                            d.canvas.translate(-x.toFloat(), -y.toFloat())
                            d.canvas.replaceSelected(sel, m, back, null) { c -> c.drawBitmap(d.px, x.toFloat(), y.toFloat(), copy) }
                        }
                    }
                }
            }
            val unit = 1 shl n
            val width = (bounds.width() + unit - 1) / unit
            val height = (bounds.height() + unit - 1) / unit
            val px = if (v == null && bounds.left == 0 && bounds.top == 0 && bounds.right == w && bounds.bottom == h)
                checkNotNull(built("", width, height, tiles))
            else Tiles("", width, height, listOf(tiles))
            val grid = PreviewTiles(PreviewRegion(bounds, n), px, bounds.left.toFloat(), bounds.top.toFloat())
            return BlurFrame(grid, Matrix(back).apply { postConcat(toFile) }, lastLevel)
        } catch (e: Throwable) {
            tiles.forEach { it?.recycle() }
            throw e
        }
    }

    private fun drawBlur(c: Canvas, filter: Boolean, n: Int) {
        val whole = overview ?: return
        val saved = c.save()
        val visible = try {
            c.concat(toFile)
            c.getClipBounds(seen) && seen.intersect(0, 0, cw, ch)
        } finally {
            c.restoreToCount(saved)
        }
        if (!visible) { view.value = null; return }
        fun draw(frame: BlurFrame) {
            c.withMatrix(frame.toLayer) {
                clipRect(frame.grid.at.rect)
                frame.grid.draw(this, replace, filter, cell, n)
            }
        }
        draw(whole)
        if (whole.hasLevel(n)) { view.value = null; return }
        val last = view.value
        if (last == null || last.level != n || !last.rect.contains(seen)) {
            seen.inset(-seen.width() / 8 - 1, -seen.height() / 8 - 1)
            view.value = PreviewRegion(Rect(seen), n)
        }
        blurred?.let { draw(it) }
    }

    override fun draw(c: Canvas, l: Layer, filter: Boolean, bmp: Bitmap?, mask: LayerMask?, patch: Tiles?, k: Float, level: Int, source: Bitmap?) {
        if (!casts) return drawBlur(c, filter, level)
        val g = shown ?: return
        val opacity = opacity()
        if (opacity <= 0f || glowStrength() == 0f) return
        val t = color() to opacity
        if (t != tint) {
            val colorFilter = castFilter(t.first, t.second)
            tinted.colorFilter = colorFilter
            tintedInside.colorFilter = colorFilter
            tint = t
        }
        if (glowInside) g.inner?.let { inner ->
            c.withClip(clip) { inner.draw(this, tintedInside, filter, cell, level) }
        }
        val d = shift().also { toFile.mapVectors(it) }
        c.cast(sel, toFile, g.contour) { u ->
            u.withTranslation(d[0], d[1]) {
                clipRect(clip)
                g.main.draw(this, tinted, filter, cell, level)
            }
        }
    }
}
