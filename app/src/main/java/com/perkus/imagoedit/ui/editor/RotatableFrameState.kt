package com.perkus.imagoedit.ui.editor

import android.graphics.Paint
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withTranslation
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.RADIANS_PER_DEGREE
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.theme.BarBg
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

private const val DRAG_ROTATE = 8
internal const val MIN_ROTATABLE_FRAME_SIDE = 1f

private val ROT_HIT = 14.dp // радиус касания значка поворота
private val ROT_DIST = 44.dp // от правого маркера до значка поворота, экранные dp
private val ROT_R = 14.dp
private val ROT_ICON = 24.dp
private const val ICON_VIEWPORT = 24f
private val rotIconPath = PathParser().addPathNodes((AppIcons.CurveArrow.root[0] as VectorPath).pathData).toPath().asAndroidPath()
private val rotIconPaint = Paint().apply {
    isAntiAlias = false
    color = BarBg.toArgb()
}

private const val ROT_SNAP_DEG = 2f // °: прилипание к 0/90/180/270

// Screen px from the canvas origin
private fun ContentTransform.rotationHandlePoint(scale: Float, dist: Float) = handlePoint(3) * scale + xAxis() * dist

private fun normalizedAngle(a: Float): Float {
    val r = a % 360f
    return when { r > 180f -> r - 360f; r <= -180f -> r + 360f; else -> r }
}

private fun snapAngle(raw: Float, snap: Boolean): Float {
    if (snap) {
        val ortho = (raw / 90f).roundToInt() * 90f
        if (abs(raw - ortho) <= ROT_SNAP_DEG) return normalizedAngle(ortho) // exact: the ortho check in resizedTo() works
    }
    return normalizedAngle(raw.roundToInt().toFloat())
}

/** A frame with rotation and flips. [empty] hides its handles when there is no content. */
@Stable
sealed class RotatableFrameState<S>(cw: Int, ch: Int, initial: ContentTransform) :
    FrameState<S>(cw, ch, initial, freeResize = false, min = MIN_ROTATABLE_FRAME_SIDE, inside = false, moveGuides = true) {
    open val empty: Boolean get() = false

    override fun action(mode: Int) = if (mode == DRAG_ROTATE) FrameAction.ROTATE else super.action(mode)

    override fun hitHandle(p: Offset, scale: Float, d: Density): Int {
        if (empty) return DRAG_MOVE
        val rotR = with(d) { ROT_HIT.toPx() }
        if ((p - transform.rotationHandlePoint(scale, with(d) { ROT_DIST.toPx() })).getDistance() <= rotR) return DRAG_ROTATE
        return super.hitHandle(p, scale, d)
    }

    override fun dragged(mode: Int, start: ContentTransform, p0: Offset, p: Offset, thr: Float): ContentTransform {
        if (mode != DRAG_ROTATE) return super.dragged(mode, start, p0, p, thr)
        if (!snapOff) pivot = Offset(start.cx, start.cy)
        // Add the angle DELTA to the start angle: the icon doesn't jump under the finger
        val a0 = atan2(p0.y - start.cy, p0.x - start.cx)
        val a = atan2(p.y - start.cy, p.x - start.cx)
        return start.copy(angle = snapAngle(start.angle + (a - a0) / RADIANS_PER_DEGREE, !snapOff))
    }

    // Flip around screen axes: the frame mirrors (angle negates), pixels via the flag
    fun flipH() = edit { transform = transform.copy(angle = normalizedAngle(-transform.angle), flipH = !transform.flipH) }
    fun flipV() = edit { transform = transform.copy(angle = normalizedAngle(-transform.angle), flipV = !transform.flipV) }

    override fun setField(f: FrameField, v: Float) = edit {
        when (f) {
            FrameField.X -> transform = transform.copy(cx = transform.cx + v.coerceIn(-MAX_FRAME_SIZE, MAX_FRAME_SIZE) - transform.bounds().left)
            FrameField.Y -> transform = transform.copy(cy = transform.cy + v.coerceIn(-MAX_FRAME_SIZE, MAX_FRAME_SIZE) - transform.bounds().top)
            FrameField.W -> (v / transform.w).let { k -> resize(k, if (freeResize) 1f else k) }
            FrameField.H -> (v / transform.h).let { k -> resize(if (freeResize) 1f else k, k) }
            FrameField.ANGLE -> transform = transform.copy(angle = normalizedAngle(v))
        }
    }

    /** Keeps the bounds' top-left: X and Y stay after W/H input */
    private fun resize(kw: Float, kh: Float) {
        val old = transform.bounds()
        val n = transform.copy(w = (transform.w * kw).coerceIn(MIN_ROTATABLE_FRAME_SIDE, MAX_FRAME_SIZE), h = (transform.h * kh).coerceIn(MIN_ROTATABLE_FRAME_SIDE, MAX_FRAME_SIZE))
        val b = n.bounds()
        transform = n.copy(cx = n.cx + old.left - b.left, cy = n.cy + old.top - b.top)
    }

    override fun DrawScope.drawOverlay(s: Float, zooming: Boolean) {
        if (!preciseMove && !empty && !zooming) drawHandles(this, s)
    }

    protected open fun drawHandles(scope: DrawScope, s: Float) = with(scope) {
        drawFrameHandles(transform, s)
        val c = drawContext.canvas.nativeCanvas
        val rc = transform.rotationHandlePoint(s, ROT_DIST.toPx())
        drawHandle(rc, ROT_R)
        val side = ROT_ICON.toPx()
        c.withTranslation(rc.x - side / 2, rc.y - side / 2) {
            scale(side / ICON_VIEWPORT, side / ICON_VIEWPORT)
            drawPath(rotIconPath, rotIconPaint)
        }
    }
}
