package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.LayerOverlay
import com.perkus.imagoedit.data.MaskOverlay
import com.perkus.imagoedit.data.MaskPaints
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.drawMasked
import com.perkus.imagoedit.data.halved
import com.perkus.imagoedit.data.levelFor
import com.perkus.imagoedit.data.orientH
import com.perkus.imagoedit.data.orientW
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val LEVEL_MIN = 64 // длинная сторона самой мелкой копии, px
internal const val MAX_PREVIEW_LEVEL = 2

/** Display copies by [Bitmap]: [0] — whole, then 2×, 4× smaller. Non-sRGB reduced copies also serve the software brush compositor. */
typealias Levels = Map<Bitmap, List<ImageBitmap>>

/** Read in the draw phase. Display only */
@Composable
fun rememberLevels(layers: List<ImageBitmap?>): State<Levels> {
    val levels = remember { mutableStateOf<Levels>(emptyMap()) }
    val alive = remember(layers) { layers.mapNotNull { it?.asAndroidBitmap() }.toSet() }
    val aliveNow = rememberUpdatedState(alive)
    LaunchedEffect(alive) { levels.value = levels.value.filterKeys { it in alive } }
    // One worker: a list change only changes what's built next
    LaunchedEffect(Unit) {
        while (true) {
            val bmp = snapshotFlow { aliveNow.value.firstOrNull { it !in levels.value } }.filterNotNull().first()
            val built = withContext(Dispatchers.Default) { bmp.buildLevels { isActive && bmp in aliveNow.value } }
            if (built != null && bmp in aliveNow.value) levels.value += bmp to built
        }
    }
    return levels
}

/** [needed] false between levels → null */
private fun Bitmap.buildLevels(needed: () -> Boolean): List<ImageBitmap>? {
    val out = ArrayList<ImageBitmap>()
    out += (copy(Bitmap.Config.HARDWARE, false) ?: this).asImageBitmap()
    val software = colorSpace?.isSrgb == false
    var cur = this
    while (out.lastIndex < MAX_PREVIEW_LEVEL && maxOf(cur.width, cur.height) > LEVEL_MIN && minOf(cur.width, cur.height) > 1) {
        if (!needed()) {
            if (!software && cur !== this) cur.recycle()
            return null
        }
        val half = cur.halved()
        if (!software && cur !== this) cur.recycle()
        cur = half
        val display = if (software) cur else cur.copy(Bitmap.Config.HARDWARE, false) ?: break
        out += display.asImageBitmap()
    }
    if (!software && cur !== this) cur.recycle()
    return out
}

private fun pickLevel(img: ImageBitmap, levels: List<ImageBitmap>?, level: Int): ImageBitmap {
    if (levels.isNullOrEmpty()) return img
    return levels[minOf(level, levels.lastIndex)]
}

/** Bilinear below 2×, squares above. No mipmaps: a large bitmap's are built on the CPU and stall */
private fun filtered(scale: Float) = scale < 2f

private val paints = MaskPaints() // main thread only

/** As the canvas draws a layer: an empty one as Layer.paintable (it may take a stroke) */
class Drawn(val layer: Layer, val img: ImageBitmap?, val mask: LayerMask?, val patch: Tiles?)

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
    val level = when {
        !canvasPreview -> levelFor(k)
        k > 0.7f -> 0
        k > 0.4f -> 1
        else -> MAX_PREVIEW_LEVEL
    }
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
            val bmp = img?.let { pickLevel(it, levels, level).asAndroidBitmap() }
            val original = if (overlay is BrushTool) img?.asAndroidBitmap() else null
            val source = original?.takeIf { it.colorSpace?.isSrgb == false }?.let { originalBitmap -> bmp?.takeUnless { it.config == Bitmap.Config.HARDWARE } ?: originalBitmap }
            // A smaller copy is stretched over the file's px
            val canvas = drawContext.canvas.nativeCanvas
            if (overlay is ColorTransformPreview) overlay.aim(canvas, level)
            val active = overlay.takeUnless { it is LayerOverlay && !it.shows }
            canvas.drawMasked(bmp, fw, fh, mask, patch, k, (alpha * 255).roundToInt(), filtered(minOf(kx, ky)),
                paints, active, drawn, blend, level, source)
        }
    }
}
