package com.perkus.imagoedit.ui.editor

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.Deformation
import com.perkus.imagoedit.data.GRID_CENTER
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

data class GridShape(val original: Rect, val bounds: RectF, val rest: List<Offset>, val points: List<Offset> = rest) {
    companion object {
        fun initial(r: Rect): GridShape {
            val w = r.width().toFloat()
            val h = r.height().toFloat()
            val z = Offset.Zero
            return GridShape(r, RectF(0f, 0f, w, h), listOf(z, z, z, Offset(w, 0f), z, z, Offset(w, h), z, z, Offset(0f, h), z, z, z))
        }
    }
}

internal class DeformationGrid(source: Rect, cw: Int, ch: Int, frame: () -> ContentTransform) {
    private val width = cw.toFloat()
    private val height = ch.toFloat()
    var shape by mutableStateOf(GridShape.initial(source))
    val original get() = shape.original
    val changed get() = shape.points != shape.rest
    val shift by derivedStateOf { frame().run { Offset(floor(cx), floor(cy)) } }
    // A whole-pixel translation reuses the mesh and its detailed preview.
    private val placement by derivedStateOf(structuralEqualityPolicy()) {
        frame().run { copy(cx = cx - shift.x, cy = cy - shift.y) }
    }
    val surface by derivedStateOf { Deformation(shape.points, original, shape.bounds, placement) }
    private val path = Path()
    private val bounds = RectF()
    private val inverse = Matrix()
    private val vector = FloatArray(2)
    var from = Offset.Zero
        private set

    fun refit(frame: ContentTransform): ContentTransform {
        val old = shape.bounds
        val next = if (changed) surface.localBounds else RectF(0f, 0f, original.width().toFloat(), original.height().toFloat())
        if (next == old || next.isEmpty) return frame
        shape = shape.copy(bounds = next)
        return frame.framing(old, next)
    }

    private fun line(start: Int, step: Int, s: Float, move: Boolean) {
        val xy = surface.live
        val jump = step * (surface.liveSize / 9)
        fun at(i: Int): Offset {
            val k = 2 * (start + i * jump)
            return Offset(xy[k], xy[k + 1])
        }
        var a = at(0)
        if (move) path.moveTo(a.x * s, a.y * s)
        // Each third is a cubic. Recover its Bézier controls from the mesh samples.
        for (i in 0..6 step 3) {
            val b = at(i + 3)
            val third = (b - a) / 3f
            val u = at(i + 1) - a - third
            val v = at(i + 2) - b + third
            val c1 = a + third + u * 3f - v * 1.5f
            val c2 = b - third + v * 3f - u * 1.5f
            path.cubicTo(c1.x * s, c1.y * s, c2.x * s, c2.y * s, b.x * s, b.y * s)
            a = b
        }
    }

    private fun outline(s: Float) {
        val n = surface.liveSize
        val stride = n + 1
        path.rewind()
        line(0, 1, s, true)
        line(n, stride, s, false)
        line(n * stride + n, -1, s, false)
        line(n * stride, -stride, s, false)
        path.close()
    }

    fun hit(down: Offset, scale: Float, d: Density): Int {
        val local = down - shift * scale
        val mesh = surface
        val handle = nearestHandle(shape.points.indices, local, with(d) { POINT_HIT.toPx() }) { mesh.marker(it) * scale }
        from = shift + mesh.marker(handle ?: GRID_CENTER)
        if (handle != null) {
            mesh.placement.invert(inverse)
            return handle
        }
        outline(scale)
        val x = floor(local.x).toInt()
        val y = floor(local.y).toInt()
        if (Region().setPath(path, Region(x, y, x + 1, y + 1))) return DRAG_NONE
        val contour = path.approximate(0.05f * scale)
        val a = shift + mesh.marker(0)
        bounds.set(a.x, a.y, a.x, a.y)
        for (i in 1 until contour.size step 3) {
            bounds.union(shift.x + contour[i] / scale, shift.y + contour[i + 1] / scale)
        }
        return DRAG_MOVE
    }

    private fun moveAxis(delta: Float, lo: Float, center: Float, hi: Float, size: Float, thr: Float): Float {
        var best = delta
        var distance = Float.POSITIVE_INFINITY
        fun consider(target: Float) {
            val d = abs(target - delta)
            if (d <= thr && d < distance) {
                best = target
                distance = d
            }
        }
        fun guide(at: Float) {
            consider(at - center)
            consider(at - lo)
            consider(at - hi)
        }
        consider(-lo)
        consider(size - hi)
        guide(size / 2)
        guide(center)
        return best
    }

    fun move(delta: Offset, snap: Float): Offset {
        val x = moveAxis(delta.x, bounds.left, from.x, bounds.right, width, snap)
        val y = moveAxis(delta.y, bounds.top, from.y, bounds.bottom, height, snap)
        return Offset(x.roundToInt().toFloat(), y.roundToInt().toFloat())
    }

    fun drag(i: Int, start: List<Offset>, delta: Offset, snap: Float) {
        val raw = from + delta
        vector[0] = snapTarget(raw.x, width, snap)?.minus(from.x) ?: delta.x
        vector[1] = snapTarget(raw.y, height, snap)?.minus(from.y) ?: delta.y
        inverse.mapVectors(vector)
        val points = if (vector[0] == 0f && vector[1] == 0f) start else start.toMutableList().apply {
            this[i] = start[i] + Offset(vector[0], vector[1])
        }
        shape = shape.copy(points = points)
    }

    fun DrawScope.drawGrid(s: Float) {
        val mesh = surface
        outline(s)
        val stride = mesh.liveSize + 1
        for (i in 1..2) {
            val at = i * mesh.liveSize / 3
            line(at, stride, s, true)
            line(at * stride, 1, s, true)
        }
        translate(shift.x * s, shift.y * s) {
            drawHandleLines(0.5.dp) { drawContext.canvas.nativeCanvas.drawPath(path, it) }
            for (i in shape.points.indices) drawHandle(mesh.marker(i) * s)
        }
    }
}
