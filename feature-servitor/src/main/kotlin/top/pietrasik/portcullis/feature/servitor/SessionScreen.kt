package top.pietrasik.portcullis.feature.servitor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.highlightedCodeBlock
import com.mikepenz.markdown.compose.elements.highlightedCodeFence
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.StreamingMarkdownState
import com.mikepenz.markdown.model.markdownAnimations
import com.mikepenz.markdown.model.rememberMarkdownState
import com.mikepenz.markdown.model.rememberStreamingMarkdownState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.network.NetworkMetering
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.OnScreenEffect
import top.pietrasik.portcullis.core.ui.ReadingState
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.servitor.models.DialogAnswerBody
import top.pietrasik.portcullis.feature.servitor.models.ExtensionDialog
import top.pietrasik.portcullis.feature.servitor.models.Msg
import top.pietrasik.portcullis.feature.servitor.models.SessionRow
import top.pietrasik.portcullis.feature.servitor.models.ToolImage

/** One session: transcript, live tail, controls. No polling; reads follow ask changes and settles. */
@Composable
fun SessionScreen(
    api: ServitorApi,
    sid: String,
    name: String,
    bodies: Bodies,
    frames: FramesPref,
    metering: NetworkMetering,
    seen: SeenOutbox,
    uploads: Uploads,
    onOpenFiles: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenSettings: () -> Unit,
    onReleased: () -> Unit,
    onSessionGone: () -> Unit,
) {
    val uploadPicker = remember(sid) { UploadPickerState() }
    val link by metering.metering.collectAsState()
    val panels = remember(sid) { Panels() }
    val fold = remember(sid) { Fold() }
    val dialogs = remember(sid) { PendingDialogs() }
    val files = remember(sid) { SessionFiles() }
    val attachments = uploads.attachments(sid)
    val handoff = remember(sid) { mutableStateOf<String?>(null) }
    val row = remember(sid) { mutableStateOf<SessionRow?>(null) }
    val browser = remember(sid) { BrowserView() }
    // Settings half of the ask; a metered link stops asking for bodies it was asking for.
    val categories = openingAsk(bodies.policy(BodyKind.Tools), bodies.policy(BodyKind.Reasoning), link)
    // Live ask: sessionDetail compares each change entry by entry, so a `think:` buy
    // re-fetches the snapshot without re-opening the tail.
    val askFlow = remember(sid) { MutableStateFlow<List<String>>(categories + panels.entries) }
    LaunchedEffect(categories, panels.entries) { askFlow.value = categories + panels.entries }

    var reopened by remember(sid) { mutableIntStateOf(0) }
    var attempt by remember(sid) { mutableIntStateOf(0) }
    var poll by remember(sid) { mutableStateOf(Poll<Transcript>()) }
    OnScreenEffect(api, sid, attempt, reopened) {
        sessionDetail(api, sid, askFlow, fold, dialogs, handoff, files, row, browser, frames.on) { reopened++ }.collect { poll = it }
    }
    LaunchedEffect(files.state.value.body, files.delta) {
        files.state.value.body?.let { listed ->
            if (files.delta) attachments.retainOutbox(listed.outboxPaths) else attachments.retain(listed.agentPaths)
        }
    }
    RefusalEffect(poll.failure.isSessionGone, onSessionGone)
    RefusalEffect(poll.failure.isReleased, onReleased)
    RefusalEffect(files.state.value.failure.isSessionGone, onSessionGone)
    RefusalEffect(files.state.value.failure.isReleased, onReleased)

    val scope = rememberCoroutineScope()
    // Read the fold, not `poll`: the composer writes between frames.
    val transcript = fold.transcript.value
    val running = transcript.running
    var control by remember(sid) { mutableStateOf<PollFailure?>(null) }
    var abortFailed by remember(sid) { mutableStateOf(false) }
    // One stop at a time.
    var stopping by remember(sid) { mutableStateOf(false) }
    var forking by remember(sid) { mutableStateOf(false) }
    var sending by remember(sid) { mutableStateOf(false) }
    // Bumped on each fork: a naming read started on the old branch is stale once it lands.
    var branch by remember(sid) { mutableIntStateOf(0) }
    var forkCancelled by remember(sid) { mutableStateOf(false) }
    var forkFailed by remember(sid) { mutableStateOf(false) }
    // The forked message's text, for the composer to pick up once.
    var prefill by remember(sid) { mutableStateOf<String?>(null) }

    fun dismiss() {
        control = null
        abortFailed = false
        forkCancelled = false
        forkFailed = false
    }

    var answering by remember(sid) { mutableStateOf<Set<String>>(emptySet()) }

    fun answer(dialog: ExtensionDialog, body: DialogAnswerBody) {
        if (dialog.id in answering || forking || stopping) return
        answering = answering + dialog.id
        scope.launch {
            try {
                val result = api.answerDialog(sid, dialog.id, body)
                when {
                    result.failure?.isSessionGone == true -> onSessionGone()
                    // 404 names the session as well as the dialog: the row read runs first
                    // server-side, so probe the row before deciding which it was.
                    (result.failure as? PollFailure.Refused)?.status == 404 -> {
                        val read = api.session(sid)
                        when {
                            read.failure?.isSessionGone == true -> onSessionGone()
                            read.failure?.isReleased == true -> onReleased()
                            read.body != null -> dialogs.answered(dialog.id)
                            else -> control = read.failure ?: result.failure
                        }
                    }
                    // No live process: no parked dialogs either.
                    (result.failure as? PollFailure.Refused)?.status == 409 -> dialogs.refresh(emptyList())
                    result.body != null -> dialogs.answered(dialog.id)
                    else -> control = result.failure
                }
            } finally {
                answering = answering - dialog.id
            }
        }
    }

    var namingInFlight by remember(sid) { mutableStateOf<Set<String>>(emptySet()) }

    // A settled minted row has no entry id yet: one branch read names it, and the
    // read is what buys its reasoning. A row still being written has no entry at all.
    fun requestNaming(id: String) {
        if (forking || id in namingInFlight) return
        namingInFlight = namingInFlight + id
        val epoch = branch
        scope.launch {
            try {
                val before = fold.transcript.value.rows.filter { it.id == id }
                if (before.isEmpty()) return@launch
                val beforeIds = fold.transcript.value.rows.map { it.id }.toSet()
                val answer = api.messages(sid, askFlow.value)
                // A fork in between swapped the branch: the re-attach reports any refusal.
                if (epoch != branch) return@launch
                when {
                    answer.failure?.isSessionGone == true -> onSessionGone()
                    answer.failure?.isReleased == true -> onReleased()
                    else -> {
                        answer.body?.let { fold.snapshot(it.messages) }
                        if (answer.failure != null) control = answer.failure
                        else before.forEach { minted ->
                            fold.namedFor(minted, beforeIds)?.let { panels.buy(Ask.message(it.id)) }
                        }
                    }
                }
            } finally {
                namingInFlight = namingInFlight - id
            }
        }
    }

    // Fork rewinds this session in place: drop the old branch, re-attach, and prefill the
    // forked message for editing. The re-attach's own refusal handling leaves on 401/404.
    fun fork(entryId: String, text: String) {
        if (forking || stopping || sending || namingInFlight.isNotEmpty() || answering.isNotEmpty()) return
        dismiss()
        forking = true
        scope.launch {
            try {
                val answer = api.fork(sid, entryId)
                when {
                    answer.failure?.isSessionGone == true -> onSessionGone()
                    answer.failure?.isReleased == true -> onReleased()
                    answer.failure != null -> control = answer.failure
                    answer.body?.cancelled == true -> forkCancelled = true
                    answer.body?.forked == true -> {
                        branch++
                        fold.running = false
                        panels.reset()
                        dialogs.reset()
                        answering = emptySet()
                        handoff.value = null
                        fold.snapshot(emptyList(), keepLive = false)
                        prefill = text
                        reopened++
                    }
                    else -> forkFailed = true
                }
            } finally {
                forking = false
            }
        }
    }

    fun setFrames(on: Boolean) {
        val epoch = browser.beginTell()
        frames.choose(on)
        if (!on) browser.clear()
        scope.launch {
            val answer = api.browserWatch(sid, on)
            if (answer.body != null && on) epoch?.let(browser::markTold) else epoch?.let(browser::endTell)
        }
    }

    fun abort() {
        if (stopping || forking) return
        dismiss()
        stopping = true
        scope.launch {
            try {
                val answer = api.abort(sid)
                when {
                    answer.failure.isSessionGone -> onSessionGone()
                    answer.failure.isReleased -> onReleased()
                    answer.failure != null -> control = answer.failure
                    answer.body?.ok == false -> abortFailed = true
                }
            } finally {
                stopping = false
            }
        }
    }

    ScaffoldScreen(
        title = row.value?.displayName ?: name,
        onTitleClick = onOpenSettings,
        titleStyle = MaterialTheme.typography.titleMedium,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        actions = {
            if (row.value?.browser == true) {
                BrowserMark(up = browser.status.value.body?.up == true, handoff = handoff.value, onClick = onOpenBrowser)
            }
            if (running) {
                TextButton(onClick = ::abort, enabled = !stopping && !forking) { Text(stringResource(R.string.servitor_abort)) }
            }
            val outbox = files.state.value.body?.outbox.orEmpty()
            FilesIcon(outbox.isNotEmpty(), seen.hasUnseen(sid, outbox), onOpenFiles)
        },
    ) {
        val failure = poll.failure
        if (row.value?.browser == true) {
            BrowserStrip(browser, frames.on.value, onOpen = { setFrames(true) }, onClose = { setFrames(false) })
        }
        Column(Modifier.weight(1f)) {
            val rows = transcript.rows
            ReadingState(
                if (poll.body == null && rows.isEmpty()) null else rows,
                failure?.wording(R.string.servitor_session_unreadable),
                stringResource(R.string.servitor_session_reading),
            ) {
                if (rows.isEmpty()) EmptyState(stringResource(R.string.servitor_session_empty))
                else TranscriptList(rows, panels, ::requestNaming, ::fork, forking || stopping || sending || namingInFlight.isNotEmpty())
            }
        }
        if (failure != null) {
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.servitor_retry)) }
        }
        val notice = if (forkCancelled) stringResource(R.string.servitor_fork_cancelled)
            else if (forkFailed) stringResource(R.string.servitor_fork_failed)
            else if (abortFailed) stringResource(R.string.servitor_abort_failed)
            else control?.let { it.wording(R.string.servitor_session_unreadable) }
        notice?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.clickable { dismiss() })
        }
        DialogCard(dialogs, answering, forking || stopping, ::answer)
        val uploadManager = uploads.forSid(sid)
        val attachedItems = attachments.items.value
        UploadProgress(uploadManager, api, sid)
        AttachedFiles(
            attachedItems,
            sending = sending,
            onRemove = { attachments.remove(it) },
        )
        UploadPicker(
            api, sid, uploadManager, metering, uploadPicker,
            onUploaded = { landed -> landed?.let { attachments.add("inbox/$it") } },
            onUploadFailure = { failure ->
                when {
                    failure.isSessionGone -> onSessionGone()
                    failure.isNoSuchSession -> onReleased()
                }
            },
        )
        Composer(
            api = api,
            sid = sid,
            running = running,
            busy = forking,
            sending = sending,
            onSendingChange = { sending = it },
            prefill = prefill,
            onPrefill = { prefill = null },
            attached = attachedItems,
            onSent = { sent -> attachments.removeAll(sent) },
            onSessionGone = onSessionGone,
            onReleased = onReleased,
            // Said at once, so a `message_start` echo dedups against it; frames own `running`
            // from the answer on and correct a wrong guess.
            onUpload = { uploadPicker.request++ },
            onSaid = fold::say,
            onRetract = fold::retract,
            onStarted = { fold.running = true },
        )
    }
}

