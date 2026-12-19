package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.servitor.models.SessionRow

/** The servitor's endpoints against the payload shape it actually answers with. */
class ServitorApiTest {

    // The extension starts whatever this holds; it never constructs one.
    @StartStop
    private val server = MockWebServer()

    private lateinit var api: ServitorApi

    @BeforeEach
    fun setUp() {
        api = ServitorApi(ApiClient(OkHttpClient.Builder().build()), server.url("/"))
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/servitor/$name.json")).readBytes().decodeToString()

    @Test
    fun `the path states the version, because the host carries no api prefix`() = runTest {
        server.enqueue(MockResponse.Builder().body(fixture("sessions")).build())

        api.sessions()

        assertEquals("/api/v1/sessions", server.takeRequest().target)
    }

    @Test
    fun `sessions decode, and a row that has not come up keeps its nulls`() = runTest {
        server.enqueue(MockResponse.Builder().body(fixture("sessions")).build())

        val sessions = requireNotNull(api.sessions().body).sessions
        assertEquals(listOf("5f4e7017-2b93-4c1e-8f31-0a6d5c47b219", "c1a90d34-77e5-4b8a-9c02-5e8f1a2b6d47"), sessions.map { it.id })
        val live = sessions[0]
        assertEquals("tidy the migrate script", live.displayName)
        assertEquals("slot1", live.slot)
        assertTrue(live.named)
        assertEquals(SessionRow.State.live, live.state)
        assertEquals(1, live.dialogsPending)
        // last_activity is an untyped number, so it arrives as a contextual BigDecimal.
        assertEquals("1797051234.5", live.lastActivity.toPlainString())
        assertEquals("claude-sonnet-4-6", live.model?.modelId)
        assertEquals("v7", live.configVersion)
        // A create inserts the row before the version and the session file are stamped on it.
        val allocated = sessions[1]
        assertEquals(SessionRow.State.allocated, allocated.state)
        assertNull(allocated.sessionFile)
        assertNull(allocated.configVersion)
        assertNull(allocated.model)
        // Unnamed, the server puts the id's first eight characters in display_name.
        assertEquals("c1a90d34", allocated.displayName)
        assertFalse(allocated.named)
    }

    @Test
    fun `a refusal is a value, not a throw`() = runTest {
        server.enqueue(MockResponse.Builder().code(403).body("""{"detail":"admins only"}""").build())

        val answer = api.sessions()

        assertEquals(PollFailure.Refused(403, "admins only"), answer.failure)
    }

    // The listing revalidates, so an unchanged one costs headers rather than rows.
    @Test
    fun `the listing revalidates, and a 304 leaves the list standing`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("ETag", "\"rows-7\"").body(fixture("sessions")).build(),
        )
        server.enqueue(MockResponse.Builder().code(304).build())

        val first = api.sessions()
        val second = api.sessions()

        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals("\"rows-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(second.failure)
        assertEquals(first.body, second.body)
    }

    @Test
    fun `the stream is opened at the head`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body("id: 41\nevent: started\ndata: {}\n\n").build(),
        )

        api.events(NEVER_SILENT_MILLIS).take(1).toList()

        val request = server.takeRequest()
        assertEquals("/api/v1/events?head=1", request.target)
        assertEquals("text/event-stream", request.headers["Accept"])
    }

    @Test
    fun `a connect that carries no frame re-attaches without the head`() = runTest {
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body("id: 41\nevent: started\ndata: {}\n\n").build(),
        )

        api.events(NEVER_SILENT_MILLIS).take(2).toList()

        assertEquals("/api/v1/events?head=1", server.takeRequest().target)
        assertEquals("/api/v1/events", server.takeRequest().target)
    }

    private companion object {
        /** Not the feed's silence budget: nothing here waits on one, so the read timeout never fires. */
        const val NEVER_SILENT_MILLIS = 3_600_000L
    }
}
