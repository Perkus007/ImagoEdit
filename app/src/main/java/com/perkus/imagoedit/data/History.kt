package com.perkus.imagoedit.data

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateListOf

private const val MAX_LIGHT_CHECKPOINTS = 200
private const val MAX_HEAVY_CHECKPOINTS = 100
private const val PREFERRED_DEPTH = 20
private const val MAX_DISK_BYTES = 1_000_000_000L

/** Main thread. Reference counts include the live state, so travel only changes what's deducted. */
class History(private val tiles: Map<String, Tiles>, private val stagedSizes: Map<String, Long>) {
    private class Checkpoint(val state: Project, val heavy: Boolean)

    private val past = mutableStateListOf<Checkpoint>()
    private val future = mutableStateListOf<Checkpoint>()
    private val files = HashMap<String, Int>()
    private val pixels = HashMap<Bitmap, Int>()
    private val livePixels = HashSet<Bitmap>()
    private var live: Project? = null
    private var totalBytes = 0L
    private var liveBytes = 0L
    private var liveFiles = emptySet<String>()

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    val snapshots: List<Project> get() = (past + future).map { it.state }
    val ramBytes get() = totalBytes - liveBytes
    val retainedFiles: Set<String> get() = files.keys

    private fun <T> HashMap<T, Int>.adjust(key: T, delta: Int): Boolean {
        val old = this[key] ?: 0
        val count = old + delta
        if (count == 0) remove(key) else put(key, count)
        return old == 0 || count == 0
    }

    private fun track(state: Project, delta: Int, names: Collection<String> = state.layers.files()) {
        fun count(bitmap: Bitmap) {
            if (pixels.adjust(bitmap, delta)) totalBytes += delta.toLong() * bitmap.allocationByteCount
        }
        for (name in names) {
            if (files.adjust(name, delta)) tiles[name]?.mutableTiles?.forEach(::count)
        }
        state.selection?.feather?.alpha?.let(::count)
    }

    private fun current(state: Project, add: Boolean) {
        val names = state.layers.files().toHashSet()
        if (add) track(state, 1, names)
        val alpha = state.selection?.feather?.alpha
        if (names != liveFiles || alpha !== live?.selection?.feather?.alpha) {
            livePixels.clear()
            for (name in names) tiles[name]?.mutableTiles?.toCollection(livePixels)
            alpha?.let(livePixels::add)
            liveBytes = livePixels.sumOf { it.allocationByteCount.toLong() }
        }
        liveFiles = names
        live = state
    }

    fun record(after: Project): List<Project> {
        val before = live
        current(after, add = true)
        if (before == null) return emptyList()
        val dropped = future.mapTo(ArrayList()) { it.state }
        future.clear()
        val images = before.layers.mapNotNullTo(HashSet()) { it.file }
        past.add(Checkpoint(before, after.layers.any { it.file != null && it.file !in images }))
        val heavy = past.count { it.heavy }
        if (heavy > MAX_HEAVY_CHECKPOINTS) {
            repeat(past.indexOfFirst { it.heavy } + 1) { dropped.add(past.removeAt(0).state) }
        } else if (past.size - heavy > MAX_LIGHT_CHECKPOINTS) {
            dropped.add(past.removeAt(past.indexOfFirst { !it.heavy }).state)
        }
        dropped.forEach { track(it, -1) }
        return dropped
    }

    fun peek(back: Boolean) = (if (back) past else future).lastOrNull()?.state

    fun step(back: Boolean) {
        val from = if (back) past else future
        val to = if (back) future else past
        val c = from.removeAt(from.lastIndex)
        to.add(Checkpoint(checkNotNull(live), c.heavy))
        current(c.state, add = false)
    }

    fun trim(maxRam: Long, preferredRam: Long = maxRam): List<Project> {
        var disk = files.keys.sumOf { if (it in liveFiles) 0L else stagedSizes[it] ?: 0L }
        val dropped = ArrayList<Project>()
        var undo = 0
        var redo = 0
        while (true) {
            val overRam = ramBytes > (if (past.size + future.size <= PREFERRED_DEPTH) preferredRam else maxRam)
            val overDisk = disk > MAX_DISK_BYTES
            if (!overRam && !overDisk) break
            val back = past.size - undo >= future.size - redo
            val branch = if (back) past else future
            val index = if (back) undo else redo
            val state = branch.getOrNull(index)?.state ?: break
            val names = state.layers.files()
            val alpha = state.selection?.feather?.alpha
            val holdsEdge = overRam && alpha != null && alpha !in livePixels
            val holdsFile = names.any { name ->
                name !in liveFiles && ((overDisk && stagedSizes[name] != null) ||
                    (overRam && tiles[name]?.mutableTiles?.any { it !in livePixels } == true))
            }
            if (!holdsEdge && !holdsFile) {
                if (back) undo++ else redo++
                continue
            }
            branch.removeAt(index)
            track(state, -1, names)
            for (name in names) if (name !in files) disk -= stagedSizes[name] ?: 0L
            dropped.add(state)
        }
        return dropped
    }

    fun clear() {
        past.clear()
        future.clear()
        files.clear()
        pixels.clear()
        livePixels.clear()
        liveFiles = emptySet()
        live = null
        totalBytes = 0L
        liveBytes = 0L
    }
}
