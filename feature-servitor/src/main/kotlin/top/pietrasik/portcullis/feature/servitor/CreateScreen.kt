package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.LoadingState
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.servitor.models.Capabilities
import top.pietrasik.portcullis.feature.servitor.models.CapabilityAtom
import top.pietrasik.portcullis.feature.servitor.models.Preset
import top.pietrasik.portcullis.feature.servitor.models.SessionCreated
import java.io.IOException

private const val MaxNameLength = 80

@Composable
fun CreateScreen(
    api: ServitorApi,
    onCreated: (SessionCreated, String?) -> Unit,
    onSessionGone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var capsPoll by remember { mutableStateOf(Poll<Capabilities>()) }
    LaunchedEffect(attempt) { capsPoll = api.capabilities() }
    RefusalEffect(capsPoll.failure.isSessionGone, onSessionGone)

    var mode by remember { mutableStateOf<CreateMode?>(null) }
    var presetId by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var prompt by remember { mutableStateOf<String?>(null) }
    var displayName by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<PollFailure?>(null) }
    var saveSeed by remember { mutableStateOf<SaveSeed?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<PollFailure?>(null) }
    var deleting by remember { mutableStateOf<Preset?>(null) }
    var deletingInFlight by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<PollFailure?>(null) }

    var seeded by remember { mutableStateOf(false) }
    LaunchedEffect(capsPoll.body) {
        val caps = capsPoll.body ?: return@LaunchedEffect
        if (!seeded) {
            seeded = true
            presetId = caps.defaultPreset ?: caps.presets.firstOrNull()?.id
        }
    }

    val caps = capsPoll.body
    val effectiveMode = mode ?: if (presetId != null) CreateMode.Preset else CreateMode.Atoms
    val byId = caps?.atomsById().orEmpty()
    val problem = if (caps != null && effectiveMode == CreateMode.Atoms) {
        surfaceProblem(caps, byId, selected, prompt)
    } else null
    val nameTooLong = displayName.trim().length > MaxNameLength
    val canCreate = caps != null && !creating && !nameTooLong && when (effectiveMode) {
        CreateMode.Preset -> presetId != null
        CreateMode.Atoms -> problem == null
    }

    fun choosePreset(id: String) {
        if (creating) return
        mode = CreateMode.Preset
        presetId = id
    }

    fun toggle(atom: CapabilityAtom) {
        if (creating) return
        selected = if (atom.id in selected) unpickAtom(byId, selected, atom.id)
        else pickAtom(byId, selected, atom.id)
    }

    fun create() {
        val caps = caps ?: return
        if (creating) return
        val name = displayName
        val chosenMode = effectiveMode
        val chosenPresetId = presetId
        val chosenSelected = selected
        val chosenPrompt = prompt
        val shownName = name.trim().takeIf(String::isNotEmpty)
        creating = true
        createError = null
        scope.launch {
            val startBody = try {
                buildStartBody(caps, name, chosenMode, chosenPresetId, chosenSelected, chosenPrompt)
            } catch (invalid: IllegalArgumentException) {
                creating = false
                createError = PollFailure.Unreachable(invalid)
                return@launch
            }
            val answer = api.createSession(startBody)
            val created = answer.body
            when {
                answer.failure != null -> {
                    createError = answer.failure
                    creating = false
                }
                created != null -> {
                    creating = false
                    onCreated(created, shownName)
                }
                else -> {
                    createError = PollFailure.Unreachable(IOException("session create returned no answer"))
                    creating = false
                }
            }
        }
    }

    fun save(seed: SaveSeed, id: String, title: String, savePrompt: String?) {
        val caps = caps ?: return
        if (saving) return
        saving = true
        saveError = null
        scope.launch {
            val body = try {
                buildPresetBody(caps, id, title, seed.atoms, savePrompt)
            } catch (invalid: IllegalArgumentException) {
                saving = false
                saveError = PollFailure.Unreachable(invalid)
                return@launch
            }
            val answer = api.savePreset(body)
            saving = false
            when {
                answer.failure != null -> saveError = answer.failure
                answer.body != null -> {
                    saveSeed = null
                    attempt++
                }
                else -> saveError = PollFailure.Unreachable(IOException("preset save returned no answer"))
            }
        }
    }

    fun delete(preset: Preset) {
        if (deletingInFlight) return
        // Only reseed when the deleted preset was the current choice.
        val wasSelected = effectiveMode == CreateMode.Preset && presetId == preset.id
        val nextPresetId = if (wasSelected) {
            caps?.presets.orEmpty().filterNot { it.id == preset.id }.firstOrNull()?.id
        } else null
        deletingInFlight = true
        deleteError = null
        scope.launch {
            try {
                val answer = api.deletePreset(preset.id)
                when {
                    answer.failure != null -> deleteError = answer.failure
                    answer.body != null -> {
                        if (wasSelected) presetId = nextPresetId
                        attempt++
                    }
                    else -> deleteError = PollFailure.Unreachable(IOException("preset delete returned no answer"))
                }
            } finally {
                deletingInFlight = false
                deleting = null
            }
        }
    }

    ScaffoldScreen(
        title = stringResource(R.string.servitor_new_session),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
    ) {
        if (caps == null) {
            val failure = capsPoll.failure
            if (failure != null) {
                Text(
                    failure.wording(R.string.servitor_create_unreadable),
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
            } else {
                LoadingState(stringResource(R.string.servitor_create_reading))
            }
        } else {
            Slab(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text(stringResource(R.string.servitor_display_name)) },
                    singleLine = true,
                    enabled = !creating,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (nameTooLong) {
                    Text(
                        stringResource(R.string.servitor_name_too_long),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Slab(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.servitor_capabilities), style = MaterialTheme.typography.titleSmall)
                caps.presets.forEach { preset ->
                    PresetRow(
                        preset = preset,
                        selected = effectiveMode == CreateMode.Preset && preset.id == presetId,
                        onSelect = { choosePreset(preset.id) },
                        onDelete = { if (!creating) deleting = preset },
                    )
                }
                ModeRow(
                    label = stringResource(R.string.servitor_create_atoms),
                    selected = effectiveMode == CreateMode.Atoms,
                    onSelect = { if (!creating) mode = CreateMode.Atoms },
                )
                if (effectiveMode == CreateMode.Atoms) {
                    caps.groups.forEach { group ->
                        Text(
                            group.id,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        group.capabilities.forEach { atom ->
                            AtomRow(atom, atom.id in selected, ::toggle)
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.servitor_create_prompt))
                    PromptPicker(caps.prompts, prompt, { prompt = it }, Modifier.weight(1f), enabled = !creating)
                }
                problem?.let {
                    Text(it.text(), color = MaterialTheme.colorScheme.error)
                }
                if (effectiveMode == CreateMode.Atoms && selected.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            saveSeed = SaveSeed(
                                id = "",
                                title = "",
                                prompt = prompt?.takeIf { it in caps.prompts },
                                atoms = caps.catalogueOrder().filter { it in selected },
                            )
                            saveError = null
                        },
                        enabled = !creating && !saving,
                    ) { Text(stringResource(R.string.servitor_save_as_preset)) }
                }
            }
            Button(onClick = ::create, enabled = canCreate, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.servitor_create_button))
            }
            createError?.let {
                Text(it.wording(R.string.servitor_create_failed), color = MaterialTheme.colorScheme.error)
            }
            deleteError?.let {
                Text(it.wording(R.string.servitor_delete_failed), color = MaterialTheme.colorScheme.error)
            }
        }
    }

    saveSeed?.let { seed ->
        key(seed) {
            caps?.let { loaded ->
                SavePresetDialog(
                    seed = seed,
                    caps = loaded,
                    saving = saving,
                    error = saveError,
                    onDismiss = { saveSeed = null },
                    onSave = ::save,
                )
            }
        }
    }
    deleting?.let { preset ->
        AlertDialog(
            onDismissRequest = { if (!deletingInFlight) deleting = null },
            confirmButton = {
                TextButton(onClick = { delete(preset) }, enabled = !deletingInFlight) {
                    Text(stringResource(R.string.servitor_delete_preset))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }, enabled = !deletingInFlight) {
                    Text(stringResource(R.string.servitor_cancel))
                }
            },
            text = { Text(stringResource(R.string.servitor_delete_preset_ask, preset.id)) },
        )
    }
}

