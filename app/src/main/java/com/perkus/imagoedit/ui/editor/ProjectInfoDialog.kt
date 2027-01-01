package com.perkus.imagoedit.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.AppViewModel
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.FileUsage
import com.perkus.imagoedit.data.LayerInfo
import com.perkus.imagoedit.data.ProjectFiles
import com.perkus.imagoedit.data.ProjectInfo
import com.perkus.imagoedit.data.RasterUsage
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.DialogCard
import com.perkus.imagoedit.ui.common.InfoDialog
import com.perkus.imagoedit.ui.common.SIDEBAR_W
import com.perkus.imagoedit.ui.common.byteSize
import com.perkus.imagoedit.ui.common.coloredStringResource
import com.perkus.imagoedit.ui.common.scrollbar
import com.perkus.imagoedit.ui.common.sizeFormat
import com.perkus.imagoedit.ui.common.tapToDismiss
import com.perkus.imagoedit.ui.theme.BtnRed
import kotlinx.coroutines.ensureActive
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun ProjectInfoDialog(
    vm: AppViewModel, levels: Levels, select: SelectTool, tool: EditorTool?, layerId: Long?, onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    var layerSelected by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf<Int?>(null) }
    help?.let { topic ->
        val usage = coloredStringResource(R.string.info_usage_help)
        InfoDialog(if (topic == R.string.info_layer_help) coloredStringResource(topic) + usage else usage) { help = null }
    }
    val project = snapshot(vm, onDismiss) {
        val local = select.historyBytes + ((tool as? CanvasTool<*>)?.historyBytes() ?: 0L)
        vm.projectInfo(local)
    }
    Box(Modifier.fillMaxSize()) {
        val dismiss = Modifier.tapToDismiss(onDismiss)
        if (layerSelected && tool == null) {
            Spacer(Modifier.fillMaxSize().padding(end = SIDEBAR_W).then(dismiss))
            val bar = Modifier.width(SIDEBAR_W).height(BAR_H).then(dismiss)
            Spacer(Modifier.align(Alignment.TopEnd).then(bar))
            Spacer(Modifier.align(Alignment.BottomEnd).then(bar))
        } else Spacer(Modifier.fillMaxSize().then(dismiss))
        if (project == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
            return@Box
        }
        val margin = if (tool == null) SIDEBAR_W + 8.dp else 8.dp
        Box(Modifier.fillMaxSize().padding(start = margin, end = margin, top = BAR_H + 2.dp, bottom = 8.dp), Alignment.TopCenter) {
            DialogCard(null, Modifier.width(432.dp)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                    PanelTab(R.string.info_project, !layerSelected, Modifier.weight(1f),
                        onInfo = { help = R.string.info_usage_help }, alignment = Alignment.CenterHorizontally) { layerSelected = false }
                    PanelTab(R.string.info_selected_layer, layerSelected, Modifier.weight(1f),
                        onInfo = { help = R.string.info_layer_help }, alignment = Alignment.CenterHorizontally) { layerSelected = true }
                }
                val format = remember { sizeFormat(Locale.ENGLISH) }
                val scroll = rememberScrollState()
                val projectScroll = rememberScrollState()
                val state = if (layerSelected) scroll else projectScroll
                val selected = if (layerSelected) key(layerId) {
                    snapshot(vm, onDismiss) { vm.selectedLayerInfo() }
                } else null
                if (layerSelected && selected == null) {
                    Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                    return@DialogCard
                }
                Column(Modifier.fillMaxWidth().scrollbar(state).verticalScroll(state).padding(6.dp), Arrangement.spacedBy(2.dp)) {
                    if (selected == null) ProjectUsage(project, levels.displayCopyUsage(), format)
                    else LayerRows(selected, format, levels.displayCopyUsage(listOfNotNull(selected.bitmap)))
                }
            }
        }
    }
}

@Composable
private fun <T : Any> snapshot(vm: AppViewModel, onDismiss: () -> Unit, load: suspend () -> T): T? =
    produceState<T?>(null, vm) {
        runCatching { load() }.onSuccess { value = it }.onFailure {
            ensureActive()
            onDismiss()
            vm.reportFailure("project info", it)
        }
    }.value

@Composable
private fun ProjectUsage(info: ProjectInfo, copies: FileUsage, format: NumberFormat) {
    SizeRow(R.string.info_disk_total, format.byteSize(info.disk), total = true)
    Column(Modifier.padding(start = 12.dp), Arrangement.spacedBy(2.dp)) {
        FileSection(info.staging, format, saved = false)
        info.saved?.let { FileSection(it, format, saved = true) }
    }
    MemoryRows(info.ram, copies, format, info.temporary)
}

private fun NumberFormat.fileSize(usage: FileUsage) = "${byteSize(usage.bytes)} (${usage.count})"

@Composable
private fun RasterRows(usage: RasterUsage, format: NumberFormat, layer: Boolean) {
    SizeRow(if (layer) R.string.info_original else R.string.info_layer_originals, format.fileSize(usage.originals))
    SizeRow(if (layer) R.string.info_layer_patch else R.string.info_patches, format.fileSize(usage.patches))
    SizeRow(if (layer) R.string.info_layer_mask else R.string.info_masks, format.fileSize(usage.masks))
}

