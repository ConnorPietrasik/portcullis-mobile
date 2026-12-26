package top.pietrasik.portcullis.feature.panel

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
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.core.ui.PollCadenceFootnote
import top.pietrasik.portcullis.core.ui.PollCadenceRow
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.core.ui.R as UiR

/** Poll intervals for every panel poll, per link. */
@Composable
fun PanelSettingsScreen(cadences: PollCadences) {
    ScaffoldScreen(
        title = stringResource(R.string.panel_settings),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
    ) {
        val link by cadences.link.collectAsState()

        PollCadenceFootnote(link)
        Footnote(stringResource(UiR.string.poll_cadence_note))

        Slab(Modifier.fillMaxWidth()) {
            Text(
                stringResource(PollGroup.Panel.label),
                style = MaterialTheme.typography.titleMedium,
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PanelPoll.entries.filter { it.group == PollGroup.Panel }.forEach { endpoint ->
                    PollCadenceRow(
                        label = stringResource(endpoint.label),
                        cadence = cadences.cadence(endpoint),
                        live = link,
                    ) { picked -> cadences.choose(endpoint, picked) }
                }
            }
        }
    }
}
