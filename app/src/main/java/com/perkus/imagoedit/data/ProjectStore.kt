package com.perkus.imagoedit.data

import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace.Rgb
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

private const val THUMB_SIDE = 384 // длинная сторона, px
private const val META = "project.json"
private const val THUMB = "thumb.webp"
private const val RECOVERY = "recovery.json" // несохранённое состояние, в staging рядом со своими файлами

private data class FileStamp(val id: String, val bytes: Long, val modified: Long)
private fun ProjectTree.Entry.stamp() = FileStamp(id, totalBytes(), modified)
private data class BitmapFlags(val alpha: Boolean?, val gainmap: Boolean)

private fun FileStamp.sourceJson(flags: BitmapFlags, image: ImageFacts) = JSONObject()
    .put("version", 1).put("id", id).put("bytes", bytes).put("modified", modified)
    .put("bitmapAlpha", flags.alpha ?: JSONObject.NULL).put("gainmap", flags.gainmap)
    .put("alpha", image.alpha ?: JSONObject.NULL).put("alphaType", image.alphaType ?: JSONObject.NULL)

private fun JSONObject.matches(expected: JSONObject) = expected.keys().asSequence().all { key ->
    val value = opt(key) ?: return@all false
    when (val other = expected.get(key)) {
        is Long -> (value is Int || value is Long) && (value as Number).toLong() == other
        is Double -> value is Number && value.toDouble() == other
        else -> value == other
    }
}

private fun JSONObject.baseFacts(layer: Layer, bytes: Long, source: JSONObject): ImageFacts? {
    val w = opt("width") as? Int ?: return null
    val h = opt("height") as? Int ?: return null
    if (w <= 0 || h <= 0 || w != layer.w || h != layer.h) return null
    val format = opt("format") as? String ?: return null
    val alpha = source.opt("alpha") as? Boolean
    val alphaType = source.opt("alphaType") as? String
    val orientation = opt("orientation") as? Int
    val bits = opt("bitsPerChannel") as? Int
    if (format.isBlank() || format != format.uppercase() ||
        orientation != null && orientation !in 1..8 || bits != null && bits !in 1..255 ||
        alpha == null && source.opt("bitmapAlpha") is Boolean ||
        alphaType != null && (alpha != true || alphaType !in listOf("straight", "key", "indexed"))) return null
    fun string(key: String) = opt(key) as? String
    when (string("model")) {
        null, "gray", "indexed", "RGB", "YCbCr", "CMYK" -> Unit
        else -> return null
    }
    if (alphaType == "indexed" && string("model") != "indexed" ||
        source.opt("gainmap") == true && string("range") != "HDR") return null
    return ImageFacts(format, bytes, orientW(layer.orient, w, h), orientH(layer.orient, w, h),
        orientation, string("density"), string("model"), string("space"), bits, string("channel"),
        string("range"), string("transfer"), string("white"), alpha, alphaType, string("sampling"),
        opt("icc") as? Boolean, opt("exif") as? Boolean, string("compression"))
}

private fun Layer.toJson(current: JSONObject, source: JSONObject?) = JSONObject().put("file", file).put("visible", visible).put("x", x).put("y", y).put("w", w).put("h", h).put("opacity", opacity).put("blend", blend.name)
    .put("orient", orient).put("mask", mask).put("patch", patch).put("id", id).put("rgb", profile?.json())
    .put("current", current).put("source", source)

private fun JSONObject.toLayer(index: Int) = Layer(optString("file").ifEmpty { null }, optBoolean("visible", true), optInt("x"), optInt("y"), optInt("w"), optInt("h"), optInt("opacity", MAX_OPACITY),
    optString("blend").let { n -> Blend.entries.firstOrNull { it.name == n } } ?: Blend.NORMAL, optInt("orient"), optString("mask").ifEmpty { null }, optString("patch").ifEmpty { null },
    optLong("id", -1L - index), optJSONObject("rgb")?.readRgb())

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
} catch (_: JSONException) { null } catch (_: IllegalArgumentException) { null }

