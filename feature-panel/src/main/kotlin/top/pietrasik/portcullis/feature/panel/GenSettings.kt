package top.pietrasik.portcullis.feature.panel

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.PollCadenceFootnote
import top.pietrasik.portcullis.core.ui.PollCadenceRow
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.core.ui.R as UiR
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.panel.models.GenInstance
import top.pietrasik.portcullis.feature.panel.models.GenModelInfo
import top.pietrasik.portcullis.feature.panel.models.GenOverview
import top.pietrasik.portcullis.feature.panel.models.GenSettingsSaved
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The gen settings: what a job will reach for. The enhancement prompts and the artifact GC age are
 * the web's to set, and the patch never names them.
 *
 * A page rather than the web's dialog — a phone has no room for this form in one — and a nav entry
 * rather than a popup over the gen screen, so its back is the app's own back.
 *
 * It reads the overview rather than `GET /gen/settings`: that is the body the gen screen was already
 * reading, so the route answers with a 304, and it is the only one carrying the fleet the enhance
 * target's pickers have to offer.
 */
@Composable
fun GenSettingsScreen(
    api: PanelApi,
    listed: PageLimit,
    cadences: PollCadences,
    onSessionGone: () -> Unit,
) {
    ScaffoldScreen(
        title = stringResource(R.string.gen_settings),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
    ) {
        val overview = polled(api, cadences, PanelPoll.GenFleet) { millis -> gen(millis) }
        RefusalEffect(overview.value.failure.isSessionGone, onSessionGone)

        // The edits outlive the sections that raise them, and die with the page: what they hold is
        // what the server would be given, and a revisit reads it afresh.
        val edits = rememberSaveable(api, stateSaver = EditsSaver) { mutableStateOf(Edits()) }
        val save = remember(api) { Save() }
        RefusalEffect(save.failure.isSessionGone, onSessionGone)
        // A model the fleet drops mid-session would otherwise strand an edit no control can reach again.
        LaunchedEffect(overview.value) {
            overview.value.body?.let { body -> edits.value = edits.value.pruned(body) }
        }

        Cadences(cadences)

        States(overview.value) { view ->
            Purposes(view, edits)
            Enhance(view, edits)
            AutoTag(view, edits)
            Negative(view, edits)
            Listed(listed)

            val dropped = droppedOnSave(view, edits.value)
            if (dropped.isNotEmpty()) {
                Footnote(
                    LocalResources.current.getQuantityString(
                        R.plurals.gen_settings_dropped,
                        dropped.size,
                        dropped.joinToString(" · "),
                    ),
                    Tone.Warn,
                )
            }
            SaveRow(save, edits.value) { api.patchGenSettings(patchFor(view, edits.value)) }
        }
    }
}

/** Gen poll intervals. Phone-local: not part of the edits the page saves. */
@Composable
private fun Cadences(cadences: PollCadences) {
    val link by cadences.link.collectAsState()
    PollCadenceFootnote(link)
    Footnote(stringResource(UiR.string.poll_cadence_note))
    Slab(Modifier.fillMaxWidth()) {
        Heading(R.string.poll_group_gen)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PanelPoll.entries.filter { it.group == PollGroup.Gen }.forEach { endpoint ->
                PollCadenceRow(
                    label = stringResource(endpoint.label),
                    cadence = cadences.cadence(endpoint),
                    live = link,
                ) { picked -> cadences.choose(endpoint, picked) }
            }
        }
    }
}

/** Which model each kind of job reaches for. */
@Composable
private fun Purposes(view: GenOverview, edits: MutableState<Edits>) {
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    val none = stringResource(R.string.gen_settings_none)

    Slab(Modifier.fillMaxWidth()) {
        Heading(R.string.gen_settings_purposes)
        GenPurpose.entries.forEach { purpose ->
            val chosen = edits.value.purposes[purpose.slug] ?: view.purposes[purpose.slug]
            ValueRow(stringResource(purpose.label), chosen?.takeIf(String::isNotBlank) ?: none) {
                picking = purpose.slug
            }
        }
    }

    picking?.let { slug ->
        val purpose = GenPurpose.entries.single { it.slug == slug }
        Choices(
            title = stringResource(purpose.label),
            label = stringResource(R.string.gen_settings_model),
            chosen = edits.value.purposes[slug] ?: view.purposes[slug],
            options = purpose.offered(view.models).map { it to it } + (none to ""),
            onPick = { model ->
                picking = null
                edits.value = edits.value.withPurpose(slug, model, view.purposes[slug])
            },
            onDismiss = { picking = null },
        )
    }
}

