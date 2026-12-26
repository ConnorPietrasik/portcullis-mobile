package top.pietrasik.portcullis.feature.panel

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import kotlin.math.abs
import kotlin.math.round
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.panel.models.GenJob
import top.pietrasik.portcullis.feature.panel.models.GenJobBody
import top.pietrasik.portcullis.feature.panel.models.GenModelInfo
import top.pietrasik.portcullis.feature.panel.models.GenOverview
import top.pietrasik.portcullis.feature.panel.models.GenRowModel
import top.pietrasik.portcullis.feature.panel.models.GenSlot
import top.pietrasik.portcullis.feature.panel.models.GenSweepBody
import top.pietrasik.portcullis.feature.panel.models.GenSweepResults

/**
 * The composer: a prompt and a frame, queued as a job.
 *
 * Its own page for the reason [GenSettingsScreen] has one — a phone has no room for a form in a
 * fold — and it reads the overview rather than `GET /gen/settings`, the body the gen screen was
 * already reading, so a tick costs headers.
 *
 * Text plus pictures plus clips: an image model reads the pictures as an edit's sources, a video
 * model conditions on them — a v2v on the clips it re-renders. A mask rides only where create would
 * take one, an image edit's first picture.
 */
@Composable
fun GenComposeScreen(
    api: PanelApi,
    images: ImageLoader,
    cadences: PollCadences,
    onSessionGone: () -> Unit,
) {
    // Above the screen because the painter is raised over the composer, not inside it. The draft
    // outliving the controls that raise it is the point: queueing the same prompt twice is a thing
    // to want.
    val draft = rememberSaveable(api, stateSaver = DraftSaver) { mutableStateOf(Draft()) }
    val attachments = remember { Attachments() }
    val clips = remember { Clips() }
    val painting = remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        ScaffoldScreen(
            title = stringResource(R.string.gen_compose),
            scrollable = true,
            backdrop = { StoneWall(Modifier.matchParentSize()) },
        ) {
            val overview = polled(api, cadences, PanelPoll.GenFleet) { millis -> gen(millis) }
            RefusalEffect(overview.value.failure.isSessionGone, onSessionGone)

            val send = remember(api) { Send() }
            RefusalEffect(send.failure.isSessionGone, onSessionGone)

            States(overview.value) { view ->
                val model = resolveModel(view, draft.value.model)
                if (model == null) {
                    EmptyState(stringResource(R.string.gen_settings_no_models))
                } else {
                    val info = view.models.getValue(model)
                    val video = info.kind == GenModelInfo.Kind.video
                    val mode = modeOf(draft.value.mode)
                    // A video's body rides whatever the row holds, so the gate under the mode and
                    // the queue see the same media.
                    val attached = if (takesPictures(info, mode) || video) attachments.items else emptyList()
                    val aboard = if (video) clips.items else emptyList()
                    val pictures = attached.map { it.dataUrl }
                    val sources = aboard.map { it.dataUrl }
                    Slab(Modifier.fillMaxWidth()) {
                        ModelRow(view, model, draft, attached.isNotEmpty() || aboard.isNotEmpty())
                        OutlinedTextField(
                            value = draft.value.prompt,
                            onValueChange = { draft.value = draft.value.copy(prompt = it) },
                            label = { Text(stringResource(R.string.gen_compose_prompt)) },
                        )
                        if (negativeOn(view, model)) {
                            OutlinedTextField(
                                value = draft.value.negative,
                                onValueChange = { draft.value = draft.value.copy(negative = it) },
                                label = { Text(stringResource(R.string.gen_compose_negative)) },
                            )
                        }
                        TagField(draft)
                        if (takesPictures(info, mode) || attachments.items.isNotEmpty()) {
                            Pictures(info, attachments, images, onPaint = { painting.value = true })
                        }
                        if (video) {
                            Conditioning(draft)
                            ModeGate(mode, attachments.items.size, aboard.size)
                        }
                        if (video && (mode.clips.last > 0 || clips.items.isNotEmpty())) ClipsRow(clips, clipCapFor(info))
                        Frames(
                            view, model, draft,
                            attached.firstOrNull(), attachments.mask.takeIf { takesMasks(info) },
                            aboard.firstOrNull(),
                        )
                        Enhance(view, model, draft, pictures.isNotEmpty(), mode)
                        Autotag(view, model, draft)
                        Keep(draft)
                    }
                    SendRow(
                        api = api,
                        send = send,
                        draft = draft,
                        body = bodyFor(view, draft.value, pictures, attachments.mask?.dataUrl, sources),
                        sweep = sweepFor(view, draft.value, pictures, sources),
                    )
                }
            }
        }

        attachments.items.firstOrNull()?.let { first ->
            if (painting.value) {
                MaskPainter(
                    source = first.picture,
                    attached = attachments.mask,
                    onClose = { painting.value = false },
                    onApply = { mask ->
                        attachments.setMask(mask)
                        painting.value = false
                        maskFrame(draft.value.size, mask.width, mask.height)
                            ?.let { own -> draft.value = draft.value.copy(size = own) }
                    },
                )
            }
        }
    }
}

