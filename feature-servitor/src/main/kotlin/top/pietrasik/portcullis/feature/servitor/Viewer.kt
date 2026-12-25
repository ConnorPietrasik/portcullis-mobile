package top.pietrasik.portcullis.feature.servitor

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.isSessionGone
import kotlin.math.abs
import kotlin.math.hypot
import top.pietrasik.portcullis.feature.servitor.models.BrowserStatus

/** Where the viewer stands. */
internal enum class ViewerPhase { Idle, Connecting, Connected, Reconnecting, Failed, Ended }

/**
 * The interactive viewer's socket: one [RfbSession] per connection, re-opened with backoff while
 * the viewer is open. 4404 and 4409 end it, 4503 waits for a manual reconnect, everything else
 * retries on its own. The server sends 4404 and 4409 before accepting the upgrade, so they
 * arrive as an HTTP refusal in [WebSocketListener.onFailure] rather than a close frame: a
 * refused handshake is probed with [ServitorApi.browserStatus] to tell them apart.
 */
internal class RfbViewer(
    private val api: ServitorApi,
    private val sid: String,
    private val onCutText: (String) -> Unit,
    private val onSessionGone: () -> Unit = {},
) {

    // The socket callbacks land on OkHttp's threads rather than the main one; the volatile fields
    // below are what they touch.
    @Volatile
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Serialises decode and publish, so frames land in arrival order. */
    private val handleMutex = Mutex()

    /** Batches waiting on [handleMutex]; a batch publishes only when nothing newer is queued. */
    private var pendingHandles = 0

    /** Decode targets, rotating. Three, so the one being filled was last on display three
     * publishes ago, and a bitmap the renderer may still be drawing is never written under it. */
    private val decodeTargets = arrayOfNulls<Bitmap>(3)

    private var decodeTarget = 0

    @Volatile
    private var socket: WebSocket? = null

    private var session: RfbSession? = null

    @Volatile
    private var open = false

    private var attempted = false

    @Volatile
    private var retryJob: Job? = null

    @Volatile
    private var probeJob: Job? = null

    @Volatile
    private var backoffMillis = FirstRetryMillis

    private val _phase = mutableStateOf(ViewerPhase.Idle)

    val phase: State<ViewerPhase> = _phase

    /** The terminal close code (4404 or 4409) when [ViewerPhase.Ended], else null. */
    private val _endedCode = mutableStateOf<Int?>(null)

    val endedCode: State<Int?> = _endedCode

    private val _bitmap = mutableStateOf<Bitmap?>(null)

    val bitmap: State<Bitmap?> = _bitmap

    private val _framebufferSize = mutableStateOf<Pair<Int, Int>?>(null)

    val framebufferSize: State<Pair<Int, Int>?> = _framebufferSize

    /** Bumped on every published frame, so the Image re-reads the bitmap. */
    private val _frame = mutableIntStateOf(0)

    val frame: State<Int> = _frame

    /** Bumped on each handshake, so pending keyboard text can be re-sent on a new pipe. */
    private val _connection = mutableIntStateOf(0)

    val connection: State<Int> = _connection

    fun start() {
        if (open) return
        open = true
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        connect()
    }

    fun close() {
        open = false
        attempted = false
        backoffMillis = FirstRetryMillis
        retryJob?.cancel()
        retryJob = null
        probeJob?.cancel()
        probeJob = null
        socket?.close(1000, null)
        socket = null
        session = null
        decodeTargets.fill(null)
        decodeTarget = 0
        _endedCode.value = null
        clearFrame()
        _phase.value = ViewerPhase.Idle
        scope.cancel()
    }

    /** A manual reconnect from the not-answering state: straight back in, backoff reset. */
    fun reconnect() {
        retryJob?.cancel()
        retryJob = null
        probeJob?.cancel()
        probeJob = null
        backoffMillis = FirstRetryMillis
        connect()
    }

    /** Drops the last frame, so a phase change is shown instead of the frame it replaces. */
    private fun clearFrame() {
        _bitmap.value = null
        _framebufferSize.value = null
    }

    fun pointer(mask: Int, x: Int, y: Int) {
        val ws = socket ?: return
        if (session?.connected == true) ws.send(rfbPointer(mask, x, y).toByteString())
    }

    fun key(down: Boolean, keysym: Int) {
        val ws = socket ?: return
        if (session?.connected == true) ws.send(rfbKey(down, keysym).toByteString())
    }

    /**
     * Sends press/release pairs for [keysyms] only when connected, returning how many pairs
     * went out in full. A socket that dies mid-sequence leaves the rest unsent, so the
     * caller advances its baseline by exactly the count returned.
     */
    fun sendKeys(keysyms: List<Int>): Int {
        val ws = socket ?: return 0
        if (session?.connected != true) return 0
        var sent = 0
        for (keysym in keysyms) {
            if (!ws.send(rfbKey(true, keysym).toByteString())) break
            if (!ws.send(rfbKey(false, keysym).toByteString())) break
            sent++
        }
        return sent
    }

    private fun connect() {
        if (!open) return
        probeJob?.cancel()
        probeJob = null
        _endedCode.value = null
        clearFrame()
        _phase.value = if (attempted) ViewerPhase.Reconnecting else ViewerPhase.Connecting
        attempted = true
        val fresh = RfbSession()
        fresh.start()
        session = fresh
        val ws = api.browserSocket(sid, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                socket = webSocket
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                // The reader thread only hands the bytes over; handle decodes off the main
                // thread and publishes on it, serialised so frames land in arrival order.
                scope.launch { handle(fresh, bytes.toByteArray()) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== socket) return
                socket = null
                clearFrame()
                if (code == 4503) _phase.value = ViewerPhase.Failed else {
                    _phase.value = ViewerPhase.Reconnecting
                    scheduleRetry()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== socket) return
                socket = null
                clearFrame()
                when {
                    // A dropped transport, or a server-side 5xx: worth another attempt.
                    response == null || response.code >= 500 -> {
                        _phase.value = ViewerPhase.Reconnecting
                        scheduleRetry()
                    }
                    // An HTTP refusal of the handshake: 4404 and 4409 land here, as does
                    // the edge refusing. Retrying cannot change any of them.
                    else -> probeRefusal()
                }
            }
        })
        socket = ws
    }

    /**
     * Reads the status behind a refused handshake: a 404 or an unwanted browser is 4404, a
     * wanted browser with no plan is 4409, and anything else waits for a manual reconnect.
     */
    private fun probeRefusal() {
        if (!open) return
        _phase.value = ViewerPhase.Reconnecting
        probeJob?.cancel()
        probeJob = scope.launch {
            val status = runCatching { api.browserStatus(sid) }.getOrNull()
            if (!open || !isActive) return@launch
            if (status?.failure?.isSessionGone == true) {
                onSessionGone()
                return@launch
            }
            val code = status?.let(::terminalCode)
            if (code != null) {
                _endedCode.value = code
                _phase.value = ViewerPhase.Ended
            } else {
                _phase.value = ViewerPhase.Failed
            }
        }
    }

    private fun scheduleRetry() {
        if (!open) return
        retryJob?.cancel()
        val wait = backoffMillis
        backoffMillis = minOf(backoffMillis * 2, MaxRetryMillis)
        retryJob = scope.launch {
            delay(wait)
            if (open) connect()
        }
    }

    private suspend fun handle(session: RfbSession, data: ByteArray) {
        pendingHandles++
        try {
            handleMutex.withLock {
                val step = withContext(Dispatchers.IO) { session.feed(data) }
                if (this.session !== session) return@withLock
                val ws = socket ?: return@withLock
                for (outgoing in step.outgoing) ws.send(outgoing.toByteString())
                // A newer batch is already queued: decode stands, but publishing this
                // frame would only show a stale screen for a moment.
                val fresh = if (step.events.any { it is RfbEvent.Updated } && pendingHandles == 1) {
                    withContext(Dispatchers.IO) { copyPixels(session) }
                } else null
                // `fresh` holds the final pixel state, so only the last Updated in
                // the batch may publish it: an earlier one would show the final
                // pixels under a size the framebuffer has already left.
                val lastUpdated = step.events.indexOfLast { it is RfbEvent.Updated }
                for ((index, event) in step.events.withIndex()) {
                    if (event is RfbEvent.Updated && index != lastUpdated) continue
                    onEvent(session, event, ws, fresh)
                }
            }
        } finally {
            pendingHandles--
        }
    }

    /** Copies the decoded frame into the next decode target, off the main thread. */
    private fun copyPixels(session: RfbSession): Bitmap {
        val targets = decodeTargets
        val bitmap = targets[decodeTarget]?.takeIf { it.width == session.width && it.height == session.height }
            ?: Bitmap.createBitmap(session.width, session.height, Bitmap.Config.ARGB_8888)
        targets[decodeTarget] = bitmap
        decodeTarget = (decodeTarget + 1) % targets.size
        bitmap.setPixels(session.pixels, 0, session.width, 0, 0, session.width, session.height)
        return bitmap
    }

    private fun onEvent(session: RfbSession, event: RfbEvent, ws: WebSocket, fresh: Bitmap?) {
        when (event) {
            is RfbEvent.Connected -> {
                backoffMillis = FirstRetryMillis
                _connection.value++
                _framebufferSize.value = session.width to session.height
                _phase.value = ViewerPhase.Connected
            }
            is RfbEvent.Resized -> {
                _framebufferSize.value = event.width to event.height
                decodeTargets.fill(null)
                decodeTarget = 0
                _bitmap.value = Bitmap.createBitmap(event.width, event.height, Bitmap.Config.ARGB_8888)
            }
            is RfbEvent.Updated -> fresh?.let {
                _bitmap.value = it
                _frame.value++
            }
            is RfbEvent.CutText -> if (event.text.isNotEmpty()) onCutText(event.text)
            is RfbEvent.Failed -> {
                socket = null
                ws.cancel()
                clearFrame()
                _phase.value = ViewerPhase.Reconnecting
                scheduleRetry()
            }
        }
    }

    private companion object {
        const val FirstRetryMillis = 1_000L
        const val MaxRetryMillis = 10_000L
    }
}

