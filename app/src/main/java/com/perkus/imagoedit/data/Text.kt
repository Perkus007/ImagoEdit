package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.tan

const val TEXT_REF = 1000f // кегль раскладки, px: крупный — getTextBounds точен

private val posEdgeFactor by lazy { letterSpacingEdgeFactor(1f) }
private val negEdgeFactor by lazy { letterSpacingEdgeFactor(-0.5f) }

/** StaticLayout (TextLine) may strip half of letterSpacing at line edges while Paint.getTextBounds keeps it */
private fun letterSpacingEdgeFactor(spacing: Float): Float {
    val p = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.BLACK
        textSize = 200f
        letterSpacing = spacing
    }
    val probe = "MM"
    val r = Rect()
    p.getTextBounds(probe, 0, probe.length, r)
    if (r.isEmpty) return 0f
    val l = StaticLayout.Builder.obtain(probe, 0, probe.length, p, ceil(Layout.getDesiredWidth(probe, p)).toInt().coerceAtLeast(1)).build()
    val pad = 200
    val bmp = createBitmap(l.width + pad * 2, l.height.coerceAtLeast(1))
    Canvas(bmp).run {
        translate(pad.toFloat(), 0f)
        l.draw(this)
    }
    val px = IntArray(bmp.width * bmp.height)
    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
    bmp.recycle()
    var minX = bmp.width
    for (i in px.indices) if (px[i] ushr 24 != 0) {
        val x = i % bmp.width
        if (x < minX) minX = x
    }
    if (minX == bmp.width) return 0f
    val dx = (minX - pad) - r.left
    val half = spacing * p.textSize / 2f
    return if (abs(dx + half) < abs(dx)) -0.5f else 0f
}

/** [text] at TEXT_REF px, a line per paragraph, [align]ed; [spacing] in em. [w]×[h] — the ink's box (no ink → the lines'). The frame stretches it.
The paint is mutable → one thread per instance */
class TextLayout(text: String, typeface: Typeface, align: Layout.Alignment, spacing: Float, lineSpacing: Float, slant: Int) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        this.typeface = typeface
        textSize = TEXT_REF
        textSkewX = -tan(Math.toRadians(slant.toDouble())).toFloat()
        letterSpacing = spacing
    }
    private val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, ceil(Layout.getDesiredWidth(text, paint)).toInt().coerceAtLeast(1))
        .setAlignment(align)
        .setLineSpacing(0f, 1f + lineSpacing)
        .build()
    private val box = RectF().apply {
        val r = Rect()
        val shift = if (spacing == 0f) 0f else (if (spacing > 0f) posEdgeFactor else negEdgeFactor) * spacing * TEXT_REF
        for (i in 0 until layout.lineCount) {
            paint.getTextBounds(text, layout.getLineStart(i), layout.getLineVisibleEnd(i), r)
            if (r.isEmpty) continue
            val x = layout.getLineLeft(i) + shift
            val y = layout.getLineBaseline(i).toFloat()
            union(r.left + x, r.top + y, r.right + x, r.bottom + y)
        }
        if (isEmpty) set(0f, 0f, layout.width.toFloat(), layout.height.toFloat())
    }
    val w = ceil(box.width()).toInt()
    val h = ceil(box.height()).toInt()

    fun draw(c: Canvas, color: Ink) {
        color.applyTo(paint)
        c.withTranslation((w - box.width()) / 2 - box.left, (h - box.height()) / 2 - box.top) {
            layout.draw(this)
        }
    }

    /** Into a new bitmap over ContentTransform.layerRect; null — off the canvas */
    fun render(t: ContentTransform, color: Ink, cw: Int, ch: Int): Pair<Bitmap, Rect>? {
        val r = t.layerRect(cw, ch, w, h) ?: return null
        val bmp = color.space.bitmap(r.width(), r.height())
        Canvas(bmp).run {
            translate(-r.left.toFloat(), -r.top.toFloat())
            concat(t.matrix(w, h, 0))
            draw(this, color)
        }
        return bmp to r
    }
}