/**
 * The model to queue on, and the picker for another.
 *
 * The sweep is one of the picker's answers because it answers the same question — which model this
 * prompt goes to. [Draft.model] rides along under it and prices the frame every model is sent, so the
 * picker still lists the fleet as well.
 */
@Composable
private fun ModelRow(view: GenOverview, model: String, draft: MutableState<Draft>, media: Boolean) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val image = view.models.count { it.value.kind == GenModelInfo.Kind.image }
    val sweeping = draft.value.sweep

    ValueRow(
        stringResource(R.string.gen_compose_model),
        if (sweeping) stringResource(R.string.gen_compose_sweep_value, image, shotsOf(draft.value.shots)) else model,
    ) { picking = true }

    // The count is the sweep's own, so it sits with the answer rather than down by the queue.
    if (sweeping && !media) {
        NumberField(R.string.gen_compose_shots, draft.value.shots, KeyboardType.Number) {
            draft.value = draft.value.copy(shots = it)
        }
        // Unlike a seed or a length, blank is not the route's default here: it wants a count, so an
        // emptied field says so rather than leaving the queue dark without a reason.
        if (!shotsTyped(draft.value.shots)) {
            Footnote(stringResource(R.string.gen_compose_shots_gate), Tone.Crit)
        }
    } else if (sweeping) {
        Footnote(stringResource(R.string.gen_compose_sweep_needs_text), Tone.Warn)
    }

    if (picking) {
        val options = buildList {
            // Offered only where there is something to sweep: the fleet's image models.
            if (imageModel(view) != null) add(stringResource(R.string.gen_compose_model_sweep) to SWEEP)
            view.models.toSortedMap().forEach { (name, info) -> add("$name · ${info.kind.value}" to name) }
        }
        Choices(
            title = stringResource(R.string.gen_compose_model),
            chosen = if (sweeping) SWEEP else model,
            options = options,
            onPick = {
                val held = draft.value
                if (it == SWEEP) {
                    // The fan-out runs image models, so a video model's frame does not carry over with
                    // it: move to one of theirs rather than leaving a sweep the route would refuse.
                    val next = if (view.models.getValue(model).kind == GenModelInfo.Kind.image) model
                    else imageModel(view) ?: model
                    draft.value = held.copy(
                        sweep = true,
                        model = next,
                        size = if (next == model) held.size else refit(held.size, GenModelInfo.Kind.image),
                    )
                } else {
                    val kind = view.models.getValue(it).kind
                    draft.value = held.copy(
                        model = it,
                        sweep = false,
                        size = if (kind == view.models.getValue(model).kind) held.size
                        else refit(held.size, kind),
                    )
                }
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

/**
 * An image model to queue on, for a pick that is a video model's: the operator's image purpose first,
 * then whatever they host. Null when nothing is hosted, which is no sweep at all.
 */
internal fun imageModel(view: GenOverview): String? =
    view.purposes["image"]?.takeIf { view.models[it]?.kind == GenModelInfo.Kind.image }
        ?: view.models.keys.sorted().firstOrNull { view.models.getValue(it).kind == GenModelInfo.Kind.image }

/**
 * The picker's value for the sweep, which no model's name is: it is not a model, and the row it stands
 * for is the fleet's whole set of them.
 */
private const val SWEEP = "\u0000sweep"

/** The size, the frames one class offers, what the fleet makes of it, and a video's length. */
@Composable
private fun Frames(
    view: GenOverview,
    model: String,
    draft: MutableState<Draft>,
    first: Attachment?,
    mask: Masked?,
    clip: AttachedClip?,
) {
    val info = view.models.getValue(model)
    val size = draft.value.size.trim()
    val half = scale(size, 0.5)
    val double = scale(size, 2.0)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The letters keyboard rather than the numeric one, because the separator is a letter: the
        // door takes a literal `x` and nothing else — the loose reading that prices a frame also
        // takes `*` and spacing, but a size typed with a star is refused at create. A numeric pad
        // could not produce a value this field is for.
        OutlinedTextField(
            value = draft.value.size,
            onValueChange = { draft.value = draft.value.copy(size = it) },
            label = { Text(stringResource(R.string.gen_compose_size)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        // The satellites scale both sides and land back on the grid, so they are dead rather than
        // wrong when the field is not a WxH yet or the result would leave the gate.
        Option(
            stringResource(R.string.gen_compose_half),
            chosen = false,
            enabled = half != null,
        ) { half?.let { scaled -> draft.value = draft.value.copy(size = scaled) } }
        Option(
            stringResource(R.string.gen_compose_double),
            chosen = false,
            enabled = double != null,
        ) { double?.let { scaled -> draft.value = draft.value.copy(size = scaled) } }
    }

    frames(info.kind).chunked(FramesPerRow).forEach { row ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            row.forEach { option ->
                Option(option.ratio, option.size == size) {
                    draft.value = draft.value.copy(size = option.size)
                }
            }
        }
    }

    // An edit's source or an i2v's first frame rides its own size unless a rung says otherwise.
    first?.let { source ->
        Option(stringResource(R.string.gen_compose_first_size), chosen = false) {
            draft.value = draft.value.copy(size = "${source.width}x${source.height}")
        }
    }

    // A re-render is framed like the clip it re-renders, and onto the video ladder rather than at the
    // clip's own size: a camera's 1920x1080 is not a frame these models take.
    clip?.let { source ->
        Option(stringResource(R.string.gen_compose_clip_size), chosen = false) {
            draft.value = draft.value.copy(size = refit("${source.width}x${source.height}", GenModelInfo.Kind.video))
        }
    }

    // The gate is checked before the routing check, so a size outside it says so rather than being
    // priced against seats that would never be asked.
    if (size.isNotEmpty() && !typed(size)) {
        Footnote(stringResource(R.string.gen_compose_size_gate), Tone.Crit)
    } else {
        verdict(view, model, size)?.let { priced ->
            val seats = priced.seats.joinToString("/")
            Footnote(
                stringResource(
                    when {
                        priced.over -> R.string.gen_verdict_over
                        priced.only -> R.string.gen_verdict_only
                        else -> R.string.gen_verdict_seats
                    },
                    size,
                    priced.rows,
                    seats,
                ),
                when {
                    priced.over -> Tone.Crit
                    priced.only -> Tone.Warn
                    else -> null
                },
            )
        }
    }

    // A masked edit resamples the picture and its mask to the frame together, so a frame of another
    // aspect drags both out of shape. A frame of the picture's own aspect is only a resample.
    if (mask != null && first != null && stretched(size, first.width, first.height)) {
        Footnote(
            stringResource(R.string.gen_compose_mask_stretch, size, first.width, first.height),
            Tone.Warn,
        )
    }

    if (info.kind == GenModelInfo.Kind.video) {
        NumberField(R.string.gen_compose_seconds, draft.value.seconds, KeyboardType.Decimal) {
            draft.value = draft.value.copy(seconds = it)
        }
        val seconds = draft.value.seconds.trim()
        if (seconds.isNotEmpty() && !secondsTyped(seconds)) {
            Footnote(stringResource(R.string.gen_compose_seconds_gate), Tone.Crit)
        }
    }
    SeedField(draft)
    val seed = draft.value.seed.trim()
    if (seed.isNotEmpty() && !seedTyped(seed)) {
        Footnote(stringResource(R.string.gen_compose_seed_gate), Tone.Crit)
    }
}

/**
 * The seed as a footnote, the field behind a tap: random is the standing answer, so it costs
 * the note's room and nothing more until a run asks for a named seed.
 */
@Composable
private fun SeedField(draft: MutableState<Draft>) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val seed = draft.value.seed.trim()
    val shown = if (seed.isEmpty() || seed == "-1") {
        stringResource(R.string.gen_compose_seed_random)
    } else {
        stringResource(R.string.gen_compose_seed_set, seed)
    }
    Footnote(shown, modifier = Modifier.clickable { editing = true })
    if (editing) {
        SeedDialog(seed, onPick = { draft.value = draft.value.copy(seed = it); editing = false },
            onDismiss = { editing = false })
    }
}

@Composable
private fun SeedDialog(seed: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var typed by remember(seed) { mutableStateOf(seed) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gen_compose_seed)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    singleLine = true,
                    // The letters keyboard rather than the numeric one: the field's own default
                    // opens with a minus, which a numeric pad cannot always produce.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
                )
                val entered = typed.trim()
                if (entered.isNotEmpty() && !seedTyped(entered)) {
                    Footnote(stringResource(R.string.gen_compose_seed_gate), Tone.Crit)
                }
                Footnote(stringResource(R.string.gen_compose_seed_hint))
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(typed) }) { Text(stringResource(R.string.panel_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.panel_cancel)) } },
    )
}

