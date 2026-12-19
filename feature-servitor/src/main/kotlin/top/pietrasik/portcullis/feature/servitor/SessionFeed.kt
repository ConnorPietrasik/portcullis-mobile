package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.StreamUpdate
import top.pietrasik.portcullis.feature.servitor.models.SessionList
import java.util.concurrent.atomic.AtomicReference

/**
 * The sessions list, and the stream that says when it moved.
 *
 * Neither a frame nor a failure carries a list, so a frame opens a window rather than costing a
 * fetch — whatever arrives while the window is open rides the fetch that closes it — and a failure
 * leaves the list the feed last read standing under it, as [Poll] says it should.
 *
 * The flow ends when the stream ends, or a `gap` ends it first through [onGap]: the position a gap
 * names is gone, and resuming it would gap again on every reconnect, so the caller opens another and
 * fetches again. A terminal refusal ends it without [onGap], its failure already sent as a [Poll].
 *
 * [onGap] runs on the collector, never on the reader: a screen reaches its own state through it.
 */
fun sessionFeed(api: ServitorApi, onGap: () -> Unit): Flow<Poll<SessionList>> = channelFlow {
    // Ordered and unbounded on purpose: a conflated channel drops a `gap` that trails a `moved`,
    // and the gap is the one that has to arrive.
    val signals = Channel<Signal>(Channel.UNLIMITED)
    val list = AtomicReference<SessionList?>(null)
    suspend fun fetch() {
        val poll = api.sessions()
        poll.body?.let { list.set(it) }
        send(poll)
    }
    // The stream opens first, undispatched so its connect is issued before the list is asked for:
    // ?head=1 snapshots the newest event then, so a list read after it holds every change the
    // stream will not replay.
    //
    // The reader runs beside the fetches rather than inside one, so a stream that is reconnecting is
    // worth knowing about while the list is still being read. The block's return does not cancel its
    // children, so the cancel below is what ends the reader: left running, it holds a stream nobody
    // reads and throws into the collector's scope on its next send.
    val listed = CompletableDeferred<Unit>()
    val reading = launch(start = CoroutineStart.UNDISPATCHED) {
        api.events(SILENT_MILLIS).collect { update ->
            when (update) {
                is StreamUpdate.Frame -> when (update.frame.event) {
                    Gap -> signals.trySend(Signal.Gapped)
                    else -> signals.trySend(Signal.Moved)
                }

                // A refusal stands the list under itself, so one that lands during the first read
                // waits for it.
                is StreamUpdate.Failed -> {
                    listed.await()
                    send(Poll(list.get(), update.failure))
                }
            }
        }
        signals.close()
    }
    try {
        fetch()
        listed.complete(Unit)
        while (true) {
            if (signals.receive() == Signal.Gapped) {
                onGap()
                break
            }
            delay(RefetchWindowMillis)
            // What the window covered is in the fetch below; a gap found in the drain still ends it.
            var gapped = false
            while (!gapped) {
                val signal = signals.tryReceive().getOrNull() ?: break
                gapped = signal == Signal.Gapped
            }
            if (gapped) {
                onGap()
                break
            }
            fetch()
        }
    } catch (_: ClosedReceiveChannelException) {
        // The stream ended with no gap: a terminal refusal has already gone out as a failure.
    } finally {
        reading.cancel()
        signals.close()
    }
}

/** What a frame says: the list moved, or the position it names is gone. */
private sealed interface Signal {
    data object Moved : Signal
    data object Gapped : Signal
}

/** Servitor's heartbeat is 15s unless an operator moved it, so silence is four of those. */
private const val SILENT_MILLIS = 60_000L

/**
 * Long enough to swallow the burst one update produces, short enough that the list is never a window
 * behind, which is also the cap on how fast a busy session can drive a fetch.
 */
private const val RefetchWindowMillis = 1_000L

/** The stream's own resync frame, which is not a kind. */
private const val Gap = "gap"
