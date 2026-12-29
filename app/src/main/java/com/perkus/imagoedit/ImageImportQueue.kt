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
import com.perkus.imagoedit.data.imageSize
import com.perkus.imagoedit.data.scaled
import com.perkus.imagoedit.ui.editor.MoveState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ImportSummary(val skipped: Int, val reason: Int?) : RuntimeException()

internal class ImageImportQueue(private val uris: List<Uri>) {
    class Image(val uri: Uri, val number: Int, val original: Size, var size: Size, val name: String?)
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
                val original = resolver.imageSize(uri)
                val fit = fitted(original)
                val name = if (original == fit) null else try {
                    resolver.displayName(uri)
                } catch (_: Exception) { uri.lastPathSegment }
                Image(uri, index + 1, original, fit, name)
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

    fun decodeBudget(manager: ActivityManager, held: Long, target: Size): Long {
        val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        val runtime = Runtime.getRuntime()
        val heap = runtime.totalMemory() - runtime.freeMemory()
        val used = heap + maxOf(held, Debug.getNativeHeapAllocatedSize())
        val ceiling = if (Process.is64Bit()) info.totalMem / 2 else minOf(info.totalMem / 2, 1536L shl 20)
        val reserve = (info.availMem / 10).coerceIn(32L shl 20, 256L shl 20)
        val pixels = 4L * target.width * target.height
        // Resident previews and active layer only. Allow for texture uploads and peak F16 → ARGB conversion.
        val free = minOf(info.availMem - info.threshold, ceiling - used) - reserve - held * 4 / 3
        if (info.lowMemory || free < pixels * 3 || runtime.maxMemory() - heap < (8L shl 20)) {
            Log.w("ImageImportQueue", "Stopped at $position/$count: held=$held available=${info.availMem} budget=$free peak=${pixels * 3} low=${info.lowMemory} heapFree=${runtime.maxMemory() - heap}")
            throw OutOfMemoryError()
        }
        return free
    }
}
