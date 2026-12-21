package top.pietrasik.portcullis.feature.servitor

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.servitor.models.OutboxFile
import top.pietrasik.portcullis.feature.servitor.models.SessionFileList
import top.pietrasik.portcullis.feature.servitor.models.UploadRow
import java.io.OutputStream

/** The session's files, as last read. A delta replaces the body; a fetch replaces it whole. */
internal class SessionFiles {

    private val _state = mutableStateOf(Poll<SessionFileList>())

    val state: State<Poll<SessionFileList>> = _state

    fun refresh(poll: Poll<SessionFileList>) {
        _state.value = poll
    }

    fun delta(listing: SessionFileList) {
        _state.value = Poll(listing)
    }
}

/** The route's address for an outbox row: the listing's bare `path`, prefixed. */
internal val OutboxFile.addressed: String get() = "outbox/$path"

/** The route's address for an upload: the listing's bare `name`, prefixed. */
internal val UploadRow.addressed: String get() = "uploads/$name"

/** A file's own name, for the Downloads entry: the last path component. */
internal val OutboxFile.fileName: String get() = path.substringAfterLast('/')

internal val UploadRow.fileName: String get() = name.substringAfterLast('/')

/** Outbox versions the human has seen, per session. */
class SeenOutbox {

    private val seen = mutableStateMapOf<String, Set<String>>()

    /** Whether any outbox row carries a version not yet seen for [sid]. */
    fun hasUnseen(sid: String, outbox: List<OutboxFile>): Boolean =
        outbox.any { keys(it).none { key -> key in (seen[sid] ?: emptySet()) } }

    fun markSeen(sid: String, outbox: List<OutboxFile>) {
        seen[sid] = outbox.flatMap(::keys).toSet()
    }

    /** Drops a released session's seen state. */
    fun forget(sid: String) {
        seen.remove(sid)
    }

    // Every representation of a version, not just one: the sha lands after the size+mtime
    // form, and a row is seen when either form was marked. Keying on one form alone would
    // call the sha's arrival a rewrite. A rewrite changes both forms, so it is unseen again.
    private fun keys(row: OutboxFile): Set<String> =
        buildSet {
            add("${row.path}|ver:${row.propertySize}:${row.mtime}")
            row.sha256?.let { add("${row.path}|sha:$it") }
        }
}

/** The session's file entry: grey when the outbox is empty, blue when it holds files, purple when some are unseen. */
@Composable
internal fun FilesIcon(hasFiles: Boolean, unseen: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            painterResource(R.drawable.ic_file),
            contentDescription = stringResource(R.string.servitor_files),
            tint = when {
                !hasFiles -> MaterialTheme.colorScheme.onSurfaceVariant
                unseen -> MaterialTheme.colorScheme.primary
                else -> FilesBlue
            },
        )
    }
}

internal const val ReleaseReason = "closed from the phone"

private val FilesBlue = Color(0xFF5B9BD5)

/** One [FileDownload] per session, so leaving and returning does not restart a download already running. */
class Downloads {

    private val bySid = mutableMapOf<String, FileDownload>()

    fun forSid(context: Context, sid: String): FileDownload =
        bySid.getOrPut(sid) { FileDownload(context.applicationContext) }

    /** Drops a released session's download state. A download already running keeps its own
     * scope and lands on its own; the next [forSid] starts fresh. */
    fun forget(sid: String) {
        bySid.remove(sid)
    }
}

/**
 * A download into the phone's Downloads, on a scope nothing cancels: the user asked for the file,
 * and leaving the screen is not a reason to drop it. The entry is made pending and finished only
 * once the bytes have landed, so a refusal leaves no half a file for the Files app to offer.
 */
class FileDownload(context: Context) {

    private val resolver = context.contentResolver

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var running = 0

    private val _busy = mutableStateOf(false)

    val busy: Boolean get() = _busy.value

    private class Outcome {
        val failure = mutableStateOf<PollFailure?>(null)
        val saved = mutableStateOf<String?>(null)
    }

    private var newest = Outcome()

    val failure: PollFailure? get() = newest.failure.value

    val saved: String? get() = newest.saved.value

