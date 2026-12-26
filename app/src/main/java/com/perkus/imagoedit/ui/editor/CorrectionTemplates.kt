package com.perkus.imagoedit.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.CorrectionTemplate
import com.perkus.imagoedit.ui.common.AppDialog
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.DialogButton
import com.perkus.imagoedit.ui.common.TextInputDialog
import com.perkus.imagoedit.ui.common.consumeTaps
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.common.scrollbar
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.BtnGreen
import com.perkus.imagoedit.ui.theme.BtnRed
import com.perkus.imagoedit.ui.theme.SmallShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private enum class TemplateDialog { Add, Rename, Overwrite, Delete }

@Composable
internal fun CorrectionTemplates(s: CorrectionState, modifier: Modifier, onFailure: (Throwable) -> Unit, onPick: (CorrectionTemplate) -> Unit): Unit = key(s) {
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    var templates by remember { mutableStateOf<List<CorrectionTemplate>?>(null) }
    var selected by remember { mutableStateOf<CorrectionTemplate?>(null) }
    var beforeTemplate by remember { mutableStateOf<CorrectionTemplate?>(null) }
    var dialog by remember { mutableStateOf<TemplateDialog?>(null) }
    var busy by remember { mutableStateOf(false) }
    var overwrite by remember { mutableStateOf<Any?>(null) }
    val current = selected
    val list = templates.orEmpty()
    val ready = templates != null
    val editable = ready && current != null
    val saved = overwrite != null

    overwrite?.let { event ->
        LaunchedEffect(event) {
            delay(3.seconds)
            overwrite = null
        }
    }

    fun runIO(action: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(e)
            } finally {
                busy = false
            }
        }
    }

    fun deselect() {
        beforeTemplate?.let(s::restore)
        beforeTemplate = null
        selected = null
        overwrite = null
    }

    fun update(next: CorrectionTemplate?, overwriting: Boolean = false) {
        dialog = null
        runIO {
            val target = next ?: requireNotNull(current)
            if (next == null) target.delete() else target.save(current?.takeIf { it.id == target.id })
            val remaining = list.filterNot { it.id == target.id }
            val updated = if (next == null) remaining else (remaining + next).sortedWith(CorrectionTemplate.byName)
            if (next == null) deselect() else {
                selected = next
                overwrite = if (overwriting) Any() else null
            }
            templates = updated
            if (next != null && next.name != current?.name) scroll.requestScrollToItem(updated.indexOf(next))
        }
    }

    val expanded = s.templatesOpen
    LaunchedEffect(expanded) {
        if (expanded && templates == null && !busy) runIO { templates = CorrectionTemplate.load() }
    }
    AnimatedVisibility(s.open == null, modifier.padding(bottom = CAROUSEL_H).padding(6.dp), PANEL_IN, PANEL_OUT) {
        Column(Modifier.clip(SmallShape).background(BarBg).consumeTaps(), horizontalAlignment = Alignment.End) {
            AnimatedVisibility(
                expanded, Modifier.weight(1f, fill = false),
                enter = expandIn(PANEL_RESIZE, Alignment.BottomEnd) + fadeIn(PANEL_ANIM),
                exit = shrinkOut(PANEL_RESIZE, Alignment.BottomEnd) + fadeOut(PANEL_ANIM)
            ) {
                LazyColumn(Modifier.width(BAR_H * 5).heightIn(max = BAR_H * 5).scrollbar(scroll), scroll) {
                    items(list, key = { it.id }) { template ->
                        val active = template.id == current?.id
                        val showSaved = active && saved
                        Box(Modifier.fillMaxWidth().height(BAR_H).padding(3.dp).clip(SmallShape)
                            .background(if (active) Color.White else Color.Transparent).plainClickable {
                                if (!busy) {
                                    if (active) {
                                        deselect()
                                    } else {
                                        overwrite = null
                                        if (beforeTemplate == null) beforeTemplate = s.template("", id = "")
                                        onPick(template)
                                        selected = template
                                    }
                                }
                            }.padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                            Text(if (showSaved) stringResource(R.string.correction_template_overwritten) else template.name,
                                color = when {
                                    showSaved -> BtnGreen
                                    active -> Color.Black
                                    else -> Color.White
                                }, fontSize = 14.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Row(Modifier.height(BAR_H).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                AnimatedVisibility(
                    expanded,
                    enter = expandHorizontally(PANEL_RESIZE, expandFrom = Alignment.Start),
                    exit = shrinkHorizontally(PANEL_RESIZE, shrinkTowards = Alignment.Start)
                ) {
                    Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToolBtn(AppIcons.Add, enabled = ready) { if (!busy) dialog = TemplateDialog.Add }
                        ToolBtn(AppIcons.Save, enabled = editable) { if (!busy) dialog = TemplateDialog.Overwrite }
                        ToolBtn(AppIcons.Pencil, enabled = editable) { if (!busy) dialog = TemplateDialog.Rename }
                        ToolBtn(AppIcons.Delete, enabled = editable) { if (!busy) dialog = TemplateDialog.Delete }
                    }
                }
                PanelChevron(expanded) { s.templatesOpen = !s.templatesOpen }
            }
        }
    }

    val close = { dialog = null }
    when (dialog) {
        TemplateDialog.Add, TemplateDialog.Rename -> {
            val old = current.takeIf { dialog == TemplateDialog.Rename }
            TextInputDialog(old?.name.orEmpty(), close, valid = { input ->
                val name = input.trim()
                name.isNotEmpty() && name.none { it.isISOControl() } && list.none { it != old && it.name.equals(name, ignoreCase = true) }
            }) {
                val name = it.trim()
                update(old?.copy(name = name) ?: s.template(name))
            }
        }
        TemplateDialog.Overwrite, TemplateDialog.Delete -> AppDialog(null, close) {
            val overwriting = dialog == TemplateDialog.Overwrite
            val target = requireNotNull(current)
            val question = stringResource(if (overwriting) R.string.correction_template_overwrite else R.string.correction_template_delete)
            Text(
                buildAnnotatedString {
                    val placeholder = $$"%1$s"
                    append(question.substringBefore(placeholder))
                    withStyle(SpanStyle(color = BtnGreen)) { append(target.name) }
                    append(question.substringAfter(placeholder))
                },
                fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center
            )
            DialogButton(stringResource(R.string.ok), if (overwriting) BtnGreen else BtnRed, Modifier.fillMaxWidth()) {
                if (overwriting) update(s.template(target.name, target.id), overwriting = true) else update(null)
            }
        }
        null -> Unit
    }
}
