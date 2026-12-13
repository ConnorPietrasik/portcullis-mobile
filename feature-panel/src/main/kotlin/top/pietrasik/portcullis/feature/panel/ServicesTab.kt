package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.LoadingState
import top.pietrasik.portcullis.feature.panel.models.ActionResult
import top.pietrasik.portcullis.feature.panel.models.Actions
import top.pietrasik.portcullis.feature.panel.models.Container
import top.pietrasik.portcullis.feature.panel.models.Containers
import top.pietrasik.portcullis.feature.panel.models.GpuInstance
import top.pietrasik.portcullis.feature.panel.models.GpuPool
import top.pietrasik.portcullis.feature.panel.models.GpuPoolCard
import top.pietrasik.portcullis.feature.panel.models.StackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * What is running on the box, and what it is running on: the GPU pool and its instances, then every
 * container the panel manages.
 *
 * The pool answers both GPU sections and the container list answers both of the last two, so each is
 * read once here and stopped when every section reading it is folded shut.
 */
@Composable
internal fun ServicesTab(api: PanelApi, controls: Controls, onSessionGone: () -> Unit) {
    var gpusOpen by rememberSaveable { mutableStateOf(true) }
    var instancesOpen by rememberSaveable { mutableStateOf(true) }
    var containersOpen by rememberSaveable { mutableStateOf(true) }
    var definedOpen by rememberSaveable { mutableStateOf(true) }

    val pool = polled(api, gpusOpen || instancesOpen) { gpus() }
    RefusalEffect(pool.value.failure, onSessionGone)

    val containers = polled(api, containersOpen || definedOpen) { containers() }
    RefusalEffect(containers.value.failure, onSessionGone)

    // Which actions ask before they run is panel-do's answer and not this screen's opinion.
    val registry = polled(api) { actions() }
    RefusalEffect(registry.value.failure, onSessionGone)

    // The controls are held above the tabs, so their busy guard and last outcome outlive a trip
    // away. The polls they consult are attached while this tab is composed, so a mutation's fresh
    // pool lands where the sections read it.
    DisposableEffect(pool, registry, controls) {
        controls.attach(pool, registry)
        onDispose { controls.detach(pool, registry) }
    }
    // A mutation's 401 ends the session the way a poll's does.
    RefusalEffect(controls.failure, onSessionGone)

    GpusSection(api, pool, controls, onSessionGone, gpusOpen) { gpusOpen = !gpusOpen }
    InstancesSection(api, pool, controls, instancesOpen) { instancesOpen = !instancesOpen }
    ContainersSection(api, containers, controls, containersOpen) { containersOpen = !containersOpen }
    DefinedSection(api, containers, controls, onSessionGone, definedOpen) { definedOpen = !definedOpen }

    controls.asking?.let { ask ->
        AlertDialog(
            onDismissRequest = { controls.stopAsking() },
            confirmButton = {
                TextButton(onClick = { controls.confirm() }) { Text(stringResource(R.string.panel_run)) }
            },
            dismissButton = {
                TextButton(onClick = { controls.stopAsking() }) { Text(stringResource(R.string.panel_cancel)) }
            },
            text = { Text(ask.prompt) },
        )
    }
}

/**
 * The tab's controls: one mutation at a time, and the question panel-do says to ask before it.
 *
 * Two applies in flight would race the ledger, and the second's answer would describe the world the
 * first made — so every control on the tab reads [busy] and stays dark while one runs.
 *
 * The controls are held above the tabs, so the guard and the last outcome outlive a trip away:
 * coming back mid-mutation must not unlock them while the first call still runs, nor drop the
 * answer it comes back with. The tab's polls are attached only while it is composed — with no tab
 * on screen a mutation's fresh pool has nowhere to land, and the next poll reads the truth.
 */
internal class Controls {
    /**
     * Mutations outlive the tab: leaving composition must not cancel a POST mid-flight, because the
     * ledger has probably already moved. Nothing cancels this scope — each coroutine ends when its
     * call does, and the next pool poll reconciles whatever it changed.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val running = mutableStateOf(false)
    private val asked = mutableStateOf<Ask?>(null)
    private val answered = mutableStateOf<Answer?>(null)

    /** The tab's live polls, attached while it is composed and detached when it is not. */
    private var pool: Polling<GpuPool>? = null
    private var registry: Polling<Actions>? = null

    fun attach(pool: Polling<GpuPool>, registry: Polling<Actions>) {
        this.pool = pool
        this.registry = registry
    }

