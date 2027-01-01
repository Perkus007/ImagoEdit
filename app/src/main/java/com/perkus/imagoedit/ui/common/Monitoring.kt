package com.perkus.imagoedit.ui.common

import android.app.ActivityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

internal val LocalRamUsage = staticCompositionLocalOf<State<String>> { error("ScreenFrame missing") }

internal fun sizeFormat(locale: Locale) = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }

private fun NumberFormat.gigabytes(bytes: Long) = "${format(bytes / 1_000_000_000.0)} Gb"

internal fun NumberFormat.byteSize(bytes: Long) = when {
    bytes >= 1_000_000_000 -> gigabytes(bytes)
    bytes >= 1_000_000 -> "${format(bytes / 1_000_000.0)} Mb"
    bytes >= 1_000 -> "${format(bytes / 1_000.0)} Kb"
    else -> "${format(bytes)} B"
}

@Composable
internal fun RamBar(
    buttonsPerSide: Int, maxGap: Dp, modifier: Modifier = Modifier,
    start: @Composable RowScope.() -> Unit, end: @Composable RowScope.() -> Unit
) {
    BoxWithConstraints(modifier) {
        val available = maxWidth - BAR_H * (2 * buttonsPerSide)
        val width = available.coerceIn(0.dp, 168.dp)
        val gap = ((available - width) / (2 * buttonsPerSide)).coerceIn(0.dp, maxGap)
        Bar(arrangement = Arrangement.Start) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(gap), Alignment.CenterVertically, content = start)
            RamUsage(width)
            Row(Modifier.weight(1f), Arrangement.spacedBy(gap, Alignment.End), Alignment.CenterVertically, content = end)
        }
    }
}

@Composable
internal fun rememberRamUsage(): State<String> {
    val context = LocalContext.current
    val locales = LocalConfiguration.current.locales
    return produceState("…", context, locales) {
        withContext(Dispatchers.IO) {
            val manager: ActivityManager = context.getSystemService(ActivityManager::class.java)
            val system = ActivityManager.MemoryInfo()
            val format = sizeFormat(locales[0])
            val total by lazy(LazyThreadSafetyMode.NONE) { format.gigabytes(system.totalMem) }
            while (true) {
                manager.getMemoryInfo(system)
                value = "${format.gigabytes(system.totalMem - system.availMem)} / $total"
                delay(1.seconds)
            }
        }
    }
}

@Composable
private fun RamUsage(width: Dp) {
    val amount by LocalRamUsage.current
    val fontSize = if (width < 150.dp) 12.sp else 14.sp
    Text("RAM\n$amount", Modifier.width(width), fontSize = fontSize, lineHeight = fontSize,
        textAlign = TextAlign.Center, softWrap = false)
}
