package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
import top.pietrasik.portcullis.feature.servitor.models.Kept
import top.pietrasik.portcullis.feature.servitor.models.Lib

/** The durable shelves, across sessions: kept files, then the library the agent reads. */
@Composable
fun ShelvesScreen(
    api: ServitorApi,
    downloads: Downloads,
    onSessionGone: () -> Unit,
) {
    val context = LocalContext.current
    val download = downloads.forShelf(context)
    val downloading = download.busy
    var attempt by remember { mutableIntStateOf(0) }
    var keepPoll by remember { mutableStateOf(Poll<Kept>()) }
    var libPoll by remember { mutableStateOf(Poll<Lib>()) }
    var keepDir by remember { mutableStateOf("") }
    var libDir by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<ShelfDelete?>(null) }
    var keepFailed by remember { mutableStateOf(false) }
    var libFailed by remember { mutableStateOf(false) }
    var failureText by remember { mutableStateOf<String?>(null) }
    var deletedNote by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    // One shelf fetch at a time: OnScreenEffect, pull-to-refresh and afterDelete all write
    // a poll, so a second fetch must not run beside the first.
    val loadMutex = remember { Mutex() }

    suspend fun loadKeep(): Poll<Kept> = loadMutex.withLock {
        val answer = api.kept()
        keepPoll = answer
        if (answer.failure == null) {
            failureText = null
            keepFailed = false
            answer.body?.let { listed ->
                while (keepDir.isNotEmpty() && listed.keep.none { it.path.startsWith("$keepDir/") }) {
                    keepDir = keepDir.substringBeforeLast('/', "")
                }
            }
        }
        answer
    }

    suspend fun loadLib(): Poll<Lib> = loadMutex.withLock {
        val answer = api.lib()
        libPoll = answer
        if (answer.failure == null) {
            failureText = null
            libFailed = false
            answer.body?.let { listed ->
                while (libDir.isNotEmpty() && listed.lib.none { it.path.startsWith("$libDir/") }) {
                    libDir = libDir.substringBeforeLast('/', "")
                }
            }
        }
        answer
    }

    OnScreenEffect(api, attempt) {
        loadKeep()
        loadLib()
    }
    RefusalEffect(keepPoll.failure.isSessionGone || libPoll.failure.isSessionGone, onSessionGone)

    val scope = rememberCoroutineScope()

    fun refresh() {
        if (refreshing) return
        deletedNote = null
        refreshing = true
        scope.launch {
            try {
                loadKeep()
                loadLib()
            } finally {
                refreshing = false
            }
        }
    }

    suspend fun afterDelete(toLib: Boolean): Boolean {
        failureText = null
        return if (toLib) {
            libFailed = false
            loadLib().failure == null
        } else {
            keepFailed = false
            loadKeep().failure == null
        }
    }

    fun delete(toLib: Boolean, path: String) {
        if (writing) return
        deleting = null
        deletedNote = null
        writing = true
        scope.launch {
            try {
                val answer = if (toLib) api.deleteLib(path) else api.deleteKept(path)
                when {
                    answer.body != null -> {
                        // The answer's `deleted` is shelf-prefixed (keep/…, lib/…); the note names the row the human saw.
                        // Only once the revalidation lands: a failed one leaves the stale row on screen.
                        answer.body?.let { if (afterDelete(toLib)) deletedNote = path to it.propertySize }
                    }
                    answer.failure.isSessionGone -> onSessionGone()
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

    deleting?.let { pending ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = {
                TextButton(onClick = { delete(pending.toLib, pending.path) }) {
                    Text(stringResource(R.string.servitor_delete_for_good))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            title = {
                Text(stringResource(if (pending.toLib) R.string.servitor_lib_delete_ask else R.string.servitor_unkeep_ask))
            },
            text = {
                Text(
                    buildString {
                        append(stringResource(R.string.servitor_shelf_delete_detail, pending.path, fmtBytes(pending.size)))
                        append("\n\n")
                        append(
                            stringResource(
                                if (pending.toLib) R.string.servitor_lib_delete_detail else R.string.servitor_unkeep_detail,
                            ),
                        )
                    },
                )
            },
        )
    }

    ScaffoldScreen(
        title = stringResource(R.string.servitor_kept_files),
        titleStyle = MaterialTheme.typography.titleMedium,
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        onRefresh = ::refresh,
        refreshing = refreshing,
    ) {
        ReadingState(
            keepPoll.body,
            keepPoll.failure?.wording(R.string.servitor_shelves_unreadable),
            stringResource(R.string.servitor_shelves_reading),
        ) { listed ->
            if (listed.keep.isEmpty()) {
                EmptyState(stringResource(R.string.servitor_keep_empty))
            } else {
                if (keepDir.isEmpty()) {
                    Text(
                        LocalResources.current.getQuantityString(
                            R.plurals.servitor_kept_count,
                            listed.keep.size,
                            listed.keep.size,
                            fmtBytes(listed.keep.sumOf { it.propertySize }),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FolderNav(keepDir) { keepDir = it }
                ShelfFolder(
                    rows = listed.keep,
                    dir = keepDir,
                    pathOf = { it.path },
                    timeOf = { it.mtime },
                    mimeOf = { it.mime },
                    sizeOf = { it.propertySize },
                    onOpen = { keepDir = it },
                    onDownload = { row -> download.run(row.fileName, row.mime, fetch = { api.downloadKept(row.path, it) }) { failure, _ -> if (failure.isSessionGone) onSessionGone() } },
                    onDelete = { row -> deleting = ShelfDelete(toLib = false, path = row.path, size = row.propertySize) },
                    downloading = downloading,
                    writing = writing,
                )
            }
        }
        Text(stringResource(R.string.servitor_lib_heading), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.servitor_lib_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ReadingState(
            libPoll.body,
            libPoll.failure?.wording(R.string.servitor_shelves_unreadable),
            stringResource(R.string.servitor_shelves_reading),
        ) { listed ->
            if (listed.lib.isEmpty()) {
                EmptyState(stringResource(R.string.servitor_lib_empty))
            } else {
                FolderNav(libDir) { libDir = it }
                ShelfFolder(
                    rows = listed.lib,
                    dir = libDir,
                    pathOf = { it.path },
                    timeOf = { it.mtime },
                    mimeOf = { it.mime },
                    sizeOf = { it.propertySize },
                    onOpen = { libDir = it },
                    onDownload = { row -> download.run(row.fileName, row.mime, fetch = { api.downloadLib(row.path, it) }) { failure, _ -> if (failure.isSessionGone) onSessionGone() } },
                    onDelete = { row -> deleting = ShelfDelete(toLib = true, path = row.path, size = row.propertySize) },
                    downloading = downloading,
                    writing = writing,
                )
            }
        }
        if (keepPoll.failure != null || libPoll.failure != null) {
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        }
        deletedNote?.let {
            Text(stringResource(R.string.servitor_deleted, it.first, fmtBytes(it.second)), style = MaterialTheme.typography.bodyMedium)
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
        if (keepFailed) {
            Text(stringResource(R.string.servitor_unkeep_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (libFailed) {
            Text(stringResource(R.string.servitor_lib_delete_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A shelf delete awaiting its confirmation: which shelf, the row's `path`, and its size. */
private data class ShelfDelete(val toLib: Boolean, val path: String, val size: Int)

/** One immediate subfolder of [dir], with every row underneath it. */
internal data class ShelfFolderEntry<T>(val name: String, val path: String, val rows: List<T>)

internal fun <T> foldersIn(rows: List<T>, dir: String, pathOf: (T) -> String): List<ShelfFolderEntry<T>> {
    val prefix = if (dir.isEmpty()) "" else "$dir/"
    return rows.filter { pathOf(it).startsWith(prefix) }
        .groupBy { pathOf(it).removePrefix(prefix).substringBefore('/') }
        .filter { (name, under) -> name.isNotEmpty() && under.any { pathOf(it).removePrefix(prefix).contains('/') } }
        .map { (name, under) -> ShelfFolderEntry(name, prefix + name, under) }
        .sortedBy { it.name }
}

internal fun <T> filesIn(rows: List<T>, dir: String, pathOf: (T) -> String, timeOf: (T) -> BigDecimal): List<T> =
    rows.filter { pathOf(it).substringBeforeLast('/', "") == dir }.sortedByDescending(timeOf)

@Composable
private fun FolderNav(dir: String, onGo: (String) -> Unit) {
    if (dir.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onGo("") }) { Text(stringResource(R.string.servitor_root)) }
        dir.split('/').forEachIndexed { index, segment ->
            Text("/", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val target = dir.split('/').take(index + 1).joinToString("/")
            TextButton(onClick = { onGo(target) }, enabled = target != dir) { Text(segment) }
        }
    }
}

@Composable
private fun <T> ShelfFolder(
    rows: List<T>,
    dir: String,
    pathOf: (T) -> String,
    timeOf: (T) -> BigDecimal,
    sizeOf: (T) -> Int,
    mimeOf: (T) -> String,
    onOpen: (String) -> Unit,
    onDownload: (T) -> Unit,
    onDelete: (T) -> Unit,
    downloading: Boolean,
    writing: Boolean,
) {
    val folders = foldersIn(rows, dir, pathOf)
    val files = filesIn(rows, dir, pathOf, timeOf)
    if (folders.isEmpty() && files.isEmpty()) {
        EmptyState(stringResource(R.string.servitor_folder_empty))
        return
    }
    folders.forEach { folder ->
        Slab(Modifier.fillMaxWidth().padding(vertical = 4.dp), onClick = { onOpen(folder.path) }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    painterResource(R.drawable.ic_folder),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
                Column {
                    Text(folder.name, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        LocalResources.current.getQuantityString(
                            R.plurals.servitor_file_count,
                            folder.rows.size,
                            folder.rows.size,
                        ) + " · " + fmtBytes(folder.rows.sumOf(sizeOf)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    files.forEach { row ->
        ShelfCard(
            name = pathOf(row).substringAfterLast('/'),
            meters = shelfMeters(sizeOf(row), timeOf(row), mimeOf(row)),
            downloading = downloading,
            writing = writing,
            onDownload = { onDownload(row) },
            onDelete = { onDelete(row) },
        )
    }
}

@Composable
private fun ShelfCard(
    name: String,
    meters: String,
    downloading: Boolean,
    writing: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    Slab(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Text(meters, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row {
                TextButton(onClick = onDownload, enabled = !downloading) {
                    Text(stringResource(R.string.servitor_files_download))
                }
                TextButton(onClick = onDelete, enabled = !downloading && !writing) {
                    Text(stringResource(R.string.servitor_files_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Human-readable byte size: `613 B`, `12.3 KB`, `100 MB`. */
internal fun fmtBytes(bytes: Int): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return "${if (value >= 100) value.toInt().toString() else String.format(java.util.Locale.US, "%.1f", value)} ${units[unit]}"
}

internal fun shelfMeters(size: Int, mtime: BigDecimal, mime: String): String =
    listOfNotNull(fmtBytes(size), fmtDate(mtime), mime.takeIf(String::isNotBlank)).joinToString(" · ")

private fun fmtDate(mtime: BigDecimal): String? = runCatching {
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(mtime.multiply(BigDecimal(1000)).toLong()))
}.getOrNull()
