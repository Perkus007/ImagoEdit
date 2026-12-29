package com.perkus.imagoedit.ui.menu

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.AppViewModel
import com.perkus.imagoedit.R
import com.perkus.imagoedit.StorageNotice
import com.perkus.imagoedit.StorageState
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.BoolOption
import com.perkus.imagoedit.data.EnumOption
import com.perkus.imagoedit.data.ExportSettings
import com.perkus.imagoedit.data.Project
import com.perkus.imagoedit.data.ProjectTree.FOLDER_NAME
import com.perkus.imagoedit.data.PublishedExport
import com.perkus.imagoedit.ui.common.AppDialog
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.AppTitle
import com.perkus.imagoedit.ui.common.BAR_H
import com.perkus.imagoedit.ui.common.Bar
import com.perkus.imagoedit.ui.common.DIALOG_MARGIN
import com.perkus.imagoedit.ui.common.DIALOG_W
import com.perkus.imagoedit.ui.common.DialogButton
import com.perkus.imagoedit.ui.common.DialogCard
import com.perkus.imagoedit.ui.common.IconBtn
import com.perkus.imagoedit.ui.common.MemoryInfoPanel
import com.perkus.imagoedit.ui.common.MenuBtn
import com.perkus.imagoedit.ui.common.MenuItem
import com.perkus.imagoedit.ui.common.MenuItemShape
import com.perkus.imagoedit.ui.common.OkCancel
import com.perkus.imagoedit.ui.common.Popover
import com.perkus.imagoedit.ui.common.ReportBusyOperation
import com.perkus.imagoedit.ui.common.TextInputDialog
import com.perkus.imagoedit.ui.common.coloredStringResource
import com.perkus.imagoedit.ui.common.rememberCheckerBrush
import com.perkus.imagoedit.ui.common.tapToDismiss
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.BtnGreen
import com.perkus.imagoedit.ui.theme.BtnRed
import com.perkus.imagoedit.ui.theme.SideBarBg
import com.perkus.imagoedit.ui.theme.SmallShape
import com.perkus.imagoedit.ui.theme.TranslucentGray
import kotlinx.coroutines.delay
import java.text.Collator
import kotlin.time.Duration.Companion.seconds

private const val EXPORT_COLS = 2 // колонок под панелью экспорта

private val titleFont = FontFamily(Font(R.font.roboto_slab_variable, weight = FontWeight.Black,
    variationSettings = FontVariation.Settings(FontVariation.weight(400))))

private enum class MainPopup(val icon: ImageVector) {
    Memory(AppIcons.Info), Sort(AppIcons.Funnel)
}

private enum class ProjectSort(val label: Int, val primary: Int, val reverse: Int) {
    Date(R.string.project_sort_date, R.string.sort_newest, R.string.sort_oldest),
    Name(R.string.project_sort_name, R.string.sort_az, R.string.sort_za),
    Size(R.string.project_sort_size, R.string.sort_larger, R.string.sort_smaller);

    val defaultDescending get() = this != Name
}

private fun Set<Long>.toggled(id: Long) = if (id in this) this - id else this + id

