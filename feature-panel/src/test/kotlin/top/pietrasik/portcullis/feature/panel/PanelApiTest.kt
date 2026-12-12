package top.pietrasik.portcullis.feature.panel

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.ApiClient

/** The six endpoints against the payloads the panel actually answers with. */
class PanelApiTest {

    // The extension starts whatever this holds; it never constructs one.
    @StartStop
    private val server = MockWebServer()

    private lateinit var api: PanelApi

    @BeforeEach
    fun setUp() {
        api = PanelApi(ApiClient(OkHttpClient.Builder().build()), server.url("/api/"))
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/panel/$name.json")).readBytes().decodeToString()

    private fun serve(name: String) {
        server.enqueue(MockResponse.Builder().body(fixture(name)).build())
    }

    @Test
    fun `metrics lands on the metrics endpoint and decodes`() = runTest {
        serve("metrics")

        val metrics = api.metrics().first().body

        assertEquals("/api/metrics", server.takeRequest().target)
        assertEquals(48, metrics?.cpu?.cores)
        assertEquals("omnissiah", metrics?.host?.hostname)
        // Seven cards on the box the snapshot came from: a list that decoded to one element
        // would still pass a check on its first entry.
        assertEquals(7, metrics?.gpus?.size)
        assertEquals("k10temp", metrics?.sensors?.single()?.chip)
    }

    @Test
    fun `containers lands on the containers endpoint and decodes`() = runTest {
        serve("containers")

        val containers = api.containers().first().body

        assertEquals("/api/containers", server.takeRequest().target)
        assertTrue(containers!!.containers.isNotEmpty())
    }

    @Test
    fun `procs lands on the procs endpoint and decodes`() = runTest {
        serve("procs")

        val procs = api.procs().first().body

        assertEquals("/api/procs", server.takeRequest().target)
        assertTrue(procs!!.procs.isNotEmpty())
    }

    // A path with a slash in it must not be resolved against the base's last segment.
    @Test
    fun `the nested update routes keep their shape`() = runTest {
        serve("update")
        serve("update-preview")

        assertEquals("/api/update", api.update().first().body?.let { server.takeRequest().target })
        assertEquals("/api/update/preview", api.updatePreview().first().body?.let { server.takeRequest().target })
    }

    @Test
    fun `a base without a trailing slash keeps its last segment`() = runTest {
        serve("metrics")
        val noSlash = PanelApi(ApiClient(OkHttpClient.Builder().build()), server.url("/api"))

        noSlash.metrics().first()

        assertEquals("/api/metrics", server.takeRequest().target)
    }

    @Test
    fun `llm settings lands on its endpoint and decodes`() = runTest {
        serve("llm-settings")

        val settings = api.llmSettings().first().body

        assertEquals("/api/settings/llm", server.takeRequest().target)
        assertTrue(settings!!.fleet.isNotEmpty())
    }

    // Without the hint an expired session is a 302 into the portal, which OkHttp follows into a 200
    // full of HTML. :core-network adds it; this is the proof it survives the trip through PanelApi.
    @Test
    fun `every poll declares itself an xhr`() = runTest {
        serve("metrics")

        api.metrics().first()

        assertEquals("XMLHttpRequest", server.takeRequest().headers["X-Requested-With"])
    }

    @Test
    fun `a refusal from the edge is a failure, not a crash`() = runTest {
        server.enqueue(MockResponse.Builder().code(401).body("""{"detail":"not authenticated"}""").build())

        val failure = api.metrics().first().failure

        assertEquals(PollFailure.Refused(401, "not authenticated"), failure)
    }
}
