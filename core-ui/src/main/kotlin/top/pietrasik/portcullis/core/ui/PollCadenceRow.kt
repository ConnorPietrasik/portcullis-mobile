package top.pietrasik.portcullis.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.network.Metering
import top.pietrasik.portcullis.core.network.POLL_CHOICES
import top.pietrasik.portcullis.core.network.PollCadence

internal fun pollIntervalLabel(millis: Long): String = when {
    millis % 60_000L == 0L -> "${millis / 60_000L} min"
    millis % 1_000L == 0L -> "${millis / 1_000L} s"
    else -> "$millis ms"
}

@Composable
fun PollCadenceRow(
    label: String,
    cadence: PollCadence,
    live: Metering,
    modifier: Modifier = Modifier,
    onPick: (PollCadence) -> Unit,
) {
    var picking by remember { mutableStateOf<Metering?>(null) }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PollIntervalChoice(
                link = Metering.Unmetered,
                millis = cadence.wifi,
                live = live,
                onPick = { picking = Metering.Unmetered },
            )
            PollIntervalChoice(
                link = Metering.Metered,
                millis = cadence.cellular,
                live = live,
                onPick = { picking = Metering.Metered },
            )
        }
    }

    val chosen = picking
    if (chosen != null) {
        IntervalChoices(
            link = chosen,
            chosen = cadence.millis(chosen),
            onPick = { millis ->
                onPick(
                    when (chosen) {
                        Metering.Unmetered -> cadence.copy(wifi = millis)
                        Metering.Metered -> cadence.copy(cellular = millis)
                    },
                )
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun PollIntervalChoice(
    link: Metering,
    millis: Long,
    live: Metering,
    onPick: () -> Unit,
) {
    val name = stringResource(
        if (link == Metering.Unmetered) R.string.poll_cadence_wifi else R.string.poll_cadence_cellular,
    )
    val colour = if (live == link) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    TextButton(onClick = onPick) {
        Column(horizontalAlignment = Alignment.Start) {
            Text(name, style = MaterialTheme.typography.labelSmall, color = colour)
            Text(
                pollIntervalLabel(millis),
                style = MaterialTheme.typography.bodyMedium,
                color = colour,
            )
        }
    }
}

@Composable
private fun IntervalChoices(
    link: Metering,
    chosen: Long,
    onPick: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val name = stringResource(
        if (link == Metering.Unmetered) R.string.poll_cadence_wifi else R.string.poll_cadence_cellular,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.poll_cadence_title, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                POLL_CHOICES.forEach { millis ->
                    TextButton(onClick = { onPick(millis) }) {
                        Text(
                            pollIntervalLabel(millis),
                            color = if (millis == chosen) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {},
    )
}

@Composable
fun PollCadenceFootnote(live: Metering, modifier: Modifier = Modifier) {
    val text = stringResource(
        if (live == Metering.Unmetered) R.string.poll_cadence_on_wifi else R.string.poll_cadence_on_cellular,
    )
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}
