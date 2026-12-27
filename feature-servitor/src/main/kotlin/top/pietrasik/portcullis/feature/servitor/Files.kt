package top.pietrasik.portcullis.feature.servitor

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import java.io.OutputStream
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.servitor.models.KeepRow
import top.pietrasik.portcullis.feature.servitor.models.LibRow
import top.pietrasik.portcullis.feature.servitor.models.OutboxFile
import top.pietrasik.portcullis.feature.servitor.models.Renamed
import top.pietrasik.portcullis.feature.servitor.models.SessionFileList
import top.pietrasik.portcullis.feature.servitor.models.UploadRow

/** The session's files, as last read. A delta replaces the body; a fetch replaces it whole. */
internal class SessionFiles {

    private val _state = mutableStateOf(Poll<SessionFileList>())

    val state: State<Poll<SessionFileList>> = _state

    /** Whether [state] last came from a delta, which only ever rewrites the outbox. */
    var delta by mutableStateOf(false)
        private set

    fun refresh(poll: Poll<SessionFileList>) {
        delta = false
        _state.value = poll
    }

    fun delta(listing: SessionFileList) {
        delta = true
        _state.value = Poll(listing)
    }
}

/** The route's address for an outbox row: the listing's bare `path`, prefixed. */
internal val OutboxFile.addressed: String get() = "outbox/$path"

/** The route's address for an upload: the listing's bare `name`, prefixed. */
internal val UploadRow.addressed: String get() = "uploads/$name"

/** Agent-visible paths of every listed file. */
internal val SessionFileList.agentPaths: Set<String>
    get() = outboxPaths + uploads.map { "inbox/${it.name}" }

/** Agent-visible paths of the listed outbox files: the only area a delta rewrites. */
internal val SessionFileList.outboxPaths: Set<String>
    get() = outbox.map { "outbox/${it.path}" }.toSet()

/** A rename's agent-visible paths, old to new: `Renamed.from`/`to` are within the area. */
internal fun Renamed.agentPaths(addressed: String): Pair<String, String> {
    val area = if (addressed.startsWith("uploads/")) "inbox" else "outbox"
    return "$area/$from" to "$area/$to"
}

/** A file's own name, for the Downloads entry: the last path component. */
internal val OutboxFile.fileName: String get() = path.substringAfterLast('/')

internal val UploadRow.fileName: String get() = name.substringAfterLast('/')

internal val KeepRow.fileName: String get() = path.substringAfterLast('/')

internal val LibRow.fileName: String get() = path.substringAfterLast('/')

/** One immediate subfolder of [dir], with every row underneath it. */
internal data class FolderEntry<T>(val name: String, val path: String, val rows: List<T>)

internal fun <T> foldersIn(rows: List<T>, dir: String, pathOf: (T) -> String): List<FolderEntry<T>> {
    val prefix = if (dir.isEmpty()) "" else "$dir/"
    return rows.filter { pathOf(it).startsWith(prefix) }
        .groupBy { pathOf(it).removePrefix(prefix).substringBefore('/') }
        .filter { (name, under) -> name.isNotEmpty() && under.any { pathOf(it).removePrefix(prefix).contains('/') } }
        .map { (name, under) -> FolderEntry(name, prefix + name, under) }
        .sortedBy { it.name }
}

internal fun <T> filesIn(rows: List<T>, dir: String, pathOf: (T) -> String, timeOf: (T) -> BigDecimal): List<T> =
    rows.filter { pathOf(it).substringBeforeLast('/', "") == dir }.sortedByDescending(timeOf)