    fun detach(pool: Polling<GpuPool>, registry: Polling<Actions>) {
        if (this.pool === pool) this.pool = null
        if (this.registry === registry) this.registry = null
    }

    val busy: Boolean get() = running.value

    /** The question waiting on the dialog, when a flagged control was pressed. */
    val asking: Ask? get() = asked.value

    /** The last mutation's refusal, whichever section raised it. */
    val failure: PollFailure? get() = answered.value?.poll?.failure

    /** What the last mutation raised by [where] came back as, for that section to explain. */
    fun answer(where: Where): Poll<*>? = answered.value?.takeIf { it.where == where }?.poll

    /** Runs a panel-do action now, or once [prompt] has been answered when the registry flags it. */
    fun <T> run(where: Where, privileged: Privileged, prompt: String, call: suspend () -> Poll<T>) {
        if (busy) return
        val go = { launch(where, call) }
        if (registry?.value?.body?.confirms(privileged) ?: true) asked.value = Ask(prompt, go) else go()
    }

    /**
     * Runs a change the ledger makes itself: no subprocess runs, so there is nothing for panel-do's
     * registry to have an opinion about.
     */
    fun ledger(where: Where, call: suspend () -> Poll<*>) {
        if (!busy) launch(where, call)
    }

    fun confirm() {
        val held = asked.value
        asked.value = null
        held?.run?.invoke()
    }

    fun stopAsking() {
        asked.value = null
    }

    private fun launch(where: Where, call: suspend () -> Poll<*>) {
        running.value = true
        answered.value = null
        scope.launch {
            val answer = call()
            running.value = false
            answered.value = Answer(where, answer)
            // A GPU mutation answers with the pool it has just made, which is what the sections read.
            (answer.body as? GpuPool)?.let { pool?.adopt(it) }
        }
    }
}

/** A flagged control waiting on the dialog: what to ask, and what to run once it is answered. */
internal class Ask(val prompt: String, val run: () -> Unit)

/** A mutation's answer, and the section whose control raised it, so the answer lands beside it. */
internal class Answer(val where: Where, val poll: Poll<*>)

/** Which section a mutation was raised from. */
internal enum class Where { Gpus, Instances, Containers, Defined }

/**
 * The cards, and who has each one.
 *
 * Two endpoints, because they answer different questions: `metrics` carries the readings and `gpus`
 * carries the pool, whose holder is the service up right now where `metrics`' reservation is a claim
 * the ledger keeps for a service that has stopped.
 */
@Composable
private fun GpusSection(
    api: PanelApi,
    pool: Polling<GpuPool>,
    controls: Controls,
    onSessionGone: () -> Unit,
    open: Boolean,
    onToggle: () -> Unit,
) {
    val readings = polled(api, open) { metrics(PanelApi.GLANCE_MS) }
    RefusalEffect(readings.value.failure, onSessionGone)

    Section(R.string.panel_gpus, open, onToggle, readings.value) { metrics ->
        val cards = metrics.gpus
        val poolFailure = pool.value.failure
        when {
            cards.isEmpty() -> EmptyState(stringResource(R.string.panel_gpu_none))
            else -> {
                GpuCards(cards, claimsOf(cards, pool.value.body))
                Reservations(api, pool, controls)
                if (pool.value.stale) {
                    Footnote(stringResource(R.string.panel_stale))
                } else if (poolFailure != null) {
                    Footnote(stringResource(poolFailure.messageRes), Tone.Crit)
                }
            }
        }
        Outcome(controls, Where.Gpus)
    }
}

/**
 * The cards the ledger has set aside, and the way to set one aside.
 *
 * A reservation outlives the service it was made for, so it is a claim on a card nobody else may
 * take — worth a control of its own rather than the caption a card row carries.
 */
@Composable
private fun Reservations(api: PanelApi, pool: Polling<GpuPool>, controls: Controls) {
    val view = pool.value.body ?: return
    var reserving by rememberSaveable { mutableStateOf(false) }
    val owners = view.instances.associate { it.name to it.display }

    view.pool.forEach { card ->
        val held = card.reserved ?: return@forEach
        val note = held.note?.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Footnote("${card.index} → ${owners[held.`for`] ?: held.`for`}$note", modifier = Modifier.weight(1f))
            Action(controls, stringResource(R.string.panel_unreserve)) {
                controls.ledger(Where.Gpus) { api.gpuUnreserve(card.index) }
            }
        }
    }
    // A card the owner already runs on can be dedicated to make the claim official, so a full pool
    // is not the end of what can be set aside.
    Action(controls, stringResource(R.string.panel_reserve)) { reserving = true }
    if (reserving) {
        ReservePicker(
            view,
            onPick = { card, service ->
                reserving = false
                controls.ledger(Where.Gpus) { api.gpuReserve(card, service) }
            },
            onDismiss = { reserving = false },
        )
    }
}

