package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.pietrasik.portcullis.core.network.NetworkMetering
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.OnScreenEffect
import top.pietrasik.portcullis.core.ui.ReadingState
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.servitor.models.SessionFileList

/** One session's files: the outbox the agent wrote, and the inbox the human uploaded. */
@Composable
fun FilesScreen(
    api: ServitorApi,
    sid: String,
    name: String,
    seen: SeenOutbox,
    downloads: Downloads,
    uploads: Uploads,
    metering: NetworkMetering,
    images: ImageLoader,
    onReleased: () -> Unit,
    onSessionGone: () -> Unit,
) {
    val context = LocalContext.current
    val uploadPicker = remember(sid) { UploadPickerState() }
    val uploadManager = uploads.forSid(sid)
    val attachments = uploads.attachments(sid)
    val download = downloads.forSid(context, sid)
    val downloading = download.busy
    var chosen by remember(sid) { mutableStateOf<Set<String>>(emptySet()) }
    var outboxDir by remember(sid) { mutableStateOf("") }
    var inboxDir by remember(sid) { mutableStateOf("") }
    var attempt by remember(sid) { mutableIntStateOf(0) }
    var poll by remember(sid) { mutableStateOf(Poll<SessionFileList>()) }
    var renaming by remember(sid) { mutableStateOf<Pair<String, String>?>(null) }
    var deleting by remember(sid) { mutableStateOf<Pair<String, String>?>(null) }
    var deletingMany by remember(sid) { mutableStateOf<Set<String>?>(null) }
    var storing by remember(sid) { mutableStateOf<Storing?>(null) }
    var deleteFailed by remember(sid) { mutableStateOf(false) }
    var renameFailed by remember(sid) { mutableStateOf(false) }
    var keepFailed by remember(sid) { mutableStateOf(false) }
    var libFailed by remember(sid) { mutableStateOf(false) }
    var storedNote by remember(sid) { mutableStateOf<Pair<Int, String>?>(null) }
    var failureText by remember(sid) { mutableStateOf<String?>(null) }
    var refreshing by remember(sid) { mutableStateOf(false) }
    var refreshAgain by remember(sid) { mutableStateOf(false) }
    // One rename or delete at a time: a second write would answer the first one's screen.
    var writing by remember(sid) { mutableStateOf(false) }
    // Bumped on each rename opening, so the dialog's field resets even for the same file.
    var renameEpoch by remember(sid) { mutableIntStateOf(0) }
    // Bumped on each keep / save-to-lib opening, for the same reason.
    var storeEpoch by remember(sid) { mutableIntStateOf(0) }
    // One listing fetch at a time: OnScreenEffect, pull-to-refresh and afterWrite all write
    // `poll` from the same Held, so a second fetch must not run beside the first.
    val loadMutex = remember(sid) { Mutex() }

    suspend fun load(): Poll<SessionFileList> = loadMutex.withLock {
        val answer = api.files(sid)
        poll = answer
        // A failure may stand a stale cached body: only a fresh answer clears the last
        // write's failure and counts as seen.
        if (answer.failure == null) answer.body?.let { listed ->
            while (outboxDir.isNotEmpty() && listed.outbox.none { it.path.startsWith("$outboxDir/") }) {
                outboxDir = outboxDir.substringBeforeLast('/', "")
            }
            while (inboxDir.isNotEmpty() && listed.uploads.none { it.name.startsWith("$inboxDir/") }) {
                inboxDir = inboxDir.substringBeforeLast('/', "")
            }
            failureText = null
            deleteFailed = false
            renameFailed = false
            keepFailed = false
            libFailed = false
            seen.markSeen(sid, listed.outbox)
            attachments.retain(listed.agentPaths)
        }
        answer
    }

    OnScreenEffect(api, sid, attempt) { load() }
    RefusalEffect(poll.failure.isSessionGone, onSessionGone)
    RefusalEffect(poll.failure.isReleased, onReleased)

    val scope = rememberCoroutineScope()

    fun refresh() {
        if (refreshing) {
            refreshAgain = true
            return
        }
        refreshing = true
        scope.launch {
            try {
                load()
            } finally {
                refreshing = false
                if (refreshAgain) {
                    refreshAgain = false
                    refresh()
                }
            }
        }
    }

    suspend fun afterWrite() {
        // The write landed, so its failure display is spent; load() revalidates under the
        // same lock, and the caller holds `writing` until this returns.
        storedNote = null
        failureText = null
        deleteFailed = false
        renameFailed = false
        keepFailed = false
        libFailed = false
        val refreshed = load()
        if (refreshed.failure == null) refreshed.body?.let { listed ->
            chosen = chosen.intersect(listed.outbox.map { it.addressed }.toSet() + listed.uploads.map { it.addressed })
        }
    }

    fun rename(addressed: String, to: String) {
        if (writing) return
        renaming = null
        writing = true
        scope.launch {
            try {
                val answer = api.renameFile(sid, addressed, to)
                val moved = answer.body
                when {
                    moved != null -> {
                        val (from, renamed) = moved.agentPaths(addressed)
                        attachments.rename(from, renamed)
                        afterWrite()
                    }
                    answer.failure.isSessionGone -> onSessionGone()
                    answer.failure.isNoSuchSession -> onReleased()
                    answer.failure != null -> {
                        val detail = (answer.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                        failureText = detail
                        renameFailed = detail == null
                    }
                }
            } finally {
                writing = false
            }
        }
    }

    renaming?.let { (addressed, current) ->
        var typed by remember(renaming, renameEpoch) { mutableStateOf(current) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            confirmButton = {
                TextButton(
                    enabled = typed.trim().isNotBlank() && renameTarget(addressed, typed) != addressed,
                    onClick = { rename(addressed, typed) },
                ) {
                    Text(stringResource(R.string.servitor_files_rename))
                }
            },
            dismissButton = {
                TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            title = { Text(stringResource(R.string.servitor_files_rename)) },
            text = {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text(stringResource(R.string.servitor_files_rename_to)) },
                    singleLine = true,
                )
            },
        )
    }

    fun delete(addressed: String) {
        if (writing) return
        deleting = null
        writing = true
        scope.launch {
            try {
                val answer = api.deleteFile(sid, addressed)
                when {
                    answer.body != null -> afterWrite()
                    answer.failure.isSessionGone -> onSessionGone()
                    answer.failure.isNoSuchSession -> onReleased()
                    answer.failure != null -> {
                        val detail = (answer.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                        failureText = detail
                        deleteFailed = detail == null
                    }
                }
            } finally {
                writing = false
            }
        }
    }

    fun deleteChosen(paths: List<String>) {
        if (writing) return
        deletingMany = null
        writing = true
        scope.launch {
            try {
                val answer = api.deleteFiles(sid, paths)
                when {
                    answer.failure.isSessionGone -> onSessionGone()
                    answer.failure.isNoSuchSession -> onReleased()
                    answer.failure != null -> {
                        // Some may have landed: re-list first, then put the failure back on
                        // screen, since afterWrite clears it as spent.
                        afterWrite()
                        val detail = (answer.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                        failureText = detail
                        deleteFailed = detail == null
                    }
                    else -> afterWrite()
                }
            } finally {
                writing = false
            }
        }
    }

    // Keeping or saving leaves the source file where it is, so a landed write needs no
    // re-list here; the shelf's Held revalidates on its next open.
    fun store(addressed: String, current: String, toLib: Boolean, typed: String) {
        if (writing) return
        storing = null
        storedNote = null
        writing = true
        val asName = typed.trim().takeIf { it.isNotEmpty() && it != current }
        scope.launch {
            try {
                val answer = if (toLib) api.saveToLib(sid, addressed, asName) else api.keepFile(sid, addressed, asName)
                when {
                    answer.body != null -> {
                        failureText = null
                        keepFailed = false
                        libFailed = false
                        // The server disambiguates on collision, so the landed path is the answer's, not the typed one.
                        answer.body?.let {
                            storedNote = (if (toLib) R.string.servitor_saved_to_lib_as else R.string.servitor_kept_as) to it.path
                        }
                    }
                    answer.failure.isSessionGone -> onSessionGone()
                    answer.failure.isNoSuchSession -> onReleased()
                    answer.failure != null -> {
                        val detail = (answer.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                        failureText = detail
                        if (toLib) libFailed = detail == null else keepFailed = detail == null
                    }
                }
            } finally {
                writing = false
            }
        }
    }

    storing?.let { pending ->
        var typed by remember(pending, storeEpoch) { mutableStateOf(pending.current) }
        AlertDialog(
            onDismissRequest = { storing = null },
            confirmButton = {
                TextButton(onClick = { store(pending.addressed, pending.current, pending.toLib, typed) }) {
                    Text(stringResource(if (pending.toLib) R.string.servitor_save_to_lib else R.string.servitor_keep))
                }
            },
            dismissButton = {
                TextButton(onClick = { storing = null }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            title = { Text(stringResource(if (pending.toLib) R.string.servitor_save_to_lib else R.string.servitor_keep)) },
            text = {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text(stringResource(R.string.servitor_files_rename_to)) },
                    singleLine = true,
                )
            },
        )
    }

    deletingMany?.let { paths ->
        AlertDialog(
            onDismissRequest = { deletingMany = null },
            confirmButton = {
                TextButton(onClick = { deleteChosen(paths.toList()) }) { Text(stringResource(R.string.servitor_files_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deletingMany = null }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            text = {
                Text(
                    LocalResources.current.getQuantityString(
                        R.plurals.servitor_files_delete_many_ask,
                        paths.size,
                        paths.size,
                    ),
                )
            },
        )
    }

    deleting?.let { (addressed, displayName) ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = {
                TextButton(onClick = { delete(addressed) }) { Text(stringResource(R.string.servitor_files_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            text = { Text(stringResource(R.string.servitor_files_delete_ask, displayName)) },
        )
    }

    fun toggle(addressed: String) {
        chosen = if (addressed in chosen) chosen - addressed else chosen + addressed
    }

    fun onDownloadDone(failure: PollFailure?) {
        when {
            failure.isSessionGone -> onSessionGone()
            failure.isNoSuchSession -> onReleased()
        }
    }

    // A staged 404 for a part that is gone is not a release; only the session's own 404 is.
    fun onUploadFailure(failure: PollFailure) {
        when {
            failure.isSessionGone -> onSessionGone()
            failure.isNoSuchSession -> onReleased()
        }
    }

    ScaffoldScreen(
        title = name,
        titleStyle = MaterialTheme.typography.titleMedium,
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        onRefresh = ::refresh,
        refreshing = refreshing,
    ) {
        TextButton(onClick = { uploadPicker.request++ }) { Text(stringResource(R.string.servitor_upload)) }
        UploadProgress(uploadManager, api, sid)
        UploadPicker(api, sid, uploadManager, metering, uploadPicker, onUploaded = { refresh() }, onUploadFailure = ::onUploadFailure)
        ReadingState(
            poll.body,
            poll.failure?.wording(R.string.servitor_files_unreadable),
            stringResource(R.string.servitor_files_reading),
        ) { listed ->
            if (listed.outbox.isEmpty() && listed.uploads.isEmpty()) {
                EmptyState(stringResource(R.string.servitor_files_empty))
            } else {
                if (listed.outbox.isNotEmpty()) {
                    FileGroup(stringResource(R.string.servitor_outbox)) {
                        FolderNav(outboxDir) { outboxDir = it }
                        val outboxFolders = foldersIn(listed.outbox, outboxDir, { it.path })
                        val outboxFiles = filesIn(listed.outbox, outboxDir, { it.path }, { it.mtime })
                        if (outboxFolders.isEmpty() && outboxFiles.isEmpty()) {
                            EmptyState(stringResource(R.string.servitor_folder_empty))
                        }
                        outboxFolders.forEach { folder ->
                            FolderRow(folder.name, folder.rows.size, folder.rows.sumOf { it.propertySize }) { outboxDir = folder.path }
                        }
                        outboxFiles.forEach { row ->
                            FileRow(
                                id = row.addressed,
                                name = row.fileName,
                                detail = fileDetail(row.propertySize, row.mime),
                                chosen = row.addressed in chosen,
                                downloading = downloading,
                                onChoose = { toggle(row.addressed) },
                                onDownload = {
                                    download.run(row.fileName, row.mime ?: OctetStream, fetch = { api.downloadFile(sid, row.addressed, it) }) { failure, _ -> onDownloadDone(failure) }
                                },
                                onRename = { renameEpoch++; renaming = row.addressed to row.path },
                                onDelete = { deleting = row.addressed to row.fileName },
                                onKeep = { storeEpoch++; storing = Storing(row.addressed, row.path, toLib = false) },
                                onSaveToLib = { storeEpoch++; storing = Storing(row.addressed, row.path, toLib = true) },
                                onAttach = { attachments.add("outbox/${row.path}") },
                                attached = "outbox/${row.path}" in attachments.items.value,
                                writing = writing,
                                thumb = if (row.mime?.startsWith("image/") == true) row.thumbRequest(sid) else null,
                                images = images,
                            )
                        }
                    }
                }
                if (listed.uploads.isNotEmpty()) {
                    FileGroup(stringResource(R.string.servitor_inbox)) {
                        FolderNav(inboxDir) { inboxDir = it }
                        val inboxFolders = foldersIn(listed.uploads, inboxDir, { it.name })
                        val inboxFiles = filesIn(listed.uploads, inboxDir, { it.name }, { it.ts })
                        if (inboxFolders.isEmpty() && inboxFiles.isEmpty()) {
                            EmptyState(stringResource(R.string.servitor_folder_empty))
                        }
                        inboxFolders.forEach { folder ->
                            FolderRow(folder.name, folder.rows.size, folder.rows.sumOf { it.propertySize }) { inboxDir = folder.path }
                        }
                        inboxFiles.forEach { row ->
                            FileRow(
                                id = row.addressed,
                                name = row.fileName,
                                detail = fileDetail(row.propertySize, row.mime),
                                chosen = row.addressed in chosen,
                                downloading = downloading,
                                onChoose = { toggle(row.addressed) },
                                onDownload = {
                                    download.run(row.fileName, row.mime, fetch = { api.downloadFile(sid, row.addressed, it) }) { failure, _ -> onDownloadDone(failure) }
                                },
                                onRename = { renameEpoch++; renaming = row.addressed to row.name },
                                onDelete = { deleting = row.addressed to row.fileName },
                                onKeep = { storeEpoch++; storing = Storing(row.addressed, row.name, toLib = false) },
                                onSaveToLib = { storeEpoch++; storing = Storing(row.addressed, row.name, toLib = true) },
                                onAttach = { attachments.add("inbox/${row.name}") },
                                attached = "inbox/${row.name}" in attachments.items.value,
                                writing = writing,
                                thumb = if (row.mime.startsWith("image/")) row.thumbRequest(sid) else null,
                                images = images,
                            )
                        }
                    }
                }
            }
        }
        if (poll.failure != null) {
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        }
        if (chosen.isNotEmpty()) {
            TextButton(
                enabled = !downloading,
                onClick = {
                    val paths = chosen.toList()
                    // Keep the selection until the archive lands: a refusal leaves it for a retry.
                    download.run(ArchiveName, ZipMime, { api.downloadArchive(sid, paths, it) }) { failure, _ ->
                        if (failure == null && chosen == paths.toSet()) chosen = emptySet()
                        onDownloadDone(failure)
                    }
                },
            ) {
                Text(stringResource(R.string.servitor_files_archive, chosen.size))
            }
            TextButton(
                enabled = !downloading && !writing,
                onClick = { deletingMany = chosen },
            ) {
                Text(
                    LocalResources.current.getQuantityString(
                        R.plurals.servitor_files_delete_many,
                        chosen.size,
                        chosen.size,
                    ),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        download.saved?.let {
            Text(stringResource(R.string.servitor_files_saved, it), style = MaterialTheme.typography.bodyMedium)
        }
        download.failure?.let { failure ->
            Text(
                (failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                    ?: stringResource(R.string.servitor_files_download_failed),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        failureText?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (deleteFailed) {
            Text(stringResource(R.string.servitor_files_delete_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (renameFailed) {
            Text(stringResource(R.string.servitor_files_rename_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (keepFailed) {
            Text(stringResource(R.string.servitor_keep_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (libFailed) {
            Text(stringResource(R.string.servitor_lib_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        storedNote?.let { (res, landed) ->
            Text(stringResource(res, landed), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A keep or a save-to-lib awaiting its name: the source address, its own name, and the shelf. */
private data class Storing(val addressed: String, val current: String, val toLib: Boolean)

@Composable
private fun FolderRow(name: String, count: Int, bytes: Int, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_folder),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(28.dp),
        )
        Column {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Text(
                LocalResources.current.getQuantityString(R.plurals.servitor_file_count, count, count) + " · " + fmtBytes(bytes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FileGroup(title: String, content: @Composable () -> Unit) {
    Slab(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}
