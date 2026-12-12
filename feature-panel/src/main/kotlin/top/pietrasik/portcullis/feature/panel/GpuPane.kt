package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.ErrorState
import top.pietrasik.portcullis.core.ui.LoadingState
import top.pietrasik.portcullis.core.ui.Slab

/**
 * The GPUs on one slab: what each card is doing, who has it, and how much of its memory is gone.
 *
 * Cards the ledger has reserved sit under the pool rather than among it, which is how the web's
 * GPUs page separates them.
 *
 * Two endpoints, because they answer different questions: `metrics` carries the readings and
 * `gpus` carries the pool, whose holder is the service up right now where `metrics`' reservation
 * is a claim the ledger keeps for a service that has stopped.
 */
@Composable
fun GpuPane(api: PanelApi, onSessionGone: () -> Unit) {
    val readings = polled(api) { metrics(PanelApi.GLANCE_MS) }.value
    val pool = polled(api) { gpus() }.value
    RefusalEffect(readings.failure, onSessionGone)
    RefusalEffect(pool.failure, onSessionGone)

    val cards = readings.body?.gpus.orEmpty()
    val claims = claimsOf(cards, pool.body)

    Slab {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.panel_gpus), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            if (cards.isNotEmpty()) {
                // The same label-and-ratio rhythm as the panel screen's readings, so a count here
                // needs no plural form. It counts what the rows below name, and no more.
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.panel_gpu_claimed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "${cards.count { claims.containsKey(it.rocrIndex) }} / ${cards.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        when {
            cards.isNotEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val dedicated = cards.filter { it.reservedFor != null }
                cards.filter { it.reservedFor == null }.forEach { card -> GpuRow(card, claims[card.rocrIndex]) }
                if (dedicated.isNotEmpty()) {
                    // Below the pool rather than interleaved: a card the ledger has handed to a
                    // service is not one the next thing to run could be given.
                    Text(
                        stringResource(R.string.panel_gpu_dedicated),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    dedicated.forEach { card -> GpuRow(card, claims[card.rocrIndex]) }
                }
            }
            readings.body != null -> EmptyState(stringResource(R.string.panel_gpu_none))
            readings.failure != null -> ErrorState(stringResource(readings.failure.messageRes))
            else -> LoadingState(stringResource(R.string.panel_loading))
        }
        if (readings.stale) {
            Text(
                stringResource(R.string.panel_stale),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
