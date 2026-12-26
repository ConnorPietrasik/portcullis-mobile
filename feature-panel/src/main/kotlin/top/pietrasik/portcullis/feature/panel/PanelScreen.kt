package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.Folds
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.core.ui.OnScreenEffect
import top.pietrasik.portcullis.core.ui.ReadingState
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.core.ui.rememberFold
import top.pietrasik.portcullis.core.ui.R as UiR
import top.pietrasik.portcullis.feature.panel.models.Disk
import top.pietrasik.portcullis.feature.panel.models.Metrics
import top.pietrasik.portcullis.feature.panel.models.Proc
import top.pietrasik.portcullis.feature.panel.models.UpdateState
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal
import kotlin.math.roundToInt

/** Which half of the sub-app is showing. */
private enum class PanelTab { Stats, Services }

/**
 * The portcullis sub-app: the machine's readings, and the services on it.
 *
 * The tabs are state rather than two nav entries, so back leaves the sub-app instead of hopping
 * between them, and only the open tab is composed — which is what stops the other one polling.
 */
@Composable
fun PanelScreen(
    api: PanelApi,
    folds: Folds,
    cadences: PollCadences,
    onOpenSettings: () -> Unit,
    onSessionGone: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(PanelTab.Stats) }
    // The controls outlive the tab that raises them, so a mutation still in flight when the tab is
    // left keeps them dark on the next visit, and the answer it comes back with stays readable.
    val controls = remember(api) { Controls() }

    ScaffoldScreen(
        title = stringResource(R.string.panel_title),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        actions = {
            IconButton(onClick = onOpenSettings) {
                Icon(
                    painterResource(UiR.drawable.ic_gear),
                    contentDescription = stringResource(R.string.panel_settings),
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
        Tabs(tab) { tab = it }
        when (tab) {
            PanelTab.Stats -> StatsTab(api, folds, cadences, onSessionGone)
            PanelTab.Services -> ServicesTab(api, controls, folds, cadences, onSessionGone)
        }
    }
}

/**
 * The two tabs.
 *
 * [Option] colours the open one, which is the rule every row of choices here follows: lit means
 * chosen, whether the choice is where you are or what the list is ordered by.
 */
@Composable
private fun Tabs(tab: PanelTab, onTab: (PanelTab) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanelTab.entries.forEach { option ->
            Option(
                stringResource(
                    when (option) {
                        PanelTab.Stats -> R.string.panel_tab_stats
                        PanelTab.Services -> R.string.panel_tab_services
                    },
                ),
                option == tab,
            ) { onTab(option) }
        }
    }
}

/**
 * The machine, read-only: the numbers the web Overview shows and no control that could change the
 * server.
 *
 * One slab per endpoint, so an endpoint that is down costs its slab and not the screen. Every slab
 * folds to its title, and a folded one stops polling: the page should not spend the metered link on
 * readings nobody has asked to see.
 */
@Composable
private fun StatsTab(api: PanelApi, folds: Folds, cadences: PollCadences, onSessionGone: () -> Unit) {
    // The machine's two slabs are held here rather than in themselves because they share the
    // poll, and the poll is only worth running while one of them is open.
    var machineOpen by rememberFold(folds, "panel.machine", true)
    var storageOpen by rememberFold(folds, "panel.storage", true)

    val machine = tracedMetrics(api, cadences, machineOpen || storageOpen)
    RefusalEffect(machine.value.poll.failure.isSessionGone, onSessionGone)

    MachineSlab(machine.value, machineOpen) { machineOpen = !machineOpen }
    StorageSlab(machine.value.poll, storageOpen) { storageOpen = !storageOpen }
    UpdateSection(api, folds, cadences, onSessionGone)
    PreviewSection(api, folds, cadences, onSessionGone)
    FleetSection(api, folds, cadences, onSessionGone)
    ProcessesSection(api, folds, cadences, onSessionGone)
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
private fun UpdateSection(api: PanelApi, folds: Folds, cadences: PollCadences, onSessionGone: () -> Unit) {
    Collapsible(folds, "panel.update", R.string.panel_update, api, cadences, PanelPoll.Update, onSessionGone, fetch = { millis -> update(millis) }) { update ->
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
private fun PreviewSection(api: PanelApi, folds: Folds, cadences: PollCadences, onSessionGone: () -> Unit) {
    Collapsible(folds, "panel.preview", R.string.panel_preview, api, cadences, PanelPoll.Preview, onSessionGone, fetch = { millis -> updatePreview(millis) }) { preview ->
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
private fun FleetSection(api: PanelApi, folds: Folds, cadences: PollCadences, onSessionGone: () -> Unit) {
    Collapsible(folds, "panel.fleet", R.string.panel_fleet, api, cadences, PanelPoll.Fleet, onSessionGone, fetch = { millis -> llmSettings(millis) }) { settings ->
        if (settings.fleet.isEmpty()) {
            EmptyState(stringResource(R.string.panel_no_fleet))
        } else {
            settings.active?.let { Reading(stringResource(R.string.panel_fleet_active), it) }
            settings.fleet.forEach { Reading(it.display, it.state) }
        }
    }
}

@Composable
private fun ProcessesSection(api: PanelApi, folds: Folds, cadences: PollCadences, onSessionGone: () -> Unit) {
    // Shut to begin with: that endpoint is the largest body on the screen and the only one worth
    // anything to someone watching it.
    var open by rememberFold(folds, "panel.procs", false)
    var sort by rememberSaveable { mutableStateOf(ProcSort.Cpu) }

    val poll = polled(api, cadences, PanelPoll.Procs, open) { millis -> procs(millis) }
    RefusalEffect(poll.value.failure.isSessionGone, onSessionGone)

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
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Footnote(stringResource(R.string.panel_sort), modifier = Modifier.weight(1f))
        ProcSort.entries.forEach { option ->
            Option(
                stringResource(
                    when (option) {
                        ProcSort.Cpu -> R.string.panel_cpu
                        ProcSort.Memory -> R.string.panel_memory
                    },
                ),
                option == sort,
            ) { onSort(option) }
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
 * An endpoint's poll, held across recompositions and open to a body that arrived some other way.
 *
 * [adopt] is how a mutation's answer reaches the screen: a GPU mutation replies with the pool it has
 * just made, and waiting up to an interval for the next poll to carry the same body would leave the
 * tab a poll behind the button that was pressed.
 */
internal class Polling<T> internal constructor(private val latest: MutableState<Poll<T>>) {
    val value: Poll<T> get() = latest.value

    fun adopt(body: T) {
        latest.value = Poll(body)
    }
}

/**
 * [Polling] for one endpoint, collected while [active] and the app is in the foreground.
 *
 * The collection is not a `collectAsState`, which keys its collection on the flow: a flow built in
 * the composition would be torn down and restarted by its own first result. Leaving composition
 * cancels it, and so the request in flight.
 *
 * [key] is what the endpoint was asked about, for an endpoint whose answer depends on something the
 * screen chooses. A new key starts empty rather than showing the last body under a question it does
 * not answer, and restarts the collection to fetch the one that does.
 */
@Composable
internal fun <T> polled(
    api: PanelApi,
    cadences: PollCadences,
    endpoint: PanelPoll,
    active: Boolean = true,
    key: Any? = null,
    fetch: PanelApi.(Long) -> Flow<Poll<T>>,
): Polling<T> {
    val latest = remember(api, key) { mutableStateOf(Poll<T>()) }
    val millis = cadences.millis(endpoint)
    OnScreenEffect(api, active, key, millis) { if (active) api.fetch(millis).collect { latest.value = it } }
    return remember(latest) { Polling(latest) }
}

/** [polled] for the one endpoint this screen also trends: the bodies ride along with each answer. */
@Composable
private fun tracedMetrics(api: PanelApi, cadences: PollCadences, watching: Boolean): State<Traced> {
    val traced = remember(api) { mutableStateOf(Traced()) }
    val millis = cadences.millis(PanelPoll.Metrics)
    OnScreenEffect(api, watching, millis) {
        if (watching) api.metrics(millis).traced().collect { traced.value = it }
    }
    return traced
}

/** A slab that polls its own endpoint, and so acts on its own refusal. */
@Composable
internal fun <T> Collapsible(
    folds: Folds,
    foldKey: String,
    title: Int,
    api: PanelApi,
    cadences: PollCadences,
    endpoint: PanelPoll,
    onSessionGone: () -> Unit,
    fetch: PanelApi.(Long) -> Flow<Poll<T>>,
    content: @Composable (T) -> Unit,
) {
    var open by rememberFold(folds, foldKey, true)
    val poll = polled(api, cadences, endpoint, open, fetch = fetch)
    RefusalEffect(poll.value.failure.isSessionGone, onSessionGone)
    Section(title, open, { open = !open }, poll.value, content)
}

/**
 * One option in a row of them, lit while it is the chosen one.
 *
 * The colour is decided here and nowhere else, so the tab strip, the sort row and the controls on a
 * row cannot drift apart: a reader reads lit as current.
 */
@Composable
internal fun Option(text: String, chosen: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val colour = when {
        // An explicit colour overrides Material's own disabled tint, so a control that will not
        // answer has to be made to look like it.
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = DisabledAlpha)
        chosen -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    TextButton(onClick = onClick, enabled = enabled) {
        Text(text, color = colour)
    }
}

/**
 * The row every slab is headed by, and the fold's way in when [onClick] is given.
 *
 * The title is the target rather than the slab's, because a body full of controls turns every tap
 * that misses one into a collapse.
 */
@Composable
internal fun Header(title: String, open: Boolean, onClick: (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick == null) {
                    Modifier
                } else {
                    Modifier.clickable(interactionSource = null, indication = ripple()) { onClick() }
                },
            ),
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
 * A yes/no box at the scale of the footnote beside it, with its label.
 *
 * Material's checkbox is an 18dp box in a 40dp target and dwarfs a row of words. [toggleable] keeps
 * the hit area and the checkbox semantics that widget would have had.
 */
@Composable
internal fun Tick(on: Boolean, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .toggleable(value = on, onValueChange = { onClick() }, role = Role.Checkbox, enabled = enabled)
            // No horizontal padding: the tick leads the row and so lines up with the name and the
            // footnote under it. The label and the vertical padding are the whole target.
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // The box carries the state and the word stays one colour: a tick to read, not a second
        // thing on the row that could be taken for the state of something else.
        Box(
            Modifier
                .size(TickSize)
                .clip(RoundedCornerShape(2.dp))
                .background(if (on) accent else Color.Transparent)
                .border(
                    width = 1.dp,
                    color = if (on) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    RoundedCornerShape(2.dp),
                ),
        )
        Footnote(label)
    }
}

/**
 * A titled block carved out of the wall, folded to that title while it is shut. Loading, refused and
 * stale are handled here, once; what is left for the caller is the reading.
 */
@Composable
internal fun <T> Section(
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
internal fun <T> States(poll: Poll<T>, content: @Composable (T) -> Unit) {
    val failure = poll.failure
    val refusal = if (failure != null) stringResource(failure.messageRes) else null
    ReadingState(poll.body, refusal, stringResource(R.string.panel_loading), content)
    if (poll.stale) Footnote(stringResource(R.string.panel_stale))
}

/**
 * Why a call did not do what it was asked, in one line.
 *
 * [refused] is the route's own words about the id inside a 200; [failure] is the call not answering,
 * or the edge answering no. The first is the more specific of the two.
 */
@Composable
internal fun Why(failure: PollFailure?, refused: String? = null) {
    val why = refused?.takeIf(String::isNotBlank)
        ?: failure?.let {
            (it as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                ?: stringResource(it.messageRes)
        }
    why?.let { Footnote(it, Tone.Crit) }
}

/** Which wording a failure gets. The resource id, because the screen owns the words. */
internal val PollFailure.messageRes
    @Composable get() = when {
        isSessionGone -> UiR.string.session_gone
        // panel-api answers 504 of its own accord when an action outlives its budget.
        this is PollFailure.Refused && status == 504 -> R.string.panel_timed_out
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
private const val DisabledAlpha = 0.38f
private val TickSize = 11.dp
internal const val OPEN_MARK = "\u25BE"
internal const val SHUT_MARK = "\u25B8"
private val LOAD_SPANS = listOf("1m", "5m", "15m")
