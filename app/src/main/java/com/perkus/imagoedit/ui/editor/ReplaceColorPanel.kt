package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.Feedback
import com.perkus.imagoedit.data.PERCENT
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.DISABLED_ALPHA

private val REPLACE = listOf(R.string.intensity, R.string.tolerance)

@Composable
internal fun ReplaceColorPanel(o: ReplaceColorOptions, picture: PipetteSource, onPopup: (OpenPopup?) -> Unit, modifier: Modifier, onConfirm: () -> Unit) =
    BottomToolPanel(modifier, primaryRow = {
        ColorPick(R.string.correction_sample, o.samples, null, picture, onPopup, used = o.used)
        ColorPick(R.string.correction_replace_with, listOf(o.to), ColorOpacity(o.toOpacity), picture, onPopup, Modifier.weight(1f))
    }, secondaryRow = {
        AlignedSlider(REPLACE[0], REPLACE, o.amount.value, PERCENT) { o.amount.value = it }
        ToggleBtn(AppIcons.LinkVertical, o.contiguous, enabled = o.seeds.isNotEmpty(), rotation = { 90f }) { o.contiguous = !o.contiguous }
    }, fieldsGap = 16.dp) {
        AlignedSlider(REPLACE[1], REPLACE, o.threshold.value, PERCENT) { o.threshold.value = it }
        ConfirmBtn(onConfirm)
    }

/** [label] and swatches opening the color panel; [opacity] — their opacity slider. [used] — each swatch's (null — always used): a long press toggles it,
unused — translucent, crossed eye, a tap does nothing */
@Composable
private fun ColorPick(label: Int, colors: List<ColorOptions>, opacity: ColorOpacity?, picture: PipetteSource, onPopup: (OpenPopup?) -> Unit, modifier: Modifier = Modifier,
    used: List<BoolOption?> = emptyList()) =
    Row(modifier, Arrangement.spacedBy(8.dp, Alignment.End), Alignment.CenterVertically) {
        FieldText(stringResource(label))
        colors.forEachIndexed { i, c ->
            val u = used.getOrNull(i)
            val off = u?.value == false
            ColorBtn(c, opacity, picture, { if (!off) onPopup(it) }, Modifier.alpha(if (off) DISABLED_ALPHA else 1f), PANEL_BUTTON_SIZE, u?.let { b -> { Feedback.tap(); b.value = !b.value } },
                if (off) AppIcons.EyeOff else null)
        }
    }
