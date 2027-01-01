package com.perkus.imagoedit.ui.editor

import android.graphics.ColorSpace.Rgb
import androidx.compose.runtime.Stable
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.EnumOption

@Stable
class EditorToolOptions(settings: AppSettings) {
    val tool = EnumOption(settings, "tool", Tool.entries)
    val selection = SelectionOptions(settings)
    val drawing = BrushOptions(settings, "drawing.brush")
    val color = ColorOptions(settings, "color")
    val stamp = StampOptions(settings)
    val eraser = BrushOptions(settings, "eraser.brush")
    val blur = BrushOptions(settings, "blur.finger", listOf(BrushParam.Size, BrushParam.Hardness, BrushParam.Blur)) // Legacy preference prefix
    val text = TextOptions(settings)
    val selectionTransform = SelectionTransformOptions(settings)
    val fillStroke = FillStrokeOptions(settings)
    val transition = TransitionOptions(settings)
    val shade = ColorOptions(settings, "shade.color", 0xFFFF9900.toInt())
    val replaceColor = ReplaceColorOptions(settings)
    val effect = EffectOptions(settings)
    private val colors = replaceColor.samples + listOf(color, fillStroke.color, text.color, shade, replaceColor.to, effect.shadowColor, effect.glowColor)

    fun target(space: Rgb) {
        colors.forEach { it.target = space }
    }
}