private var initialSweepCompleted = false

class ProjectStore(app: Application) {
    internal val memory: ActivityManager = app.getSystemService(ActivityManager::class.java)
    internal val ram = ActivityManager.MemoryInfo().also(memory::getMemoryInfo).totalMem
    internal val cacheDir: File = app.cacheDir
    internal val storage: StorageManager = app.getSystemService(StorageManager::class.java)
    private val root get() = ProjectTree.root
    private val staging get() = ProjectTree.staging
    internal val stagedSizes = ConcurrentHashMap<String, Long>()
    internal var recorded: Project? = null
        private set
    private val thumbnails = HashMap<Long, ProjectTree.Entry>()
    private val sizes = HashMap<Long, Long>()
    private val analyses = HashMap<FileStamp, MutableMap<BitmapFlags, ImageFacts>>()
    private var currents = HashMap<FactInputs, JSONObject>()
    private var seeded = false

    fun endSession() {
        analyses.clear()
        currents.clear()
        seeded = false
    }

    private fun dirOf(id: Long) = root[id.toString()]?.children()
    private fun layersDir(id: Long) = dirOf(id)?.get("layers")?.children()

    private fun Layer.extraBytes(resolve: (String) -> ProjectTree.Entry?, usage: RasterUsage? = null): Long {
        val maskBytes = mask?.let(resolve)?.totalBytes()
        val patchBytes = patch?.let(resolve)?.totalBytes()
        if (usage != null) {
            if (maskBytes != null) usage.masks += maskBytes
            if (patchBytes != null) usage.patches += patchBytes
        }
        return (maskBytes ?: 0L) + (patchBytes ?: 0L)
    }

    internal fun layerFacts(p: Project, l: Layer, bitmap: Bitmap?): Pair<ImageFacts, RasterUsage> {
        val image = l.file?.let { layerFile(p.id, it).fileFacts(bitmap) }
        val disk = RasterUsage()
        image?.bytes?.let { disk.originals += it }
        val extra = l.extraBytes({ staging.file(it) ?: layersDir(p.id)?.file(it) }, disk)
        return l.factInputs(p, image, extra).currentFacts() to disk
    }

    private fun Project.toJson(images: List<Bitmap?>, resolve: (String) -> ProjectTree.Entry): JSONObject {
        val rows = JSONArray()
        val next = HashMap<FactInputs, JSONObject>(layers.size)
        layers.forEachIndexed { i, layer ->
            var source: JSONObject? = null
            val image = layer.file?.let { name ->
                val file = resolve(name)
                val stamp = file.stamp()
                val bitmap = images[i]
                val flags = BitmapFlags(bitmap?.hasAlpha(), bitmap.hasImageGainmap())
                val variants = analyses.getOrPut(stamp) { HashMap() }
                val facts = variants[flags] ?: file.fileFacts(bitmap) { variants[flags] = it }
                if (flags in variants) source = stamp.sourceJson(flags, facts)
                facts
            }
            val inputs = layer.factInputs(this, image, layer.extraBytes(resolve))
            val current = if (image != null && source == null) inputs.currentFacts().json()
                else next.getOrPut(inputs) { currents[inputs] ?: inputs.currentFacts().json() }
            rows.put(layer.toJson(current, source))
        }
        currents = next
        return JSONObject().put("name", name).put("w", width).put("h", height).put("updated", updated).put("layers", rows)
    }

    fun projectBytes(id: Long) = sizes.getOrPut(id) { dirOf(id)?.totalBytes() ?: throw IOException(id.toString()) }