/** The live screen: pointer and keys go to the session, `ServerCutText` came from it. */
@Composable
internal fun BrowserViewer(viewer: RfbViewer, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val phase by viewer.phase
    val bitmap by viewer.bitmap
    val size by viewer.framebufferSize
    val frame by viewer.frame
    val endedCode by viewer.endedCode
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val transform = remember { ViewerTransform() }
    val scope = rememberCoroutineScope()
    BackHandler { onClose() }
    // The soft keyboard's door: the field holds what has been forwarded, so a diff against
    // the last forwarded text reaches the remote in both directions — typing and backspace.
    val typed = remember { TextFieldState() }
    LaunchedEffect(typed) {
        var previous = typed.text.toString()
        // A new connection re-emits, so text typed while the socket was down is sent once it is up.
        snapshotFlow { typed.text.toString() to viewer.connection.value }.collect { (current, _) ->
            if (current == previous) return@collect
            // Advance only by the pairs that went out; while disconnected the diff stays pending.
            val keysyms = keysymsForEdit(previous, current)
            val sent = viewer.sendKeys(keysyms)
            if (sent > 0) previous = applyKeysymPrefix(previous, keysyms, sent)
        }
    }

    Column(modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onClose) { Text(stringResource(R.string.servitor_browser_viewer_close)) }
            if (phase == ViewerPhase.Failed) {
                TextButton(onClick = viewer::reconnect) { Text(stringResource(R.string.servitor_browser_reconnect)) }
            }
            TextButton(onClick = {
                val startX = transform.offsetX
                val startY = transform.offsetY
                scope.launch {
                    animate(0f, 1f, animationSpec = tween(CenterMillis)) { fraction, _ ->
                        transform.offsetX = startX * (1f - fraction)
                        transform.offsetY = startY * (1f - fraction)
                    }
                }
            }) { Text(stringResource(R.string.servitor_browser_center)) }
            Spacer(Modifier.weight(1f))
            // The soft keyboard's backspace is a no-op once the proxy field is empty, so
            // remote text typed before this viewer opened could never be deleted. Popping
            // the proxy sends one backspace through the diff; an empty proxy sends one
            // straight to the remote instead.
            TextButton(onClick = {
                val text = typed.text.toString()
                if (text.isNotEmpty()) {
                    val start = text.length - Character.charCount(text.codePointBefore(text.length))
                    typed.edit { replace(start, length, "") }
                } else {
                    viewer.key(true, 0xff08)
                    viewer.key(false, 0xff08)
                }
            }) { Text(stringResource(R.string.servitor_browser_backspace)) }
            TextButton(onClick = {
                focusRequester.requestFocus()
                keyboardController?.show()
            }) { Text(stringResource(R.string.servitor_browser_keyboard)) }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val currentBitmap = bitmap
            val currentSize = size
            if (currentBitmap != null && currentSize != null) {
                // The framebuffer changes size only on a DesktopSize, so a new size starts
                // unzoomed: the old pan would point at a geometry that no longer exists.
                LaunchedEffect(currentSize) { transform.reset() }
                val aspect = currentSize.first.toFloat() / currentSize.second
                // `frame` is read above so each new frame recomposes here and a fresh
                // ImageBitmap wrapper is made for the same Bitmap object. Gestures live on
                // the viewport, so they see the zoomed image wherever it has been panned to.
                val rect = transform.drawnRect(constraints.maxWidth, constraints.maxHeight, aspect)
                Box(
                    Modifier.fillMaxSize().clip(RectangleShape)
                        .pointerInput(viewer, transform) { awaitPointerEventScope { viewerPointerInput(viewer, transform) } },
                ) {
                    Image(
                        bitmap = currentBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        // Place the bitmap at exactly `rect`, measured unbounded:
                        // width/height would be clamped by the parent Box and
                        // FillBounds would stretch into the clamp, and `offset`
                        // composes with the Box's alignment instead of replacing it.
                        modifier = Modifier.layout { measurable, constraints ->
                            val placeable = measurable.measure(
                                Constraints.fixed(rect.width.toInt().coerceAtLeast(1), rect.height.toInt().coerceAtLeast(1)),
                            )
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                placeable.place(rect.left.toInt(), rect.top.toInt())
                            }
                        },
                    )
                }
            } else {
                val text = when (phase) {
                    ViewerPhase.Connecting -> stringResource(R.string.servitor_browser_connecting)
                    ViewerPhase.Reconnecting -> stringResource(R.string.servitor_browser_reconnecting)
                    ViewerPhase.Failed -> stringResource(R.string.servitor_browser_not_answering)
                    ViewerPhase.Ended ->
                        stringResource(if (endedCode == 4409) R.string.servitor_browser_viewer_no_plan else R.string.servitor_browser_viewer_gone)
                    else -> stringResource(R.string.servitor_browser_waiting)
                }
                Text(text, color = Color.White)
            }
            BasicTextField(
                state = typed,
                modifier = Modifier.size(1.dp).focusRequester(focusRequester),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = {
                    // The Enter key: a Return press, not text.
                    viewer.key(true, 0xff0d)
                    viewer.key(false, 0xff0d)
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                decorator = { inner -> inner() },
            )
        }
    }
}

