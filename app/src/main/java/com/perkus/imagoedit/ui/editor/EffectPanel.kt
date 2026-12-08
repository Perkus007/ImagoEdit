package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.ANGLES
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.Cast
import com.perkus.imagoedit.data.CastShape
import com.perkus.imagoedit.data.Effect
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
import com.perkus.imagoedit.data.MaskPaints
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
import com.perkus.imagoedit.data.composite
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
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.Bounds
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.TranslucentGray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val PREVIEW_PX = 1 shl 22 // px превью всей области: ≈ экран
private const val TICK_STEP = 15 // °, риски круга
private const val KNOB_IN = 0.55f // кружок ручки, доля её радиуса
private const val GLOW_COLOR = 0xFFFFE066.toInt()
private val BTN = 32.dp // = ToolBtn
private val DIAL_R = 48.dp // круг с рисками
private val NEAR = 32.dp // от круга: дальше — шаг 10°
private val FAR = 96.dp // от круга: дальше — шаг 45°
private val DIAL_BG = Color(0xE61C1C1C)
private val MOTION_LABELS = listOf(R.string.angle, R.string.tool_blur)
private val SHADOW_LABELS = listOf(R.string.angle, R.string.tool_blur, R.string.offset, R.string.opacity)
private val GLOW_LABELS = listOf(R.string.tool_blur, R.string.intensity)
private val BLUR_PERCENT = 0f..MAX_PCT.toFloat()

private fun previewLevel(area: Rect) = if (area.isEmpty) 0 else maxOf(0, ceil(log2(area.width().toFloat() * area.height() / PREVIEW_PX) / 2).toInt())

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
    val glowColor = ColorOptions(settings, "effect.glow.color", GLOW_COLOR)
    val glowInside = BoolOption(settings, "effect.glow.inside", false)
}

