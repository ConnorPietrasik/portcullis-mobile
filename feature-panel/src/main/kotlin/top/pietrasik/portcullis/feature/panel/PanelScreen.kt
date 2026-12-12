package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.ErrorState
import top.pietrasik.portcullis.core.ui.LoadingState
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.panel.models.Container
import top.pietrasik.portcullis.feature.panel.models.Disk
import top.pietrasik.portcullis.feature.panel.models.Metrics
import top.pietrasik.portcullis.feature.panel.models.Proc
import top.pietrasik.portcullis.feature.panel.models.UpdateState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.math.BigDecimal
import kotlin.math.roundToInt

/**
 * The panel's overview, read-only: the numbers the web Overview shows and no control that could
 * change the server.
 *
 * One slab per endpoint, so an endpoint that is down costs its slab and not the screen. Every slab
 * folds to its title, and a folded one stops polling: the page should not spend the metered link on
 * readings nobody has asked to see.
 */
@Composable
fun PanelScreen(api: PanelApi, onSessionGone: () -> Unit) {
    // The machine's three slabs are held here rather than in themselves because they share the
    // poll, and the poll is only worth running while one of them is open.
    var machineOpen by rememberSaveable { mutableStateOf(true) }
    var gpusOpen by rememberSaveable { mutableStateOf(true) }
    var storageOpen by rememberSaveable { mutableStateOf(true) }

    val machine = tracedMetrics(api, machineOpen || gpusOpen || storageOpen)
    RefusalEffect(machine.value.poll.failure, onSessionGone)

    ScaffoldScreen(
        title = stringResource(R.string.panel_title),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
    ) {
        MachineSlab(machine.value, machineOpen) { machineOpen = !machineOpen }
        GpusSlab(api, machine.value.poll, onSessionGone, gpusOpen) { gpusOpen = !gpusOpen }
        StorageSlab(machine.value.poll, storageOpen) { storageOpen = !storageOpen }
        UpdateSection(api, onSessionGone)
        PreviewSection(api, onSessionGone)
        ContainersSection(api, onSessionGone)
        FleetSection(api, onSessionGone)
        ProcessesSection(api, onSessionGone)
    }
}

// ─────────────────────────── the machine, from one poll ───────────────────────────

@Composable
private fun MachineSlab(traced: Traced, open: Boolean, onToggle: () -> Unit) {
    Section(R.string.panel_machine, open, onToggle, traced.poll) { metrics ->
        Host(metrics)
        Cpu(metrics, traced)
        Load(metrics)
        Memory(metrics)
        metrics.swap.totalMib?.takeIf { it > 0 }?.let { Swap(metrics) }
        Network(metrics, traced)
        HottestSensor(metrics)
    }
}

@Composable
private fun Host(metrics: Metrics) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(metrics.host.hostname, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            Footnote(stringResource(R.string.panel_up, duration(metrics.uptimeS)))
        }
        shortCpu(metrics.cpu.model).takeIf(String::isNotBlank)?.let { Footnote(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(stringResource(R.string.panel_cores, metrics.cpu.cores))
            Chip(metrics.host.kernel, Modifier.weight(1f, fill = false))
        }
    }
}

/** What the box is doing, and the heat it costs for doing it. */
@Composable
private fun Cpu(metrics: Metrics, traced: Traced) {
    val use = metrics.cpu.usagePct?.toDouble()
    val temp = metrics.cpu.tempC?.toDouble()
    val temps = traced.series { it.cpu.tempC?.toDouble() }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Gauge(
            label = stringResource(R.string.panel_cpu),
            value = percent(metrics.cpu.usagePct),
            tone = Levels.cpuUse.tone(use),
            // No trace: the bar is the level, and a percentage scaled to its own hundred leaves an
            // idle box a flat rule at the bottom of it.
            level = Level(use?.let { it / 100.0 }, Levels.cpuUse),
            footnote = metrics.cpu.freqMhz?.let(::gigahertz),
        )
        Gauge(
            label = stringResource(R.string.panel_cpu_temp),
            value = degrees(metrics.cpu.tempC),
            tone = Levels.cpuTemp.tone(temp),
            level = Level(
                trace = temps,
                axis = axisOf(temps, CPU_TEMP_FLOOR, Levels.cpuTemp.peak),
                mark = Levels.cpuTemp.warnAt().toDouble(),
            ),
            footnote = stringResource(R.string.panel_alarms_at, degrees(Levels.cpuTemp.warnAt())),
        )
    }
}

