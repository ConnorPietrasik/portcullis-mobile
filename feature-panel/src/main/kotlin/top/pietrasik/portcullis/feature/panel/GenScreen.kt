package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.Folds
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.panel.models.GenCounts
import top.pietrasik.portcullis.feature.panel.models.GenSlot

/**
 * The gen sub-app: the slots that could take a job, and whether any are running.
 *
 * Its own screen rather than a third tab on [PanelScreen] — the panel's tabs read the machine, and
 * this is the one part of panel-api where the phone queues work instead of looking at it.
 */
@Composable
fun GenScreen(api: PanelApi, folds: Folds, onSessionGone: () -> Unit) {
    ScaffoldScreen(
        title = stringResource(R.string.gen_title),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
    ) {
        Collapsible(folds, "gen.slots", R.string.gen_slots, api, onSessionGone, fetch = { gen() }) { overview ->
            Queue(overview.counts)
            if (overview.slots.isEmpty()) {
                EmptyState(stringResource(R.string.gen_no_slots))
            } else {
                overview.slots.forEach { SlotRow(it) }
            }
        }
    }
}

/** What the queue is doing, in the two counts that are not a healthy zero. */
@Composable
private fun Queue(counts: GenCounts) {
    val inFlight = counts.active.takeIf { it > 0 }
    val failed = counts.failed.takeIf { it > 0 }
    if (inFlight == null && failed == null) return
    Footnote(
        listOfNotNull(
            inFlight?.let { "${stringResource(R.string.gen_in_flight)} $it" },
            failed?.let { "${stringResource(R.string.gen_failed)} $it" },
        ).joinToString(" · "),
        tone = if (failed == null) null else Tone.Crit,
    )
}

/** One slot: what it hosts, whether it is up, and why not when it is not. */
@Composable
private fun SlotRow(slot: GenSlot) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val status = slot.status
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(slot.display, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(status.state.value, style = MaterialTheme.typography.bodySmall, color = muted)
        }
        val cards = LocalResources.current.getQuantityString(R.plurals.cards, slot.cards, slot.cards)
        Footnote("${slot.models.keys.sorted().joinToString(" · ")} · $cards")
        // The server writes these as sentences, so they are worth showing rather than summarising.
        (status.blockers + status.stops).forEach { Footnote(it, Tone.Crit) }
    }
}