/** Per-part: whether its body is held (ask) and whether it is open (drawing). The ask only grows. */
internal class Panels {

    var entries by mutableStateOf(emptySet<String>())
        private set

    private val shut = mutableStateMapOf<String, Boolean>()

    fun shown(key: String) = shut[key] != true

    fun fold(key: String) {
        shut[key] = shown(key)
    }

    fun buy(entry: String?) {
        if (entry != null) entries = entries + entry
    }

    /** A fork swaps the branch: its ask and fold state belong to the old one. */
    fun reset() {
        entries = emptySet()
        shut.clear()
    }
}

/** The transcript, followed at the tail unless the human has dragged up to read it. */
@Composable
private fun TranscriptList(rows: List<Row>, panels: Panels, onNaming: (String) -> Unit, onFork: (String, String) -> Unit, busy: Boolean) {
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val follow = remember(density) { Follow(with(density) { FollowLetGo.roundToPx() }) }
    // All rows' content size: any part grows without the row count moving, including a live
    // message behind a steer row, which the last row alone would miss.
    val content = rows.sumOf { row -> row.parts.sumOf { it.body.length + it.arguments.length + (it.result?.text?.length ?: 0) } }
    // One flow: the tail check lands with the baseline it re-baselines.
    LaunchedEffect(list, follow) {
        snapshotFlow {
            val info = list.layoutInfo
            Triple(
                list.isScrollInProgress,
                info.visibleItemsInfo.map { Visible(it.index, it.offset, it.size, info.mainAxisItemSpacing) },
                !list.canScrollForward,
            )
        }.collect { (moving, visible, atTail) -> follow.moved(moving, visible, atTail) }
    }
    // Transcript height and a tick on any row's size, so the follow re-runs as the keyboard,
    // parsing and pictures change them.
    val height = remember { mutableIntStateOf(0) }
    var measured by remember { mutableIntStateOf(0) }
    LaunchedEffect(rows.size, content, height.intValue, measured, follow) {
        if (!follow.following || rows.isEmpty()) return@LaunchedEffect
        // A screen at a time, a frame apart, until the bottom or a drag up.
        while (follow.following) {
            // Wait out a scroll in progress: a Default scroll would be cancelled by it.
            if (list.isScrollInProgress) {
                withFrameNanos { }
                continue
            }
            val last = list.layoutInfo.visibleItemsInfo.lastOrNull() ?: break
            val viewport = list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset
            val below = if (last.index == rows.lastIndex) last.offset + last.size - viewport else viewport
            if (below <= 0) break
            var moved = 0f
            try {
                list.scroll(MutatePriority.Default) { moved = scrollBy(below.toFloat()) }
            } catch (e: CancellationException) {
                // A drag starting in the gap above cancels this Default scroll, not the effect.
                if (!currentCoroutineContext().isActive) throw e
                withFrameNanos { }
                continue
            }
            if (moved <= 0f) break
            withFrameNanos { }
        }
    }
    val ordinals = reasoningOrdinals(rows)
    LazyColumn(
        Modifier.fillMaxWidth().onSizeChanged { height.intValue = it.height },
        state = list,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(rows, key = { it.id }) { row ->
            RowView(
                row = row,
                panels = panels,
                onNaming = onNaming,
                ordinalFor = { at -> ordinals[row.id to at] ?: at },
                onFork = onFork,
                busy = busy,
                modifier = Modifier.onSizeChanged { measured++ },
            )
        }
    }
}

