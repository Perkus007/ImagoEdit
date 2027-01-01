package com.perkus.imagoedit.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import kotlinx.coroutines.asCoroutineDispatcher
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc

internal fun childName(name: String) = name.isNotBlank() && name != "." && name != ".." && name.none { it in "/\\\u0000" }

internal object ProjectTree {
    private const val AUTH = "com.android.externalstorage.documents"
    const val FOLDER_NAME = ".imagoedit"
    private const val ROOT = "primary:$FOLDER_NAME"
    private const val STAGING = ".staging"
    private const val FONTS = ".fonts"
    private const val TEMPLATES = "color_correction_templates"
    private const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private const val REQUIRED = RW or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    private lateinit var tree: Uri
    private val columns = arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_MIME_TYPE, Doc.COLUMN_FLAGS, Doc.COLUMN_SIZE, Doc.COLUMN_LAST_MODIFIED)
    private lateinit var resolver: ContentResolver
    private val indexes = HashMap<String, Directory>()
    private val worker = Executors.newSingleThreadExecutor()
    val writer = Executor { task -> worker.execute {
        try { task.run() } finally { indexes.clear() }
    } }
    val io = writer.asCoroutineDispatcher()
    private var connected = false

    fun picker() = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .addFlags(REQUIRED or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        .putExtra(Docs.EXTRA_INITIAL_URI, Docs.buildDocumentUri(AUTH, ROOT))

    private fun matches(uri: Uri) = uri.scheme == "content" && uri.encodedAuthority == AUTH &&
        uri.encodedQuery == null && uri.encodedFragment == null && uri.pathSegments == listOf("tree", ROOT) &&
        uri.encodedPath?.count { it == '/' } == 2 && Docs.getTreeDocumentId(uri) == ROOT

    class WrongFolder : IOException()
    class RootUnavailable(cause: IOException? = null) : IOException(FOLDER_NAME, cause)
    private fun granted() = resolver.persistedUriPermissions.firstOrNull { matches(it.uri) && it.isReadPermission && it.isWritePermission }?.uri

    fun verifyRoot(uri: Uri = granted() ?: throw WrongFolder()) {
        val root = try {
            query(Docs.buildDocumentUriUsingTree(uri, ROOT)).singleOrNull()
        } catch (e: IOException) {
            throw RootUnavailable(e)
        } ?: throw RootUnavailable()
        if (root.id != ROOT || root.name != FOLDER_NAME || !root.directory || root.flags and Doc.FLAG_DIR_SUPPORTS_CREATE == 0) throw WrongFolder()
    }

    fun connect(app: Context, result: Intent?): Boolean {
        resolver = app.applicationContext.contentResolver
        connected = false
        val uri = result?.data
        if (result != null && (uri == null || !matches(uri) || result.flags and REQUIRED != REQUIRED)) throw WrongFolder()
        val mount = app.getSystemService(StorageManager::class.java).primaryStorageVolume.directory ?: throw IOException("Storage unavailable")
        if (mount.path != "/storage/emulated/0") throw WrongFolder()
        val existing = granted()
        tree = existing ?: uri ?: return false
        verifyRoot(uri ?: tree)
        if (uri != null && existing == null) {
            resolver.takePersistableUriPermission(uri, RW)
            try {
                tree = granted() ?: throw WrongFolder()
                verifyRoot(tree)
            } catch (e: Exception) {
                if (e is WrongFolder || e is SecurityException) resolver.releasePersistableUriPermission(uri, RW)
                throw e
            }
        }
        connected = true
        return true
    }

    private fun query(uri: Uri): List<Entry> = resolver.query(uri, columns, null, null, null)?.use { c ->
        val rows = buildList {
            while (c.moveToNext()) add(Entry(c.getString(0), c.getString(1), c.getString(2), c.getInt(3),
                if (c.isNull(4)) null else c.getLong(4), if (c.isNull(5)) 0L else c.getLong(5)))
        }
        if (c.extras.getBoolean(Docs.EXTRA_LOADING) || c.extras.getString(Docs.EXTRA_ERROR) != null) throw IOException("Incomplete directory")
        rows
    } ?: throw IOException("Cannot query $uri")

    class Entry(val id: String, val name: String, val mime: String, val flags: Int, val size: Long?, val modified: Long) {
        val directory get() = mime == Doc.MIME_TYPE_DIR
        val uri: Uri get() = Docs.buildDocumentUriUsingTree(tree, id)
        fun children(): Directory {
            check(directory)
            return indexes.getOrPut(id) { Directory(id) }
        }
        fun input() = resolver.openInputStream(uri) ?: throw IOException(name)
        fun text() = input().bufferedReader().use { it.readText() }
        fun source() = ImageDecoder.createSource(resolver, uri)
        fun descriptor() = resolver.openFileDescriptor(uri, "r") ?: throw IOException(name)
        fun totalBytes(visit: ((Entry, Long) -> Unit)? = null): Long {
            if (directory) return children().totalBytes(visit)
            val bytes = size?.takeIf { it >= 0 } ?: descriptor().use { fd ->
                fd.statSize.takeIf { it >= 0 } ?: throw IOException(name)
            }
            visit?.invoke(this, bytes)
            return bytes
        }
    }

    val root get() = indexes.getOrPut(ROOT) { check(connected); Directory(ROOT) }
    val staging get() = checkNotNull(root[STAGING]).children()
    val templates get() = checkNotNull(root[TEMPLATES]).children()
    val fonts get() = checkNotNull(root[FONTS]).children()

    fun initialize() {
        val dir = root
        if (dir[".nomedia"] == null) dir.create(".nomedia", "application/octet-stream")
        for (name in listOf(STAGING, FONTS, TEMPLATES)) {
            val entry = dir[name] ?: dir.create(name, Doc.MIME_TYPE_DIR)
            if (!entry.directory) throw IOException("Expected folder: $name")
        }
    }

    private val transaction = Regex("""^\.ie-([0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12})\.(tmp|bak)\.(.+)$""")

    class Directory(private val id: String) {
        private val entries = LinkedHashMap<String, Entry>()
        private val names = HashSet<String>()
        val all get() = entries.values.toList()

        fun totalBytes(visit: ((Entry, Long) -> Unit)? = null): Long = entries.values.sumOf { it.totalBytes(visit) }

        init {
            val ids = HashSet<String>()
            for (entry in query(Docs.buildChildDocumentsUriUsingTree(tree, id))) {
                if (!childName(entry.name) || !ids.add(entry.id) || !names.add(entry.name.lowercase()))
                    throw IOException("Invalid or duplicate entry: $id / ${entry.name}")
                entries[entry.name] = entry
            }
        }

        operator fun get(name: String): Entry? {
            require(childName(name))
            return entries[name]
        }

        fun file(name: String) = get(name)?.also { if (it.directory) throw IOException("Expected file: $name") }
        fun folder(name: String) = (get(name) ?: create(name, Doc.MIME_TYPE_DIR)).children()

        private fun inspect(uri: Uri, directory: Boolean): Entry {
            val entry = query(uri).singleOrNull() ?: throw IOException(uri.toString())
            if (entry.id != Docs.getDocumentId(uri) || entry.directory != directory || !childName(entry.name))
                throw IOException("Unexpected document: ${entry.id} (${entry.mime})")
            return entry
        }

        fun create(name: String, mime: String): Entry {
            check(childName(name) && name.lowercase() !in names) { "Cannot create $name in $id" }
            val uri = Docs.createDocument(resolver, Docs.buildDocumentUriUsingTree(tree, id), mime, name) ?: throw IOException(name)
            val entry = inspect(uri, mime == Doc.MIME_TYPE_DIR)
            check(names.add(entry.name.lowercase())) { "Duplicate document: ${entry.name}" }
            entries[entry.name] = entry
            return if (entry.name == name) entry else rename(entry, name)
        }

        private fun rename(entry: Entry, name: String): Entry {
            check(childName(name) && name.lowercase() !in names) { "Cannot rename ${entry.name} to $name" }
            val uri = Docs.renameDocument(resolver, entry.uri, name) ?: throw IOException(name)
            entries.remove(entry.name)
            names.remove(entry.name.lowercase())
            val moved = inspect(uri, entry.directory)
            check(moved.name == name && names.add(name.lowercase())) { "Expected $name, received ${moved.name}" }
            entries[name] = moved
            return moved
        }

        fun delete(entry: Entry) {
            check(get(entry.name) === entry)
            if (!Docs.deleteDocument(resolver, entry.uri)) throw IOException(entry.name)
            entries.remove(entry.name)
            names.remove(entry.name.lowercase())
            indexes.remove(entry.id)
        }

        private fun temporary(name: String, write: (OutputStream) -> Unit): Entry {
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase()) ?: "application/octet-stream"
            val tmp = create(".ie-${UUID.randomUUID()}.tmp.$name", mime)
            try {
                val stream = resolver.openOutputStream(tmp.uri, "w") ?: throw IOException(name)
                var count = 0L
                stream.use { raw ->
                    val counted = object : OutputStream() {
                        var failure: IOException? = null

                        override fun write(b: Int) { raw.write(b); count++ }
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            // Bitmap.compress may replace the stream error with a false result.
                            try { raw.write(b, off, len) } catch (e: IOException) {
                                failure = e
                                throw e
                            }
                            count += len
                        }
                    }
                    try {
                        counted.buffered(IO_BUFFER).use(write)
                    } catch (e: Throwable) {
                        throw (counted.failure ?: e)
                    }
                    counted.failure?.let { throw it }
                }
                val done = inspect(tmp.uri, false)
                check(count > 0 && done.name == tmp.name && done.size == count)
                entries[tmp.name] = done
                return done
            } catch (e: Throwable) {
                runCatching { delete(tmp) }
                throw e
            }
        }

        fun publish(name: String, write: (OutputStream) -> Unit) {
            check(childName(name) && name.lowercase() !in names)
            var entry = temporary(name, write)
            try {
                val size = entry.size
                entry = rename(entry, name)
                check(entry.size == size)
            } catch (e: Throwable) {
                runCatching { delete(entry) }
                throw e
            }
        }

        fun replace(name: String, text: String, expected: ((String) -> Boolean)? = null, valid: (String) -> Boolean) {
            val old = file(name)
            if (old == null && expected != null) throw IOException(name)
            if (old != null && !(expected ?: valid)(old.text())) throw IOException("Changed or invalid: $name")
            check(valid(text)) { "Invalid document: $name" }
            val tmp = temporary(name) { it.write(text.toByteArray()) }
            check(tmp.text() == text)
            val backup = old?.let { rename(it, tmp.name.replaceFirst(".tmp.", ".bak.")) }
            check(rename(tmp, name).text() == text)
            backup?.let(::delete)
        }

        fun repair(accept: (String) -> Boolean, valid: (String, String) -> Boolean) {
            val parts = all.mapNotNull { e ->
                val match = transaction.matchEntire(e.name) ?: return@mapNotNull null
                val target = match.groupValues[3]
                if (e.directory || !accept(target)) null else target to e
            }
            for ([name, group] in parts.groupBy({ it.first }, { it.second })) {
                val backups = group.filter { transaction.matchEntire(it.name)!!.groupValues[2] == "bak" }
                val current = file(name)
                if (current != null && valid(name, current.text())) {
                    group.forEach(::delete)
                } else if (backups.size == 1 && valid(name, backups.single().text())) {
                    val bad = current?.let { rename(it, ".ie-${UUID.randomUUID()}.tmp.$name") }
                    rename(backups.single(), name)
                    check(valid(name, file(name)!!.text()))
                    bad?.let(::delete)
                    (group - backups.single()).forEach(::delete)
                } else if (current == null && backups.isEmpty()) {
                    val complete = group.filter { valid(name, it.text()) }
                    if (complete.size == 1) {
                        check(valid(name, rename(complete.single(), name).text()))
                        (group - complete.single()).forEach(::delete)
                    } else if (group.all { runCatching { org.json.JSONObject(it.text()) }.exceptionOrNull() is org.json.JSONException }) {
                        group.forEach(::delete)
                    } else throw IOException(name)
                } else throw IOException(name)
            }
        }

        fun copy(source: Entry, name: String) = publish(name) { out ->
            source.input().use { check(it.copyTo(out, IO_BUFFER) == source.size) }
        }

        fun clearPartials(accept: (String) -> Boolean = ProjectTree::managed) {
            all.filter { !it.directory && transaction.matchEntire(it.name)?.groupValues?.let { g -> g[2] == "tmp" && accept(g[3]) } == true }.forEach(::delete)
        }
    }

    private val asset = Regex("""[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\.[a-zA-Z0-9_-]+""")
    fun managed(name: String) = asset.matches(name)
}
