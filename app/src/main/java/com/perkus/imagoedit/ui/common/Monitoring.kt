package com.perkus.imagoedit.ui.common

import android.app.ActivityManager
import android.os.Debug
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.AppViewModel
import com.perkus.imagoedit.R
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun MemoryInfoPanel(vm: AppViewModel) {
    val context = LocalContext.current
    val focused = LocalWindowInfo.current.isWindowFocused
    var device by remember { mutableStateOf("…") }
    var app by remember { mutableStateOf("…") }
    var gpu by remember { mutableStateOf<String?>(null) }
    val locales = LocalConfiguration.current.locales
    val projectId = vm.editing?.id
    var disk by remember(projectId) { mutableStateOf<String?>(null) }
    if (projectId != null) LaunchedEffect(projectId) {
        disk = vm.currentProjectBytes()?.let { Formatter.formatFileSize(context, it) }
    }
    LaunchedEffect(context, locales, focused) {
        if (!focused) return@LaunchedEffect
        withContext(Dispatchers.Default) {
            val manager: ActivityManager = context.getSystemService(ActivityManager::class.java)
            val system = ActivityManager.MemoryInfo()
            val process = Debug.MemoryInfo()
            fun size(bytes: Long) = Formatter.formatFileSize(context, bytes)
            while (true) {
                manager.getMemoryInfo(system)
                Debug.getMemoryInfo(process)
                device = "${size(system.totalMem - system.availMem)} / ${size(system.totalMem)}"
                app = size(process.totalPss * 1024L)
                gpu = process.getMemoryStat("summary.graphics")?.toLongOrNull()
                    ?.takeIf { it > 0 }?.let { size(it * 1024L) }
                delay(1.seconds)
            }
        }
    }
    @Composable
    fun MemoryRow(label: String, amount: String) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(label, Modifier.padding(end = 16.dp), fontSize = 14.sp)
            Text(amount, fontSize = 14.sp)
        }
    }
    MemoryRow("RAM", device)
    MemoryRow(stringResource(R.string.app_name), app)
    gpu?.let { MemoryRow("VRAM", it) }
    disk?.let { MemoryRow(stringResource(R.string.monitor_project), it) }
}
