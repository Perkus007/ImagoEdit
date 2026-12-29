package com.perkus.imagoedit.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.perkus.imagoedit.AppViewModel
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.ContentBox
import com.perkus.imagoedit.data.Correction
import com.perkus.imagoedit.data.Feedback
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.Project
import com.perkus.imagoedit.data.allSelected
import com.perkus.imagoedit.data.contentBox
import com.perkus.imagoedit.data.fileH
import com.perkus.imagoedit.data.fileW
import com.perkus.imagoedit.data.hasImage
import com.perkus.imagoedit.data.paintable
import com.perkus.imagoedit.ui.common.AppDialog
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.Bar
import com.perkus.imagoedit.ui.common.DialogButton
import com.perkus.imagoedit.ui.common.IconBtn
import com.perkus.imagoedit.ui.common.MemoryInfoPanel
import com.perkus.imagoedit.ui.common.MenuBtn
import com.perkus.imagoedit.ui.common.ReportBusyOperation
import com.perkus.imagoedit.ui.common.SideBar
import com.perkus.imagoedit.ui.common.dismissOnPress
import com.perkus.imagoedit.ui.menu.CanvasSizeDialog
import com.perkus.imagoedit.ui.menu.FinishImportButton
import com.perkus.imagoedit.ui.menu.BusyMemorySlot
import com.perkus.imagoedit.ui.menu.rememberImagePicker
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.BtnGreen
import com.perkus.imagoedit.ui.theme.BtnRed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EditorScreen(vm: AppViewModel, project: Project) {
    val layers = vm.layers
    val busy = vm.busy
    val pending = vm.pending

    var dialog by remember { mutableStateOf<EditorDialog?>(null) }

    var layerMenu by remember { mutableStateOf<Rect?>(null) }
    val preview = remember { LayerPreview() }

    val context = LocalContext.current
    val options = remember(context) { EditorToolOptions(AppSettings(context)) }
    var popup by remember { mutableStateOf<OpenPopup?>(null) }
    val idle = remember { { popup == null && layerMenu == null } }
    val brush = remember(options) { BrushTool(options, idle, vm::stroke) }
    val cursor = remember { CanvasCursor() }
    var pointing by remember { mutableStateOf(false) } // the cursor shown

    val target = project.active // in history

    val added = remember(pending) { pending?.bitmap?.asImageBitmap() }
    val session = remember(options, pending) {
        val placement = pending?.let {
            val queue = vm.importQueue
            queue?.move ?: MoveState(it.index, Drawn(it.layer, added, null, null), project.width, project.height, it.start).also { move -> queue?.move = move }
        }
        EditorToolSession(vm, options, placement) { popup != null }
    }
    val activeTool = session.activeTool
    if (busy || session.applying) ReportBusyOperation()
    val selection = project.selection.takeUnless { activeTool is MoveState && pending?.isCut != false }
    val text = activeTool as? TextState
    val fill = activeTool as? FillStrokeState

    val fillLayer = fill?.layer
    val reveal = fillLayer.takeIf { fill?.onNewLayer == false }

    // Visible layers with masks and patches (empty ones too: one may take a stroke), the added image and text at their future places, a cut's source with its rest
    val drawn = remember(layers, project.layers, added, pending, text, fillLayer, reveal) {
        val stack = layers.zip(project.layers).toMutableList()
        if (pending != null && added != null) {
            pending.rest?.first?.let { rest -> stack[pending.index - 1] = stack[pending.index - 1].let { [b, l] -> b.takeIf { rest.file != null } to rest.copy(visible = l.visible) } }
            stack.add(pending.index, added to pending.layer)
        }
        text?.let { stack.add(it.insertIndex, null to Layer(id = it.layerId)) }
        stack.mapNotNull { [b, l] ->
            when {
                l.visible || l.id == reveal -> Drawn(l.paintable(project.width, project.height), b, vm.mask(l), vm.patch(l))
                l.id == fillLayer -> Drawn(Layer(id = l.id), null, null, null)
                else -> null
            }
        }
    }

    val targetLayer = project.layers.getOrNull(target)
    val targetBitmap = layers.getOrNull(target)
    val viewport = remember { Viewport() }
    val levels = rememberLevels(layers, target, added) { vm.reportFailure("preview", it) }
    val targetMask = targetLayer?.let(vm::mask)
    val targetPatch = targetLayer?.let(vm::patch)
    val current = options.tool.value
    val hidden = activeTool != null
    val selecting = current == Tool.Selection && !hidden
    SideEffect {
        brush.aim(targetLayer?.paintable(project.width, project.height), selection, current, targetBitmap?.asAndroidBitmap(), targetMask, targetPatch,
            vm.edgePx(target), project.width, project.height)
    }

    // Precomputed off the main thread: usually ready when Move or "Select pixels" is tapped
    val box by produceState<ContentBox?>(null, targetBitmap?.asAndroidBitmap(), targetMask, targetPatch) {
        value = null
        val l = targetLayer?.takeIf { it.hasImage } ?: return@produceState
        value = withContext(Dispatchers.Default) { contentBox(targetBitmap?.asAndroidBitmap(), l.fileW, l.fileH, targetMask, targetPatch) }
    }

    fun requestExit() { if (vm.dirty || vm.baking > 0) dialog = EditorDialog.Exit else vm.closeEditor(false) } // a baking stroke is a change too

    fun canEdit(a: EditAction) = when (a) {
        EditAction.Cut, EditAction.Copy, EditAction.Clear -> vm.canCopy(target)
        EditAction.CopyMerged -> vm.canCopyMerged
        EditAction.Paste -> vm.canPaste
        EditAction.Extract -> vm.canCopy(target) && vm.selection != null
    }

    fun edit(a: EditAction) {
        if (a != EditAction.CopyMerged) popup = null
        when (a) {
            EditAction.Cut -> vm.cut(target)
            EditAction.Copy -> vm.copy(target)
            EditAction.CopyMerged -> vm.copyMerged { popup = null }
            EditAction.Paste -> vm.paste(target)
            EditAction.Clear -> vm.clear(target)
            EditAction.Extract -> vm.extract(target)
        }
    }

    fun canSelect(a: SelectAction) = when (a) {
        SelectAction.All -> true
        SelectAction.Deselect, SelectAction.Invert, SelectAction.Transform -> vm.selection != null
        SelectAction.Pixels -> box?.empty == false // off without an image or until scanned
    }

    fun selectAction(a: SelectAction) {
        popup = null
        when (a) {
            SelectAction.All -> vm.select(allSelected(project.width, project.height))
            SelectAction.Deselect -> vm.select(null)
            SelectAction.Invert -> vm.invertSelection()
            SelectAction.Pixels -> vm.selectPixels(target)
            SelectAction.Transform -> session.openSelectionTransform()
        }
    }

    // Exit is ignored while busy: the result would land in a closed project
    BackHandler { if (!busy) requestExit() }
    BackHandler(activeTool != null, onBack = session::cancel)

    // A blend mode picked in the menu becomes one history step; committed before closing: the canvas never shows the old one in between
    fun closeLayerMenu() {
        project.layers.getOrNull(target)?.let { l -> preview.picked(l)?.let { vm.setBlend(target, it) } }
        layerMenu = null
    }
    BackHandler(layerMenu != null) { closeLayerMenu() }
    BackHandler(popup != null) { popup = null }

    CompositionLocalProvider(LocalCursor provides cursor) {
        Box(Modifier.fillMaxSize()) {
            val picture = rememberCanvasPicture(vm, viewport, project.width, project.height, drawn, levels, preview, brush)
            val select = remember(options, project.width, project.height) {
                SelectTool(options.selection, project.width, project.height, idle, vm::select, vm::wand)
            }
            val handlesTap = session.handlesCanvasTap
            val tap: (() -> Unit)? = if (handlesTap && popup == null && !session.applying) session::tapCanvas else null
            CanvasView(picture, activeTool, select.takeIf { selecting },
                brush.takeIf { current != Tool.Selection && !hidden || selecting && options.selection.style.value == SelectStyle.Brush },
                selection, targetLayer?.id ?: 0L, tap, cursor.takeIf { pointing && !handlesTap }, Modifier.fillMaxSize())
            // An unfinished polygon disappears with its style or tool
            if (selecting && options.selection.style.value == SelectStyle.Polygon) DisposableEffect(Unit) { onDispose(select::dropPolygon) }
            // Panels stay composed and slide away: the layer list isn't rebuilt
            val slide = animateFloatAsState(if (hidden) 1f else 0f, PANEL_ANIM, label = "panels")
            Column(Modifier.fillMaxSize().clipToBounds()) {
                Bar(Modifier.panel(slide, hidden, dy = -1), Arrangement.spacedBy(12.dp)) {
                    IconBtn(AppIcons.Back) { requestExit() }
                    IconBtn(AppIcons.AddImage, onClick = rememberImagePicker(vm))
                    ActionMenuBtn(ToolPopup.Edit, AppIcons.CutSquare, EditAction.entries, popup?.kind, ::canEdit, ::edit) { popup = it }
                    ActionMenuBtn(ToolPopup.Selection, AppIcons.DottedLine, SelectAction.entries, popup?.kind, ::canSelect, ::selectAction) { popup = it }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (vm.loadingImages) BusyMemorySlot()
                        else MenuBtn(AppIcons.Info, popup?.kind == ToolPopup.Memory) { anchor ->
                            popup = OpenPopup(ToolPopup.Memory, anchor) { MemoryInfoPanel(vm) }
                        }
                    }
                    IconBtn(AppIcons.SlidersHorizontal, onClick = session::openCorrections)
                    IconBtn(AppIcons.SquareSparkles, onClick = session::openEffects)
                    MoreToolsMenu(session, popup?.kind, pointing, { vm.canCopy(target) },
                        onPopup = { popup = it }, onDialog = { dialog = it }, onToggleCursor = { pointing = !pointing })
                    IconBtn(AppIcons.Move) { session.openMove { box } }
                }
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    SideBar(Modifier.panel(slide, hidden, dx = -1)) {
                        ToolSidebar(options, picture, select, popup?.kind, { popup = it }, Modifier.weight(1f))
                        Bar(arrangement = Arrangement.Center) {
                            IconBtn(AppIcons.StepBack, vm.canUndo) { Feedback.tap(); vm.undo() }
                            IconBtn(AppIcons.StepForward, vm.canRedo) { Feedback.tap(); vm.redo() }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    val layersScroll = rememberLazyListState(initialFirstVisibleItemIndex = target)
                    LaunchedEffect(target) { layersScroll.reveal(target) }
                    LayersPanel(
                        project, layers, vm::mask, vm::patch, levels, target, layersScroll, menuOpen = layerMenu != null,
                        onSelect = vm::setActive,
                        onToggleVisible = vm::toggleVisible,
                        onMove = vm::moveLayer,
                        onAdd = { dialog = EditorDialog.AddLayer },
                        onMenu = { layerMenu = it },
                        modifier = Modifier.panel(slide, hidden, dx = 1)
                    )
                }
            }
            EditorToolPanels(session, picture, popup?.kind) { popup = it }
            if (pending != null && vm.importQueue != null && !busy) {
                FinishImportButton(vm::finishImport, Modifier.align(Alignment.TopEnd))
            }
            // Popovers' press-outside layer, permanent (see dismissOnPress)
            Box(Modifier.fillMaxSize().dismissOnPress { closeLayerMenu(); popup = null })
            layerMenu?.let { anchor ->
                LayerMenu(anchor, project.layers[target], project.layers.size > 1 || project.layers[target].hasImage, preview, { vm.setOpacity(target, it) },
                    { vm.deleteLayer(target) }, { layerMenu = null; dialog = EditorDialog.Merge }, ::closeLayerMenu)
            }
            ToolPopover(popup) { popup = null }
        }
    }

    dialog?.let { d ->
        val close = { dialog = null }
        when (d) {
            EditorDialog.Exit -> ExitDialog(vm.saved, close, vm::closeEditor)
            EditorDialog.AddLayer -> AddLayerDialog(vm.canCopy(target) && vm.selection != null, close, { vm.layerFromSelection(target) }) { vm.addLayer(target, it) }
            EditorDialog.Merge -> MergeDialog(project.layers, target, close, vm::mergeLayers)
            // Open under the indicator until the canvas is turned or resized
            EditorDialog.RotateCanvas -> RotateCanvasDialog(close) { angle, flip -> vm.turnCanvas(angle, flip, close) }
            EditorDialog.SizeCanvas -> CanvasSizeDialog(R.string.size_canvas, project.width, project.height, close, busy) { w, h -> vm.resizeCanvas(w, h, close) }
        }
    }
}

