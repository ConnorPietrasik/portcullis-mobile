package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.servitor.models.BrowserStatus

/** One session's browser: its status, start/stop/wipe, and the handoff. */
@Composable
fun BrowserScreen(
    api: ServitorApi,
    sid: String,
    onReleased: () -> Unit,
    onSessionGone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var status by remember(sid) { mutableStateOf(Poll<BrowserStatus>()) }
    var readError by remember(sid) { mutableStateOf<PollFailure?>(null) }
    var writeError by remember(sid) { mutableStateOf<PollFailure?>(null) }
    var attempt by remember(sid) { mutableIntStateOf(0) }
    var refreshing by remember(sid) { mutableStateOf(false) }
    // One browser write at a time.
    var acting by remember(sid) { mutableStateOf(false) }
    var confirmingWipe by remember(sid) { mutableStateOf(false) }
    // Loads and writes all write `status`, so they take turns: a load issued before a write
    // lands must not overwrite the write's answer.
    val loadMutex = remember(sid) { Mutex() }

    fun report(failure: PollFailure?): Boolean = when {
        failure?.isSessionGone == true -> { onSessionGone(); true }
        failure?.isReleased == true -> { onReleased(); true }
        else -> false
    }

    suspend fun refresh() {
        loadMutex.withLock {
            refreshing = true
            try {
                val answer = api.browserStatus(sid)
                if (report(answer.failure)) return@withLock
                // A failure leaves the last good status on screen; only a body replaces it.
                if (answer.body != null) {
                    status = answer
                    writeError = null
                }
                readError = answer.failure
            } finally {
                refreshing = false
            }
        }
    }

    LaunchedEffect(sid, attempt) { refresh() }

    fun reload() {
        if (!refreshing) scope.launch { refresh() }
    }

    // The write landed; the re-read is what the page shows. Runs under `loadMutex` from `act`.
    suspend fun afterWrite() {
        writeError = null
        val answer = api.browserStatus(sid)
        if (report(answer.failure)) return
        if (answer.body != null) status = answer
        readError = answer.failure
    }

    fun act(write: suspend () -> Poll<*>) {
        if (acting) return
        acting = true
        scope.launch {
            try {
                loadMutex.withLock {
                    val answer = write()
                    when {
                        report(answer.failure) -> Unit
                        answer.failure != null -> writeError = answer.failure
                        // Any non-failure answer re-reads: a 204 carries no body to gate on.
                        else -> afterWrite()
                    }
                }
            } finally {
                acting = false
            }
        }
    }

    ScaffoldScreen(
        title = stringResource(R.string.servitor_browser_page),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        onRefresh = ::reload,
        refreshing = refreshing,
    ) {
        val current = status.body
        if (current == null) {
            if (readError == null) Text(stringResource(R.string.servitor_browser_reading))
        } else {
            BrowserStatusSlab(current)
            BrowserControlsSlab(
                current = current,
                acting = acting,
                onStart = { act { api.browserEnsure(sid) } },
                onStop = { act { api.browserStop(sid) } },
                onWipe = { confirmingWipe = true },
            )
            HandoffSlab(current, acting) { act { api.browserClearHandoff(sid) } }
            if (confirmingWipe) {
                AlertDialog(
                    onDismissRequest = { confirmingWipe = false },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmingWipe = false
                            act { api.browserWipe(sid) }
                        }) { Text(stringResource(R.string.servitor_browser_wipe)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmingWipe = false }) {
                            Text(stringResource(R.string.servitor_cancel))
                        }
                    },
                    title = { Text(stringResource(R.string.servitor_browser_wipe_title)) },
                    text = { Text(stringResource(R.string.servitor_browser_wipe_text)) },
                )
            }
        }
        readError?.let {
            // With no status on screen the error is not dismissible: the retry beside it is
            // the only way back, and dismissing would strand the page on "Reading…".
            Text(
                it.wording(R.string.servitor_browser_unreadable),
                color = MaterialTheme.colorScheme.error,
                modifier = if (current != null) Modifier.clickable { readError = null } else Modifier,
            )
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        }
        writeError?.let {
            Text(
                it.wording(R.string.servitor_browser_unwritable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable { writeError = null },
            )
        }
    }
}

@Composable
private fun BrowserStatusSlab(current: BrowserStatus) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Slab(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.servitor_browser_status), style = MaterialTheme.typography.titleSmall)
        Text(
            if (current.up) stringResource(R.string.servitor_browser_up) else stringResource(R.string.servitor_browser_down),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(stringResource(R.string.servitor_browser_slot, current.slot), style = MaterialTheme.typography.bodySmall, color = muted)
        Text(
            LocalResources.current.getQuantityString(R.plurals.servitor_browser_processes, current.processes, current.processes),
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        when {
            !current.profile.exists ->
                Text(stringResource(R.string.servitor_browser_no_profile), style = MaterialTheme.typography.bodySmall, color = muted)
            current.profile.ageDays != null ->
                Text(stringResource(R.string.servitor_browser_profile_age, current.profile.ageDays.toPlainString()), style = MaterialTheme.typography.bodySmall, color = muted)
            else ->
                Text(stringResource(R.string.servitor_browser_profile_present), style = MaterialTheme.typography.bodySmall, color = muted)
        }
        current.problems.forEach { problem ->
            Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun BrowserControlsSlab(
    current: BrowserStatus,
    acting: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onWipe: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onStart, enabled = !acting && !current.up, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.servitor_browser_start))
        }
        Button(onClick = onStop, enabled = !acting && (current.up || current.processes > 0), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.servitor_browser_stop))
        }
        TextButton(onClick = onWipe, enabled = !acting && current.profile.exists, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.servitor_browser_wipe), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun HandoffSlab(current: BrowserStatus, acting: Boolean, onClear: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Slab(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.servitor_browser_handoff_title), style = MaterialTheme.typography.titleSmall)
        val note = current.handoff
        if (note == null) {
            Text(stringResource(R.string.servitor_browser_handoff_none), style = MaterialTheme.typography.bodySmall, color = muted)
        } else {
            Text(note, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onClear, enabled = !acting, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.servitor_browser_clear_handoff))
            }
        }
    }
}