@Composable
private fun RowView(row: Row, panels: Panels, onNaming: (String) -> Unit, ordinalFor: (Int) -> Int, onFork: (String, String) -> Unit, busy: Boolean, modifier: Modifier = Modifier) {
    Slab(modifier.fillMaxWidth()) {
        row.parts.forEachIndexed { at, part -> PartView(row, part, partKey(row, at, part, ordinalFor(at)), panels, onNaming, onFork, busy) }
    }
}

/** Fold key: call id for calls, transcript ordinal for reasoning (no id of its own). */
internal fun partKey(row: Row, at: Int, part: Part, reasoningOrdinal: Int): String = when {
    part.toolCallId != null -> part.toolCallId
    part.kind == PartKind.Reasoning -> "reasoning:$reasoningOrdinal"
    else -> "${row.id}/$at"
}

/** Each reasoning part's place in the transcript, by `(row id, part index)`. */
internal fun reasoningOrdinals(rows: List<Row>): Map<Pair<String, Int>, Int> {
    val ordinals = mutableMapOf<Pair<String, Int>, Int>()
    var next = 0
    rows.forEach { row ->
        row.parts.forEachIndexed { at, part ->
            if (part.kind == PartKind.Reasoning) ordinals[row.id to at] = next++
        }
    }
    return ordinals
}