/** Whether jobs are rewritten first, and by what. */
@Composable
private fun Enhance(view: GenOverview, edits: MutableState<Edits>) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val stored = view.enhance
    val on = edits.value.enhanceEnabled ?: stored.enabled
    val instance = edits.value.enhanceInstance ?: stored.instance
    val model = edits.value.enhanceModel ?: stored.model

    Slab(Modifier.fillMaxWidth()) {
        Heading(R.string.gen_settings_enhance)
        Tick(on, stringResource(R.string.gen_settings_enhance_default)) {
            val next = !on
            edits.value = edits.value.copy(enhanceEnabled = next.takeIf { it != stored.enabled })
        }
        // The row reads the display; what the setting holds is the name.
        val target = view.instances.firstOrNull { it.name == instance }
        ValueRow(
            stringResource(R.string.gen_settings_enhance_target),
            "${target?.display?.takeIf(String::isNotBlank) ?: instance} ($model)",
        ) { picking = true }
        // The route validates the stored target on every patch, so one the fleet no longer answers
        // for would refuse a save that never mentioned it until a new one is picked.
        if (target == null || model !in target.llms) {
            val which = stringResource(R.string.gen_settings_enhance)
            Footnote(stringResource(R.string.gen_settings_target_stranded, which), Tone.Warn)
        }
    }

    if (picking) {
        TargetPicker(
            title = stringResource(R.string.gen_settings_enhance_target),
            instances = view.instances,
            instance = instance,
            model = model,
            onPick = { picked, llm ->
                picking = false
                // Judged against the stored pair, not the displayed one, and kept or dropped
                // whole: a re-pick can never leave half an edit standing against the other half.
                val retargeted = picked != stored.instance || llm != stored.model
                edits.value = edits.value.copy(
                    enhanceInstance = if (retargeted) picked else null,
                    enhanceModel = if (retargeted) llm else null,
                )
            },
            onDismiss = { picking = false },
        )
    }
}

/**
 * Whether a finished picture is tagged after the fact, and by what.
 *
 * The toggle is the create-time default only: it never gates the runner, so a job marked by hand is
 * serviced whatever it says. The target is the same pair the enhancer's is, and stranded the same way.
 */
@Composable
private fun AutoTag(view: GenOverview, edits: MutableState<Edits>) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val stored = view.autotag
    val on = edits.value.autotagEnabled ?: stored.enabled
    val instance = edits.value.autotagInstance ?: stored.instance
    val model = edits.value.autotagModel ?: stored.model

    Slab(Modifier.fillMaxWidth()) {
        Heading(R.string.gen_settings_autotag)
        Tick(on, stringResource(R.string.gen_settings_autotag_default)) {
            val next = !on
            edits.value = edits.value.copy(autotagEnabled = next.takeIf { it != stored.enabled })
        }
        val target = view.instances.firstOrNull { it.name == instance }
        ValueRow(
            stringResource(R.string.gen_settings_autotag_target),
            "${target?.display?.takeIf(String::isNotBlank) ?: instance} ($model)",
        ) { picking = true }
        if (target == null || model !in target.llms) {
            val which = stringResource(R.string.gen_settings_autotag)
            Footnote(stringResource(R.string.gen_settings_target_stranded, which), Tone.Warn)
        }
    }

    if (picking) {
        TargetPicker(
            title = stringResource(R.string.gen_settings_autotag_target),
            instances = view.instances,
            instance = instance,
            model = model,
            onPick = { picked, llm ->
                picking = false
                val retargeted = picked != stored.instance || llm != stored.model
                edits.value = edits.value.copy(
                    autotagInstance = if (retargeted) picked else null,
                    autotagModel = if (retargeted) llm else null,
                )
            },
            onDismiss = { picking = false },
        )
    }
}

/**
 * Whether the composer offers each model a negative prompt.
 *
 * A row per model a slot hosts; a name the server holds that nothing answers for gets none, which
 * is what [droppedOnSave] is for.
 */
