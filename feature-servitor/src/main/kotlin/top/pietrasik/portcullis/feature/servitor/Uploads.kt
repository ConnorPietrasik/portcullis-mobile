package top.pietrasik.portcullis.feature.servitor

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.images.shrink
import top.pietrasik.portcullis.core.network.Metering
import top.pietrasik.portcullis.core.network.NetworkMetering
import top.pietrasik.portcullis.core.network.PollFailure
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale

/** One picked file's bytes, as picked or shrunk. */
data class ReadyUpload(val name: String, val source: UploadSource, val size: Long?)

sealed interface UploadState {
    data object Queued : UploadState
    data class Running(val sent: Long) : UploadState
    data class Failed(val failure: PollFailure?) : UploadState
    data object Cancelled : UploadState
}

data class UploadItem(val id: Long, val name: String, val size: Long?, val state: UploadState)

/** One [UploadManager] per session, so leaving and returning does not restart an upload. */
class Uploads {
    private val bySid = mutableMapOf<String, UploadManager>()
    private val attachmentsBySid = mutableMapOf<String, Attachments>()

    fun forSid(sid: String): UploadManager =
        bySid.getOrPut(sid) { UploadManager() }

    fun attachments(sid: String): Attachments =
        attachmentsBySid.getOrPut(sid) { Attachments() }

    /** Drops a released session's upload state; an upload already running lands on its own. */
    fun forget(sid: String) {
        bySid.remove(sid)?.forget()
        attachmentsBySid.remove(sid)
    }
}

/** Attachments pending on the next send, per session, by agent-visible path (`inbox/…` or `outbox/…`). */
class Attachments {
    private val _items = mutableStateOf<List<String>>(emptyList())
    val items: State<List<String>> = _items

    fun add(path: String) {
        if (path !in _items.value) _items.value += path
    }

    fun remove(path: String) {
        _items.value = _items.value.filter { it != path }
    }

    fun removeAll(paths: Collection<String>) {
        _items.value = _items.value.filter { it !in paths }
    }

    fun rename(from: String, to: String) {
        if (from == to || from !in _items.value) return
        _items.value = _items.value.map { if (it == from) to else it }.distinct()
    }

    fun retain(only: Set<String>) {
        _items.value = _items.value.filter { it in only }
    }

    /** Prunes dead outbox attachments only: a delta never rewrites the inbox. */
    fun retainOutbox(only: Set<String>) {
        _items.value = _items.value.filter { it.startsWith("inbox/") || it in only }
    }
}

class UploadManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _items = mutableStateOf<List<UploadItem>>(emptyList())
    val items: State<List<UploadItem>> = _items

    private val queue = ArrayDeque<Pending>()
    private val retryable = mutableMapOf<Long, Pending>()
    private var draining = false
    private var activeJob: Job? = null
    private var activeId: Long? = null
    private var cancelling = false
    private var forgotten = false
    private var nextId = 0L

    private class Pending(
        val item: UploadItem,
        val upload: ReadyUpload,
        val onDone: (String?) -> Unit,
        val onFailure: (PollFailure) -> Unit,
    )

    fun enqueue(
        api: ServitorApi,
        sid: String,
        uploads: List<ReadyUpload>,
        onDone: (String?) -> Unit = {},
        onFailure: (PollFailure) -> Unit = {},
    ) {
        uploads.forEach { upload ->
            val item = UploadItem(++nextId, upload.name, upload.size, UploadState.Queued)
            _items.value = _items.value + item
            val pending = Pending(item, upload, onDone, onFailure)
            retryable[item.id] = pending
            queue += pending
        }
        drain(api, sid)
    }

    private fun drain(api: ServitorApi, sid: String) {
        if (draining) return
        draining = true
        scope.launch {
            while (queue.isNotEmpty()) {
                val pending = queue.removeFirst()
                cancelling = false
                val job = scope.launch { runOne(api, sid, pending) }
                activeJob = job
                activeId = pending.item.id
                job.join()
                activeJob = null
                activeId = null
                cancelling = false
            }
            draining = false
        }
    }

    private suspend fun runOne(api: ServitorApi, sid: String, pending: Pending) {
        setState(pending.item.id, UploadState.Running(0))
        var openedId: String? = null
        val answer = try {
            api.uploadFile(
                sid,
                pending.upload.name,
                pending.upload.source,
                onOpened = { openedId = it },
                onProgress = { sent, _ -> setState(pending.item.id, UploadState.Running(sent)) },
            )
        } catch (cancelled: CancellationException) {
            if (cancelling) openedId?.let { dropStaged(api, sid, it) }
            setState(pending.item.id, UploadState.Cancelled)
            releaseForgotten(pending)
            return
        } catch (cause: Exception) {
            setState(pending.item.id, UploadState.Failed(PollFailure.Unreachable(cause)))
            releaseForgotten(pending)
            if (!forgotten) pending.onFailure(PollFailure.Unreachable(cause))
            return
        }
        // A cancel that landed after delivery does not undo it.
        if (cancelling && answer.failure != null) {
            openedId?.let { dropStaged(api, sid, it) }
            setState(pending.item.id, UploadState.Cancelled)
            releaseForgotten(pending)
            return
        }
        val failure = answer.failure
        if (failure == null) {
            // A null body means complete delivered but its body was lost, so the landed name is unknown.
            retryable.remove(pending.item.id)
            pending.upload.source.release()
            _items.value = _items.value.filter { it.id != pending.item.id }
            if (!forgotten) pending.onDone(answer.body?.name)
        } else {
            setState(pending.item.id, UploadState.Failed(failure))
            releaseForgotten(pending)
            if (!forgotten) pending.onFailure(failure)
        }
    }

    /** A forgotten manager keeps no retryable entries: release the source instead. */
    private fun releaseForgotten(pending: Pending) {
        if (forgotten) {
            retryable.remove(pending.item.id)
            pending.upload.source.release()
        }
    }

    /** The DELETE runs inside the cancelled job, so it still lands after the upload unwound. */
    private suspend fun dropStaged(api: ServitorApi, sid: String, uploadId: String) =
        withContext(NonCancellable) { api.cancelStaged(sid, uploadId) }

    fun cancel(id: Long) {
        val queued = queue.firstOrNull { it.item.id == id }
        if (queued != null) {
            queue.remove(queued)
            setState(id, UploadState.Cancelled)
            return
        }
        if (activeId != id || cancelling) return
        cancelling = true
        activeJob?.cancel()
        setState(id, UploadState.Cancelled)
    }

    /** A finished row retries as one new row: the old entry is consumed, so the shared
     *  source can never be retried twice or released under a retry still queued. */
    fun retry(api: ServitorApi, sid: String, id: Long) {
        val old = _items.value.firstOrNull { it.id == id } ?: return
        if (old.state !is UploadState.Failed && old.state !is UploadState.Cancelled) return
        val pending = retryable.remove(id) ?: return
        _items.value = _items.value.filter { it.id != id }
        val item = UploadItem(++nextId, pending.upload.name, pending.upload.size, UploadState.Queued)
        _items.value = _items.value + item
        val next = Pending(item, pending.upload, pending.onDone, pending.onFailure)
        retryable[item.id] = next
        queue += next
        drain(api, sid)
    }

    /** A released session's queued uploads never start; a running one lands on its own.
     *  Finished uploads' sources are released; the running one still needs its grant. */
    fun forget() {
        forgotten = true
        val queued = queue.toList()
        queue.clear()
        queued.forEach { pending -> setState(pending.item.id, UploadState.Cancelled) }
        retryable.values.filter { it.item.id != activeId }.forEach { pending ->
            retryable.remove(pending.item.id)?.upload?.source?.release()
        }
    }

    fun clearFinished(id: Long) {
        val item = _items.value.firstOrNull { it.id == id }
        if (item != null && item.state !is UploadState.Queued && item.state !is UploadState.Running) {
            retryable.remove(id)?.upload?.source?.release()
        }
        _items.value = _items.value.filter { it.id != id || it.state is UploadState.Queued || it.state is UploadState.Running }
    }

    private fun setState(id: Long, state: UploadState) {
        _items.value = _items.value.map { if (it.id == id) it.copy(state = state) else it }
    }
}

