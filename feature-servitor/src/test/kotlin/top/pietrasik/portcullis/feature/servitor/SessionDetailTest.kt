package top.pietrasik.portcullis.feature.servitor

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.jvm.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.servitor.models.SessionList
import top.pietrasik.portcullis.feature.servitor.models.SessionRow

/** The detail attach against the three routes it reads. */
class SessionDetailTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var api: ServitorApi

    /** Snapshot bodies in order; a read past the last one is a 500, not a hang. */
    private val snapshots = ConcurrentLinkedQueue<String>()

    /** Frame bodies the stream answers with, in order. */
    private val streams = ConcurrentLinkedQueue<String>()

    /** Every path asked for, in order: a held stream makes `takeRequest` racy. */
    private val asked = ConcurrentLinkedQueue<String>()

    /** Holds the last stream open, which is what a live one does once its frames are spent. */
    private val holding = CountDownLatch(1)

    @Volatile
    private var busy = false

    private val listed: SessionList by lazy {
        apiJson.decodeFromString(SessionList.serializer(), fixture("sessions"))
    }

    private val sid: String get() = listed.sessions.first().id

    private val row: SessionRow get() = listed.sessions.first().copy(busy = busy)

    @BeforeEach
    fun setUp() {
        api = ServitorApi(ApiClient(OkHttpClient.Builder().build()), server.url("/"))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = requireNotNull(request.target)
                asked.add(target)
                // The route is the path: the tail and the snapshot carry a query of their own.
                val path = target.substringBefore('?')
                return when {
                    path.endsWith("/messages") -> answer(snapshots.poll())
                    path.endsWith("/events") -> streams.poll()?.let { answer(it, EventStream) } ?: hold()
                    else -> answer(apiJson.encodeToString(SessionRow.serializer(), row))
                }
            }
        }
    }

    @AfterEach
    fun tearDown() {
        holding.countDown()
    }

    private fun answer(body: String?, contentType: String? = null): MockResponse {
        if (body == null) return MockResponse.Builder().code(500).build()
        val response = MockResponse.Builder().body(body)
        if (contentType != null) response.addHeader("Content-Type", contentType)
        return response.build()
    }

    /** Hold the connection open, as a live stream does. */
    private fun hold(): MockResponse {
        holding.await(5, TimeUnit.SECONDS)
        return MockResponse.Builder().build()
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/servitor/$name.json")).readBytes().decodeToString()

    // Cursor is the only thing keeping a connect off the ring's top.
    @Test
    fun `the tail opens at the snapshot's cursor`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))

        val attach = launched()
        val tail = awaitAsked { it.contains("/events") }

        attach.cancel()
        assertTrue(tail.contains("after=41"), tail)
    }

    // One parameter per entry.
    @Test
    fun `the ask goes one parameter per entry`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))

        val attach = launched(listOf(Ask.Thinking, Ask.Compaction, Ask.call("c1")))
        val read = awaitAsked { it.contains("/messages") }

        attach.cancel()
        assertTrue(read.contains("want=thinking"), read)
        assertTrue(read.contains("want=compaction"), read)
        assertTrue(read.contains("want=tool%3Ac1"), read)
    }

    // A frame names no message, so the entry only a snapshot can honour is a 400 on the tail.
    @Test
    fun `a message entry is kept off the tail`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))

        val attach = launched(listOf(Ask.Thinking, Ask.message("e1")))
        val tail = awaitAsked { it.contains("/events") }
        val read = asked.first { it.contains("/messages") }

        attach.cancel()
        assertFalse(tail.contains("think%3A"), tail)
        assertTrue(read.contains("want=think%3Ae1"), read)
    }

    // Settled rows come from a re-read, not deltas.
    @Test
    fun `a settled run re-reads the snapshot`() = runTest {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        snapshots.add(snapshot(message("e1", "user", "hello"), message("e2", "assistant", "done")))
        streams.add("id: 42\nevent: agent_settled\ndata: {}\n\n")

        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold()) {}.take(2).toList()

        assertEquals(listOf("e1"), updates.first().body?.rows?.map { it.id })
        assertEquals(listOf("e1", "e2"), updates.last().body?.rows?.map { it.id })
    }

    // `busy` must be read after the snapshot's cursor is taken, or a run
    // starting between the two is missed by both.
    @Test
    fun `the row is read after the snapshot`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))

        val attach = launched()
        awaitAsked { it.contains("/events") }
        attach.cancel()

        val messagesAt = asked.indexOfFirst { it.contains("/messages") }
        val rowAt = asked.indexOfFirst { it.endsWith("/$sid") }
        assertTrue(messagesAt in 0 until rowAt, asked.joinToString())
    }

    // `busy` seeds running: in-flight frames predate the cursor.
    @Test
    fun `a run in flight is running before the first frame`() = runTest {
        busy = true
        snapshots.add(snapshot(message("e1", "user", "hello")))

        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold()) {}.take(1).toList()

        assertTrue(requireNotNull(updates.single().body).running)
    }

    // Failed snapshot sends no body, so it cannot read as an empty session.
    @Test
    fun `a failed snapshot sends no body`() = runTest {
        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold()) {}.take(1).toList()

        assertNull(updates.single().body)
        val failure = requireNotNull(updates.single().failure) as PollFailure.Refused
        assertEquals(500, failure.status)
    }

    // The position a gap names is gone, so the feed ends and the caller fetches again.
    @Test
    fun `a gap ends the feed`() = runTest {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("event: gap\ndata: {\"after\":41}\n\n")
        var gaps = 0

        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold()) { gaps++ }.toList()

        assertEquals(1, gaps)
        assertEquals(1, updates.size)
    }

    // A row the snapshot answers with: every field the model requires, and nothing else.
    private fun message(id: String, role: String, text: String) =
        """{"id":"$id","parent_id":null,"timestamp":null,"role":"$role","text":"$text","thinking":"","thinking_signature":"","tool_calls":[]}"""

    // A `think:` entry only a snapshot can honour re-fetches `messages`; the tail is untouched.
    @Test
    fun `a message-only ask growth re-fetches the snapshot without re-opening the tail`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        snapshots.add(snapshot(message("e1", "user", "hello")))
        val ask = MutableStateFlow(listOf(Ask.Tools))
        val attach = launch { sessionDetail(api, sid, ask, Fold()) {}.collect { } }
        awaitAsked { it.contains("/events") }

        ask.value = listOf(Ask.Tools, Ask.message("e1"))
        val read = awaitAsked { it.contains("want=think%3Ae1") }
        attach.cancel()
        assertTrue(read.contains("/messages"), read)
        assertEquals(1, asked.count { it.contains("/events") }, asked.joinToString())
    }

    // A stream ask that shrinks re-opens the tail at the last frame, with no snapshot re-fetch.
    @Test
    fun `a stream ask that shrinks re-opens the tail without a re-fetch`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        val ask = MutableStateFlow(listOf(Ask.Tools, Ask.Thinking))
        val attach = launch { sessionDetail(api, sid, ask, Fold()) {}.collect { } }
        awaitAsked { it.contains("/events") }

        ask.value = listOf(Ask.Tools)
        awaitAsked { it.contains("/events") && !it.contains("want=thinking") }
        attach.cancel()
        assertEquals(1, asked.count { it.contains("/messages") }, asked.joinToString())
        assertEquals(2, asked.count { it.contains("/events") }, asked.joinToString())
    }

    // Growing back to the snapshot's ask still re-opens the tail: the shrink moved it, and
    // `snapshotAsk` is not updated by a shrink, so equality with it is no proof the tail is current.
    @Test
    fun `a stream ask that shrinks and grows back re-opens the tail again`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        val ask = MutableStateFlow(listOf(Ask.Tools, Ask.Thinking))
        val attach = launch { sessionDetail(api, sid, ask, Fold()) {}.collect { } }
        awaitAsked { it.contains("/events") }

        ask.value = listOf(Ask.Tools)
        awaitAsked { it.contains("/events") && !it.contains("want=thinking") }

        ask.value = listOf(Ask.Tools, Ask.Thinking)
        awaitAskedCount({ it.contains("/events") && it.contains("want=thinking") }, 2)
        attach.cancel()
        assertEquals(1, asked.count { it.contains("/messages") }, asked.joinToString())
        assertEquals(3, asked.count { it.contains("/events") }, asked.joinToString())
    }

    // A stream entry that grows needs the snapshot too: it never held a body it was not asked for.
    @Test
    fun `a stream ask that grows re-fetches and re-opens`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        snapshots.add(snapshot(message("e1", "user", "hello")))
        val ask = MutableStateFlow<List<String>>(emptyList())
        val attach = launch { sessionDetail(api, sid, ask, Fold()) {}.collect { } }
        awaitAsked { it.contains("/events") }

        ask.value = listOf(Ask.Tools)
        awaitAsked { it.contains("/messages") && it.contains("want=tools") }
        awaitAsked { it.contains("/events") && it.contains("want=tools") }
        attach.cancel()
        assertEquals(2, asked.count { it.contains("/messages") }, asked.joinToString())
        assertEquals(2, asked.count { it.contains("/events") }, asked.joinToString())
    }

    // A failed refetch does not mark the ask fetched: growing back retries it.
    @Test
    fun `a failed ask refetch is retried when the ask grows back`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        val ask = MutableStateFlow(listOf(Ask.Tools))
        val attach = launch { sessionDetail(api, sid, ask, Fold()) {}.collect { } }
        awaitAsked { it.contains("/events") }

        // No snapshot queued: this refetch is a 500.
        ask.value = listOf(Ask.Tools, Ask.Thinking)
        awaitAskedCount({ it.contains("/messages") && it.contains("want=thinking") }, 1)

        snapshots.add(snapshot(message("e1", "user", "hello")))
        ask.value = emptyList()
        awaitAskedCount({ it.contains("/events") && !it.contains("want=") }, 1)

        ask.value = listOf(Ask.Tools, Ask.Thinking)
        awaitAskedCount({ it.contains("/messages") && it.contains("want=thinking") }, 2)
        awaitAskedCount({ it.contains("/events") }, 3)
        attach.cancel()
        assertEquals(3, asked.count { it.contains("/messages") }, asked.joinToString())
    }

    // A re-opened tail keeps the newest frame's cursor: a snapshot taken before a frame was
    // delivered must not send the tail back over it.
    @Test
    fun `a re-opened tail keeps the newest frame cursor over a stale snapshot cursor`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 99\nevent: agent_start\ndata: {}\n\n")
        val ask = MutableStateFlow(listOf(Ask.Tools))
        val updates = ConcurrentLinkedQueue<Poll<Transcript>>()
        val attach = launch { sessionDetail(api, sid, ask, Fold()) {}.collect { updates.add(it) } }
        // Wait until the frame has landed, so its cursor is the one a re-open must keep.
        withTimeout(AwaitMillis) { while (updates.none { it.body?.running == true }) delay(AwaitStepMillis) }

        snapshots.add(snapshot(message("e1", "user", "hello")))
        ask.value = listOf(Ask.Tools, Ask.Thinking)
        awaitAskedCount({ it.contains("/events") && it.contains("after=99") }, 1)
        attach.cancel()
        assertEquals(2, asked.count { it.contains("/messages") }, asked.joinToString())
        assertEquals(2, asked.count { it.contains("/events") }, asked.joinToString())
    }

    // A failed growth followed by a shrink back to the snapshot's ask re-opens the tail lean:
    // the failed growth already moved the tail, and equality with `snapshotAsk` hides that.
    @Test
    fun `a failed growth that shrinks back re-opens the tail lean`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        val ask = MutableStateFlow(listOf(Ask.Tools))
        val attach = launch { sessionDetail(api, sid, ask, Fold()) {}.collect { } }
        awaitAsked { it.contains("/events") }

        // No snapshot queued: this refetch is a 500, but the tail still follows the ask.
        ask.value = listOf(Ask.Tools, Ask.Thinking)
        awaitAskedCount({ it.contains("/messages") && it.contains("want=thinking") }, 1)
        awaitAskedCount({ it.contains("/events") && it.contains("want=thinking") }, 1)

        ask.value = listOf(Ask.Tools)
        awaitAskedCount({ it.contains("/events") && !it.contains("want=thinking") }, 2)
        attach.cancel()
        assertEquals(2, asked.count { it.contains("/messages") }, asked.joinToString())
        assertEquals(3, asked.count { it.contains("/events") }, asked.joinToString())
    }

    /** Attach, collecting into nothing: these tests read what was asked for. */
    private fun CoroutineScope.launched(ask: List<String> = listOf(Ask.Tools)) =
        launch { sessionDetail(api, sid, MutableStateFlow(ask), Fold()) {}.collect { } }

    /** The first path matching [what], which the reader issues on its own thread. */
    private suspend fun awaitAsked(what: (String) -> Boolean): String = withTimeout(AwaitMillis) {
        while (true) {
            asked.firstOrNull(what)?.let { return@withTimeout it }
            delay(AwaitStepMillis)
        }

        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    /** The [count]-th path matching [what]. */
    private suspend fun awaitAskedCount(what: (String) -> Boolean, count: Int) = withTimeout(AwaitMillis) {
        while (asked.count(what) < count) delay(AwaitStepMillis)
    }

    private fun snapshot(vararg messages: String) =
        """{"leaf_id":null,"cursor":41,"messages":[${messages.joinToString(",")}],"model":null}"""
}

private const val EventStream = "text/event-stream"

/** Long enough for a connect on a loopback, short enough that a missing one fails quickly. */
private const val AwaitMillis = 5_000L
private const val AwaitStepMillis = 20L
