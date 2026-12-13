package top.pietrasik.portcullis.feature.panel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import top.pietrasik.portcullis.core.network.ApiResponse
import top.pietrasik.portcullis.core.network.apiJson
import java.io.IOException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PollTest {

    /**
     * Drives one attempt per [attempts] entry through the poll clock and returns every state it
     * published. The clock is virtual: `take` ends the flow after the last attempt, so nothing here
     * waits on a real second.
     */
    private fun <T> states(vararg attempts: suspend () -> ApiResponse<T>): List<Poll<T>> {
        val published = mutableListOf<Poll<T>>()
        runTest {
            var attempt = 0
            poll(1_000L) { attempts[attempt++].invoke() }.take(attempts.size).toList()
                .let(published::addAll)
        }
        return published
    }

    @Test
    fun `a seed is published before the first answer arrives`() {
        val published = mutableListOf<Poll<String>>()

        runTest {
            poll(1_000L, "last visit") { ApiResponse.Success("fresh", null) }.take(1).toList(published)
        }

        assertEquals(Poll("last visit", seeded = true), published.single())
    }

    @Test
    fun `a 304 leaves a seed standing`() {
        val published = mutableListOf<Poll<String>>()

        runTest {
            poll(1_000L, "last visit") { ApiResponse.NotModified }.take(2).toList(published)
        }

        assertEquals(listOf(Poll("last visit", seeded = true), Poll("last visit")), published)
    }

    @Test
    fun `nothing has arrived yet`() {
        assertNull(Poll<String>().body)
        assertNull(Poll<String>().failure)
        assertFalse(Poll<String>().stale)
    }

    @Test
    fun `a body with no failure is neither loading nor stale`() {
        val poll = states({ ApiResponse.Success("body", null) }).last()

        assertEquals(Poll("body"), poll)
    }

    // The panel blips, and a dashboard that blanks itself on a blip is worse than one showing a
    // reading it can label as old, so a failure lands beside the body rather than replacing it.
    @Test
    fun `a failure keeps the last body`() {
        val poll = states<String>(
            { ApiResponse.Success("body", null) },
            { throw IOException("dead wifi") },
        ).last()

        assertEquals("body", poll.body)
        assertTrue(poll.stale)
    }

    @Test
    fun `a dead link on a cold start is unreachable and leaves nothing to show`() {
        val poll = states<Nothing>({ throw IOException("dead wifi") }).last()

        assertTrue(poll.failure is PollFailure.Unreachable)
        assertNull(poll.body)
    }

    @Test
    fun `a recovery clears the failure`() {
        val poll = states<String>(
            { throw IOException("dead wifi") },
            { ApiResponse.Success("back", null) },
        ).last()

        assertEquals(Poll("back"), poll)
    }

    @Test
    fun `a refusal carries the status and the detail`() {
        val body = apiJson.parseToJsonElement("""{"detail":"no"}""")

        val poll = states<Nothing>({ ApiResponse.Refused(403, body) }).last()

        assertEquals(PollFailure.Refused(403, "no"), poll.failure)
    }

    // A refusal's detail is a string on panel-api and a list of field errors elsewhere; flattening
    // it to null must not lose the status, which is the part a screen branches on.
    @Test
    fun `a refusal with no readable detail still refuses`() {
        val poll = states<Nothing>({ ApiResponse.Refused(422, null) }).last()

        assertEquals(PollFailure.Refused(422, null), poll.failure)
    }

    // A 304 and a 401 both answer with no body, but only one of them means the reading stands.
    @Test
    fun `not modified leaves the body standing and clears a failure`() {
        val poll = states<String>(
            { ApiResponse.Success("body", "\"a1\"") },
            { throw IOException("dead wifi") },
            { ApiResponse.NotModified },
        ).last()

        assertEquals(Poll("body"), poll)
        assertFalse(poll.stale)
    }

    @Test
    fun `no content leaves the body standing`() {
        val poll = states<String>(
            { ApiResponse.Success("body", null) },
            { ApiResponse.NoContent },
        ).last()

        assertEquals(Poll("body"), poll)
    }

    // A 403 is the edge refusing on purpose and a dead link is a dead link; neither is a
    // session the app should throw away. Only a refusal of the session itself is.
    @Test
    fun `only a refused session is one worth giving up on`() {
        assertTrue(PollFailure.Refused(401, null).isSessionGone)
        assertFalse(PollFailure.Refused(403, null).isSessionGone)
        assertFalse(PollFailure.Unreachable(IOException("dead wifi")).isSessionGone)
        val noFailure: PollFailure? = null
        assertFalse(noFailure?.isSessionGone == true)
    }

    // No retry brings a dropped session back, so the poll ends rather than
    // sending the edge another refusal until navigation lands.
    @Test
    fun `a refused session ends the poll`() = runTest {
        val published = mutableListOf<Poll<Nothing>>()

        poll<Nothing>(1_000L) { ApiResponse.Refused(401, null) }.toList(published)

        assertEquals(1, published.size)
    }

    // A collector that goes away mid-poll is leaving the screen, not a failed poll.
    @Test
    fun `cancellation propagates rather than becoming a failure`() = runTest {
        var published: Poll<String>? = null
        val job = launch {
            poll<String>(1_000L) { throw CancellationException("left the screen") }.collect { published = it }
        }

        job.join()

        assertTrue(job.isCancelled)
        assertNull(published)
    }
}