/** The terminal close code a status probe names for a refused handshake, or null when it does not. */
internal fun terminalCode(status: Poll<BrowserStatus>): Int? = when {
    status.failure?.isReleased == true -> 4404
    status.body?.wanted == false -> 4404
    status.body?.let { it.wanted && it.vncPort == 0 } == true -> 4409
    else -> null
}

/** The framebuffer fitted inside a viewport, preserving aspect. */
internal fun fitSize(viewportWidth: Int, viewportHeight: Int, aspect: Float): Pair<Int, Int> =
    if (viewportWidth / aspect <= viewportHeight) viewportWidth to (viewportWidth / aspect).toInt()
    else (viewportHeight * aspect).toInt() to viewportHeight

/**
 * The viewer's zoom and pan, in viewport pixels. Scale 1 is the fit; the pan is the
 * offset from the centred position, kept at any scale, including 1.
 */
internal class ViewerTransform {

    var scale by mutableFloatStateOf(1f)

    var offsetX by mutableFloatStateOf(0f)

    var offsetY by mutableFloatStateOf(0f)

    fun reset() {
        scale = 1f
        offsetX = 0f
        offsetY = 0f
    }

    /** The image's bounds in the viewport: centred, then panned. */
    fun drawnRect(viewportWidth: Int, viewportHeight: Int, aspect: Float): Rect {
        val (baseWidth, baseHeight) = fitSize(viewportWidth, viewportHeight, aspect)
        val width = baseWidth * scale
        val height = baseHeight * scale
        val left = (viewportWidth - width) / 2 + offsetX
        val top = (viewportHeight - height) / 2 + offsetY
        return Rect(left, top, left + width, top + height)
    }