@Composable
private fun MoreToolsMenu(
    session: EditorToolSession, popup: ToolPopup?, pointing: Boolean, canTransition: () -> Boolean,
    onPopup: (OpenPopup?) -> Unit, onDialog: (EditorDialog) -> Unit, onToggleCursor: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val placeholder = stringResource(R.string.text)

    fun select(action: MoreToolsAction) {
        onPopup(null)
        when (action) {
            MoreToolsAction.Crop -> session.openCrop()
            MoreToolsAction.SizeCanvas -> onDialog(EditorDialog.SizeCanvas)
            MoreToolsAction.Rotation -> onDialog(EditorDialog.RotateCanvas)
            MoreToolsAction.Text -> scope.launch { session.openText(context, placeholder) }
            MoreToolsAction.FillStroke -> session.openFillStroke()
            MoreToolsAction.Transition -> session.openTransition()
            MoreToolsAction.Cursor -> onToggleCursor()
        }
    }

    ActionMenuBtn(ToolPopup.MoreTools, AppIcons.Menu, MoreToolsAction.entries, popup,
        enabled = { it != MoreToolsAction.Transition || canTransition() }, onAction = ::select,
        selected = { it == MoreToolsAction.Cursor && pointing }, onOpen = onPopup)
}

@Composable
private fun BoxScope.EditorToolPanels(session: EditorToolSession, picture: PipetteSource, popup: ToolPopup?, onPopup: (OpenPopup?) -> Unit) {
    val tool = session.activeTool
    val bottom = Modifier.align(Alignment.BottomCenter)
    ToolCarousel(tool is CorrectionState && tool.open == null, Correction.entries, bottom, Correction::title, Correction::image, session::selectCorrection) {
        tool is CorrectionState && tool.changed(it)
    }
    ToolCarousel(tool == EffectGallery, effectTiles, bottom, Effect::title, Effect::image, session::selectEffect)

    // The preview lives for the whole edit, including time spent in the carousel and color picker.
    if (tool is BackgroundPreview) LaunchedEffect(tool) { session.preview(tool) }
    val cancel = session::cancel
    val confirm = session::confirm
    when (tool) {
        is MoveState -> MoveOverlay(tool, cancel, confirm)
        is CropState -> CropOverlay(tool, cancel, confirm)
        is TextState -> TextOverlay(tool, picture, popup, onPopup, cancel, confirm)
        is SelectionTransformState -> SelectionTransformOverlay(tool, cancel, confirm)
        is FillStrokeState -> FillStrokeOverlay(tool, picture, popup, onPopup, cancel, confirm)
        is TransitionState -> TransitionOverlay(tool, onPopup, cancel, confirm)
        is CorrectionState -> {
            CorrectionTemplates(tool, Modifier.align(Alignment.BottomEnd), session::templateFailure, session::selectTemplate)
            CorrectionOverlay(tool, picture, popup, onPopup)
        }
        is EffectState -> EffectOverlay(tool, picture, popup, onPopup, cancel, confirm)
        EffectGallery, null -> Unit
    }
}