/** Whether the prompt is rewritten first, and by which set. */
@Composable
private fun Enhance(view: GenOverview, model: String, draft: MutableState<Draft>, editing: Boolean, conditioning: Mode) {
    val mode = promptMode(view.models.getValue(model).kind, editing, conditioning)
    val variant = effectiveVariant(variants(view, model, mode), draft.value.variant)
    val configured = promptSet(view, model, mode, variant)
    val target = view.enhanceTarget.ok
    val on = enhanceOn(view, model, draft.value, editing, conditioning)

    Tick(on, stringResource(R.string.gen_compose_enhance), enabled = configured && target) {
        draft.value = draft.value.copy(enhance = !on)
    }
    // The rewrite is the settings' to configure, so a model without one says so rather than showing
    // a control that does nothing.
    if (!configured) Footnote(stringResource(R.string.gen_compose_enhance_none, model, mode))
    // A target the engine cannot reach refuses the rewrite at create, so the control stands down
    // and the server's own reason names the fault.
    if (!target) Footnote(view.enhanceTarget.reason, Tone.Warn)

    val offered = variants(view, model, mode)
    if (offered.size > 1) {
        Footnote(stringResource(R.string.gen_compose_variant))
        offered.chunked(VariantsPerRow).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row.forEach { option ->
                    Option(option, option == variant) { draft.value = draft.value.copy(variant = option) }
                }
            }
        }
    }
}

