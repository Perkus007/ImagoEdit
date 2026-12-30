package com.perkus.imagoedit.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(primary = Purple80, secondary = PurpleGrey80, tertiary = Pink80, background = ScreenBg, surface = BarBg)

val SmallShape = RoundedCornerShape(8.dp) // кнопки, поля, плашки
val CardShape = RoundedCornerShape(12.dp) // карточки диалогов

@Composable
fun ImagoEditTheme(fontScale: Float, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
        MaterialTheme(colorScheme = DarkColorScheme, content = content)
    }
}