/** A load average means nothing without the box it came from, so it is read against the thread count. */
@Composable
private fun Load(metrics: Metrics) {
    val cores = metrics.cpu.cores
    val perCore = { load: BigDecimal? -> load?.takeIf { cores > 0 }?.let { it.toDouble() / cores } }
    val first = perCore(metrics.load.firstOrNull())
    val tone = Levels.loadPerCore.tone(first)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Reading(
            stringResource(R.string.panel_load),
            listOfNotNull(
                metrics.load.firstOrNull()?.let(::plain),
                cores.takeIf { it > 0 }?.let { stringResource(R.string.panel_cores, it) },
            ).joinToString(" / "),
            tone,
        )
        // The three averages are one reading seen at three distances, so they sit under it together
        // rather than as three more numbers.
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LOAD_SPANS.forEachIndexed { i, span ->
                val value = perCore(metrics.load.getOrNull(i))
                if (value != null) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Footnote(span)
                        Bar(value, Levels.loadPerCore.tone(value).tint(), Levels.loadPerCore)
                    }
                }
            }
        }
        listOfNotNull(
            metrics.cpu.procsRunning?.let { stringResource(R.string.panel_runnable, it) },
            metrics.cpu.procsBlocked?.takeIf { it > 0 }?.let { stringResource(R.string.panel_on_io, it) },
        ).joinToString(" · ").ifEmpty { null }?.let { Footnote(it) }
    }
}

@Composable
private fun Memory(metrics: Metrics) {
    val total = metrics.ram.totalMib?.takeIf { it > 0 }
    val fraction = metrics.ram.usedMib?.let { used -> total?.let { used.toDouble() / it } }
    Gauge(
        label = stringResource(R.string.panel_memory),
        value = memory(metrics.ram.usedMib, metrics.ram.totalMib),
        tone = Levels.ram.tone(fraction),
        level = Level(fraction, Levels.ram),
        footnote = listOfNotNull(
            fraction?.let { "${(it * 100).roundToInt()}% ${stringResource(R.string.panel_used)}" },
            metrics.ram.cacheMib?.let { "${stringResource(R.string.panel_cache)} ${mib(it)}" },
        ).joinToString(" · ").ifEmpty { null },
    )
}

@Composable
private fun Swap(metrics: Metrics) {
    val total = metrics.swap.totalMib?.takeIf { it > 0 }
    val fraction = metrics.swap.usedMib?.let { used -> total?.let { used.toDouble() / it } }
    Gauge(
        label = stringResource(R.string.panel_swap),
        value = memory(metrics.swap.usedMib, metrics.swap.totalMib),
        tone = Levels.swap.tone(fraction),
        level = Level(fraction, Levels.swap),
    )
}

/** Both directions on one scale, so a download and the upload answering it stay comparable. */
@Composable
private fun Network(metrics: Metrics, traced: Traced) {
    val rx = traced.series { it.net.rxBitsS?.toDouble() }
    val tx = traced.series { it.net.txBitsS?.toDouble() }
    val axis = axisOf(rx + tx)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Reading(
            stringResource(R.string.panel_network),
            "↓ ${bitsPerSecond(metrics.net.rxBitsS)}  ↑ ${bitsPerSecond(metrics.net.txBitsS)}",
        )
        Sparkline(rx, MaterialTheme.colorScheme.primary, axis)
        Sparkline(tx, MaterialTheme.colorScheme.onSurfaceVariant, axis, fill = false)
        // Two names, because the rest are the same card's second port and a phone has no width for
        // a list of them.
        metrics.net.ifaces?.take(2)?.joinToString(" ")?.takeIf(String::isNotBlank)?.let { Footnote(it) }
    }
}

/** The one sensor reading worth a phone's attention: the hottest chip the board will admit to. */
@Composable
private fun HottestSensor(metrics: Metrics) {
    metrics.sensors.maxByOrNull { it.tempC }?.let {
        Footnote("${stringResource(R.string.panel_hottest)} ${it.label} ${degrees(it.tempC)}")
    }
}

