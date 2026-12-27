package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.PollFailure
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The queue behind the upload rows, against the real staged endpoints. */
@OptIn(ExperimentalCoroutinesApi::class)
class UploadManagerTest {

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

    private class CountingSource(private val data: ByteArray) : UploadSource {
        override val size: Long get() = data.size.toLong()
        var releases = 0
        override fun release() { releases++ }
        override suspend fun openAt(offset: Long): InputStream =
            ByteArrayInputStream(data, offset.toInt(), data.size - offset.toInt())
    }

    private fun openResponse() =
        MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build()

    private fun chunkResponse(offset: Int) =
        MockResponse.Builder().body("""{"offset":$offset}""").build()

    private fun deliveredResponse(name: String) =
        MockResponse.Builder().code(201)
            .body("""{"name":"$name","sha256":"x","size":1,"mime":"application/octet-stream"}""")
            .build()

    private fun enqueueSuccess(name: String) {
        server.enqueue(openResponse())
        server.enqueue(chunkResponse(1))
        server.enqueue(deliveredResponse(name))
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for upload state" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `an enqueued upload lands, drops its row and releases its source`() = runBlocking {
        val source = CountingSource(byteArrayOf(1))
        val landed = mutableListOf<String?>()
        enqueueSuccess("a.bin")
        val manager = UploadManager()
        manager.enqueue(api, "s1", listOf(ReadyUpload("a.bin", source, 1L)), onDone = { landed += it })

        waitUntil { landed.isNotEmpty() }
        assertEquals(listOf("a.bin"), landed)
        assertTrue(manager.items.value.isEmpty())
        assertEquals(1, source.releases)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `a complete whose body is lost lands without a landed name`() = runBlocking {
        server.enqueue(openResponse())
        server.enqueue(chunkResponse(1))
        // The first complete delivered under a disambiguated name, but its body never arrived.
        server.enqueue(
            MockResponse.Builder().code(201)
                .body("""{"name":"a.1.bin","sha256":"x","size":1,"mime":"application/octet-stream"}""")
                .onResponseBody(SocketEffect.CloseSocket()).build(),
        )
        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such staged upload"}""").build())
        val landed = mutableListOf<String?>()
        val manager = UploadManager()
        manager.enqueue(api, "s1", listOf(ReadyUpload("a.bin", CountingSource(byteArrayOf(1)), 1L)), onDone = { landed += it })

        waitUntil { landed.isNotEmpty() }
        // Delivered, but the name is unknown: never guess the requested one.
        assertEquals(listOf<String?>(null), landed)
        assertTrue(manager.items.value.isEmpty())
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `a session-gone open reports its failure`() = runBlocking {
        val failures = mutableListOf<PollFailure>()
        server.enqueue(MockResponse.Builder().code(401).body("""{"detail":"expired"}""").build())
        val manager = UploadManager()
        manager.enqueue(
            api, "s1", listOf(ReadyUpload("a.bin", CountingSource(byteArrayOf(1)), 1L)),
            onFailure = { failures += it },
        )

        waitUntil { failures.isNotEmpty() }
        assertEquals(listOf<PollFailure>(PollFailure.Refused(401, "expired")), failures)
        assertEquals(UploadState.Failed(PollFailure.Refused(401, "expired")), manager.items.value.single().state)
    }

