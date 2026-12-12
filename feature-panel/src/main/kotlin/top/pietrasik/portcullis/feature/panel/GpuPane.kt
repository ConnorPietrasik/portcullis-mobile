package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.ErrorState
import top.pietrasik.portcullis.core.ui.LoadingState
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.feature.panel.models.GpuCard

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
    val readings = polled(api) { metrics(GpuPaneMs) }.value
    val pool = polled(api) { gpus(GpuPaneMs) }.value
    RefusalEffect(readings.failure, onSessionGone)
    RefusalEffect(pool.failure, onSessionGone)

    val cards = readings.body?.gpus.orEmpty()
    val poolClaims = pool.body?.let(::claimsOf).orEmpty()

    // One claim per card: the pool's where it has one, the ledger's where it has not answered or
    // does not list the card. "free" would be a lie on either count.
    fun claimOf(card: GpuCard) = poolClaims[card.rocrIndex] ?: card.reservedFor?.let { Claim(it, held = false) }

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
                        "${cards.count { claimOf(it) != null }} / ${cards.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        when {
            cards.isNotEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val dedicated = cards.filter { it.reservedFor != null }
                cards.filter { it.reservedFor == null }.forEach { card -> GpuRow(card, claimOf(card)) }
                if (dedicated.isNotEmpty()) {
                    // Below the pool rather than interleaved: a card the ledger has handed to a
                    // service is not one the next thing to run could be given.
                    Text(
                        stringResource(R.string.panel_gpu_dedicated),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    dedicated.forEach { card -> GpuRow(card, claimOf(card)) }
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

@Composable
private fun GpuRow(gpu: GpuCard, claim: Claim?) {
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
        // Two lines a card: give every card a third and the list outgrows the screen.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UtilBar(gpu.utilPct?.let { it / 100f }, tone, Modifier.weight(1f))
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
    val text = when (claim) {
        null -> stringResource(R.string.panel_gpu_free)
        else -> claim.name
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (claim?.held == true) MaterialTheme.colorScheme.onSurface else muted,
    )
}

/** The bar is the whole card at a glance: how busy, and whether that is worrying anyone. */
@Composable
private fun UtilBar(fraction: Float?, tone: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)),
    ) {
        if (fraction != null) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(tone),
            )
        }
    }
}

/** Heat is the only fault; a busy card is a card doing its job, so it gets the fire and not the alarm. */
@Composable
private fun GpuState.tone(): Color = when (this) {
    GpuState.Hot, GpuState.Throttling -> MaterialTheme.colorScheme.error
    GpuState.Working, GpuState.Saturated -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * The home screen's glance, not the panel's dashboard: the web Overview's two-second floor is for
 * a screen somebody is watching, and this one is looked at on the way past.
 */
private const val GpuPaneMs = 5_000L
