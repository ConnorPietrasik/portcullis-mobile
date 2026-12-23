package top.pietrasik.portcullis.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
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
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@Serializable
private data class GenCard(val id: String, val title: String)

class ApiClientTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var api: ApiClient

    @BeforeEach
    fun setUp() {
        api = ApiClient(OkHttpClient.Builder().build())
    }

    private fun respond(code: Int, body: String, etag: String? = null) =
        MockResponse.Builder()
            .code(code)
            .apply { etag?.let { addHeader("ETag", it) } }
            .body(body)
            .build()

    private fun get(path: String = "/api/gen", ifNoneMatch: String? = null) =
        Request.Builder().url(server.url(path)).apply {
            ifNoneMatch?.let { header("If-None-Match", it) }
        }.build()

    @Test
    fun `a 200 decodes and hands back the etag`() = runTest {
        server.enqueue(respond(200, """{"id":"g1","title":"a card"}""", etag = "\"a1\""))

        val response = api.send(get(), GenCard.serializer())

        assertEquals(ApiResponse.Success(GenCard("g1", "a card"), "\"a1\""), response)
    }

    // The gen endpoints answer 304 on every idle tick.
    @Test
    fun `a 304 is not modified`() = runTest {
        server.enqueue(respond(304, ""))

        val response = api.send(get(ifNoneMatch = "\"a1\""), GenCard.serializer())

        assertSame(ApiResponse.NotModified, response)
        assertEquals("\"a1\"", server.takeRequest().headers["If-None-Match"])
    }

    // No spec route answers one today; the first server that does must land as a
    // value a screen can branch on, not as an empty-body IOException.
    @Test
    fun `a 204 is no content`() = runTest {
        server.enqueue(MockResponse.Builder().code(204).build())

        val response = api.send(get(), GenCard.serializer())

        assertSame(ApiResponse.NoContent, response)
    }

    @Test
    fun `a refusal carries the status and the detail`() = runTest {
        server.enqueue(respond(403, """{"detail":"you are not allowed"}"""))

        val response = api.send(get(), GenCard.serializer()) as ApiResponse.Refused

        assertEquals(403, response.status)
        assertEquals(JsonPrimitive("you are not allowed"), response.detail)
    }

    // FastAPI's 422 detail is a list, not a string — the extension must not flatten it away.
    @Test
    fun `a structured detail survives`() = runTest {
        server.enqueue(respond(422, """{"detail":[{"loc":["body","x"],"msg":"field required"}]}"""))

        val response = api.send(get(), GenCard.serializer()) as ApiResponse.Refused

        assertEquals(422, response.status)
        assertInstanceOf(JsonArray::class.java, response.detail)
    }

    // Traefik answers its own 403 with a page, and that must not become a crash.
    @Test
    fun `a refusal that is not json still refuses`() = runTest {
        server.enqueue(respond(403, "<html>Access denied</html>"))

        val response = api.send(get(), GenCard.serializer()) as ApiResponse.Refused

        assertEquals(403, response.status)
        assertNull(response.body)
    }

    @Test
    fun `a dead server throws rather than refusing`() = runTest {
        val dead = Request.Builder().url("http://127.0.0.1:1/").build()

        val thrown = runCatching { api.send(dead, GenCard.serializer()) }.exceptionOrNull()

        assertInstanceOf(IOException::class.java, thrown)
    }

    // An empty body on a success that promised content is a broken response and must say so,
    // rather than surfacing as a decoding failure that reads like a model mismatch. A 204 is
    // the exception: it promises no content and is handled above.
    @Test
    fun `an empty success body throws an ioexception`() = runTest {
        server.enqueue(respond(200, ""))

        val thrown = runCatching { api.send(get(), GenCard.serializer()) }.exceptionOrNull()

        assertInstanceOf(IOException::class.java, thrown)
    }

    // A connection that dies mid-body is a read failure inside the callback; it must reach the
    // caller, not leave the coroutine suspended forever.
    @Test
    fun `a connection dying mid-body throws rather than hanging`() = runTest {
        val edge = ServerSocket(0)
        val acceptor = Executors.newSingleThreadExecutor()
        acceptor.execute {
            edge.accept().use { socket ->
                val body = """{"id":"g1","title":"a card"}"""
                socket.getOutputStream().write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                        "Content-Length: 200\r\n\r\n$body").toByteArray(),
                )
                socket.getOutputStream().flush()
            }
        }
        try {
            val request = Request.Builder().url("http://127.0.0.1:${edge.localPort}/api/gen").build()

            val thrown = runCatching { api.send(request, GenCard.serializer()) }.exceptionOrNull()

            assertInstanceOf(IOException::class.java, thrown)
        } finally {
            edge.close()
            acceptor.shutdownNow()
        }
    }

    // The callback bridge exists so leaving a screen stops the download; prove the cancellation
    // reaches the wire. The waits are real-time latches on IO threads, which runTest's virtual
    // clock does not model, so each is bounded and asserted rather than scheduled.
    @Test
    fun `cancelling the caller cancels the in-flight call`() = runTest {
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
        val apiOnClient = ApiClient(client)

        val job = launch(Dispatchers.Default) { apiOnClient.send(get(), GenCard.serializer()) }
        try {
            assertTrue(
                withContext(Dispatchers.IO) { arrived.await(5, TimeUnit.SECONDS) },
                "the request never reached the server",
            )
            job.cancelAndJoin()
            assertTrue(
                withContext(Dispatchers.IO) { canceled.await(5, TimeUnit.SECONDS) },
                "cancelling the caller did not cancel the call",
            )
        } finally {
            release.countDown()
        }
    }

    // Cancelling the call kills the socket, which dies as a SocketException rather than a
    // CancellationException: the caller must still see a cancellation, not a failed read.
    @Test
    fun `cancelling a copyTo throws a CancellationException`() = runTest {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                arrived.countDown()
                release.await()
                return MockResponse()
            }
        }
        val thrown = AtomicReference<Throwable?>(null)
        val job = launch(Dispatchers.Default) {
            try {
                api.copyTo(get(), ByteArrayOutputStream())
            } catch (cause: Throwable) {
                thrown.set(cause)
            }
        }
        try {
            assertTrue(
                withContext(Dispatchers.IO) { arrived.await(5, TimeUnit.SECONDS) },
                "the request never reached the server",
            )
            job.cancelAndJoin()
        } finally {
            release.countDown()
        }
        assertInstanceOf(CancellationException::class.java, thrown.get())
    }
}
