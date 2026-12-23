package top.pietrasik.portcullis.feature.servitor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.feature.servitor.models.BrowserStatus

/** One `browser_frame` pointer: the bytes live behind `frame/{seq}`, the tab is named here. */
internal data class BrowserPointer(val seq: Int, val gen: Int, val w: Int, val h: Int, val url: String, val title: String)

internal fun parseBrowserPointer(data: String): BrowserPointer? {
    val frame = data.bodyOrNull() ?: return null
    val seq = frame.num("seq") ?: return null
    val gen = frame.num("gen") ?: return null
    return BrowserPointer(seq, gen, frame.num("w") ?: 0, frame.num("h") ?: 0, frame.str("url").orEmpty(), frame.str("title").orEmpty())
}

/** `(gen, last accepted seq)`: a lower gen is stale; a higher one restarts the seq bookkeeping. */
internal class FrameTracker {

    private var gen: Int? = null
    private var lastSeq = 0

    fun accept(pointer: BrowserPointer): Boolean {
        val current = gen
        if (current != null && pointer.gen < current) return false
        if (current == null || pointer.gen > current) {
            gen = pointer.gen
            lastSeq = 0
        }
        if (pointer.seq <= lastSeq) return false
        lastSeq = pointer.seq
        return true
    }

    fun reset() {
        gen = null
        lastSeq = 0
    }
}

internal data class CastFrame(val pointer: BrowserPointer, val bitmap: Bitmap)

/** The session screen's browser view: last status, last accepted pointer, last decoded frame. */
internal class BrowserView {

    private val tracker = FrameTracker()

    private val _status = mutableStateOf(Poll<BrowserStatus>())

    val status: State<Poll<BrowserStatus>> = _status

    private val _pointer = mutableStateOf<BrowserPointer?>(null)

    val pointer: State<BrowserPointer?> = _pointer

    private val _frame = mutableStateOf<CastFrame?>(null)

    val frame: State<CastFrame?> = _frame

    /** Whether `watch(true)` has been sent for this attach and not invalidated since. */
    var told = false
        private set

    /** Bumped by [clear] and [dropTell], so a watch sent before an invalidation cannot mark it. */
    private var tellEpoch = 0

    /** The generation a tell is in flight for, so a second tell of the same generation waits for it. */
    private var tellingEpoch: Int? = null

    /** Explicit frame height in dp, set by dragging the frame's bottom edge; null is the natural aspect. */
    var frameHeightDp by mutableStateOf<Float?>(null)

    /** Bumped by [clear], [reset] and by every fetch, so a superseded fetch's answer is dropped. */
    var fetchEpoch = 0
        private set

    /** The fetch in flight, so [reset] and [clear] stop it rather than only invalidating it. */
    var fetchJob: Job? = null

    fun beginFetch(): Int = ++fetchEpoch

    /**
     * The tell generation to mark with when the watch sent now answers, or null when a tell
     * for this generation is already in flight: `told` is only set on its answer, so checking
     * it alone would send a second watch on a re-open that lands before the first answers.
     */
    fun beginTell(): Int? {
        if (tellingEpoch == tellEpoch) return null
        tellingEpoch = tellEpoch
        return tellEpoch
    }

    fun markTold(epoch: Int) {
        if (epoch == tellEpoch) {
            told = true
            if (tellingEpoch == epoch) tellingEpoch = null
        }
    }

    /** A tell for [epoch] finished without marking: free the generation to re-tell. */
    fun endTell(epoch: Int) {
        if (tellingEpoch == epoch) tellingEpoch = null
    }

    /** The last watch stands no longer: a reconnect, or an off. */
    fun dropTell() {
        tellEpoch++
        told = false
        tellingEpoch = null
    }

    /** Whether [pointer] is newer than the last accepted one; an accepted pointer is shown. */
    fun accept(pointer: BrowserPointer): Boolean {
        if (!tracker.accept(pointer)) return false
        _pointer.value = pointer
        return true
    }

    fun show(pointer: BrowserPointer, bitmap: Bitmap) {
        _frame.value = CastFrame(pointer, bitmap)
    }