@Composable
private fun PartView(row: Row, part: Part, key: String, panels: Panels, onNaming: (String) -> Unit, onFork: (String, String) -> Unit, busy: Boolean) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // Held, not rebuilt per delta: a new set discards the renderer's parse.
    val components = remember {
        markdownComponents(table = ::WeightedTable, codeBlock = highlightedCodeBlock, codeFence = highlightedCodeFence)
    }
    when (part.kind) {
        // Only assistant prose is markdown.
        PartKind.Prose -> if (row.role == Msg.Role.assistant) {
            Prose(part.body, components, row.live)
        } else if (part.body.isEmpty() && part.bodyChars != null) {
            Text(
                charsWithheld(part.bodyChars),
                style = MaterialTheme.typography.labelSmall,
                color = muted,
            )
        } else if (row.role == Msg.Role.user) {
            UserText(row, part, onFork, busy)
        } else {
            SelectionContainer {
                Text(part.body, style = MaterialTheme.typography.bodyMedium)
            }
        }

        PartKind.Reasoning -> {
            val held = part.body.isNotEmpty()
            // Size is a withholding claim only when nothing is held.
            PartLabel(
                text = stringResource(R.string.servitor_reasoning) +
                    if (held) "" else part.bodyChars?.let { " · " + charsWithheld(it) }.orEmpty(),
                key = key,
                entry = if (row.minted) null else Ask.message(row.id),
                held = held,
                panels = panels,
                onNaming = if (row.minted && !row.live) ({ onNaming(row.id) }) else null,
            )
            if (held && panels.shown(key)) SelectionContainer {
                Text(part.body, style = MaterialTheme.typography.bodySmall, color = muted)
            }
        }

        PartKind.Call -> {
            // One id buys arguments and output together.
            val call = part.toolCallId?.let(Ask::call)
            val output = part.result
            // Meters only: tap buys, nothing to fold. Pictures count as held only with bytes.
            val held = part.arguments.isNotEmpty() || output?.text?.isNotEmpty() == true ||
                output?.images?.any { it.data != null } == true
            PartLabel(
                text = part.toolName ?: stringResource(R.string.servitor_call),
                key = key,
                entry = call,
                held = held,
                panels = panels,
                style = MaterialTheme.typography.titleSmall,
            )
            if (panels.shown(key)) {
                if (part.arguments.isNotEmpty()) Monospace(part.arguments, "$key/arguments")
                if (part.arguments.isEmpty() && part.argumentsChars != null) {
                    Buy(charsWithheld(part.argumentsChars), call, panels)
                }
                output?.let {
                    if (it.text.isNotEmpty()) Monospace(it.text, "$key/result")
                    if (it.error) Text(stringResource(R.string.servitor_failed), color = MaterialTheme.colorScheme.error)
                    // Only shown panels decode pictures.
                    it.images.filter { image -> image.data != null }.forEach { image -> ToolPicture(image) }
                    it.images.filter { image -> image.data == null }.takeIf { meters -> meters.isNotEmpty() }?.let { meters ->
                        Buy(pictures(meters.size), call, panels)
                    }
                    if (it.text.isEmpty() && it.chars != null) {
                        Buy(charsWithheld(it.chars), call, panels)
                    }
                }
            }
        }
    }
}

