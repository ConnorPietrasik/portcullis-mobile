package top.pietrasik.portcullis.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * One polled endpoint: the last body that arrived, and the last attempt that did not.
 *
 * A failure does not clear the body. The link blips, and a dashboard that blanks itself on a blip
 * is worse than one showing a reading it knows to be old — so the two are separate fields.
 */
data class Poll<out T>(
    val body: T? = null,
    val failure: PollFailure? = null,
    /** True only on the cached body [poll] publishes before its first attempt, which is not an answer. */
    val seeded: Boolean = false,
) {
    /** A body is on screen but the newest attempt failed, so it may not be current. */
    val stale: Boolean get() = body != null && failure != null
}

/**
 * A refusal no retry can recover from: the edge has dropped the session, and the
 * copy at rest is now one the edge rejects too.
 *
 * Every other failure waits for the next tick. This one has to be acted on, because
 * the app would otherwise stay signed in to a session that no longer exists.
 */
val PollFailure?.isSessionGone: Boolean
    get() = this is PollFailure.Refused && status == UNAUTHORIZED

private const val UNAUTHORIZED = 401

/** Why an attempt produced no body. */
sealed interface PollFailure {
    /** [status] 401 is a session the edge no longer accepts; 403 is the edge refusing on purpose. */
    data class Refused(val status: Int, val detail: String?) : PollFailure

    /** No route, no answer, or a body that is not the model. Not something a screen branches on. */
    data class Unreachable(val cause: Exception) : PollFailure
}

/**
 * Calls [fetch] every [intervalMillis] and publishes what each attempt did, until the collector
 * goes away or the session is refused.
 *
 * [cached] is the body a previous collection of the same endpoint ended on. It is published before
 * the first attempt, marked as [Poll.seeded] so a trace does not count it as an answer, and it is
 * what a 304 then leaves standing rather than blanking.
 *
 * Leaving a screen cancels the collector, which cancels the request in flight — on a metered link
 * that is the difference between a stopped poll and a finished download.
 */
fun <T> poll(intervalMillis: Long, cached: T? = null, fetch: suspend () -> ApiResponse<T>): Flow<Poll<T>> =
    flow {
        var latest = Poll<T>()
        if (cached != null) {
            emit(Poll(cached, seeded = true))
            latest = Poll(cached)
        }
        while (true) {
            latest = latest.after(attempt(fetch))
            emit(latest)
            if (latest.failure.isSessionGone) return@flow
            delay(intervalMillis)
        }
    }

/**
 * One call that is not a poll, mapped the way a poll's attempt is.
 *
 * [cached] is the body of the endpoint's last success: what a 304 leaves standing, and what a
 * refusal leaves on screen.
 *
 * A button's refusal comes back a [PollFailure] like any other's, so a caller reads a session-gone
 * one the same way it reads a poll's — deciding what ends the session is the caller's call, not
 * this function's.
 */
suspend fun <T> once(cached: T? = null, fetch: suspend () -> ApiResponse<T>): Poll<T> =
    Poll(cached).after(attempt(fetch))

private suspend fun <T> attempt(fetch: suspend () -> ApiResponse<T>): Attempt<T> = try {
    Attempt.Answered(fetch())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (cause: Exception) {
    Attempt.Threw(cause)
}

private sealed interface Attempt<out T> {
    data class Answered<T>(val response: ApiResponse<T>) : Attempt<T>
    data class Threw<T>(val cause: Exception) : Attempt<T>
}

/** What one attempt does to the state. Only a new body replaces the old one. */
private fun <T> Poll<T>.after(attempt: Attempt<T>): Poll<T> = when (attempt) {
    is Attempt.Threw -> copy(failure = PollFailure.Unreachable(attempt.cause))
    is Attempt.Answered -> when (val response = attempt.response) {
        is ApiResponse.Success -> Poll(response.body)
        // Neither carries a body, so the last one stands and whatever went wrong before is over.
        ApiResponse.NoContent, ApiResponse.NotModified -> copy(failure = null)
        is ApiResponse.Refused -> copy(failure = PollFailure.Refused(response.status, response.detail?.text))
    }
}

/** A refusal's `detail` is a string on one service and a list on another; neither is worth a crash. */
internal val JsonElement?.text: String?
    get() = (this as? JsonPrimitive)?.content
