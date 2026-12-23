package top.pietrasik.portcullis.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.junit5.StartStop
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SseTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var api: ApiClient

    @BeforeEach
    fun setUp() {
        api = ApiClient(OkHttpClient.Builder().build())
    }

    private fun stream(frames: String) = MockResponse.Builder()
        .addHeader("Content-Type", "text/event-stream")
        .body(frames)
        .build()

    private fun refuse(status: Int, detail: String) = MockResponse.Builder()
        .code(status)
        .body("""{"detail":"$detail"}""")
        .build()

    private fun get() = Request.Builder().url(server.url("/api/v1/events")).build()

    private fun atHead() = Request.Builder().url(server.url("/api/v1/events?head=1")).build()

    @Test
    fun `a frame arrives as the wire spelled it`() = runTest {
        server.enqueue(stream("""id: 41
event: agent_end
data: {"type":"agent_end"}

"""))

        val updates = api.sse(get(), SILENT_MILLIS).take(1).toList()

        assertEquals(
            listOf(StreamUpdate.Frame(SseFrame("41", "agent_end", """{"type":"agent_end"}"""))),
            updates,
        )
    }

    @Test
    fun `data lines join with a newline`() = runTest {
        server.enqueue(stream("""data: one
data: two

"""))

        val updates = api.sse(get(), SILENT_MILLIS).take(1).toList()

        assertEquals(listOf(StreamUpdate.Frame(SseFrame(null, null, "one\ntwo"))), updates)
    }

    @Test
    fun `a comment line is not a frame`() = runTest {
        server.enqueue(stream(":hb\n\nid: 1\nevent: started\ndata: {}\n\n"))

        val updates = api.sse(get(), SILENT_MILLIS).take(1).toList()

        assertEquals(listOf(StreamUpdate.Frame(SseFrame("1", "started", "{}"))), updates)
    }

    @Test
    fun `a reconnect resumes from the last id a frame carried`() = runTest {
        server.enqueue(stream("id: 41\nevent: agent_end\ndata: {}\n\n"))
        server.enqueue(stream("id: 42\nevent: agent_end\ndata: {}\n\n"))

        val updates = api.sse(get(), SILENT_MILLIS).take(3).toList()

        assertEquals(3, updates.size)
        assertEquals(StreamUpdate.Reconnected, updates[1])
        assertNull(server.takeRequest().headers[LAST_EVENT_ID])
        assertEquals("41", server.takeRequest().headers[LAST_EVENT_ID])
    }

    @Test
    fun `a reconnect with no cursor uses the re-attach rather than the first ask`() = runTest {
        server.enqueue(refuse(503, "shutting down"))
        server.enqueue(stream("id: 42\nevent: agent_end\ndata: {}\n\n"))

        api.sse(atHead(), SILENT_MILLIS, reattach = get()).take(3).toList()

        assertEquals("/api/v1/events?head=1", server.takeRequest().target)
        assertEquals("/api/v1/events", server.takeRequest().target)
    }

    @Test
    fun `a frame that carries no id leaves the cursor alone`() = runTest {
        server.enqueue(stream("id: 41\nevent: agent_end\ndata: {}\n\nevent: gap\ndata: {\"after\":41}\n\n"))
        server.enqueue(stream("id: 42\nevent: agent_end\ndata: {}\n\n"))

        val updates = api.sse(get(), SILENT_MILLIS).take(4).toList()

        // The gap frame carries no id of its own, and the resume still names 41.
        assertEquals(
            listOf(
                StreamUpdate.Frame(SseFrame("41", "agent_end", "{}")),
                StreamUpdate.Frame(SseFrame(null, "gap", """{"after":41}""")),
                StreamUpdate.Reconnected,
                StreamUpdate.Frame(SseFrame("42", "agent_end", "{}")),
            ),
            updates,
        )
        server.takeRequest()
        assertEquals("41", server.takeRequest().headers[LAST_EVENT_ID])
    }

    // A released session's stream answers 404 forever, and an ask the server rejects it rejects
    // identically: neither is answered differently by waiting, so the stream ends and says why.
    @Test
    fun `a refusal that will not change ends the stream`() = runTest {
        for (status in listOf(400, 401, 403, 404, 422)) {
            val before = server.requestCount
            server.enqueue(refuse(status, "no"))

            val updates = api.sse(get(), SILENT_MILLIS).toList()

            assertEquals(before + 1, server.requestCount, "a $status was retried")
            assertEquals(listOf(StreamUpdate.Failed(PollFailure.Refused(status, "no"))), updates)
        }
    }

    // Stream refusal reads `error` too.
    @Test
    fun `a stream refusal reads the reason from error when there is no detail`() = runTest {
        server.enqueue(
            MockResponse.Builder().code(500).body("""{"error":"slot is draining"}""").build(),
        )

        val updates = api.sse(get(), SILENT_MILLIS).take(1).toList()

        assertEquals(
            listOf(StreamUpdate.Failed(PollFailure.Refused(500, "slot is draining"))),
            updates,
        )
    }

    // A draining server answers 503 until the deploy lands, so this is a wait rather than a giving up.
    @Test
    fun `a refusal that may change is waited out`() = runTest {
        server.enqueue(refuse(503, "shutting down"))
        server.enqueue(stream("id: 1\nevent: started\ndata: {}\n\n"))

        val updates = api.sse(get(), SILENT_MILLIS).take(3).toList()

        assertEquals(StreamUpdate.Failed(PollFailure.Refused(503, "shutting down")), updates[0])
        assertEquals(StreamUpdate.Reconnected, updates[1])
        assertEquals("1", (updates[2] as StreamUpdate.Frame).frame.id)
    }

    @Test
    fun `a link that never answers is a failure the stream survives`() = runTest {
        val dead = Request.Builder().url("http://127.0.0.1:1/api/v1/events").build()

        val updates = api.sse(dead, SILENT_MILLIS).take(1).toList()

        assertInstanceOf(PollFailure.Unreachable::class.java, (updates[0] as StreamUpdate.Failed).failure)
    }

    // The link is metered and a stream is the longest thing the app holds open, so leaving a screen
    // has to reach the wire and not merely stop the collector.
    @Test
    fun `cancelling the collector cancels the stream`() = runTest {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                arrived.countDown()
                release.await()
                return MockResponse()
            }
        }
        val canceled = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) {
                    canceled.countDown()
                }
            })
            .build()
        val streaming = ApiClient(client)

        val job = launch(Dispatchers.Default) { streaming.sse(get(), SILENT_MILLIS).collect { } }
        try {
            assertTrue(
                withContext(Dispatchers.IO) { arrived.await(5, TimeUnit.SECONDS) },
                "the request never reached the server",
            )
            job.cancelAndJoin()
            assertTrue(
                withContext(Dispatchers.IO) { canceled.await(5, TimeUnit.SECONDS) },
                "cancelling the collector did not cancel the call",
            )
        } finally {
            release.countDown()
        }
    }

    private companion object {
        const val LAST_EVENT_ID = "Last-Event-ID"

        /** Nothing here waits on silence, so the budget never has to expire. */
        const val SILENT_MILLIS = 60_000L
    }
}
