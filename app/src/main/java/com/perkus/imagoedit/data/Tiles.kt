package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace.Rgb
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.RegionIterator
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.floor

const val TILE = 256 // px файла слоя: единица заливки в GPU, записи и шага Undo
private const val TILE_BYTES = TILE * TILE * 4

/** Threads tiles are made on: one per core */
internal val WORKERS = Runtime.getRuntime().availableProcessors()
private val pool by lazy { Executors.newFixedThreadPool(WORKERS) { Thread(it, "tiles").apply { isDaemon = true } } }

/** [work] for 0 until [n] on all cores; a `worker` (0 until [WORKERS]) runs on one thread at a time — its scratch is that thread's. Not from inside [work].
Once all stop, the first failure is rethrown */
internal fun parallel(n: Int, work: (worker: Int, i: Int) -> Unit) {
    if (n <= 1) { if (n == 1) work(0, 0); return }
    val next = AtomicInteger()
    val failed = AtomicReference<Throwable>()
    val tasks = List(minOf(WORKERS, n)) { wk ->
        pool.submit {
            try {
                while (failed.get() == null) {
                    val i = next.getAndIncrement()
                    if (i >= n) break
                    work(wk, i)
                }
            } catch (e: Throwable) { failed.compareAndSet(null, e) }
        }
    }
    tasks.forEach { it.get() }
    failed.get()?.let { throw it }
}

/** Tiles along a side of [len] file px at level [n] (2ⁿ× smaller) */
internal fun tilesAlong(len: Int, n: Int) = (((len + (1 shl n) - 1) shr n) + TILE - 1) / TILE

internal fun levelCount(w: Int, h: Int): Int {
    var n = 0
    while (tilesAlong(w, n) > 1 || tilesAlong(h, n) > 1) n++
    return n + 1
}

/** Px of a tile from [start] (level px) on the layer */
private fun valid(len: Int, n: Int, start: Int) = minOf(TILE, ((len + (1 shl n) - 1) shr n) - start)

private val Bitmap.bpp get() = if (config == Bitmap.Config.ALPHA_8) 1 else 4

/** Its [unit] B at [at] repeated over [len] B from there */
internal fun ByteArray.spread(at: Int, unit: Int, len: Int) {
    var done = unit
    while (done < len) {
        val n = minOf(done, len - done)
        System.arraycopy(this, at, this, at + done, n)
        done += n
    }
}

/** Past the layer's edge ([vw]×[vh]) the edge px repeat: filtered sampling sees the edge, as a clamped texture */
internal fun ByteArray.clampPad(vw: Int, vh: Int, bpp: Int) {
    val row = TILE * bpp
    val pad = (TILE - vw) * bpp
    if (pad > 0) for (y in 0 until vh) spread(y * row + (vw - 1) * bpp, bpp, pad + bpp)
    for (y in vh until TILE) System.arraycopy(this, (vh - 1) * row, this, y * row, row)
}

/** A TILE² bitmap; [raw] — TILE_BYTES */
internal fun Bitmap.clampPad(vw: Int, vh: Int, raw: ByteArray) {
    if (vw == TILE && vh == TILE) return
    copyPixelsToBuffer(ByteBuffer.wrap(raw))
    raw.clampPad(vw, vh, bpp)
    copyPixelsFromBuffer(ByteBuffer.wrap(raw))
}

/** A [w]×[h] raster of premultiplied RGBA bytes in TILE tiles of [like]'s kind, each drawn by [render] on first use. */
internal class Rendered(private val w: Int, private val h: Int, private val like: Rgb, private val render: (Bitmap, Int, Int) -> Unit) {
    private val cols = (w + TILE - 1) / TILE
    private val tiles = arrayOfNulls<ByteArray>(cols * ((h + TILE - 1) / TILE))
    private var scratch: Bitmap? = null

    /** Reads a [bw]×[bh] block at ([ox], [oy]) into [buf], edge px repeated past the raster. */
    fun copy(ox: Int, oy: Int, bw: Int, bh: Int, buf: ByteArray) {
        for (j in 0 until bh) {
            val ty = (oy + j).coerceIn(0, h - 1)
            var i = 0
            while (i < bw) {
                val x = ox + i
                val inside = x in 0 until w
                val cx = x.coerceIn(0, w - 1)
                val run = if (inside) minOf(bw - i, w - x, TILE - x % TILE) else if (x < 0) minOf(bw - i, -x) else bw - i
                val t = tile(ty / TILE * cols + cx / TILE)
                val at = 4 * (ty % TILE * TILE + cx % TILE)
                val o = 4 * (j * bw + i)
                System.arraycopy(t, at, buf, o, if (inside) 4 * run else 4)
                if (!inside) buf.spread(o, 4, 4 * run)
                i += run
            }
        }
    }

