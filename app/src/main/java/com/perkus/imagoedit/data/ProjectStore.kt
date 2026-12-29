package com.perkus.imagoedit.data

import android.app.Application
import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.storage.StorageManager
import android.os.Process
import android.webkit.MimeTypeMap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val THUMB_SIDE = 384 // длинная сторона, px
private const val META = "project.json"
private const val THUMB = "thumb.webp"
private const val RECOVERY = "recovery.json" // несохранённое состояние, в staging рядом со своими файлами

internal fun Layer.original(b: Bitmap?) = if (file == null) b == null else b != null && b.width == fileW && b.height == fileH

private fun previewSize(w: Int, h: Int, limit: Int): Pair<Int, Int> {
    val k = sqrt(limit.toDouble() / (w.toLong() * h))
    return (w * k).toInt().coerceAtLeast(1) to (h * k).toInt().coerceAtLeast(1)
}

internal fun Bitmap.preview(limit: Int): Bitmap {
    if (width.toLong() * height <= limit) return this
    val [w, h] = previewSize(width, height, limit)
    val small = halveWhile({ it.width >= 2 * w }, { it.height >= 2 * h })
    val result = Bitmap.createScaledBitmap(small, w, h, true)
    if (small !== this && small !== result) small.recycle()
    return result
}

private fun Layer.toJson() = JSONObject().put("file", file).put("visible", visible).put("x", x).put("y", y).put("w", w).put("h", h).put("opacity", opacity).put("blend", blend.name)
    .put("orient", orient).put("mask", mask).put("patch", patch).put("id", id)

private fun JSONObject.toLayer(index: Int) = Layer(optString("file").ifEmpty { null }, optBoolean("visible", true), optInt("x"), optInt("y"), optInt("w"), optInt("h"), optInt("opacity", MAX_OPACITY),
    optString("blend").let { n -> Blend.entries.firstOrNull { it.name == n } } ?: Blend.NORMAL, optInt("orient"), optString("mask").ifEmpty { null }, optString("patch").ifEmpty { null },
    optLong("id", -1L - index))

private fun Project.toJson() = JSONObject().put("name", name).put("w", width).put("h", height).put("updated", updated)
    .put("layers", JSONArray(layers.map { it.toJson() }))

private fun JSONObject.toProject(id: Long): Project {
    val layers = optJSONArray("layers")?.let { a -> List(a.length()) { a.getJSONObject(it).toLayer(it) } }.orEmpty()
    return Project(id, getString("name"), getInt("w"), getInt("h"), optLong("updated", id), layers.ifEmpty { listOf(Layer()) })
}

private fun parseProject(text: String, id: Long? = null): Project? = try {
    val json = JSONObject(text)
    val project = json.toProject(id ?: json.getLong("id"))
    project.takeIf {
        json.has("name") && json.optJSONArray("layers") != null && it.width > 0 && it.height > 0 &&
            it.layers.files().all(::childName)
    }
} catch (_: JSONException) { null }

private var initialSweepCompleted = false

class ProjectStore(app: Application) {
    internal val memory: ActivityManager = app.getSystemService(ActivityManager::class.java)
    internal val ram = ActivityManager.MemoryInfo().also(memory::getMemoryInfo).totalMem
    private val previewPixels = minOf(ram / 128, if (Process.is64Bit()) 48_000_000L else 16_000_000L).toInt()

    // Double the slot count in steps so inserting a layer rarely resizes the whole stack.
    internal fun previewLimit(count: Int): Int {
        val slots = if (count <= 1) 1 else Integer.highestOneBit(count - 1) * 2
        return (previewPixels / slots).coerceAtLeast(1)
    }
    internal val cacheDir: File = app.cacheDir
    internal val storage: StorageManager = app.getSystemService(StorageManager::class.java)
    private val root get() = ProjectTree.root
    private val staging get() = ProjectTree.staging
    private var recorded: Project? = null
    private val thumbnails = HashMap<Long, ProjectTree.Entry>()
    private val sizes = HashMap<Long, Long>()