@Composable
internal fun FolderNav(dir: String, onGo: (String) -> Unit) {
    if (dir.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onGo("") }) { Text(stringResource(R.string.servitor_root)) }
        val segments = dir.split('/')
        segments.forEachIndexed { index, segment ->
            Text("/", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val target = segments.take(index + 1).joinToString("/")
            TextButton(onClick = { onGo(target) }, enabled = target != dir) { Text(segment) }
        }
    }
}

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

    /** The shelves have no session: one download holder for both. */
    fun forShelf(context: Context): FileDownload =
        shelf ?: FileDownload(context.applicationContext).also { shelf = it }

    private var shelf: FileDownload? = null

    /** Drops a released session's download state. A download already running keeps its own
     * scope and lands on its own, but reports to nobody: its screen is gone. The next [forSid]
     * starts fresh. */
    fun forget(sid: String) {
        bySid.remove(sid)?.forget()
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

    private var forgotten = false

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
                if (!forgotten) onDone(landed.failure, landed.name)
            } finally {
                running--
                _busy.value = running > 0
            }
        }
    }

    private class Landed(val failure: PollFailure?, val name: String?)

    /** A released session has no screen left to report to; the file still lands. */
    fun forget() {
        forgotten = true
    }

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
    onKeep: () -> Unit,
    onSaveToLib: () -> Unit,
    onAttach: () -> Unit,
    attached: Boolean,
    downloading: Boolean,
    writing: Boolean = false,
    thumb: ThumbRequest? = null,
    images: ImageLoader,
) {
    var menuAt by remember(id) { mutableStateOf<Offset?>(null) }
    Box {
        Row(
            Modifier.fillMaxWidth().pointerInput(id) {
                detectTapGestures(
                    onTap = { if (it.x < ThumbSize.toPx()) onChoose() else menuAt = it },
                    onLongPress = { menuAt = it },
                )
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Thumb in the checkbox's slot; no rendition falls back to the checkbox.
            if (thumb != null) {
                val painter = rememberAsyncImagePainter(model = thumb, imageLoader = images)
                val state by painter.state.collectAsState()
                val success = state as? AsyncImagePainter.State.Success
                Box(Modifier.size(ThumbSize)) {
                    when {
                        chosen -> FileCheckbox(chosen)
                        success != null && success.result.image !== NoThumb -> Image(
                            painter = painter,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)),
                            contentScale = ContentScale.Crop,
                        )
                        success != null || state is AsyncImagePainter.State.Error -> FileCheckbox(chosen) // NoThumb, or a real failure.
                        else -> Unit // Loading: the slot stays reserved until the thumb lands.
                    }
                }
            } else {
                FileCheckbox(chosen)
            }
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
                        text = { Text(stringResource(R.string.servitor_files_attach)) },
                        enabled = !attached && !downloading && !writing,
                        onClick = { menuAt = null; onAttach() },
                    )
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
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servitor_keep)) },
                        enabled = !downloading && !writing,
                        onClick = { menuAt = null; onKeep() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.servitor_save_to_lib)) },
                        enabled = !downloading && !writing,
                        onClick = { menuAt = null; onSaveToLib() },
                    )
                }
            }
        }
    }
}

@Composable
private fun CheckMark(modifier: Modifier = Modifier) {
    val checkColor = MaterialTheme.colorScheme.onPrimary
    Canvas(modifier) {
        drawPath(
            Path().apply {
                moveTo(size.width * 0.2f, size.height * 0.55f)
                lineTo(size.width * 0.42f, size.height * 0.78f)
                lineTo(size.width * 0.82f, size.height * 0.28f)
            },
            color = checkColor,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** The selection box, sized to the thumb slot so rows line up either way. */
@Composable
private fun FileCheckbox(chosen: Boolean) {
    Box(
        Modifier.size(ThumbSize)
            .clip(RoundedCornerShape(6.dp))
            .background(if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent)
            .border(
                2.dp,
                if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                RoundedCornerShape(6.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (chosen) CheckMark(Modifier.size(24.dp))
    }
}

internal fun fileDetail(size: Int, mime: String?): String =
    listOfNotNull(size.toString(), mime).joinToString(" · ")

internal val ThumbSize = 40.dp

internal const val OctetStream = "application/octet-stream"
internal const val ZipMime = "application/zip"
internal const val ArchiveName = "files.zip"