/**
 * Names for the job, as a comma-separated list.
 *
 * One field rather than chips: at create there is nothing to take a name off. The gate is create's own,
 * so a name it would refuse is said here rather than left to its refusal.
 */
@Composable
private fun TagField(draft: MutableState<Draft>) {
    val names = tagNames(draft.value.tags)
    OutlinedTextField(
        value = draft.value.tags,
        onValueChange = { draft.value = draft.value.copy(tags = it) },
        label = { Text(stringResource(R.string.gen_compose_tags)) },
    )
    if (names.isNotEmpty() && !tagsTyped(names)) {
        Footnote(stringResource(R.string.gen_compose_tags_gate), Tone.Crit)
    }
}

/**
 * Whether the finished picture is tagged after the fact.
 *
 * The toggle is the create-time default only — it never gates the runner — and it stands where the
 * route would refuse the ask: a video has no picture to read, and a target the engine cannot reach
 * would fail the pass.
 */
@Composable
private fun Autotag(view: GenOverview, model: String, draft: MutableState<Draft>) {
    if (view.models.getValue(model).kind != GenModelInfo.Kind.image) return
    val target = view.autotagTarget
    val on = draft.value.autotag ?: view.autotag.enabled

    Tick(on, stringResource(R.string.gen_compose_autotag), enabled = target.ok) {
        draft.value = draft.value.copy(autotag = !on)
    }
    if (!target.ok) {
        Footnote(
            target.reason.takeIf(String::isNotBlank) ?: stringResource(R.string.gen_autotag_no_target),
            Tone.Warn,
        )
    }
}

/** Whether the job is pinned, which is what lifts it out of the store's trim and the age GC. */
@Composable
private fun Keep(draft: MutableState<Draft>) {
    Tick(draft.value.saved, stringResource(R.string.gen_compose_keep)) {
        draft.value = draft.value.copy(saved = !draft.value.saved)
    }
}

/**
 * The queue, and what the last attempt came back saying.
 *
 * The sweep is what the model row picked, so it picks the call here too: a sweep the form cannot
 * build leaves the queue dark rather than queueing one job instead.
 */
@Composable
private fun SendRow(api: PanelApi, send: Send, draft: MutableState<Draft>, body: GenJobBody?, sweep: GenSweepBody?) {
    val prompt = draft.value.prompt.trim()
    val queue: (suspend () -> Poll<Sent>)? = when {
        draft.value.sweep -> sweep?.let { fan -> {
            val answer = api.sweep(fan)
            Poll(answer.body?.sent(prompt), answer.failure)
        } }

        else -> body?.let { queued -> {
            val answer = api.createGenJob(queued)
            Poll(answer.body?.let { Sent.Job(prompt, it.id) }, answer.failure)
        } }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Option(
            stringResource(if (send.busy) R.string.gen_compose_queueing else R.string.gen_compose_queue),
            chosen = false,
            enabled = queue != null && !send.busy,
        ) {
            queue?.let { ask -> send.run(ask) }
        }
    }

    val landed = send.sent
    // A confirmation belongs to the prompt it was raised by, not to whatever has since been typed.
    if (landed != null && landed.prompt == prompt) {
        when (landed) {
            is Sent.Job -> Footnote(stringResource(R.string.gen_compose_queued, landed.id), Tone.Fine)
            is Sent.Sweep -> {
                Footnote(
                    stringResource(R.string.gen_compose_swept, landed.made, landed.planned, landed.id),
                    Tone.Fine,
                )
                landed.refused.forEach { Footnote(it, Tone.Crit) }
            }
        }
    }
    send.failure?.let {
        Footnote(
            (it as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                ?: stringResource(it.messageRes),
            Tone.Crit,
        )
    }
}

/** What a queue landed on, and the prompt it was raised by. */
internal sealed interface Sent {
    val prompt: String

    /** One record queued on its own. */
    data class Job(override val prompt: String, val id: String) : Sent

    /** A fan-out under the sweep's [id]: [made] of its [planned] rows queued, and one line per model
     *  the door refused along the way. */
    data class Sweep(
        override val prompt: String,
        val id: String,
        val made: Int,
        val planned: Int,
        val refused: List<String>,
    ) : Sent
}

/** One line per refused model: every shot of a model the door turned away says the same thing, so a
 *  count would read as though more models had failed than did. Capped, as [refusalLines] caps. */
internal fun GenSweepResults.sent(prompt: String): Sent = Sent.Sweep(
    prompt = prompt,
    id = sweep,
    made = results.count { it.ok },
    planned = results.size,
    refused = results.filterNot { it.ok }.mapNotNull { it.error?.takeIf(String::isNotBlank) }
        .distinct()
        .take(Refusals),
)

private const val Refusals = 3

/** A field the server reads as a number: a seed, or a clip's length. */
@Composable
private fun NumberField(
    @StringRes label: Int,
    value: String,
    keyboardType: KeyboardType,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
        singleLine = true,
    )
}