/** What each GPU instance wants, what it is actually on, and whether it is up. */
@Composable
private fun InstancesSection(
    api: PanelApi,
    pool: Polling<GpuPool>,
    controls: Controls,
    open: Boolean,
    onToggle: () -> Unit,
) {
    Section(R.string.panel_instances, open, onToggle, pool.value) { view ->
        when {
            view.instances.isEmpty() -> EmptyState(stringResource(R.string.panel_no_instances))
            // Keyed on the name: the picker is remembered by position, and the ledger's order
            // can put a different instance in this row.
            else -> view.instances.forEach { instance ->
                key(instance.name) { InstanceRow(api, view, instance, controls) }
            }
        }
        view.warnings.forEach { Footnote(it, Tone.Warn) }
        Outcome(controls, Where.Instances)
    }
}

@Composable
private fun InstanceRow(api: PanelApi, pool: GpuPool, instance: GpuInstance, controls: Controls) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val askStart = stringResource(R.string.panel_ask_start, instance.display)
    val askStop = stringResource(R.string.panel_ask_stop, instance.display)

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        // The instance is one cell: everything true of it on the left, everything you can do to it
        // on the right, so the controls sit level with the middle of the cell rather than hanging
        // off its last line.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Boot(instance.autostart, enabled = !controls.busy) {
                        controls.ledger(Where.Instances) { api.gpuAutostart(instance.name, !instance.autostart) }
                    }
                    Text(
                        instance.display,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        instance.state,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (instance.running) MaterialTheme.colorScheme.primary else muted,
                    )
                }
                // The cards the ledger has and the ones the running container is pinned to. The two
                // differ when a card has gone elsewhere, which is the one thing here worth colour.
                val resources = LocalResources.current
                val cards =
                    resources.getQuantityString(R.plurals.panel_cards, instance.cardsNeeded, instance.cardsNeeded)
                Footnote(
                    buildString {
                        append("$cards · ")
                        append(instance.assigned?.joinToString(", ") ?: DASH)
                        if (instance.drifted) {
                            append(" → ${stringResource(R.string.panel_holds)} ${instance.holding?.joinToString(", ") ?: DASH}")
                        }
                        if (instance.`private`) append(" · ${stringResource(R.string.panel_private)}")
                    },
                    if (instance.drifted) Tone.Warn else null,
                )
            }
            if (instance.running) {
                Action(controls, stringResource(R.string.panel_stop)) {
                    controls.run(Where.Instances, Privileged.GpuStop, askStop) { api.gpuStop(instance.name) }
                }
            } else {
                Action(controls, stringResource(R.string.panel_start)) {
                    controls.run(Where.Instances, Privileged.GpuApply, askStart) { api.gpuStart(instance.name) }
                }
            }
            Action(controls, stringResource(R.string.panel_pick)) { picking = true }
        }
        if (picking) {
            CardPicker(api, instance, pool.pool, controls) { picking = false }
        }
    }
}

/**
 * Which cards to run an instance on: hand-picked, or left to the pool.
 *
 * The count is not enforced here: a card the instance already has is never fenced, and a set that
 * cannot be completed is the server's to refuse with a reason, not this dialog's to guess at.
 */
@Composable
private fun CardPicker(
    api: PanelApi,
    instance: GpuInstance,
    cards: List<GpuPoolCard>,
    controls: Controls,
    onDismiss: () -> Unit,
) {
    var picked by remember(instance.name) { mutableStateOf(instance.seeded) }
    var auto by remember(instance.name) { mutableStateOf(false) }
    val chosen = picked.sorted().joinToString(",")
    val ask =
        if (auto) stringResource(R.string.panel_ask_relane, instance.display)
        else stringResource(R.string.panel_ask_assign, instance.display, chosen)

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    controls.run(Where.Instances, Privileged.GpuApply, ask) {
                        // `auto` leaves the choice to the pool; that is how the re-lane happens.
                        if (auto) api.gpuAssign(instance.name) else api.gpuAssign(instance.name, chosen)
                    }
                },
                enabled = auto || chosen.isNotEmpty(),
            ) { Text(stringResource(R.string.panel_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.panel_cancel)) } },
        title = { Text(stringResource(R.string.panel_pick_title, instance.display)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // The picker's other answer, and a mode rather than a card: it sits above the grid
                // and takes the grid away with it.
                Option(stringResource(R.string.panel_auto), auto) {
                    auto = !auto
                    if (auto) picked = emptyList()
                }
                if (auto) {
                    Footnote(stringResource(R.string.panel_auto_note))
                } else {
                    cards.chunked(CardsPerRow).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { card ->
                                val on = card.index in picked
                                Option(card.index.toString(), on, enabled = !card.fenced(instance) || on) {
                                    picked = if (on) picked - card.index else picked + card.index
                                }
                            }
                        }
                    }
                    Footnote(stringResource(R.string.panel_picked, picked.size, instance.cardsNeeded))
                }
            }
        },
    )
}