    /**
     * Writes one file into the phone's Downloads as [name], with [fetch] supplying its bytes.
     * [onDone] runs on the main thread once the bytes have landed or been refused, with the
     * failure (or null) and the stored name (or null).
     */
    fun run(
        name: String,
        mime: String,
        fetch: suspend (to: OutputStream) -> Poll<Unit>,
        onDone: (PollFailure?, String?) -> Unit = { _, _ -> },
    ) {
        val mine = Outcome()
        newest = mine
        running++
        _busy.value = true
        scope.launch {
            try {
                val landed = withContext(Dispatchers.IO) { land(name, mime, fetch) }
                mine.failure.value = landed.failure
                mine.saved.value = landed.name
                onDone(landed.failure, landed.name)
            } finally {
                running--
                _busy.value = running > 0
            }
        }
    }

    private class Landed(val failure: PollFailure?, val name: String?)

    // Every exit that did not publish deletes the pending entry, including the store
    // throwing: a pending entry nobody finishes is an orphan the Files app never shows.
    private suspend fun land(name: String, mime: String, fetch: suspend (to: OutputStream) -> Poll<Unit>): Landed {
        var entry: android.net.Uri? = null
        try {
            val created = pending(name, mime)
                ?: return Landed(PollFailure.Unreachable(IllegalStateException("the media store made no entry")), null)
            entry = created
            val answer = try {
                requireNotNull(resolver.openOutputStream(created)).use { fetch(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (cause: Exception) {
                Poll<Unit>(failure = PollFailure.Unreachable(cause))
            }
            if (answer.failure != null) {
                deleteQuietly(created)
                return Landed(answer.failure, null)
            }
            val published = try {
                finish(created)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (cause: Exception) {
                false
            }
            if (!published) {
                deleteQuietly(created)
                return Landed(PollFailure.Unreachable(IllegalStateException("the store would not publish the file")), null)
            }
            // Published: the stored name is only for the message, so a failed query falls
            // back to the requested name rather than reporting a landed download as failed.
            return Landed(null, runCatching { storedName(created) }.getOrNull() ?: name)
        } catch (cancelled: CancellationException) {
            entry?.let(::deleteQuietly)
            throw cancelled
        } catch (cause: Exception) {
            entry?.let(::deleteQuietly)
            return Landed(PollFailure.Unreachable(cause), null)
        }
    }

    private fun deleteQuietly(uri: android.net.Uri) {
        runCatching { resolver.delete(uri, null, null) }
    }

    private fun pending(name: String, mime: String): android.net.Uri? =
        resolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            },
        )

    private fun finish(uri: android.net.Uri): Boolean =
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) > 0

    private fun storedName(uri: android.net.Uri): String? =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
}

@Composable
internal fun FileRow(
    id: String,
    name: String,
    detail: String,
    chosen: Boolean,
    onChoose: () -> Unit,
    onDownload: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    downloading: Boolean,
    writing: Boolean = false,
) {
    var menuAt by remember(id) { mutableStateOf<Offset?>(null) }
    Box {
        Row(
            Modifier.fillMaxWidth().pointerInput(id) { detectTapGestures(onTap = { onChoose() }, onLongPress = { menuAt = it }) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Checkbox(checked = chosen, onCheckedChange = { onChoose() })
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyMedium)
                Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Anchored at the tap, not the row: a zero-size box at the long-press point.
        menuAt?.let { at ->
            Box(Modifier.offset { IntOffset(at.x.toInt(), at.y.toInt()) }) {
                DropdownMenu(expanded = true, onDismissRequest = { menuAt = null }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servitor_files_rename)) },
                        enabled = !downloading && !writing,
                        onClick = { menuAt = null; onRename() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servitor_files_download)) },
                        enabled = !downloading,
                        onClick = { menuAt = null; onDownload() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servitor_files_delete), color = MaterialTheme.colorScheme.error) },
                        enabled = !downloading && !writing,
                        onClick = { menuAt = null; onDelete() },
                    )
                }
            }
        }
    }
}

internal fun fileDetail(size: Int, mime: String?): String =
    listOfNotNull(size.toString(), mime).joinToString(" · ")

internal const val OctetStream = "application/octet-stream"
internal const val ZipMime = "application/zip"
internal const val ArchiveName = "files.zip"
