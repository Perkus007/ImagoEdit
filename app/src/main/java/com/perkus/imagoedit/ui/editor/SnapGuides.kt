package com.perkus.imagoedit.ui.editor

import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import kotlin.math.abs

internal fun snapsToGuide(delta: Float, reach: Float, canvasDistance: Float): Boolean =
    abs(delta) <= reach && abs(delta) < canvasDistance

internal fun snapTarget(v: Float, size: Float, reach: Float): Float? {
    val edge = if (abs(v) <= abs(v - size)) 0f else size
    val target = if (abs(v - size / 2) < abs(v - edge)) size / 2 else edge
    return target.takeIf { reach > 0f && abs(v - it) <= reach }
}

internal fun hasCenterSnap(x: Float?, y: Float?, p: Offset, w: Float, h: Float, rounding: Float = 0f): Boolean {
    val cx = w / 2
    val cy = h / 2
    return (x == cx && abs(p.x - cx) <= rounding + Math.ulp(w)) ||
        (y == cy && abs(p.y - cy) <= rounding + Math.ulp(h))
}

private val invertedPaint = Paint().apply { isAntiAlias = false; color = Color.WHITE; blendMode = BlendMode.DIFFERENCE }
private val invertedPath = Path()

internal inline fun DrawScope.drawInvertedPath(width: Dp? = null, trace: Path.() -> Unit) {
    invertedPath.rewind()
    invertedPath.trace()
    invertedPaint.style = if (width == null) Paint.Style.FILL else Paint.Style.STROKE
    if (width != null) invertedPaint.strokeWidth = width.toPx()
    drawContext.canvas.nativeCanvas.drawPath(invertedPath, invertedPaint)
}

internal fun Path.cross(x: Float, y: Float, left: Float, top: Float, right: Float, bottom: Float) {
    moveTo(left, y)
    lineTo(right, y)
    moveTo(x, top)
    lineTo(x, bottom)
}

internal fun DrawScope.drawSnapGuides(pivot: Offset, snappedToCenter: Boolean, s: Float, w: Float, h: Float) {
    if (!pivot.isSpecified && !snappedToCenter) return
    val half = HANDLE_LINE.toPx() / 2
    clipRect(0f, 0f, w, h) {
        drawInvertedPath {
            if (pivot.isSpecified) guideCross(pivot.x * s, pivot.y * s, w, h, half)
            if (snappedToCenter) guideCross(w / 2, h / 2, w, h, half)
        }
    }
}

private fun Path.guideCross(x: Float, y: Float, w: Float, h: Float, half: Float) {
    addRect(0f, y - half, w, y + half, Path.Direction.CW)
    addRect(x - half, 0f, x + half, h, Path.Direction.CW)
}