@Composable
private fun GpusSlab(
    api: PanelApi,
    poll: Poll<Metrics>,
    onSessionGone: () -> Unit,
    open: Boolean,
    onToggle: () -> Unit,
) {
    // The pool says who holds a card *now*. The readings' `reserved_for` is the ledger's claim,
    // which outlives the service it was given to, so on its own every busy card reads as free.
    val pool = polled(api, open) { gpus() }
    RefusalEffect(pool.value.failure, onSessionGone)

    Section(R.string.panel_gpus, open, onToggle, poll) { metrics ->
        val cards = metrics.gpus
        val claims = claimsOf(cards, pool.value.body)
        val poolFailure = pool.value.failure
        when {
            cards.isEmpty() -> EmptyState(stringResource(R.string.panel_gpu_none))
            else -> {
                // The reserved cards sit below the pool rather than among it: a card the ledger has
                // handed to a service is not one the next thing to run could be given.
                val dedicated = cards.filter { it.reservedFor != null }
                cards.filter { it.reservedFor == null }.forEach { GpuRow(it, claims[it.rocrIndex]) }
                if (dedicated.isNotEmpty()) {
                    Footnote(stringResource(R.string.panel_gpu_dedicated))
                    dedicated.forEach { GpuRow(it, claims[it.rocrIndex]) }
                }
                if (pool.value.stale) {
                    Footnote(stringResource(R.string.panel_stale))
                } else if (poolFailure != null) {
                    Footnote(stringResource(poolFailure.messageRes), Tone.Crit)
                }
            }
        }
    }
}

@Composable
private fun StorageSlab(poll: Poll<Metrics>, open: Boolean, onToggle: () -> Unit) {
    Section(R.string.panel_storage, open, onToggle, poll) { metrics ->
        if (metrics.disks.isEmpty()) {
            EmptyState(stringResource(R.string.panel_no_storage))
        } else {
            metrics.disks.forEach { DiskRow(it) }
        }
    }
}

@Composable
private fun DiskRow(disk: Disk) {
    val total = disk.totalMib?.takeIf { it > 0 }
    val fraction = disk.usedMib?.let { used -> total?.let { used.toDouble() / it } }
    val tone = Levels.disk.tone(fraction)
    if (disk.error != null) {
        // A mount statvfs cannot read reports the filesystem containing it, so every figure beside
        // that error would be a reading of somewhere else.
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Reading(disk.mount, stringResource(R.string.panel_broken), Tone.Crit)
            Footnote(disk.error, Tone.Crit)
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Reading(disk.mount, memory(disk.usedMib, disk.totalMib), tone)
        Bar(fraction, tone.tint(), Levels.disk)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Footnote(
                listOfNotNull(disk.fstype, disk.device).filter(String::isNotBlank).joinToString(" · ")
                    .ifEmpty { DASH },
                modifier = Modifier.weight(1f),
            )
            disk.tempC?.let { Footnote(degrees(it), Levels.diskTemp.tone(it.toDouble())) }
        }
        // A mount that reports no counters has nothing to say here, and a row of dashes is not a
        // reading.
        if (disk.readBytesS != null || disk.writeBytesS != null) {
            Footnote("↓ ${bytesPerSecond(disk.readBytesS)}  ↑ ${bytesPerSecond(disk.writeBytesS)}")
        }
    }
}

// ─────────────────────────── the endpoints with slabs of their own ───────────────────────────

@Composable
private fun UpdateSection(api: PanelApi, onSessionGone: () -> Unit) {
    Collapsible(R.string.panel_update, api, onSessionGone, fetch = { update() }) { update ->
        update.state?.snapshot?.let {
            Reading(stringResource(R.string.panel_update_last), updateTimestamp(it))
        }
        update.state?.let { state ->
            state.status?.let {
                Reading(stringResource(R.string.panel_update_state), it, statusTone(state))
            }
        }
        update.services.forEach { row ->
            Reading(row.service, "${row.state} · ${row.change.name.lowercase()}", changeTone(row.change.name))
        }
    }
}