    @Test
    fun `a released session's open reports its failure`() = runBlocking {
        val failures = mutableListOf<PollFailure>()
        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such session"}""").build())
        val manager = UploadManager()
        manager.enqueue(
            api, "s1", listOf(ReadyUpload("a.bin", CountingSource(byteArrayOf(1)), 1L)),
            onFailure = { failures += it },
        )

        waitUntil { failures.isNotEmpty() }
        assertEquals(listOf<PollFailure>(PollFailure.Refused(404, "no such session")), failures)
    }

    @Test
    fun `queued uploads run one at a time`() = runBlocking {
        enqueueSuccess("a.bin")
        enqueueSuccess("b.bin")
        val landed = mutableListOf<String?>()
        val manager = UploadManager()
        manager.enqueue(
            api, "s1",
            listOf(
                ReadyUpload("a.bin", CountingSource(byteArrayOf(1)), 1L),
                ReadyUpload("b.bin", CountingSource(byteArrayOf(2)), 1L),
            ),
            onDone = { landed += it },
        )

        waitUntil { landed.size == 2 }
        assertEquals(listOf("a.bin", "b.bin"), landed)
        assertEquals(6, server.requestCount)
        val targets = (1..6).map { server.takeRequest().target }
        assertEquals(
            listOf(
                "/api/v1/sessions/s1/staged?name=a.bin",
                "/api/v1/sessions/s1/staged/abc/chunk?offset=0",
                "/api/v1/sessions/s1/staged/abc/complete",
                "/api/v1/sessions/s1/staged?name=b.bin",
                "/api/v1/sessions/s1/staged/abc/chunk?offset=0",
                "/api/v1/sessions/s1/staged/abc/complete",
            ),
            targets,
        )
    }

    @Test
    fun `cancelling a queued upload keeps it from opening`() = runBlocking {
        val manager = UploadManager()
        val second = CountingSource(byteArrayOf(2))
        val landed = mutableListOf<String?>()
        manager.enqueue(
            api, "s1",
            listOf(
                ReadyUpload("a.bin", CountingSource(byteArrayOf(1)), 1L),
                ReadyUpload("b.bin", second, 1L),
            ),
            onDone = { landed += it },
        )
        // The first upload is in flight on the held open request; the second is still queued.
        manager.cancel(manager.items.value[1].id)
        assertEquals(UploadState.Cancelled, manager.items.value[1].state)

        enqueueSuccess("a.bin")
        waitUntil { landed.isNotEmpty() }
        assertEquals(3, server.requestCount)
        // The cancelled row is still retryable, so its source is not released yet.
        assertEquals(0, second.releases)
    }

    @Test
    fun `retry replaces a failed row and consumes its entry`() = runBlocking {
        val source = CountingSource(byteArrayOf(1))
        val landed = mutableListOf<String?>()
        server.enqueue(MockResponse.Builder().code(400).body("""{"detail":"unsafe name"}""").build())
        val manager = UploadManager()
        manager.enqueue(api, "s1", listOf(ReadyUpload("a.bin", source, 1L)), onDone = { landed += it })

        waitUntil { manager.items.value.single().state is UploadState.Failed }
        val failedId = manager.items.value.single().id
        manager.retry(api, "s1", failedId)

        // One row, not two: the retry replaces the failed one.
        assertEquals(1, manager.items.value.size)
        assertFalse(manager.items.value.single().id == failedId)

        enqueueSuccess("a.bin")
        waitUntil { landed.isNotEmpty() }
        assertEquals(1, source.releases)

        // The consumed entry cannot be retried again: the call returns before launching anything.
        manager.retry(api, "s1", failedId)
        assertTrue(manager.items.value.isEmpty())
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `cancelling a running upload drops its staged part`() = runBlocking {
        // Hold the chunk's dispatch so it is genuinely in flight when the cancel lands;
        // the DELETE is answered by the dispatcher, not queued after the fact.
        val chunkEntered = CountDownLatch(1)
        val chunkHeld = CountDownLatch(1)
        val deleteDispatched = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
                "POST" -> openResponse()
                "PUT" -> {
                    chunkEntered.countDown()
                    chunkHeld.await()
                    chunkResponse(1)
                }
                "DELETE" -> {
                    deleteDispatched.countDown()
                    MockResponse.Builder().body("""{"cancelled":"abc"}""").build()
                }
                else -> throw AssertionError("unexpected ${request.method} ${request.target}")
            }
        }
        try {
            val manager = UploadManager()
            manager.enqueue(api, "s1", listOf(ReadyUpload("a.bin", CountingSource(byteArrayOf(1)), 1L)))
            check(chunkEntered.await(10, TimeUnit.SECONDS)) { "chunk never went in flight" }

            manager.cancel(manager.items.value.single().id)
            assertEquals(UploadState.Cancelled, manager.items.value.single().state)
            check(deleteDispatched.await(10, TimeUnit.SECONDS)) { "cancel never dropped the staged part" }
            val requests = (1..3).map { server.takeRequest() }
            assertEquals("POST", requests[0].method)
            assertEquals("PUT", requests[1].method)
            assertEquals("DELETE", requests[2].method)
            assertEquals("/api/v1/sessions/s1/staged/abc", requests[2].target)
        } finally {
            chunkHeld.countDown()
            server.dispatcher = QueueDispatcher()
        }
    }

    @Test
    fun `forget releases a failed upload's source`() = runBlocking {
        val uploads = Uploads()
        val source = CountingSource(byteArrayOf(1))
        server.enqueue(MockResponse.Builder().code(400).body("""{"detail":"unsafe name"}""").build())
        val manager = uploads.forSid("s1")
        manager.enqueue(api, "s1", listOf(ReadyUpload("a.bin", source, 1L)))
        waitUntil { manager.items.value.single().state is UploadState.Failed }

        uploads.forget("s1")
        assertEquals(1, source.releases)
    }

    @Test
    fun `forget releases a running upload that fails after forgetting`() = runBlocking {
        val uploads = Uploads()
        val source = CountingSource(byteArrayOf(1))
        val manager = uploads.forSid("s1")
        manager.enqueue(api, "s1", listOf(ReadyUpload("a.bin", source, 1L)))
        uploads.forget("s1")

        server.enqueue(MockResponse.Builder().code(400).body("""{"detail":"unsafe name"}""").build())
        waitUntil { manager.items.value.single().state is UploadState.Failed }
        assertEquals(1, source.releases)
    }

    @Test
    fun `forget cancels queued uploads but lets the running one land`() = runBlocking {
        val uploads = Uploads()
        val second = CountingSource(byteArrayOf(2))
        val landed = mutableListOf<String?>()
        val manager = uploads.forSid("s1")
        manager.enqueue(
            api, "s1",
            listOf(
                ReadyUpload("a.bin", CountingSource(byteArrayOf(1)), 1L),
                ReadyUpload("b.bin", second, 1L),
            ),
            onDone = { landed += it },
        )
        uploads.forget("s1")

        assertEquals(UploadState.Cancelled, manager.items.value[1].state)
        assertEquals(1, second.releases)

        enqueueSuccess("a.bin")
        // The running upload still reaches the server, but reports to nobody: the screen that
        // started it is gone, and a callback into it would land on state nothing reads.
        waitUntil { server.requestCount == 3 }
        assertEquals(3, server.requestCount)
        assertTrue(landed.isEmpty())
        assertTrue(uploads.forSid("s1").items.value.isEmpty())
    }
}
