package com.perkus.imagoedit.ui.editor

import android.graphics.Bitmap
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.graphics.toArgb
import com.perkus.imagoedit.data.Base
import com.perkus.imagoedit.data.ChannelLevels
import com.perkus.imagoedit.data.Correction
import com.perkus.imagoedit.data.CorrectionTemplate
import com.perkus.imagoedit.data.DetailFilter
import com.perkus.imagoedit.data.Guide
import com.perkus.imagoedit.data.MAX_PCT
import com.perkus.imagoedit.data.Relight
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.TILE
import com.perkus.imagoedit.data.parallel
import com.perkus.imagoedit.data.patchTile
import com.perkus.imagoedit.data.toneOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.util.UUID

@Stable
internal class CorrectionState(target: Drawn, selection: Selection?, val shade: ColorOptions) :
    ColorTransformPreview(target, selection), StrokeTool {
    var open by mutableStateOf<Correction?>(null)
    var templatesOpen by mutableStateOf(false)
    var channel by mutableIntStateOf(0)
    val levels = List(ChannelLevels.CHANNELS) { ChannelLevels.neutral }.toMutableStateList()
    private val values = Correction.entries.map { List(it.sliders.size) { 0 }.toMutableStateList() }
    private val tones = values[Correction.ShadowsHighlights.ordinal]
    override val tone by derivedStateOf { toneOf(values, shade.value.toArgb()) }

    fun value(correction: Correction, index: Int) = values[correction.ordinal][index]

    fun changed(correction: Correction) = when (correction) {
        Correction.Levels -> levels.any { it != ChannelLevels.neutral }
        else -> values[correction.ordinal].any { it != 0 }
    }

    fun setValue(correction: Correction, index: Int, value: Int) {
        values[correction.ordinal][index] = value.coerceIn(correction.range)
    }

    fun template(name: String, id: String = UUID.randomUUID().toString()) =
        CorrectionTemplate(name, values.map { it.toList() }, levels.toList(), shade.hue.value, shade.sat.value, shade.bright.value, id)

    fun restore(template: CorrectionTemplate) {
        Correction.entries.forEach { k -> template.values[k.ordinal].forEachIndexed { i, v -> setValue(k, i, v) } }
        template.levels.forEachIndexed { i, v -> levels[i] = v }
        shade.hue.value = template.hue
        shade.sat.value = template.saturation
        shade.bright.value = template.brightness
    }

    private fun relight() = tones.map { it / MAX_PCT.toFloat() }.let { [h, s, l, d] -> Relight(h, s, l, d, levels.toList()) }

    private fun detailFilter(): DetailFilter? {
        val sharpness = value(Correction.Sharpness, 0)
        val grain = value(Correction.Grain, 0)
        return if (sharpness == 0 && grain == 0) null else DetailFilter(sharpness, grain)
    }

    override fun stroke() = colorStroke(relight = relight().takeUnless { it.idle }, filter = detailFilter()?.on)

    private inner class RelightInput(val whole: Boolean) {
        var tiles: PreviewTiles? = null
        private var applied: DetailFilter? = null

        fun read(region: PreviewRegion, filter: DetailFilter?): PreviewTiles? {
            if (tiles?.at != region || applied != filter) {
                tiles?.recycle()
                tiles = grid(region, sampled(region, whole, filter), false)
                applied = filter
            }
            return tiles
        }
    }

    override suspend fun renderColors() {
        snapshotFlow { open == Correction.ShadowsHighlights || tones.any { it != 0 } }.collectLatest { lit ->
            val whole = RelightInput(true)
            val detail = RelightInput(false)
            try {
                // Build the surroundings before the first slider move, from full-size pixels.
                val base = if (!lit) null else withContext(Dispatchers.Default) {
                    val guide = Guide(area)
                    whole.tiles = grid(overview, sampled(overview, true) { worker, px, x, y -> guide.add(worker, px, x, y) }, false)
                    guide.base()
                }
                previewTiles({ detailFilter() to relight() }, { [filter, light] -> filter == null && light.idle }) { [filter, light], region, copies ->
                    if (light.idle) grid(region, sampled(region, copies, filter), copies)
                    else (if (copies) whole else detail).read(region, filter)?.let { relit(it, light, base, copies) }
                }
            } finally {
                whole.tiles?.recycle()
                detail.tiles?.recycle()
            }
        }
    }

    /** [g]'s px through [r] with the surroundings [base], into new tiles: the old may still be on screen. Off the main thread */
    private fun relit(g: PreviewTiles, r: Relight, base: Base?, copies: Boolean): PreviewTiles? {
        val t = g.px.levels[0]
        val cols = g.px.cols(0)
        val s = 1 shl g.at.level
        val ks = t.indices.filter { t[it] != null }
        val out = arrayOfNulls<Bitmap>(t.size)
        parallel(ks.size) { _, i ->
            val k = ks[i]
            out[k] = patchTile(src).also { r.adjust(t[k]!!, it, k % cols * TILE * s, k / cols * TILE * s, s, base) }
        }
        return grid(g.at, out, copies)
    }
}