@Composable
private fun Negative(view: GenOverview, edits: MutableState<Edits>) {
    Slab(Modifier.fillMaxWidth()) {
        Heading(R.string.gen_settings_negative)
        if (view.models.isEmpty()) {
            EmptyState(stringResource(R.string.gen_settings_no_models))
        } else {
            view.models.toSortedMap().forEach { (name, info) ->
                val offered = edits.value.negative[name] ?: view.negative[name] ?: info.offersNegative
                Tick(offered, name) {
                    edits.value = edits.value.copy(negative = edits.value.negative + (name to !offered))
                }
            }
        }
    }
}

/** How much of the history this phone lists at once — the one setting that is the phone's own. */
@Composable
private fun Listed(listed: PageLimit) {
    Slab(Modifier.fillMaxWidth()) {
        Heading(R.string.gen_settings_gallery)
        // Not saveable: the box opens on the page in effect, never on typing that was never committed.
        var typed by remember { mutableStateOf(listed.limit.value.toString()) }
        val count = typed.trim().toIntOrNull()
        val focus = LocalFocusManager.current
        val commit = {
            val taken = count?.takeIf { it in PageRange }
            if (taken != null) {
                listed.choose(taken)
                typed = taken.toString()
            }
        }

        // Committed when the field lets go — on the keyboard's done or on losing focus — rather
        // than keystroke by keystroke: every page is a new question for the gallery, and a new
        // question is a new request on a metered link.
        OutlinedTextField(
            value = typed,
            onValueChange = { typed = it },
            label = { Text(stringResource(R.string.gen_settings_listed)) },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusEvent { if (!it.hasFocus) commit() },
        )
        if (typed.isNotBlank() && count !in PageRange) {
            Footnote(stringResource(R.string.gen_settings_listed_gate), Tone.Crit)
        }
    }
}

/** The save, and what it last came back saying. */
@Composable
private fun SaveRow(save: Save, edits: Edits, call: suspend () -> Poll<GenSettingsSaved>) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Option(
            stringResource(if (save.busy) R.string.gen_settings_saving else R.string.gen_settings_save),
            chosen = false,
            enabled = !save.busy && edits.touched,
        ) { save.run(edits, call) }
    }

    val failure = save.failure
    if (failure != null) {
        Footnote(
            (failure as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
                ?: stringResource(failure.messageRes),
            Tone.Crit,
        )
    }
    if (save.saved != null && save.saved == edits) Footnote(stringResource(R.string.gen_settings_saved), Tone.Fine)
}

/**
 * One save at a time while the page stands.
 *
 * The screen's scope would cancel the PATCH when the page went away, and the route has probably
 * already written the file by then — so the answer is read in a scope of its own.
 */
private class Save {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _busy = mutableStateOf(false)

    val busy: Boolean get() = _busy.value

    private val _failure = mutableStateOf<PollFailure?>(null)

    /** The last save's refusal, which is the server's own words about what it would not take. */
    val failure: PollFailure? get() = _failure.value

    private val _saved = mutableStateOf<Edits?>(null)

    /** The edits the last save landed with, so "Saved." cannot outlive the edit that followed it. */
    val saved: Edits? get() = _saved.value

    fun run(saved: Edits, call: suspend () -> Poll<GenSettingsSaved>) {
        if (_busy.value) return
        _busy.value = true
        _failure.value = null
        _saved.value = null
        scope.launch {
            val answer = call()
            _busy.value = false
            _failure.value = answer.failure
            if (answer.failure == null) _saved.value = saved
        }
    }
}

/** A slab's title. */
@Composable
private fun Heading(@StringRes title: Int) {
    Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
}

/** A setting's name and its value, the value being the way in. */
@Composable
internal fun ValueRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Footnote(label, modifier = Modifier.weight(1f))
        Option(value, chosen = true, onClick = onClick)
    }
}

/**
 * One list to choose from, where the choice is the tap.
 *
 * No buttons: picking is the answer, and the outside of the dialog and back are the way out.
 */
@Composable
internal fun Choices(
    title: String,
    label: String? = null,
    chosen: String?,
    options: List<Pair<String, String>>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                label?.let { Footnote(it) }
                options.forEach { (shown, value) -> Option(shown, value == chosen) { onPick(value) } }
            }
        },
        confirmButton = {},
        dismissButton = {},
    )
}

/**
 * The enhance target: an instance and one of the models it hosts.
 *
 * Both answers are needed and nothing is applied until they are, the way the card picker asks — an
 * instance the fleet has no llm for is a target the route would refuse.
 */