/**
 * One queue at a time while the page stands.
 *
 * The screen's scope would cancel the POST when the page went away, and the job has probably
 * already been queued by then — so the answer is read in a scope of its own.
 */
private class Send {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _busy = mutableStateOf(false)

    val busy: Boolean get() = _busy.value

    private val _failure = mutableStateOf<PollFailure?>(null)

    /** The last attempt's refusal, which is the server's own words about what it would not take. */
    val failure: PollFailure? get() = _failure.value

    private val _sent = mutableStateOf<Sent?>(null)

    /** What the last queue landed on. */
    val sent: Sent? get() = _sent.value

    fun run(call: suspend () -> Poll<Sent>) {
        if (_busy.value) return
        _busy.value = true
        _failure.value = null
        _sent.value = null
        scope.launch {
            val answer = call()
            _busy.value = false
            _failure.value = answer.failure
            answer.body?.let { _sent.value = it }
        }
    }
}

// ─────────────────────────── what the composer would send ───────────────────────────

/** The form, as strings: the body is built from what the fields hold, and a blank one is left off. */
@Serializable
internal data class Draft(
    /** The model by name; blank takes the operator's purpose. */
    val model: String = "",
    val prompt: String = "",
    val negative: String = "",
    /** A WxH, typed or tapped from a ladder rung. */
    val size: String = Opening,
    val seed: String = "-1",
    val seconds: String = "5",
    /** Null leaves the rewrite to the settings' default. */
    val enhance: Boolean? = null,
    /** The prompt set to rewrite with; blank is the settings' own default. */
    val variant: String = "",
    /** Names for the job's tags, typed as a list; blank leaves the record untagged. */
    val tags: String = "",
    /** A video's conditioning mode; blank is text to video, which reads nothing. */
    val mode: String = "",
    /** Null leaves the post-pass to the settings' default, and images only carry it at all. */
    val autotag: Boolean? = null,
    /** Queue it pinned: a saved record outlives the store's count trim and the age GC. */
    val saved: Boolean = false,
    /** Fan the prompt out to every image model instead of queueing it on one. */
    val sweep: Boolean = false,
    /** Samples per model in a sweep, as typed; the route wants at least 1. */
    val shots: String = "2",
)

/** Pending edits as a string, so a rotation restores them rather than resetting the form. */
private val DraftSaver = Saver<Draft, String>(
    save = { apiJson.encodeToString(Draft.serializer(), it) },
    restore = { apiJson.decodeFromString(Draft.serializer(), it) },
)

/**
 * The model a job would name: the pick while a slot hosts it, else the operator's image purpose and
 * then their video one, else whatever the fleet hosts.
 *
 * Always the resolved name and never a purpose key: the fleet's purposes are the operator's routing,
 * and the pricing below reads a named model.
 */
internal fun resolveModel(view: GenOverview, picked: String): String? {
    if (picked in view.models) return picked
    val configured = listOfNotNull(view.purposes["image"], view.purposes["video"]).firstOrNull { it in view.models }
    if (configured != null) return configured
    val hosted = view.models.keys.sorted()
    return hosted.firstOrNull { view.models.getValue(it).kind == GenModelInfo.Kind.image } ?: hosted.firstOrNull()
}

/**
 * The body the create route takes, or null while there is nothing to queue, the media are past the
 * cap, or they are not what the picked mode reads.
 *
 * A blank prompt or a tag create would refuse stops it; everything else the form leaves out is
 * left off the body, and the server's own default stands in its place. [images] are the attached
 * pictures as data URLs: an image model's edit sources, a video model's conditioning. [clips] are a
 * v2v's sources, which only that mode reads. [mask] is the first picture's, painted.
 */