    /**
     * Zooms by [factor] and pans with the pinch: the content that was under
     * [prevCentroid] stays under [centroid]. Locating the content from
     * [prevCentroid] rather than [centroid] keeps it under the fingers as
     * the centroid moves, instead of zooming about the drifted position.
     */
    fun applyPinch(prevCentroid: Offset, centroid: Offset, factor: Float, viewportWidth: Int, viewportHeight: Int, aspect: Float) {
        if (factor <= 0f) return
        val oldScale = scale
        val newScale = (oldScale * factor).coerceIn(1f, MaxZoom)
        val rect = drawnRect(viewportWidth, viewportHeight, aspect)
        val contentX = (prevCentroid.x - rect.left) / oldScale
        val contentY = (prevCentroid.y - rect.top) / oldScale
        val (baseWidth, baseHeight) = fitSize(viewportWidth, viewportHeight, aspect)
        scale = newScale
        offsetX = centroid.x - contentX * newScale - (viewportWidth - baseWidth * newScale) / 2
        offsetY = centroid.y - contentY * newScale - (viewportHeight - baseHeight * newScale) / 2
    }
}

private const val MaxZoom = 4f

/** The framebuffer point under a viewport [touch], through the zoomed [rect]. */
internal fun framebufferAt(touch: Offset, rect: Rect, framebufferWidth: Int, framebufferHeight: Int): Pair<Int, Int> =
    scaleToFramebuffer(touch.x - rect.left, touch.y - rect.top, rect.width, rect.height, framebufferWidth, framebufferHeight)

