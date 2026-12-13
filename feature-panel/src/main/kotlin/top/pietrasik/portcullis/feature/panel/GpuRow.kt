package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.feature.panel.models.GpuCard

/**
 * The cards, the unreserved ones first.
 *
 * A card the ledger has handed to a service is not one the next thing to run could be given, so it
 * sits below the pool behind its own caption rather than among the cards a start could claim.
 */
@Composable
internal fun GpuCards(cards: List<GpuCard>, claims: Map<Int, Claim>) {
    val dedicated = cards.filter { it.reservedFor != null }
    cards.filter { it.reservedFor == null }.forEach { GpuRow(it, claims[it.rocrIndex]) }
    if (dedicated.isNotEmpty()) {
        Footnote(stringResource(R.string.panel_gpu_dedicated))
        dedicated.forEach { GpuRow(it, claims[it.rocrIndex]) }
    }
}

/**
 * One card, on whichever screen lists them: how busy, who has it, how much memory is gone and how
 * hot it is running.
 *
 * Two lines a card: give every card a third and the list outgrows the screen.
 */
@Composable
internal fun GpuRow(gpu: GpuCard, claim: Claim?) {
    val state = gpuState(gpu)
    val tone = state.tone()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(gpuLabel(gpu), style = MaterialTheme.typography.titleSmall)
            ClaimText(claim)
            Spacer(Modifier.weight(1f))
            // Heat is the only fault, and it is the number that says so: the temperature is the
            // one reading that turns red. The mem sensor rides along beside the card's own.
            listOfNotNull(gpuTemp(gpu), gpu.tempMemC).takeIf { it.isNotEmpty() }?.let { temps ->
                Text(
                    temps.joinToString(" · ") { degrees(it) },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.alarming) MaterialTheme.colorScheme.error else muted,
                )
            }
            Text(
                gpu.utilPct?.let { "$it%" } ?: DASH,
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Bar(gpu.utilPct?.let { it / 100.0 }, tone, modifier = Modifier.weight(1f))
            Text(
                memory(gpu.vramUsedMib, gpu.vramTotalMib),
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
    }
}

/**
 * The name in the card's own place. Bright when a container is actually holding it, dimmer when it
 * is only reserved for one, and a word when nothing has claimed it.
 */
@Composable
private fun ClaimText(claim: Claim?) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        claim?.name ?: stringResource(R.string.panel_gpu_free),
        style = MaterialTheme.typography.bodySmall,
        color = if (claim?.held == true) MaterialTheme.colorScheme.onSurface else muted,
    )
}

/** Heat is the only fault; a busy card is a card doing its job, so it gets the fire and not the alarm. */
@Composable
internal fun GpuState.tone(): Color = when (this) {
    GpuState.Hot, GpuState.Throttling -> MaterialTheme.colorScheme.error
    GpuState.Working, GpuState.Saturated -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