/** Assistant prose: streaming while live, settled parse once settled. The streaming rendering
 * stands until the settled parse lands, and a settled re-read keeps its last parse. */
@Composable
private fun Prose(body: String, components: MarkdownComponents, live: Boolean) {
    // The body is parsed only once settled; while live the settled state holds the empty parse.
    val settledState = rememberMarkdownState(content = if (live) "" else body, retainState = true)
    val settledValue = settledState.state.collectAsState().value
    val useSettled = !live && settledValue is State.Success &&
        (settledValue.content == body || settledValue.content.isNotEmpty())
    if (useSettled) {
        SelectionContainer {
            Markdown(
                markdownState = settledState,
                components = components,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    } else {
        val streaming = StreamingSide(body, live)
        streaming?.let { state ->
            SelectionContainer {
                // Streaming only: no size animation.
                Markdown(
                    streamingMarkdownState = state,
                    components = components,
                    animations = markdownAnimations(animateTextSize = { this }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** Double-buffered streaming state: a body that does not extend what was fed builds the other
 * slot, and the displayed slot stands until the new one is fed. */
@Composable
private fun StreamingSide(body: String, live: Boolean): StreamingMarkdownState? {
    var active by remember { mutableIntStateOf(0) }
    var epoch0 by remember { mutableIntStateOf(0) }
    var epoch1 by remember { mutableIntStateOf(0) }
    var slotStates by remember {
        mutableStateOf<Array<StreamingMarkdownState?>>(arrayOfNulls<StreamingMarkdownState>(2))
    }
    var fed by remember { mutableStateOf(arrayOf("", "")) }
    var building by remember { mutableStateOf<Int?>(null) }
    key(epoch0) {
        val state = rememberStreamingMarkdownState()
        SideEffect { if (slotStates[0] !== state) slotStates = slotStates.copyOf().also { it[0] = state } }
    }
    key(epoch1) {
        val state = rememberStreamingMarkdownState()
        SideEffect { if (slotStates[1] !== state) slotStates = slotStates.copyOf().also { it[1] = state } }
    }
    LaunchedEffect(body, live, active, building, slotStates) {
        if (!live) return@LaunchedEffect
        val currentBuilding = building
        val target = currentBuilding ?: active
        val state = slotStates[target] ?: return@LaunchedEffect
        when (val suffix = proseSuffix(fed[target], body)) {
            null -> {
                val next = currentBuilding ?: 1 - active
                building = next
                fed = fed.copyOf().also { it[next] = "" }
                if (next == 0) epoch0++ else epoch1++
                slotStates = slotStates.copyOf().also { it[next] = null }
            }
            else -> {
                if (suffix.isNotEmpty()) {
                    state.append(suffix)
                    fed = fed.copyOf().also { it[target] = body }
                }
                // Empty suffix while building means an empty body: the fresh slot is already empty.
                if (currentBuilding != null) {
                    active = currentBuilding
                    building = null
                }
            }
        }
    }
    return slotStates[active]
}

internal fun proseSuffix(fed: String, body: String): String? =
    if (body.startsWith(fed)) body.substring(fed.length) else null

/** A user's message: long-press forks (once the server has named it) or copies the whole message.
 * Not a SelectionContainer: its long-press is the menu's, and the two do not share a gesture. */
@Composable
private fun UserText(row: Row, part: Part, onFork: (String, String) -> Unit, busy: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Box {
        Text(
            part.body,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { menu = true }),
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (!row.minted && part.body.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.servitor_fork_here)) },
                    enabled = !busy,
                    onClick = { menu = false; onFork(row.id, part.body) },
                )
            }
            if (part.body.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.servitor_copy_message)) },
                    onClick = {
                        menu = false
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText(null, part.body))
                        Toast.makeText(context, R.string.servitor_copied, Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }
}

/** A visible item, snapshotted to plain values. */
internal data class Visible(val index: Int, val offset: Int, val size: Int, val spacing: Int)

internal class Follow(private val letGo: Int) {

    var following = true
        private set

    private var visible: List<Visible> = emptyList()
    private var back = 0

    fun moved(moving: Boolean, visible: List<Visible>, atTail: Boolean) {
        val from = this.visible
        this.visible = visible
        if (moving && from.isNotEmpty() && visible.isNotEmpty()) {
            // The topmost item in both passes: its offset moves with the scroll and with any
            // growth of items above it; its own growth and growth below it do not move it.
            val delta = delta(from, visible)
            if (delta != null) {
                back = (back + delta).coerceAtLeast(0)
                if (back >= letGo) following = false
            }
        }
        if (atTail) {
            following = true
            back = 0
        }
    }

    /** Scroll back since [from], or a bound on it when the windows no longer overlap. */
    private fun delta(from: List<Visible>, to: List<Visible>): Int? {
        val before = from.associateBy { it.index }
        to.firstOrNull { it.index in before }?.let { return it.offset - before.getValue(it.index).offset }
        return when {
            // Above the old window: the gap below its last item.
            to.last().index < from.first().index -> to.last().offset + to.last().size + to.last().spacing - from.first().offset
            // Below the old window: the gap above its first item.
            to.first().index > from.last().index -> to.first().offset - (from.last().offset + from.last().size + from.last().spacing)
            else -> null
        }
    }
}

/** How far the transcript has to be scrolled back before the follow lets go: an inch. */
private val FollowLetGo = 160.dp

/** Part label: tap folds what is held, buys what is not. Mark only when held. */
@Composable
private fun PartLabel(
    text: String,
    key: String,
    entry: String?,
    held: Boolean,
    panels: Panels,
    style: TextStyle = MaterialTheme.typography.labelSmall,
    onNaming: (() -> Unit)? = null,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (held || entry != null || onNaming != null) {
                    Modifier.clickable(interactionSource = null, indication = ripple()) {
                        if (held) panels.fold(key) else if (entry != null) panels.buy(entry) else onNaming?.invoke()
                    }
                } else {
                    Modifier
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = style, color = muted, modifier = Modifier.weight(1f))
        if (held) Text(if (panels.shown(key)) OPEN_MARK else SHUT_MARK, style = style, color = muted)
    }
}

@Composable
private fun charsWithheld(count: Int): String =
    LocalResources.current.getQuantityString(R.plurals.servitor_chars_withheld, count, count)

@Composable
private fun pictures(count: Int): String =
    LocalResources.current.getQuantityString(R.plurals.servitor_pictures, count, count)

/** A meter's line: the tap is what buys the body it says is not showing. */
@Composable
private fun Buy(label: String, entry: String?, panels: Panels) {
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (entry == null) Modifier else Modifier.clickable { panels.buy(entry) },
    )
}

/** Tool picture, decoded only while its panel is shown. */
@Composable
private fun ToolPicture(image: ToolImage) {
    val bitmap by produceState<Bitmap?>(initialValue = null, image.data) {
        value = withContext(Dispatchers.IO) { decodePicture(image.data) }
    }
    val decoded = bitmap
    if (decoded != null) {
        Image(
            bitmap = decoded.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun decodePicture(data: String?): Bitmap? = runCatching {
    val bytes = Base64.decode(data, Base64.DEFAULT)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > PictureMaxSide) sample *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

private const val PictureMaxSide = 1024

/** Tool text, capped at [BodyChars] until expanded. */
@Composable
private fun Monospace(text: String, identity: String) {
    var all by remember(identity) { mutableStateOf(false) }
    val cut = !all && text.length > BodyChars
    SelectionContainer {
        Text(
            text = if (cut) text.take(BodyChars) else text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (cut) TextButton(onClick = { all = true }) { Text(stringResource(R.string.servitor_more)) }
}

private const val BodyChars = 800

private const val OPEN_MARK = "\u25BE"
private const val SHUT_MARK = "\u25B8"

@Composable
private fun AttachedFiles(items: List<String>, sending: Boolean, onRemove: (String) -> Unit) {
    if (items.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEach { path ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    attachmentMarker(path),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                UploadAction("\u2715", enabled = !sending) { onRemove(path) }
            }
        }
    }
}

/** One field, and whichever of the three writes the next tap is. */
@Composable
private fun Composer(
    api: ServitorApi,
    sid: String,
    running: Boolean,
    busy: Boolean,
    sending: Boolean,
    onSendingChange: (Boolean) -> Unit,
    prefill: String?,
    onPrefill: () -> Unit,
    attached: List<String>,
    onSent: (List<String>) -> Unit,
    onUpload: () -> Unit,
    onSessionGone: () -> Unit,
    onReleased: () -> Unit,
    /** Optimistic row for the tap, before the answer: returns its id for [onRetract]. */
    onSaid: (String) -> String,
    onRetract: (String) -> Unit,
    /** The answer started a run. */
    onStarted: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable(sid) { mutableStateOf("") }
    var refused by remember(sid) { mutableStateOf<PollFailure?>(null) }
    var idle by remember(sid) { mutableStateOf(false) }

    // A fork hands the forked message back for editing.
    LaunchedEffect(prefill) {
        if (prefill != null) {
            typed = prefill
            refused = null
            idle = false
            onPrefill()
        }
    }

    fun send(queue: Boolean) {
        val text = typed.trim()
        val outgoing = attachedMessage(attached, text)
        if (sending || busy || outgoing.isEmpty()) return
        onSendingChange(true)
        refused = null
        idle = false
        typed = ""
        // Optimistic: the row is on screen before the answer, so a `message_start` that
        // arrives first dedups against it rather than drawing the same words twice.
        val said = onSaid(outgoing)
        scope.launch {
            val answer = when {
                queue -> api.followUp(sid, outgoing)
                running -> api.steer(sid, outgoing)
                else -> api.prompt(sid, outgoing)
            }
            onSendingChange(false)
            val failure = answer.failure
            if (failure?.isSessionGone == true) {
                onSessionGone()
            } else if (failure?.isReleased == true) {
                onReleased()
            } else if (failure != null) {
                onRetract(said)
                refused = failure
                typed = text // Restored: a retry is a tap, not a retype.
            } else {
                val body = answer.body
                idle = body?.nothing == true
                when {
                    // No disposition: nothing confirmed, so keep the row and the attachments.
                    body == null -> Unit
                    idle -> onRetract(said)
                    else -> {
                        onSent(attached)
                        if (body.started) onStarted()
                    }
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                value = typed,
                onValueChange = {
                    typed = it
                    refused = null
                },
                modifier = Modifier.weight(1f),
                enabled = !sending && !busy,
                placeholder = {
                    Text(stringResource(if (running) R.string.servitor_composer_running else R.string.servitor_composer_idle))
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(queue = false) }),
            )
            IconButton(onClick = onUpload) {
                Icon(painterResource(R.drawable.ic_plus), contentDescription = stringResource(R.string.servitor_upload))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = { send(queue = true) },
                enabled = running && !sending && !busy && (typed.isNotBlank() || attached.isNotEmpty()),
            ) { Text(stringResource(R.string.servitor_follow_up)) }
            Button(onClick = { send(queue = false) }, enabled = !sending && !busy && (typed.isNotBlank() || attached.isNotEmpty())) {
                Text(stringResource(if (running) R.string.servitor_steer else R.string.servitor_send))
            }
        }
        refused?.let { Text(it.wording(R.string.servitor_session_unreadable), color = MaterialTheme.colorScheme.error) }
        if (idle) {
            Text(stringResource(R.string.servitor_nothing_started), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Server's reason when it sent one, else the caller's [unreadable] line. */
@Composable
internal fun PollFailure.wording(unreadable: Int): String {
    val reason = (this as? PollFailure.Refused)?.detail?.takeIf(String::isNotBlank)
    return reason ?: stringResource(messageRes(unreadable))
}