/** Blurs preview the bake's raster, with a whole-area frame and visible detail tiles. Shadow and Glow preview the selected shape and cast it while drawing. */
@Stable
class EffectTool(val kind: Effect, l: Layer, val o: EffectOptions, private val sel: Selection?, private val src: Bitmap?, private val srcMask: LayerMask?,
    private val srcPatch: Tiles?, private val cw: Int, private val ch: Int) : LayerOverlay {
    private val source = l
    override val layer = l.id
    private val file = l.file
    private val bakes = l.hasImage
    private val fw = l.fileW
    private val fh = l.fileH
    private val own = Rect(l.x, l.y, l.x + l.w, l.y + l.h)
    private val side = sqrt(cw.toFloat() * ch)
    private val toFile = l.canvasToFile()
    private val casts = kind == Effect.Shadow || kind == Effect.Glow
    private val glowInside get() = kind == Effect.Glow && o.glowInside.value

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

    private class CastFrame(val main: Grid, val inner: Grid?, val contour: Boolean) {
        fun recycle() { main.recycle(); inner?.recycle() }
    }
    private var shown by mutableStateOf<CastFrame?>(null)
    private val view = MutableStateFlow<Spot?>(null)
    private class BlurFrame(val grid: Grid, val toLayer: Matrix, val lastLevel: Int) {
        fun hasLevel(n: Int) = (minOf(n, lastLevel) - grid.at.n) in grid.px.levels.indices
    }
    private var overview by mutableStateOf<BlurFrame?>(null)
    private var blurred by mutableStateOf<BlurFrame?>(null)
    private val seen = Rect()

    override val shows get() = bakes && (if (casts) shown != null else overview != null && setting().first > 0f)

    /** A worker's scratch (see parallel) */
    private inner class Reader {
        val c = Canvas()
        val mp = MaskPaints()
        val px = patchTile(src)
        val raw = ByteArray(4 * TILE * TILE)
        val out = ByteArray(4 * TILE * TILE)
        val levels = mutableListOf(raw, out)
        val r = RectF()

        /** The preview's raster [base] from ([x], [y]) into [b] */
        fun draw(base: Array<Bitmap?>, b: Bitmap, x: Int, y: Int) {
            b.eraseColor(android.graphics.Color.TRANSPARENT)
            c.setBitmap(b)
            c.translate(-x.toFloat(), -y.toFloat())
            c.drawTiles(base, cols, 1f, copy, r)
        }
    }

    private val readers = arrayOfNulls<Reader>(WORKERS)

    private fun reader(wk: Int) = readers[wk] ?: Reader().also { readers[wk] = it }

    private val copy = tilePaint() // workers' only
    private val replace = tilePaint().apply { blendMode = BlendMode.SRC }
    private val tinted = tilePaint()
    private val tintedInside = tilePaint().apply { blendMode = BlendMode.SRC_ATOP }
    private var tint: Pair<Int, Float>? = null // tinted's color and gain
    private val cell = RectF()
    private val clip = RectF(region)

    private fun color() = (if (kind == Effect.Shadow) o.shadowColor else o.glowColor).value.toArgb()

    private fun gain() = if (kind == Effect.Shadow) o.shadowOpacity.value / MAX_OPACITY.toFloat() else glowGain(o.glowIntensity.value)

    /** Shadow's offset, canvas px */
    private fun shift() = if (kind != Effect.Shadow) floatArrayOf(0f, 0f) else angleVector(o.shadowAngle.value).also { it[0] *= o.shadowOffset.value; it[1] *= o.shadowOffset.value }

    /** σ or streak length in canvas px, and the streak angle. */
    private fun setting() = when (kind) {
        Effect.GaussianBlur -> blurSigma(o.blur.value, side) to 0
        Effect.MotionBlur -> streakLength(o.motion.value, side) to o.motionAngle.value
        Effect.Shadow -> castSigma(o.shadowBlur.value, side) to 0
        else -> castSigma(o.glowBlur.value, side) to 0
    }

    /** ✓; null — nothing to change */
    fun stroke(): Stroke? {
        if (!bakes) return null
        val (spread, angle) = setting()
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
            else -> {
                val g = gain().takeIf { it > 0f } ?: return null
                val shape = Rect(own).takeIf { sel == null || it.intersect(sel.reach.bounds) } ?: return null
                val d = shift()
                f = Cast(spread, d[0], d[1], color(), g, sel, glowInside, kind == Effect.Glow)::filter
                reach = shape.apply { offset(d[0].roundToInt(), d[1].roundToInt()); blurReach(spread).let { inset(-it, -it) } }
            }
        }
        return Stroke(layer, file, null, area = sel.takeUnless { casts }, figure = Figure(reach.asPath()), filter = f)
    }

    suspend fun preview() {
        if (!bakes || (casts && region.isEmpty)) return
        var base: Array<Bitmap?>? = null
        var next: CastFrame? = null
        try {
            if (!casts) return previewBlurs()
            val b = withContext(Dispatchers.Default) { sampled().also { base = it } }
            var previous: Pair<Pair<Float, Boolean>, CastShape>? = null
            snapshotFlow {
                val sigma = setting().first
                val glowGain = if (kind == Effect.Glow) gain() else null
                (sigma to (glowInside && sigma > 0f)) to glowGain
            }.conflate().collect { (settings, glowGain) ->
                withContext(Dispatchers.Default) {
                    val (sigma, inside) = settings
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
            readers.forEach { it?.px?.recycle() }
            readers.fill(null)
        }
    }

    /** The layer's px over region at the preview's level: each tile's TILE² blocks at full size, averaged; transparent past the layer. Off the main thread */
    private fun sampled(): Array<Bitmap?> {
        val m = 1 shl n
        val tiles = arrayOfNulls<Bitmap>(cols * rows)
        parallel(tiles.size) { wk, k ->
            val d = reader(wk)
            val tx = k % cols * TILE
            val ty = k / cols * TILE
            d.out.fill(0)
            for (j in 0 until m * m) {
                val x = region.left + (tx shl n) + j % m * TILE
                val y = region.top + (ty shl n) + j / m * TILE
                if (x >= region.right || y >= region.bottom || x >= fw || y >= fh || x + TILE <= 0 || y + TILE <= 0) continue
                d.c.composite(d.px, x, y, src, fw, fh, srcMask, srcPatch, d.mp)
                d.px.copyPixelsToBuffer(ByteBuffer.wrap(d.raw))
                d.raw.shrinkInto(n, d.out, j % m * (TILE shr n), j / m * (TILE shr n))
            }
            tiles[k] = patchTile(src).apply { copyPixelsFromBuffer(ByteBuffer.wrap(d.out)) }
        }
        return tiles
    }

    /** Cast masks and their smaller copies, built off the main thread. */
    private fun made(shape: CastShape, glowGain: Float?, base: Array<Bitmap?>): CastFrame {
        val out = arrayOfNulls<Bitmap>(base.size)
        val interior = if (shape.inner && !shape.contour) arrayOfNulls<Bitmap>(base.size) else null
        fun grid(tiles: Array<Bitmap?>) = built("", rw, rh, tiles)?.let { Grid(Spot(region, n), it, region.left.toFloat(), region.top.toFloat()) }
        var main: Grid? = null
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
        suspend fun render(v: Spot?, publish: (BlurFrame?) -> Unit) {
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
        var completed: Spot? = null
        view.collectLatest { v ->
            if (v != null && !whole.hasLevel(v.n) && completed != v) render(v) { detail ->
                val old = blurred
                blurred = detail
                completed = v
                old?.grid?.recycle()
            }
        }
    }

    /** [v] is in canvas px; null covers the affected canvas. Both start with the bake's full-size tiles. */
    private suspend fun blurGrid(s: Stroke, v: Spot?): BlurFrame? {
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
        val n = minOf(v?.n ?: previewLevel(bounds), lastLevel)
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
                while (d.levels.size <= n) d.levels.add(ByteArray(d.raw.size))
                val tile = patchTile(src)
                tiles[k] = tile
                tile.sampleTile(w, h, n, tx + k % cols, ty + k / cols, d.levels) { dst, x, y ->
                    ctx.ensureActive()
                    if (sel == null) filter.into(dst, x, y, render)
                    else {
                        render(dst, x, y)
                        if (selected.intersects(x, y, x + TILE, y + TILE)) {
                            filter.into(d.px, x, y, render)
                            d.c.setBitmap(dst)
                            d.c.translate(-x.toFloat(), -y.toFloat())
                            d.c.replaceSelected(sel, m, back, null) { c -> c.drawBitmap(d.px, x.toFloat(), y.toFloat(), copy) }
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
            val grid = Grid(Spot(bounds, n), px, bounds.left.toFloat(), bounds.top.toFloat())
            return BlurFrame(grid, Matrix(back).apply { postConcat(toFile) }, lastLevel)
        } catch (e: Throwable) {
            tiles.forEach { it?.recycle() }
            throw e
        }
    }

    private fun drawBlur(c: Canvas, filter: Boolean, n: Int) {
        val whole = overview ?: return
        c.save()
        c.concat(toFile)
        val visible = c.getClipBounds(seen) && seen.intersect(0, 0, cw, ch)
        c.restore()
        if (!visible) { view.value = null; return }
        fun draw(frame: BlurFrame) {
            c.save()
            c.concat(frame.toLayer)
            c.clipRect(frame.grid.at.rect)
            frame.grid.draw(c, replace, filter, cell, n)
            c.restore()
        }
        draw(whole)
        if (whole.hasLevel(n)) { view.value = null; return }
        val last = view.value
        if (last == null || last.n != n || !last.rect.contains(seen)) {
            seen.inset(-seen.width() / 8 - 1, -seen.height() / 8 - 1)
            view.value = Spot(Rect(seen), n)
        }
        blurred?.let { draw(it) }
    }

    override fun draw(c: Canvas, l: Layer, filter: Boolean, bmp: Bitmap?, mask: LayerMask?, patch: Tiles?, k: Float, level: Int, source: Bitmap?) {
        if (!casts) return drawBlur(c, filter, level)
        val g = shown ?: return
        val gain = gain()
        if (gain <= 0f) return
        val t = color() to (if (kind == Effect.Glow) 1f else gain)
        if (t != tint) {
            val colorFilter = castFilter(t.first, t.second)
            tinted.colorFilter = colorFilter
            tintedInside.colorFilter = colorFilter
            tint = t
        }
        if (glowInside) g.inner?.let {
            c.save()
            c.clipRect(clip)
            it.draw(c, tintedInside, filter, cell, level)
            c.restore()
        }
        val d = shift().also { toFile.mapVectors(it) }
        c.cast(sel, toFile, g.contour) { u -> u.save(); u.translate(d[0], d[1]); u.clipRect(clip); g.main.draw(u, tinted, filter, cell, level); u.restore() }
    }
}

/** Runs [s]'s preview; its panel, away while the color panel is open; the angle dial over it while the knob is held */
@Composable
fun EffectOverlay(s: EffectTool, picture: PipetteSource, open: ToolPopup?, onPopup: (OpenPopup?) -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) {
    LaunchedEffect(s) { s.preview() }
    val dial = remember { AngleDial() }
    Box(Modifier.fillMaxSize().onGloballyPositioned { dial.origin = it.positionInWindow() }) {
        val away = open == ToolPopup.Color
        val shown = remember { MutableTransitionState(false) }
        LaunchedEffect(away) { shown.targetState = !away }
        AnimatedVisibility(shown, Modifier.align(Alignment.BottomCenter), PANEL_IN, PANEL_OUT) {
            val w = Modifier.width(IntrinsicSize.Max) // = коррекции
            when (s.kind) {
                Effect.GaussianBlur -> GaussianPanel(s.o, w, onCancel, onConfirm)
                Effect.MotionBlur -> MotionPanel(s.o, dial, w, onCancel, onConfirm)
                Effect.Shadow -> ShadowPanel(s.o, dial, picture, onPopup, w, onCancel, onConfirm)
                else -> GlowPanel(s.o, picture, onPopup, w, onCancel, onConfirm)
            }
        }
        DialOverlay(dial)
    }
}

/** Blur, Cancel, ✓ */
@Composable
private fun GaussianPanel(o: EffectOptions, modifier: Modifier, onCancel: () -> Unit, onConfirm: () -> Unit) = BottomPanel(false, null, modifier, buttons = {
    EffectSlider(R.string.tool_blur, listOf(R.string.tool_blur), o.blur)
    ConfirmButtons(onCancel, onConfirm)
}) {}

/** Row 1: angle, Cancel, ✓; row 2: blur */
@Composable
private fun MotionPanel(o: EffectOptions, dial: AngleDial, modifier: Modifier, onCancel: () -> Unit, onConfirm: () -> Unit) = BottomPanel(false, null, modifier, buttons = {
    AngleRow(o.motionAngle, MOTION_LABELS, dial)
    Spacer(Modifier.weight(1f))
    ConfirmButtons(onCancel, onConfirm)
}, more = { EffectSlider(R.string.tool_blur, MOTION_LABELS, o.motion) }) {}

/** Two pages, the arrows turn them. Row 1: angle and color | offset; ↑, ✓. Row 2: blur | opacity; ↓, Cancel */
@Composable
private fun ShadowPanel(o: EffectOptions, dial: AngleDial, picture: PipetteSource, onPopup: (OpenPopup?) -> Unit, modifier: Modifier, onCancel: () -> Unit,
    onConfirm: () -> Unit) {
    val page = remember { mutableIntStateOf(0) }
    BottomPanel(false, null, modifier, buttons = {
        PagedRow(page.intValue) {
            if (it == 0) {
                AngleRow(o.shadowAngle, SHADOW_LABELS, dial)
                ColorBtn(o.shadowColor, ColorOpacity(o.shadowOpacity), picture, onPopup, Modifier, BTN)
            } else EffectSlider(R.string.offset, SHADOW_LABELS, o.shadowOffset, "px")
        }
        PageBtn(page, up = true)
        ConfirmBtn(onConfirm)
    }, more = {
        PagedRow(page.intValue) { if (it == 0) EffectSlider(R.string.tool_blur, SHADOW_LABELS, o.shadowBlur) else EffectSlider(R.string.opacity, SHADOW_LABELS, o.shadowOpacity) }
        PageBtn(page, up = false)
        CancelBtn(onCancel)
    }) {}
}

@Composable
private fun GlowPanel(o: EffectOptions, picture: PipetteSource, onPopup: (OpenPopup?) -> Unit, modifier: Modifier, onCancel: () -> Unit, onConfirm: () -> Unit) {
    BottomPanel(false, null, modifier, buttons = {
        EffectSlider(R.string.tool_blur, GLOW_LABELS, o.glowBlur)
        ColorBtn(o.glowColor, null, picture, onPopup, Modifier, BTN)
        ToolBtn(if (o.glowInside.value) AppIcons.HalftoneDouble else AppIcons.HalftoneSingle) { o.glowInside.value = !o.glowInside.value }
    }, more = {
        EffectSlider(R.string.intensity, GLOW_LABELS, o.glowIntensity)
        ConfirmButtons(onCancel, onConfirm)
    }) {}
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
    Box(Modifier.size(BTN).trackBounds(dial.knob).pointerInput(dial) {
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
                        dial.held = (atan2(v.y, v.x) / DEG / step).roundToInt() * step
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
    val u = Offset(cos(deg * DEG), sin(deg * DEG))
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
                val u = Offset(cos(t * DEG), sin(t * DEG))
                val from = if (t % 90 == 0) 0.55f else if (t % 45 == 0) 0.7f else 0.8f
                drawLine(Color.White, c + u * (r * from), c + u * (r * 0.92f), (if (t % 45 == 0) 2.dp else 1.dp).toPx(), StrokeCap.Round)
            }
            knob(c, BTN.toPx() / 2, a)
        }
    })
}
