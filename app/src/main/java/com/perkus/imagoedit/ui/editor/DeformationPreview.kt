package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.graphics.withSave
import com.perkus.imagoedit.data.Deformation
import com.perkus.imagoedit.data.halveWhile
import com.perkus.imagoedit.data.pixels
import com.perkus.imagoedit.data.saveClipLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal class DeformationPreview(private val cw: Int, private val ch: Int, load: () -> Bitmap) {
    private val source by lazy(load)

    constructor(target: Drawn, original: Rect, cw: Int, ch: Int) : this(cw, ch, {
        val bmp = target.img?.asAndroidBitmap()
        val layer = target.layer
        if (bmp != null && bmp.config == Bitmap.Config.ARGB_8888 && layer.orient == 0 && target.mask == null && target.patch == null &&
            original.width() == bmp.width && original.height() == bmp.height) bmp
        else layer.pixels(bmp, target.mask, target.patch, original)
    })
    private val paint = Paint()
    private val seen = Rect()
    private var texture by mutableStateOf<Bitmap?>(null)
    private var folds: FoldMesh? = null
    private data class Request(val shape: Deformation, val region: PreviewRegion)
    private class Frame(val request: Request, val result: Pair<Bitmap, Rect>?)
    private val requested = MutableStateFlow<Request?>(null)
    private var frame by mutableStateOf<Frame?>(null)

    private class FoldMesh(val size: Int, bitmap: Bitmap) {
        private val opaque = !bitmap.hasAlpha()
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            blendMode = BlendMode.SRC
        }
        private val uv = FloatArray(2 * (size + 1) * (size + 1)).also { coords ->
            var k = 0
            for (y in 0..size) for (x in 0..size) {
                coords[k++] = x * bitmap.width.toFloat() / size
                coords[k++] = y * bitmap.height.toFloat() / size
            }
        }
        private val keys = LongArray(2 * size * size)
        private val indices = ShortArray(3 * keys.size)
        private var ordered: FloatArray? = null

        fun draw(c: Canvas, shape: Deformation, layer: Paint) {
            if (ordered !== shape.live) {
                shape.orderTriangles(keys, indices)
                ordered = shape.live
            }
            val saved = if (!opaque || layer.alpha != 255 || layer.blendMode != BlendMode.SRC_OVER) c.saveClipLayer(layer) else null
            c.drawVertices(Canvas.VertexMode.TRIANGLES, uv.size, shape.live, 0, uv, 0, null, 0, indices, 0, indices.size, paint)
            if (saved != null) c.restoreToCount(saved)
        }
    }

    suspend fun preview(onReady: () -> Unit = {}) {
        val live = withContext(Dispatchers.Default) {
            fun reduce(b: Bitmap) = b.width * b.height > RASTER_PREVIEW_PIXELS || maxOf(b.width, b.height) > 4096
            source.halveWhile(::reduce, ::reduce).also { it.prepareToDraw() }
        }
        texture = live
        onReady()
        requested.collectLatest { request ->
            if (request == null || request == frame?.request) return@collectLatest
            val region = request.region
            var result: Pair<Bitmap, Rect>? = null
            try {
                withContext(Dispatchers.Default) {
                    val step = 1 shl region.level
                    val input = if (live.width * step >= 2 * source.width && live.height * step >= 2 * source.height) live else source
                    result = request.shape.render(input, region.rect, region.level) { ensureActive() }
                }
                frame = Frame(request, result)
                result = null
            } finally { result?.first?.recycle() }
        }
    }

    private fun clip(shift: Offset) = Rect(0, 0, cw, ch).apply { offset(-shift.x.toInt(), -shift.y.toInt()) }

    fun draw(c: Canvas, grid: DeformationGrid, s: Float, alpha: Float, blend: BlendMode, moving: Boolean): Boolean {
        if (!grid.changed) {
            requested.value = null
            return false
        }
        val bitmap = texture ?: return false
        val shape = grid.surface
        val shift = grid.shift
        paint.alpha = (alpha * 255).roundToInt()
        paint.blendMode = blend
        c.withSave {
            scale(s, s)
            clipRect(0, 0, cw, ch)
            translate(shift.x, shift.y)
            if (!getClipBounds(seen) || !seen.intersect(clip(shift))) {
                requested.value = null
                return@withSave
            }
            var level = previewLevel(seen)
            while (maxOf(seen.width(), seen.height()) > (4096 shl level)) level++
            if (moving) requested.value = null
            else requested.value = Request(shape, PreviewRegion(Rect(seen), level))
            val ready = frame?.takeIf {
                it.request.shape === shape && it.request.region.level == level && it.request.region.rect.contains(seen)
            }
            if (ready == null) {
                paint.isFilterBitmap = true
                val n = shape.liveSize
                if (shape.folded) {
                    val mesh = folds?.takeIf { it.size == n } ?: FoldMesh(n, bitmap).also { folds = it }
                    mesh.draw(this, shape, paint)
                } else drawBitmapMesh(bitmap, n, n, shape.live, 0, null, 0, paint)
            } else ready.result?.let { [image, rect] ->
                paint.isFilterBitmap = level > 0 || s < 2f
                drawBitmap(image, null, Rect(rect.left, rect.top, rect.left + (image.width shl level), rect.top + (image.height shl level)), paint)
            }
        }
        return true
    }

    fun bake(shape: Deformation, shift: Offset): () -> Pair<Bitmap, Rect>? {
        requested.value = null
        val area = clip(shift)
        val cached = frame?.takeIf { it.request == Request(shape, PreviewRegion(area, 0)) }
        return {
            val result = if (cached == null) shape.render(source, area) else cached.result
            result?.let { [bmp, rect] -> bmp to Rect(rect).apply { offset(shift.x.toInt(), shift.y.toInt()) } }
        }
    }
}
