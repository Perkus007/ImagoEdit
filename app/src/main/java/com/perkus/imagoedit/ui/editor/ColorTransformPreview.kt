package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.graphics.withClip
import com.perkus.imagoedit.data.Figure
import com.perkus.imagoedit.data.Filter
import com.perkus.imagoedit.data.FilterOn
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.MaskPaints
import com.perkus.imagoedit.data.Recolor
import com.perkus.imagoedit.data.Relight
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.Stroke
import com.perkus.imagoedit.data.TILE
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.Tone
import com.perkus.imagoedit.data.asPath
import com.perkus.imagoedit.data.built
import com.perkus.imagoedit.data.drawMasked
import com.perkus.imagoedit.data.fileH
import com.perkus.imagoedit.data.fileRect
import com.perkus.imagoedit.data.fileToCanvas
import com.perkus.imagoedit.data.fileW
import com.perkus.imagoedit.data.hasImage
import com.perkus.imagoedit.data.levelCount
import com.perkus.imagoedit.data.mark
import com.perkus.imagoedit.data.parallel
import com.perkus.imagoedit.data.replaceSelected
import com.perkus.imagoedit.data.tilePaint
import com.perkus.imagoedit.data.tilesAlong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

private const val VIEW_MARGIN = 8 // запас превью видимой части: 1/8 её стороны с каждого края

@Stable
internal abstract class ColorTransformPreview(target: Drawn, private val sel: Selection?) : RasterPreview(target) {
    private val fromFile = source.fileToCanvas()
    protected val area = sel.fileRect(source)
    protected val overview = PreviewRegion(area, previewLevel(area))
    protected open val tone: Tone? get() = null

    private var coarse by mutableStateOf<PreviewTiles?>(null)
    private var fine by mutableStateOf<PreviewTiles?>(null)
    private val view = MutableStateFlow<PreviewRegion?>(null)
    override val shows get() = source.hasImage && (coarse != null || tone != null)

    protected fun colorStroke(recolor: Recolor? = null, relight: Relight? = null, filter: FilterOn? = null): Stroke? {
        val colorTone = tone
        if (!source.hasImage || (recolor == null && relight == null && filter == null && colorTone == null)) return null
        return Stroke(layer, source.file, null, area = sel, figure = Figure(own.asPath()), tone = colorTone, recolor = recolor, relight = relight, filter = filter)
    }

    protected abstract suspend fun renderColors()

    final override suspend fun renderPreview() {
        if (area.isEmpty) return
        try {
            renderColors()
        } finally {
            val shown = listOfNotNull(coarse, fine)
            coarse = null
            fine = null
            shown.forEach { it.recycle() }
        }
    }

    protected suspend fun <T> previewTiles(
        settings: () -> T,
        idle: (T) -> Boolean,
        render: (T, PreviewRegion, Boolean) -> PreviewTiles?
    ) {
        var rendered: T? = null
        combine(snapshotFlow(settings), view, ::Pair).conflate().collect { [current, visible] ->
            val previous = coarse
            val detail = fine
            val refresh = rendered != current || previous == null
            var next: PreviewTiles? = null
            var nextDetail: PreviewTiles? = null
            try {
                if (!idle(current)) withContext(Dispatchers.Default) {
                    next = if (refresh) render(current, overview, true) else previous
                    nextDetail = if (!refresh && detail?.at == visible) detail else visible?.let { render(current, it, false) }
                }
                rendered = current
                coarse = next
                fine = nextDetail
            } finally {
                if (previous !== coarse) previous?.recycle()
                if (detail !== fine) detail?.recycle()
                if (next !== coarse) next?.recycle()
                if (nextDetail !== fine) nextDetail?.recycle()
            }
        }
    }

    protected fun sampled(
        region: PreviewRegion, around: Boolean, filter: Filter? = null,
        process: ((worker: Int, px: Bitmap, x: Int, y: Int) -> Unit)? = null
    ): Array<Bitmap?> {
        val n = region.level
        val factor = 1 shl n
        val cols = tilesAlong(fw, n)
        val rows = tilesAlong(fh, n)
        val reach = Rect(region.rect)
        if (around) {
            val levels = levelCount((fw + factor - 1) shr n, (fh + factor - 1) shr n)
            val margin = factor shl levels
            reach.inset(-margin, -margin)
        }
        val touched = BooleanArray(cols * rows)
        touched.mark(cols, rows, (reach.left shr n).toFloat(), (reach.top shr n).toFloat(), ((reach.right - 1) shr n).toFloat(), ((reach.bottom - 1) shr n).toFloat())
        val indices = touched.indices.filter { touched[it] }
        val tiles = arrayOfNulls<Bitmap>(touched.size)
        parallel(indices.size) { worker, i ->
            val index = indices[i]
            tiles[index] = reader(worker).sample(index % cols * TILE, index / cols * TILE, n, filter = filter, process = process)
        }
        return tiles
    }

    /** [tiles] at [v]'s level; [copies] — with smaller copies (then sampled around) */
    protected fun grid(v: PreviewRegion, tiles: Array<Bitmap?>, copies: Boolean): PreviewTiles? {
        val lw = (fw + (1 shl v.level) - 1) shr v.level
        val lh = (fh + (1 shl v.level) - 1) shr v.level
        return (if (copies) built("", lw, lh, tiles) else Tiles("", lw, lh, listOf(tiles)))?.let { PreviewTiles(v, it) }
    }

    private val seen = Rect()

    /** Asks for a sharper preview of the part in view than [fine] when [whole]'s px are coarser than the layer's at level [n] */
    private fun aim(c: Canvas, n: Int, whole: PreviewTiles, fine: PreviewTiles?) {
        if (n >= whole.at.level) { view.value = null; return }
        if (!c.getClipBounds(seen)) return
        seen.inset(-1, -1) // rounded to whole px, not out
        if (!seen.intersect(area)) return
        if (fine?.at?.let { it.level <= n && it.rect.contains(seen) } == true) return
        val dx = seen.width() / VIEW_MARGIN
        val dy = seen.height() / VIEW_MARGIN
        view.value = PreviewRegion(Rect(maxOf(area.left, seen.left - dx), maxOf(area.top, seen.top - dy),
            minOf(area.right, seen.right + dx), minOf(area.bottom, seen.bottom + dy)), n)
    }

    private val paints = MaskPaints()
    private val plain = tilePaint()
    private val over = tilePaint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private val cell = RectF()

    /** In its layer's offscreen, as the bake: the selected part replaced by it corrected — the computed preview's px or the layer's. Draw phase */
    override fun draw(c: Canvas, l: Layer, filter: Boolean, bmp: Bitmap?, mask: LayerMask?, patch: Tiles?, k: Float, level: Int, source: Bitmap?) {
        val g = coarse
        val fn = fine
        if (g != null) aim(c, level, g, fn)
        val t = tone
        if (g == null && t == null) return
        c.replaceSelected(sel, toFile, fromFile, t) { u ->
            if (g == null) u.drawMasked(bmp, l.fileW, l.fileH, mask, patch, k, 255, filter, paints, level = level)
            else u.withClip(0, 0, fw, fh) { // past it the tiles repeat the edge px
                g.draw(this, plain, filter, cell, level)
                fn?.draw(this, over, filter, cell, level)
            }
        }
    }
}