private data class SaveSeed(val id: String, val title: String, val prompt: String?, val atoms: List<String>)

@Composable
private fun ModeRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(label)
    }
}

@Composable
private fun PresetRow(preset: Preset, selected: Boolean, onSelect: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f).clickable(onClick = onSelect),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RadioButton(selected = selected, onClick = onSelect)
            Column {
                Text(preset.title)
                Text(
                    buildString {
                        append(preset.id)
                        append(" · ")
                        append(
                            LocalResources.current.getQuantityString(
                                R.plurals.servitor_preset_capabilities,
                                preset.capabilities.size,
                                preset.capabilities.size,
                            ),
                        )
                        append(" · ")
                        append(preset.prompt ?: stringResource(R.string.servitor_preset_no_prompt))
                        append(" · ")
                        append(preset.origin.value)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (preset.origin == Preset.Origin.human) {
            TextButton(onClick = onDelete) { Text(stringResource(R.string.servitor_delete_preset)) }
        }
    }
}

@Composable
private fun AtomRow(atom: CapabilityAtom, selected: Boolean, onToggle: (CapabilityAtom) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onToggle(atom) },
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = selected, onCheckedChange = { onToggle(atom) })
        Column(Modifier.weight(1f)) {
            Text(atom.title)
            Text(
                atom.doc,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val implied = mutableListOf<String>()
            if (atom.tools.isNotEmpty()) implied += stringResource(R.string.servitor_tools, atom.tools.joinToString(", "))
            if (atom.skills.isNotEmpty()) implied += stringResource(R.string.servitor_skills, atom.skills.joinToString(", "))
            if (atom.extensions.isNotEmpty()) {
                implied += stringResource(R.string.servitor_extensions, atom.extensions.joinToString(", "))
            }
            if (atom.env.isNotEmpty()) implied += stringResource(R.string.servitor_env, atom.env.joinToString(", "))
            if (atom.browser) implied += stringResource(R.string.servitor_browser)
            if (atom.lib) implied += stringResource(R.string.servitor_lib)
            if (implied.isNotEmpty()) {
                Text(
                    implied.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PromptPicker(
    prompts: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { menu = true }, enabled = enabled) {
            Text(
                selected ?: stringResource(R.string.servitor_prompt_default),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.servitor_prompt_default)) },
                onClick = { menu = false; onSelect(null) },
            )
            prompts.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = { menu = false; onSelect(name) },
                )
            }
        }
    }
}

