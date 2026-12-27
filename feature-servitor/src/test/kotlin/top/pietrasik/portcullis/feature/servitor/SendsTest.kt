package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.feature.servitor.models.Disposition
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The write behind the send button. Nothing here runs on a scope the caller owns: that is the
 * point, because the screen that started a send is free to be gone by the time it lands.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SendsTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var api: ServitorApi

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        api = ServitorApi(
            ApiClient(OkHttpClient.Builder().build()),
            server.url("/"),
            ThumbFetcher(OkHttpClient.Builder().build(), server.url("/")),
        )
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun started() = MockResponse.Builder().body("""{"disposition":"started"}""").build()

    /** Holds every request open until released, so a send can be observed mid-flight. */
    private fun holdOpen() = CountDownLatch(1).also { release ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                release.await(10, TimeUnit.SECONDS)
                return started()
            }
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for a send" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `a send posts the text and reports the disposition`() {
        server.enqueue(started())
        val answers = mutableListOf<Poll<Disposition>>()
        val sends = Sends()

        sends.forSid("s1").send(api, "s1", queue = false, running = false, text = "tidy it") { answers += it }

        waitUntil { answers.isNotEmpty() }
        assertEquals("started", requireNotNull(answers.single().body).disposition)
        assertFalse(sends.forSid("s1").sending.value)
        val request = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/prompt", request.target)
        assertEquals("""{"text":"tidy it"}""", requireNotNull(request.body).utf8())
    }

    @Test
    fun `a queued write takes the follow-up route and a steer its own`() {
        server.enqueue(started())
        server.enqueue(started())
        val sends = Sends()
        val send = sends.forSid("s1")

        send.send(api, "s1", queue = true, running = true, text = "later") {}
        waitUntil { !send.sending.value }
        send.send(api, "s1", queue = false, running = true, text = "now") {}
        waitUntil { server.requestCount == 2 }

        assertEquals("/api/v1/sessions/s1/follow-up", server.takeRequest().target)
        assertEquals("/api/v1/sessions/s1/steer", server.takeRequest().target)
    }

    // A session reopened while its send is still running must not post the words a second time.
    @Test
    fun `a send in flight blocks the next one`() {
        val release = holdOpen()
        val sends = Sends()
        val send = sends.forSid("s1")

        assertTrue(send.send(api, "s1", queue = false, running = false, text = "tidy it") {})
        waitUntil { server.requestCount == 1 }
        assertTrue(send.sending.value)

        assertFalse(send.send(api, "s1", queue = false, running = false, text = "tidy it") {})
        assertEquals(1, server.requestCount)

        release.countDown()
        waitUntil { !send.sending.value }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a forgotten send is refused without posting`() {
        val sends = Sends()
        val send = sends.forSid("s1")

        sends.forget("s1")

        assertFalse(send.send(api, "s1", queue = false, running = false, text = "tidy it") {})
        assertEquals(0, server.requestCount)
    }

    // The same send follows the session back, so a visit does not restart or duplicate it.
    @Test
    fun `a session keeps its send across a visit`() {
        val sends = Sends()

        val first = sends.forSid("s1")
        assertSame(first, sends.forSid("s1"))

        sends.forget("s1")
        assertTrue(sends.forSid("s1") !== first)
    }

    // The bytes still reach the server; only the report is dropped, because its screen is gone.
    @Test
    fun `a forgotten session's send lands and reports to nobody`() {
        val release = holdOpen()
        val answers = mutableListOf<Poll<Disposition>>()
        val sends = Sends()
        val send = sends.forSid("s1")

        send.send(api, "s1", queue = false, running = false, text = "tidy it") { answers += it }
        waitUntil { server.requestCount == 1 }
        sends.forget("s1")

        release.countDown()
        waitUntil { !send.sending.value }
        assertEquals(1, server.requestCount)
        assertTrue(answers.isEmpty())
    }
}
