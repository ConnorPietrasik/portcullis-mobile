package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.ErrorState
import top.pietrasik.portcullis.core.ui.LoadingState
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.feature.panel.models.Container
import top.pietrasik.portcullis.feature.panel.models.GpuCard
import top.pietrasik.portcullis.feature.panel.models.Proc
import top.pietrasik.portcullis.feature.panel.models.UpdateRow
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * The panel's overview, read-only: the numbers the web Overview shows and no control that could
 * change the server.
 *
 * One section per endpoint, each polling on its own, so an endpoint that is down costs its section
 * and not the screen. Processes are the exception: that list is not polled until it is opened,
 * being the largest body and the only one worth anything to someone watching it.
 */
@Composable
fun PanelScreen(api: PanelApi, onSessionGone: () -> Unit) {
    ScaffoldScreen(title = stringResource(R.string.panel_title), scrollable = true) {
        MachineSection(api, onSessionGone)
        UpdateSection(api, onSessionGone)
        PreviewSection(api, onSessionGone)
        ContainersSection(api, onSessionGone)
        FleetSection(api, onSessionGone)
        ProcessesSection(api, onSessionGone)
    }
}

@Composable
private fun MachineSection(api: PanelApi, onSessionGone: () -> Unit) {
    val poll = polled(api) { metrics() }
    Section(stringResource(R.string.panel_machine), poll, onSessionGone) { metrics ->
        Line(stringResource(R.string.panel_host), metrics.host.hostname)
        Line(stringResource(R.string.panel_kernel), metrics.host.kernel)
        Line(
            stringResource(R.string.panel_cpu),
            listOfNotNull(
                metrics.cpu.usagePct?.let { "${percent(it)} of ${metrics.cpu.cores} cores" },
                metrics.cpu.tempC?.let(::degrees),
                metrics.cpu.freqMhz?.let { "${it.setScale(0, RoundingMode.DOWN)} MHz" },
            ).joinToString(" · "),
        )
        Line(stringResource(R.string.panel_memory), memory(metrics.ram.usedMib, metrics.ram.totalMib))
        metrics.swap.totalMib?.takeIf { it > 0 }?.let {
            Line(stringResource(R.string.panel_swap), memory(metrics.swap.usedMib, it))
        }
        Line(stringResource(R.string.panel_load), metrics.load.joinToString(" ") { plain(it) })
        Line(
            stringResource(R.string.panel_network),
            "\u2193 ${bitsPerSecond(metrics.net.rxBitsS)}  \u2191 ${bitsPerSecond(metrics.net.txBitsS)}",
        )
        metrics.sensors.firstOrNull()?.let {
            Line(stringResource(R.string.panel_sensors), "${it.label} ${degrees(it.tempC)}")
        }
        Line(stringResource(R.string.panel_uptime), duration(metrics.uptimeS))
        metrics.disks.forEach { disk ->
            Line(
                disk.mount,
                listOfNotNull(
                    memory(disk.usedMib, disk.totalMib),
                    disk.fstype,
                    disk.tempC?.let(::degrees),
                    disk.error,
                ).joinToString(" · "),
            )
        }
        metrics.gpus.forEach { GpuLine(it) }
    }
}

@Composable
private fun GpuLine(gpu: GpuCard) {
    // A reserved card says who holds it, which is the only part of it that is not a number.
    val label = gpu.reservedFor?.let { "${gpuLabel(gpu)} · $it" } ?: gpuLabel(gpu)
    Line(
        label,
        listOfNotNull(
            gpu.tempEdgeC?.let(::degrees),
            gpu.utilPct?.let { "$it%" },
            gpu.vramUsedMib?.let { memory(it, gpu.vramTotalMib) },
            gpu.powerW?.let { "${plain(it)} W" },
        ).joinToString(" · "),
    )
}

@Composable
private fun UpdateSection(api: PanelApi, onSessionGone: () -> Unit) {
    val poll = polled(api) { update() }
    Section(stringResource(R.string.panel_update), poll, onSessionGone) { update ->
        update.state?.status?.let { Line(stringResource(R.string.panel_update_state), it) }
        update.state?.snapshot?.let { Line(stringResource(R.string.panel_update_snapshot), it) }
        update.services.forEach { row -> ServiceLine(row) }
    }
}

@Composable
private fun ServiceLine(row: UpdateRow) {
    Line(row.service, "${row.state} · ${row.change.name.lowercase()}")
}

@Composable
private fun PreviewSection(api: PanelApi, onSessionGone: () -> Unit) {
    val poll = polled(api) { updatePreview() }
    Section(stringResource(R.string.panel_preview), poll, onSessionGone) { preview ->
        Line(stringResource(R.string.panel_repo_head), preview.cloneHead ?: "-")
        Line(
            stringResource(R.string.panel_ahead),
            preview.gitError
                ?: listOfNotNull(
                    "${preview.commitCount} ${stringResource(R.string.panel_commits)}",
                    preview.dirty.takeIf { it.isNotEmpty() }?.let { "${it.size} ${stringResource(R.string.panel_dirty)}" },
                ).joinToString(" · "),
        )
        preview.changes.forEach { change -> Line(change.name, change.change.name.lowercase()) }
    }
}