internal fun bodyFor(
    view: GenOverview,
    draft: Draft,
    images: List<String> = emptyList(),
    mask: String? = null,
    clips: List<String> = emptyList(),
): GenJobBody? {
    val model = resolveModel(view, draft.model) ?: return null
    val prompt = draft.prompt.trim()
    if (prompt.isEmpty()) return null
    val tags = tagNames(draft.tags)
    if (!tagsTyped(tags)) return null

    val info = view.models.getValue(model)
    val video = info.kind == GenModelInfo.Kind.video
    val conditioning = modeOf(draft.mode)
    if (images.size > capFor(info) || clips.size > clipCapFor(info)) return null
    // A video's mode bounds the media it reads, so a count outside it is a job create refuses —
    // and the screen says why, here the queue simply stays dark.
    if (video && !mediaFit(conditioning, images.size, clips.size)) return null
    val params = buildMap<String, JsonElement> {
        // Typed as it stands: a size the gate refuses goes out and comes back as the server's own
        // refusal, which names what it wanted better than anything the phone could say. The numbers
        // follow the same rule — what parses rides as a number, and what does not rides as typed.
        draft.size.trim().takeIf(String::isNotEmpty)?.let { put("size", JsonPrimitive(it)) }
        draft.seed.trim().takeIf(String::isNotEmpty)?.let { seed ->
            val parsed = seed.toLongOrNull()
            put("seed", parsed?.let { JsonPrimitive(it) } ?: JsonPrimitive(seed))
        }
        if (info.kind == GenModelInfo.Kind.video) {
            draft.seconds.trim().takeIf(String::isNotEmpty)?.let { seconds ->
                val parsed = seconds.toDoubleOrNull()
                put("seconds", parsed?.let { JsonPrimitive(it) } ?: JsonPrimitive(seconds))
            }
        }
    }

    val v2v = video && conditioning == MODE_V2V
    val media = images.isNotEmpty() || clips.isNotEmpty()
    val mode = promptMode(info.kind, images.isNotEmpty(), conditioning)
    val variant = effectiveVariant(variants(view, model, mode), draft.variant)
    return GenJobBody(
        model = model,
        prompt = prompt,
        negativePrompt = draft.negative.trim().takeIf { it.isNotEmpty() && negativeOn(view, model) },
        images = images.takeIf(List<String>::isNotEmpty),
        // A mask belongs to the first picture of an image edit: a video conditions on media, a model
        // that reads no pictures has no edit, and with no picture aboard there is nothing to mask.
        mask = if (takesMasks(info) && images.isNotEmpty()) mask else null,
        // The mode is what the media aboard condition under, so it rides with them: an image model
        // refuses one, and text to video is create's own default rather than something to send.
        mode = if (video && media && conditioning != MODE_TEXT) conditioning.slug else null,
        // A clip only goes to the mode that reads it, and only to a video.
        clips = if (v2v) clips.takeIf(List<String>::isNotEmpty) else null,
        // Mirrored against the settings' own lookup: asking for a rewrite nothing is configured for
        // is a refusal, so the toggle cannot claim one the server would not find. A target the
        // engine cannot reach refuses the rewrite outright, so the settings' default is answered
        // with a flat no rather than a refusal.
        enhance = when {
            !view.enhanceTarget.ok -> false
            else -> draft.enhance?.let { it && promptSet(view, model, mode, variant) }
        },
        enhanceVariant = variant.takeIf { it.isNotEmpty() && it != DEFAULT_VARIANT },
        autotag = if (info.kind == GenModelInfo.Kind.video) {
            null
        } else {
            draft.autotag?.let { it && view.autotagTarget.ok }
        },
        tags = tags.takeIf(List<String>::isNotEmpty),
        saved = draft.saved,
        params = params,
    )
}

/**
 * The body the sweep route takes, or null where the form is not asking for a sweep.
 *
 * The class and [bodyFor]'s gates are read here rather than trusted from the screen, so a pick that
 * outlived a switch to a video model queues nothing. The body's `model` field stays at its inert
 * default — the route's own list of image models decides — and the frame goes to all of them as typed.
 */
internal fun sweepFor(
    view: GenOverview,
    draft: Draft,
    images: List<String> = emptyList(),
    clips: List<String> = emptyList(),
): GenSweepBody? {
    if (!draft.sweep || images.isNotEmpty() || clips.isNotEmpty()) return null
    val model = resolveModel(view, draft.model) ?: return null
    if (view.models.getValue(model).kind != GenModelInfo.Kind.image) return null
    if (!shotsTyped(draft.shots)) return null

    val job = bodyFor(view, draft) ?: return null
    return GenSweepBody(
        prompt = job.prompt,
        negativePrompt = job.negativePrompt,
        enhance = job.enhance,
        enhanceVariant = job.enhanceVariant,
        params = job.params,
        saved = job.saved,
        tags = job.tags,
        autotag = job.autotag,
        shots = shotsOf(draft.shots),
    )
}

/**
 * Whether the composer offers [model] a negative prompt.
 *
 * An image model is offered one unless the settings hide it; a video model only when they ask for
 * one, because radiance takes a negative only where the model guides.
 */
internal fun negativeOn(view: GenOverview, model: String): Boolean {
    val held = view.negative[model]
    return if (view.models[model]?.kind == GenModelInfo.Kind.video) held == true else held != false
}

/**
 * Whether the rewrite runs for this draft: the toggle, else the settings' default, and both a
 * prompt set to run and a target the engine reaches — create refuses a rewrite without the last.
 */