@Composable
private fun TargetPicker(
    title: String,
    instances: List<GenInstance>,
    instance: String,
    model: String,
    onPick: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var chosenInstance by remember(instance) {
        mutableStateOf(instance.takeIf { name -> instances.any { it.name == name } })
    }
    var chosenModel by remember(instance) { mutableStateOf(model) }
    val hosted = instances.firstOrNull { it.name == chosenInstance }?.llms.orEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Footnote(stringResource(R.string.gen_settings_instance))
                instances.forEach { entry ->
                    val name = entry.display.takeIf(String::isNotBlank) ?: entry.name
                    Option(name, chosenInstance == entry.name) {
                        chosenInstance = entry.name
                        // The models belong to the instance, so a new one starts on its first.
                        chosenModel = entry.llms.firstOrNull().orEmpty()
                    }
                }
                Footnote(stringResource(R.string.gen_settings_model))
                hosted.forEach { name -> Option(name, chosenModel == name) { chosenModel = name } }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { chosenInstance?.let { onPick(it, chosenModel) } },
                enabled = chosenModel in hosted,
            ) { Text(stringResource(R.string.panel_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.panel_cancel)) } },
    )
}

/**
 * What the phone would save differently from what the server holds.
 *
 * An absent field is the server's own, so a poll landing under a control nobody touched changes the
 * reading without changing the save.
 */
@Serializable
internal data class Edits(
    /** purpose → model. A blank model is none, and an absent one is the server's own. */
    val purposes: Map<String, String> = emptyMap(),
    val enhanceEnabled: Boolean? = null,
    val enhanceInstance: String? = null,
    val enhanceModel: String? = null,
    val autotagEnabled: Boolean? = null,
    val autotagInstance: String? = null,
    val autotagModel: String? = null,
    /** model → whether the composer offers it a negative prompt. */
    val negative: Map<String, Boolean> = emptyMap(),
) {
    val touched: Boolean get() = this != Edits()
}

/** The edits with anything the fleet no longer hosts dropped — a stranded edit would refuse every save. */
internal fun Edits.pruned(view: GenOverview): Edits {
    // Each target is one pair, so a stranded half strands the pair: both edits go together.
    val enhanceHosted = view.instances.firstOrNull { it.name == (enhanceInstance ?: view.enhance.instance) }
    val enhanceStranded = enhanceHosted == null || (enhanceModel ?: view.enhance.model) !in enhanceHosted.llms
    val autotagHosted = view.instances.firstOrNull { it.name == (autotagInstance ?: view.autotag.instance) }
    val autotagStranded = autotagHosted == null || (autotagModel ?: view.autotag.model) !in autotagHosted.llms
    return copy(
        purposes = purposes.filterValues { it.isBlank() || it in view.models },
        negative = negative.filterKeys { it in view.models },
        enhanceInstance = enhanceInstance?.takeUnless { enhanceStranded },
        enhanceModel = enhanceModel?.takeUnless { enhanceStranded },
        autotagInstance = autotagInstance?.takeUnless { autotagStranded },
        autotagModel = autotagModel?.takeUnless { autotagStranded },
    )
}

/** The purposes after choosing [model] for [purpose]: picking what the server holds is no edit. */
internal fun Edits.withPurpose(purpose: String, model: String, held: String?): Edits {
    val picked = model.takeIf(String::isNotBlank)
    return copy(
        purposes = if (picked == held?.takeIf(String::isNotBlank)) purposes - purpose
        else purposes + (purpose to model),
    )
}

/** Pending edits as a string, so a rotation restores them rather than resetting the form. */
private val EditsSaver = Saver<Edits, String>(
    save = { apiJson.encodeToString(Edits.serializer(), it) },
    restore = { apiJson.decodeFromString(Edits.serializer(), it) },
)

/** Which purposes there are, and the models each one may name. */
internal enum class GenPurpose(@StringRes val label: Int) {
    Image(R.string.gen_purpose_image),
    Video(R.string.gen_purpose_video),
    Edit(R.string.gen_purpose_edit),
    ;

    /** The value the route's map is keyed by. */
    val slug: String get() = name.lowercase()