/** A picked file read from the SAF picker: name, size and type, before any choice is made. */
data class PickedFile(val uri: Uri, val defaultName: String, val size: Long?, val mime: String?)

suspend fun probePicked(context: Context, uris: List<Uri>): List<PickedFile> = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    uris.mapNotNull { uri ->
        // The persistable grant is taken at enqueue, so a pick the human walks away
        // from leaves nothing held. A dead temporary grant is dropped here rather
        // than failing mid-upload.
        if (runCatching { resolver.openInputStream(uri)?.use { } != null }.getOrDefault(false) == false) {
            return@mapNotNull null
        }
        var name: String? = null
        var size: Long? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getStringOrNull(cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME))
                    size = cursor.getLongOrNull(cursor.getColumnIndex(OpenableColumns.SIZE))
                }
            }
        }
        PickedFile(uri, name?.takeIf(String::isNotBlank) ?: FallbackName, size, runCatching { resolver.getType(uri) }.getOrNull())
    }
}

private fun android.database.Cursor.getStringOrNull(index: Int): String? =
    if (index < 0 || isNull(index)) null else getString(index)

private fun android.database.Cursor.getLongOrNull(index: Int): Long? =
    if (index < 0 || isNull(index)) null else getLong(index).takeIf { it >= 0 }