private enum class EditorDialog { Exit, AddLayer, Merge, RotateCanvas, SizeCanvas }

private suspend fun LazyListState.reveal(i: Int) {
    val info = layoutInfo
    val cell = info.visibleItemsInfo.firstOrNull()?.size ?: 0
    val visible = info.visibleItemsInfo.any { it.index == i && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
    // A negative offset moves the layer from the edge to the panel center
    if (!visible) scrollToItem(i, (cell - info.viewportSize.height) / 2)
}

/** Offset read in the draw phase. pointerInput makes the panel a touch target (its background doesn't pass touches to the canvas); hidden or moving — touches are
consumed in the Initial pass, so nothing fires */
private fun Modifier.panel(progress: State<Float>, hidden: Boolean, dx: Int = 0, dy: Int = 0) = graphicsLayer {
    translationX = dx * size.width * progress.value
    translationY = dy * size.height * progress.value
}.pointerInput(hidden) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (hidden || progress.value != 0f) e.changes.forEach { it.consume() } // hidden: the first frame's progress is still 0
        }
    }
}

@Composable
private fun ExitDialog(saved: Boolean, onDismiss: () -> Unit, onClose: (save: Boolean, copy: Boolean) -> Unit) = AppDialog(stringResource(R.string.exit_save_title), onDismiss, width = null) {
    val w = Modifier.fillMaxWidth()
    DialogButton(stringResource(R.string.exit_save), BtnGreen, w) { onClose(true, false) }
    if (saved) DialogButton(stringResource(R.string.exit_save_copy), BtnGreen, w) { onClose(true, true) }
    DialogButton(stringResource(R.string.exit_discard), BtnRed, w) { onClose(false, false) }
}