    private fun tile(k: Int) = tiles[k] ?: ByteArray(4 * TILE * TILE).also { t ->
        val b = scratch ?: like.patchTile().also { scratch = it }
        render(b, k % cols * TILE, k / cols * TILE)
        b.copyPixelsToBuffer(ByteBuffer.wrap(t))
        tiles[k] = t
    }

    fun recycle() { scratch?.recycle() }
}

/** Immutable raster of ALPHA_8 or ARGB_8888 tiles: [levels][0] row by row, each next level 2× smaller; a missing tile — empty.
Tiles never change: an edit makes new ones and shares the rest, so a history step holds only the replaced ones. [id] — also the file name */
class Tiles(val id: String, val w: Int, val h: Int, val levels: List<Array<Bitmap?>>) {
    fun cols(n: Int) = tilesAlong(w, n)

    /** Only for one nothing else holds (export) */
    fun recycle() = levels.forEach { l -> l.forEach { it?.recycle() } }
}

/** Paint() anti-aliases since API 31: shared tile edges would show a grid */
fun tilePaint() = Paint().apply { isAntiAlias = false }

private val tileClip = ThreadLocal<Rect>()

/** [unit] px per tile px, tile 0 at ([x0], [y0]); [blank] — paints a missing tile's rect, null — skipped */
fun Canvas.drawTiles(tiles: Array<Bitmap?>, cols: Int, unit: Float, paint: Paint, r: RectF, blank: Paint? = null, x0: Float = 0f, y0: Float = 0f) {
    if (tiles.isEmpty()) return
    val clip = tileClip.get() ?: Rect().also(tileClip::set)
    if (!getClipBounds(clip)) return
    val side = TILE * unit
    // Canvas rounds local clip bounds to integers.
    val firstCol = floor((clip.left - 1f - x0) / side).toInt().coerceAtLeast(0)
    val lastCol = floor((clip.right + 1f - x0) / side).toInt().coerceAtMost(cols - 1)
    if (firstCol > lastCol) return
    val firstRow = floor((clip.top - 1f - y0) / side).toInt().coerceAtLeast(0)
    val lastRow = floor((clip.bottom + 1f - y0) / side).toInt().coerceAtMost(tiles.lastIndex / cols)
    for (row in firstRow..lastRow) {
        val base = row * cols
        val top = y0 + row * side
        val bottom = y0 + (row + 1) * side
        for (col in firstCol..minOf(lastCol, tiles.lastIndex - base)) {
            val t = tiles[base + col]
            if (t == null && blank == null) continue
            r.set(x0 + col * side, top, x0 + (col + 1) * side, bottom)
            if (quickReject(r.left, r.top, r.right, r.bottom)) continue
            if (t != null) drawBitmap(t, null, r, paint) else if (blank != null) drawRect(r, blank)
        }
    }
}

/** These TILE² px (RGBA bytes) averaged 2ⁿ×2ⁿ, as the layer's smaller copies, into [out] (as large) from its px ([ox], [oy]) */
internal fun ByteArray.shrinkInto(n: Int, out: ByteArray, ox: Int, oy: Int) {
    if (n == 0) { copyInto(out); return }
    val m = 1 shl n
    val half = m * m / 2
    val q = TILE shr n
    for (y in 0 until q) for (x in 0 until q) {
        val o = 4 * ((oy + y) * TILE + ox + x)
        for (c in 0 until 4) {
            var sum = half
            for (j in 0 until m) {
                val row = 4 * ((y * m + j) * TILE + x * m) + c
                for (i in 0 until m) sum += this[row + 4 * i].toInt() and 0xFF
            }
            out[o + c] = (sum shr 2 * n).toByte()
        }
    }
}