    internal suspend fun fileSizes(id: Long? = null): ProjectFiles {
        val context = currentCoroutineContext()
        context.ensureActive()
        val dir = if (id == null) staging else dirOf(id) ?: throw IOException(id.toString())
        val meta = dir.file(if (id == null) RECOVERY else META)
        val thumb = id?.let { dir[THUMB] }
        val layerFiles = id?.let(::layersDir)
        val metadata = FileUsage()
        val images = FileUsage()
        val patches = FileUsage()
        val masks = FileUsage()
        val total = dir.totalBytes { file, bytes ->
            context.ensureActive()
            val name = file.name
            when {
                file === meta || file === thumb -> metadata += bytes
                name.endsWith(".$PATCH", ignoreCase = true) -> patches += bytes
                name.endsWith(".$MASK", ignoreCase = true) -> masks += bytes
                (id == null || layerFiles?.get(name) === file) && (ProjectTree.managed(name) || isImage(name, file.mime)) -> images += bytes
            }
        }
        return ProjectFiles(total, metadata, images, patches, masks)
    }

    fun initialize(): Pair<Project?, List<Project>> {
        endSession()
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
        stagedSizes.clear()
        for (entry in staging.all) if (ProjectTree.managed(entry.name) && !entry.directory)
            stagedSizes[entry.name] = entry.size ?: 0L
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

    private fun checkOriginal(p: Project): String {
        val text = dirOf(p.id)?.file(META)?.text() ?: throw IOException(META)
        if (parseProject(text, p.id) != p) throw IOException("Project changed")
        return text
    }

    fun rename(original: Project, title: String): Project {
        val dir = dirOf(original.id) ?: throw IOException(META)
        val renamed = original.copy(name = title)
        val text = checkOriginal(original)
        sizes.remove(original.id)
        dir.replace(META, JSONObject(text).put("name", title).toString(2), expected = { it == text }) {
            parseProject(it, original.id) == renamed
        }
        return renamed
    }

    private fun seed(origin: Long, original: Project?, projectText: String? = null, recoveryText: String? = null) {
        if (seeded) return
        val recovery = recorded?.takeIf { it.id == origin }
        val snapshot = recovery ?: original
        if (snapshot == null) {
            seeded = true
            return
        }
        val text = if (recovery != null) recoveryText ?: staging.file(RECOVERY)?.text()
            else projectText ?: dirOf(origin)?.file(META)?.text()
        if (text == null) return
        val rows = try {
            val json = JSONObject(text)
            if (json.toProject(if (recovery == null) origin else json.getLong("id")) != snapshot) return
            json.getJSONArray("layers")
        } catch (_: JSONException) { return }
        val saved = layersDir(origin)
        for (i in 0 until rows.length()) {
            val layer = snapshot.layers[i]
            val name = layer.file ?: continue
            val row = rows.getJSONObject(i)
            val source = row.optJSONObject("source") ?: continue
            val current = row.optJSONObject("current") ?: continue
            val staged = if (recovery != null) staging.file(name) else null
            val file = staged ?: saved?.file(name) ?: continue
            val stamp = file.stamp()
            val flags = BitmapFlags(source.opt("bitmapAlpha") as? Boolean, source.opt("gainmap") as? Boolean ?: continue)
            val variants = analyses.getOrPut(stamp) { HashMap() }
            if (flags in variants) continue
            val image = current.baseFacts(layer, stamp.bytes, source) ?: continue
            if (!source.matches(stamp.sourceJson(flags, image))) continue
            val total = current.optLong("bytes", -1)
            if (total < stamp.bytes || (total > stamp.bytes) != (layer.mask != null || layer.patch != null)) continue
            val inputs = layer.factInputs(snapshot, image, total - stamp.bytes)
            val canonical = inputs.currentFacts().json()
            if (!current.matches(canonical)) continue
            variants[flags] = image
            currents[inputs] = canonical
        }
        seeded = true
    }

    private fun ProjectTree.Directory.copyImage(source: ProjectTree.Entry, name: String) {
        copy(source, name)
        analyses[checkNotNull(file(name)).stamp()] = analyses.getOrPut(source.stamp()) { HashMap() }
    }

    fun save(p: Project, original: Project?, images: List<Bitmap?>, tiles: List<Tiles>, origin: Long) {
        val text = original?.let(::checkOriginal)
        seed(origin, original, projectText = text)
        val dir = root.folder(p.id.toString())
        sizes.remove(p.id)
        if (original?.id != p.id) check(dir.all.all { it.name == "layers" && it.directory })
        val dest = dir.folder("layers")
        dest.clearPartials()
        writeTiles(tiles, origin)
        val bases = p.layers.mapNotNullTo(HashSet()) { it.file }
        for (name in p.layers.files()) {
            val existing = dest.file(name)
            if (existing == null) {
                val source = layerFile(origin, name)
                if (name in bases) dest.copyImage(source, name) else dest.copy(source, name)
            } else {
                val source = staging.file(name) ?: if (origin != p.id) layersDir(origin)?.file(name) else null
                check((existing.size ?: 0L) > 0 && (source == null || source.size == existing.size))
            }
        }
        check(complete(p, false))
        val json = p.toJson(images) { dest.file(it) ?: throw IOException(it) }
        dir.replace(META, json.toString(2)) { parseProject(it, p.id) != null }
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

    private fun publish(name: String, write: (OutputStream) -> Unit) {
        staging.publish(name, write)
        stagedSizes[name] = checkNotNull(staging[name]?.size)
    }

    internal fun stage(src: File, mime: String?): String {
        val name = stagedName(MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "img")
        publish(name) { out -> src.inputStream().use { check(it.copyTo(out, IO_BUFFER) == src.length()) } }
        return name
    }

    fun loadLayers(p: Project, have: Map<String, Bitmap> = emptyMap()): List<Bitmap?> {
        val loaded = HashMap(have)
        return p.layers.map { l -> l.file?.let { loaded.getOrPut(it) { decodeLayer(p, l) } } }
    }

    private fun layerFile(id: Long, name: String) = staging.file(name) ?: layersDir(id)?.file(name) ?: throw IOException(name)

    private inline fun layerSpaces(p: Project, parts: List<Int>, profile: (Int) -> Rgb): Set<Rgb> {
        val spaces = linkedSetOf<Rgb>()
        if (p.active in parts) spaces.add(profile(p.active))
        for (i in parts) if (i != p.active) spaces.add(profile(i))
        return spaces
    }

    private fun Set<Rgb>.widestSpace() = maxByOrNull { it.gamutArea } ?: srgb

    internal fun exportSpace(p: Project, parts: List<Int>): Rgb = layerSpaces(p, parts) { i ->
        val layer = p.layers[i]
        layer.profile ?: layer.file?.let { layerFile(p.id, it).source().header().colorSpace as? Rgb } ?: srgb
    }.widestSpace()

    internal fun decodeLayer(p: Project, l: Layer): Bitmap =
        layerFile(p.id, l.file!!).source().decodeImage { decoder, size ->
            l.profile?.let { decoder.setTargetColorSpace(it) }
            if (size.width != l.fileW || size.height != l.fileH) throw IOException("Layer dimensions changed")
        }.argbPixels(recycleSource = true)

    fun readMask(p: Project, l: Layer): LayerMask? = l.mask?.let { layerFile(p.id, it).input().use { input -> input.readTiles(it, l.fileW, l.fileH, ::blankMaskTile) } }

    /** Raw patch bytes must have their profile before downsampling. */
    fun readPatch(p: Project, l: Layer, base: Bitmap?): Tiles? = l.patch?.let {
        val space = l.rgb(base)
        layerFile(p.id, it).input().use { input -> input.readTiles(it, l.fileW, l.fileH, space::patchTile) }
    }

    /** Each once; [images] — their pixels */
    fun loadTiles(p: Project, images: List<Bitmap?>): List<Tiles> = p.layers.filter { it.mask != null }.distinctBy { it.mask }.mapNotNull { readMask(p, it) } +
        p.layers.withIndex().filter { it.value.patch != null }.distinctBy { it.value.patch }.mapNotNull { e -> readPatch(p, e.value, images[e.index]) }

    /** Writes those not on disk yet: a file is needed only by a saved state */
    private fun writeTiles(tiles: List<Tiles>, origin: Long) = tiles.forEach { t ->
        if (staging.file(t.id) == null && layersDir(origin)?.file(t.id) == null) publish(t.id) { t.write(it) }
    }

    fun copyLayer(p: Project, name: String, dst: String) {
        val source = layerFile(p.id, name)
        staging.copyImage(source, dst)
        stagedSizes[dst] = checkNotNull(source.size)
    }

    /** [src] rendered by [t] into its canvas rect, its [mask] the same way. With a [patch] all is flattened into one file; a patch alone → a new one over the canvas.
    Returns the layer, its pixels and new rasters */
    fun bakeLayer(p: Project, src: Layer, mem: Bitmap?, mask: LayerMask?, patch: Tiles?, t: ContentTransform,
        skipEmpty: Boolean = false, render: (() -> Pair<Bitmap, Rect>?)? = null): Triple<Layer, Bitmap?, List<Tiles>> {
        fun empty() = Triple(Layer(), null, emptyList<Tiles>())
        fun save(out: Bitmap, rect: Rect, m: LayerMask? = null): Triple<Layer, Bitmap?, List<Tiles>> {
            if (skipEmpty && contentBox(out, out.width, out.height, m).empty) {
                if (render == null) out.recycle()
                m?.recycle()
                return empty()
            }
            val [layer, bmp] = writeLayer(out, rect)
            return Triple(if (m == null) layer else layer.copy(mask = m.id), bmp, listOfNotNull(m))
        }
        if (render != null) return render()?.let { [bmp, rect] -> save(bmp, rect) } ?: empty()
        if (mem == null) return patch?.let { bakePatch(p, src, it, t) } ?: empty()
        val rect = t.layerRect(p.width, p.height, src.w, src.h) ?: return empty()
        if (patch == null) return save(t.render(mem, rect, src.orient), rect, mask?.transformed(stagedName(MASK), t, rect, src.orient))
        val flat = mem.blankLike(mem.width, mem.height)
        val out = try {
            Canvas(flat).drawMasked(mem, mem.width, mem.height, mask, patch, 1f, 255, false, MaskPaints())
            t.render(flat, rect, src.orient)
        } finally { flat.recycle() }
        return save(out, rect)
    }

    /** [src] without pixels: its patch part rendered by [t] back into tiles over the canvas; [t]'s visible part is fractions of that part */
    private fun bakePatch(p: Project, src: Layer, patch: Tiles, t: ContentTransform): Triple<Layer, Bitmap?, List<Tiles>> {
        val cr = patch.bounds()
        val part = src.rgb(null).bitmap(cr.width(), cr.height())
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
            return Triple(if (tiles == null) Layer() else Layer(w = p.width, h = p.height, patch = tiles.id, profile = src.profile), null, listOfNotNull(tiles))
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
        val bmp = l.rgb(mem).bitmap(s.width(), s.height())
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

    private fun fullyOpaque(mem: Bitmap?, mask: LayerMask?, patch: Tiles?) = mem?.hasAlpha() == false && mask == null && patch == null

    /** No px with any opacity in [area], mask and patch applied; stops at the first */
    fun isClear(l: Layer, mem: Bitmap?, mask: LayerMask?, patch: Tiles?, area: Region): Boolean {
        val r = l.region().apply { op(area, Region.Op.INTERSECT) }
        if (mem == null) patch?.let { r.op(l.patchArea(it), Region.Op.INTERSECT) }
        if (r.isEmpty) return true
        if (fullyOpaque(mem, mask, patch)) return false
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
        if (fullyOpaque(mem, mask, patch)) l.region() else visibleRegion(mem, l.fileW, l.fileH, l.fileToCanvas(), mask, patch)

    /** [idx] bottom to top; opacity, masks and patches baked in (100%, none of them); hidden layers merge too.
    [area] — only what it selects, cropped */
    fun mergeLayers(p: Project, idx: List<Int>, mem: List<Bitmap?>, masks: List<LayerMask?>, patches: List<Tiles?>, area: Selection? = null): Pair<Layer, Bitmap?> {
        val parts = idx.filter { p.layers[it].hasImage }
        val r = Region()
        for (i in parts) r.op(p.layers[i].region(), Region.Op.UNION)
        r.op(0, 0, p.width, p.height, Region.Op.INTERSECT) // a patch may reach past a cropped canvas
        if (area != null) r.op(area.reach, Region.Op.INTERSECT)
        val spaces = layerSpaces(p, parts) { i -> p.layers[i].rgb(mem[i]) }
        val space = spaces.widestSpace()
        if (r.isEmpty) return Layer(profile = space.stored) to null
        val rect = r.bounds
        val out = space.bitmap(rect.width(), rect.height())
        val direct = spaces.size == 1 && out.rgb in spaces
        val band = if (direct) out.height else minOf(out.height, TILE)
        val stack = LayerStack(out.width, band, out.takeIf { direct })
        val canvas = Canvas(out)
        try {
            for (y in 0 until out.height step band) {
                if (!direct) stack.reset(spaces)
                for (i in parts) stack.add(p.layers[i], mem[i], masks[i], patches[i], rect.left, rect.top + y)
                if (!direct) stack.show(canvas, 0f, y.toFloat())
            }
        } finally { stack.finish() }
        if (area != null) canvas.keepSelected(area, Matrix().apply { setTranslate(-rect.left.toFloat(), -rect.top.toFloat()) }, true)
        return writeLayer(out, rect)
    }

    /** [out] becomes the layer's pixels as is (its PNG decodes exactly to them); [orient] — how it lies in [rect]. Visible, 100% */
    internal fun writeLayer(out: Bitmap, rect: Rect, orient: Int = 0): Pair<Layer, Bitmap> {
        val name = stagedName("png")
        publish(name) { out.writeCompressed(it) }
        return Layer(name, x = rect.left, y = rect.top, w = rect.width(), h = rect.height(), orient = orient, profile = out.rgb.stored) to out
    }

    fun discardStaged(names: Collection<String>) {
        val keep = recorded?.layers?.files().orEmpty().toSet()
        names.filter { ProjectTree.managed(it) && it !in keep }.forEach { name ->
            staging[name]?.takeUnless { it.directory }?.let { file ->
                staging.delete(file)
                file.size?.let { analyses.remove(FileStamp(file.id, it, file.modified)) }
            }
            stagedSizes.remove(name)
        }
    }

    fun saveRecovery(p: Project?, tiles: List<Tiles> = emptyList(), images: List<Bitmap?> = emptyList(), original: Project? = null) {
        val file = staging.file(RECOVERY)
        val text = file?.text()
        if (text != null) check(recorded != null && parseProject(text) == recorded)
        if (p == recorded && (file != null || p == null)) return
        if (p == null) file?.let {
            if (original != null) seed(original.id, original, recoveryText = text)
            staging.delete(it)
        } else {
            seed(p.id, original, recoveryText = text)
            writeTiles(tiles, p.id)
            check(complete(p, true))
            val json = p.toJson(images) { layerFile(p.id, it) }.put("id", p.id)
            staging.replace(RECOVERY, json.toString()) { parseProject(it) != null }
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
            val stack = LayerStack(tw, th, thumb)
            p.layers.forEachIndexed { i, l ->
                if (l.visible && l.hasImage) {
                    val src = images[i]
                    val turned = (l.orient and 1) == 1
                    val dw = if (turned) l.h * ky else l.w * kx
                    val dh = if (turned) l.w * kx else l.h * ky
                    // Halve to < 2× the target: one bilinear pass causes moiré. src is the editor's: untouched
                    val bmp = src?.halveWhile({ it.width > dw * 2 }, { it.height > dh * 2 })
                    stack.add(l, bmp, tiles.firstOrNull { it.id == l.mask }, tiles.firstOrNull { it.id == l.patch }, kx = kx, ky = ky)
                    if (bmp !== src) bmp?.recycle()
                }
            }
            stack.finish()
            val dir = checkNotNull(dirOf(p.id))
            dir.file(THUMB)?.let(dir::delete)
            dir.publish(THUMB) { thumb.writeCompressed(it, Bitmap.CompressFormat.WEBP_LOSSLESS) }
        } finally { thumb.recycle() }
    }
}
