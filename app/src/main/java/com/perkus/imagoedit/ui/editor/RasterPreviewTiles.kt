package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.graphics.asAndroidBitmap
import com.perkus.imagoedit.data.Filter
import com.perkus.imagoedit.data.LayerOverlay
import com.perkus.imagoedit.data.MaskPaints
import com.perkus.imagoedit.data.TILE
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.WORKERS
import com.perkus.imagoedit.data.canvasToFile
import com.perkus.imagoedit.data.clampPad
import com.perkus.imagoedit.data.composite
import com.perkus.imagoedit.data.drawTiles
import com.perkus.imagoedit.data.fileH
import com.perkus.imagoedit.data.fileW
import com.perkus.imagoedit.data.hasImage
import com.perkus.imagoedit.data.patchTile
import com.perkus.imagoedit.data.shrinkInto
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.log2

internal const val RASTER_PREVIEW_PIXELS = 1 shl 22

internal fun previewLevel(area: Rect): Int {
    if (area.isEmpty) return 0
    val pixels = area.width().toFloat() * area.height()
    return maxOf(0, ceil(log2(pixels / RASTER_PREVIEW_PIXELS) / 2).toInt())
}

internal data class PreviewRegion(val rect: Rect, val level: Int)

/** A computed preview of the layer's px [at]: [px] — a raster at the requested level from file px ([x0], [y0]) (the layer's: only tiles about at's rect); its smaller copies or none */
internal class PreviewTiles(val at: PreviewRegion, val px: Tiles, private val x0: Float = 0f, private val y0: Float = 0f) {
    /** In file px, at the layer's [level]; coarser than the layer's own px — always filtered */
    fun draw(c: Canvas, p: Paint, filter: Boolean, r: RectF, level: Int) {
        val j = (level - at.level).coerceIn(0, px.levels.lastIndex)
        p.isFilterBitmap = filter || at.level + j > 0
        c.drawTiles(px.levels[j], px.cols(j), (1 shl (at.level + j)).toFloat(), p, r, x0 = x0, y0 = y0)
    }

    fun recycle() = px.recycle()
}

internal abstract class RasterPreview(target: Drawn) : LayerOverlay, BackgroundPreview {
    protected val source = target.layer
    protected val space = target.space
    protected val src = target.img?.asAndroidBitmap()
    protected val srcMask = target.mask
    protected val srcPatch = target.patch
    protected val fw = source.fileW
    protected val fh = source.fileH
    protected val own = Rect(source.x, source.y, source.x + source.w, source.y + source.h)
    protected val toFile = source.canvasToFile()
    override val layer = source.id

    protected inner class Reader(private val worker: Int) {
        val canvas = Canvas()
        private val paints = MaskPaints()
        val px = space.patchTile()
        val bounds = RectF()
        private val raw = ByteArray(4 * TILE * TILE)
        private val out = ByteArray(raw.size)
        private val inputBuffer = ByteBuffer.wrap(raw)
        private val outputBuffer = ByteBuffer.wrap(out)
        val levels = mutableListOf(raw, out)

        private fun render(into: Bitmap, x: Int, y: Int) = canvas.composite(into, x, y, src, fw, fh, srcMask, srcPatch, paints)

        fun read(x: Int, y: Int, filter: Filter? = null): Bitmap {
            if (filter == null) render(px, x, y) else filter.into(px, x, y, ::render)
            return px
        }

        // Casts use a transparent margin. Color transforms clamp to the layer's edge.
        fun sample(
            tx: Int, ty: Int, level: Int, region: Rect? = null, filter: Filter? = null,
            process: ((worker: Int, px: Bitmap, x: Int, y: Int) -> Unit)? = null
        ): Bitmap {
            val factor = 1 shl level
            val side = TILE shr level
            val left = (region?.left ?: 0) + (tx shl level)
            val top = (region?.top ?: 0) + (ty shl level)
            out.fill(0)
            for (row in 0 until factor) for (col in 0 until factor) {
                val x = left + col * TILE
                val y = top + row * TILE
                if (x >= fw || y >= fh) continue
                if (region != null && (x >= region.right || y >= region.bottom || x + TILE <= 0 || y + TILE <= 0)) continue
                read(x, y, filter)
                process?.invoke(worker, px, x, y)
                inputBuffer.rewind()
                px.copyPixelsToBuffer(inputBuffer)
                if (region == null) raw.clampPad(minOf(TILE, fw - x), minOf(TILE, fh - y), 4)
                raw.shrinkInto(level, out, col * side, row * side)
            }
            if (region == null) {
                val width = (fw + factor - 1) shr level
                val height = (fh + factor - 1) shr level
                out.clampPad(minOf(TILE, width - tx), minOf(TILE, height - ty), 4)
            }
            outputBuffer.rewind()
            return space.patchTile().apply { copyPixelsFromBuffer(outputBuffer) }
        }
    }

    private val readers = arrayOfNulls<Reader>(WORKERS)

    protected fun reader(worker: Int) = readers[worker] ?: Reader(worker).also { readers[worker] = it }

    protected abstract suspend fun renderPreview()

    final override suspend fun preview() {
        if (!source.hasImage) return
        try {
            renderPreview()
        } finally {
            readers.forEach { it?.px?.recycle() }
            readers.fill(null)
        }
    }
}