/** A picked file's bytes, reopened at the server's offset after a dropped chunk. */
class ContentUploadSource(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val size: Long?,
) : UploadSource {
    override fun release() {
        runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    override suspend fun openAt(offset: Long): InputStream = withContext(Dispatchers.IO) {
        val stream = requireNotNull(resolver.openInputStream(uri)) { "cannot open $uri" }
        try {
            if (!skipFully(stream, offset)) throw java.io.IOException("source ended before $offset in $uri")
        } catch (cause: Exception) {
            runCatching { stream.close() }
            throw cause
        }
        stream
    }
}

/** Bytes already in hand, e.g. a shrunk picture. */
class BytesUploadSource(val data: ByteArray) : UploadSource {
    override val size: Long get() = data.size.toLong()
    override suspend fun openAt(offset: Long): InputStream {
        require(offset in 0..data.size.toLong()) { "offset $offset outside ${data.size}" }
        return ByteArrayInputStream(data, offset.toInt(), (data.size.toLong() - offset).toInt())
    }
}

/** Skips [count] bytes; false when the stream ends first. */
private fun skipFully(input: InputStream, count: Long): Boolean {
    var left = count
    while (left > 0) {
        val skipped = input.skip(left)
        if (skipped <= 0) {
            if (input.read() < 0) return false
            left--
        } else left -= skipped
    }
    return true
}

/** Bumped by a screen to open the picker; the picker launches and resets it. */
class UploadPickerState {
    var request by mutableIntStateOf(0)
}

private sealed interface Stage {
    data object Idle : Stage
    class Naming(val rows: List<NameRow>) : Stage
    class Confirming(val rows: List<ConfirmRow>) : Stage
}

private class NameRow(val picked: PickedFile) {
    var name by mutableStateOf(picked.defaultName)
}

private class ConfirmRow(val picked: PickedFile, initialName: String) {
    // A shrunk row is JPEG bytes, so its name follows the bytes.
    var name by mutableStateOf(initialName)
    var shrunk: ByteArray? by mutableStateOf(null)
    var shrinking by mutableStateOf(false)
    var shrinkFailed by mutableStateOf(false)
    val finalSize: Long? get() = shrunk?.size?.toLong() ?: picked.size
    val isImage: Boolean get() =
        picked.mime?.startsWith("image/") == true ||
            picked.defaultName.substringAfterLast('.', "").lowercase() in ImageExtensions
}

/** The pick, name and confirm flow shared by the session composer and the files page. */
@Composable
fun UploadPicker(
    api: ServitorApi,
    sid: String,
    manager: UploadManager,
    metering: NetworkMetering,
    state: UploadPickerState,
    onUploaded: (String?) -> Unit,
    onUploadFailure: (PollFailure) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val link by metering.metering.collectAsState()
    var stage by remember(sid) { mutableStateOf<Stage>(Stage.Idle) }
    var dropped by remember(sid) { mutableStateOf(0) }

    fun close() {
        stage = Stage.Idle
        dropped = 0
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            val picked = probePicked(context, uris)
            dropped = uris.size - picked.size
            if (picked.isNotEmpty()) stage = Stage.Naming(picked.map(::NameRow))
        }
    }
    LaunchedEffect(state.request) {
        if (state.request > 0) {
            state.request = 0
            dropped = 0
            launcher.launch(arrayOf("*/*"))
        }
    }

    if (dropped > 0) {
        Text(
            LocalResources.current.getQuantityString(R.plurals.servitor_upload_unreadable, dropped, dropped),
            color = MaterialTheme.colorScheme.error,
        )
    }

    (stage as? Stage.Naming)?.let { naming ->
        AlertDialog(
            onDismissRequest = { close() },
            confirmButton = {
                TextButton(
                    enabled = naming.rows.all { isValidUploadName(it.name.trim()) },
                    onClick = { stage = Stage.Confirming(naming.rows.map { ConfirmRow(it.picked, it.name.trim()) }) },
                ) { Text(stringResource(R.string.servitor_upload_next)) }
            },
            dismissButton = {
                TextButton(onClick = { close() }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            title = { Text(stringResource(R.string.servitor_upload_name_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    naming.rows.forEach { row ->
                        OutlinedTextField(
                            value = row.name,
                            onValueChange = { row.name = it },
                            label = { Text(humanSize(row.picked.size)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    TextButton(onClick = { naming.rows.forEach { it.name = it.picked.defaultName } }) {
                        Text(stringResource(R.string.servitor_upload_default_all))
                    }
                }
            },
        )
    }

    (stage as? Stage.Confirming)?.let { confirming ->
        val overMetered = link == Metering.Metered && confirming.rows.any { (it.finalSize ?: 0) > MeteredLimit }
        AlertDialog(
            onDismissRequest = { close() },
            confirmButton = {
                TextButton(
                    enabled = confirming.rows.none { it.shrinking },
                    onClick = {
                        close()
                        // Persistable grants, taken now that the pick is committed; a
                        // shrunk row carries its bytes and needs none.
                        confirming.rows.filter { it.shrunk == null }.forEach { row ->
                            runCatching {
                                context.contentResolver.takePersistableUriPermission(
                                    row.picked.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                )
                            }
                        }
                        manager.enqueue(
                            api,
                            sid,
                            confirming.rows.map { row ->
                                ReadyUpload(
                                    row.name,
                                    row.shrunk?.let(::BytesUploadSource) ?: ContentUploadSource(context.contentResolver, row.picked.uri, row.picked.size),
                                    row.finalSize,
                                )
                            },
                            onDone = { landed ->
                                onUploaded(landed)
                                // Application context: a completed upload can land after the screen is gone.
                                runCatching {
                                    Toast.makeText(
                                        context.applicationContext,
                                        if (landed != null) resources.getString(R.string.servitor_upload_done, landed)
                                        else resources.getString(R.string.servitor_upload_done_unknown),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                            onFailure = onUploadFailure,
                        )
                    },
                ) { Text(stringResource(R.string.servitor_upload)) }
            },
            dismissButton = {
                TextButton(onClick = { close() }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            title = { Text(stringResource(R.string.servitor_upload_confirm_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (overMetered) {
                        Text(
                            stringResource(R.string.servitor_upload_metered_warning),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    confirming.rows.forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(row.name)
                                Text(
                                    if (row.shrunk != null) {
                                        stringResource(R.string.servitor_upload_shrunk_size, humanSize(row.finalSize), humanSize(row.picked.size))
                                    } else {
                                        humanSize(row.finalSize)
                                    },
                                )
                                if (row.shrinkFailed) {
                                    Text(
                                        stringResource(R.string.servitor_upload_shrink_failed),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            when {
                                row.shrinking -> Text(stringResource(R.string.servitor_upload_shrinking))
                                row.shrunk != null -> Text(stringResource(R.string.servitor_upload_shrunk))
                                row.isImage -> TextButton(
                                    onClick = {
                                        row.shrinking = true
                                        row.shrinkFailed = false
                                        scope.launch {
                                            try {
                                                val prepared = withContext(Dispatchers.IO) { shrink(context, row.picked.uri, ShrinkEdge) }
                                                if (prepared != null) {
                                                    row.shrunk = prepared.data
                                                    row.name = jpegName(row.name)
                                                } else {
                                                    row.shrinkFailed = true
                                                }
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (cause: Exception) {
                                                row.shrinkFailed = true
                                            } finally {
                                                row.shrinking = false
                                            }
                                        }
                                    },
                                ) { Text(stringResource(R.string.servitor_upload_shrink)) }
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
fun UploadProgress(manager: UploadManager, api: ServitorApi, sid: String) {
    val items = manager.items.value
    if (items.isEmpty()) return
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEach { item ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(item.name, style = MaterialTheme.typography.bodySmall)
                    when (val state = item.state) {
                        is UploadState.Running -> {
                            Text(
                                stringResource(R.string.servitor_upload_sending, humanSize(state.sent), humanSize(item.size)),
                                style = MaterialTheme.typography.labelSmall,
                                color = muted,
                            )
                            if (item.size != null && item.size > 0) {
                                LinearProgressIndicator(progress = { (state.sent.toFloat() / item.size).coerceIn(0f, 1f) })
                            } else {
                                LinearProgressIndicator()
                            }
                        }
                        UploadState.Queued -> Text(
                            stringResource(R.string.servitor_upload_queued),
                            style = MaterialTheme.typography.labelSmall,
                            color = muted,
                        )
                        is UploadState.Failed -> Text(
                            (state.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                                ?: stringResource(R.string.servitor_upload_failed),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        UploadState.Cancelled -> Text(
                            stringResource(R.string.servitor_upload_cancelled),
                            style = MaterialTheme.typography.labelSmall,
                            color = muted,
                        )
                    }
                }
                when {
                    item.state is UploadState.Queued || item.state is UploadState.Running ->
                        UploadAction(stringResource(R.string.servitor_cancel)) { manager.cancel(item.id) }
                    else -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        UploadAction(stringResource(R.string.servitor_retry)) { manager.retry(api, sid, item.id) }
                        UploadAction(stringResource(R.string.servitor_upload_clear)) { manager.clearFinished(item.id) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UploadAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clickable(enabled = enabled, interactionSource = null, indication = ripple()) { onClick() }
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

internal fun humanSize(bytes: Long?): String {
    if (bytes == null || bytes < 0) return "?"
    if (bytes < 1024) return "$bytes B"
    if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0))
}

/** [name] with its last component's extension replaced by `.jpg`: a shrunk picture is JPEG bytes. */
internal fun jpegName(name: String): String {
    val start = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1
    val dot = name.lastIndexOf('.')
    return if (dot > start) name.substring(0, dot) + ".jpg" else "$name.jpg"
}

/** The server's safe-relative-path rules: separators collapse and leading dots strip per component. */
internal fun isValidUploadName(name: String): Boolean {
    if (name.isBlank() || '\u0000' in name) return false
    val parts = name.split('/', '\\').filter { it.isNotEmpty() }
    return parts.isNotEmpty() && parts.all { it.trim().trimStart('.').isNotEmpty() }
}

internal fun attachmentMarker(path: String): String = "[Attached: $path]"

/** One marker line per attachment, then the human's text. */
internal fun attachedMessage(attached: List<String>, text: String): String {
    if (attached.isEmpty()) return text
    val markers = attached.joinToString("\n") { attachmentMarker(it) }
    return if (text.isEmpty()) markers else "$markers\n\n$text"
}

private const val FallbackName = "upload"
private const val ShrinkEdge = 2048
private const val MeteredLimit = 1024L * 1024L
private val ImageExtensions = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp")