    /**
     * The models this purpose may name.
     *
     * A model of the matching kind, and for an edit one radiance has not refused pictures: an
     * unprobed model stays offered, because the server lets a job name it and finds out at submit.
     */
    fun offered(models: Map<String, GenModelInfo>): List<String> = models.keys.filter { name ->
        val kind = models.getValue(name).kind
        when (this) {
            Image -> kind == GenModelInfo.Kind.image
            Video -> kind == GenModelInfo.Kind.video
            Edit -> kind == GenModelInfo.Kind.image && models.getValue(name).edits != false
        }
    }.sorted()
}

/** Whether a negative prompt is offered by default: an image model is, a video model is not. */
private val GenModelInfo.offersNegative: Boolean get() = kind == GenModelInfo.Kind.image

/**
 * What the PATCH carries: only what changed.
 *
 * The route merges the body into the stored document at every depth, where a null deletes a key and
 * anything else replaces it. So a purpose set to none is a null rather than an omission, a setting
 * nobody touched is not in the body at all, and the enhancement prompts and the artifact age — the
 * web's to set — are never sent.
 */
internal fun patchFor(view: GenOverview, edits: Edits): JsonObject {
    val purposes = buildJsonObject {
        edits.purposes.forEach { (purpose, model) ->
            val picked = model.takeIf(String::isNotBlank)
            put(purpose, if (picked == null) JsonNull else JsonPrimitive(picked))
        }
        // A purpose the server holds a model for that no slot can answer for is deleted here: the
        // route validates the merged document, so one stale key would refuse a save that had nothing
        // to do with it. [droppedOnSave] is what tells the reader.
        stalePurposes(view, edits).forEach { put(it.slug, JsonNull) }
    }

    val negative = buildJsonObject {
        edits.negative.forEach { (name, offered) ->
            // Back to the kind's default is no override at all, so the patch deletes the key.
            put(name, if (offered == view.models[name]?.offersNegative) JsonNull else JsonPrimitive(offered))
        }
        view.unhosted(view.negative.keys).forEach { put(it, JsonNull) }
    }

    val enabled = edits.enhanceEnabled
    // An instance and its model are one target: half of it would be validated against the stored
    // other half, which is not the pair the picker offered.
    val retargeted = edits.enhanceInstance != null || edits.enhanceModel != null
    val stalePrompts = view.unhosted(view.enhance.prompts.keys)
    val enhance = buildJsonObject {
        enabled?.let { put("enabled", JsonPrimitive(it)) }
        if (retargeted) {
            put("instance", JsonPrimitive(edits.enhanceInstance ?: view.enhance.instance))
            put("model", JsonPrimitive(edits.enhanceModel ?: view.enhance.model))
        }
        if (stalePrompts.isNotEmpty()) {
            put("prompts", buildJsonObject { stalePrompts.forEach { put(it, JsonNull) } })
        }
    }

    val autotagRetargeted = edits.autotagInstance != null || edits.autotagModel != null
    val autotag = buildJsonObject {
        edits.autotagEnabled?.let { put("enabled", JsonPrimitive(it)) }
        if (autotagRetargeted) {
            put("instance", JsonPrimitive(edits.autotagInstance ?: view.autotag.instance))
            put("model", JsonPrimitive(edits.autotagModel ?: view.autotag.model))
        }
    }

    return buildJsonObject {
        if (purposes.isNotEmpty()) put("purposes", purposes)
        if (negative.isNotEmpty()) put("negative", negative)
        if (enhance.isNotEmpty()) put("enhance", enhance)
        if (autotag.isNotEmpty()) put("autotag", autotag)
    }
}

/** The purposes whose stored model no slot can answer for, and that this save is not setting. */
private fun stalePurposes(view: GenOverview, edits: Edits): List<GenPurpose> = GenPurpose.entries.filter { purpose ->
    val held = view.purposes[purpose.slug].orEmpty()
    held.isNotBlank() && held !in purpose.offered(view.models) && edits.purposes[purpose.slug] == null
}

/** The names in [names] that no slot hosts. */
private fun GenOverview.unhosted(names: Collection<String>): List<String> = names.filterNot { it in models }

/** The names a save drops settings for: models no slot hosts any more. */
internal fun droppedOnSave(view: GenOverview, edits: Edits): List<String> =
    (stalePurposes(view, edits).map { view.purposes.getValue(it.slug) } +
        view.unhosted(view.negative.keys + view.enhance.prompts.keys)).distinct().sorted()
