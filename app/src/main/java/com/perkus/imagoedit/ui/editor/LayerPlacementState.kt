package com.perkus.imagoedit.ui.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.toOpacity
import kotlin.math.roundToInt

/** A layer's frame and opacity, previewed under [layerId]. */
@Stable
sealed class LayerPlacementState<S>(val layerId: Long, cw: Int, ch: Int, initial: ContentTransform, initialOpacity: Int) :
    RotatableFrameState<S>(cw, ch, initial) {
    var opacity by mutableIntStateOf(initialOpacity)
        protected set
    val alpha get() = opacity / MAX_OPACITY.toFloat()

    internal open val contentPreview: (DrawScope.(Float, Int, Int) -> Unit)? get() = null

    protected abstract val originalSize: Size

    private var fitted: ContentTransform? = null // the last fit: rounding makes a refit of it unstable, so it's compared as is

    /** [w]×[h] centered, the bounds' left/top on whole px (as center snapping) */
    private fun centered(w: Float, h: Float): ContentTransform {
        val b = transform.copy(cx = 0f, cy = 0f, w = w, h = h).bounds()
        return transform.copy(cx = (cw / 2f + b.left).roundToInt() - b.left, cy = (ch / 2f + b.top).roundToInt() - b.top, w = w, h = h)
    }

    /** The bounds fit into the canvas, sides on whole px; on the last fit — the original size. Both centered, angle and flips kept */
    override fun doubleTap() {
        if (empty) return
        val original = originalSize
        hold {
            transform = if (transform == fitted) centered(original.width, original.height) else {
                val b = transform.bounds()
                val k = minOf(cw / b.width(), ch / b.height())
                centered((transform.w * k).roundToInt().toFloat().coerceAtLeast(MIN_ROTATABLE_FRAME_SIDE), (transform.h * k).roundToInt().toFloat().coerceAtLeast(MIN_ROTATABLE_FRAME_SIDE)).also { fitted = it }
            }
        }
    }

    fun setOpacity(value: Float) = edit { opacity = value.toOpacity() }

    fun slideOpacity(value: Int) = hold { opacity = value }
}
