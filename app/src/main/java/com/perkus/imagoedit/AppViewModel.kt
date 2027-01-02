package com.perkus.imagoedit

import android.app.ActivityManager
import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Rect
import android.graphics.Region
import android.net.Uri
import android.util.Log
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.IntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.Blend
import com.perkus.imagoedit.data.ContentTransform
import com.perkus.imagoedit.data.EdgePx
import com.perkus.imagoedit.data.ExportSettings
import com.perkus.imagoedit.data.Feedback
import com.perkus.imagoedit.data.FileUsage
import com.perkus.imagoedit.data.History
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.data.Layer
import com.perkus.imagoedit.data.LayerInfo
import com.perkus.imagoedit.data.LayerMask
import com.perkus.imagoedit.data.MASK
import com.perkus.imagoedit.data.MAX_OPACITY
import com.perkus.imagoedit.data.PATCH
import com.perkus.imagoedit.data.PendingImage
import com.perkus.imagoedit.data.Project
import com.perkus.imagoedit.data.ProjectInfo
import com.perkus.imagoedit.data.ProjectStore
import com.perkus.imagoedit.data.ProjectTree
import com.perkus.imagoedit.data.PublishedExport
import com.perkus.imagoedit.data.SAFE_PIXELS
import com.perkus.imagoedit.data.Selection
import com.perkus.imagoedit.data.Stroke
import com.perkus.imagoedit.data.Tiles
import com.perkus.imagoedit.data.TooLarge
import com.perkus.imagoedit.data.bake
import com.perkus.imagoedit.data.centered
import com.perkus.imagoedit.data.cleared
import com.perkus.imagoedit.data.exportImage
import com.perkus.imagoedit.data.feathered
import com.perkus.imagoedit.data.fileH
import com.perkus.imagoedit.data.fileToCanvas
import com.perkus.imagoedit.data.fileW
import com.perkus.imagoedit.data.files
import com.perkus.imagoedit.data.fitted
import com.perkus.imagoedit.data.folderImages
import com.perkus.imagoedit.data.grown
import com.perkus.imagoedit.data.hasImage
import com.perkus.imagoedit.data.hasTransparency
import com.perkus.imagoedit.data.imageSize
import com.perkus.imagoedit.data.importImage
import com.perkus.imagoedit.data.importPsd
import com.perkus.imagoedit.data.inverted
import com.perkus.imagoedit.data.laid
import com.perkus.imagoedit.data.moved
import com.perkus.imagoedit.data.movedIndex
import com.perkus.imagoedit.data.newLayerId
import com.perkus.imagoedit.data.paintable
import com.perkus.imagoedit.data.persisted
import com.perkus.imagoedit.data.rebased
import com.perkus.imagoedit.data.region
import com.perkus.imagoedit.data.rgb
import com.perkus.imagoedit.data.room
import com.perkus.imagoedit.data.selected
import com.perkus.imagoedit.data.stateBytes
import com.perkus.imagoedit.data.stored
import com.perkus.imagoedit.data.rasterUsage
import com.perkus.imagoedit.data.toSelection
import com.perkus.imagoedit.data.transformed
import com.perkus.imagoedit.data.wandRegion
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.milliseconds

private val PROJECT_NAME_FORMAT = DateTimeFormatter.ofPattern("ddMMyyyy_HHmmss")
private const val THUMB_CACHE_SIZE = 48 // каждая ≤ 384×384×4 Б
private const val PARKED_BYTES = SAFE_PIXELS * 4 // пиксели для Undo/Redo: один bitmap SAFE_PIXELS; что не влезло — с диска
private const val AUTOSAVE_DELAY_MS = 3000L // запись восстановления после паузы в правках
private const val TAG = "AppViewModel"

enum class StorageState { Checking, Disconnected, Ready, Unavailable }
internal enum class StorageNotice { Setup, WrongFolder, Reconnect, RootUnavailable }