@Composable
private fun MemoryRows(ram: RasterUsage, copies: FileUsage, format: NumberFormat, temporary: FileUsage? = null) {
    val layer = temporary == null
    val total = format.byteSize(ram.bytes + copies.bytes + (temporary?.bytes ?: 0L))
    SizeRow(R.string.info_ram, if (layer) total else "≈ $total", total = true)
    RasterRows(ram, format, layer)
    SizeRow(R.string.info_display_copies, format.fileSize(copies))
    if (temporary != null) SizeRow(R.string.info_temporary_ram, "≈ ${format.fileSize(temporary)}")
}

private fun presence(value: Boolean?) = value?.let { if (it) "Yes" else "No" }

@Composable
private fun LayerRows(selected: LayerInfo, format: NumberFormat, copies: FileUsage) {
    val layer = selected.layer
    val info = selected.facts
    SizeRow(R.string.info_layer_storage, format.byteSize(selected.disk.bytes), total = true)
    RasterRows(selected.disk, format, layer = true)
    MemoryRows(selected.ram, copies, format)

    SizeRow(R.string.info_layer_current, "", total = true)
    SizeRow(R.string.info_layer_blend, layer.blend.name.lowercase().split('_').joinToString(" ") { it.replaceFirstChar(Char::uppercase) })
    SizeRow(R.string.info_layer_opacity, "${layer.opacity}%")
    SizeRow(R.string.info_layer_mask, presence(layer.mask != null))
    SizeRow(R.string.info_layer_patch, presence(layer.patch != null))
    SizeRow(R.string.info_layer_transparency, presence(selected.transparent))

    SizeRow(R.string.info_layer_image, "", total = true)
    SizeRow(R.string.info_layer_format, info.format)
    SizeRow(R.string.info_layer_compression, info.compression)
    SizeRow(R.string.info_layer_resolution, "${info.width} × ${info.height}")
    SizeRow(R.string.info_layer_mp, if (info.megapixels > 0 && info.megapixels < 0.01) "< 0.01" else format.format(info.megapixels))
    SizeRow(R.string.info_layer_ratio, info.ratio)
    SizeRow(R.string.info_layer_density, info.density)

    SizeRow(R.string.info_layer_color, "", total = true)
    SizeRow(R.string.info_layer_model, info.model)
    SizeRow(R.string.info_layer_space, info.space)
    SizeRow(R.string.info_layer_channels, info.channels?.toString())
    SizeRow(R.string.info_layer_depth, info.bits?.let { "$it bits/channel" })
    SizeRow(R.string.info_layer_channel, info.channel)
    SizeRow(R.string.info_layer_range, info.range)
    SizeRow(R.string.info_layer_transfer, info.transfer)
    SizeRow(R.string.info_layer_white, info.white)
    SizeRow(R.string.info_layer_alpha, presence(info.alpha))
    SizeRow(R.string.info_layer_alpha_type, info.alphaType)
    SizeRow(R.string.info_layer_sampling, info.sampling)
    SizeRow(R.string.info_layer_icc, presence(info.icc))
    SizeRow(R.string.info_layer_orientation, info.orientation?.toString())
    SizeRow(R.string.info_layer_exif, presence(info.exif))
}

@Composable
private fun FileSection(files: ProjectFiles, format: NumberFormat, saved: Boolean) {
    SizeRow(if (saved) R.string.info_saved else R.string.info_staging, format.byteSize(files.total), total = true)
    SizeRow(if (saved) R.string.info_saved_metadata else R.string.info_metadata, format.fileSize(files.metadata))
    SizeRow(if (saved) R.string.info_layers else R.string.info_images, format.fileSize(files.images))
    SizeRow(R.string.info_patches, format.fileSize(files.patches))
    SizeRow(R.string.info_masks, format.fileSize(files.masks))
}

@Composable
private fun SizeRow(title: Int, amount: String?, total: Boolean = false) {
    val label = coloredStringResource(title)
    val weight = if (total) FontWeight.Bold else FontWeight.Normal
    val padding = when {
        !total -> Modifier.padding(start = 12.dp)
        title == R.string.info_disk_total || title == R.string.info_layer_storage -> Modifier
        else -> Modifier.padding(top = 6.dp)
    }
    val hasValue = amount != ""
    Row(padding.drawBehind {
        val stroke = 1.dp.toPx()
        val y = size.height + stroke
        drawLine(Color.White.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), stroke)
    }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(label, if (hasValue) Modifier.weight(1f) else Modifier, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = weight)
        if (hasValue) Text(amount ?: "no info", if (total) Modifier else Modifier.weight(0.85f), textAlign = TextAlign.End,
            color = if (amount == null) BtnRed else label.spanStyles.firstOrNull()?.item?.color ?: Color.Unspecified,
            fontSize = 14.sp, lineHeight = 18.sp, fontWeight = weight)
    }
}
