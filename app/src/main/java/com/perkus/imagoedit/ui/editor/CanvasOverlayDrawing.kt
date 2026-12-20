package com.perkus.imagoedit.ui.editor

import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.ui.theme.BarBg

private val HANDLE_RADIUS = 6.dp
internal val HANDLE_LINE_WIDTH = 1.dp
private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)

internal fun DrawScope.drawHandle(center: Offset, radius: Dp = HANDLE_RADIUS) {
    val c = drawContext.canvas.nativeCanvas
    val r = radius.toPx()
    handlePaint.style = Paint.Style.FILL
    handlePaint.color = Color.WHITE
    c.drawCircle(center.x, center.y, r, handlePaint)
    handlePaint.setHandleOutline(HANDLE_LINE_WIDTH.toPx())
    c.drawCircle(center.x, center.y, r, handlePaint)
}

internal fun Paint.setHandleOutline(width: Float) {
    style = Paint.Style.STROKE
    strokeWidth = width
    color = BarBg.toArgb()
}

internal inline fun DrawScope.drawHandleLines(width: Dp = HANDLE_LINE_WIDTH, draw: (Paint) -> Unit) {
    handlePaint.setHandleOutline(3f * width.toPx())
    draw(handlePaint)
    handlePaint.strokeWidth = width.toPx()
    handlePaint.color = Color.WHITE
    draw(handlePaint)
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