    private fun dirOf(id: Long) = root[id.toString()]?.children()
    private fun layersDir(id: Long) = dirOf(id)?.get("layers")?.children()

    fun projectBytes(id: Long) = sizes.getOrPut(id) { dirOf(id)?.totalBytes() ?: throw IOException(id.toString()) }

    internal fun sessionBytes(id: Long, snapshots: List<Project>, pending: String?): Long {
        val saved = if (root[id.toString()] == null) 0L else projectBytes(id)
        val files = snapshots.flatMapTo(HashSet()) { it.layers.files() }
        pending?.let { files.add(it) }
        if (recorded?.id == id) files.add(RECOVERY)
        val dir = staging
        return saved + files.sumOf { dir.file(it)?.totalBytes() ?: 0L }
    }

    fun initialize(): Pair<Project?, List<Project>> {
        thumbnails.clear()
        sizes.clear()
        ProjectTree.initialize()
        CorrectionTemplate.repair()
        staging.repair({ it == RECOVERY }) { _, text -> parseProject(text)?.let { complete(it, true) } == true }
        val recovered = staging.file(RECOVERY)?.let { parseProject(it.text()) ?: throw IOException(RECOVERY) }
        if (recovered != null && !complete(recovered, true)) throw IOException(RECOVERY)
        val projects = load()
        if (!initialSweepCompleted) {
            val keep = recovered?.layers?.files().orEmpty().toSet()
            staging.clearPartials()
            discardStaged(staging.all.map { it.name }.filterNot { it in keep })
            initialSweepCompleted = true
        }
        recorded = recovered
        return recovered to projects
    }

    private fun complete(p: Project, staged: Boolean) = p.layers.files().all { name ->
        val file = if (staged) staging.file(name) else null
        ((file ?: layersDir(p.id)?.file(name))?.size ?: 0L) > 0
    }

    fun verify(p: Project) {
        if (!complete(p, false)) throw IOException(META)
    }

    fun verifyImages(id: Long, images: Collection<String>) {
        images.forEach { if ((layerFile(id, it).size ?: 0L) <= 0L) throw IOException(it) }
    }

    private fun load(): List<Project> = root.all.sortedByDescending { it.modified }.mapNotNull { entry ->
        val id = entry.name.toLongOrNull() ?: return@mapNotNull null
        if (!entry.directory || id.toString() != entry.name) return@mapNotNull null
        val dir = entry.children()
        dir.clearPartials { it == THUMB }
        dir.repair({ it == META }) { _, text -> parseProject(text, id)?.let { complete(it, false) } == true }
        dir[THUMB]?.takeUnless { it.directory }?.let { thumbnails[id] = it }
        val meta = dir[META]?.takeUnless { it.directory } ?: return@mapNotNull null
        parseProject(meta.text(), id)
    }.sortedWith(compareByDescending<Project> { it.updated }.thenByDescending { it.id })

    private fun checkOriginal(p: Project) {
        val text = dirOf(p.id)?.file(META)?.text() ?: throw IOException(META)
        if (parseProject(text, p.id) != p) throw IOException("Project changed")
    }

    fun rename(original: Project, title: String): Project {
        val dir = dirOf(original.id) ?: throw IOException(META)
        val renamed = original.copy(name = title)
        sizes.remove(original.id)
        dir.replace(META, renamed.toJson().toString(2), expected = { parseProject(it, original.id) == original }) {
            parseProject(it, original.id) == renamed
        }
        return renamed
    }

