package com.perkus.imagoedit.ui.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.EnumOption
import com.perkus.imagoedit.ui.common.AppIcons

/** name is persisted */
enum class StampStyle(override val icon: ImageVector, override val title: Int) : ToolStyle {
    Stamp(AppIcons.Stamp, R.string.tool_stamp), Healing(AppIcons.HealingBrush, R.string.style_healing)
}

@Stable
class StampOptions(settings: AppSettings) {
    val style = EnumOption(settings, "stamp.style", StampStyle.entries)
    val brush = BrushOptions(settings, "stamp.brush")
    var source by mutableStateOf(false) // On — a tap or drag places the source point, then it goes off
}

@Composable
fun StampPanel(o: StampOptions, open: ToolPopup?, onOpen: (OpenPopup) -> Unit) {
    StyleBtn(o.style, open, onOpen)
    BrushBtn(o.brush, open, onOpen)
    RoundBtn(AppIcons.Locate, o.source, TOOL_BUTTON_TOP_PADDING) { o.source = !o.source }
}
