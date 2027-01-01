package com.perkus.imagoedit.ui.editor

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.perkus.imagoedit.AppViewModel
import com.perkus.imagoedit.data.ContentBox
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.Correction
import com.perkus.imagoedit.data.CorrectionTemplate
import com.perkus.imagoedit.data.Project
import com.perkus.imagoedit.data.ProjectTree
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.Stroke
import com.perkus.imagoedit.data.hasImage
import com.perkus.imagoedit.data.loadFonts
import com.perkus.imagoedit.data.newLayerId
import com.perkus.imagoedit.data.oriented
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

sealed interface EditorTool

sealed interface StrokeTool : EditorTool {
    fun stroke(): Stroke?
}

interface BackgroundPreview {
    suspend fun preview()
}

internal data object EffectGallery : EditorTool

@Stable
internal class EditorToolSession(
    private val vm: AppViewModel,
    private val options: EditorToolOptions,
    initial: MoveState?,
    private val popupOpen: () -> Boolean
) {
    var activeTool by mutableStateOf<EditorTool?>(initial)
        private set
    var applying by mutableStateOf(false)
        private set

    val handlesCanvasTap get() = when (val tool = activeTool) {
        is CorrectionState, is EffectState, EffectGallery -> true
        is TextState -> tool.settingsOpen
        else -> false
    }

    private fun Project.showLayer() {
        if (layers.getOrNull(active)?.visible == false) vm.toggleVisible(active)
    }

    private fun Project.target(): Drawn? {
        val layer = layers.getOrNull(active) ?: return null
        return Drawn(layer, vm.layers.getOrNull(active), vm.mask(layer), vm.patch(layer))
    }

    fun openMove(bounds: () -> ContentBox?) {
        val project = vm.editing ?: return
        val index = project.active
        val layer = project.layers.getOrNull(index)?.takeIf { it.hasImage } ?: return
        val cut = project.selection != null
        if (!cut && bounds() == null) return
        project.showLayer()

        fun placeLayer() {
            val box = bounds() ?: return
            val start = ContentTransform.initial(box.oriented(layer.orient), layer.x, layer.y, layer.w, layer.h)
            activeTool = MoveState(index, project.target() ?: return, project.width, project.height, start)
        }
        if (cut) vm.moveSelection(index, ::placeLayer) else placeLayer()
    }

    fun openCrop() {
        val project = vm.editing ?: return
        activeTool = CropState(project.width, project.height, project.selection?.region?.bounds)
    }

    fun openSelectionTransform() {
        val project = vm.editing ?: return
        val selection = project.selection ?: return
        activeTool = SelectionTransformState(project.width, project.height, selection, options.selectionTransform)
    }

    suspend fun openText(context: Context, placeholder: String) {
        if (!vm.hasAccess) return
        val projectId = vm.editing?.id ?: return
        val fonts = try {
            withContext(ProjectTree.io) { loadFonts(context) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            vm.reportFailure("fonts", e)
            return
        }
        if (!vm.hasAccess || activeTool != null || vm.pending != null || vm.busy) return
        val project = vm.editing?.takeIf { it.id == projectId } ?: return
        val target = project.target() ?: return
        options.text.color.target = target.space
        activeTool = TextState(target.layer.id, newLayerId(), target.space, project.width, project.height, options.text, fonts, placeholder, popupOpen)
    }

    fun openFillStroke() {
        val project = vm.editing ?: return
        val index = project.active
        val target = project.target() ?: return
        val layer = target.layer
        fun open(pixels: Selection?) {
            if (activeTool != null || vm.pending != null) return
            options.fillStroke.color.target = target.space
            activeTool = FillStrokeState(layer, target.space, options.fillStroke, project.width, project.height, project.selection, pixels)
        }
        if (project.selection == null && layer.hasImage) vm.layerPixels(index, ::open) else open(null)
    }

    fun openTransition() {
        val project = vm.editing ?: return
        val target = project.target() ?: return
        project.showLayer()
        activeTool = TransitionState(target.layer, target.space, options.transition, project.width, project.height, project.selection, popupOpen)
    }

    fun openCorrections() {
        val project = vm.editing ?: return
        val target = project.target() ?: return
        options.shade.target = target.space
        activeTool = CorrectionState(target, project.selection, options.shade)
    }

    private inline fun editCorrection(edit: CorrectionState.() -> Unit) {
        val state = activeTool as? CorrectionState ?: return
        if (state.open != null || applying) return
        vm.editing?.showLayer()
        state.edit()
    }

    fun selectCorrection(correction: Correction) = editCorrection {
        templatesOpen = false
        open = correction
    }

    fun templateFailure(error: Throwable) = vm.reportFailure("templates", error)

    fun selectTemplate(template: CorrectionTemplate) = editCorrection { restore(template) }

    fun openEffects() {
        activeTool = EffectGallery
    }

    fun selectEffect(effect: Effect) {
        if (activeTool != EffectGallery) return
        val project = vm.editing ?: return
        val target = project.target() ?: return
        project.showLayer()
        options.target(target.space)
        activeTool = when (effect) {
            Effect.ReplaceColor -> ReplaceColorState(target, project.selection, options.replaceColor)
            is Effect.Filter -> FilterEffectState(effect, target, options.effect, project.selection, project.width, project.height)
        }
    }

    suspend fun preview(tool: BackgroundPreview) {
        runCatching { tool.preview() }.onFailure {
            currentCoroutineContext().ensureActive()
            vm.reportFailure("preview", it)
        }
    }

    fun tapCanvas() {
        val tool = activeTool
        if (tool is CorrectionState && tool.open == null && !tool.templatesOpen) confirm() else cancel()
    }

    fun cancel() {
        if (applying || vm.busy) return
        val tool = activeTool ?: return
        if (tool is CorrectionState && (tool.open != null || tool.templatesOpen)) {
            tool.templatesOpen = false
            tool.open = null
            return
        }
        if (tool is TextState && tool.settingsOpen) {
            tool.finish()
            tool.settingsOpen = false
            return
        }
        if (vm.pending != null) vm.cancelPending()
        close(tool)
    }

    private fun close(tool: EditorTool) {
        if (tool is TextState) tool.save()
        if (tool is SelectionTransformState) tool.saveSnapping()
        activeTool = if (tool is EffectState) EffectGallery else null
    }

    fun confirm() {
        if (applying || vm.busy) return
        val tool = activeTool ?: return
        val done = { close(tool) }
        when (tool) {
            is MoveState -> {
                if (tool.changed || vm.pending?.isCut == false) {
                    vm.applyLayerTransform(tool.layerIndex, tool.transform, tool.opacity, tool.bake(), done)
                } else {
                    vm.cancelPending()
                    vm.select(null)
                    done()
                }
            }
            is CropState -> if (tool.changed) vm.cropCanvas(tool.rect, done) else done()
            is TextState -> if (tool.empty) done() else {
                vm.addText(tool.targetId, tool.render(), tool.opacity, done)
            }
            is SelectionTransformState -> {
                tool.saveEdge()
                val edge = tool.edge
                if (tool.changed) vm.transformSelection(edge.grow, edge.blur, edge.smooth, tool.sourceBounds, tool.transform, done)
                else done()
            }
            is StrokeTool -> applyStroke(tool, done)
            EffectGallery -> Unit
        }
    }

    private fun applyStroke(tool: StrokeTool, done: () -> Unit) {
        val stroke = tool.stroke() ?: return done()
        if (tool is FillStrokeState && !stroke.onNewLayer) {
            val project = vm.editing
            if (project != null && project.layers.getOrNull(project.active)?.id == stroke.layer) project.showLayer()
        }
        applying = true
        vm.stroke(stroke) {
            applying = false
            done()
        }
    }
}