    fun save(p: Project, original: Project?, images: List<Bitmap?>, tiles: List<Tiles>, origin: Long) {
        original?.let(::checkOriginal)
        val dir = root.folder(p.id.toString())
        sizes.remove(p.id)
        if (original?.id != p.id) check(dir.all.all { it.name == "layers" && it.directory })
        val dest = dir.folder("layers")
        dest.clearPartials()
        writeTiles(tiles, origin)
        for (name in p.layers.files()) {
            val existing = dest.file(name)
            if (existing == null) {
                dest.copy(layerFile(origin, name), name)
            } else {
                val source = staging.file(name) ?: if (origin != p.id) layersDir(origin)?.file(name) else null
                check((existing.size ?: 0L) > 0 && (source == null || source.size == existing.size))
            }
        }
        check(complete(p, false))
        dir.replace(META, p.toJson().toString(2)) { parseProject(it, p.id) != null }
        thumbnails.remove(p.id)
        runCatching { writeThumb(p, images, tiles) }.onFailure { android.util.Log.w("ProjectStore", THUMB, it) }
        dir[THUMB]?.takeUnless { it.directory }?.let { thumbnails[p.id] = it }
    }

    fun prune(p: Project) {
        checkOriginal(p)
        val used = p.layers.files().toSet()
        val dir = layersDir(p.id) ?: return
        sizes.remove(p.id)
        dir.all.filter { !it.directory && ProjectTree.managed(it.name) && it.name !in used }.forEach(dir::delete)
    }

    fun remove(selected: List<Project>) = selected.forEach { p ->
        checkOriginal(p)
        root.delete(checkNotNull(root[p.id.toString()]))
        sizes.remove(p.id)
        thumbnails.remove(p.id)
    }

