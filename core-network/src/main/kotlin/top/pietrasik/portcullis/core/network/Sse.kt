package top.pietrasik.portcullis.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import okhttp3.Request
import okio.BufferedSource
import java.time.Duration
import kotlin.random.Random

/**
 * One `text/event-stream` frame, as the wire spelled it. [data] is the body verbatim and nothing
 * here claims it is JSON; [id] is what the frame's own `id:` line said, and is null on the frames
 * that carry none. Both stay strings because the reader's only use for either is sending them back.
 */
data class SseFrame(val id: String?, val event: String?, val data: String)

/**
 * What one read of a stream produced.
 *
 * A failure is a value because a screen branches on it, exactly as [ApiResponse.Refused] is; what a
 * failure says about the session is the caller's reading, not this module's.
 */
sealed interface StreamUpdate {
    data class Frame(val frame: SseFrame) : StreamUpdate

    /** Reported for every attempt that failed, retryable ones included: a stream that is reconnecting
     * is worth showing, and one that gave up is worth knowing. A stream the server closed on its own
     * is not a failure, so it reconnects without one. */
    data class Failed(val failure: PollFailure) : StreamUpdate

    /** A later connection than the first: the previous one ended, so anything the server held only
     * while a connection lived may be gone with it. Sent before the new connection opens. */
    data object Reconnected : StreamUpdate
}

/**
 * Reads [request] as a stream and reconnects on its own until the collector goes away.
 *
 * The first connect is [request] as given, every later one is [reattach], and either carries
 * `Last-Event-ID` once a frame has named a position. The header is what a resume rides and the url
 * is not: a server that puts the header above its own `?after=` would replay everything already
 * consumed on every blip of the link.
 *
 * [reattach] is its own argument because an ask that names where to start is not repeatable —
 * sending it again claims a position the reader never earned. The cursor belongs to one collection,
 * so a re-opened screen starts from its own first ask rather than from a position a closed stream
 * skipped.
 *
 * [silentTimeoutMillis] is how long a body may send nothing before the read fails. Nothing else
 * tells a live stream from a dead link, and a poll's timeout would kill a healthy idle one.
 */
fun ApiClient.sse(
    request: Request,
    silentTimeoutMillis: Long,
    reattach: Request = request,
): Flow<StreamUpdate> = channelFlow {
    // One derived client for the whole collection, so a reconnect reuses it rather than rebuilding.
    val reader = withReadTimeout(Duration.ofMillis(silentTimeoutMillis))
    var cursor: String? = null
    var wait = BackoffMillis
    var ask = request
    var first = true
    while (true) {
        if (!first) send(StreamUpdate.Reconnected)
        first = false
        var alive = false
        val failure = reader.attempt(ask, cursor, onLine = { alive = true }) { frame ->
            // Only a frame that names a position moves the cursor.
            frame.id?.let { cursor = it }
            send(StreamUpdate.Frame(frame))
        }
        ask = reattach
        if (failure != null) {
            send(StreamUpdate.Failed(failure))
            if (failure is PollFailure.Refused && failure.status in TerminalStatuses) return@channelFlow
        }
        // The server spoke at all, so the link was live and the next drop starts from the first wait
        // instead of climbing.
        if (alive) wait = BackoffMillis
        delay(wait.jittered())
        wait = (wait * 2).coerceAtMost(CeilingMillis)
    }
}

/** One connection, mapped the way a poll's attempt is: `null` when it ended without a refusal,
 * which is how a stream the server closed on its own differs from one it refused to open. */
private suspend fun ApiClient.attempt(
    request: Request,
    cursor: String?,
    onLine: () -> Unit,
    onFrame: suspend (SseFrame) -> Unit,
): PollFailure? = try {
    val resumed = cursor
        ?.let { request.newBuilder().header(LastEventId, it).build() }
        ?: request
    when (val outcome = stream(resumed) { body -> body.frames(onLine, onFrame) }) {
        is ApiResponse.Refused -> PollFailure.Refused(outcome.status, outcome.reason.text)
        else -> null
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (cause: Exception) {
    PollFailure.Unreachable(cause)
}

/**
 * One frame at a time off this body.
 *
 * A `:` line is a comment and any field not named here is dropped, which is what makes a heartbeat
 * cost nothing and arrive nowhere — the bytes still reach the socket, so they still hold off the
 * read timeout. `data:` lines join with a newline as the wire format says, and a frame that carries
 * no data is not dispatched at all.
 */
private suspend fun BufferedSource.frames(
    onLine: () -> Unit,
    onFrame: suspend (SseFrame) -> Unit,
) {
    var id: String? = null
    var event: String? = null
    var data = StringBuilder()
    var carried = false
    while (true) {
        val line = readUtf8Line() ?: return
        onLine()
        if (line.startsWith(":")) continue
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        val value = if (colon < 0) "" else line.substring(colon + 1).removePrefix(" ")
        when (field) {
            "data" -> {
                data.append(value).append('\n')
                carried = true
            }
            "event" -> event = value
            "id" -> id = value
        }
        if (line.isNotEmpty()) continue
        if (!carried) {
            data.setLength(0)
            event = null
            id = null
            continue
        }
        onFrame(SseFrame(id, event, data.toString().removeSuffix("\n")))
        data.setLength(0)
        event = null
        id = null
        carried = false
    }
}

/** A ceiling on a uniform draw, so a stream that keeps failing spreads its retries instead of
 * pacing them to the second. */
private fun Long.jittered(): Long = Random.nextLong(this + 1)

/** The edge said no, the position is one it will not answer again, or the ask is one it rejects
 * identically forever. Everything else answers differently once the world changes. */
private val TerminalStatuses = setOf(400, 401, 403, 404, 422)

private const val LastEventId = "Last-Event-ID"
private const val BackoffMillis = 1_000L
private const val CeilingMillis = 30_000L