internal fun enhanceOn(view: GenOverview, model: String, draft: Draft, editing: Boolean, conditioning: Mode): Boolean {
    val mode = promptMode(view.models.getValue(model).kind, editing, conditioning)
    return (draft.enhance ?: view.enhance.enabled) &&
        promptSet(view, model, mode, effectiveVariant(variants(view, model, mode), draft.variant)) &&
        view.enhanceTarget.ok
}

/**
 * The enhance prompt's mode a job runs under, which is the server's own reading of its record: an
 * image reading pictures is `edit`, and a video its conditioning mode with t2v spelled `video`.
 */
internal fun promptMode(kind: GenModelInfo.Kind, editing: Boolean, conditioning: Mode): String = when (kind) {
    GenModelInfo.Kind.image -> if (editing) "edit" else "image"
    GenModelInfo.Kind.video -> if (conditioning == MODE_TEXT) "video" else conditioning.slug
}

/** The named prompt sets that carry text for this mode, the settings' own default first. */
internal fun variants(view: GenOverview, model: String, mode: String): List<String> =
    view.enhance.prompts[model].orEmpty().entries
        .filter { !it.value[mode]?.text.isNullOrBlank() }
        .map { it.key }
        .sortedWith(compareBy({ it != DEFAULT_VARIANT }, { it }))

/**
 * What a pick resolves to: the picked set while the model offers it, else the default, else the
 * model's only one. Empty is nothing, and the job renders as typed.
 */
internal fun effectiveVariant(variants: List<String>, picked: String): String = when {
    picked in variants -> picked
    DEFAULT_VARIANT in variants -> DEFAULT_VARIANT
    variants.size == 1 -> variants.single()
    else -> ""
}

/**
 * Whether the enhance step would find a prompt for this (model, set, mode) — create's own strict
 * lookup, so the toggle and the body can never claim a rewrite the server would refuse.
 */
internal fun promptSet(view: GenOverview, model: String, mode: String, variant: String): Boolean =
    !view.enhance.prompts[model]?.get(variant.ifEmpty { DEFAULT_VARIANT })?.get(mode)?.text.isNullOrBlank()

// ─────────────────────────── the frames, and what they cost ───────────────────────────

/** One rung of a ladder: the chip's label and the size it sends. */
internal data class Frame(val ratio: String, val size: String)

/**
 * The frames one class of model offers, square to portrait.
 *
 * A ladder rather than a field to type into: every rung is on the grid these models take, and the
 * verdict under the chips says which of them the fleet will actually draw.
 */
internal fun frames(kind: GenModelInfo.Kind): List<Frame> = when (kind) {
    GenModelInfo.Kind.image ->
        listOf(
            Frame("1:1", "1024x1024"),
            Frame("4:3", "1536x1152"),
            Frame("3:2", "1536x1024"),
            Frame("16:9", "1344x768"),
            Frame("3:4", "1152x1536"),
            Frame("9:16", "768x1344"),
        )
    GenModelInfo.Kind.video ->
        listOf(
            Frame("1:1", "960x960"),
            Frame("4:3", "1152x864"),
            Frame("16:9", "1344x768"),
            Frame("3:4", "864x1152"),
            Frame("9:16", "768x1344"),
        )
}

/** The rung of [kind]'s ladder a [size] belongs to.
 *
 *  Nearest in shape rather than equal, because the ladder's pixels are the grid's and not the ratios
 *  its labels spell — 768x1344 is 4:7 — so a frame carried over from the other class, or read off a
 *  clip's own sides, is almost never one of them exactly. */
internal fun frame(kind: GenModelInfo.Kind, size: String): Frame {
    val ladder = frames(kind)
    ladder.firstOrNull { it.size == size }?.let { return it }
    val wide = ladder.single { it.ratio == Landscape }
    // A size that is not two sides at all has no shape to match, and takes the landscape rung.
    val asked = aspect(size) ?: return wide
    return ladder.minByOrNull { abs((aspect(it.size) ?: 0.0) - asked) } ?: wide
}

/** A size brought onto [kind]'s ladder: it stands while that ladder has it, and lands on the rung of
 *  the same shape when it does not. */
internal fun refit(size: String, kind: GenModelInfo.Kind): String = frame(kind, size).size

/**
 * Both sides scaled by a factor and landed back on the grid, which is what makes ÷2 and ×2 worth
 * having rather than typing into: the aspect is kept and the result is still a size the model takes.
 *
 * Null when the field is not a WxH yet, or the result would leave the gate — a side under one grid
 * step, or past four digits.
 */
internal fun scale(size: String, factor: Double): String? {
    val held = sides(size) ?: return null
    val snap = { n: Int -> round(n * factor / FitMult).toInt() * FitMult }
    val w = snap(held.first)
    val h = snap(held.second)
    if (w < FitMult || h < FitMult || w > SideMax || h > SideMax) return null
    return "${w}x$h"
}

/**
 * Whether create would take this size as typed: two to four digits a side, which is the whole of
 * the store's gate. Radiance is the pixel authority; this is only its door.
 */