@Composable
private fun PreviewSection(api: PanelApi, onSessionGone: () -> Unit) {
    Collapsible(R.string.panel_preview, api, onSessionGone, fetch = { updatePreview() }) { preview ->
        Reading(stringResource(R.string.panel_repo_head), preview.cloneHead ?: DASH)
        Reading(
            stringResource(R.string.panel_ahead),
            preview.gitError
                ?: listOfNotNull(
                    "${preview.commitCount} ${stringResource(R.string.panel_commits)}",
                    preview.dirty.takeIf { it.isNotEmpty() }?.let { "${it.size} ${stringResource(R.string.panel_dirty)}" },
                ).joinToString(" · "),
            tone = if (preview.gitError != null) Tone.Crit else null,
        )
        preview.changes.forEach { change ->
            Reading(change.name, change.change.name.lowercase(), changeTone(change.change.name))
        }
    }
}

@Composable
private fun ContainersSection(api: PanelApi, onSessionGone: () -> Unit) {
    Collapsible(R.string.panel_containers, api, onSessionGone, fetch = { containers() }) { containers ->
        if (containers.containers.isEmpty()) {
            EmptyState(stringResource(R.string.panel_no_containers))
        } else {
            val running = containers.containers.count { it.state.equals("running", ignoreCase = true) }
            Reading(stringResource(R.string.panel_running), "$running / ${containers.containers.size}")
            containers.containers.forEach { ContainerRow(it) }
        }
    }
}

@Composable
private fun ContainerRow(container: Container) {
    val private = container.`private`.takeIf { it }?.let { " · ${stringResource(R.string.panel_private)}" }.orEmpty()
    // The state beside the name and the image under it: an image reference is long enough that on
    // one line it would push the name out of the row, and the name is the part being read.
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Reading(container.name, container.state)
        Footnote(container.image + private)
    }
}

@Composable
private fun FleetSection(api: PanelApi, onSessionGone: () -> Unit) {
    Collapsible(R.string.panel_fleet, api, onSessionGone, fetch = { llmSettings() }) { settings ->
        if (settings.fleet.isEmpty()) {
            EmptyState(stringResource(R.string.panel_no_fleet))
        } else {
            settings.active?.let { Reading(stringResource(R.string.panel_fleet_active), it) }
            settings.fleet.forEach { Reading(it.display, it.state) }
        }
    }
}

@Composable
private fun ProcessesSection(api: PanelApi, onSessionGone: () -> Unit) {
    // Shut to begin with: that endpoint is the largest body on the screen and the only one worth
    // anything to someone watching it.
    var open by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(ProcSort.Cpu) }

    val poll = polled(api, open) { procs() }
    RefusalEffect(poll.value.failure, onSessionGone)

    Slab(onClick = { open = !open }) {
        Header(stringResource(R.string.panel_procs), open)
        if (open) {
            SortRow(sort) { sort = it }
            States(poll.value) { procs ->
                val shown = busiest(procs.procs, sort)
                if (shown.isEmpty()) {
                    EmptyState(stringResource(R.string.panel_no_procs))
                } else {
                    shown.forEach { ProcRow(it) }
                    if (procs.procs.size > shown.size) Footnote(stringResource(R.string.panel_procs_capped))
                }
            }
        }
    }
}

