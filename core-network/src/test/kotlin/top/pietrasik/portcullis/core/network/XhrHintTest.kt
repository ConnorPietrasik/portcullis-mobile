package top.pietrasik.portcullis.core.network

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class XhrHintTest {

    // The extension starts whatever this holds; it never constructs one.
    @StartStop
    private val server = MockWebServer()

    private lateinit var client: OkHttpClient

    @BeforeEach
    fun setUp() {
        client = OkHttpClient.Builder().addInterceptor(XhrHint).build()
    }

    private fun get(path: String = "/api/gen") = Request.Builder().url(server.url(path)).build()

    // Without the hint an expired Authelia session is a 302 into the portal, which OkHttp follows
    // into a 200 of HTML; with it the edge answers 401 and the screen can act.
    @Test
    fun `every request carries the xhr hint that keeps the edge on 401`() {
        server.enqueue(MockResponse.Builder().code(200).body("{}").build())

        client.newCall(get()).execute().use { }

        assertEquals("XMLHttpRequest", server.takeRequest().headers["X-Requested-With"])
    }

    @Test
    fun `a caller-set xhr header is left alone`() {
        server.enqueue(MockResponse.Builder().code(200).body("{}").build())
        val request = get().newBuilder().header("X-Requested-With", "custom").build()

        client.newCall(request).execute().use { }

        assertEquals("custom", server.takeRequest().headers["X-Requested-With"])
    }
}
