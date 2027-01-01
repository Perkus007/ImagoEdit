package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.FileUsage
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.LayerOverlay
import com.perkus.imagoedit.data.MaskOverlay
import com.perkus.imagoedit.data.MaskPaints
import com.perkus.imagoedit.data.SAFE_PIXELS
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.colorTables
import com.perkus.imagoedit.data.drawMasked
import com.perkus.imagoedit.data.halved
import com.perkus.imagoedit.data.levelFor
import com.perkus.imagoedit.data.orientH
import com.perkus.imagoedit.data.orientW
import com.perkus.imagoedit.data.rgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val LEVEL_MIN = 64 // длинная сторона самой мелкой копии, px
internal const val MAX_PREVIEW_LEVEL = 2

private fun canvasLevel(scale: Float) = when {
    scale > 0.7f -> 0
    scale > 0.4f -> 1
    else -> MAX_PREVIEW_LEVEL
}

/** Display copies by [Bitmap]: [0] — whole, then 2×, 4× smaller. Profiled stacks and brush previews keep reduced copies in software. */
typealias Levels = Map<Bitmap, List<ImageBitmap>>

internal fun Levels.displayCopyUsage(sources: Collection<Bitmap> = keys): FileUsage {
    val usage = FileUsage()
    for (original in sources) {
        var previous = original
        for (copy in this[original].orEmpty()) {
            val bitmap = copy.asAndroidBitmap()
            if (bitmap !== previous) usage += bitmap.allocationByteCount.toLong()
            previous = bitmap
        }
    }
    return usage
}

/** Read in the draw phase. Display only */
@Composable
fun rememberLevels(layers: List<ImageBitmap?>, active: Int, added: ImageBitmap?, software: Boolean, onMemoryError: (OutOfMemoryError) -> Unit): Levels {
    val levels = remember { mutableStateMapOf<Bitmap, List<ImageBitmap>>() }
    LaunchedEffect(layers, added, software) {
        val alive = linkedSetOf<Bitmap>()
        layers.getOrNull(active)?.let { alive += it.asAndroidBitmap() }
        added?.let { alive += it.asAndroidBitmap() }
        layers.mapNotNullTo(alive) { it?.asAndroidBitmap() }
        levels.keys.retainAll(alive)
        for (bmp in alive) {
            val prior = levels[bmp]
            if (prior != null && (!software || prior.getOrNull(1)?.asAndroidBitmap()?.config != Bitmap.Config.HARDWARE)) continue
            val out = arrayListOf(bmp.asImageBitmap())
            val failure = try {
                withContext(Dispatchers.Default) {
                    val profiled = bmp.colorTables != null
                    var cur = bmp
                    while (out.lastIndex < MAX_PREVIEW_LEVEL && maxOf(cur.width, cur.height) > LEVEL_MIN) {
                        ensureActive()
                        cur = cur.halved()
                        out += cur.asImageBitmap()
                        if (out.size == 2 && bmp.allocationByteCount > 4 * SAFE_PIXELS) out[0] = out[1]
                    }
                    if (prior != null) out[0] = prior.first()
                    else for (i in out.indices) {
                        ensureActive()
                        if (i > 0 && (profiled || software)) break
                        val src = if (i == 0) bmp else out[i].asAndroidBitmap()
                        val texture = src.copy(Bitmap.Config.HARDWARE, false) ?: break
                        out[i] = texture.asImageBitmap()
                        if (i > 0) src.recycle()
                    }
                }
                null
            } catch (e: OutOfMemoryError) { e }
            levels[bmp] = out
            if (failure != null) {
                onMemoryError(failure)
                break
            }
        }
    }
    return levels
}

private fun pickLevel(img: ImageBitmap, levels: List<ImageBitmap>?, level: Int): ImageBitmap {
    if (levels.isNullOrEmpty()) return img
    return levels[minOf(level, levels.lastIndex)]
}