@Composable
private fun SavePresetDialog(
    seed: SaveSeed,
    caps: Capabilities,
    saving: Boolean,
    error: PollFailure?,
    onDismiss: () -> Unit,
    onSave: (SaveSeed, String, String, String?) -> Unit,
) {
    var id by remember { mutableStateOf(seed.id) }
    var title by remember { mutableStateOf(seed.title) }
    var prompt by remember { mutableStateOf(seed.prompt) }
    val byId = caps.atomsById()
    val problem = surfaceProblem(caps, byId, seed.atoms, prompt)
    val valid = presetIdIsValid(id) && title.isNotBlank() && problem == null && !saving
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onSave(seed, id, title, prompt) }, enabled = valid) {
                Text(stringResource(R.string.servitor_save_preset))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.servitor_cancel)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = id,
                    onValueChange = { id = it },
                    label = { Text(stringResource(R.string.servitor_preset_id)) },
                    singleLine = true,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.servitor_preset_title)) },
                    singleLine = true,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                PromptPicker(caps.prompts, prompt, { prompt = it })
                problem?.let {
                    Text(it.text(), color = MaterialTheme.colorScheme.error)
                }
                error?.let {
                    Text(it.wording(R.string.servitor_save_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        },
    )
}

@Composable
private fun SurfaceProblem.text(): String = when (this) {
    SurfaceProblem.Empty -> stringResource(R.string.servitor_problem_empty)
    SurfaceProblem.NoTools -> stringResource(R.string.servitor_problem_no_tools)
    SurfaceProblem.ReadOnlyNeedsPrompt -> stringResource(R.string.servitor_problem_read_only)
    SurfaceProblem.BrowserNeedsBash -> stringResource(R.string.servitor_problem_browser)
}
