package com.perkus.imagoedit.ui.menu

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.MAX_PIXELS
import com.perkus.imagoedit.data.MAX_SIDE
import com.perkus.imagoedit.data.MIN_SIDE
import com.perkus.imagoedit.data.SAFE_PIXELS
import com.perkus.imagoedit.ui.common.AppDialog
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.DialogButton
import com.perkus.imagoedit.ui.common.IconBtn
import com.perkus.imagoedit.ui.common.NumField
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.BtnGreen
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SideBarBg
import com.perkus.imagoedit.ui.theme.SmallShape
import kotlin.math.sqrt

private object PickImage : ActivityResultContract<String, Uri?>() {
    override fun createIntent(context: Context, input: String): Intent = Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), input)
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data.takeIf { resultCode == Activity.RESULT_OK }
}

private object PickPsd : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data.takeIf { resultCode == Activity.RESULT_OK }
}

/** The import button's action: as is or reduced (AppViewModel.reducing), then the picker; [onPicked] gets that choice.
[onPsd] (main menu only) adds a PSD file option.
Shows its own dialog: the launcher stays composed while the picker is open. The choice is saved: the picker may outlive the Activity */
@Composable
fun rememberImagePicker(onPicked: (ContentResolver, Uri, reduce: Boolean) -> Unit, onPsd: ((ContentResolver, Uri) -> Unit)? = null): () -> Unit {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val title = stringResource(R.string.choose_app)
    var choosing by remember { mutableStateOf(false) }
    var reduce by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(PickImage) { uri -> uri?.let { onPicked(resolver, it, reduce) } }
    val psdLauncher = if (onPsd != null) rememberLauncherForActivityResult(PickPsd) { uri -> uri?.let { onPsd(resolver, it) } } else null
    if (choosing) AppDialog(stringResource(R.string.import_image), { choosing = false }, width = null) {
        listOf(R.string.import_as_is to false, R.string.import_reduced to true).forEach { [label, r] ->
            DialogButton(stringResource(label), BtnGray, Modifier.fillMaxWidth()) { choosing = false; reduce = r; launcher.launch(title) }
        }
        if (psdLauncher != null) {
            DialogButton(stringResource(R.string.import_psd), BtnGray, Modifier.fillMaxWidth()) { choosing = false; psdLauncher.launch(Unit) }
        }
    }
    return remember { { choosing = true } }
}

/** A new canvas or a new size: [width]×[height] at first. [image] — an import's original: its proportions kept, never exceeded */
@Composable
fun CanvasSizeDialog(title: Int, width: Int, height: Int, onDismiss: () -> Unit, busy: Boolean = false, image: Size? = null, onOk: (width: Int, height: Int) -> Unit) {
    val dims = remember { mutableStateListOf(width, height) }
    var link by remember { mutableStateOf<List<Int>?>(listOf(image?.width ?: width, image?.height ?: height)) } // kept ratio; null — free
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
                Modifier.clip(SmallShape).background(BtnGray).clickable { link = if (link == null) dims.toList() else null }.padding(4.dp).size(24.dp), Color.White)
            else Text(stringResource(R.string.import_mp, dims[0].toLong() * dims[1] / 1e6f), fontSize = 18.sp)
        }
        DialogButton(stringResource(R.string.ok), BtnGreen, Modifier.fillMaxWidth()) { onOk(dims[0], dims[1]) }
    }
    if (info) AppDialog(stringResource(R.string.info_title), { info = false }, width = null, borderColor = SideBarBg) {
        Text(stringResource(R.string.canvas_limit, SAFE_PIXELS / 1_000_000), Modifier.fillMaxWidth(),
            fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}
