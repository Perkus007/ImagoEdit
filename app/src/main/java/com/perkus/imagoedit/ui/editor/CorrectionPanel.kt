package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.perkus.imagoedit.data.Correction

@Composable
internal fun CorrectionOverlay(s: CorrectionState, picture: PipetteSource, open: ToolPopup?, onPopup: (OpenPopup?) -> Unit) {
    val correction = s.open ?: return
    Box(Modifier.fillMaxSize()) {
        SlidingToolPanel(hidden = open == ToolPopup.Color) {
            val width = Modifier.width(IntrinsicSize.Max)
            when {
                correction == Correction.Levels -> LevelsPanel(s, width)
                correction == Correction.Shade -> ShadePanel(s, picture, onPopup, width)
                correction.sliders.size > 3 -> PagedPanel(s, correction, width)
                else -> SlidersPanel(s, correction, width)
            }
        }
    }
}

@Composable
private fun SlidersPanel(s: CorrectionState, k: Correction, modifier: Modifier) {
    val second: (@Composable RowScope.() -> Unit)? = if (k.sliders.size > 1) { { CorrectionSlider(s, k, 1) } } else null
    val third: (@Composable RowScope.() -> Unit)? = if (k.sliders.size > 2) { { CorrectionSlider(s, k, 2) } } else null
    BottomToolPanel(modifier, primaryRow = { CorrectionSlider(s, k, 0) }, secondaryRow = second, fields = third)
}

@Composable
private fun PagedPanel(s: CorrectionState, k: Correction, modifier: Modifier) {
    val page = remember { mutableIntStateOf(0) }
    BottomToolPanel(modifier, primaryRow = {
        PagedRow(page, up = true) { CorrectionSlider(s, k, 2 * it) }
    }, secondaryRow = {
        PagedRow(page, up = false) { CorrectionSlider(s, k, 2 * it + 1) }
    })
}

@Composable
private fun ShadePanel(s: CorrectionState, picture: PipetteSource, onPopup: (OpenPopup?) -> Unit, modifier: Modifier) =
    BottomToolPanel(modifier, primaryRow = {
        CorrectionSlider(s, Correction.Shade, 0)
        ColorBtn(s.shade, null, picture, onPopup, Modifier, PANEL_BUTTON_SIZE)
    }, secondaryRow = { CorrectionSlider(s, Correction.Shade, 1) })

@Composable
private fun RowScope.CorrectionSlider(s: CorrectionState, k: Correction, index: Int) =
    AlignedSlider(k.sliders[index], k.sliders, s.value(k, index), k.range, resettable = k.range.first < 0) { s.setValue(k, index, it) }