    fun refreshStatus(poll: Poll<BrowserStatus>) {
        _status.value = if (poll.body != null) poll else _status.value.copy(failure = poll.failure)
    }

    /** A tail re-open: pointers may replay, so the bookkeeping restarts; the frame on screen stands. */
    fun reset() {
        stopFetch()
        fetchEpoch++
        tracker.reset()
    }

    /** Entry, `browser_frame_off` and the viewer's own off: nothing of the last watch stands. */
    fun clear() {
        stopFetch()
        fetchEpoch++
        tracker.reset()
        dropTell()
        _pointer.value = null
        _frame.value = null
    }

    private fun stopFetch() {
        fetchJob?.cancel()
        fetchJob = null
    }
}

internal fun decodeFrame(bytes: ByteArray): Bitmap? = runCatching {
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

internal fun clampFrameHeight(dp: Float): Float = dp.coerceIn(MinFrameHeightDp, MaxFrameHeightDp)

/** The browser strip: a button to open, the frame with a close mark and a draggable bottom to resize. */
@Composable
internal fun BrowserStrip(browser: BrowserView, on: Boolean, onOpen: () -> Unit, onClose: () -> Unit) {
    if (!on) {
        Slab(Modifier.fillMaxWidth()) {
            Button(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.servitor_view_browser))
            }
        }
        return
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val pointer = browser.pointer.value
    val frame = browser.frame.value
    val status = browser.status.value.body
    val density = LocalDensity.current
    var measuredHeightDp by remember { mutableStateOf(0f) }
    Slab(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (status?.up == false) {
                Text(stringResource(R.string.servitor_browser_down), style = MaterialTheme.typography.labelSmall, color = muted)
            }
            pointer?.let { tab ->
                if (tab.title.isNotBlank()) {
                    Text(tab.title, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (tab.url.isNotBlank()) {
                    Text(tab.url, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            val naturalAspect = when {
                frame != null -> frame.bitmap.width.toFloat() / frame.bitmap.height
                pointer != null && pointer.w > 0 && pointer.h > 0 -> pointer.w.toFloat() / pointer.h
                else -> null
            }
            if (naturalAspect != null) {
                Box(
                    Modifier.fillMaxWidth()
                        .then(
                            if (browser.frameHeightDp != null) Modifier.height(browser.frameHeightDp!!.dp)
                            else Modifier.aspectRatio(naturalAspect),
                        )
                        .onSizeChanged { measuredHeightDp = with(density) { it.height.toDp().value } },
                ) {
                    if (frame != null) {
                        Image(
                            bitmap = frame.bitmap.asImageBitmap(),
                            contentDescription = null,
                            contentScale = if (browser.frameHeightDp != null) ContentScale.Crop else ContentScale.FillWidth,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                    CloseMark(onClose, Modifier.align(Alignment.TopEnd))
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(20.dp)
                            .pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { browser.frameHeightDp = null })
                            }
                            .pointerInput(Unit) {
                                detectVerticalDragGestures { _, delta ->
                                    val base = browser.frameHeightDp ?: measuredHeightDp
                                    if (base > 0f) browser.frameHeightDp = clampFrameHeight(base + with(density) { delta.toDp().value })
                                }
                            },
                    ) {
                        Box(
                            Modifier.align(Alignment.Center).width(48.dp).height(4.dp)
                                .background(muted, RoundedCornerShape(2.dp)),
                        )
                    }
                }
            } else {
                Box(Modifier.fillMaxWidth().height(48.dp)) {
                    Text(
                        stringResource(R.string.servitor_browser_waiting),
                        style = MaterialTheme.typography.labelSmall,
                        color = muted,
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    CloseMark(onClose, Modifier.align(Alignment.TopEnd))
                }
            }
        }
    }
}

@Composable
private fun CloseMark(onClose: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(
        onClick = onClose,
        modifier = modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f), CircleShape),
    ) {
        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.servitor_close))
    }
}

private const val MinFrameHeightDp = 120f
private const val MaxFrameHeightDp = 800f
