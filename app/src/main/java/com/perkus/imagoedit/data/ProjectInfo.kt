package com.perkus.imagoedit.data

import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import java.util.Collections
import java.util.IdentityHashMap

internal class FileUsage(var bytes: Long = 0L, var count: Int = 0) {
    operator fun plusAssign(size: Long) {
        bytes += size
        count++
    }
}

internal class ProjectFiles(val total: Long, val metadata: FileUsage, val images: FileUsage, val patches: FileUsage, val masks: FileUsage)

internal class RasterUsage {
    val originals = FileUsage()
    val patches = FileUsage()
    val masks = FileUsage()
    val bytes get() = originals.bytes + patches.bytes + masks.bytes
}

internal class ProjectInfo(val staging: ProjectFiles, val saved: ProjectFiles?, val ram: RasterUsage, val temporary: FileUsage) {
    val disk get() = staging.total + (saved?.total ?: 0L)
}

// Estimates for ART objects and native regions. Snapshots share lists, layers, selections and feather bitmaps by identity.
internal fun stateBytes(history: List<Project>, current: Project, pending: Project?, recorded: Project?): Long {
    val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    val rect = Rect()
    fun regionBytes(region: Region): Long {
        if (!seen.add(region)) return 0L
        val iterator = RegionIterator(region)
        var bytes = 40L
        while (iterator.next(rect)) bytes += 16L
        return bytes
    }
    fun stringBytes(s: String?) = if (s != null && seen.add(s)) 16L + s.length * 2L else 0L

    var bytes = history.size * 28L // checkpoint and list slot
    for (p in history + listOfNotNull(current, pending, recorded)) {
        if (!seen.add(p)) continue
        bytes += 48L + stringBytes(p.name)
        if (seen.add(p.layers)) {
            bytes += 40L + 4L * p.layers.size
            for (l in p.layers) if (seen.add(l)) {
                bytes += 136L + stringBytes(l.file) + stringBytes(l.mask) + stringBytes(l.patch)
            }
        }
        val selection = p.selection ?: continue
        if (!seen.add(selection)) continue
        bytes += 24L + regionBytes(selection.region)
        val edge = selection.feather ?: continue
        if (seen.add(edge)) bytes += 32L + regionBytes(edge.core) + regionBytes(edge.reach)
        if (seen.add(edge.alpha)) bytes += edge.alpha.allocationByteCount
    }
    return bytes
}