@Composable
private fun ContainersSection(api: PanelApi, onSessionGone: () -> Unit) {
    val poll = polled(api) { containers() }
    Section(stringResource(R.string.panel_containers), poll, onSessionGone) { containers ->
        if (containers.containers.isEmpty()) {
            EmptyState(stringResource(R.string.panel_no_containers))
        } else {
            val running = containers.containers.count { it.state.equals("running", ignoreCase = true) }
            Line(stringResource(R.string.panel_running), "$running / ${containers.containers.size}")
            containers.containers.forEach { container -> ContainerLine(container) }
        }
    }
}

@Composable
private fun ContainerLine(container: Container) {
    val private = container.`private`.takeIf { it }?.let { " · ${stringResource(R.string.panel_private)}" }.orEmpty()
    Line(container.name, container.state + " · " + container.image + private)
}

@Composable
private fun FleetSection(api: PanelApi, onSessionGone: () -> Unit) {
    val poll = polled(api) { llmSettings() }
    Section(stringResource(R.string.panel_fleet), poll, onSessionGone) { settings ->
        if (settings.fleet.isEmpty()) {
            EmptyState(stringResource(R.string.panel_no_fleet))
        } else {
            settings.active?.let { Line(stringResource(R.string.panel_fleet_active), it) }
            settings.fleet.forEach { entry -> Line(entry.display, entry.state) }
        }
    }
}

@Composable
private fun ProcessesSection(api: PanelApi, onSessionGone: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }) {
            Text(stringResource(if (open) R.string.panel_procs_hide else R.string.panel_procs_show))
        }
        if (open) ProcessList(api, onSessionGone)
    }
}

@Composable
private fun ProcessList(api: PanelApi, onSessionGone: () -> Unit) {
    val poll = polled(api) { procs() }
    Section(stringResource(R.string.panel_procs), poll, onSessionGone) { procs ->
        if (procs.procs.isEmpty()) {
            EmptyState(stringResource(R.string.panel_no_procs))
        } else {
            val shown = procs.procs.sortedByDescending { it.cpuPct ?: BigDecimal.ZERO }.take(PROCS_SHOWN)
            shown.forEach { ProcLine(it) }
            if (procs.procs.size > shown.size) {
                Text(
                    stringResource(R.string.panel_procs_capped),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ProcLine(proc: Proc) {
    // A process the panel could not read a cpu figure for shows the dash, not a made-up 0%.
    Line(proc.name, "${proc.cpuPct?.let { "${plain(it)}%" } ?: DASH} · ${mib(proc.rssMib)}")
}

/**
 * An endpoint's poll, held across recompositions.
 *
 * `collectAsState` keys its collection on the flow, and every emission recomposes — so a flow
 * built in the composition would be torn down and restarted by its own first result.
 */
@Composable
internal fun <T> polled(api: PanelApi, fetch: PanelApi.() -> Flow<Poll<T>>): State<Poll<T>> =
    remember(api) { api.fetch() }.collectAsState(Poll())

/** A dropped session is not something a retry fixes, so the caller leaves rather than showing a screen that can only say so. */
@Composable
internal fun RefusalEffect(failure: PollFailure?, onSessionGone: () -> Unit) {
    LaunchedEffect(failure) {
        if (failure?.isSessionGone == true) onSessionGone()
    }
}

/**
 * A titled block with its own poll. Loading, refused and stale are handled here, once; what is left
 * for the caller is the reading.
 */
@Composable
private fun <T> Section(
    title: String,
    poll: State<Poll<T>>,
    onSessionGone: () -> Unit,
    content: @Composable (T) -> Unit,
) {
    val state = poll.value
    // Retrying a dropped session is not a thing the app can do, so this leaves rather
    // than showing five screens that can only say so.
    RefusalEffect(state.failure, onSessionGone)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        when {
            state.body != null -> content(state.body)
            state.failure != null -> ErrorState(stringResource(state.failure.messageRes))
            else -> LoadingState(stringResource(R.string.panel_loading))
        }
        if (state.stale) Text(stringResource(R.string.panel_stale), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/** Which wording a failure gets. The resource id, because the screen owns the words. */
internal val PollFailure.messageRes
    @Composable get() = when {
        // The vault still holds a session the edge has dropped, so the way out is to start over.
        isSessionGone -> R.string.panel_session_gone
        this is PollFailure.Refused -> R.string.panel_refused
        else -> R.string.panel_unreachable
    }

private const val PROCS_SHOWN = 10
