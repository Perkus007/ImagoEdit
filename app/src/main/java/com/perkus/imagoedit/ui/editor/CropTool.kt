package com.perkus.imagoedit.ui.editor

import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.core.graphics.withSave
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.MIN_SIDE

private val dimPaint = Paint().apply { color = 0x99000000.toInt(); isAntiAlias = false } // чёрный, 60 %
private val edgePaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = android.graphics.Color.WHITE; isAntiAlias = false } // 1 px экрана при любом масштабе

/** [area]'s part on the canvas, else the whole canvas; a side under MIN_SIDE widens around its center */
private fun initialCropFrame(cw: Int, ch: Int, area: Rect?): ContentTransform {
    val r = Rect()
    if (area != null) r.set(area)
    if (r.isEmpty || !r.intersect(0, 0, cw, ch)) r.set(0, 0, cw, ch)
    val w = maxOf(r.width(), MIN_SIDE)
    val h = maxOf(r.height(), MIN_SIDE)
    val x = (r.centerX() - w / 2).coerceIn(0, cw - w)
    val y = (r.centerY() - h / 2).coerceIn(0, ch - h)
    return ContentTransform(x + w / 2f, y + h / 2f, w.toFloat(), h.toFloat())
}

/** The canvas cropped to the frame, initially fitted to [area]; the frame stays on the canvas, sides ≥ MIN_SIDE. A step: the frame */
@Stable
class CropState(cw: Int, ch: Int, area: Rect?) :
    FrameState<ContentTransform>(cw, ch, initialCropFrame(cw, ch, area), freeResize = true, min = MIN_SIDE.toFloat(), inside = true, moveGuides = false) {
    val changed get() = transform.w < cw || transform.h < ch

    /** Whole canvas px */
    val rect get() = Rect().also { transform.bounds().round(it) }

    override var step: ContentTransform
        get() = transform
        set(v) { transform = v }

    override fun setField(f: FrameField, v: Float) = edit {
        val left = transform.cx - transform.w / 2
        val top = transform.cy - transform.h / 2
        transform = when (f) {
            FrameField.X -> limited(transform.copy(cx = v + transform.w / 2))
            FrameField.Y -> limited(transform.copy(cy = v + transform.h / 2))
            // As if its handle were dragged to the value: top-left stays, a locked ratio holds
            FrameField.W -> resizedTo(transform, if (freeResize) 3 else 4, Offset(left + v, top + transform.h * v / transform.w), 0f)
            FrameField.H -> resizedTo(transform, if (freeResize) 5 else 4, Offset(left + transform.w * v / transform.h, top + v), 0f)
            FrameField.ANGLE -> transform
        }
    }

    /** Native canvas, crisp: outside dimmed, then (unless zooming) the frame's edge and handles */
    override fun DrawScope.drawOverlay(s: Float, zooming: Boolean) {
        val b = transform.bounds()
        val c = drawContext.canvas.nativeCanvas
        c.withSave {
            clipOutRect(b.left * s, b.top * s, b.right * s, b.bottom * s)
            drawRect(0f, 0f, cw * s, ch * s, dimPaint)
        }
        if (zooming) return
        c.drawRect(b.left * s, b.top * s, b.right * s, b.bottom * s, edgePaint)
        drawFrameHandles(transform, s)
    }
}

@Composable
fun CropOverlay(s: CropState, onCancel: () -> Unit, onConfirm: () -> Unit) = Box(Modifier.fillMaxSize()) {
    if (s.preciseMove) FrameNudges(s, if (s.expanded) 2 else 1)
    FramePanel(s, Modifier.align(Alignment.BottomCenter), afterSnap = { PreciseMoveButton(s) }, onCancel = onCancel, onConfirm = onConfirm)
}