@Composable
private fun AddLayerDialog(canFromSelection: Boolean, onDismiss: () -> Unit, onFromSelection: () -> Unit, onAdd: (duplicate: Boolean) -> Unit) =
    AppDialog(stringResource(R.string.add_layer), onDismiss, width = null) {
        val w = Modifier.fillMaxWidth()
        DialogButton(stringResource(R.string.empty_layer), BtnGray, w) { onAdd(false) }
        DialogButton(stringResource(R.string.duplicate_layer), BtnGray, w) { onAdd(true) }
        DialogButton(stringResource(R.string.layer_from_selection), BtnGray, w, canFromSelection, onFromSelection)
    }

/** Active only with ≥ 2 layers to merge. All and visible close the dialog; with the previous one it stays open */
@Composable
private fun MergeDialog(layers: List<Layer>, target: Int, onDismiss: () -> Unit, onMerge: (indices: List<Int>, onDone: () -> Unit) -> Unit) = AppDialog(stringResource(R.string.merging_layers), onDismiss, width = null) {
    val w = Modifier.fillMaxWidth()
    listOf(
        Triple(R.string.merge_all_layers, layers.indices.toList(), onDismiss),
        Triple(R.string.merge_visible_layers, layers.indices.filter { layers[it].visible }, onDismiss),
        Triple(R.string.merge_with_previous, listOf(target - 1, target).filter { it >= 0 }) {}
    ).forEach { [label, indices, onDone] -> DialogButton(stringResource(label), BtnGray, w, indices.size >= 2) { onMerge(indices, onDone) } }
}

/** Each choice: an angle clockwise after an optional horizontal flip (vertical = horizontal + 180°) */
@Composable
private fun RotateCanvasDialog(onDismiss: () -> Unit, onTurn: (angle: Int, flip: Boolean) -> Unit) = AppDialog(stringResource(R.string.rotate_canvas), onDismiss, width = null) {
    val w = Modifier.fillMaxWidth()
    listOf(
        Triple(R.string.rotate_right_90, 90, false), Triple(R.string.rotate_left_90, 270, false), Triple(R.string.rotate_180, 180, false),
        Triple(R.string.flip_horizontal, 0, true), Triple(R.string.flip_vertical, 180, true)
    ).forEach { [label, angle, flip] -> DialogButton(stringResource(label), BtnGray, w) { onTurn(angle, flip) } }
}