/**
 * Setting a card aside for one instance: which card, and which instance it is for.
 *
 * A card is open to the instance that could own it — a free one, or one the instance already holds
 * or the ledger already reserved for it, so a claim kept for a running instance can be made
 * official. The note the web UI keeps is not asked for here — the ledger's own empty one is what a
 * phone has no reason to invent.
 */
@Composable
private fun ReservePicker(pool: GpuPool, onPick: (Int, String) -> Unit, onDismiss: () -> Unit) {
    var card by remember { mutableStateOf<Int?>(null) }
    var service by remember { mutableStateOf<String?>(null) }
    val owners = pool.instances.associate { it.name to it.display }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { card?.let { c -> service?.let { onPick(c, it) } } },
                enabled = card != null && service != null,
            ) { Text(stringResource(R.string.panel_reserve)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.panel_cancel)) } },
        title = { Text(stringResource(R.string.panel_reserve_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Footnote(stringResource(R.string.panel_card))
                pool.pool.chunked(CardsPerRow).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { choice ->
                            Option(choice.index.toString(), choice.index == card, enabled = choice.reservableFor(service)) {
                                card = choice.index
                            }
                        }
                    }
                }
                Footnote(stringResource(R.string.panel_for_service))
                pool.instances.forEach { instance ->
                    Option(owners[instance.name] ?: instance.name, instance.name == service) {
                        service = instance.name
                        // A card picked before the service, if the service cannot have it.
                        val picked = card?.let { idx -> pool.pool.firstOrNull { it.index == idx } }
                        if (picked != null && !picked.reservableFor(instance.name)) card = null
                    }
                }
            }
        },
    )
}

/** Every container the panel manages, grouped by the category the compose file gives it. */
@Composable
private fun ContainersSection(
    api: PanelApi,
    containers: Polling<Containers>,
    controls: Controls,
    open: Boolean,
    onToggle: () -> Unit,
) {
    Section(R.string.panel_containers, open, onToggle, containers.value) { list ->
        if (list.containers.isEmpty()) {
            EmptyState(stringResource(R.string.panel_no_containers))
        } else {
            byCategory(list.containers) { it.category }.forEach { group ->
                // Keyed on the name: the fold is remembered by position, and a category appearing
                // above another must not hand its fold to that other one.
                key(group.name) {
                    CategoryFold(group.name, group.rows.size, group.rows.count(Container::up)) {
                        group.rows.forEach { ContainerRow(api, it, controls) }
                    }
                }
            }
        }
        Outcome(controls, Where.Containers)
    }
}

@Composable
private fun ContainerRow(api: PanelApi, container: Container, controls: Controls) {
    val private = container.`private`.takeIf { it }?.let { " · ${stringResource(R.string.panel_private)}" }.orEmpty()
    // A gpu-* container is started through the pool rather than by id: its env is fixed at creation,
    // so a raw start would put it back on the cards it was created with.
    val gpu = container.service?.takeIf(::gpuService)
    val askStart = stringResource(R.string.panel_ask_start, container.name)
    val askStop = stringResource(R.string.panel_ask_stop, container.name)
    val askRestart = stringResource(R.string.panel_ask_restart, container.name)
    // The state beside the name and the image under it: an image reference is long enough that on
    // one line it would push the name out of the cell, and the name is the part being read.
    // One cell for the container and its controls beside it, as in the instances above.
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp), modifier = Modifier.weight(1f)) {
            Reading(container.name, container.state)
            Footnote(container.image + private)
        }
        if (container.up) {
            Action(controls, stringResource(R.string.panel_stop)) {
                controls.run(Where.Containers, Privileged.StopContainer, askStop) {
                    api.containerAction(container.id, "stop")
                }
            }
            Action(controls, stringResource(R.string.panel_restart)) {
                controls.run(Where.Containers, Privileged.RestartContainer, askRestart) {
                    api.containerAction(container.id, "restart")
                }
            }
        } else {
            Action(controls, stringResource(R.string.panel_start)) {
                if (gpu != null) {
                    controls.run(Where.Containers, Privileged.GpuApply, askStart) { api.gpuStart(gpu) }
                } else {
                    controls.run(Where.Containers, Privileged.StartContainer, askStart) {
                        api.containerAction(container.id, "start")
                    }
                }
            }
        }
    }
}

