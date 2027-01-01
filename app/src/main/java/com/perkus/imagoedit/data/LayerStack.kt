package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace.Rgb
import androidx.core.graphics.withSave

/** At each pixel only the plane of the last contributing layer is occupied. */
internal class LayerStack(val width: Int, val height: Int, private val output: Bitmap? = null) {
    private val planes = LinkedHashMap<Rgb, Bitmap>()
    private val paints = MaskPaints()
    private val mix = tilePaint()
    private val active = LinkedHashSet<Bitmap>()
    private val scratch = HashMap<Rgb, Bitmap>()

    init { if (output != null) planes[output.rgb] = output }

    fun reset(spaces: Set<Rgb>) {
        active.clear()
        planes.keys.retainAll(spaces)
        scratch.keys.retainAll(spaces)
    }

    fun draw(space: Rgb, blend: BlendMode, render: (Canvas, BlendMode) -> Unit) {
        val cached = planes[space]
        val plane = cached ?: space.bitmap(width, height).also { planes[space] = it }
        if (active.add(plane) && cached != null && plane !== output) plane.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(plane)
        if (active.size == 1) return render(canvas, blend)
        val band = if (output == null) height else minOf(height, TILE)
        var top = 0
        while (top < height) {
            val h = minOf(band, height - top)
            val layer = scratch[space]?.takeIf { it.height == h }?.apply { eraseColor(Color.TRANSPARENT) }
                ?: space.bitmap(width, h).also { scratch.put(space, it)?.recycle() }
            val c = Canvas(layer)
            c.translate(0f, -top.toFloat())
            render(c, BlendMode.SRC_OVER)
            for (other in active) if (other !== plane) {
                Kernels.moveBackdrop(other, plane, layer, top, blend == BlendMode.SRC_OVER, other.colorTables, plane.colorTables)
            }
            mix.blendMode = blend
            canvas.drawBitmap(layer, 0f, top.toFloat(), mix)
            top += h
        }
    }

    fun add(l: Layer, bmp: Bitmap?, mask: LayerMask?, patch: Tiles?, left: Int = 0, top: Int = 0, kx: Float = 1f, ky: Float = kx) {
        if (l.opacity == 0 || (l.y + l.h) * ky <= top || l.y * ky >= top + height || (l.x + l.w) * kx <= left || l.x * kx >= left + width) return
        draw(l.rgb(bmp), l.blend.mode) { canvas, blend ->
            canvas.withSave {
                translate(-left.toFloat(), -top.toFloat())
                concat(l.fileToCanvas(kx = kx, ky = ky))
                drawMasked(bmp, l.fileW, l.fileH, mask, patch, maxOf(kx, ky), l.alpha255, kx != 1f || ky != 1f, paints, blend = blend)
            }
        }
    }

    fun show(canvas: Canvas, x: Float, y: Float) {
        for (plane in active) if (plane !== output) canvas.drawBitmap(plane, x, y, null)
    }

    fun finish() {
        if (output != null) show(Canvas(output), 0f, 0f)
        for (plane in planes.values) if (plane !== output) plane.recycle()
        scratch.values.forEach { it.recycle() }
    }
}
