package top.pietrasik.portcullis.feature.panel

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.panel.models.GenMedia
import java.io.OutputStream

/**
 * A download into the phone's Downloads, on a scope nothing cancels: the user asked for the file,
 * and a viewer closing is not a reason to drop it. Several may run at once; what the instance
 * reads back is the newest run's, however many others are still in flight.
 *
 * The entry is made pending and finished only once the bytes have landed, so a refusal or a link
 * that dies halfway leaves no half a picture for the Files app to offer.
 *
 * No permission is asked for it: an app owns what it inserts into [MediaStore.Downloads], and
 * another app's download is not this one's to read.
 */
internal class Download(context: Context) {

    private val resolver = context.contentResolver

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var running = 0

    private val _busy = mutableStateOf(false)

    /** True while the bytes are still coming. */
    val busy: Boolean get() = _busy.value

    /** One run's outcome, kept apart from the others' so a late finisher cannot answer for a run that started after it. */
    private class Outcome {
        val failure = mutableStateOf<PollFailure?>(null)
        val saved = mutableStateOf<String?>(null)
    }

    private var newest = Outcome()

    /** The newest run's refusal — the route's, or the call that never answered. */
    val failure: PollFailure? get() = newest.failure.value

    /** The name the newest run landed under, and null until it has. */
    val saved: String? get() = newest.saved.value

    /**
     * Writes one file into the phone's Downloads as [name], with [fetch] supplying its bytes.
     *
     * [fetch] is handed the stream and is the caller's: it is what turns a route's answer into bytes,
     * and the entry is not finished until it answers without a refusal.
     */
    fun run(name: String, mime: String, fetch: suspend (to: OutputStream) -> Poll<Unit>) {
        val mine = Outcome()
        newest = mine
        running++
        _busy.value = true
        scope.launch {
            val landed = withContext(Dispatchers.IO) { land(name, mime, fetch) }
            running--
            _busy.value = running > 0
            mine.failure.value = landed.failure
            mine.saved.value = landed.name
        }
    }

    /** The attempt's outcome: the refusal, if any, and the name the file landed under. */
    private class Landed(val failure: PollFailure?, val name: String?)

    private suspend fun land(name: String, mime: String, fetch: suspend (to: OutputStream) -> Poll<Unit>): Landed {
        return try {
            val entry = pending(name, mime)
                ?: return Landed(PollFailure.Unreachable(IllegalStateException("the media store made no entry")), null)
            val answer = try {
                requireNotNull(resolver.openOutputStream(entry)).use { fetch(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (cause: Exception) {
                Poll<Unit>(failure = PollFailure.Unreachable(cause))
            }
            // Only bytes that landed finish the entry; a refusal leaves the Files app a file
            // that is not one.
            if (answer.failure == null && finish(entry)) {
                Landed(null, storedName(entry) ?: name)
            } else {
                resolver.delete(entry, null, null)
                Landed(
                    answer.failure
                        ?: PollFailure.Unreachable(IllegalStateException("the store would not publish the file")),
                    null,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Exception) {
            Landed(PollFailure.Unreachable(cause), null)
        }
    }

    /** A Downloads entry holding nothing yet, and null when the media store would not make one. */
    private fun pending(name: String, mime: String): Uri? =
        resolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            },
        )

    /** Un-pends the entry, and false when the store would not take it. */
    private fun finish(uri: Uri): Boolean =
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) > 0

    /** The name the store gave the file, which a name already taken makes differ from the asked one. */
    private fun storedName(uri: Uri): String? =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
}

/** A stored file's own name, which for an artifact is the job's: `/gen/job-000121.png` → `job-000121.png`. */
internal fun GenMedia.fileName(): String = url.substringAfterLast('/')
