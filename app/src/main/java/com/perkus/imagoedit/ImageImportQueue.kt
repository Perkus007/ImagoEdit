package com.perkus.imagoedit

import android.app.ActivityManager
import android.content.ContentResolver
import android.net.Uri
import android.os.Debug
import android.os.Process
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.perkus.imagoedit.data.BadImageSize
import com.perkus.imagoedit.data.ImportSpaceExceeded
import com.perkus.imagoedit.data.displayName
import com.perkus.imagoedit.data.fitScale
import com.perkus.imagoedit.data.fitted
import com.perkus.imagoedit.data.imageHeader
import com.perkus.imagoedit.data.scaled
import com.perkus.imagoedit.ui.editor.MoveState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ImportSummary(val skipped: Int, val reason: Int?) : RuntimeException()

internal class ImageImportQueue(private val uris: List<Uri>) {
    class Image(val uri: Uri, val number: Int, val original: Size, var size: Size, val name: String?, val standard8Bit: Boolean)
    class Question(val size: Size, val fit: Size, val image: Image? = null) {
        val answer = CompletableDeferred<Size?>()
        var resizing by mutableStateOf(false)
    }

    var checking by mutableStateOf(true)
        private set
    var position by mutableIntStateOf(1)
    var count by mutableIntStateOf(uris.size)
        private set
    var question by mutableStateOf<Question?>(null)
        private set
    var stopped by mutableStateOf(false)
        private set
    var move: MoveState? = null
    private var skipped = 0
    private var reason: Int? = null
    val summary get() = if (skipped == 0 && reason == null) null else ImportSummary(skipped, reason)

    fun finish() {
        stopped = true
        question?.answer?.complete(null)
    }

    fun resourceFailure(error: Throwable): Boolean {
        for (cause in generateSequence(error) { it.cause }) {
            val errno = (cause as? ErrnoException)?.errno
            val message = cause.message.orEmpty()
            reason = when {
                cause is OutOfMemoryError || errno == OsConstants.ENOMEM || "ENOMEM" in message ||
                    message.startsWith("Cannot allocate ") -> R.string.import_no_memory
                cause is ImportSpaceExceeded || errno == OsConstants.ENOSPC || "ENOSPC" in message || "EDQUOT" in message ||
                    message.contains("No space left", ignoreCase = true) -> R.string.import_no_space
                else -> continue
            }
            finish()
            return true
        }
        return false
    }

    fun failed(error: Throwable) {
        if (error is CancellationException) throw error
        if (!resourceFailure(error)) skipped++
    }

    suspend fun <T> read(dispatcher: CoroutineDispatcher, work: () -> T): T? = try {
        withContext(dispatcher) { if (stopped) null else work() }
    } catch (e: Throwable) {
        failed(e)
        null
    }

    private suspend fun ask(q: Question): Size? {
        question = q
        return try { q.answer.await() } finally { question = null }
    }

    suspend fun prepare(resolver: ContentResolver, newProject: Boolean): List<Image> {
        val images = ArrayList<Image>()
        for (index in uris.indices) {
            if (stopped) return emptyList()
            position = index + 1
            val uri = uris[index]
            images += read(Dispatchers.IO) {
                val header = resolver.imageHeader(uri)
                val original = header.size
                val fit = fitted(original)
                val name = if (original == fit) null else try {
                    resolver.displayName(uri)
                } catch (_: Exception) { uri.lastPathSegment }
                Image(uri, index + 1, original, fit, name, header.standard8Bit)
            } ?: continue
        }
        val accepted = ArrayList<Image>()
        for (image in images) {
            if (stopped) return emptyList()
            if (image.original != image.size) {
                image.size = ask(Question(image.original, image.size, image)) ?: continue
            }
            accepted += image
        }
        if (stopped || accepted.isEmpty()) return emptyList()
        if (newProject) {
            val canvas = Size(accepted.maxOf { it.size.width }, accepted.maxOf { it.size.height })
            var proposed = canvas
            var scale = 1.0
            while (true) {
                val k = proposed.fitScale()
                if (k == 1.0) break
                scale *= k
                proposed = canvas.scaled(scale)
            }
            if (scale < 1.0) {
                if (ask(Question(canvas, proposed)) == null) return emptyList()
                accepted.removeAll { image ->
                    try {
                        image.size = image.size.scaled(scale)
                        false
                    } catch (_: BadImageSize) {
                        skipped++
                        true
                    }
                }
            }
        }
        checking = false
        count = accepted.size
        return accepted
    }

    fun decodeBudget(manager: ActivityManager, held: Long, ready: Long, image: Image): Long {
        val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        val runtime = Runtime.getRuntime()
        val heap = runtime.totalMemory() - runtime.freeMemory()
        val used = heap + maxOf(held, Debug.getNativeHeapAllocatedSize())
        val ceiling = if (Process.is64Bit()) info.totalMem * 7 / 10 else 1536L shl 20
        val reserve = (info.availMem / 10).coerceIn(32L shl 20, 256L shl 20)
        // 1×, ½× and ¼× textures. Only missing uploads reduce system headroom.
        fun textures(bytes: Long) = bytes + bytes / 4 + bytes / 16
        val system = info.availMem - info.threshold - textures(held - ready)
        val free = minOf(system, ceiling - used - textures(held)) - reserve
        val pixels = 4L * image.size.width * image.size.height
        // Resampling checks its own scratch space. Conversion and texture upload run separately.
        val peak = if (image.standard8Bit || image.size != image.original) pixels + textures(pixels) else pixels * 3
        if (info.lowMemory || free < peak || runtime.maxMemory() - heap < (8L shl 20)) {
            Log.w("ImageImportQueue", "Stopped at $position/$count: held=$held ready=$ready available=${info.availMem} budget=$free peak=$peak low=${info.lowMemory} heapFree=${runtime.maxMemory() - heap}")
            throw OutOfMemoryError()
        }
        return free
    }
}
