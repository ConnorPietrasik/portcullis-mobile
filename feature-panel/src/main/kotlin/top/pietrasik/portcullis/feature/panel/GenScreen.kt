package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.source.MediaSource
import coil3.ImageLoader
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.Folds
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.core.ui.R as UiR
import top.pietrasik.portcullis.core.ui.rememberFold
import top.pietrasik.portcullis.feature.panel.models.GenCounts
import top.pietrasik.portcullis.feature.panel.models.GenOverview
import top.pietrasik.portcullis.feature.panel.models.GenSlot

/**
 * The gen sub-app: the slots that could take a job, and the gallery of the jobs they have taken.
 *
 * Its own screen rather than a third tab on [PanelScreen] — the panel's tabs read the machine, and
 * this is the one part of panel-api where the phone queues work instead of looking at it.
 */
@Composable
fun GenScreen(
    api: PanelApi,
    images: ImageLoader,
    sources: MediaSource.Factory,
    folds: Folds,
    listed: PageLimit,
    cadences: PollCadences,
    onOpenCompose: () -> Unit,
    onOpenSettings: () -> Unit,
    onSessionGone: () -> Unit,
) {
    val scroll = rememberScrollState()
    ScaffoldScreen(
        title = stringResource(R.string.gen_title),
        scrollable = true,
        scrollState = scroll,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        actions = {
            IconButton(onClick = onOpenCompose) {
                Icon(
                    painterResource(R.drawable.ic_compose),
                    contentDescription = stringResource(R.string.gen_compose),
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(
                    painterResource(UiR.drawable.ic_gear),
                    contentDescription = stringResource(R.string.gen_settings),
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
        var slotsOpen by rememberFold(folds, "gen.slots", true)
        var galleryOpen by rememberFold(folds, "gen.gallery", true)

        // Both sections read the overview: the slots are its slots, and the gallery's tabs take their
        // counts and its vocabulary from it. So one poll serves both, and a screen with the two folds
        // shut spends nothing on the metered link.
        val overview = polled(api, cadences, PanelPoll.Gen, slotsOpen || galleryOpen) { millis -> gen(millis) }
        RefusalEffect(overview.value.failure.isSessionGone, onSessionGone)

        Slots(overview.value, slotsOpen) { slotsOpen = !slotsOpen }
        GallerySection(
            api = api,
            cadences = cadences,
            images = images,
            sources = sources,
            overview = overview.value.body,
            listed = listed.limit.value,
            scroll = scroll,
            open = galleryOpen,
            onSessionGone = onSessionGone,
            onToggle = { galleryOpen = !galleryOpen },
        )
    }
}

@Composable
private fun Slots(overview: Poll<GenOverview>, open: Boolean, onToggle: () -> Unit) {
    Section(R.string.gen_slots, open, onToggle, overview) { view ->
        Tally(view.counts)
        if (view.slots.isEmpty()) {
            EmptyState(stringResource(R.string.gen_no_slots))
        } else {
            view.slots.forEach { SlotRow(it) }
        }
    }
}

/** What the history is doing, in the two counts that are not a healthy zero. */
@Composable
private fun Tally(counts: GenCounts) {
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