internal fun typed(size: String): Boolean = Typed.matches(size)

/** Whether create would take this seed as typed: a whole number, -1 or more. */
internal fun seedTyped(seed: String): Boolean {
    val held = seed.trim().toLongOrNull() ?: return false
    return held >= -1
}

/** Whether create would take this clip length as typed: a positive finite number. */
internal fun secondsTyped(seconds: String): Boolean {
    val held = seconds.trim().toDoubleOrNull() ?: return false
    return held > 0.0 && held.isFinite()
}

/** Whether the sweep would take this sample count as typed: a whole number, 1 or more. */
internal fun shotsTyped(shots: String): Boolean = shotsOf(shots) >= 1

/** The sample count as a number, and 0 where the field is not one yet — the model row's count reads it. */
internal fun shotsOf(shots: String): Int = shots.trim().toIntOrNull() ?: 0

/** The two sides of a WxH, read the way the store prices one — any separator, any spacing. */
private fun sides(size: String): Pair<Int, Int>? = Sides.matchEntire(size)?.destructured?.let { (w, h) ->
    val wide = w.toIntOrNull() ?: return null
    val high = h.toIntOrNull() ?: return null
    if (wide <= 0 || high <= 0) null else wide to high
}

/** WxH as one number, or null when it is not two sides. */
private fun aspect(size: String): Double? = sides(size)?.let { (w, h) -> w.toDouble() / h }

/**
 * Whether [size] would drag a [width]x[height] picture out of shape.
 *
 * A size that is not two sides at all is not this question's: create's own refusal names it.
 */
internal fun stretched(size: String, width: Int, height: Int): Boolean {
    val held = aspect(size) ?: return false
    return abs(held - width.toDouble() / height) >= AspectTolerance
}

/**
 * The frame a masked edit wants back: the picture's own size, when the frame is another aspect than
 * it — or is `fit`, which create refuses with a mask aboard.
 *
 * Null when the frame already keeps the picture's aspect, or the picture's own size is one create
 * would refuse typed — where the typed size stands and create names the fault.
 */
internal fun maskFrame(size: String, width: Int, height: Int): String? {
    val own = "${width}x$height"
    val held = size.trim()
    if (held == own || !typed(own)) return null
    return if (stretched(held, width, height) || held == "fit") own else null
}

/**
 * The store's two readings of a size, mirrored: the loose one prices a frame, the strict one is the
 * door a job goes through.
 */
private val Sides = Regex("""^\s*(\d+)\s*[x*]\s*(\d+)\s*$""", RegexOption.IGNORE_CASE)
private val Typed = Regex("""^\d{2,4}x\d{2,4}$""")

/** The latent rows a frame of [size] costs, priced with the row model the overview ships. */
internal fun latentRows(rm: GenRowModel, size: String): Int? {
    val held = sides(size) ?: return null
    if (rm.rowPx <= 0) return null
    return (held.first / rm.rowPx) * (held.second / rm.rowPx)
}

/**
 * What a frame costs and who could draw it — the routing check create runs, priced before the job
 * is queued rather than after a slot start has been spent on it.
 *
 * Null for a video job: the store prices a pass of an image alone, so nothing here refuses one.
 */
internal fun verdict(view: GenOverview, model: String, size: String): Verdict? {
    val info = view.models[model] ?: return null
    if (info.kind != GenModelInfo.Kind.image) return null
    val rows = latentRows(view.rowModel, size)?.plus(view.rowModel.promptRows) ?: return null

    val hosts = view.slots.filter { model in it.models }
    val bound = { slot: GenSlot -> slot.mlens[model] ?: 0 }
    val over = hosts.isNotEmpty() && hosts.all { bound(it) > 0 && rows > bound(it) }
    return Verdict(
        rows = rows,
        seats = hosts
            .filter { bound(it) <= 0 || rows <= bound(it) }
            // Cheapest pass first, and an unbounded slot is the dearest seat rather than the free one.
            .sortedBy { bound(it).let { held -> if (held > 0) held else Int.MAX_VALUE } }
            .map { it.display },
        over = over,
        only = !over && info.mlenMin > 0 && rows > info.mlenMin,
    )
}

internal data class Verdict(val rows: Int, val seats: List<String>, val over: Boolean, val only: Boolean)

private const val DEFAULT_VARIANT = "default"
private const val Landscape = "16:9"

/**
 * The frame the form opens on: the image ladder's own square, so a fresh composer has a rung lit
 * and a size the models take rather than an empty field to fill in.
 *
 * The video ladder spells its square 960x960, which a change of class retunes to.
 */
private const val Opening = "1024x1024"
private const val FramesPerRow = 3
private const val VariantsPerRow = 3
private const val AspectTolerance = 1e-6

/** The grid radiance truncates to, so a scaled size lands where the model can actually draw it. */
private const val FitMult = 32

/** gen_jobs.SIZE_SIDE_MAX: what four digits reach. */
internal const val SideMax = 9999
