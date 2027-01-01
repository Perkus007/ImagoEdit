package com.perkus.imagoedit.ui.editor

import android.graphics.ColorSpace.Rgb
import android.graphics.Point
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.Joined
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.MAX_PCT
import com.perkus.imagoedit.data.PERCENT
import com.perkus.imagoedit.data.Recolor
import com.perkus.imagoedit.data.SAMPLES
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.TILE
import com.perkus.imagoedit.data.WORKERS
import kotlin.math.floor

@Stable
class ReplaceColorOptions(settings: AppSettings) {
    val samples = List(SAMPLES) { ColorOptions(settings, "replace.from$it") }
    val used = List(SAMPLES) { if (it == 0) null else BoolOption(settings, "replace.used$it", false) }
    val to = ColorOptions(settings, "replace.to")
    val toOpacity = IntOption(settings, "replace.toOpacity", 0..MAX_OPACITY, MAX_OPACITY)
    val amount = IntOption(settings, "replace.amount", PERCENT, MAX_PCT)
    val threshold = IntOption(settings, "replace.threshold", PERCENT, MAX_PCT / 2)
    var contiguous by mutableStateOf(false)

    private val on get() = samples.filterIndexed { i, _ -> used[i]?.value != false }

    /** Where the used samples were picked: Contiguous's seeds; none — Contiguous is off */
    val seeds get() = on.mapNotNull { it.picked }

    /** Replace color's; reads each setting's state */
    fun recolor(space: Rgb) = Recolor(on.map { it.ink(space).bytes }, to.ink(space).bytes, toOpacity.value / MAX_OPACITY.toFloat(), threshold.value / MAX_PCT.toFloat(),
        amount.value / MAX_PCT.toFloat(), seeds.takeIf { contiguous && it.isNotEmpty() }?.map { Point(floor(it.x).toInt(), floor(it.y).toInt()) })
}

@Stable
internal class ReplaceColorState(target: Drawn, selection: Selection?, val options: ReplaceColorOptions) :
    ColorTransformPreview(target, selection), EffectState {

    override fun stroke() = colorStroke(recolor = options.recolor(space).takeUnless { it.idle })

    override suspend fun renderColors() {
        var joinedFor: Recolor? = null
        var joined: Joined? = null
        val masks = arrayOfNulls<ByteArray>(WORKERS)
        previewTiles({ options.recolor(space) }, Recolor::idle) { color, region, copies ->
            val key = color.copy(to = 0, opacity = 0f, amount = 0f)
            if (key != joinedFor) {
                joined = color.joined(area, toFile) { worker, x, y -> reader(worker).read(x, y) }
                joinedFor = key
            }
            // Replace at full resolution so small matching areas survive downsampling.
            val tiles = sampled(region, copies) { worker, px, x, y ->
                val mask = joined?.let { connected ->
                    val bytes = masks[worker] ?: ByteArray(TILE * TILE).also { masks[worker] = it }
                    connected.at(x, y, bytes)
                    bytes
                }
                color.swap(px, only = mask)
            }
            grid(region, tiles, copies)
        }
    }
}
