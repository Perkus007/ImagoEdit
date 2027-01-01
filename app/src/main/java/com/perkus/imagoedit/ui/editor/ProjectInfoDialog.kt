package com.perkus.imagoedit.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.AppViewModel
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.ProjectFiles
import com.perkus.imagoedit.data.ProjectInfo
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.CenteredDialog
import com.perkus.imagoedit.ui.common.DialogCard
import com.perkus.imagoedit.ui.common.ReportBusyOperation
import com.perkus.imagoedit.ui.common.byteSize
import com.perkus.imagoedit.ui.common.coloredStringResource
import com.perkus.imagoedit.ui.common.scrollbar
import com.perkus.imagoedit.ui.common.sizeFormat
import java.text.NumberFormat
import kotlinx.coroutines.ensureActive

@Composable
internal fun ProjectInfoDialog(
    vm: AppViewModel, levels: Levels, select: SelectTool, tool: EditorTool?, onDismiss: () -> Unit
) = CenteredDialog(onDismiss, 8.dp, topMargin = BAR_H + 2.dp) {
    val info by produceState<ProjectInfo?>(null, vm) {
        runCatching {
            val local = select.historyBytes + ((tool as? CanvasTool<*>)?.historyBytes() ?: 0L)
            vm.projectInfo(local)
        }.onSuccess { value = it }.onFailure {
            ensureActive()
            onDismiss()
            vm.reportFailure("project info", it)
        }
    }
    info?.let { project ->
        DialogCard(null, Modifier.padding(bottom = 8.dp).width(432.dp)) {
            var layerSelected by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                PanelTab(R.string.info_project, !layerSelected, Modifier.weight(1f)) { layerSelected = false }
                PanelTab(R.string.info_selected_layer, layerSelected, Modifier.weight(1f)) { layerSelected = true }
            }
            ProjectUsage(project, levels.displayCopyBytes(), Modifier.layout { measurable, constraints ->
                val page = measurable.measure(constraints)
                layout(page.width, page.height) {
                    if (!layerSelected) page.place(0, 0)
                }
            })
        }
    } ?: ReportBusyOperation()
}

@Composable
private fun ProjectUsage(info: ProjectInfo, gpuBytes: Long, modifier: Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { sizeFormat(locale) }
    val scroll = rememberScrollState()
    Column(modifier.fillMaxWidth().scrollbar(scroll).verticalScroll(scroll).padding(6.dp), Arrangement.spacedBy(2.dp)) {
        SizeRow(R.string.info_disk_total, format.byteSize(info.disk), total = true)
        Column(Modifier.padding(start = 12.dp), Arrangement.spacedBy(2.dp)) {
            FileSection(info.staging, format, saved = false)
            info.saved?.let { FileSection(it, format, saved = true) }
        }
        SizeRow(R.string.info_ram, "≈ ${format.byteSize(info.originals + gpuBytes + info.temporary)}", total = true)
        SizeRow(R.string.info_layer_originals, format.byteSize(info.originals))
        SizeRow(R.string.info_gpu_copies, format.byteSize(gpuBytes))
        SizeRow(R.string.info_temporary_ram, "≈ ${format.byteSize(info.temporary)}")
    }
}

@Composable
private fun FileSection(files: ProjectFiles, format: NumberFormat, saved: Boolean) {
    SizeRow(if (saved) R.string.info_saved else R.string.info_staging, format.byteSize(files.total), total = true)
    SizeRow(if (saved) R.string.info_saved_metadata else R.string.info_metadata, format.byteSize(files.metadata))
    val images = format.byteSize(files.images)
    if (saved) SizeRow(R.string.info_layers, "$images (${files.count})") else SizeRow(R.string.info_images, images)
    SizeRow(R.string.info_patches, format.byteSize(files.patches))
    SizeRow(R.string.info_masks, format.byteSize(files.masks))
}

@Composable
private fun SizeRow(title: Int, amount: String, total: Boolean = false) {
    val label = coloredStringResource(title)
    val weight = if (total) FontWeight.Bold else FontWeight.Normal
    val padding = when {
        !total -> Modifier.padding(start = 12.dp)
        title == R.string.info_disk_total -> Modifier
        else -> Modifier.padding(top = 6.dp)
    }
    Row(Modifier.fillMaxWidth().then(padding), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 18.sp, fontWeight = weight)
        Text(amount, color = label.spanStyles.firstOrNull()?.item?.color ?: Color.Unspecified,
            fontSize = 14.sp, lineHeight = 18.sp, fontWeight = weight)
    }
}