@Composable
fun MainMenuScreen(vm: AppViewModel, connect: () -> Unit) {
    var showNew by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Project?>(null) }
    var selected by remember { mutableStateOf<Set<Long>?>(null) } // null — normal, Set — delete mode
    var exporting by remember { mutableStateOf(false) }
    var exportIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var exportSettings by remember { mutableStateOf(ExportSettings()) }
    var exported by remember { mutableStateOf(emptyList<PublishedExport>()) }
    var showSettings by rememberSaveable { mutableStateOf(false) } // survives recreation (language change)
    val appContext = LocalContext.current.applicationContext // export may outlive the Activity
    val [sort, directions] = remember(appContext) {
        val settings = AppSettings(appContext)
        EnumOption(settings, "projectSort", ProjectSort.entries) to ProjectSort.entries.associateWith {
            BoolOption(settings, "projectSortDescending.${it.name}", it.defaultDescending)
        }
    }
    val grid = rememberLazyGridState()
    val source = vm.projects
    val order = sort.value
    val ordered = when (order) {
        ProjectSort.Date -> source
        ProjectSort.Name -> remember(source) {
            val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
            source.sortedWith { a, b -> collator.compare(a.name, b.name) }
        }
        ProjectSort.Size -> if (!vm.hasAccess) null else key(source) {
            produceState<List<Project>?>(null) {
                vm.projectsBySize(source).onSuccess { value = it }.onFailure {
                    sort.value = ProjectSort.Date
                    vm.reportFailure("projectSize", it)
                }
            }.value
        }
    }
    val projects = if (directions.getValue(order).value == order.defaultDescending) ordered else ordered?.asReversed()
    val checker = rememberCheckerBrush(4.dp)
    val pickImage = rememberImagePicker(vm)
    val canShowMemory = vm.hasAccess && (!vm.busy || exporting)
    val canSort = canShowMemory && !exporting
    val idle = canSort && selected == null
    var popup by remember(canShowMemory, canSort) { mutableStateOf<Pair<MainPopup, Rect>?>(null) }
    BackHandler(popup != null) { popup = null }
    if (vm.hasAccess && vm.busy && !vm.renamingProject && !exporting) ReportBusyOperation()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // In px: tiles don't shift when the panel opens (GridCells.Fixed would spread the remainder); the panel takes the last EXPORT_COLS columns
        val density = LocalDensity.current
        val w = constraints.maxWidth
        val gap = with(density) { 16.dp.roundToPx() }
        val cols = ((w - gap) / (with(density) { 140.dp.roundToPx() } + gap)).coerceAtLeast(1)
        val step = (w - gap) / cols
        val gridCols = if (exporting && cols > EXPORT_COLS) cols - EXPORT_COLS else cols
        Bar {
            IconBtn(AppIcons.Settings, idle || !vm.hasAccess) { showSettings = true }
            AppTitle(Modifier.weight(1f), titleFont, FontWeight.Black)
            MainPopup.entries.forEach { item ->
                val enabled = when (item) {
                    MainPopup.Memory -> canShowMemory
                    MainPopup.Sort -> canSort
                }
                if (item == MainPopup.Memory && vm.loadingImages) BusyMemorySlot()
                else if (enabled) MenuBtn(item.icon, popup?.first == item) { popup = item to it }
                else IconBtn(item.icon, false) {}
            }
            IconBtn(AppIcons.Add, idle) { showNew = true }
            IconBtn(AppIcons.AddImage, idle, pickImage)
            IconBtn(AppIcons.FileUp, idle) { exportIds = emptySet(); exporting = true }
            IconBtn(AppIcons.Delete, idle) { selected = emptySet() }
        }

        Box(Modifier.fillMaxSize().padding(top = BAR_H)) {
            if (!vm.hasAccess) {
                if (vm.error == null) StorageCard(vm, connect, Modifier.align(Alignment.Center).padding(horizontal = DIALOG_MARGIN))
                return@Box
            }

            if (projects == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
                return@Box
            }
            LazyVerticalGrid(
                GridCells.Fixed(gridCols), Modifier.fillMaxSize(),
                state = grid,
                contentPadding = PaddingValues(16.dp, 16.dp, with(density) { (w - gridCols * step).toDp() }, if (selected == null) 16.dp else 140.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), overscrollEffect = null
            ) {
                items(projects, key = { it.id }) { p ->
                    val frame = when {
                        selected?.contains(p.id) == true -> BtnRed
                        exporting && p.id in exportIds -> BtnGreen
                        else -> null
                    }
                    ProjectTile(p, checker, vm, frame, onClick = {
                        val s = selected
                        when {
                            exporting -> if (!vm.busy) exportIds = exportIds.toggled(p.id)
                            s == null -> vm.open(p)
                            else -> selected = s.toggled(p.id)
                        }
                    },
                        onRename = { if (selected == null && !vm.busy) renaming = p }
                    )
                }
            }

            selected?.let { sel ->
                DialogCard(stringResource(R.string.delete_projects), Modifier.align(Alignment.BottomCenter).padding(horizontal = DIALOG_MARGIN, vertical = 16.dp).width(DIALOG_W)) {
                    OkCancel(onCancel = { selected = null }, okColor = BtnRed) { vm.delete(sel); selected = null }
                }
            }
        }

        if (exporting && vm.hasAccess) {
            val chosen = vm.projects.filter { it.id in exportIds }
            ExportPanel(
                exportSettings, busy = vm.busy, count = chosen.size, files = exported,
                onChange = { exportSettings = it },
                onCancel = { exporting = false },
                onExport = { vm.export(appContext, chosen, exportSettings) { f -> exported = listOf(f) + exported } },
                modifier = Modifier.align(Alignment.CenterEnd)
                    .padding(top = BAR_H, end = with(density) { (w - cols * step).toDp() })
                    .width(with(density) { (minOf(EXPORT_COLS, cols) * step - gap).toDp() })
            )
        }
        popup?.let { [kind, anchor] ->
            val dismiss = { popup = null }
            Box(Modifier.fillMaxSize().tapToDismiss(dismiss))
            Popover(anchor, dismiss) {
                if (kind == MainPopup.Memory) {
                    MemoryInfoPanel(vm)
                    return@Popover
                }
                Text(stringResource(R.string.project_sort), Modifier.align(Alignment.CenterHorizontally),
                    fontSize = 16.sp, fontWeight = FontWeight.Bold)
                ProjectSort.entries.forEach { option ->
                    val active = option == order
                    val direction = directions.getValue(option)
                    fun select(descending: Boolean) {
                        if (active && direction.value == descending) return
                        if (direction.value != descending) direction.value = descending
                        if (!active) sort.value = option
                        grid.requestScrollToItem(0)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        @Composable
                        fun SortButton(label: Int, descending: Boolean) {
                            Box(Modifier.weight(1f)) {
                                MenuItem(stringResource(label), selected = active && direction.value == descending,
                                    onClick = { select(descending) }) {}
                            }
                        }
                        Text(stringResource(option.label), Modifier.weight(1f)
                            .then(if (active) Modifier.background(TranslucentGray, MenuItemShape) else Modifier)
                            .padding(horizontal = 8.dp, vertical = 6.dp), fontSize = 14.sp, maxLines = 1)
                        SortButton(option.primary, option.defaultDescending)
                        SortButton(option.reverse, !option.defaultDescending)
                    }
                }
            }
        }
    }
    if (showSettings) SettingsScreen { showSettings = false }
    if (!vm.hasAccess) return
    if (showNew) CanvasSizeDialog(R.string.new_project, 1024, 1024, onDismiss = { showNew = false }) { w, h -> showNew = false; vm.create(w, h) }
    renaming?.let { p -> TextInputDialog(p.name, onDismiss = { renaming = null }) { vm.rename(p.id, it); renaming = null } }
}

