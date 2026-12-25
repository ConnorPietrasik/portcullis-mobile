package top.pietrasik.portcullis.feature.servitor

import androidx.compose.runtime.mutableStateOf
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
import top.pietrasik.portcullis.feature.servitor.models.ExtensionDialog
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

    /** Frame bodies answered on a stream that stays open after its frames. */
    private val heldStreams = ConcurrentLinkedQueue<String>()

    /** Dialog answers in order; unqueued reads answer with an empty set. */
    private val dialogAnswers = ConcurrentLinkedQueue<MockResponse>()

    /** File listing answers in order; unqueued reads answer with the fixture. */
    private val fileAnswers = ConcurrentLinkedQueue<MockResponse>()

    /** Row reads in order; unqueued reads answer with the current row. */
    private val rowAnswers = ConcurrentLinkedQueue<MockResponse>()

    /** Browser status reads in order; unqueued reads answer with the fixture status. */
    private val browserAnswers = ConcurrentLinkedQueue<MockResponse>()

    /** Watch answers in order; unqueued asks answer watching. */
    private val watchAnswers = ConcurrentLinkedQueue<MockResponse>()

    /** Frame answers in order; unqueued fetches answer with un-decodable bytes. */
    private val frameAnswers = ConcurrentLinkedQueue<MockResponse>()

    /** Every path asked for, in order: a held stream makes `takeRequest` racy. */
    private val asked = ConcurrentLinkedQueue<String>()

    /** Holds the last stream open, which is what a live one does once its frames are spent. */
    private val holding = CountDownLatch(1)

    /** One latch per held stream, released at tear-down. */
    private val heldLatches = ConcurrentLinkedQueue<CountDownLatch>()

    @Volatile
    private var busy = false

    @Volatile
    private var handoff: String? = null

    private val listed: SessionList by lazy {
        apiJson.decodeFromString(SessionList.serializer(), fixture("sessions"))
    }

    private val sid: String get() = listed.sessions.first().id

    private val row: SessionRow get() = listed.sessions.first().copy(busy = busy, browserHandoff = handoff)

    @BeforeEach
    fun setUp() {
        api = ServitorApi(ApiClient(OkHttpClient.Builder().build()), server.url("/"), ThumbFetcher(OkHttpClient.Builder().build(), server.url("/")))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = requireNotNull(request.target)
                asked.add(target)
                // The route is the path: the tail and the snapshot carry a query of their own.
                val path = target.substringBefore('?')
                return when {
                    path.endsWith("/messages") -> answer(snapshots.poll())
                    path.endsWith("/events") -> heldStreams.poll()?.let { stream(it) } ?: streams.poll()?.let { answer(it, EventStream) } ?: hold()
                    path.endsWith("/dialogs") -> dialogAnswers.poll() ?: answer("{\"dialogs\":[]}")
                    path.endsWith("/files") -> fileAnswers.poll() ?: answer(fixture("files"))
                    path.endsWith("/browser/watch") -> watchAnswers.poll() ?: answer("""{"watching":true,"subject":null}""")
                    "/browser/frame/" in path -> frameAnswers.poll() ?: MockResponse.Builder().body(okio.Buffer().write(byteArrayOf(1, 2, 3))).build()
                    path.endsWith("/browser") -> browserAnswers.poll() ?: answer(browserStatusJson)
                    else -> rowAnswers.poll() ?: answer(apiJson.encodeToString(SessionRow.serializer(), row))
                }
            }
        }
    }

    @AfterEach
    fun tearDown() {
        holding.countDown()
        heldLatches.forEach { it.countDown() }
    }

    private fun answer(body: String?, contentType: String? = null): MockResponse {
        if (body == null) return MockResponse.Builder().code(500).build()
        val response = MockResponse.Builder().body(body)
        if (contentType != null) response.addHeader("Content-Type", contentType)
        return response.build()
    }

    /** Write [body] and hold the connection open, as a live stream does once its frames are spent. */
    private fun stream(body: String): MockResponse {
        val latch = CountDownLatch(1)
        heldLatches.add(latch)
        return MockResponse.Builder()
            .addHeader("Content-Type", EventStream)
            .body(
                object : mockwebserver3.MockResponseBody {
                    // Longer than the body: the client blocks waiting for bytes the latch holds
                    // back, instead of seeing EOF at the end of the frames.
                    override val contentLength: Long = body.toByteArray(Charsets.UTF_8).size.toLong() + HoldBytes
                    override fun writeTo(sink: okio.BufferedSink) {
                        sink.writeUtf8(body)
                        sink.flush()
                        latch.await(5, TimeUnit.SECONDS)
                    }
                },
            )
            .build()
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

        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.take(2).toList()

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

        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.take(1).toList()

        assertTrue(requireNotNull(updates.single().body).running)
    }

    // Failed snapshot sends no body, so it cannot read as an empty session.
    @Test
    fun `a failed snapshot sends no body`() = runTest {
        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.take(1).toList()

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

        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null)) { gaps++ }.toList()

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
        val attach = launch { sessionDetail(api, sid, ask, Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.collect { } }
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
        val attach = launch { sessionDetail(api, sid, ask, Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.collect { } }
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
        val attach = launch { sessionDetail(api, sid, ask, Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.collect { } }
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
        val attach = launch { sessionDetail(api, sid, ask, Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.collect { } }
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
        val attach = launch { sessionDetail(api, sid, ask, Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.collect { } }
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
        val attach = launch { sessionDetail(api, sid, ask, Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.collect { updates.add(it) } }
        // Wait until the frame has landed, so its cursor is the one a re-open must keep.
        withTimeout(AwaitMillis) { while (updates.none { it.body?.running == true }) delay(AwaitStepMillis) }

        snapshots.add(snapshot(message("e1", "user", "hello")))
        ask.value = listOf(Ask.Tools, Ask.Thinking)
        awaitAskedCount({ it.contains("/events") && it.contains("after=99") }, 1)
        attach.cancel()
        assertEquals(2, asked.count { it.contains("/messages") }, asked.joinToString())
        // The stream's own reattach may repeat `after=41`; the re-open is the one that carries 99.
        assertTrue(asked.last { it.contains("/events") }.contains("after=99"), asked.joinToString())
    }

    // A failed growth followed by a shrink back to the snapshot's ask re-opens the tail lean:
    // the failed growth already moved the tail, and equality with `snapshotAsk` hides that.
    @Test
    fun `a failed growth that shrinks back re-opens the tail lean`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        val ask = MutableStateFlow(listOf(Ask.Tools))
        val attach = launch { sessionDetail(api, sid, ask, Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.collect { } }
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

    // The pending set is read on attach, so a dialog parked before the screen opens still shows.
    @Test
    fun `dialogs are read on attach`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        dialogAnswers.add(MockResponse.Builder().body(dialogsBody).build())

        val pending = PendingDialogs()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), pending, mutableStateOf<String?>(null)) {}.collect { }
        }
        withTimeout(AwaitMillis) { while (pending.visible.isEmpty()) delay(AwaitStepMillis) }
        attach.cancel()

        assertEquals(listOf("d-1"), pending.visible.map { it.id })
    }

    // A parked dialog is only a notification: the frame re-reads the full record.
    @Test
    fun `an extension_dialog frame re-reads the pending set`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: extension_dialog\ndata: {}\n\n")
        dialogAnswers.add(MockResponse.Builder().body("{\"dialogs\":[]}").build())
        dialogAnswers.add(MockResponse.Builder().body(dialogsBody).build())

        val pending = PendingDialogs()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), pending, mutableStateOf<String?>(null)) {}.collect { }
        }
        withTimeout(AwaitMillis) { while (pending.visible.isEmpty()) delay(AwaitStepMillis) }
        attach.cancel()

        assertEquals(2, asked.count { it.endsWith("/dialogs") }, asked.joinToString())
        assertEquals(listOf("d-1"), pending.visible.map { it.id })
    }

    // Answering from another client publishes extension_dialog_answered: the set re-reads,
    // so a card answered elsewhere does not linger here.
    @Test
    fun `an extension_dialog_answered frame re-reads the pending set`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: extension_dialog_answered\ndata: {}\n\n")
        dialogAnswers.add(MockResponse.Builder().body(dialogsBody).build())
        dialogAnswers.add(MockResponse.Builder().body("{\"dialogs\":[]}").build())

        val pending = PendingDialogs()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), pending, mutableStateOf<String?>(null)) {}.collect { }
        }
        withTimeout(AwaitMillis) { while (asked.count { it.endsWith("/dialogs") } < 2 || pending.visible.isNotEmpty()) delay(AwaitStepMillis) }
        attach.cancel()

        assertEquals(2, asked.count { it.endsWith("/dialogs") }, asked.joinToString())
        assertTrue(pending.visible.isEmpty())
    }

    // 409 means the process is dead, and a dialog dies with it.
    @Test
    fun `a 409 on the dialogs read clears the pending set`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: extension_dialog_resolved\ndata: {}\n\n")
        dialogAnswers.add(MockResponse.Builder().body(dialogsBody).build())
        dialogAnswers.add(MockResponse.Builder().code(409).body("{\"detail\":\"no live process\"}").build())

        val pending = PendingDialogs()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), pending, mutableStateOf<String?>(null)) {}.collect { }
        }
        withTimeout(AwaitMillis) { while (asked.count { it.endsWith("/dialogs") } < 2 || pending.visible.isNotEmpty()) delay(AwaitStepMillis) }
        attach.cancel()

        assertTrue(pending.visible.isEmpty())
    }

    // A 404 on a dialogs re-read means the session is gone, so it surfaces instead of
    // keeping the last set silently; the set itself stays until the screen leaves.
    @Test
    fun `a 404 on the dialogs read surfaces as a refusal`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: extension_dialog\ndata: {}\n\n")
        dialogAnswers.add(MockResponse.Builder().body(dialogsBody).build())
        dialogAnswers.add(MockResponse.Builder().code(404).body("{\"detail\":\"no such session\"}").build())

        val pending = PendingDialogs()
        val updates = ConcurrentLinkedQueue<Poll<Transcript>>()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), pending, mutableStateOf<String?>(null)) {}.collect { updates.add(it) }
        }
        withTimeout(AwaitMillis) { while (updates.size < 2) delay(AwaitStepMillis) }
        attach.cancel()

        val failure = requireNotNull(updates.last().failure) as PollFailure.Refused
        assertEquals(404, failure.status)
        assertEquals(listOf("d-1"), pending.visible.map { it.id })
    }

    // A failed snapshot ends the attach, so stale dialogs and badge from the last one do not linger.
    @Test
    fun `a failed snapshot clears stale dialogs and handoff`() = runTest {
        val pending = PendingDialogs()
        pending.refresh(listOf(ExtensionDialog(id = "d-1", method = ExtensionDialog.Method.confirm)))
        val badge = mutableStateOf<String?>("captcha at the login")
        rowAnswers.add(MockResponse.Builder().code(500).body("{}").build())

        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), pending, badge) {}.take(1).toList()

        assertEquals(1, updates.size)
        assertNull(updates.single().body)
        assertTrue(pending.visible.isEmpty())
        assertNull(badge.value)
    }

    // The handoff badge seeds from the row read, like `busy`.
    @Test
    fun `the handoff badge seeds from the row`() = runTest {
        handoff = "captcha at the login"
        snapshots.add(snapshot(message("e1", "user", "hello")))

        val badge = mutableStateOf<String?>(null)
        val updates = sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), badge) {}.take(1).toList()

        assertEquals(1, updates.size)
        assertEquals("captcha at the login", badge.value)
    }

    // A rename re-reads the row, so the title follows the server's settled name.
    @Test
    fun `a session_renamed frame re-reads the row`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: session_renamed\ndata: {}\n\n")
        rowAnswers.add(answer(apiJson.encodeToString(SessionRow.serializer(), row)))
        rowAnswers.add(
            answer(
                apiJson.encodeToString(
                    SessionRow.serializer(),
                    row.copy(displayName = "the new name", named = true),
                ),
            ),
        )

        val rowState = mutableStateOf<SessionRow?>(null)
        val updates = ConcurrentLinkedQueue<Poll<Transcript>>()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null), row = rowState) {}.collect { updates.add(it) }
        }
        withTimeout(AwaitMillis) { while (rowState.value?.displayName != "the new name") delay(AwaitStepMillis) }
        attach.cancel()

        assertEquals("the new name", rowState.value?.displayName)
    }

    // A failed re-read on browser_handoff keeps the last badge, like a failed dialogs read.
    @Test
    fun `a failed browser_handoff re-read keeps the badge`() = runBlocking {
        handoff = "captcha at the login"
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: browser_handoff\ndata: {}\n\n")
        rowAnswers.add(answer(apiJson.encodeToString(SessionRow.serializer(), row)))
        rowAnswers.add(MockResponse.Builder().code(500).body("{}").build())

        val badge = mutableStateOf<String?>(null)
        val updates = ConcurrentLinkedQueue<Poll<Transcript>>()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), badge) {}.collect { updates.add(it) }
        }
        withTimeout(AwaitMillis) { while (updates.size < 2) delay(AwaitStepMillis) }
        attach.cancel()

        assertEquals("captcha at the login", badge.value)
    }

    private val browserStatusJson =
        """{"session_id":"s1","wanted":true,"up":true,"slot":"slot1","display":1,"cdp_port":9222,"vnc_port":5901,"cdp_url":"http://127.0.0.1:9222","cdp":{"answering":true,"browser":"chrome"},"window":null,"screen":null,"vnc_port_open":true,"xvfb_socket":true,"processes":3,"profile":{"path":"/profile","exists":true,"files":10,"bytes":1024,"age_days":1.5,"durable":true},"golden":{"path":"/golden","exists":false,"entries":0,"mode":null,"owner":null},"log":"","handoff":null,"watching":false,"subject":null,"problems":[]} """

    @Test
    fun `the browser status is read on attach`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))

        val attach = launched()
        val read = awaitAsked { it.endsWith("/browser") }

        attach.cancel()
        assertEquals("/api/v1/sessions/$sid/browser", read)
    }

    @Test
    fun `a browser_up frame re-reads the status`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: browser_up\ndata: {}" + "\n\n")

        val attach = launched()
        awaitAskedCount({ it.endsWith("/browser") }, 2)
        attach.cancel()
    }

    @Test
    fun `a browser_frame pointer is told and fetched by seq`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: browser_frame\ndata: {\"seq\":7,\"gen\":1,\"w\":480,\"h\":300,\"bytes\":123,\"url\":\"https://example.test\",\"title\":\"Example\"}" + "\n\n")

        val browser = BrowserView()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null), browser = browser, framesOn = mutableStateOf(true)) {}.collect { }
        }
        awaitAsked { it.endsWith("/browser/watch") }
        val fetched = awaitAsked { it.contains("/browser/frame/7") }
        attach.cancel()

        assertTrue(fetched.contains("/browser/frame/7"), fetched)
        assertEquals(7, browser.pointer.value?.seq)
    }

    @Test
    fun `a reconnect re-tells the watch`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: browser_frame\ndata: {\"seq\":7,\"gen\":1,\"w\":480,\"h\":300,\"bytes\":123,\"url\":\"https://example.test\",\"title\":\"Example\"}" + "\n\n")

        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null), browser = BrowserView(), framesOn = mutableStateOf(true)) {}.collect { }
        }
        awaitAskedCount({ it.endsWith("/browser/watch") }, 2)
        attach.cancel()
    }

    @Test
    fun `a failed attach drops the last browser view`() = runBlocking {
        val browser = BrowserView()
        browser.accept(BrowserPointer(1, 1, 480, 300, "https://example.test", "Example"))

        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null), browser = browser) {}.collect { }
        }
        withTimeout(AwaitMillis) {
            while (browser.pointer.value != null) delay(AwaitStepMillis)
        }
        attach.cancel()

        assertNull(browser.pointer.value)
    }

    @Test
    fun `browser_frame_off drops the pointer and re-reads the status`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        // Held open: a closed stream reconnects, and a reconnect re-tells the watch.
        heldStreams.add("id: 42\nevent: browser_frame\ndata: {\"seq\":7,\"gen\":1,\"w\":480,\"h\":300,\"bytes\":123,\"url\":\"https://example.test\",\"title\":\"Example\"}" + "\n\nid: 43\nevent: browser_frame_off\ndata: {}" + "\n\n")
        // The off's re-read answers down, so its landing is observable apart from the attach's.
        browserAnswers.add(answer(browserStatusJson))
        browserAnswers.add(answer(browserStatusJson.replace("\"up\":true", "\"up\":false")))

        val browser = BrowserView()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null), browser = browser, framesOn = mutableStateOf(true)) {}.collect { }
        }
        // The watch must land before the off can clear its mark: waiting on the off alone
        // can pass while the watch is still in flight.
        withTimeout(AwaitMillis) {
            while (!browser.told) delay(AwaitStepMillis)
        }
        withTimeout(AwaitMillis) {
            while (browser.told || browser.pointer.value != null || browser.status.value.body?.up != false) delay(AwaitStepMillis)
        }
        attach.cancel()

        assertNull(browser.pointer.value)
        assertEquals(false, browser.status.value.body?.up)
        // An off clears the tell-mark without re-telling: the attach's one ask stands.
        assertFalse(browser.told)
        assertEquals(2, asked.count { it.endsWith("/browser") }, asked.joinToString())
        assertEquals(1, asked.count { it.endsWith("/browser/watch") }, asked.joinToString())
    }

    private val dialogsBody =
        """{"dialogs":[{"id":"d-1","method":"confirm","title":"Clear session?","message":"All messages will be lost."}]}"""

    /** Attach, collecting into nothing: these tests read what was asked for. */
    private fun CoroutineScope.launched(ask: List<String> = listOf(Ask.Tools)) =
        launch { sessionDetail(api, sid, MutableStateFlow(ask), Fold(), PendingDialogs(), mutableStateOf<String?>(null)) {}.collect { } }

    @Test
    fun `the file listing is read on attach`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))

        val attach = launched()
        val read = awaitAsked { it.endsWith("/files") }

        attach.cancel()
        assertEquals("/api/v1/sessions/$sid/files", read)
    }

    @Test
    fun `a files_changed frame applies the delta without a re-fetch`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: files_changed\ndata: {\"added\":[],\"changed\":[],\"removed\":[\"a.md\"],\"at\":1.0}\n\n")

        val files = SessionFiles()
        val attach = launch {
            sessionDetail(api, sid, MutableStateFlow(emptyList()), Fold(), PendingDialogs(), mutableStateOf<String?>(null), files) {}.collect { }
        }
        withTimeout(AwaitMillis) {
            while (files.state.value.body?.outbox?.map { it.path } != listOf("notes/report.md")) delay(AwaitStepMillis)
        }
        attach.cancel()

        assertEquals(1, asked.count { it.endsWith("/files") }, asked.joinToString())
    }

    @Test
    fun `a file_uploaded frame revalidates the listing`() = runBlocking {
        snapshots.add(snapshot(message("e1", "user", "hello")))
        streams.add("id: 42\nevent: file_uploaded\ndata: {}\n\n")

        val attach = launched()
        awaitAskedCount({ it.endsWith("/files") }, 2)
        attach.cancel()
    }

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

/** Bytes past the end of a held stream's frames, so the client waits instead of seeing EOF. */
private const val HoldBytes = 1024L * 1024L