/** One display tile built from full-size RGBA tiles, with the same rounding and edge padding as edited tiles. One scratch tile per level. */
internal fun Bitmap.sampleTile(w: Int, h: Int, n: Int, tx: Int, ty: Int, scratch: List<ByteArray>, read: (Bitmap, Int, Int) -> Unit) {
    fun fill(level: Int, x: Int, y: Int) {
        val vw = valid(w, level, x * TILE)
        val vh = valid(h, level, y * TILE)
        val out = scratch[level]
        if (level == 0) {
            read(this, x * TILE, y * TILE)
            if (n == 0) return clampPad(vw, vh, out)
            copyPixelsToBuffer(ByteBuffer.wrap(out))
        } else {
            val cols = tilesAlong(w, level - 1)
            val rows = tilesAlong(h, level - 1)
            for (dy in 0..1) for (dx in 0..1) {
                val sx = x * 2 + dx
                val sy = y * 2 + dy
                if (sx >= cols || sy >= rows) continue
                fill(level - 1, sx, sy)
                Kernels.halveInto(scratch[level - 1], out, TILE, 4, dx, dy)
            }
        }
        out.clampPad(vw, vh, 4)
    }
    fill(n, tx, ty)
    if (n > 0) copyPixelsFromBuffer(ByteBuffer.wrap(scratch[n]))
}

/** 2×2 tiles of the level below averaged byte by byte; none → null. [sub], [out] — TILE_BYTES */
private fun halve(below: Array<Bitmap?>, cols: Int, rows: Int, cx: Int, cy: Int, vw: Int, vh: Int, sub: ByteArray, out: ByteArray): Bitmap? {
    var like: Bitmap? = null
    out.fill(0)
    for (dy in 0..1) for (dx in 0..1) {
        if (cx + dx >= cols || cy + dy >= rows) continue
        val t = below[(cy + dy) * cols + cx + dx] ?: continue
        like = t
        val bpp = t.bpp
        t.copyPixelsToBuffer(ByteBuffer.wrap(sub))
        Kernels.halveInto(sub, out, TILE, bpp, dx, dy)
    }
    val t = like ?: return null
    out.clampPad(vw, vh, t.bpp)
    return t.blankLike(TILE, TILE).apply { copyPixelsFromBuffer(ByteBuffer.wrap(out)) }
}

private fun redoLevels(levels: List<Array<Bitmap?>>, w: Int, h: Int, changed: BooleanArray) {
    val subs = arrayOfNulls<ByteArray>(WORKERS)
    val outs = arrayOfNulls<ByteArray>(WORKERS)
    var below = changed
    for (n in 1 until levels.size) {
        val cols = tilesAlong(w, n)
        val subCols = tilesAlong(w, n - 1)
        val subRows = tilesAlong(h, n - 1)
        val up = BooleanArray(levels[n].size)
        for (k in below.indices) if (below[k]) up[k / subCols / 2 * cols + k % subCols / 2] = true
        val ks = up.indices.filter { up[it] }
        parallel(ks.size) { wk, i ->
            val k = ks[i]
            levels[n][k] = halve(levels[n - 1], subCols, subRows, k % cols * 2, k / cols * 2, valid(w, n, k % cols * TILE), valid(h, n, k / cols * TILE),
                subs[wk] ?: ByteArray(TILE_BYTES).also { subs[wk] = it }, outs[wk] ?: ByteArray(TILE_BYTES).also { outs[wk] = it })
        }
        below = up
    }
}

/** [make] remakes each [touched] level-0 tile from its old one (null — empty); an immutable result is shared as is. Nothing left → null.
Tiles are made on all cores: [make] uses the `worker`'s scratch (see [parallel]) */
internal fun Tiles?.edited(id: String, w: Int, h: Int, touched: BooleanArray, make: (worker: Int, old: Bitmap?, x: Int, y: Int) -> Bitmap?): Tiles? {
    val levels = this?.levels?.map { it.copyOf() } ?: List(levelCount(w, h)) { n -> arrayOfNulls(tilesAlong(w, n) * tilesAlong(h, n)) }
    val cols = tilesAlong(w, 0)
    val raws = arrayOfNulls<ByteArray>(WORKERS)
    val ks = touched.indices.filter { touched[it] }
    parallel(ks.size) { wk, i ->
        val k = ks[i]
        val x = k % cols * TILE
        val y = k / cols * TILE
        levels[0][k] = make(wk, levels[0][k], x, y)?.also { t -> if (t.isMutable) t.clampPad(valid(w, 0, x), valid(h, 0, y), raws[wk] ?: ByteArray(TILE_BYTES).also { raws[wk] = it }) }
    }
    if (levels[0].all { it == null }) return null
    redoLevels(levels, w, h, touched)
    return Tiles(id, w, h, levels)
}