private fun <T> List<T>.moved(from: Int, to: Int) = toMutableList().apply { add(to, removeAt(from)) }
private fun <T> List<T>.putAt(i: Int, item: T) = toMutableList().apply { set(i, item) }
private fun <T> List<T>.inserted(i: Int, item: T) = toMutableList().apply { add(i, item) }
private fun <T> List<T>.removed(i: Int) = toMutableList().apply { removeAt(i) }
private fun <T> List<T>.merged(idx: List<Int>, item: T) = filterIndexed { i, _ -> i !in idx }.inserted(idx.first(), item)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val uiTextSize = IntOption(AppSettings(app), "uiTextSize", 80..120, 100)
    private val store = ProjectStore(app)
    private val io = ProjectTree.io
    private var checking = false
    private var recheck = false
    private var selectionResult: Intent? = null
    private var external: Uri? = null
    private var closing = false
    private var flushRequested = false
    var storage by mutableStateOf(StorageState.Checking)
        private set
    internal var storageNotice by mutableStateOf(StorageNotice.Setup)
        private set
    val hasAccess get() = storage == StorageState.Ready

    override fun onCleared() {
        flushAutosave()
        keepClip(null)
    }

    var projects by mutableStateOf<List<Project>>(emptyList())
        private set
    var editing by mutableStateOf<Project?>(null)
        private set

    var layers by mutableStateOf<List<ImageBitmap?>>(emptyList())
        private set

    /** Masks and patches any state references (current, history, a pending cut). Never evicted: history has no other copy */
    private val tiles = HashMap<String, Tiles>()

    var pending by mutableStateOf<PendingImage?>(null)
        private set

    /** Last Cut/Copy: its file is a staging copy no layer references → Paste works in any project */
    private var clip by mutableStateOf<Pair<Layer, Bitmap>?>(null)

    /** The previous process's unsaved session: the recovery dialog stays until answered */
    var recovered by mutableStateOf<Project?>(null)
        private set

    private var unsaved: Pair<Project, List<Tiles>>? = null // for the recovery file, see autosave
    private var autosaving: Job? = null
    private val doomed = HashSet<String>() // discarded after the next recovery write (see release)

    private var reimport: (Size) -> Unit = {} // the import awaiting the reduction dialog's size

    /** The picked image's size and its largest within the limits; the reduction dialog shows while set (also after yes to TooLarge) */
    var reducing by mutableStateOf<Pair<Size, Size>?>(null)
        private set

    internal var preparedLayers: Set<Bitmap> = emptySet()
    internal var importQueue by mutableStateOf<ImageImportQueue?>(null)
        private set
    private var folderSearch by mutableStateOf<Pair<Job, IntState>?>(null)
    internal val folderImageCount get() = folderSearch?.second?.intValue
    private var operation by mutableStateOf<String?>(null)
    val busy get() = operation != null || folderSearch != null || importQueue?.let { it.question == null && pending == null } == true
    val renamingProject get() = operation == "rename"
    internal val loadingImages get() = folderSearch != null || importQueue != null && busy ||
        operation == "open" || operation == "import" || operation == "header" || operation == "importPsd"
    var error by mutableStateOf<Throwable?>(null) // also written from the write queue
        private set

    /** Released strokes with their onDone, the baking one first */
    private val strokes = ArrayDeque<Pair<Stroke, () -> Unit>>()

    /** Strokes not yet in history: no other off-main work starts; Undo/Redo and closing wait (whenBaked) */
    val baking get() = strokes.size
    private val afterBake = ArrayList<() -> Unit>()

    /** Layers a stroke grew (Stroke.room), by Layer.file before: the layer as it was and its new file. Strokes drawn on it meanwhile are carried onto the grown one */
    private val regrown = HashMap<String?, Pair<Layer, String>>()

    /** Edge-aware strokes in a row on one layer: [base] — its px before them, [made] — the states (pxKey) they made it, Undo and Redo among them too */
    private class EdgeRun(val base: EdgePx, val made: Set<Triple<String?, String?, String?>>)
    private var edgeRun: EdgeRun? = null
    private val Layer.pxKey get() = Triple(file, mask, patch)

    /** Whole data classes compared: reverting everything = no changes; session-only state doesn't count */
    val dirty get() = editing?.persisted?.let { e -> projects.none { it == e } } ?: false

    val saved get() = editing?.let { (id) -> projects.any { it.id == id } } ?: false

    private val history = History(tiles, store.stagedSizes)
    private val maxHistoryRam = (store.ram / 24).coerceIn(4L * SAFE_PIXELS, 12L * SAFE_PIXELS)
    private var memoryCheck: Job? = null
    val canUndo get() = history.canUndo
    val canRedo get() = history.canRedo

    /** Pixels of layers absent now but needed by nearby history steps, by Layer.file; byte-limited, the rest is read from disk. Not recycled */
    private val parked = object : LruCache<String, Bitmap>(PARKED_BYTES) { override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount }

    private val thumbs = LruCache<Pair<Long, Long>, ImageBitmap>(THUMB_CACHE_SIZE)
    private val Project.thumbKey get() = id to updated

    private fun write(op: ProjectStore.() -> Unit) = ProjectTree.writer.execute {
        runCatching { store.op() }.onFailure { e -> viewModelScope.launch { reportFailure("write", e) } }
    }

    private fun uniqueName(suggested: String? = null): String {
        val base = suggested ?: LocalDateTime.now().format(PROJECT_NAME_FORMAT)
        return (sequenceOf(base) + generateSequence(1) { it + 1 }.map { "${base}_$it" })
            .first { n -> projects.none { it.name == n } }
    }

    internal fun reportFailure(tag: String, failure: Throwable) {
        Log.w(TAG, "$tag failed", failure)
        val queue = importQueue
        if (queue != null && tag == operation && pending != null) {
            queue.failed(failure)
            cancelPending()
            return
        }
        if (queue != null && queue.resourceFailure(failure)) {
            if (operation == null) cancelPending()
            return
        }
        error = failure
        if (tag == "delete" || failure is IllegalStateException ||
            generateSequence(failure) { it.cause }.any { it is IOException || it is SecurityException }) refreshAccess()
    }

    private fun <T> runBusy(dispatcher: CoroutineDispatcher, tag: String, work: () -> T, onOk: (T) -> Unit) {
        if (!hasAccess || busy || baking > 0 || (recovered != null && tag != "recovery")) return
        operation = tag
        viewModelScope.launch {
            withContext(dispatcher) {
                runCatching {
                    if (parked.size() > 0 && memoryHeadroom() < PARKED_BYTES) parked.evictAll()
                    work()
                }
            }
                .mapCatching(onOk)
                .onFailure { reportFailure(tag, it) }
            operation = null
            if (closing) {
                closing = false
                if (editing != null) {
                    external = null
                    autosave()
                }
            }
            resumeWork()
        }
    }

    /** Once the queued strokes are in history: Undo must take the last one, a save must include it */
    private fun whenBaked(action: () -> Unit) {
        if (baking == 0) action() else afterBake += action
    }

    fun mask(l: Layer): LayerMask? = l.mask?.let { tiles[it] }

    fun patch(l: Layer): Tiles? = l.patch?.let { tiles[it] }

    private fun tilesOf(p: Project) = p.layers.asSequence().flatMap { listOfNotNull(mask(it), patch(it)) }.distinct().toList()

    internal suspend fun selectedLayerInfo(): LayerInfo {
        val p = checkNotNull(editing)
        val placement = pending
        val layer = placement?.layer ?: p.layers[p.active]
        val bitmap = placement?.bitmap ?: layers.getOrNull(p.active)?.asAndroidBitmap()
        val mask = mask(layer)
        val patch = patch(layer)
        val [facts, disk] = withContext(io) { store.layerFacts(p, layer, bitmap) }
        return withContext(Dispatchers.Default) {
            val ram = listOfNotNull(mask, patch).rasterUsage()
            if (bitmap != null) ram.originals += bitmap.allocationByteCount.toLong()
            LayerInfo(layer, facts, bitmap, ram, disk, layer.hasTransparency(bitmap, mask, patch))
        }
    }

    internal suspend fun projectInfo(toolBytes: Long): ProjectInfo {
        val current = checkNotNull(editing)
        val savedId = current.id.takeIf { saved }
        val snapshots = history.snapshots
        val recovery = unsaved
        val rasters = tiles.values.toList()
        val live = tilesOf(current)
        val originals = layers.mapNotNullTo(HashSet()) { it?.asAndroidBitmap() }
        pending?.bitmap?.let { originals.add(it) }
        val cached = parked.snapshot().values.toMutableSet()
        cached.removeAll(originals)
        val [staging, savedFiles, recorded] = withContext(io) {
            Triple(store.fileSizes(), savedId?.let { store.fileSizes(it) }, store.recorded)
        }
        return withContext(Dispatchers.Default) {
            val states = stateBytes(snapshots, current, recovery?.first, recorded)
            val autosave = if (recovery == null) 0L else 56L + 4L * recovery.second.size
            val temporary = FileUsage(states + autosave + toolBytes)
            val ram = live.rasterUsage(rasters, temporary)
            for (bitmap in cached) temporary += bitmap.allocationByteCount.toLong()
            for (bitmap in originals) ram.originals += bitmap.allocationByteCount.toLong()
            ProjectInfo(staging, savedFiles, ram, temporary)
        }
    }

    fun pickerReturned(result: Intent?) {
        if (result == null) storageNotice = StorageNotice.Setup
        refreshAccess(result)
    }

    fun onResume() {
        if (!hasAccess) return refreshAccess()
        checkHistoryMemory()
        viewModelScope.launch {
            val valid = withContext(io) { runCatching { ProjectTree.verifyRoot() }.isSuccess }
            if (!valid && hasAccess) refreshAccess()
        }
    }

    fun refreshAccess(result: Intent? = null) {
        if (result != null) selectionResult = result
        if (checking && result == null) return
        if (checking || busy || baking > 0 || importQueue != null) {
            recheck = true
            return
        }
        checking = true
        recheck = false
        val grant = selectionResult
        selectionResult = null
        val reconnecting = !hasAccess
        val live = editing
        val original = projects.find { it.id == live?.id }
        val snapshots = history.snapshots + listOfNotNull(live)
        val needed = HashSet<String>()
        pending?.layer?.file?.let { needed += it }
        clip?.first?.file?.let { needed += it }
        storage = StorageState.Checking
        viewModelScope.launch {
            val checkResult = withContext(io) {
                runCatching {
                    if (!ProjectTree.connect(getApplication(), grant)) return@runCatching null
                    val [recovery, loaded] = store.initialize()
                    snapshots.forEach { it.layers.mapNotNullTo(needed) { layer -> layer.file } }
                    if (live != null) {
                        val current = loaded.find { it.id == live.id }
                        if (current != original && current?.copy(updated = live.updated) != live.persisted) throw IOException("Project changed")
                        current?.let(store::verify)
                        store.verifyImages(live.id, needed)
                    } else if (needed.isNotEmpty()) store.verifyImages(0, needed)
                    recovery to loaded
                }
            }
            checking = false
            if (recheck) {
                refreshAccess()
                return@launch
            }
            checkResult.onSuccess { data ->
                if (data == null) storage = StorageState.Disconnected else {
                    if (live == null) recovered = data.first
                    projects = data.second
                    storage = StorageState.Ready
                    storageNotice = StorageNotice.Reconnect
                    if (live != null && (reconnecting || flushRequested)) {
                        autosave()
                        if (flushRequested) flushAutosave()
                    }
                }
            }.onFailure { e ->
                storageNotice = when (e) {
                    is ProjectTree.WrongFolder -> StorageNotice.WrongFolder
                    is ProjectTree.RootUnavailable -> StorageNotice.RootUnavailable
                    else -> StorageNotice.Reconnect
                }
                storage = if (e is ProjectTree.WrongFolder || e is SecurityException) StorageState.Disconnected else StorageState.Unavailable
                if (storage == StorageState.Unavailable && e !is ProjectTree.RootUnavailable) error = e
                Log.w(TAG, "storage", e)
            }
            resumeWork()
        }
    }

    private fun resumeWork() {
        if (busy || baking > 0 || checking || importQueue != null) return
        if (recheck) return refreshAccess()
        val uri = external ?: return
        if (!hasAccess || recovered != null || reducing != null || error != null) return
        if (editing != null) {
            closeEditor(save = dirty)
            return
        }
        external = null
        importImages(getApplication<Application>().contentResolver, listOf(uri), false)
    }

    fun rename(id: Long, name: String) {
        if (editing != null) return
        val old = projects.firstOrNull { it.id == id } ?: return
        val title = name.trim()
        if (title.isEmpty() || title == old.name) return
        runBusy(io, "rename", { store.rename(old, title) }) { renamed ->
            projects = projects.map { if (it.id == id) renamed else it }
        }
    }

    fun delete(ids: Set<Long>) {
        if (editing != null) return
        val selected = projects.filter { it.id in ids }
        runBusy(io, "delete", { store.remove(selected) }) { projects = projects.filterNot { it.id in ids } }
    }

    suspend fun projectsBySize(source: List<Project>) = withContext(io) {
        runCatching {
            source.sortedByDescending { p ->
                ensureActive()
                store.projectBytes(p.id)
            }
        }
    }

    fun cachedThumb(p: Project): ImageBitmap? = thumbs[p.thumbKey]
    suspend fun thumb(p: Project): ImageBitmap? {
        if (!hasAccess) return null
        return cachedThumb(p) ?: withContext(io) { runCatching { store.loadThumb(p.id)?.asImageBitmap() } }
            .onFailure { if (it is SecurityException) refreshAccess() }.getOrNull()?.also { thumbs.put(p.thumbKey, it) }
    }

    fun export(ctx: Context, ps: List<Project>, s: ExportSettings, onFile: (PublishedExport) -> Unit) =
        runBusy(io, "export", {
            ps.forEach { p ->
                val file = store.exportImage(ctx.applicationContext, p, s) { viewModelScope.coroutineContext.ensureActive() }
                viewModelScope.launch { onFile(file) }
            }
        }) { Feedback.done() }

    fun dismissError() { error = null; resumeWork() }

    /** The user's answer to TooLarge: [reduce] → the reduction dialog at the fit */
    fun resolveTooLarge(reduce: Boolean) {
        val e = error as? TooLarge ?: return
        error = null
        if (reduce) reducing = e.size to e.fit else resumeWork()
    }

    /** The reduction dialog's answer: the import at [size]; null — dropped */
    fun resolveImport(size: Size?) {
        reducing = null
        if (size == null) resumeWork() else reimport(size)
    }

    fun open(p: Project) {
        if (editing == null && p in projects) openProject(p, false)
    }

    private fun openProject(p: Project, restoring: Boolean) = runBusy(io, if (restoring) "recovery" else "open", { store.loadLayers(p).let { it to store.loadTiles(p, it) } }) { [bitmaps, ts] ->
        if (restoring) recovered = null
        ts.forEach { tiles[it.id] = it }
        edit(p, bitmaps.map { it?.asImageBitmap() })
    }

    /** Enters the list only after "Exit and save" */
    fun create(width: Int, height: Int) {
        if (!hasAccess || recovered != null || editing != null || busy) return
        val profile = ColorSpace.get(ColorSpace.Named.DISPLAY_P3) as ColorSpace.Rgb
        createProject(width, height, listOf(Layer(profile = profile)), listOf(null))
    }

    private fun createProject(width: Int, height: Int, layers: List<Layer>, images: List<ImageBitmap?>) {
        edit(Project(System.currentTimeMillis(), uniqueName(), width, height, layers = layers), images)
    }

    private fun createFromImages(images: List<Pair<Layer, Bitmap>>) {
        val w = images.maxOf { it.first.w }
        val h = images.maxOf { it.first.h }
        createProject(w, h, images.map { it.first.centered(w, h) }, images.map { it.second.asImageBitmap() })
    }

    fun resolveRecovery(restore: Boolean) {
        val r = recovered ?: return
        if (restore) openProject(r, true) else runBusy(io, "recovery", {
            store.saveRecovery(null)
        }) {
            recovered = null
            write { discardStaged(r.layers.files()) }
        }
    }

    private val canImport get() = hasAccess && !busy && recovered == null && importQueue == null && pending == null

    internal fun importFolder(resolver: ContentResolver, tree: Uri?) = whenBaked {
        if (!canImport) return@whenBaked
        viewModelScope.launch {
            val found = mutableIntStateOf(0)
            folderSearch = coroutineContext.job to found
            val result = runCatching { resolver.folderImages(requireNotNull(tree)) { found.intValue = it } }
            if (!isActive) return@launch
            folderSearch = null
            result.onSuccess { images ->
                if (images.isEmpty()) error = ImportSummary(0, R.string.import_folder_empty)
                else importImages(resolver, images, reduce = false)
            }.onFailure {
                Log.w(TAG, "importFolder failed", it)
                error = it as? OutOfMemoryError ?: ImportSummary(0, R.string.import_folder_access)
            }
            resumeWork()
        }
    }

    fun importImages(resolver: ContentResolver, uris: List<Uri>, reduce: Boolean) = whenBaked {
        if (uris.isEmpty() || !canImport) return@whenBaked
        if (uris.size > 1) return@whenBaked importMultiple(resolver, ImageImportQueue(uris))
        val uri = uris.single()
        val p = editing
        val load = { size: Size? ->
            runBusy(io, "import", {
                val image = store.importImage(resolver, uri, size)
                image to p?.let { PendingImage(image.first.centered(it.width, it.height), image.second, it.layers.size) }
            }) { [image, placement] ->
                if (placement == null) createFromImages(listOf(image)) else pending = placement
            }
        }
        reimport = load
        if (reduce) runBusy(Dispatchers.IO, "header", { resolver.imageSize(uri).let { it to fitted(it) } }) { reducing = it } else load(null)
    }

    private fun importMultiple(resolver: ContentResolver, queue: ImageImportQueue) {
        parked.evictAll()
        importQueue = queue
        val newProject = editing == null
        viewModelScope.launch {
            val loaded = ArrayList<Pair<Layer, Bitmap>>()
            try {
                val images = queue.prepare(resolver, newProject)
                var held = 0L
                for (index in images.indices) {
                    if (queue.stopped) break
                    queue.position = index + 1
                    val image = images[index]
                    val p = editing
                    var ready = 0L
                    if (p != null) {
                        held = 0L
                        for (bitmap in layers.mapNotNullTo(HashSet()) { it?.asAndroidBitmap() }) {
                            val bytes = bitmap.allocationByteCount.toLong()
                            held += bytes
                            if (bitmap in preparedLayers) ready += bytes
                        }
                    }
                    val result = queue.read(io) {
                        val budget = queue.decodeBudget(store.memory, held, ready, image)
                        store.importImage(resolver, image.uri, image.size, image.original, budget)
                    } ?: continue
                    val [source, bitmap] = result
                    val layer = if (p == null) source else source.centered(p.width, p.height)
                    val fits = p == null || layer.w <= p.width && layer.h <= p.height
                    val placement = if (p != null && !fits) queue.read(Dispatchers.Default) { PendingImage(layer, bitmap, p.layers.size) } else null
                    if (queue.stopped || !fits && placement == null) {
                        bitmap.recycle()
                        releaseSource(layer.file)
                        continue
                    }
                    if (p == null) {
                        loaded += result
                        held += bitmap.allocationByteCount
                        continue
                    }
                    if (placement == null) {
                        putLayer(p.layers.size, layer, bitmap.asImageBitmap(), insert = true)
                    } else {
                        pending = placement
                        snapshotFlow { pending == null && operation == null }.first { it }
                        queue.move = null
                    }
                }
            } catch (e: OutOfMemoryError) {
                queue.failed(e)
            } finally {
                if (loaded.isNotEmpty()) createFromImages(loaded)
                importQueue = null
                queue.summary?.let { error = it }
                resumeWork()
            }
        }
    }

    fun finishImport() {
        folderSearch?.first?.let { job ->
            folderSearch = null
            job.cancel()
            resumeWork()
            return
        }
        val queue = importQueue ?: return
        queue.finish()
        if (operation == null) cancelPending()
    }

    fun importPsd(resolver: ContentResolver, uri: Uri) {
        if (editing != null) return
        runBusy(io, "importPsd", { store.importPsd(resolver, uri) }) { r ->
            r.tiles.forEach { tiles[it.id] = it }
            val name = uniqueName(r.suggestedName)
            edit(r.project.copy(name = name), r.bitmaps.map { it?.asImageBitmap() })
        }
    }

    fun openExternal(uri: Uri) {
        external = uri
        refreshAccess()
    }

    private fun List<ImageBitmap?>.androidBitmaps() = map { it?.asAndroidBitmap() }

    fun closeEditor(save: Boolean, asCopy: Boolean = false) = whenBaked {
        val old = editing ?: return@whenBaked
        if (!hasAccess || busy || importQueue != null || closing || recovered != null) return@whenBaked
        closing = true
        autosaving?.cancel()
        autosaving = null
        val now = System.currentTimeMillis()
        val next = if (!save) null else (if (asCopy) old.copy(id = now, name = uniqueName("${old.name}_copy")) else old).copy(updated = now).persisted
        val imgs = layers
        val ts = tilesOf(old)
        val original = projects.find { it.id == old.id }
        runBusy(io, "close", {
            if (next != null) store.save(next, original, imgs.androidBitmaps(), ts, old.id)
            store.saveRecovery(null)
            store.endSession()
        }) {
            if (next != null) projects = listOf(next) + projects.filterNot { it.id == next.id }
            val session = history.retainedFiles.toHashSet()
            history.clear()
            memoryCheck?.cancel()
            pending?.layer?.file?.let { session += it }
            session.addAll(doomed)
            clip?.first?.file?.let { session.remove(it) }
            doomed.clear()
            flushRequested = false
            unsaved = null
            pending = null
            editing = null
            layers = emptyList()
            parked.evictAll()
            tiles.clear()
            regrown.clear()
            edgeRun = null
            write {
                discardStaged(session)
                if (next != null) prune(next)
            }
        }
    }

    /** A cut's rest mask goes too; its source is untouched */
    fun cancelPending() {
        val pend = pending ?: return
        pending = null
        releaseSource(pend.layer.file)
    }

    private fun releaseSource(file: String?) {
        val names = listOfNotNull(file)
        if (importQueue == null) release(names) else write { discardStaged(names) }
    }

    /** Commit a cut, its new layer and deselection together. */
    fun applyLayerTransform(i: Int, t: ContentTransform, opacity: Int, render: (() -> Pair<Bitmap, Rect>?)?, onDone: () -> Unit) {
        val p = editing ?: return
        val pend = pending
        val cur = pend?.layer ?: p.layers.getOrNull(i)?.takeIf { it.hasImage } ?: return
        val src = pend?.bitmap ?: layers.getOrNull(i)?.asAndroidBitmap()
        val moved = if (render == null) t.placed(cur, p.width, p.height) else null
        fun commit(layer: Layer, bmp: Bitmap?) {
            val placed = layer.copy(opacity = opacity, blend = cur.blend)
            if (pend == null && moved != null && selection == null) editLayer(i) { placed }
            else putLayer(i, placed, bmp?.asImageBitmap(), insert = pend != null, rest = pend?.rest,
                sel = if (pend?.isCut == false) selection else null)
            pending = null
            if (moved == null) releaseSource(cur.file)
            onDone()
        }
        if (moved != null) return commit(moved, src)
        val mask = mask(cur)
        val patch = patch(cur)
        runBusy(io, if (render == null) "transform" else "deformation", {
            store.bakeLayer(p, cur, src, mask, patch, t, skipEmpty = true, render = render)
        }) { [layer, bmp, rasters] ->
            if (layer.hasImage) {
                rasters.forEach { tiles[it.id] = it }
                commit(layer, bmp)
            } else {
                if (pend != null) cancelPending() else deleteLayer(i)
                onDone()
            }
        }
    }

    fun addText(targetId: Long, render: () -> Pair<Bitmap, Rect>?, opacity: Int, onDone: () -> Unit) {
        val at = editing?.layers?.indexOfFirst { it.id == targetId } ?: -1
        if (at < 0) return onDone()
        runBusy(io, "text", { render()?.let { [bmp, r] -> store.writeLayer(bmp, r) } }) { r ->
            r?.let { [l, bmp] -> putLayer(at + 1, l.copy(opacity = opacity), bmp.asImageBitmap(), insert = true) }
            onDone()
        }
    }

    /** The canvas becomes [w]×[h], a step: the layer [kept] gives keeps its file, others are baked by [t] (ProjectStore.bakeLayer). The selection goes by [sel].
    Old files stay referenced by history: no release */
    private fun reframe(w: Int, h: Int, tag: String, kept: (Layer) -> Layer?, t: (Layer) -> ContentTransform, sel: (Selection) -> Selection?, onDone: () -> Unit) {
        val p = editing ?: return
        val q = p.copy(width = w, height = h)
        val imgs = layers
        val ms = p.layers.map { mask(it) }
        val ps = p.layers.map { patch(it) }
        runBusy(io, tag, {
            p.layers.mapIndexed { i, l ->
                kept(l)?.let { Triple(it, imgs[i], emptyList()) } ?: run {
                    val [b, bmp, ts] = store.bakeLayer(q, l, imgs[i]?.asAndroidBitmap(), ms[i], ps[i], t(l))
                    Triple(b.inherit(l, imgs[i]), bmp?.asImageBitmap(), ts)
                }
            } to p.selection?.let(sel)
        }) { [out, s] ->
            out.forEach { o -> o.third.forEach { tiles[it.id] = it } }
            edit(q.copy(layers = out.map { it.first }, selection = s), out.map { it.second })
            onDone()
        }
    }

    /** The canvas becomes [r]: a layer within it only moves, one it cuts is baked into its part, one outside loses its image, one without a file is only shifted.
    The selection moves along, clipped */
    fun cropCanvas(r: Rect, onDone: () -> Unit) {
        fun Layer.shifted() = copy(x = x - r.left, y = y - r.top)
        reframe(r.width(), r.height(), "crop", { l -> l.shifted().let { s -> if (l.file == null) s else s.inPlace.placed(l, r.width(), r.height()) } }, { it.shifted().inPlace },
            { it.moved(-r.left, -r.top, Rect(0, 0, r.width(), r.height())) }, onDone)
    }

    /** Every layer scaled with the canvas, each axis by its factor; the selection dropped. Same size — no step */
    fun resizeCanvas(w: Int, h: Int, onDone: () -> Unit) {
        val p = editing ?: return
        if (w == p.width && h == p.height) return onDone()
        val kx = w / p.width.toFloat()
        val ky = h / p.height.toFloat()
        reframe(w, h, "resize", { l -> l.takeUnless { it.hasImage } }, { l -> ContentTransform((l.x + l.w / 2f) * kx, (l.y + l.h / 2f) * ky, l.w * kx, l.h * ky) }, { null }, onDone)
    }

    /** Turned by [angle]° clockwise after a horizontal [flip] (as Layer.orient), all layers and the selection, a step. No baking: layers only lie anew (Layer.laid) */
    fun turnCanvas(angle: Int, flip: Boolean, onDone: () -> Unit) {
        val p = editing ?: return
        val side = angle % 180 != 0
        val w = if (side) p.height else p.width
        val h = if (side) p.width else p.height
        val src = Rect(0, 0, p.width, p.height)
        val t = ContentTransform(w / 2f, h / 2f, p.width.toFloat(), p.height.toFloat(), angle.toFloat(), flipH = flip)
        val m = t.carrier(Layer(w = p.width, h = p.height)) // old canvas px → new
        runBusy(Dispatchers.Default, "turn", { p.selection?.transformed(t, src, w, h) }) { s ->
            edit(p.copy(width = w, height = h, layers = p.layers.map { l -> if (l.hasImage) l.laid(l.fileToCanvas().apply { postConcat(m) }) else l }, selection = s), layers)
            onDone()
        }
    }

    /** A light step if it changes */
    fun setActive(i: Int) = whenBaked {
        val p = editing ?: return@whenBaked
        if (i != p.active && i in p.layers.indices) edit(p.copy(active = i), layers)
    }

    fun toggleVisible(i: Int) = editLayer(i) { it.copy(visible = !it.visible) }

    fun setOpacity(i: Int, percent: Int) = editLayer(i) { it.copy(opacity = percent.coerceIn(0, MAX_OPACITY)) }

    fun setBlend(i: Int, blend: Blend) = editLayer(i) { it.copy(blend = blend) }

    /** The only layer is cleared instead. The active one at or above [i] goes one down */
    fun deleteLayer(i: Int) = whenBaked {
        val p = editing ?: return@whenBaked
        if (i !in p.layers.indices) return@whenBaked
        if (p.layers.size > 1) edit(p.copy(layers = p.layers.removed(i), active = if (p.active < i) p.active else (p.active - 1).coerceAtLeast(0)), layers.removed(i)) else clearLayer(i)
    }

    fun clearLayer(i: Int) {
        val p = editing ?: return
        val old = p.layers.getOrNull(i)?.takeIf { it.hasImage } ?: return
        edit(p.copy(layers = p.layers.putAt(i, Layer().inherit(old, layers[i]))), layers.putAt(i, null))
    }

    fun moveLayer(from: Int, to: Int) {
        val p = editing ?: return
        if (from == to || from !in p.layers.indices || to !in p.layers.indices) return
        edit(p.copy(layers = p.layers.moved(from, to), active = movedIndex(p.active, from, to)), layers.moved(from, to))
    }

    /** Shares file, mask and bitmap with the original (immutable) at no cost; its own Layer.id. Becomes active */
    fun addLayer(above: Int, duplicate: Boolean) {
        val p = editing ?: return
        val src = p.layers.getOrNull(above) ?: return
        val layer = if (duplicate) src.copy(visible = true, id = newLayerId()) else Layer(profile = src.rgb(layers[above]?.asAndroidBitmap()).stored)
        edit(p.copy(layers = p.layers.inserted(above + 1, layer), active = above + 1), layers.inserted(above + 1, if (duplicate) layers[above] else null))
    }

    /** [idx] ascending, ≥ 2; the result at idx.first() becomes active, with its blend mode (as Photoshop's merge). Old files stay referenced by history: no release.
    [onDone] — once it's in */
    fun mergeLayers(idx: List<Int>, onDone: () -> Unit) {
        val p = editing ?: return
        val bitmaps = layers.androidBitmaps()
        val ms = p.layers.map { mask(it) }
        val ps = p.layers.map { patch(it) }
        runBusy(io, "merge", { store.mergeLayers(p, idx, bitmaps, ms, ps) }) { [layer, img] ->
            edit(p.copy(layers = p.layers.merged(idx, layer.copy(blend = p.layers[idx.first()].blend)), active = idx.first()), layers.merged(idx, img?.asImageBitmap()))
            onDone()
        }
    }

    /** A layer with an image or strokes, hidden or not */
    fun canCopy(i: Int) = editing?.layers?.getOrNull(i)?.hasImage == true

    internal suspend fun hasSelectedPixels(i: Int): Boolean {
        val p = editing ?: return false
        val area = p.selection?.reach ?: return false
        val l = p.layers.getOrNull(i)?.takeIf { it.hasImage } ?: return false
        val img = layers[i]?.asAndroidBitmap()
        val m = mask(l)
        val pt = patch(l)
        return withContext(Dispatchers.Default) { !store.isClear(l, img, m, pt, area) }
    }

    val canCopyMerged get() = editing?.layers?.any { it.visible && it.hasImage } == true
    val canPaste get() = clip != null

    val selection get() = editing?.selection

    /** A step if it changes */
    fun select(s: Selection?) {
        val p = editing ?: return
        if (s != p.selection) edit(p.copy(selection = s), layers)
    }

    /** Off the main thread */
    fun invertSelection() {
        val p = editing ?: return
        val s = p.selection ?: return
        runBusy(Dispatchers.Default, "invert", { s.inverted(Rect(0, 0, p.width, p.height)) }) { select(it) }
    }

    /** Grown by [grow], smoothed by [smooth], blurred by [blur], then placed by [t] as the frame its grown bounds [src] get; a step; nothing left — none.
    Off the main thread */
    fun transformSelection(grow: Int, blur: Int, smooth: Int, src: Rect, t: ContentTransform, onDone: () -> Unit) {
        val p = editing ?: return
        // A soft edge that smoothing or blur replaces isn't grown
        val s = p.selection?.let { if (blur > 0 || smooth > 0) Selection(it.region, it.outline, drawn = it.drawn) else it } ?: return
        runBusy(Dispatchers.Default, "transform selection", { s.grown(grow)?.feathered(blur, smooth)?.transformed(t, src, p.width, p.height) }) { select(it); onDone() }
    }

    /** [work] on layer [i] (pixels, mask, patch) off the main thread */
    private fun <T> withLayer(i: Int, tag: String, work: ProjectStore.(Layer, Bitmap?, LayerMask?, Tiles?) -> T, onOk: (T) -> Unit) {
        val p = editing ?: return
        val l = p.layers.getOrNull(i) ?: return
        val img = layers.getOrNull(i)?.asAndroidBitmap()
        val m = mask(l)
        val pt = patch(l)
        runBusy(io, tag, { store.work(l, img, m, pt) }, onOk)
    }

    /** Layer [i]'s pixels with any opacity as a selection, once its strokes are baked; off the main thread */
    fun layerPixels(i: Int, onOk: (Selection?) -> Unit) = whenBaked { withLayer(i, "select pixels", { l, img, m, pt -> visibleRegion(l, img, m, pt).toSelection() }, onOk) }

    fun selectPixels(i: Int) = layerPixels(i, ::select)

    /** Magic wand at canvas px [x], [y] on the active layer, joined by [combine]; off the main thread */
    fun wand(x: Int, y: Int, tolerance: Int, contiguous: Boolean, combine: Region.Op) {
        val p = editing ?: return
        val base = p.selection?.region
        withLayer(p.active, "wand", { l, img, m, pt ->
            val c = l.paintable(p.width, p.height)
            val r = wandRegion(img, c.fileW, c.fileH, c.fileToCanvas(), m, pt, p.width, p.height, x, y, tolerance, contiguous)
            Region(base ?: Region()).apply { op(r, combine) }.toSelection()
        }) { select(it) }
    }

    /** Layer [i]'s rect split by the selection: the part it reaches and the part it doesn't select fully; null — no selection or image */
    private fun split(i: Int): Pair<Region, Region>? {
        val p = editing ?: return null
        val s = p.selection ?: return null
        val l = p.layers.getOrNull(i)?.takeIf { it.hasImage } ?: return null
        return l.region().apply { op(s.reach, Region.Op.INTERSECT) } to l.region().apply { op(s.core, Region.Op.DIFFERENCE) }
    }

    /** Off the main thread, by the selection (null — whole layer): [keep] — the selected pixels as a new file (cropLayer), nothing → Layer() to null;
    [erase] — also the layer without them (cleared) */
    private fun crop(i: Int, keep: Boolean, erase: Boolean = false, onOk: (Pair<Pair<Layer, Bitmap?>?, Pair<Layer, List<Tiles>>?>) -> Unit) {
        val s = selection
        withLayer(i, "selection", { l, img, m, pt ->
            (if (keep) cropLayer(l, img, m, pt, s) else null) to s?.takeIf { erase }?.let { cleared(l, m, pt, it, stagedName(MASK), stagedName(PATCH)) }
        }, onOk)
    }

    /** Keeps the layer's visibility and opacity */
    private fun putPixels(i: Int, r: Pair<Layer, Bitmap?>) {
        val l = editing?.layers?.getOrNull(i) ?: return
        putLayer(i, r.first.copy(opacity = l.opacity), r.second?.asImageBitmap(), insert = false)
    }

    /** Its new mask or patch over the same pixels, or no image */
    private fun putRest(i: Int, rest: Pair<Layer, List<Tiles>>) {
        val l = editing?.layers?.getOrNull(i) ?: return
        rest.second.forEach { tiles[it.id] = it }
        putLayer(i, rest.first.copy(opacity = l.opacity), layers[i].takeIf { rest.first.file != null }, insert = false)
    }

    /** With a selection, or a mask or patch — the part off the main thread; else the image as it lies, without opacity. Not in history.
    The file is copied on the write queue: a paste reads it after the copy */
    fun copy(i: Int) = copyLayer(i, false)

    private fun copyLayer(i: Int, cut: Boolean) {
        val p = editing ?: return
        val l = p.layers.getOrNull(i) ?: return
        val area = split(i)?.first ?: if (l.mask != null || l.patch != null) l.region() else null
        if (area != null) {
            if (!area.isEmpty) crop(i, keep = true, erase = cut) { [c, rest] ->
                c?.let { [cl, b] -> b?.let { keepClip(cl to it) } }
                if (rest != null) putRest(i, rest) else if (cut) clearLayer(i)
            }
            return
        }
        val src = l.file ?: return
        val img = layers[i]?.asAndroidBitmap() ?: return
        val dst = store.stagedName(src.substringAfterLast('.', "img"))
        runBusy(io, "copy", { store.copyLayer(p, src, dst) }) {
            keepClip(Layer(dst, x = l.x, y = l.y, w = l.w, h = l.h, orient = l.orient, profile = img.rgb.stored) to img)
            if (cut) clearLayer(i)
        }
    }

    fun cut(i: Int) = copyLayer(i, true)

    /** Only the selected part goes; the layer stays */
    fun clear(i: Int) {
        val [inside, _] = split(i) ?: return clearLayer(i)
        if (!inside.isEmpty) crop(i, keep = false, erase = true) { [_, rest] -> rest?.let { putRest(i, it) } }
    }

    /** Stage a cut above [i], or reuse the layer when all visible pixels are selected. */
    fun moveSelection(i: Int, onWhole: () -> Unit) {
        val [inside, outside] = split(i) ?: return
        if (inside.isEmpty) return
        if (outside.isEmpty) return onWhole()
        val s = selection ?: return
        withLayer(i, "selection", { l, img, m, pt ->
            if (isClear(l, img, m, pt, outside)) return@withLayer null
            val [piece, bmp] = cropLayer(l, img, m, pt, s, skipEmpty = true)
            if (bmp == null) return@withLayer Unit
            val rest = cleared(l, m, pt, s, stagedName(MASK), stagedName(PATCH))
            PendingImage(piece.copy(opacity = l.opacity, blend = l.blend), bmp, i + 1, rest)
        }) {
            when (it) {
                null -> onWhole()
                is PendingImage -> {
                    it.rest?.second?.forEach { t -> tiles[t.id] = t }
                    pending = it
                }
            }
        }
    }

    /** Only the selected part stays: a file layer is cropped to it, one without a file has the rest cleared */
    fun extract(i: Int) {
        val [_, outside] = split(i) ?: return
        if (outside.isEmpty) return
        val s = selection ?: return
        if (editing?.layers?.getOrNull(i)?.file != null) return crop(i, keep = true) { [piece, _] -> piece?.let { putPixels(i, it) } }
        withLayer(i, "selection", { l, _, m, pt -> s.inverted(l.region().bounds)?.let { cleared(l, m, pt, it, stagedName(MASK), stagedName(PATCH)) } }) { rest -> rest?.let { putRest(i, it) } }
    }

    /** Right above [i], active: the selected pixels in place. Nothing outside the selection → a duplicate */
    fun layerFromSelection(i: Int) {
        val [inside, outside] = split(i) ?: return
        if (inside.isEmpty) return
        if (outside.isEmpty) return addLayer(i, duplicate = true)
        val s = selection ?: return
        withLayer(i, "selection", { l, img, m, pt -> if (isClear(l, img, m, pt, outside)) null else cropLayer(l, img, m, pt, s) }) { r ->
            if (r == null) addLayer(i, duplicate = true)
            else editing?.layers?.getOrNull(i)?.let { src -> putLayer(i + 1, r.first.copy(opacity = src.opacity, blend = src.blend), r.second?.asImageBitmap(), insert = true) }
        }
    }

    /** Visible layers as on screen, opacity and masks baked in; with a selection — its part. Not in history */
    fun copyMerged(onDone: () -> Unit) {
        val p = editing ?: return
        val bitmaps = layers.androidBitmaps()
        val ms = p.layers.map { mask(it) }
        val ps = p.layers.map { patch(it) }
        runBusy(io, "copy merged", { store.mergeLayers(p, p.layers.indices.filter { p.layers[it].visible }, bitmaps, ms, ps, p.selection) }) { [layer, img] ->
            if (img != null) keepClip(layer to img)
            onDone()
        }
    }

    /** A new layer above [above] via the Move tool (history on ✓); its own file copy and Layer.id. In place if it fits the canvas, else centered */
    fun paste(above: Int) {
        val p = editing ?: return
        val [c, img] = clip ?: return
        val src = c.file ?: return
        val l = if (c.x + c.w <= p.width && c.y + c.h <= p.height) c else c.centered(p.width, p.height)
        val dst = store.stagedName(src.substringAfterLast('.', "img"))
        runBusy(io, "paste", { store.copyLayer(p, src, dst); PendingImage(l.copy(file = dst, id = newLayerId()), img, above + 1) }) { pending = it }
    }

    /** Only the last one is kept */
    private fun keepClip(c: Pair<Layer, Bitmap>?) {
        val old = clip?.first?.file
        clip = c
        if (old != null) write { discardStaged(listOf(old)) }
    }

    /** Baked off the main thread in order; a history step (the Selection brush's joins the selection). [onDone] (main thread) — once shown or dropped */
    fun stroke(s: Stroke, onDone: () -> Unit) {
        if (!hasAccess || closing) return onDone()
        strokes.addLast(s to onDone)
        if (strokes.size == 1) bakeNext()
    }

    /** The layer is found by id; its pixels changed meanwhile (not by a stroke growing it) → dropped. A selection stroke joins the selection as it is at its turn,
    edge-aware — by its layer's px as they are then */
    private fun bakeNext() {
        val drawn = strokes.first().first
        val e = editing ?: return baked()
        if (drawn.select != null) {
            val cut = edgePx(e.layers.indexOfFirst { it.id == drawn.layer })
            return bakeOff({ drawn.selected(e.width, e.height, e.selection, cut) }) { r -> (editing?.selection === e.selection).also { if (it) select(r) } }
        }
        val i = e.layers.indexOfFirst { it.id == drawn.layer }
        val l = e.layers.getOrNull(i) ?: return baked()
        if (drawn.onNewLayer) {
            val layer = Layer(w = e.width, h = e.height, profile = drawn.space.stored)
            return bakeOff({
                drawn.bake(layer, null, null, null, store.stagedName(MASK), store.stagedName(PATCH), null)?.second
            }) { patch ->
                val above = editing?.takeIf { it.id == e.id }?.layers?.indexOfFirst { it.id == l.id } ?: -1
                if (patch != null && above >= 0) {
                    tiles[patch.id] = patch
                    putLayer(above + 1, layer.copy(patch = patch.id), null, insert = true)
                }
                true
            }
        }
        var f = drawn.file
        while (f != l.file) f = regrown[f]?.second ?: return baked()
        val at = l.paintable(e.width, e.height)
        val s = if (drawn.file == l.file) drawn else drawn.rebased(regrown.getValue(drawn.file).first, at)
        val base = layers[i]?.asAndroidBitmap()
        val m = mask(l)
        val p = patch(l)
        val cut = edgePx(i)?.takeIf { drawn.edges != null && it.layer.hasImage }
        // A stroke past the layer: the layer grows to hold it first
        bakeOff({
            val g = s.room(at, e.width, e.height)?.let { rect -> withContext(io) { store.grownLayer(at, base, m, p, rect) } }
            g to (g?.let { s.rebased(at, it.first) } ?: s).bake(g?.first ?: at, g?.second ?: base, m.takeIf { g == null }, p.takeIf { g == null }, store.stagedName(MASK),
                store.stagedName(PATCH), cut)
        }) { [g, r] -> putStroke(s, l, g, r, cut) }
    }

    /** Layer [i]'s px edge-aware dabs are cut by: as before the edge-aware strokes in a row that made it so — own paint isn't an edge — else as it is */
    fun edgePx(i: Int): EdgePx? {
        val p = editing ?: return null
        val l = p.layers.getOrNull(i) ?: return null
        return edgeRun?.takeIf { it.base.layer.id == l.id && l.pxKey in it.made }?.base
            ?: EdgePx(l.paintable(p.width, p.height), layers.getOrNull(i)?.asAndroidBitmap(), mask(l), patch(l))
    }

    /** [put] false — what it was done over changed meanwhile: the stroke goes again */
    private fun <T> bakeOff(work: suspend () -> T, put: (T) -> Boolean) {
        viewModelScope.launch {
            val r = withContext(Dispatchers.Default) { runCatching { work() } }
            r.onFailure { reportFailure("stroke", it) }
            if (r.isSuccess && !put(r.getOrThrow())) bakeNext() else baked()
        }
    }

    /** [grown] — the layer grown to hold the stroke (new file, pixels); [cut] — the px its dabs were cut by. false — mask or patch changed meanwhile: bake again */
    private fun putStroke(s: Stroke, was: Layer, grown: Pair<Layer, Bitmap>?, r: Pair<LayerMask?, Tiles?>?, cut: EdgePx?): Boolean {
        val e = editing
        val at = e?.layers?.indexOfFirst { it.id == s.layer } ?: -1
        val l = e?.layers?.getOrNull(at)?.takeIf { it.file == s.file }
        val again = l != null && (l.mask != was.mask || l.patch != was.patch)
        if (e == null || l == null || again || r == null) {
            grown?.first?.file?.let { release(listOf(it)) } // no state takes the new file
            return !again
        }
        val [m, p] = r
        m?.let { tiles[it.id] = it }
        p?.let { tiles[it.id] = it }
        grown?.first?.file?.let { regrown[l.file] = l.paintable(e.width, e.height) to it }
        val g = grown?.first?.inherit(l, layers[at]) ?: l.paintable(e.width, e.height)
        val now = g.copy(mask = m?.id, patch = p?.id)
        // The run goes on from its base, or starts at this stroke's
        if (cut != null) edgeRun = EdgeRun(cut, (edgeRun?.takeIf { it.base === cut }?.made ?: setOf(was.pxKey)) + now.pxKey)
        edit(e.copy(layers = e.layers.putAt(at, now)), grown?.let { layers.putAt(at, it.second.asImageBitmap()) } ?: layers)
        return true
    }

    private fun baked() {
        strokes.removeFirst().second()
        if (strokes.isNotEmpty()) bakeNext() else afterBake.toList().also { afterBake.clear() }.forEach { it() }
        resumeWork()
    }

    fun undo() = whenBaked { travel(back = true) }

    fun redo() = whenBaked { travel(back = false) }

    /** The tool must be closed. History masks are in RAM: only pixels may need reading */
    private fun travel(back: Boolean) {
        val now = editing ?: return
        val target = history.peek(back) ?: return
        if (busy || pending != null) return
        val have = HashMap<String, Bitmap>()
        forEachLayerBitmap(now) { file, bitmap -> have[file] = bitmap.asAndroidBitmap() }
        val need = target.layers.mapNotNull { it.file }
        need.forEach { f -> if (f !in have) parked[f]?.let { have[f] = it } }
        val go = { bitmaps: List<Bitmap?> -> edit(target, bitmaps.map { it?.asImageBitmap() }, back) }
        if (need.all { it in have }) go(target.layers.map { it.file?.let(have::get) })
        else runBusy(io, "history", { store.loadLayers(target, have) }, go)
    }

    private fun editLayer(i: Int, change: (Layer) -> Layer) {
        val p = editing ?: return
        val old = p.layers.getOrNull(i) ?: return
        val next = change(old)
        if (next != old) edit(p.copy(layers = p.layers.putAt(i, next)), layers)
    }

    private fun Layer.inherit(old: Layer, base: ImageBitmap?, percent: Int = old.opacity) =
        copy(visible = old.visible, opacity = percent, blend = old.blend, id = old.id,
            profile = if (hasImage) profile else profile ?: old.rgb(base?.asAndroidBitmap()).stored)

    /** Uses current state. [insert] — [placed] becomes a new active layer at [i], else replaces it (keeping visibility, blend mode and id). [rest] — the layer below gets it
    (a cut). [sel] — the selection afterwards */
    private fun putLayer(i: Int, placed: Layer, img: ImageBitmap?, insert: Boolean, rest: Pair<Layer, List<Tiles>>? = null, sel: Selection? = selection) {
        val e = editing ?: return
        var ls = e.layers
        var bs = layers
        if (rest != null) {
            ls = ls.putAt(i - 1, rest.first.inherit(ls[i - 1], bs[i - 1]))
            if (rest.first.file == null) bs = bs.putAt(i - 1, null)
        }
        if (insert) edit(e.copy(layers = ls.inserted(i, placed), selection = sel, active = i), bs.inserted(i, img))
        else edit(e.copy(layers = ls.putAt(i, placed.inherit(ls[i], bs[i], placed.opacity)), selection = sel), bs.putAt(i, img))
    }

    private inline fun forEachLayerBitmap(project: Project, action: (String, ImageBitmap) -> Unit) {
        val currentBitmaps = layers
        for (i in 0 until minOf(project.layers.size, currentBitmaps.size)) {
            val file = project.layers[i].file ?: continue
            val bitmap = currentBitmaps[i] ?: continue
            action(file, bitmap)
        }
    }

    /** New rasters must already be in [tiles]. Travel commits only after loading the target. */
    private fun edit(p: Project, bitmaps: List<ImageBitmap?>, back: Boolean? = null) {
        val dropped = if (back == null) history.record(p) else {
            history.step(back)
            emptyList()
        }
        val used = p.layers.mapNotNullTo(HashSet()) { it.file }
        editing?.let { current ->
            forEachLayerBitmap(current) { file, bitmap ->
                if (file !in used) parked.put(file, bitmap.asAndroidBitmap())
            }
        }
        used.forEach { parked.remove(it) }
        editing = p
        layers = bitmaps
        autosave()
        trimHistory(maxHistoryRam, dropped = dropped)
        checkHistoryMemory()
    }

    private fun checkHistoryMemory() {
        if (memoryCheck?.isActive != true && (parked.size() > 0 || history.ramBytes > 0)) {
            memoryCheck = viewModelScope.launch {
                delay(500.milliseconds)
                val free = withContext(Dispatchers.Default) { memoryHeadroom() }
                val reserve = (layers.maxOfOrNull { it?.asAndroidBitmap()?.allocationByteCount ?: 0 } ?: 0)
                    .coerceIn(PARKED_BYTES / 2, PARKED_BYTES * 2)
                val deficit = reserve - free
                if (deficit <= 0) return@launch
                val cache = parked.size()
                parked.trimToSize((cache - deficit).coerceAtLeast(0).toInt())
                if (operation == "history" || deficit <= cache || closing) return@launch
                val limit = history.ramBytes + cache - deficit
                trimHistory(limit.coerceAtLeast(0), (limit + reserve / 2).coerceIn(0L, maxHistoryRam))
            }
        }
    }

    private fun memoryHeadroom(): Long {
        val info = ActivityManager.MemoryInfo().also(store.memory::getMemoryInfo)
        return if (info.lowMemory) 0L else info.availMem - info.threshold
    }

    private fun trimHistory(limit: Long, preferred: Long = limit, dropped: List<Project> = emptyList()) {
        val removed = dropped + history.trim(limit, preferred)
        if (removed.isEmpty()) return
        release(removed.flatMapTo(HashSet()) { it.layers.files() })
        if (doomed.isNotEmpty() && autosaving == null && !closing && hasAccess) autosave()
    }

    /** Recovery file = the open session's unsaved state, written AUTOSAVE_DELAY_MS after the last change. While the dialog is pending it belongs to the interrupted session */
    private fun autosave() {
        if (recovered != null) return
        unsaved = editing?.takeIf { dirty }?.persisted?.let { it to tilesOf(it) } // session-only changes don't rewrite it
        autosaving?.cancel()
        autosaving = viewModelScope.launch {
            delay(AUTOSAVE_DELAY_MS.milliseconds)
            flushAutosave()
        }
    }

    /** The pending recovery write goes into the queue now (leaving the screen): the LATEST state, then the files released meanwhile are discarded */
    fun flushAutosave() {
        if (closing || recovered != null) return
        val job = autosaving ?: return
        job.cancel()
        autosaving = null
        flushRequested = !hasAccess
        if (flushRequested) return
        val gone = doomed.toList().also { doomed.clear() }
        val u = unsaved
        val imgs = if (u == null) emptyList() else layers
        val id = (u?.first ?: editing)?.id
        val original = projects.find { it.id == id }
        write {
            saveRecovery(u?.first, u?.second.orEmpty(), imgs.androidBitmaps(), original)
            discardStaged(gone)
            if (u != null && u.second.isNotEmpty()) viewModelScope.launch {
                if (u !== unsaved && operation != "history" && !closing && hasAccess) trimHistory(maxHistoryRam)
            }
        }
    }

    /** Files are immutable and live while any state references them. A staged one no state needs goes after the next recovery write (at once while the dialog is pending).
    Project (non-staging) files are left to save()'s pruning */
    private fun release(names: Collection<String>) {
        val used = history.retainedFiles.toHashSet()
        pending?.layer?.file?.let { used += it }
        clip?.first?.file?.let { used += it }
        pending?.rest?.first?.let { used += listOfNotNull(it.mask, it.patch) }
        tiles.keys.retainAll(used)
        val free = names.filter { it !in used }
        free.forEach { parked.remove(it) }
        if (free.isEmpty()) return
        if (recovered != null) write { discardStaged(free) } else doomed += free
    }
}