/** Which figure orders the list. Both read biggest-first, so there is nothing else to choose. */
@Composable
private fun SortRow(sort: ProcSort, onSort: (ProcSort) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Footnote(stringResource(R.string.panel_sort), modifier = Modifier.weight(1f))
        ProcSort.entries.forEach { option ->
            TextButton(onClick = { onSort(option) }) {
                Text(
                    stringResource(
                        when (option) {
                            ProcSort.Cpu -> R.string.panel_cpu
                            ProcSort.Memory -> R.string.panel_memory
                        },
                    ),
                    // Fire is the colour of a thing that can be tapped, so it goes on the option
                    // that is not chosen: the chosen one is already the order the list is in.
                    color = if (option == sort) muted else MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** A process the panel could not read a cpu figure for shows the dash, not a made-up 0%. */
@Composable
private fun ProcRow(proc: Proc) {
    Reading(proc.name, "${proc.cpuPct?.let { "${plain(it)}%" } ?: DASH} · ${mib(proc.rssMib)}")
}

// ─────────────────────────── the frame ───────────────────────────

/**
 * An endpoint's poll, held across recompositions.
 *
 * `collectAsState` keys its collection on the flow, and every emission recomposes — so a flow
 * built in the composition would be torn down and restarted by its own first result.
 */
@Composable
internal fun <T> polled(api: PanelApi, active: Boolean = true, fetch: PanelApi.() -> Flow<Poll<T>>): State<Poll<T>> =
    remember(api, active) { if (active) api.fetch() else emptyFlow() }.collectAsState(Poll())

/** [polled] for the one endpoint this screen also trends: the bodies ride along with each answer. */
@Composable
private fun tracedMetrics(api: PanelApi, watching: Boolean): State<Traced> =
    remember(api, watching) { if (watching) api.metrics().traced() else emptyFlow() }
        .collectAsState(Traced())

/** A dropped session is not something a retry fixes, so the caller leaves rather than showing a screen that can only say so. */
@Composable
internal fun RefusalEffect(failure: PollFailure?, onSessionGone: () -> Unit) {
    LaunchedEffect(failure) {
        if (failure?.isSessionGone == true) onSessionGone()
    }
}

/** A slab that polls its own endpoint, and so acts on its own refusal. */
@Composable
private fun <T> Collapsible(
    title: Int,
    api: PanelApi,
    onSessionGone: () -> Unit,
    fetch: PanelApi.() -> Flow<Poll<T>>,
    content: @Composable (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(true) }
    val poll = polled(api, open, fetch)
    RefusalEffect(poll.value.failure, onSessionGone)
    Section(title, open, { open = !open }, poll.value, content)
}

/** The row every slab is headed by. */
@Composable
private fun Header(title: String, open: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(
            if (open) OPEN_MARK else SHUT_MARK,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A titled block carved out of the wall, folded to that title while it is shut. Loading, refused and
 * stale are handled here, once; what is left for the caller is the reading.
 */
@Composable
private fun <T> Section(
    title: Int,
    open: Boolean,
    onToggle: () -> Unit,
    poll: Poll<T>,
    content: @Composable (T) -> Unit,
) {
    Slab(onClick = onToggle) {
        Header(stringResource(title), open)
        if (open) States(poll, content)
    }
}

/** What a poll shows before it has answered: the reading, the refusal, or the wait for it. */
@Composable
private fun <T> States(poll: Poll<T>, content: @Composable (T) -> Unit) {
    when {
        poll.body != null -> content(poll.body)
        poll.failure != null -> ErrorState(stringResource(poll.failure.messageRes))
        else -> LoadingState(stringResource(R.string.panel_loading))
    }
    if (poll.stale) Footnote(stringResource(R.string.panel_stale))
}

/** Which wording a failure gets. The resource id, because the screen owns the words. */
internal val PollFailure.messageRes
    @Composable get() = when {
        // The vault still holds a session the edge has dropped, so the way out is to start over.
        isSessionGone -> R.string.panel_session_gone
        this is PollFailure.Refused -> R.string.panel_refused
        else -> R.string.panel_unreachable
    }

/** The web's badges for a change: only a major line change or a removal is worth colour. Spelled the same in both generated enums. */
private fun changeTone(change: String): Tone? = when (change.lowercase()) {
    "major" -> Tone.Crit
    "removed", "changed" -> Tone.Warn
    else -> null
}

private fun statusTone(state: UpdateState): Tone? {
    val status = state.status?.lowercase() ?: return null
    return when {
        // In progress carrying a failure is the dead run whose auto-rollback was partial; a live
        // run never carries the field.
        state.failure != null && status == "in-progress" -> Tone.Crit
        status == "in-progress" -> Tone.Warn
        status == "failed" || status == "rolled-back" || status == "partially-rolled-back" -> Tone.Crit
        else -> null
    }
}

private const val CPU_TEMP_FLOOR = 20.0
private const val OPEN_MARK = "\u25BE"
private const val SHUT_MARK = "\u25B8"
private val LOAD_SPANS = listOf("1m", "5m", "15m")
