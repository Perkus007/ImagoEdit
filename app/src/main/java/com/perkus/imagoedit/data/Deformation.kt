package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.sqrt

internal const val GRID_CENTER = 12

// Coons patch through the twelve boundary points, plus a center displacement vanishing on every edge.
internal class Deformation(private val p: List<Offset>, private val original: Rect, bounds: RectF, frame: ContentTransform) {
    val placement = frame.matrix(bounds.centerX(), bounds.centerY(), bounds.width(), bounds.height())
    private val winding = if (frame.flipH == frame.flipV) 1f else -1f
    private val divisions: Int
    init {
        var bend = p[GRID_CENTER].getDistance()
        for (i in 0 until GRID_CENTER step 3) bend = maxOf(bend, p[i + 1].getDistance(), p[i + 2].getDistance())
        val twist = (p[0] - p[3] + p[6] - p[9]).getDistance()
        val scale = maxOf(frame.w / bounds.width(), frame.h / bounds.height())
        divisions = 18 * ceil(sqrt((160f * bend + 4f * twist) * scale) / 18).toInt().coerceIn(3, 42)
    }

    val liveSize = minOf(divisions, 90)
    val live = mesh(liveSize)
    val localBounds = live.bounds(liveSize)

    init { place(live, liveSize) }

    private fun place(xy: FloatArray, n: Int) {
        placement.mapPoints(xy, 0, xy, 0, (n + 1) * (n + 1))
    }

    fun marker(i: Int): Offset {
        val n = liveSize
        val at = i % 3 * (n / 3)
        val k = 2 * when (i / 3) {
            0 -> at
            1 -> at * (n + 1) + n
            2 -> n * (n + 1) + n - at
            3 -> (n - at) * (n + 1)
            else -> n / 2 * (n + 2)
        }
        return Offset(live[k], live[k + 1])
    }

    private fun edge(a: Int, b: Int, first: Int, second: Int, n: Int): Array<Offset> {
        val span = p[b] - p[a]
        val f = p[first]
        val g = p[second]
        val length = span.getDistance()
        val axis = if (length > 0f) span / length else Offset.Zero
        fun project(v: Offset) = axis.x * v.x + axis.y * v.y
        val alongF = project(f)
        val alongG = project(g)
        val normalF = f - axis * alongF
        val normalG = g - axis * alongG
        val third = length / 3f
        val d0 = third + alongF
        val d1 = third + alongG - alongF
        val d2 = third - alongG
        // Monotone Hermite along the edge keeps ordered markers from folding the image.
        fun slope(x: Float, y: Float) = if (x * y <= 0f) 0f else x * (2f * y / (x + y))
        val m1 = slope(d0, d1) - third
        val m2 = slope(d1, d2) - third
        fun hermite(t: Float, l: Float, r: Float, u: Float, v: Float): Float {
            val k = 1f - t
            return l + (r - l) * t * t * (3f - 2f * t) + t * k * (u * k - v * t)
        }
        return Array(n + 1) { i ->
            val t = i.toFloat() / n
            val q = 3f * t
            val along = when {
                q <= 1f -> hermite(q, 0f, alongF, alongF, m1)
                q >= 2f -> hermite(q - 2f, alongG, 0f, m2, -alongG)
                else -> hermite(q - 1f, alongF, alongG, m1, m2)
            }
            axis * along + (normalF * (2f - q) + normalG * (q - 1f)) * (4.5f * t * (1f - t))
        }
    }

    private fun mesh(n: Int): FloatArray {
        val top = edge(0, 3, 1, 2, n)
        val bottom = edge(9, 6, 8, 7, n)
        val left = edge(0, 9, 11, 10, n)
        val right = edge(3, 6, 4, 5, n)
        val m = n / 2
        var bends = Offset.Zero
        for (i in 0 until GRID_CENTER step 3) bends += p[i + 1] + p[i + 2]
        val center = bends * (3f / 8f) + p[GRID_CENTER] - (left[m] + right[m] + top[m] + bottom[m]) / 2f
        // Keep fold depth in source space, independent of the frame.
        val count = (n + 1) * (n + 1)
        val xy = FloatArray(3 * count)
        val width = original.width()
        val height = original.height()
        var k = 0
        var z = 2 * count
        for (j in 0..n) {
            val v = j.toFloat() / n
            val y = v * height
            val a = lerp(p[0], p[9], v) + left[j]
            val b = lerp(p[3], p[6], v) + right[j]
            val bend = center * (16f * v * (1f - v))
            for (i in 0..n) {
                val u = i.toFloat() / n
                val q = lerp(a, b, u) + lerp(top[i], bottom[i], v) + bend * (u * (1f - u))
                xy[k++] = q.x
                xy[k++] = q.y
                xy[z++] = (q - Offset(u * width, y)).getDistanceSquared()
            }
        }
        return xy
    }