/** Rect in file px, edges inclusive */
internal fun BooleanArray.mark(cols: Int, rows: Int, left: Float, top: Float, right: Float, bottom: Float) {
    val c0 = floor(left / TILE).toInt().coerceAtLeast(0)
    val c1 = floor(right / TILE).toInt().coerceAtMost(cols - 1)
    val r0 = floor(top / TILE).toInt().coerceAtLeast(0)
    val r1 = floor(bottom / TILE).toInt().coerceAtMost(rows - 1)
    for (y in r0..r1) for (x in c0..c1) this[y * cols + x] = true
}

internal fun BooleanArray.mark(cols: Int, rows: Int, rects: IntArray) {
    for (k in rects.indices step 4) mark(cols, rows, rects[k].toFloat(), rects[k + 1].toFloat(), rects[k + 2] - 1f, rects[k + 3] - 1f)
}

/** [m]: 90° turns, flips and whole-px shifts only */
internal fun Region.rects(m: Matrix): IntArray {
    val out = ArrayList<Int>()
    val r = Rect()
    val f = RectF()
    val iter = RegionIterator(this)
    while (iter.next(r)) {
        f.set(r)
        m.mapRect(f)
        f.round(r)
        out += r.left; out += r.top; out += r.right; out += r.bottom
    }
    return out.toIntArray()
}

/** [old] copied or [blank], then [draw] in file px, clipped to the layer */
internal inline fun tileDrawn(old: Bitmap?, blank: () -> Bitmap, x: Int, y: Int, w: Int, h: Int, draw: (Canvas) -> Unit): Bitmap {
    val t = old?.let { it.copy(it.config!!, true) ?: throw OutOfMemoryError() } ?: blank()
    Canvas(t).run {
        translate(-x.toFloat(), -y.toFloat())
        clipRect(0, 0, w, h)
        draw(this)
    }
    return t
}

/** Level 0 [tiles] with their smaller copies; none → null */
internal fun built(id: String, w: Int, h: Int, tiles: Array<Bitmap?>): Tiles? {
    val all = BooleanArray(tiles.size) { tiles[it] != null }
    if (all.none { it }) return null
    val levels = List(levelCount(w, h)) { n -> if (n == 0) tiles else arrayOfNulls(tilesAlong(w, n) * tilesAlong(h, n)) }
    redoLevels(levels, w, h, all)
    return Tiles(id, w, h, levels)
}

internal val Tiles.mutableTiles get() = levels.asSequence().flatMap { it.asSequence() }.filterNotNull().filter { it.isMutable }

/** Tiles of this bitmap lying at file px ([x0], [y0]) of a [w]×[h] layer, only where some px isn't transparent */
internal fun Bitmap.tiledAt(id: String, w: Int, h: Int, x0: Int, y0: Int): Tiles? {
    val cols = tilesAlong(w, 0)
    val tiles = arrayOfNulls<Bitmap>(cols * tilesAlong(h, 0))
    val px = IntArray(TILE * TILE)
    val raw = ByteArray(TILE_BYTES)
    val paint = tilePaint()
    for (k in tiles.indices) {
        val x = k % cols * TILE
        val y = k / cols * TILE
        val left = maxOf(x, x0)
        val top = maxOf(y, y0)
        val right = minOf(x + TILE, x0 + width, w)
        val bottom = minOf(y + TILE, y0 + height, h)
        if (left >= right || top >= bottom) continue
        getPixels(px, 0, right - left, left - x0, top - y0, right - left, bottom - top)
        var any = false
        for (i in 0 until (right - left) * (bottom - top)) if ((px[i] ushr 24) != 0) { any = true; break }
        if (!any) continue
        tiles[k] = blankLike(TILE, TILE).also { t ->
            Canvas(t).drawBitmap(this, (x0 - x).toFloat(), (y0 - y).toFloat(), paint)
            t.clampPad(valid(w, 0, x), valid(h, 0, y), raw)
        }
    }
    return built(id, w, h, tiles)
}

internal fun Bitmap.tiled(id: String) = tiledAt(id, width, height, 0, 0)

