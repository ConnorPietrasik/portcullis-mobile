package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.servitor.models.ModelCatalog
import top.pietrasik.portcullis.feature.servitor.models.ModelEntry
import top.pietrasik.portcullis.feature.servitor.models.SessionCapabilities
import top.pietrasik.portcullis.feature.servitor.models.SessionRow
import java.io.IOException

/** One session's settings: its model, its pin, its name, and what bodies the phone asks for. */
@Composable
fun SessionSettingsScreen(
    api: ServitorApi,
    sid: String,
    bodies: Bodies,
    onReleased: () -> Unit,
    onSessionGone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val row = remember(sid) { mutableStateOf<SessionRow?>(null) }
    var catalog by remember(sid) { mutableStateOf(Poll<ModelCatalog>()) }
    var launched by remember(sid) { mutableStateOf(Poll<SessionCapabilities>()) }
    var readError by remember(sid) { mutableStateOf<PollFailure?>(null) }
    var writeError by remember(sid) { mutableStateOf<PollFailure?>(null) }
    var attempt by remember(sid) { mutableIntStateOf(0) }
    var refreshing by remember(sid) { mutableStateOf(false) }
    // Loads and writes all write `row`, so they take turns: a load issued before a write lands
    // must not overwrite the write's answer.
    val loadMutex = remember(sid) { Mutex() }
    var switching by remember(sid) { mutableStateOf(false) }
    var pinning by remember(sid) { mutableStateOf(false) }
    var renaming by remember(sid) { mutableStateOf(false) }
    var editing by remember(sid) { mutableStateOf(false) }
    var draft by remember(sid) { mutableStateOf("") }

    fun report(failure: PollFailure?): Boolean = when {
        failure?.isSessionGone == true -> { onSessionGone(); true }
        failure?.isReleased == true -> { onReleased(); true }
        else -> false
    }

    suspend fun load() {
        refreshing = true
        try {
            loadMutex.withLock {
                val read = api.session(sid)
                if (report(read.failure)) return@withLock
                val body = read.body
                if (body == null) {
                    readError = read.failure ?: PollFailure.Unreachable(IOException("session read returned no row"))
                    return@withLock
                }
                row.value = body
                writeError = null
                val answer = api.models(sid)
                catalog = answer
                // A held catalog stands beside a refusal, so report and surface the failure
                // before the body is considered.
                if (report(answer.failure)) return@withLock
                readError = answer.failure
                val launchedAnswer = api.sessionCapabilities(sid)
                launched = launchedAnswer
                if (report(launchedAnswer.failure)) return@withLock
            }
        } finally {
            refreshing = false
        }
    }

    LaunchedEffect(sid, attempt) { load() }

    fun refresh() {
        if (refreshing) return
        scope.launch { load() }
    }

    fun switchModel(entry: ModelEntry) {
        if (switching) return
        switching = true
        scope.launch {
            try {
                loadMutex.withLock {
                    val answer = api.switchModel(sid, entry.provider, entry.id)
                    when {
                        report(answer.failure) -> Unit
                        answer.failure != null -> writeError = answer.failure
                        else -> answer.body?.let { switched ->
                            writeError = null
                            row.value?.let { row.value = it.copy(model = switched.model) }
                        }
                    }
                }
            } finally {
                switching = false
            }
        }
    }

    fun setStable(next: Boolean) {
        if (pinning) return
        pinning = true
        scope.launch {
            try {
                loadMutex.withLock {
                    val answer = api.setStable(sid, next)
                    when {
                        report(answer.failure) -> Unit
                        answer.failure != null -> writeError = answer.failure
                        answer.body != null -> {
                            val read = api.session(sid)
                            when {
                                report(read.failure) -> Unit
                                read.body != null -> {
                                    writeError = null
                                    readError = null
                                    row.value = read.body
                                }
                                else -> {
                                    // The write landed; only the read-back failed.
                                    writeError = null
                                    readError = read.failure
                                }
                            }
                        }
                    }
                }
            } finally {
                pinning = false
            }
        }
    }

    fun rename() {
        val next = draft.trim()
        if (renaming || next.isEmpty() || next == row.value?.displayName) return
        renaming = true
        scope.launch {
            try {
                loadMutex.withLock {
                    if (next == row.value?.displayName) return@withLock
                    val answer = api.rename(sid, next)
                    when {
                        report(answer.failure) -> Unit
                        answer.failure != null -> writeError = answer.failure
                        else -> answer.body?.let { renamed ->
                            writeError = null
                            row.value?.let { row.value = it.copy(displayName = renamed.displayName, named = renamed.named) }
                            editing = false
                        }
                    }
                }
            } finally {
                renaming = false
            }
        }
    }

    ScaffoldScreen(
        title = stringResource(R.string.servitor_session_settings),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        onRefresh = ::refresh,
        refreshing = refreshing,
    ) {
        val current = row.value
        if (current == null) {
            if (readError == null) Text(stringResource(R.string.servitor_settings_reading))
        } else {
            Slab(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (editing) {
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            modifier = Modifier.weight(1f),
                            enabled = !renaming,
                            singleLine = true,
                        )
                        Button(
                            onClick = ::rename,
                            enabled = !renaming && draft.trim().isNotEmpty() && draft.trim() != current.displayName,
                        ) { Text(stringResource(R.string.servitor_rename_save)) }
                        IconButton(onClick = { editing = false; draft = current.displayName }, enabled = !renaming) {
                            Icon(
                                painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.servitor_rename_cancel),
                            )
                        }
                    } else {
                        Text(current.displayName, modifier = Modifier.weight(1f))
                        IconButton(onClick = { draft = current.displayName; editing = true }) {
                            Icon(
                                painterResource(R.drawable.ic_edit),
                                contentDescription = stringResource(R.string.servitor_rename),
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.servitor_model))
                    ModelPicker(current, catalog, switching, ::switchModel, Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.servitor_pinned))
                    Switch(checked = current.stable, onCheckedChange = ::setStable, enabled = !pinning)
                }
            }
        }
        BodyPolicies(bodies)
        launched.body?.let { LaunchedWith(it) }
        launched.failure?.let {
            Text(
                it.wording(R.string.servitor_launched_unreadable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable { launched = Poll(launched.body) },
            )
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        }
        readError?.let {
            Text(
                it.wording(R.string.servitor_settings_unreadable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable { readError = null },
            )
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        }
        writeError?.let {
            Text(
                it.wording(R.string.servitor_settings_unwritable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable { writeError = null },
            )
        }
    }
}

/** The two body settings, this phone's own rather than the session's. */
@Composable
private fun BodyPolicies(bodies: Bodies) {
    Slab(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.servitor_bodies), style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PolicyRow(bodies, BodyKind.Tools, stringResource(R.string.servitor_tool_bodies))
            Spacer(Modifier.weight(1f))
            PolicyRow(bodies, BodyKind.Reasoning, stringResource(R.string.servitor_reasoning_bodies))
        }
    }
}

