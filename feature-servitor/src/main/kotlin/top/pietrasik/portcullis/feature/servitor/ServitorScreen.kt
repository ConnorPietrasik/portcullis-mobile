package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
fun ServitorScreen(api: ServitorApi, onOpen: (SessionRow) -> Unit, onSessionGone: () -> Unit) {
    // Nothing here polls: the stream says when the list moved, and these two counters restart the
    // feed when a `gap` ends it or a fetch never answered.
    var reopened by remember(api) { mutableIntStateOf(0) }
    var attempt by remember(api) { mutableIntStateOf(0) }
    var poll by remember(api) { mutableStateOf(Poll<SessionList>()) }

    OnScreenEffect(api, attempt, reopened) { sessionFeed(api) { reopened++ }.collect { poll = it } }
    RefusalEffect(poll.failure.isSessionGone, onSessionGone)

    ScaffoldScreen(
        title = stringResource(R.string.servitor_title),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
    ) {
        ReadingState(poll.body, poll.failure?.wording(R.string.servitor_unreadable), stringResource(R.string.servitor_reading)) { listed ->
            if (listed.sessions.isEmpty()) EmptyState(stringResource(R.string.servitor_empty))
            else listed.sessions.forEach { SessionCard(it, onOpen) }
        }
        if (poll.failure != null) TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
    }
}

/** Wording resource for a failure; [unreadable] is the caller's line for non-refusals. */
internal fun PollFailure?.messageRes(unreadable: Int): Int = when {
    isSessionGone -> UiR.string.session_gone
    this is PollFailure.Refused -> R.string.servitor_refused
    else -> unreadable
}

@Composable
private fun SessionCard(row: SessionRow, onOpen: (SessionRow) -> Unit) {
    Slab(Modifier.fillMaxWidth(), onClick = { onOpen(row) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