    fun loadThumb(id: Long): Bitmap? = thumbnails[id]?.input()?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.HARDWARE })
    }

    fun stagedName(ext: String) = "${UUID.randomUUID()}.$ext"

    internal fun stage(src: File, mime: String?): String {
        val name = stagedName(MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "img")
        staging.publish(name) { out -> src.inputStream().use { check(it.copyTo(out, IO_BUFFER) == src.length()) } }
        return name
    }

    /** One full source for the active file. Other files share the preview budget. */
    fun loadLayers(p: Project, have: Map<String, Bitmap> = emptyMap()): List<Bitmap?> {
        val loaded = HashMap<String, Bitmap>()
        val active = p.layers[p.active].file
        val limit = previewLimit(p.layers.size)
        return p.layers.map { l -> l.file?.let { k ->
            loaded.getOrPut(k) {
                val b = have[k]
                if (k == active) b?.takeIf { l.original(it) } ?: decodeLayer(p, l)
                else b?.preview(limit) ?: decodeLayer(p, l, limit)
            }
        } }
    }

    private fun layerFile(id: Long, name: String) = staging.file(name) ?: layersDir(id)?.file(name) ?: throw IOException(name)

    internal fun decodeLayer(p: Project, l: Layer, limit: Int = Int.MAX_VALUE, allocator: Int = ImageDecoder.ALLOCATOR_SOFTWARE): Bitmap =
        layerFile(p.id, l.file!!).source().decodeImage(allocator = allocator) { decoder, size ->
            if (size.width != l.fileW || size.height != l.fileH) throw IOException("Layer dimensions changed")
            if (size.width.toLong() * size.height > limit) {
                val [w, h] = previewSize(size.width, size.height, limit)
                decoder.setTargetSize(w, h)
            }
        }

    internal inline fun <T> withOriginal(p: Project, l: Layer, cached: Bitmap?, use: (Bitmap?) -> T): T {
        if (l.file == null || l.original(cached)) return use(cached)
        val full = decodeLayer(p, l)
        return try { use(full) } finally { full.recycle() }
    }

    fun readMask(p: Project, l: Layer): LayerMask? = l.mask?.let { layerFile(p.id, it).input().use { input -> input.readTiles(it, l.fileW, l.fileH, ::blankMaskTile) } }

    /** Tiles of [base]'s kind */
    fun readPatch(p: Project, l: Layer, base: Bitmap?): Tiles? = l.patch?.let { layerFile(p.id, it).input().use { input -> input.readTiles(it, l.fileW, l.fileH) { patchTile(base) } } }

    /** Each once; [images] — their pixels */
    fun loadTiles(p: Project, images: List<Bitmap?>): List<Tiles> = p.layers.filter { it.mask != null }.distinctBy { it.mask }.mapNotNull { readMask(p, it) } +
        p.layers.withIndex().filter { it.value.patch != null }.distinctBy { it.value.patch }.mapNotNull { e -> readPatch(p, e.value, images[e.index]) }

    /** Writes those not on disk yet: a file is needed only by a saved state */
    private fun writeTiles(tiles: List<Tiles>, origin: Long) = tiles.forEach { t ->
        if (staging.file(t.id) == null && layersDir(origin)?.file(t.id) == null) staging.publish(t.id) { t.write(it) }
    }

    fun copyLayer(p: Project, name: String, dst: String) = staging.copy(layerFile(p.id, name), dst)

    /** [src] rendered by [t] into its canvas rect, its [mask] the same way. With a [patch] all is flattened into one file; a patch alone → a new one over the canvas.
    Returns the layer, its pixels and new rasters */
    fun bakeLayer(p: Project, src: Layer, mem: Bitmap?, mask: LayerMask?, patch: Tiles?, t: ContentTransform): Triple<Layer, Bitmap?, List<Tiles>> {
        if (mem == null) return patch?.let { bakePatch(p, src, it, t) } ?: Triple(Layer(), null, emptyList())
        val rect = t.layerRect(p.width, p.height, src.w, src.h) ?: return Triple(Layer(), null, emptyList())
        if (patch == null) {
            val written = writeLayer(t.render(mem, rect, src.orient), rect)
            val m = mask?.transformed(stagedName(MASK), t, rect, src.orient)
            return Triple(written.first.copy(mask = m?.id), written.second, listOfNotNull(m))
        }
        val flat = mem.blankLike(mem.width, mem.height)
        val written = try {
            Canvas(flat).drawMasked(mem, mem.width, mem.height, mask, patch, 1f, 255, false, MaskPaints())
            writeLayer(t.render(flat, rect, src.orient), rect)
        } finally { flat.recycle() }
        return Triple(written.first, written.second, emptyList())
    }

    /** [src] without pixels: its patch part rendered by [t] back into tiles over the canvas; [t]'s visible part is fractions of that part */
    private fun bakePatch(p: Project, src: Layer, patch: Tiles, t: ContentTransform): Triple<Layer, Bitmap?, List<Tiles>> {
        val cr = patch.bounds()
        val part = createBitmap(cr.width(), cr.height())
        try {
            Canvas(part).run {
                translate(-cr.left.toFloat(), -cr.top.toFloat())
                drawTiles(patch.levels[0], patch.cols(0), 1f, tilePaint(), RectF())
            }
            val oc = RectF(cr).also { orientMatrix(src.orient, src.fileW, src.fileH).mapRect(it) } // layer px
            val b = t.box
            val tp = t.copy(box = ContentBox((b.left * src.w - oc.left) / oc.width(), (b.top * src.h - oc.top) / oc.height(), (b.right * src.w - oc.left) / oc.width(), (b.bottom * src.h - oc.top) / oc.height()))
            val rect = tp.layerRect(p.width, p.height, oc.width().roundToInt(), oc.height().roundToInt()) ?: return Triple(Layer(), null, emptyList())
            val out = tp.render(part, rect, src.orient)
            val tiles = try { out.tiledAt(stagedName(PATCH), p.width, p.height, rect.left, rect.top) } finally { out.recycle() }
            return Triple(if (tiles == null) Layer() else Layer(w = p.width, h = p.height, patch = tiles.id), null, listOfNotNull(tiles))
        } finally { part.recycle() }
    }

    /** [l] flattened into a new upright file over canvas rect [r] (Stroke.room), opacity not baked. Returns the layer and its pixels */
    fun grownLayer(l: Layer, mem: Bitmap?, mask: LayerMask?, patch: Tiles?, r: Rect) = writeLayer(l.pixels(mem, mask, patch, r), r)

    private fun Layer.patchArea(patch: Tiles) = Rect().also { toCanvas(patch.bounds()).round(it) }

    /** [l]'s px that [sel] selects (null — all), mask and patch applied, opacity not baked, cropped. Copied as stored: the orientation goes to the new layer */
    fun cropLayer(l: Layer, mem: Bitmap?, mask: LayerMask?, patch: Tiles?, sel: Selection?, skipEmpty: Boolean = false): Pair<Layer, Bitmap?> {
        val r = l.region().apply { if (sel != null) op(sel.reach, Region.Op.INTERSECT) }
        if (mem == null) patch?.let { r.op(l.patchArea(it), Region.Op.INTERSECT) }
        if (r.isEmpty) return Layer() to null
        val rect = r.bounds
        val s = Rect().also { l.toFile(rect).round(it) }
        val m = Matrix().apply { setTranslate(s.left.toFloat(), s.top.toFloat()); postConcat(l.fileToCanvas()) } // part px → canvas px
        val bmp = mem?.blankLike(s.width(), s.height()) ?: createBitmap(s.width(), s.height())
        Canvas(bmp).apply {
            withSave {
                translate(-s.left.toFloat(), -s.top.toFloat())
                drawMasked(mem, l.fileW, l.fileH, mask, patch, 1f, 255, false, MaskPaints())
            }
            concat(Matrix().also { m.invert(it) })
            withSave {
                clipOutPath(r.boundaryPath) // whole-px edges: no AA
                drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            }
            sel?.feather?.draw(this, keepPaint())
        }
        if (skipEmpty && contentBox(bmp, bmp.width, bmp.height).empty) {
            bmp.recycle()
            return Layer() to null
        }
        return writeLayer(bmp, rect, m.toOrient())
    }

    /** No px with any opacity in [area], mask and patch applied; stops at the first */
    fun isClear(l: Layer, mem: Bitmap?, mask: LayerMask?, patch: Tiles?, area: Region): Boolean {
        val r = l.region().apply { op(area, Region.Op.INTERSECT) }
        if (mem == null) patch?.let { r.op(l.patchArea(it), Region.Op.INTERSECT) }
        if (r.isEmpty) return true
        val toFile = l.canvasToFile()
        val row = IntArray(l.fileW)
        val tmp = IntArray(TILE)
        val iter = RegionIterator(r)
        val c = Rect()
        val f = RectF()
        while (iter.next(c)) {
            f.set(c)
            toFile.mapRect(f)
            f.round(c)
            for (y in c.top until c.bottom) {
                readLine(mem, mask, patch, row, c.left, y, true, c.width(), tmp)
                for (x in 0 until c.width()) if ((row[x] ushr 24) != 0) return false
            }
        }
        return true
    }

    /** Px with any opacity as a canvas region; no alpha channel → the whole layer */
    fun visibleRegion(l: Layer, mem: Bitmap?, mask: LayerMask?, patch: Tiles?): Region =
        if (mem != null && !mem.hasAlpha() && mask == null && patch == null) l.region() else visibleRegion(mem, l.fileW, l.fileH, l.fileToCanvas(), mask, patch)

    /** [idx] bottom to top; opacity, masks and patches baked in (100%, none of them); hidden layers merge too. Color space of the lowest with pixels.
    [area] — only what it selects, cropped */
    fun mergeLayers(p: Project, idx: List<Int>, mem: List<Bitmap?>, masks: List<LayerMask?>, patches: List<Tiles?>, area: Selection? = null): Pair<Layer, Bitmap?> {
        val parts = idx.filter { p.layers[it].hasImage }
        val r = Region()
        for (i in parts) r.op(p.layers[i].region(), Region.Op.UNION)
        r.op(0, 0, p.width, p.height, Region.Op.INTERSECT) // a patch may reach past a cropped canvas
        if (area != null) r.op(area.reach, Region.Op.INTERSECT)
        if (r.isEmpty) return Layer() to null
        val rect = r.bounds
        val out = parts.firstNotNullOfOrNull { mem[it] }?.blankLike(rect.width(), rect.height()) ?: createBitmap(rect.width(), rect.height())
        val canvas = Canvas(out).apply {
            translate(-rect.left.toFloat(), -rect.top.toFloat())
            if (area != null) clipPath(r.boundaryPath) // whole-px edges: no AA
        }
        val paints = MaskPaints() // 1:1 on integer coordinates
        for (i in parts) withOriginal(p, p.layers[i], mem[i]) { canvas.drawLayer(p.layers[i], it, masks[i], patches[i], paints) }
        area?.feather?.draw(canvas, keepPaint())
        return writeLayer(out, rect)
    }

    /** [out] becomes the layer's pixels as is (its PNG decodes exactly to them); [orient] — how it lies in [rect]. Visible, 100% */
    internal fun writeLayer(out: Bitmap, rect: Rect, orient: Int = 0): Pair<Layer, Bitmap> {
        val name = stagedName("png")
        staging.publish(name) { out.writePng(it) }
        return Layer(name, x = rect.left, y = rect.top, w = rect.width(), h = rect.height(), orient = orient) to out
    }

    fun discardStaged(names: Collection<String>) {
        val keep = recorded?.layers?.files().orEmpty().toSet()
        names.filter { ProjectTree.managed(it) && it !in keep }.forEach { name ->
            staging[name]?.takeUnless { it.directory }?.let(staging::delete)
        }
    }

    fun saveRecovery(p: Project?, tiles: List<Tiles> = emptyList()) {
        val file = staging.file(RECOVERY)
        if (file != null) check(recorded != null && parseProject(file.text()) == recorded)
        if (p == recorded && (file != null || p == null)) return
        if (p == null) file?.let(staging::delete) else {
            writeTiles(tiles, p.id)
            check(complete(p, true))
            staging.replace(RECOVERY, p.toJson().put("id", p.id).toString()) { parseProject(it) != null }
        }
        recorded = p
    }

    private fun writeThumb(p: Project, images: List<Bitmap?>, tiles: List<Tiles>) {
        val k = minOf(1f, THUMB_SIDE.toFloat() / maxOf(p.width, p.height))
        val tw = (p.width * k).roundToInt().coerceAtLeast(1)
        val th = (p.height * k).roundToInt().coerceAtLeast(1)
        // Scale from the rounded size: a full-canvas layer covers it with no translucent edge
        val kx = tw / p.width.toFloat()
        val ky = th / p.height.toFloat()
        val thumb = createBitmap(tw, th)
        try {
            val canvas = Canvas(thumb)
            val paints = MaskPaints()
            p.layers.forEachIndexed { i, l ->
                if (l.visible && l.hasImage) {
                    val src = images[i]
                    val turned = (l.orient and 1) == 1
                    val dw = if (turned) l.h * ky else l.w * kx
                    val dh = if (turned) l.w * kx else l.h * ky
                    // Halve to < 2× the target: one bilinear pass causes moiré. src is the editor's: untouched
                    val bmp = src?.halveWhile({ it.width > dw * 2 }, { it.height > dh * 2 })
                    canvas.drawLayer(l, bmp, tiles.firstOrNull { it.id == l.mask }, tiles.firstOrNull { it.id == l.patch }, paints, filter = true, kx = kx, ky = ky)
                    if (bmp !== src) bmp?.recycle()
                }
            }
            val dir = checkNotNull(dirOf(p.id))
            dir.file(THUMB)?.let(dir::delete)
            dir.publish(THUMB) { check(thumb.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it)) }
        } finally { thumb.recycle() }
    }
}