/** Bilinear below 2×, squares above. No mipmaps: a large bitmap's are built on the CPU and stall */
private fun filtered(scale: Float) = scale < 2f

private val paints = MaskPaints() // main thread only

/** As the canvas draws a layer: an empty one as Layer.paintable (it may take a stroke) */
class Drawn(val layer: Layer, val img: ImageBitmap?, val mask: LayerMask?, val patch: Tiles?) {
    val space = layer.rgb(img?.asAndroidBitmap())
}

internal val List<Drawn>.needsRgbStack get() = size > 1 && any { !it.space.isSrgb }

/** [t] is for the layer AFTER [orient]; clipped to the canvas as baking crops. Through drawMasked: an offscreen only with a mask, a patch over pixels or an [overlay]
(live strokes, Transition's preview) for layer [drawn]. No AA (the edge follows the pixel grid, as baked) except turned plain pixels: a stair-stepped slanted edge would
flicker while dragged. [canvasPreview] uses the editor canvas thresholds for display copies */
fun DrawScope.drawPlaced(img: ImageBitmap?, fw: Int, fh: Int, t: ContentTransform, s: Float, canvasW: Int, canvasH: Int, levels: List<ImageBitmap>? = null, alpha: Float = 1f, orient: Int = 0,
    mask: LayerMask? = null, patch: Tiles? = null, overlay: MaskOverlay? = null, drawn: Layer? = null, canvasPreview: Boolean = false, blend: BlendMode = BlendMode.SRC_OVER) {
    if (img == null && patch == null && overlay == null) return
    val b = t.box
    // Screen px per file px, from the visible part; sizes after orientation
    val ow = orientW(orient, fw, fh)
    val oh = orientH(orient, fw, fh)
    val kx = s * (t.w / (b.width * ow))
    val ky = s * (t.h / (b.height * oh))
    val k = maxOf(kx, ky)
    val level = if (canvasPreview) canvasLevel(k) else levelFor(k)
    val bmp = img?.let {
        val imageLevel = if (canvasPreview && levels != null && it.width < fw) canvasLevel(k * fw / it.width) else level
        val copy = pickLevel(it, levels, imageLevel).asAndroidBitmap()
        if (copy.config == Bitmap.Config.HARDWARE && !drawContext.canvas.nativeCanvas.isHardwareAccelerated) it.asAndroidBitmap() else copy
    }
    if (bmp != null && bmp.config != Bitmap.Config.HARDWARE && bmp.allocationByteCount > 4 * SAFE_PIXELS && drawContext.canvas.nativeCanvas.isHardwareAccelerated) return
    clipRect(0f, 0f, canvasW * s, canvasH * s) {
        // ContentTransform.matrix's order
        withTransform({
            translate(t.cx * s, t.cy * s)
            rotate(t.angle, Offset.Zero)
            scale(if (t.flipH) -kx else kx, if (t.flipV) -ky else ky, Offset.Zero)
            translate((0.5f - b.centerX) * ow, (0.5f - b.centerY) * oh)
            rotate(90f * (orient and 3), Offset.Zero)
            if (orient >= 4) scale(-1f, 1f, Offset.Zero)
            translate(-fw / 2f, -fh / 2f)
        }) {
            paints.image.isAntiAlias = mask == null && patch == null && !t.axisAligned
            val source = if (overlay is BrushTool) bmp?.takeUnless { it.config == Bitmap.Config.HARDWARE } ?: img?.asAndroidBitmap() else null
            // A smaller copy is stretched over the file's px
            val canvas = drawContext.canvas.nativeCanvas
            if (overlay is ColorTransformPreview) overlay.aim(canvas, level)
            val active = overlay.takeUnless { it is LayerOverlay && !it.shows }
            canvas.drawMasked(bmp, fw, fh, mask, patch, k, (alpha * 255).roundToInt(), filtered(minOf(kx, ky)),
                paints, active, drawn, blend, level, source)
        }
    }
}