/**
 * What the compose file defines and no container is running for: pruned, or left down by an update
 * on purpose.
 */
@Composable
private fun DefinedSection(
    api: PanelApi,
    containers: Polling<Containers>,
    controls: Controls,
    onSessionGone: () -> Unit,
    open: Boolean,
    onToggle: () -> Unit,
) {
    val defined = polled(api, open) { stackServices() }
    RefusalEffect(defined.value.failure, onSessionGone)

    Section(R.string.panel_defined, open, onToggle, defined.value) { services ->
        val running = containers.value.body
        when {
            // Nothing to diff against yet, and a diff against no containers calls every defined
            // service missing.
            running == null -> LoadingState(stringResource(R.string.panel_loading))
            else -> {
                val missing = withoutContainers(services.services, running.containers)
                if (missing.isEmpty()) {
                    EmptyState(stringResource(R.string.panel_no_defined))
                } else {
                    byCategory(missing) { it.category }.forEach { group ->
                        Footnote(group.name)
                        group.rows.forEach { ServiceRow(api, it, controls) }
                    }
                }
                Outcome(controls, Where.Defined)
            }
        }
    }
}

@Composable
private fun ServiceRow(api: PanelApi, service: StackService, controls: Controls) {
    val askCreate = stringResource(R.string.panel_ask_create, service.display)
    // The two lines a container gets as well, and the controls beside them: the name is what is
    // read, and the image under it is what would have to be pulled before it could come up.
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp), modifier = Modifier.weight(1f)) {
            Reading(service.display, service.name)
            Footnote(service.image)
        }
        Action(controls, stringResource(R.string.panel_start)) {
            if (gpuService(service.name)) {
                controls.run(Where.Defined, Privileged.GpuApply, askCreate) { api.gpuStart(service.name) }
            } else {
                controls.run(Where.Defined, Privileged.StartService, askCreate) {
                    api.runAction("start-service", service.name)
                }
            }
        }
    }
}

/**
 * The boot tick: an on/off box at the scale of the footnote beside it.
 *
 * Material's checkbox is an 18dp box in a 40dp target and dwarfs a row of words. [toggleable] keeps
 * the hit area and the checkbox semantics that widget would have had.
 */
@Composable
private fun Boot(on: Boolean, enabled: Boolean, onClick: () -> Unit) {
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
        Footnote(stringResource(R.string.panel_boot))
    }
}

/** A category inside a section, folded: a long one shuts without shutting the rest. */
@Composable
private fun CategoryFold(name: String, total: Int, up: Int, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(true) }
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = { open = !open }),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                name,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f, fill = false),
            )
            Footnote("$up / $total ${stringResource(R.string.panel_running)}")
            Text(
                if (open) OPEN_MARK else SHUT_MARK,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open) content()
    }
}

/**
 * One control on a row: dark while the tab has a mutation in flight, since only one runs at a time.
 *
 * The lit-and-dim rule is [Option]'s, which the tab strip and the sort row already follow.
 */
@Composable
private fun Action(controls: Controls, text: String, onClick: () -> Unit) {
    Option(text, chosen = false, enabled = !controls.busy, onClick = onClick)
}

/**
 * What the last mutation from [where] came back saying.
 *
 * The panel's own words where it has them: the action's stderr when the generic route answers 200
 * with `ok: false`, and the refusal's detail when the action ran and failed.
 */
@Composable
private fun Outcome(controls: Controls, where: Where) {
    val answer = controls.answer(where) ?: return
    val failed = (answer.body as? ActionResult)?.takeUnless { it.ok }
    val text = when {
        failed != null -> failed.stderr.lineSequence().lastOrNull(String::isNotBlank)?.trim()
            ?: stringResource(R.string.panel_action_failed)
        answer.failure != null ->
            (answer.failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                ?: stringResource(answer.failure.messageRes)
        else -> null
    }
    text?.let { Footnote(it, Tone.Crit) }
}

private val Container.up: Boolean
    get() = state.equals("running", ignoreCase = true)

private const val CardsPerRow = 4
private val TickSize = 11.dp