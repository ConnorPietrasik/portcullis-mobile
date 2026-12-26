package top.pietrasik.portcullis.feature.servitor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.OnScreenEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.servitor.models.BrowserResizeBody
import top.pietrasik.portcullis.feature.servitor.models.BrowserScreen as BrowserScreenSize
import top.pietrasik.portcullis.feature.servitor.models.BrowserStatus

/** One session's browser: its status, start/stop/wipe, and the handoff. */
@Composable
fun BrowserScreen(
    api: ServitorApi,
    sid: String,
    onReleased: () -> Unit,
    onSessionGone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var status by remember(sid) { mutableStateOf(Poll<BrowserStatus>()) }
    var readError by remember(sid) { mutableStateOf<PollFailure?>(null) }
    var writeError by remember(sid) { mutableStateOf<PollFailure?>(null) }
    var attempt by remember(sid) { mutableIntStateOf(0) }
    var refreshing by remember(sid) { mutableStateOf(false) }
    // One browser write at a time.
    var acting by remember(sid) { mutableStateOf(false) }
    var confirmingWipe by remember(sid) { mutableStateOf(false) }
    var pendingResize by remember(sid) { mutableStateOf<Pair<Int, Int>?>(null) }
    var viewerOpen by remember(sid) { mutableStateOf(false) }
    val context = LocalContext.current
    val viewer = remember(sid) {
        RfbViewer(api, sid, { text ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
        }, onSessionGone)
    }
    // The pipe rides the screen: backgrounding the app closes it, so a viewer nobody looks at stops
    // pulling frames, and coming back opens a new one.
    OnScreenEffect(viewer, viewerOpen) {
        if (viewerOpen) {
            viewer.start()
            try {
                awaitCancellation()
            } finally {
                viewer.close()
            }
        }
    }
    // Loads and writes all write `status`, so they take turns: a load issued before a write
    // lands must not overwrite the write's answer.
    val loadMutex = remember(sid) { Mutex() }

    fun report(failure: PollFailure?): Boolean = when {
        failure?.isSessionGone == true -> { onSessionGone(); true }
        failure?.isReleased == true -> { onReleased(); true }
        else -> false
    }

    suspend fun refresh() {
        loadMutex.withLock {
            refreshing = true
            try {
                val answer = api.browserStatus(sid)
                if (report(answer.failure)) return@withLock
                // A failure leaves the last good status on screen; only a body replaces it.
                if (answer.body != null) {
                    status = answer
                    writeError = null
                }
                readError = answer.failure
            } finally {
                refreshing = false
            }
        }
    }

    LaunchedEffect(sid, attempt) { refresh() }

    fun reload() {
        if (!refreshing) scope.launch { refresh() }
    }

    // The write landed; the re-read is what the page shows. Runs under `loadMutex` from `act`.
    suspend fun afterWrite() {
        writeError = null
        val answer = api.browserStatus(sid)
        if (report(answer.failure)) return
        if (answer.body != null) status = answer
        readError = answer.failure
    }

    fun act(write: suspend () -> Poll<*>) {
        if (acting) return
        acting = true
        scope.launch {
            try {
                loadMutex.withLock {
                    val answer = write()
                    when {
                        report(answer.failure) -> Unit
                        answer.failure != null -> writeError = answer.failure
                        // Any non-failure answer re-reads: a 204 carries no body to gate on.
                        else -> afterWrite()
                    }
                }
            } finally {
                acting = false
            }
        }
    }

    if (viewerOpen) {
        BrowserViewer(viewer, onClose = { viewerOpen = false })
        return
    }
    ScaffoldScreen(
        title = stringResource(R.string.servitor_browser_page),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        onRefresh = ::reload,
        refreshing = refreshing,
    ) {
        val current = status.body
        if (current == null) {
            if (readError == null) Text(stringResource(R.string.servitor_browser_reading))
        } else {
            BrowserStatusSlab(current)
            BrowserControlsSlab(
                current = current,
                acting = acting,
                onStart = { act { api.browserEnsure(sid) } },
                onStop = { act { api.browserStop(sid) } },
                onWipe = { confirmingWipe = true },
                onTakeControl = { viewerOpen = true },
            )
            if (current.up) {
                ResizeSlab(
                    current = current,
                    acting = acting,
                    onResize = { width, height ->
                        if (resizeNeedsConfirm(current.screen, width, height)) {
                            pendingResize = width to height
                        } else {
                            act { api.browserResize(sid, BrowserResizeBody(width, height)) }
                        }
                    },
                    onFill = { act { api.browserResize(sid, BrowserResizeBody(maximized = true)) } },
                )
            }
            pendingResize?.let { (width, height) ->
                AlertDialog(
                    onDismissRequest = { pendingResize = null },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingResize = null
                            act { api.browserResize(sid, BrowserResizeBody(width, height)) }
                        }) { Text(stringResource(R.string.servitor_browser_resize)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingResize = null }) {
                            Text(stringResource(R.string.servitor_cancel))
                        }
                    },
                    title = { Text(stringResource(R.string.servitor_browser_resize_ask_title)) },
                    text = {
                        val screen = current.screen
                        Text(
                            if (screen != null) {
                                stringResource(
                                    R.string.servitor_browser_resize_past_display,
                                    screen.width, screen.height, width, height,
                                )
                            } else {
                                stringResource(R.string.servitor_browser_resize_unknown_display, width, height)
                            },
                        )
                    },
                )
            }
            HandoffSlab(current, acting) { act { api.browserClearHandoff(sid) } }
            if (confirmingWipe) {
                AlertDialog(
                    onDismissRequest = { confirmingWipe = false },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmingWipe = false
                            act { api.browserWipe(sid) }
                        }) { Text(stringResource(R.string.servitor_browser_wipe)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmingWipe = false }) {
                            Text(stringResource(R.string.servitor_cancel))
                        }
                    },
                    title = { Text(stringResource(R.string.servitor_browser_wipe_title)) },
                    text = { Text(stringResource(R.string.servitor_browser_wipe_text)) },
                )
            }
        }
        readError?.let {
            // With no status on screen the error is not dismissible: the retry beside it is
            // the only way back, and dismissing would strand the page on "Reading…".
            Text(
                it.wording(R.string.servitor_browser_unreadable),
                color = MaterialTheme.colorScheme.error,
                modifier = if (current != null) Modifier.clickable { readError = null } else Modifier,
            )
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        }
        writeError?.let {
            Text(
                it.wording(R.string.servitor_browser_unwritable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable { writeError = null },
            )
        }
    }
}