@Composable
private fun PolicyRow(bodies: Bodies, kind: BodyKind, label: String, modifier: Modifier = Modifier) {
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label)
        PolicyPicker(bodies, kind)
    }
}

@Composable
private fun PolicyPicker(bodies: Bodies, kind: BodyKind) {
    val current = bodies.policy(kind)
    var menu by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { menu = true }) { Text(stringResource(policyLabel(current))) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            BodyPolicy.entries.forEach { policy ->
                DropdownMenuItem(
                    text = { Text(stringResource(policyLabel(policy))) },
                    leadingIcon = if (policy == current) { { Text(CHECK_MARK) } } else null,
                    onClick = { menu = false; bodies.choose(kind, policy) },
                )
            }
        }
    }
}

private fun policyLabel(policy: BodyPolicy): Int = when (policy) {
    BodyPolicy.Auto -> R.string.servitor_policy_auto
    BodyPolicy.Always -> R.string.servitor_policy_always
    BodyPolicy.Never -> R.string.servitor_policy_never
}

/** What the session launched with, read-only. */
@Composable
private fun LaunchedWith(launched: SessionCapabilities) {
    Slab(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.servitor_launched_with), style = MaterialTheme.typography.titleSmall)
        Text(launched.preset ?: stringResource(R.string.servitor_launched_custom))
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val reading = MaterialTheme.typography.bodyMedium
        buildList {
            launched.capabilities.takeIf { it.isNotEmpty() }?.let { atoms ->
                add(stringResource(R.string.servitor_launched_atoms, atoms.joinToString(" · ") { it.id }))
            }
            add(
                stringResource(
                    R.string.servitor_launched_tools,
                    launched.tools.mode.value,
                    launched.tools.declared.joinToString(", "),
                ),
            )
            launched.tools.grantedButNotDeclared.takeIf { it.isNotEmpty() }?.let { granted ->
                add(stringResource(R.string.servitor_launched_tools_granted, granted.joinToString(", ")))
            }
            add(
                launched.prompt?.let { stringResource(R.string.servitor_launched_prompt, it) }
                    ?: stringResource(R.string.servitor_launched_no_prompt),
            )
            add(
                stringResource(
                    R.string.servitor_launched_flags,
                    if (launched.browser) stringResource(R.string.servitor_yes) else stringResource(R.string.servitor_no),
                    if (launched.lib) stringResource(R.string.servitor_yes) else stringResource(R.string.servitor_no),
                ),
            )
        }.forEach { line -> Text(line, style = reading, color = muted) }
    }
}

@Composable
private fun ModelPicker(
    current: SessionRow,
    catalog: Poll<ModelCatalog>,
    switching: Boolean,
    onSwitch: (ModelEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val model = current.model
    val label = model?.name ?: model?.let { "${it.provider}/${it.modelId}" }
        ?: stringResource(R.string.servitor_no_model)
    val models = catalog.body?.models.orEmpty()
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { menu = true }, enabled = !switching && models.isNotEmpty()) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            models.forEach { entry ->
                val isCurrent = model != null && model.provider == entry.provider && model.modelId == entry.id
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(entry.name)
                            Text(
                                "${entry.provider}/${entry.id}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    leadingIcon = if (isCurrent) { { Text(CHECK_MARK) } } else null,
                    onClick = { menu = false; if (!isCurrent) onSwitch(entry) },
                )
            }
        }
    }
}

private const val CHECK_MARK = "\u2713"
