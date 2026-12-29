package com.perkus.imagoedit.ui.menu

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.AppViewModel
import com.perkus.imagoedit.ImageImportQueue
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.MAX_PIXELS
import com.perkus.imagoedit.data.MAX_SIDE
import com.perkus.imagoedit.data.MIN_SIDE
import com.perkus.imagoedit.data.SAFE_PIXELS
import com.perkus.imagoedit.ui.common.AppDialog
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.BusyOverlay
import com.perkus.imagoedit.ui.common.ButtonRow
import com.perkus.imagoedit.ui.common.DialogButton
import com.perkus.imagoedit.ui.common.IconBtn
import com.perkus.imagoedit.ui.common.ImageLimitText
import com.perkus.imagoedit.ui.common.LocalFrame
import com.perkus.imagoedit.ui.common.LocalBusyMemoryAnchor
import com.perkus.imagoedit.ui.common.MemoryInfoPanel
import com.perkus.imagoedit.ui.common.MenuBtn
import com.perkus.imagoedit.ui.common.NumField
import com.perkus.imagoedit.ui.common.Popover
import com.perkus.imagoedit.ui.common.anchored
import com.perkus.imagoedit.ui.common.dismissOnPress
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.BtnGreen
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SideBarBg
import com.perkus.imagoedit.ui.theme.SmallShape
import kotlin.math.sqrt

@Composable
fun rememberImagePicker(vm: AppViewModel): () -> Unit {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val title = stringResource(R.string.choose_app)
    var choosing by remember { mutableStateOf(false) }
    var choice by rememberSaveable { mutableIntStateOf(R.string.import_as_is) }
    val launcher = rememberLauncherForActivityResult(remember { ActivityResultContracts.StartActivityForResult() }) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val data = result.data
        when (choice) {
            R.string.import_folder -> vm.importFolder(resolver, data?.data)
            R.string.import_psd -> data?.data?.let { vm.importPsd(resolver, it) }
            else -> {
                val clip = data?.clipData?.takeIf { choice == R.string.import_multiple && it.itemCount > 0 }
                val files = if (clip == null) listOfNotNull(data?.data) else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                if (files.isNotEmpty()) vm.importImages(resolver, files, choice == R.string.import_reduced)
            }
        }
    }
    fun pick(label: Int) {
        choosing = false
        choice = label
        val intent = when (label) {
            R.string.import_folder -> Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            R.string.import_psd -> Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            else -> {
                val image = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
                if (label == R.string.import_multiple) image.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                Intent.createChooser(image, title)
            }
        }
        try {
            launcher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            vm.reportFailure("picker", e)
        }
    }
    if (choosing) AppDialog(stringResource(R.string.import_image), { choosing = false }, width = null) {
        val psd = R.string.import_psd.takeIf { vm.editing == null }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOfNotNull(R.string.import_as_is, R.string.import_reduced, R.string.import_multiple, R.string.import_folder, psd).forEach { label ->
                DialogButton(stringResource(label), BtnGray, Modifier.fillMaxWidth()) { pick(label) }
            }
        }
    }
    return remember { { choosing = true } }
}

@Composable
internal fun FinishImportButton(finish: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    DialogButton(stringResource(R.string.import_finish), BtnGray, modifier, enabled, finish)

@Composable
internal fun BusyMemorySlot() {
    val anchor = LocalBusyMemoryAnchor.current
    Spacer(Modifier.size(BAR_H).onGloballyPositioned { anchor.value = it.boundsInWindow() })
    DisposableEffect(anchor) { onDispose { anchor.value = Rect.Zero } }
}

@Composable
internal fun ProjectBusyOverlay(vm: AppViewModel) {
    if (!vm.loadingImages) return BusyOverlay()
    val queue = vm.importQueue
    val found = vm.folderImageCount
    val label = when {
        found != null -> stringResource(R.string.import_searching, found)
        queue != null -> stringResource(if (queue.checking) R.string.import_checking else R.string.import_loading, queue.position, queue.count)
        else -> stringResource(R.string.busy)
    }
    var shown by remember { mutableStateOf(false) }
    BackHandler { shown = false }
    BusyOverlay(label) {
        if (found != null || queue != null) FinishImportButton(vm::finishImport, enabled = queue?.stopped != true)
    }
    val anchor = LocalBusyMemoryAnchor.current.value
    if (anchor.isEmpty) return
    Box(Modifier.anchored(anchor, LocalFrame.current) { a, _, _ -> a.topLeft }) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            MenuBtn(AppIcons.Info, shown) { shown = true }
        }
    }
    val dismiss = { shown = false }
    Box(Modifier.fillMaxSize().dismissOnPress(dismiss))
    if (shown) Popover(anchor, dismiss) { MemoryInfoPanel(vm) }
}