    val folded by lazy {
        val stride = 2 * (liveSize + 1)
        for (row in 0 until liveSize) {
            var a = row * stride
            repeat(liveSize) {
                val d = a + stride
                val dx = live[d + 2] - live[a]
                val dy = live[d + 3] - live[a + 1]
                if (((live[a + 2] - live[a]) * dy - (live[a + 3] - live[a + 1]) * dx) * winding < 0f ||
                    ((live[d] - live[a]) * dy - (live[d + 1] - live[a + 1]) * dx) * winding > 0f) return@lazy true
                a += 2
            }
        }
        false
    }

    fun orderTriangles(keys: LongArray, indices: ShortArray) {
        val stride = liveSize + 1
        val z = 2 * stride * stride
        var k = 0
        for (row in 0 until liveSize) for (col in 0 until liveSize) {
            val a = row * stride + col
            val diagonal = live[z + a] + live[z + a + stride + 1]
            for (side in 0..1) {
                val depth = diagonal + live[z + a + (if (side == 0) 1 else stride)]
                keys[k++] = (depth.toRawBits().toLong() shl 32) or (2 * a + side).toLong()
            }
        }
        keys.sort()
        k = 0
        for (key in keys) {
            val id = key.toInt()
            val a = id / 2
            indices[k++] = a.toShort()
            indices[k++] = (a + if ((id and 1) == 0) 1 else stride).toShort()
            indices[k++] = (a + stride + 1).toShort()
        }
    }

    private fun FloatArray.bounds(n: Int, rows: FloatBuffer? = null): RectF {
        var l = Float.POSITIVE_INFINITY
        var t = Float.POSITIVE_INFINITY
        var r = Float.NEGATIVE_INFINITY
        var b = Float.NEGATIVE_INFINITY
        var prevMin = t
        var prevMax = b
        var i = 0
        for (row in 0..n) {
            var lo = Float.POSITIVE_INFINITY
            var hi = Float.NEGATIVE_INFINITY
            repeat(n + 1) {
                val x = this[i++]
                val y = this[i++]
                l = minOf(l, x)
                r = maxOf(r, x)
                lo = minOf(lo, y)
                hi = maxOf(hi, y)
            }
            if (row > 0 && rows != null) rows.put(minOf(prevMin, lo)).put(maxOf(prevMax, hi))
            prevMin = lo
            prevMax = hi
            t = minOf(t, lo)
            b = maxOf(b, hi)
        }
        return RectF(l, t, r, b)
    }

    private val geometry by lazy {
        val n = divisions
        val xy = if (n == liveSize) live else mesh(n).also { place(it, n) }
        val vertices = ByteBuffer.allocateDirect((xy.size + 2 * n) * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        vertices.put(xy)
        val bounds = Rect().also { xy.bounds(n, vertices).roundOut(it) }
        vertices.rewind()
        vertices to bounds
    }

    fun render(src: Bitmap, clip: Rect, level: Int = 0, checkActive: () -> Unit = {}): Pair<Bitmap, Rect>? {
        val [vertices, bounds] = geometry
        val rect = Rect(bounds)
        if (rect.isEmpty || !rect.intersect(clip)) return null
        val step = 1 shl level
        val w = (rect.width() + step - 1) / step
        val h = (rect.height() + step - 1) / step
        checkActive()
        val out = src.blankLike(w, h)
        try {
            val rows = (131072 / w).coerceIn(8, 128)
            parallel((h + rows - 1) / rows) { _, i ->
                checkActive()
                Kernels.deform(src, out, vertices, divisions, rect.left, rect.top, step, i * rows, minOf(h, (i + 1) * rows))
            }
            return out to rect
        } catch (e: Throwable) {
            out.recycle()
            throw e
        }
    }
}
