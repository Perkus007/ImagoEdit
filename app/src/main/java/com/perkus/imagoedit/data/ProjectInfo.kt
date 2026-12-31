package com.perkus.imagoedit.data

import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import java.util.Collections
import java.util.IdentityHashMap

internal class ProjectFiles(val total: Long, val metadata: Long, val images: Long, val count: Int, val patches: Long, val masks: Long)

internal class ProjectInfo(val staging: ProjectFiles, val saved: ProjectFiles?, val originals: Long, val temporary: Long) {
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
                bytes += 136L + stringBytes(l.file) + stringBytes(l.mask) + stringBytes(l.patch) // layer, transform and box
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