@Composable
private fun BrowserStatusSlab(current: BrowserStatus) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Slab(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.servitor_browser_status), style = MaterialTheme.typography.titleSmall)
        Text(
            if (current.up) stringResource(R.string.servitor_browser_up) else stringResource(R.string.servitor_browser_down),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(stringResource(R.string.servitor_browser_slot, current.slot), style = MaterialTheme.typography.bodySmall, color = muted)
        Text(
            LocalResources.current.getQuantityString(R.plurals.servitor_browser_processes, current.processes, current.processes),
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        when {
            !current.profile.exists ->
                Text(stringResource(R.string.servitor_browser_no_profile), style = MaterialTheme.typography.bodySmall, color = muted)
            current.profile.ageDays != null ->
                Text(stringResource(R.string.servitor_browser_profile_age, current.profile.ageDays.toPlainString()), style = MaterialTheme.typography.bodySmall, color = muted)
            else ->
                Text(stringResource(R.string.servitor_browser_profile_present), style = MaterialTheme.typography.bodySmall, color = muted)
        }
        current.problems.forEach { problem ->
            Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun BrowserControlsSlab(
    current: BrowserStatus,
    acting: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onWipe: () -> Unit,
    onTakeControl: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onTakeControl, enabled = !acting && current.up, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.servitor_browser_take_control))
        }
        Button(onClick = onStart, enabled = !acting && !current.up, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.servitor_browser_start))
        }
        Button(onClick = onStop, enabled = !acting && (current.up || current.processes > 0), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.servitor_browser_stop))
        }
        TextButton(onClick = onWipe, enabled = !acting && current.profile.exists, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.servitor_browser_wipe), color = MaterialTheme.colorScheme.error)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResizeSlab(
    current: BrowserStatus,
    acting: Boolean,
    onResize: (Int, Int) -> Unit,
    onFill: () -> Unit,
) {
    var customW by remember { mutableStateOf("") }
    var customH by remember { mutableStateOf("") }
    var badCustom by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Slab(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.servitor_browser_resize), style = MaterialTheme.typography.titleSmall)
        val window = current.window
        Text(
            when {
                window == null -> stringResource(R.string.servitor_browser_window_unknown)
                current.screen != null -> stringResource(
                    R.string.servitor_browser_window_display,
                    window.width, window.height, current.screen.width, current.screen.height,
                )
                else -> stringResource(R.string.servitor_browser_window_display_unknown, window.width, window.height)
            },
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ResizePresets.forEach { preset ->
                TextButton(onClick = { onResize(preset.width, preset.height) }, enabled = !acting) {
                    Text(
                        if (preset.width == 390 && preset.height == 844) {
                            stringResource(R.string.servitor_browser_preset_phone)
                        } else {
                            "${preset.width}×${preset.height}"
                        },
                    )
                }
            }
        }
        Button(onClick = onFill, enabled = !acting, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.servitor_browser_fill_display))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = customW,
                onValueChange = { customW = it; badCustom = false },
                label = { Text(stringResource(R.string.servitor_browser_custom_width)) },
                singleLine = true,
                enabled = !acting,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            Text("×", modifier = Modifier.align(Alignment.CenterVertically))
            OutlinedTextField(
                value = customH,
                onValueChange = { customH = it; badCustom = false },
                label = { Text(stringResource(R.string.servitor_browser_custom_height)) },
                singleLine = true,
                enabled = !acting,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    val size = parseCustomSize(customW, customH)
                    if (size == null) badCustom = true else onResize(size.first, size.second)
                },
                enabled = !acting,
            ) { Text(stringResource(R.string.servitor_browser_apply)) }
        }
        if (badCustom) {
            Text(
                stringResource(R.string.servitor_browser_resize_range),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private data class ResizePreset(val width: Int, val height: Int)

private val ResizePresets = listOf(
    ResizePreset(390, 844),
    ResizePreset(800, 600),
    ResizePreset(1440, 900),
    ResizePreset(1920, 1080),
    ResizePreset(2560, 1440),
)

/** A grow past a known display, or any size past an unknown one, re-raises the stack — so it asks first. */
internal fun resizeNeedsConfirm(screen: BrowserScreenSize?, width: Int, height: Int): Boolean =
    screen == null || width > screen.width || height > screen.height

/** A custom size inside the server's range, or null. The server enforces the range too; this only keeps the input honest. */
internal fun parseCustomSize(width: String, height: String): Pair<Int, Int>? {
    val w = width.trim().toIntOrNull() ?: return null
    val h = height.trim().toIntOrNull() ?: return null
    return if (w in RESIZE_MIN_W..RESIZE_MAX_W && h in RESIZE_MIN_H..RESIZE_MAX_H) w to h else null
}

private const val RESIZE_MIN_W = 320
private const val RESIZE_MAX_W = 2560
private const val RESIZE_MIN_H = 240
private const val RESIZE_MAX_H = 1440

@Composable
private fun HandoffSlab(current: BrowserStatus, acting: Boolean, onClear: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Slab(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.servitor_browser_handoff_title), style = MaterialTheme.typography.titleSmall)
        val note = current.handoff
        if (note == null) {
            Text(stringResource(R.string.servitor_browser_handoff_none), style = MaterialTheme.typography.bodySmall, color = muted)
        } else {
            Text(note, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onClear, enabled = !acting, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.servitor_browser_clear_handoff))
            }
        }
    }
}
