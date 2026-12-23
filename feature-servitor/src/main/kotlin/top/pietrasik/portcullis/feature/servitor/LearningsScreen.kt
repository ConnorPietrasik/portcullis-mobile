package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import top.pietrasik.portcullis.feature.servitor.models.Learning
import top.pietrasik.portcullis.feature.servitor.models.LearningCounts
import top.pietrasik.portcullis.feature.servitor.models.LearningEntry
import top.pietrasik.portcullis.feature.servitor.models.Learnings

/** The review queue: facts agents verified, waiting on a human. */
@Composable
fun LearningsScreen(
    api: ServitorApi,
    onSessionGone: () -> Unit,
) {
    var filter by remember { mutableStateOf<Learning.Status?>(Learning.Status.pending) }
    var attempt by remember { mutableIntStateOf(0) }
    var poll by remember { mutableStateOf(Poll<Learnings>()) }
    var counts by remember { mutableStateOf<LearningCounts?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var failureText by remember { mutableStateOf<String?>(null) }
    var writeFailed by remember { mutableStateOf(false) }
    var retarget by remember { mutableStateOf<Learning?>(null) }
    // Loads and writes all write `poll`, so they take turns.
    val loadMutex = remember { Mutex() }

    suspend fun load(): Poll<Learnings> = loadMutex.withLock {
        val answer = api.learnings(filter)
        poll = answer
        answer.body?.let { counts = it.counts }
        answer
    }

    OnScreenEffect(api, attempt, filter) { load() }
    RefusalEffect(poll.failure.isSessionGone, onSessionGone)

    val scope = rememberCoroutineScope()

    fun refresh() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            try {
                load()
            } finally {
                refreshing = false
            }
        }
    }

    fun select(next: Learning.Status?) {
        if (next == filter) return
        filter = next
        poll = Poll()
        note = null
        failureText = null
        writeFailed = false
    }

    fun act(action: suspend () -> Poll<*>, done: String) {
        if (writing) return
        writing = true
        note = null
        failureText = null
        writeFailed = false
        scope.launch {
            try {
                val answer = action()
                when {
                    answer.body != null -> {
                        val refreshed = load()
                        if (refreshed.failure == null) {
                            note = done
                        } else {
                            failureText = (refreshed.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                            writeFailed = failureText == null
                        }
                    }
                    answer.failure.isSessionGone -> onSessionGone()
                    answer.failure != null -> {
                        failureText = (answer.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                        writeFailed = failureText == null
                    }
                }
            } finally {
                writing = false
            }
        }
    }

    val resources = LocalResources.current
    fun accept(ids: List<String>, host: String? = null) {
        val done = resources.getQuantityString(R.plurals.servitor_learnings_installed_count, ids.size, ids.size)
        act({ api.acceptLearnings(ids, host) }, done)
    }
    val rejectedNote = stringResource(R.string.servitor_learnings_rejected_note)
    val restoredNote = stringResource(R.string.servitor_learnings_restored_note)
    val prunedNote = stringResource(R.string.servitor_learnings_pruned_note)
    fun reject(ids: List<String>) = act({ api.rejectLearnings(ids) }, rejectedNote)
    fun restore(ids: List<String>) = act({ api.restoreLearnings(ids) }, restoredNote)
    fun prune(host: String, id: String) = act({ api.pruneInstalled(host, id) }, prunedNote)

    retarget?.let { row ->
        var typed by remember(row.id) { mutableStateOf(row.host) }
        AlertDialog(
            onDismissRequest = { retarget = null },
            confirmButton = {
                TextButton(
                    enabled = typed.isNotBlank() && !writing,
                    onClick = {
                        val host = typed.trim()
                        retarget = null
                        accept(listOf(row.id), host)
                    },
                ) {
                    Text(stringResource(R.string.servitor_learnings_accept_there))
                }
            },
            dismissButton = {
                TextButton(onClick = { retarget = null }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            title = { Text(stringResource(R.string.servitor_learnings_other_host_title)) },
            text = {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text(stringResource(R.string.servitor_learnings_other_host_label)) },
                    singleLine = true,
                )
            },
        )
    }

    ScaffoldScreen(
        title = stringResource(R.string.servitor_learnings),
        titleStyle = MaterialTheme.typography.titleMedium,
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        onRefresh = ::refresh,
        refreshing = refreshing,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterButton(filter == null, { select(null) }, stringResource(R.string.servitor_learnings_all))
            Learning.Status.entries.forEach { status ->
                FilterButton(filter == status, { select(status) }, statusLabel(status))
            }
        }
        counts?.let {
            Text(
                stringResource(R.string.servitor_learnings_counts, it.pending, it.accepted, it.rejected),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ReadingState(
            poll.body,
            poll.failure?.wording(R.string.servitor_learnings_unreadable),
            stringResource(R.string.servitor_learnings_reading),
        ) { listed ->
            QueueSection(
                listed = listed,
                filter = filter,
                writing = writing,
                onAccept = { ids, host -> accept(ids, host) },
                onReject = ::reject,
                onRestore = ::restore,
                onRetarget = { retarget = it },
            )
            InstalledSection(listed.installed, writing, onPrune = ::prune)
        }
        if (poll.failure != null) {
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        }
        note?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
        failureText?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (writeFailed) {
            Text(stringResource(R.string.servitor_learnings_write_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun FilterButton(selected: Boolean, onClick: () -> Unit, label: String) {
    TextButton(onClick = onClick) {
        Text(
            label,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun statusLabel(status: Learning.Status): String = when (status) {
    Learning.Status.pending -> stringResource(R.string.servitor_learnings_pending)
    Learning.Status.accepted -> stringResource(R.string.servitor_learnings_accepted)
    Learning.Status.rejected -> stringResource(R.string.servitor_learnings_rejected)
}

@Composable
private fun QueueSection(
    listed: Learnings,
    filter: Learning.Status?,
    writing: Boolean,
    onAccept: (List<String>, String?) -> Unit,
    onReject: (List<String>) -> Unit,
    onRestore: (List<String>) -> Unit,
    onRetarget: (Learning) -> Unit,
) {
    if (listed.learnings.isEmpty()) {
        EmptyState(
            stringResource(
                if (filter == Learning.Status.pending) R.string.servitor_learnings_pending_empty else R.string.servitor_learnings_empty,
            ),
        )
        return
    }
    byHost(listed.learnings) { it.host }.forEach { (host, rows) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(host, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(rows.size.toString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (filter == Learning.Status.pending) {
                TextButton(
                    onClick = { onAccept(rows.map { it.id }, null) },
                    enabled = !writing,
                ) {
                    Text(stringResource(R.string.servitor_learnings_accept_all))
                }
            }
        }
        rows.forEach { row ->
            LearningCard(row, writing, onAccept, onReject, onRestore, onRetarget)
        }
    }
}

@Composable
private fun LearningCard(
    row: Learning,
    writing: Boolean,
    onAccept: (List<String>, String?) -> Unit,
    onReject: (List<String>) -> Unit,
    onRestore: (List<String>) -> Unit,
    onRetarget: (Learning) -> Unit,
) {
    Slab(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(row.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (row.hits > 1) {
                Text(
                    stringResource(R.string.servitor_learnings_hits, row.hits),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(row.verified, style = MaterialTheme.typography.bodyMedium)
        Text(row.because, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        learningMeta(row)?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!row.sessionLive) {
            Text(stringResource(R.string.servitor_learnings_session_gone), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        row.already?.let {
            Text(stringResource(R.string.servitor_learnings_already, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        row.duplicateOf?.let {
            Text(stringResource(R.string.servitor_learnings_duplicate, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        row.knownFrom?.let {
            Text(stringResource(R.string.servitor_learnings_known_from, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row {
            when (row.status) {
                Learning.Status.pending -> {
                    TextButton(onClick = { onAccept(listOf(row.id), null) }, enabled = !writing) {
                        Text(stringResource(R.string.servitor_learnings_accept))
                    }
                    TextButton(onClick = { onReject(listOf(row.id)) }, enabled = !writing) {
                        Text(stringResource(R.string.servitor_learnings_reject))
                    }
                    TextButton(onClick = { onRetarget(row) }, enabled = !writing) {
                        Text(stringResource(R.string.servitor_learnings_other_host))
                    }
                }
                Learning.Status.accepted, Learning.Status.rejected -> {
                    TextButton(onClick = { onRestore(listOf(row.id)) }, enabled = !writing) {
                        Text(stringResource(R.string.servitor_learnings_restore))
                    }
                }
            }
        }
    }
}

@Composable
private fun InstalledSection(
    installed: Map<String, List<LearningEntry>>,
    writing: Boolean,
    onPrune: (String, String) -> Unit,
) {
    Text(stringResource(R.string.servitor_learnings_installed_heading), style = MaterialTheme.typography.titleSmall)
    if (installed.isEmpty()) {
        EmptyState(stringResource(R.string.servitor_learnings_installed_empty))
        return
    }
    installed.entries.sortedBy { it.key }.forEach { (host, entries) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(host, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(entries.size.toString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        entries.forEach { entry ->
            Slab(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleMedium)
                Text(entry.verified, style = MaterialTheme.typography.bodyMedium)
                Text(entry.because, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    TextButton(
                        onClick = { onPrune(host, entry.id) },
                        enabled = !writing,
                    ) {
                        Text(stringResource(R.string.servitor_learnings_prune), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

/** Rows grouped by host, hosts alphabetical. */
internal fun <T> byHost(rows: List<T>, hostOf: (T) -> String): List<Pair<String, List<T>>> =
    rows.groupBy(hostOf).entries.sortedBy { it.key }.map { it.key to it.value }

/** The row's provenance, one line, or null when it carries none. */
internal fun learningMeta(row: Learning): String? =
    listOfNotNull(
        row.board.takeIf(String::isNotBlank),
        row.job.takeIf(String::isNotBlank),
        row.seen.takeIf(String::isNotBlank),
        row.url.takeIf(String::isNotBlank),
    ).joinToString(" · ").takeIf(String::isNotEmpty)
