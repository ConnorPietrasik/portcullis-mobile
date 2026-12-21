package top.pietrasik.portcullis.feature.servitor

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.jvm.Volatile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.servitor.models.SessionList

/** The feed against a server that answers both routes it reads. */
class SessionFeedTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var api: ServitorApi

    /** Bodies the listing answers with, in order; a request past the last one is a 500, not a hang.
     * Written before the feed launches, drained on the dispatcher's thread. */
    private val listingBodies = ConcurrentLinkedQueue<String>()

    /** Frame bodies the stream answers with, in order. */
    private val streams = ConcurrentLinkedQueue<String>()

    /** Set for a stream that refuses rather than frames: the reader gives up on one. */
    @Volatile
    private var refusal: Int? = null

    /** Bytes the stream writes every [ThrottlePeriodMillis]; null writes them all at once. */
    @Volatile
    private var throttle: Long? = null

    /** How many times the listing was asked for. */
    private val listings = AtomicInteger()

    /** Holds the last stream open, which is what a live one does once its frames are spent. */
    private val holding = CountDownLatch(1)

    /** What the fixture decodes to: every refetch has to land on it again. */
    private val listed: SessionList by lazy {
        apiJson.decodeFromString(SessionList.serializer(), fixture("sessions"))
    }

    /** Thumb answers, in order, for priming the fetcher's stores before a feed runs. */
    private val thumbAnswers = ConcurrentLinkedQueue<MockResponse>()

    private lateinit var thumbs: ThumbFetcher

    @BeforeEach
    fun setUp() {
        thumbs = ThumbFetcher(OkHttpClient.Builder().build(), server.url("/"))
        api = ServitorApi(ApiClient(OkHttpClient.Builder().build()), server.url("/"), thumbs)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = requireNotNull(request.target)
                return when {
                    target.contains("/thumbs/") -> thumbAnswers.poll() ?: MockResponse.Builder().code(500).build()
                    target.startsWith("/api/v1/sessions") -> answerListing()
                    target.startsWith("/api/v1/events") -> refusal?.let { refuse(it) } ?: answerStream()
                    else -> MockResponse.Builder().code(500).build()
                }
            }
        }
    }

    @AfterEach
    fun tearDown() {
        holding.countDown()
    }

    private fun answerListing(): MockResponse {
        listings.incrementAndGet()
        return listingBodies.poll()
            ?.let { MockResponse.Builder().body(it).build() }
            ?: MockResponse.Builder().code(500).build()
    }

    private fun answerStream(): MockResponse {
        val frames = streams.poll()
        if (frames != null) {
            val response = MockResponse.Builder()
                .addHeader("Content-Type", "text/event-stream")
                .body(frames)
            return throttle?.let { response.throttleBody(it, ThrottlePeriodMillis, TimeUnit.MILLISECONDS).build() }
                ?: response.build()
        }
        // A stream with nothing left to send holds the connection rather than ending: a live one does
        // not end, and one that did would be reconnected to until the test cancelled it.
        holding.await()
        return MockResponse.Builder().build()
    }

    private fun refuse(status: Int) = MockResponse.Builder()
        .code(status)
        .body("""{"detail":"admins only"}""")
        .build()

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/servitor/$name.json")).readBytes().decodeToString()

    // A frame fetches the list again.
    @Test
    fun `a frame fetches the list again`() = runTest {
        listingBodies.add(fixture("sessions"))
        listingBodies.add(fixture("sessions"))
        streams.add("id: 41\nevent: agent_start\ndata: {}\n\n")

        val updates = sessionFeed(api) {}.take(2).toList()

        assertEquals(listOf(listed, listed), updates.map { it.body })
    }

    // A global released frame drops the session's thumbs, and still refetches the list.
    @Test
    fun `a global released frame evicts the session's thumbs`() = runTest {
        thumbAnswers.add(MockResponse.Builder().addHeader("ETag", "\"t1\"").body("jpeg").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        server.takeRequest()

        listingBodies.add(fixture("sessions"))
        listingBodies.add(fixture("sessions"))
        streams.add("id: 42\nevent: released\ndata: {\"session_id\":\"s1\",\"detail\":\"closed\",\"ts\":1.0}\n\n")

        sessionFeed(api) {}.take(2).toList()

        thumbAnswers.add(MockResponse.Builder().addHeader("ETag", "\"t2\"").body("jpeg-two").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        assertNull(takeThumbRequest().headers["If-None-Match"])
    }

    // A released frame that does not name its session refetches without evicting.
    @Test
    fun `a released frame without a session id leaves the thumbs standing`() = runTest {
        thumbAnswers.add(MockResponse.Builder().addHeader("ETag", "\"t1\"").body("jpeg").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        server.takeRequest()

        listingBodies.add(fixture("sessions"))
        listingBodies.add(fixture("sessions"))
        streams.add("id: 42\nevent: released\ndata: not-json\n\n")

        sessionFeed(api) {}.take(2).toList()

        thumbAnswers.add(MockResponse.Builder().addHeader("ETag", "\"t2\"").body("jpeg-two").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        assertEquals("\"t1\"", takeThumbRequest().headers["If-None-Match"])
    }

    /** The feed's own requests are still queued ahead of the thumb fetch; take until the thumb one. */
    private fun takeThumbRequest(): RecordedRequest {
        while (true) {
            val request = server.takeRequest()
            if (requireNotNull(request.target).contains("/thumbs/")) return request
        }
    }

    // The position a gap names is gone, so resuming it would gap again: the feed ends and says why.
    @Test
    fun `a gap ends the feed and says why`() = runTest {
        listingBodies.add(fixture("sessions"))
        streams.add("event: gap\ndata: {\"after\":41}\n\n")
        var gaps = 0

        val updates = sessionFeed(api) { gaps++ }.toList()

        assertEquals(1, gaps)
        assertEquals(listOf(listed), updates.map { it.body })
    }

    // A gap that trails a moved frame must not be lost to the frame ahead of it: whichever order
    // the two land in, the feed ends through onGap.
    @Test
    fun `a gap behind a moved frame still ends the feed`() = runTest {
        listingBodies.add(fixture("sessions"))
        streams.add("id: 41\nevent: agent_start\ndata: {}\n\nevent: gap\ndata: {\"after\":41}\n\n")
        var gaps = 0

        sessionFeed(api) { gaps++ }.toList()

        assertEquals(1, gaps)
    }

    // A refusal arrives from a request of its own, so which answer gets there first is not the
    // feed's to promise; the list stands under it either way.
    @Test
    fun `a stream refusal keeps the list standing`() = runTest {
        listingBodies.add(fixture("sessions"))
        refusal = 403

        val updates = sessionFeed(api) {}.toList()

        val refused = updates.single { it.failure != null }
        assertEquals(PollFailure.Refused(403, "admins only"), refused.failure)
        assertEquals(listed, refused.body)
    }

    // A session that never stops talking must not drive a fetch per frame. These arrive every 150ms,
    // which is faster than a phone can list them and slower than the reader can read them, so a feed
    // without a window spends one fetch on each. The window is wall clock, so this waits on wall
    // clock rather than on the test scheduler's.
    @Test
    fun `a stream that never stops talking costs one fetch per window`() = runBlocking {
        val sessions = fixture("sessions")
        repeat(4) { listingBodies.add(sessions) }
        streams.add((41..48).joinToString("") { "id: $it\nevent: agent_start\ndata: {}\n\n" })
        throttle = ThrottledBytes

        val feed = launch { sessionFeed(api) {}.collect { } }
        delay(2_500)
        feed.cancel()

        // One for the list on open and one per window after it, against one per frame without.
        assertTrue(listings.get() in 2..4, "the stream cost ${listings.get()} fetches for eight frames")
    }
}

/** Bytes the stream writes every period: 36-byte frames, so one every 150ms. */
private const val ThrottledBytes = 12L
private const val ThrottlePeriodMillis = 50L