@Composable
internal fun ImportDialogs(queue: ImageImportQueue, finish: () -> Unit) {
    val q = queue.question ?: return
    val image = q.image
    val skip: () -> Unit = { q.answer.complete(null) }
    val full = Modifier.fillMaxWidth()
    if (image == null) {
        AppDialog(stringResource(R.string.import_canvas_title), skip) {
            Text(stringResource(R.string.import_canvas_size, q.size.width, q.size.height, q.fit.width, q.fit.height),
                fontSize = 14.sp, textAlign = TextAlign.Center)
            DialogButton(stringResource(R.string.import_reduce_all), BtnGreen, full) { q.answer.complete(q.fit) }
            FinishImportButton(finish, full)
        }
    } else key(image.number) {
        val position = stringResource(R.string.import_position, image.number, queue.count)
        if (q.resizing) {
            CanvasSizeDialog(R.string.import_reduce_title, q.fit.width, q.fit.height, skip, image = q.size, finishImport = finish) { w, h ->
                q.answer.complete(Size(w, h))
            }
        } else AppDialog(position, skip) {
            Text(image.name?.takeIf { it.isNotBlank() } ?: image.uri.toString(), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ImageLimitText(q.size)
            ButtonRow {
                DialogButton(stringResource(R.string.import_skip), BtnGray, Modifier.weight(1f), onClick = skip)
                DialogButton(stringResource(R.string.import_downscale), BtnGreen, Modifier.weight(1f)) { q.resizing = true }
            }
            FinishImportButton(finish, full)
        }
    }
}

/** A new canvas or a new size: [width]×[height] at first. [image] — an import's original: its proportions kept, never exceeded */
@Composable
fun CanvasSizeDialog(title: Int, width: Int, height: Int, onDismiss: () -> Unit, busy: Boolean = false, image: Size? = null,
    finishImport: (() -> Unit)? = null, onOk: (width: Int, height: Int) -> Unit) {
    val dims = rememberSaveable(saver = listSaver(save = { it.toList() }, restore = { it.toMutableStateList() })) {
        mutableStateListOf(width, height)
    }
    var link by rememberSaveable { mutableStateOf<IntArray?>(intArrayOf(image?.width ?: width, image?.height ?: height)) }
    var info by remember { mutableStateOf(false) }

    /** Side [i] → [v] within the limits. Free: the other shrinks to keep MAX_PIXELS; linked: it follows the ratio, [v] limited so both fit (no coerceIn:
    an unholdable ratio like 1×16000 must not throw) */
    fun put(i: Int, v: Int) {
        val l = link
        if (l == null) {
            dims[i] = v.coerceIn(MIN_SIDE, MAX_SIDE)
            dims[1 - i] = minOf(dims[1 - i], MAX_PIXELS / dims[i])
            return
        }
        val a = l[1 - i].toLong() // the other side per b px of this one
        val b = l[i].toLong()
        val hi = minOf(MAX_SIDE.toLong(), MAX_SIDE * b / a, sqrt(MAX_PIXELS * b / a.toDouble()).toLong(), if (image != null) b else Long.MAX_VALUE) // an import isn't enlarged
        dims[i] = v.toLong().coerceAtMost(hi).coerceAtLeast(maxOf(MIN_SIDE.toLong(), (MIN_SIDE * b + a - 1) / a)).toInt()
        dims[1 - i] = ((dims[i] * a + b / 2) / b).toInt().coerceIn(MIN_SIDE, minOf(MAX_SIDE, MAX_PIXELS / dims[i]))
    }

    val full = Modifier.fillMaxWidth()
    AppDialog(stringResource(title), onDismiss, width = null, titleEnd = { IconBtn(AppIcons.Info, enabled = !busy) { info = true } }) {
        if (image != null) Text(stringResource(R.string.import_original, image.width, image.height, image.width.toLong() * image.height / 1e6f), fontSize = 16.sp, textAlign = TextAlign.Center)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(R.string.width, R.string.height).forEachIndexed { i, label ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${stringResource(label)}:", Modifier.width(90.dp), fontSize = 18.sp, textAlign = TextAlign.End)
                        NumField("${dims[i]}", Modifier.width(80.dp).background(ScreenBg, SmallShape), PaddingValues(4.dp), fontSize = 18.sp) { put(i, it.toInt()) }
                        // The most this side gets; the field's font and padding: same height at any font scale
                        Text("MAX", Modifier.clip(SmallShape).background(BtnGray).clickable { put(i, if (link == null) MAX_PIXELS / dims[1 - i] else MAX_SIDE) }
                            .padding(horizontal = 8.dp, vertical = 4.dp), Color.White, fontSize = 18.sp)
                    }
                }
            }
            if (image == null) Icon(if (link == null) AppIcons.UnlinkVertical else AppIcons.LinkVertical, null,
                Modifier.clip(SmallShape).background(BtnGray).clickable { link = if (link == null) dims.toIntArray() else null }.padding(4.dp).size(24.dp), Color.White)
            else Text(stringResource(R.string.import_mp, dims[0].toLong() * dims[1] / 1e6f), fontSize = 18.sp)
        }
        DialogButton(stringResource(R.string.ok), BtnGreen, full) { onOk(dims[0], dims[1]) }
        if (finishImport != null) FinishImportButton(finishImport, full)
    }
    if (info) AppDialog(stringResource(R.string.info_title), { info = false }, width = null, borderColor = SideBarBg) {
        Text(stringResource(R.string.canvas_limit, SAFE_PIXELS / 1_000_000), full,
            fontSize = 14.sp, textAlign = TextAlign.Center)
        if (finishImport != null) FinishImportButton(finishImport, full)
    }
}