/**
 * Three-finger drags as wheel steps, one accumulator per axis. A finger moving up scrolls up
 * (mask 8) and down scrolls down (16); left scrolls left (32) and right scrolls right (64).
 * Sub-threshold movement carries over until a whole step is due.
 */
internal class WheelScroll {

    private var accX = 0f
    private var accY = 0f

    fun reset() {
        accX = 0f
        accY = 0f
    }

    fun add(delta: Offset) {
        accX += delta.x
        accY += delta.y
    }

    /** The masks for every whole step now due, leaving the remainders accumulated. */
    fun drain(): List<Int> {
        val masks = mutableListOf<Int>()
        while (abs(accY) >= WheelStepPx) {
            masks += if (accY < 0) 8 else 16
            accY -= if (accY < 0) -WheelStepPx else WheelStepPx
        }
        while (abs(accX) >= WheelStepPx) {
            masks += if (accX < 0) 32 else 64
            accX -= if (accX < 0) -WheelStepPx else WheelStepPx
        }
        return masks
    }
}

private enum class ViewerGesture { Idle, Single, Two, Scroll, Waiting }

private suspend fun AwaitPointerEventScope.viewerPointerInput(viewer: RfbViewer, transform: ViewerTransform) {
    val active = mutableMapOf<PointerId, Offset>()
    var mode = ViewerGesture.Idle
    var primary: PointerId? = null
    var primaryPos = Offset.Zero
    var pressPos = Offset.Zero
    var downSent = false
    var rightDown = false
    var pressStartedAt = 0L
    var prevDistance = 0f
    var prevCentroid = Offset.Zero
    var lastCentroid = Offset.Zero
    val scroll = WheelScroll()

    fun rect(): Rect? {
        val fb = viewer.framebufferSize.value
        return if (fb != null && fb.first > 0 && fb.second > 0) {
            transform.drawnRect(size.width, size.height, fb.first.toFloat() / fb.second)
        } else null
    }

    fun send(mask: Int, position: Offset) {
        val fb = viewer.framebufferSize.value ?: return
        val bounds = rect() ?: return
        val (x, y) = framebufferAt(position, bounds, fb.first, fb.second)
        viewer.pointer(mask, x, y)
    }

    fun initTwo() {
        val positions = active.values.toList()
        prevDistance = hypot(positions[0].x - positions[1].x, positions[0].y - positions[1].y)
        prevCentroid = (positions[0] + positions[1]) / 2f
    }

    fun centroid(): Offset = active.values.fold(Offset.Zero) { acc, pos -> acc + pos } / active.size.toFloat()

    fun initScroll() {
        lastCentroid = centroid()
        scroll.reset()
    }

    fun onPress(change: PointerInputChange) {
        when (mode) {
            ViewerGesture.Idle -> {
                val bounds = rect()
                if (bounds != null && bounds.contains(change.position)) {
                    mode = ViewerGesture.Single
                    primary = change.id
                    primaryPos = change.position
                    pressPos = change.position
                    downSent = false
                    rightDown = false
                    pressStartedAt = System.currentTimeMillis()
                    // No press yet: a second finger arriving within the delay
                    // makes this a pinch, and it must not click first.
                } else {
                    // A press outside the image starts nothing, and neither does the rest of it.
                    mode = ViewerGesture.Waiting
                }
            }
            ViewerGesture.Single -> {
                // A second finger ends the mouse press and starts a pinch/pan.
                if (downSent) send(0, primaryPos)
                mode = ViewerGesture.Two
                initTwo()
            }
            ViewerGesture.Two -> {
                // A third finger ends the pinch/pan and scrolls instead.
                mode = ViewerGesture.Scroll
                initScroll()
            }
            ViewerGesture.Scroll -> initScroll()
            ViewerGesture.Waiting -> Unit
        }
    }

    fun onLift(change: PointerInputChange) {
        when (mode) {
            ViewerGesture.Single -> {
                if (change.id == primary) {
                    if (downSent) {
                        send(0, change.position)
                    } else {
                        // A quick tap: the deferred press never fired, so click now.
                        send(1, change.position)
                        send(0, change.position)
                    }
                    mode = ViewerGesture.Idle
                    primary = null
                }
            }
            ViewerGesture.Two -> {
                // The survivor was part of a gesture, not a fresh press: stay inert until all lift.
                mode = if (active.isEmpty()) ViewerGesture.Idle else ViewerGesture.Waiting
            }
            ViewerGesture.Scroll -> when (active.size) {
                0 -> mode = ViewerGesture.Idle
                1 -> mode = ViewerGesture.Waiting
                2 -> {
                    mode = ViewerGesture.Two
                    initTwo()
                }
                else -> Unit
            }
            ViewerGesture.Waiting -> if (active.isEmpty()) mode = ViewerGesture.Idle
            ViewerGesture.Idle -> Unit
        }
    }

    /** Fires the next pending milestone: the deferred press, then the right button. */
    fun fireMilestone() {
        if (!downSent) {
            downSent = true
            send(1, primaryPos)
        } else {
            rightDown = true
            send(5, primaryPos)
        }
    }

    while (true) {
        // The press is deferred until PressDelayMillis (or a drag past the slop)
        // so a second finger can turn it into a pinch without clicking; a hold
        // past LongPressMillis then adds the right button, keeping left down.
        val event = if (mode == ViewerGesture.Single && !rightDown) {
            val deadline = if (!downSent) PressDelayMillis else LongPressMillis
            val remaining = deadline - (System.currentTimeMillis() - pressStartedAt)
            if (remaining <= 0) {
                fireMilestone()
                continue
            }
            val timed = withTimeoutOrNull(remaining) { awaitPointerEvent() }
            if (timed == null) {
                fireMilestone()
                continue
            }
            timed
        } else {
            awaitPointerEvent()
        }
        var countChanged = false
        for (change in event.changes) {
            if (change.pressed && change.id !in active) {
                countChanged = true
                active[change.id] = change.position
                onPress(change)
            } else if (!change.pressed && change.id in active) {
                countChanged = true
                active.remove(change.id)
                onLift(change)
            } else if (change.pressed) {
                active[change.id] = change.position
                if (mode == ViewerGesture.Single && change.id == primary) {
                    primaryPos = change.position
                    if (!downSent) {
                        if ((change.position - pressPos).getDistance() > TouchSlopPx) {
                            downSent = true
                            send(1, change.position)
                        }
                    } else {
                        send(if (rightDown) 5 else 1, change.position)
                    }
                }
            }
        }
        if (countChanged) continue
        val fb = viewer.framebufferSize.value
        if (fb == null || fb.first <= 0 || fb.second <= 0) continue
        val aspect = fb.first.toFloat() / fb.second
        when (mode) {
            ViewerGesture.Two -> {
                val positions = active.values.toList()
                val distance = hypot(positions[0].x - positions[1].x, positions[0].y - positions[1].y)
                val center = centroid()
                if (prevDistance > 0f && distance > 0f) {
                    transform.applyPinch(prevCentroid, center, distance / prevDistance, size.width, size.height, aspect)
                }
                prevDistance = distance
                prevCentroid = center
            }
            ViewerGesture.Scroll -> {
                val center = centroid()
                scroll.add(center - lastCentroid)
                lastCentroid = center
                for (mask in scroll.drain()) {
                    send(mask, center)
                    send(0, center)
                }
            }
            else -> Unit
        }
    }
}

private const val CenterMillis = 200

private const val WheelStepPx = 24f

/** How long a stationary press waits before it becomes a mouse press. */
private const val PressDelayMillis = 120L

/** Movement past this, before the press fires, turns a press into a drag. */
private const val TouchSlopPx = 12f

private const val LongPressMillis = 400L
