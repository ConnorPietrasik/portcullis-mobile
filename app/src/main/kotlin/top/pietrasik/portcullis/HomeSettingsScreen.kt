package top.pietrasik.portcullis

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.PollCadenceFootnote
import top.pietrasik.portcullis.core.ui.PollCadenceRow
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.core.ui.PollEndpoint
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.core.ui.R as UiR
import top.pietrasik.portcullis.feature.panel.PanelPoll

private data class Row(val endpoint: PollEndpoint, @StringRes val label: Int)

@Composable
internal fun HomeSettingsScreen(cadences: PollCadences) {
    ScaffoldScreen(
        title = stringResource(R.string.home_settings),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
    ) {
        val link by cadences.link.collectAsState()

        PollCadenceFootnote(link)
        Text(
            stringResource(UiR.string.poll_cadence_note),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val rows = listOf(
            SlabGroup(R.string.home_poll_group_home, listOf(Row(HomePoll.Verdict, HomePoll.Verdict.label))),
            SlabGroup(
                R.string.home_poll_group_gpu,
                listOf(
                    Row(PanelPoll.Glance, PanelPoll.Glance.label),
                    Row(PanelPoll.Gpus, PanelPoll.Gpus.label),
                ),
            ),
        )

        rows.forEach { group ->
            Slab(Modifier.fillMaxWidth()) {
                Text(stringResource(group.label), style = MaterialTheme.typography.titleMedium)
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    group.rows.forEach { row ->
                        PollCadenceRow(
                            label = stringResource(row.label),
                            cadence = cadences.cadence(row.endpoint),
                            live = link,
                        ) { picked -> cadences.choose(row.endpoint, picked) }
                    }
                }
            }
        }
    }
}

private data class SlabGroup(@StringRes val label: Int, val rows: List<Row>)