/** File px its level-0 tiles cover; none → empty */
fun Tiles.bounds(): Rect {
    val cols = cols(0)
    val r = Rect()
    levels[0].forEachIndexed { k, t -> if (t != null) r.union(k % cols * TILE, k / cols * TILE, minOf(k % cols * TILE + TILE, w), minOf(k / cols * TILE + TILE, h)) }
    return r
}

/** Its px over [px] where it has tiles: [len] file px from [x], [y] along X or Y */
fun Tiles.over(px: IntArray, x: Int, y: Int, alongX: Boolean, len: Int, target: Rgb?) {
    val cols = cols(0)
    var i = 0
    while (i < len) {
        val fx = if (alongX) x + i else x
        val fy = if (alongX) y else y + i
        val run = minOf(len - i, TILE - (if (alongX) fx else fy) % TILE)
        levels[0][fy / TILE * cols + fx / TILE]?.straightLine(px, i, fx % TILE, fy % TILE, alongX, run, target)
        i += run
    }
}

/** Compressed mask tiles, cached: tiles never change. Patch tiles aren't cached: too big */
private val packed = Collections.synchronizedMap(WeakHashMap<Bitmap, ByteArray>())

internal fun List<Tiles>.rasterUsage(all: List<Tiles> = emptyList(), temporary: FileUsage? = null): RasterUsage {
    val ram = RasterUsage()
    val seen = HashSet<Bitmap>()
    fun add(t: Tiles, history: FileUsage? = null) {
        val mask = t.id.endsWith(".$MASK")
        val target = history ?: if (mask) ram.masks else ram.patches
        var bytes = 0L
        for (n in t.levels.indices) {
            val level = t.levels[n]
            if (history != null) bytes += 16L + 4L * level.size
            for (tile in level) if (tile != null && seen.add(tile)) {
                bytes += tile.allocationByteCount
                if (temporary != null && mask && n == 0) temporary.bytes += packed[tile]?.size ?: 0
            }
        }
        target += bytes
    }
    for (t in this) add(t)
    if (temporary != null) {
        val live = toHashSet()
        for (t in all) if (t !in live) add(t, temporary)
    }
    return ram
}

private val Bitmap.packable get() = config == Bitmap.Config.ALPHA_8

private fun Bitmap.pack(): ByteArray {
    val raw = ByteBuffer.allocate(byteCount).also { copyPixelsToBuffer(it) }.array()
    val d = Deflater(Deflater.BEST_SPEED)
    return try {
        d.setInput(raw)
        d.finish()
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(1 shl 14)
        while (!d.finished()) out.write(chunk, 0, d.deflate(chunk))
        out.toByteArray()
    } finally { d.end() }
}

/** Level 0 only: coarser levels are rebuilt on reading */
fun Tiles.write(stream: OutputStream) {
    DataOutputStream(stream).let { out ->
        val tiles = levels[0]
        out.writeInt(tiles.count { it != null })
        tiles.forEachIndexed { k, t ->
            if (t == null) return@forEachIndexed
            val b = if (t.packable) packed.getOrPut(t) { t.pack() } else t.pack()
            out.writeInt(k)
            out.writeInt(b.size)
            out.write(b)
        }
    }
}

fun InputStream.readTiles(id: String, w: Int, h: Int, blank: () -> Bitmap): Tiles? {
    val tiles = arrayOfNulls<Bitmap>(tilesAlong(w, 0) * tilesAlong(h, 0))
    val raw = ByteArray(TILE_BYTES)
    val inf = Inflater()
    try {
        DataInputStream(buffered(IO_BUFFER)).use { inp ->
            repeat(inp.readInt()) {
                val k = inp.readInt()
                val b = ByteArray(inp.readInt()).also { inp.readFully(it) }
                if (k !in tiles.indices) throw IOException("Bad tiles $id")
                val t = blank()
                val size = t.byteCount
                inf.reset()
                inf.setInput(b)
                var n = 0
                while (n < size && !inf.finished()) {
                    val got = inf.inflate(raw, n, size - n)
                    if (got == 0 && inf.needsInput()) throw IOException("Bad tiles $id")
                    n += got
                }
                if (n < size) throw IOException("Bad tiles $id")
                tiles[k] = t.apply { copyPixelsFromBuffer(ByteBuffer.wrap(raw, 0, size)) }.also { if (it.packable) packed[it] = b }
            }
        }
    } finally { inf.end() }
    return built(id, w, h, tiles)
}
