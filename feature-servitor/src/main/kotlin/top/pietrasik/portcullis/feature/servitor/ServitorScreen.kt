package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.OnScreenEffect
import top.pietrasik.portcullis.core.ui.R as UiR
import top.pietrasik.portcullis.core.ui.ReadingState
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.servitor.models.SessionList
import top.pietrasik.portcullis.feature.servitor.models.SessionRow

/** One card per session the server still holds. */
@Composable
fun ServitorScreen(
    api: ServitorApi,
    seen: SeenOutbox,
    downloads: Downloads,
    uploads: Uploads,
    sends: Sends,
    onOpen: (SessionRow) -> Unit,
    onOpenCreate: () -> Unit,
    onOpenShelves: () -> Unit,
    onOpenLearnings: () -> Unit,
    onSessionGone: () -> Unit,
) {
    // Nothing here polls: the stream says when the list moved, and these two counters restart the
    // feed when a `gap` ends it or a fetch never answered.
    var reopened by remember(api) { mutableIntStateOf(0) }
    var attempt by remember(api) { mutableIntStateOf(0) }
    var poll by remember(api) { mutableStateOf(Poll<SessionList>()) }

    OnScreenEffect(api, attempt, reopened) { sessionFeed(api) { reopened++ }.collect { poll = it } }
    RefusalEffect(poll.failure.isSessionGone, onSessionGone)

    val scope = rememberCoroutineScope()
    var confirming by remember { mutableStateOf<SessionRow?>(null) }
    var releasing by remember { mutableStateOf<String?>(null) }
    var releaseNote by remember { mutableStateOf<Pair<Int, String>?>(null) }

    fun release(row: SessionRow) {
        if (releasing != null) return
        confirming = null
        releaseNote = null
        releasing = row.id
        scope.launch {
            try {
                val answer = api.release(row.id, ReleaseReason)
                val body = answer.body
                when {
                    answer.body?.done == true -> {
                        seen.forget(row.id)
                        downloads.forget(row.id)
                        uploads.forget(row.id)
                        sends.forget(row.id)
                        attempt++
                    }
                    answer.failure.isSessionGone -> onSessionGone()
                    answer.failure.isReleased -> {
                        seen.forget(row.id)
                        downloads.forget(row.id)
                        uploads.forget(row.id)
                        sends.forget(row.id)
                        attempt++
                    }
                    answer.failure != null ->
                        releaseNote = R.string.servitor_not_released to
                            ((answer.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank) ?: "")
                    // Not done: a body with errors says why; a body without them (or no
                    // body and no failure) has nothing to quote after the colon.
                    body != null ->
                        releaseNote = if (body.errors.isEmpty()) {
                            R.string.servitor_not_released_plain to ""
                        } else {
                            R.string.servitor_not_released to body.errors.joinToString("; ")
                        }
                    else -> releaseNote = R.string.servitor_not_released_plain to ""
                }
            } finally {
                releasing = null
            }
        }
    }

    ScaffoldScreen(
        title = stringResource(R.string.servitor_title),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        actions = {
            IconButton(onClick = onOpenCreate) {
                Icon(
                    painterResource(R.drawable.ic_plus),
                    contentDescription = stringResource(R.string.servitor_new_session),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onOpenShelves) {
                Icon(
                    painterResource(R.drawable.ic_library),
                    contentDescription = stringResource(R.string.servitor_kept_files),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onOpenLearnings) {
                Icon(
                    painterResource(R.drawable.ic_note),
                    contentDescription = stringResource(R.string.servitor_learnings),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        },
    ) {
        ReadingState(poll.body, poll.failure?.wording(R.string.servitor_unreadable), stringResource(R.string.servitor_reading)) { listed ->
            if (listed.sessions.isEmpty()) EmptyState(stringResource(R.string.servitor_empty))
            else listed.sessions.forEach { SessionCard(it, onOpen) { if (releasing == null) confirming = it } }
        }
        if (poll.failure != null) TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        releaseNote?.let { (res, errors) ->
            Text(stringResource(res, errors), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
    }

    confirming?.let { row ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            confirmButton = {
                TextButton(onClick = { release(row) }, enabled = releasing == null) { Text(stringResource(R.string.servitor_release)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.servitor_cancel)) }
            },
            text = { Text(stringResource(R.string.servitor_release_ask)) },
        )
    }
}

/** Wording resource for a failure; [unreadable] is the caller's line for non-refusals. */
internal fun PollFailure?.messageRes(unreadable: Int): Int = when {
    isSessionGone -> UiR.string.session_gone
    this is PollFailure.Refused -> R.string.servitor_refused
    else -> unreadable
}

@Composable
private fun SessionCard(row: SessionRow, onOpen: (SessionRow) -> Unit, onLongClick: (SessionRow) -> Unit) {
    Slab(Modifier.fillMaxWidth(), onClick = { onOpen(row) }, onLongClick = { onLongClick(row) }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (row.stable) {
                Icon(
                    painterResource(R.drawable.ic_pin),
                    contentDescription = stringResource(R.string.servitor_pinned),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(row.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            row.browserHandoff?.let { HandoffBadge(it) }
        }
        Text(
            buildString {
                append(row.slot)
                append(" · ")
                append(row.state.value)
                if (row.busy) append(" · busy")
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
