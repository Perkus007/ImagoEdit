package com.perkus.imagoedit.data

import android.content.ContentResolver
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.milliseconds

private const val LOADING_TIMEOUT_MS = 30_000L
private const val RETRY_MS = 2_000L
private val columns = arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_MIME_TYPE)
private val psdTypes = setOf(ExportFormat.PSD.mime, "image/x-photoshop", "image/photoshop", "image/x-adobe-photoshop",
    "image/adobe-photoshop", "image/psd", "image/x-psd", "image/vnd.adobe.psd")
private class FolderImage(val name: String, val id: String)

internal fun isImage(name: String, mime: String?): Boolean {
    if (mime == Doc.MIME_TYPE_DIR || name.endsWith(".psd", ignoreCase = true)) return false
    val type = mime.orEmpty().substringBefore(';').trim().lowercase()
    val resolved = if (type.isEmpty() || type == "application/octet-stream") {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: return false
    } else type
    return resolved.startsWith("image/") && resolved !in psdTypes
}

private fun compareNames(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val x = a[i]
        val y = b[j]
        if (x.isDigit() && y.isDigit()) {
            while (i < a.length && a[i].digitToIntOrNull() == 0) i++
            while (j < b.length && b[j].digitToIntOrNull() == 0) j++
            var diff = 0
            while (i < a.length && a[i].isDigit()) {
                if (j == b.length || !b[j].isDigit()) return 1
                if (diff == 0) diff = a[i].digitToInt() - b[j].digitToInt()
                i++
                j++
            }
            if (j < b.length && b[j].isDigit()) return -1
            if (diff != 0) return diff
        } else {
            val left = if (x.isDigit()) '0' else x.uppercaseChar().lowercaseChar()
            val right = if (y.isDigit()) '0' else y.uppercaseChar().lowercaseChar()
            if (left != right) return left.compareTo(right)
            i++
            j++
        }
    }
    return when {
        i < a.length -> 1
        j < b.length -> -1
        else -> a.compareTo(b)
    }
}

private suspend fun ContentResolver.queryChildren(uri: Uri): Cursor = suspendCancellableCoroutine { continuation ->
    val signal = CancellationSignal()
    continuation.invokeOnCancellation { signal.cancel() }
    try {
        val cursor = query(uri, columns, null, null, null, signal) ?: throw IOException("Cannot list folder")
        continuation.resume(cursor) { _, value, _ -> value.close() }
    } catch (e: Exception) {
        continuation.resumeWithException(e)
    }
}

internal suspend fun ContentResolver.folderImages(tree: Uri, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
    val children = Docs.buildChildDocumentsUriUsingTree(tree, Docs.getTreeDocumentId(tree))
    val files = ArrayList<FolderImage>()
    var deadline = 0L
    var reported = 0
    do {
        ensureActive()
        val loading = queryChildren(children).use { cursor ->
            val extras = cursor.extras
            if (extras.getString(Docs.EXTRA_ERROR) != null) throw IOException("Cannot read folder")
            val partial = extras.getBoolean(Docs.EXTRA_LOADING)
            val update = if (partial) CompletableDeferred<Unit>() else null
            if (update != null) {
                if (deadline == 0L) deadline = SystemClock.elapsedRealtime() + LOADING_TIMEOUT_MS
                cursor.registerContentObserver(object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) { update.complete(Unit) }
                })
            }
            val id = cursor.getColumnIndexOrThrow(Doc.COLUMN_DOCUMENT_ID)
            val name = cursor.getColumnIndexOrThrow(Doc.COLUMN_DISPLAY_NAME)
            val mime = cursor.getColumnIndex(Doc.COLUMN_MIME_TYPE)
            var found = 0
            var nextReport = 0L
            repeat(cursor.count) {
                ensureActive()
                if (!cursor.moveToNext()) throw IOException("Incomplete folder")
                val title = cursor.getString(name).orEmpty()
                if (isImage(title, if (mime < 0) null else cursor.getString(mime))) {
                    if (!partial) files += FolderImage(title, cursor.getString(id))
                    found++
                    if (found > reported && SystemClock.uptimeMillis() >= nextReport) {
                        progress(found)
                        nextReport = SystemClock.uptimeMillis() + 64L
                    }
                }
            }
            progress(found)
            reported = found
            if (update != null) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) throw IOException("Folder still loading")
                // A provider may finish before its cursor observer is registered.
                withTimeoutOrNull(minOf(remaining, RETRY_MS).milliseconds) { update.await() }
            }
            partial
        }
    } while (loading)
    files.sortWith { a, b ->
        ensureActive()
        val order = compareNames(a.name, b.name)
        if (order != 0) order else a.id.compareTo(b.id)
    }
    files.map {
        ensureActive()
        Docs.buildDocumentUriUsingTree(tree, it.id)
    }
}