@Composable
private fun ProjectTile(p: Project, checker: Brush, vm: AppViewModel, frame: Color?, onClick: () -> Unit, onRename: () -> Unit) = Column {
    val bitmap by produceState(vm.cachedThumb(p), p.id, p.updated) { value = vm.thumb(p) }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).then(if (frame != null) Modifier.centeredBorder(3.dp, frame) else Modifier).clip(SmallShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        // Half the border: its outer half stays inside the tile's clip
        Box(Modifier.padding(1.dp).aspectRatio(p.width.toFloat() / p.height).centeredBorder(2.dp, BarBg).clip(SmallShape).background(checker)) {
            bitmap?.let { Image(it, null, Modifier.fillMaxSize()) }
        }
    }
    Text(p.name, Modifier.clickable(onClick = onRename).padding(vertical = 4.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

private fun Modifier.centeredBorder(width: Dp, color: Color) = drawWithCache {
    val outline = SmallShape.createOutline(size, layoutDirection, this)
    val stroke = Stroke(width.toPx())
    onDrawWithContent { drawContent(); drawOutline(outline, color, style = stroke) }
}

@Composable
internal fun StorageCard(vm: AppViewModel, connect: () -> Unit, modifier: Modifier = Modifier) {
    if (vm.storage == StorageState.Checking) {
        CircularProgressIndicator(modifier)
        return
    }
    val message = when (vm.storageNotice) {
        StorageNotice.Setup -> R.string.no_access_text
        StorageNotice.WrongFolder -> R.string.access_wrong
        StorageNotice.Reconnect, StorageNotice.RootUnavailable -> when {
            vm.dirty || vm.pending != null -> R.string.access_unsaved
            vm.storageNotice == StorageNotice.RootUnavailable -> R.string.no_access_text
            else -> R.string.access_lost
        }
    }
    val mainMenu = vm.editing == null
    val heading = coloredStringResource(R.string.no_access_title, FOLDER_NAME)
    val text = if (message == R.string.access_unsaved) {
        coloredStringResource(R.string.access_lost, FOLDER_NAME) + AnnotatedString("\n") +
            coloredStringResource(R.string.access_unsaved)
    } else coloredStringResource(message, FOLDER_NAME)
    Column(modifier.width(DIALOG_W), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        key(message) {
            var info by remember { mutableStateOf(false) }
            DialogCard(heading, Modifier.fillMaxWidth().weight(1f, fill = false),
                titleEnd = { IconBtn(AppIcons.Info) { info = true } }) {
                Text(text, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    fontSize = 14.sp, textAlign = TextAlign.Center)
                DialogButton(stringResource(R.string.grant_access), BtnGreen, Modifier.fillMaxWidth(), onClick = connect)
            }
            if (info) AppDialog(stringResource(R.string.info_title), { info = false }, width = null, borderColor = SideBarBg) {
                val hint = coloredStringResource(R.string.access_folder_info, FOLDER_NAME)
                Text(hint, Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    fontSize = 14.sp, textAlign = TextAlign.Left)
            }
        }
        DialogCard(null, Modifier.fillMaxWidth()) {
            val context = LocalContext.current
            var copyEvent by remember { mutableStateOf<Any?>(null) }
            val copied = copyEvent != null
            if (copied) LaunchedEffect(copyEvent) {
                delay(3.seconds)
                copyEvent = null
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text(FOLDER_NAME, Modifier.weight(1f), color = Color.White,
                    fontSize = 16.sp, textAlign = TextAlign.Center)
                DialogButton(stringResource(if (copied) R.string.copied else R.string.copy),
                    if (copied) BtnGreen else TranslucentGray, Modifier.weight(1f)) {
                    context.copyToClipboard(FOLDER_NAME, FOLDER_NAME, showToast = false, feedback = !mainMenu)
                    copyEvent = Any()
                }
            }
        }
    }
}
