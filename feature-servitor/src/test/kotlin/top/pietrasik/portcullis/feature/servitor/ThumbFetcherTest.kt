package top.pietrasik.portcullis.feature.servitor

import coil3.ImageLoader
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import okio.FileSystem
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The thumb fetcher against the payload shape it actually reads. */
class ThumbFetcherTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var fetcher: ThumbFetcher

    @BeforeEach
    fun setUp() {
        fetcher = ThumbFetcher(OkHttpClient.Builder().build(), server.url("/"))
    }

    private fun thumb(version: String) = ThumbRequest("s1", "outbox/a.png", version)

    private fun etagBody(etag: String, body: String) =
        MockResponse.Builder().addHeader("ETag", etag).body(body).build()

    @Test
    fun `a 200 stores the bytes and the etag, and a 304 under a newer key serves them again`() = runTest {
        server.enqueue(etagBody("\"t1\"", "jpeg-one"))

        assertArrayEquals("jpeg-one".toByteArray(), (fetcher.fetchBytes(thumb("size:10")) as ThumbFetch.Served).bytes)
        val first = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/thumbs/outbox/a.png", first.target)
        assertNull(first.headers["If-None-Match"])

        // The sha lands: a new version key, but the held validator still revalidates.
        server.enqueue(MockResponse.Builder().code(304).addHeader("ETag", "\"t2\"").build())
        assertArrayEquals("jpeg-one".toByteArray(), (fetcher.fetchBytes(thumb("sha-abc")) as ThumbFetch.Served).bytes)
        assertEquals("\"t1\"", server.takeRequest().headers["If-None-Match"])

        // The 304 took the new ETag as the validator.
        server.enqueue(etagBody("\"t3\"", "jpeg-two"))
        assertArrayEquals("jpeg-two".toByteArray(), (fetcher.fetchBytes(thumb("sha-abc")) as ThumbFetch.Served).bytes)
        assertEquals("\"t2\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun `a 406 is no rendition and a file-gone 404 evicts nothing`() = runTest {
        server.enqueue(MockResponse.Builder().code(406).body("""{"detail":"no jpeg view"}""").build())
        assertTrue(fetcher.fetchBytes(thumb("v1")) is ThumbFetch.NoRendition)
        server.takeRequest()

        server.enqueue(etagBody("\"t1\"", "jpeg"))
        fetcher.fetchBytes(thumb("v1"))
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such file"}""").build())
        assertTrue(fetcher.fetchBytes(thumb("v1")) is ThumbFetch.FileGone)
        server.takeRequest()

        // The validator survived the file-gone 404.
        server.enqueue(etagBody("\"t2\"", "jpeg-two"))
        fetcher.fetchBytes(thumb("v1"))
        assertEquals("\"t1\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun `a 404 with any other detail is a failure, not a file-gone`() = runTest {
        server.enqueue(etagBody("\"t1\"", "jpeg"))
        fetcher.fetchBytes(thumb("v1"))
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"something else"}""").build())
        assertTrue(runCatching { fetcher.fetchBytes(thumb("v1")) }.exceptionOrNull() is IOException)
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(404).body("not-json").build())
        assertTrue(runCatching { fetcher.fetchBytes(thumb("v1")) }.exceptionOrNull() is IOException)
        server.takeRequest()

        // Neither failure evicted the validator.
        server.enqueue(etagBody("\"t2\"", "jpeg-two"))
        fetcher.fetchBytes(thumb("v1"))
        assertEquals("\"t1\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun `no-rendition and gone answers become a NoThumb result, not a failure`() = runTest {
        server.enqueue(MockResponse.Builder().code(406).body("""{"detail":"no jpeg view"}""").build())
        assertTrue(fetcher.fetchResultFor(fetcher.fetchBytes(thumb("v1")), FileSystem.SYSTEM) is ImageFetchResult)
        assertTrue((fetcher.fetchResultFor(ThumbFetch.NoRendition, FileSystem.SYSTEM) as ImageFetchResult).image === NoThumb)
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such file"}""").build())
        assertTrue((fetcher.fetchResultFor(fetcher.fetchBytes(thumb("v1")), FileSystem.SYSTEM) as ImageFetchResult).image === NoThumb)
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such session"}""").build())
        assertTrue((fetcher.fetchResultFor(fetcher.fetchBytes(thumb("v1")), FileSystem.SYSTEM) as ImageFetchResult).image === NoThumb)
        server.takeRequest()
    }

    @Test
    fun `a fetch in flight at an evict does not restore the thumb`() = runBlocking {
        server.enqueue(etagBody("\"t1\"", "jpeg"))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocking = OkHttpClient.Builder().addInterceptor { chain ->
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            chain.proceed(chain.request())
        }.build()
        val inFlight = ThumbFetcher(blocking, server.url("/"))
        val job = async(Dispatchers.Default) { runCatching { inFlight.fetchBytes(thumb("v1")) } }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        inFlight.evict("s1")
        release.countDown()
        assertTrue(job.await().exceptionOrNull() is IOException)
        server.takeRequest()

        server.enqueue(etagBody("\"t2\"", "jpeg-two"))
        inFlight.fetchBytes(thumb("v1"))
        assertNull(server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun `a session-gone 404 evicts the stores`() = runTest {
        server.enqueue(etagBody("\"t1\"", "jpeg"))
        fetcher.fetchBytes(thumb("v1"))
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such session"}""").build())
        assertTrue(fetcher.fetchBytes(thumb("v1")) is ThumbFetch.SessionGone)
        server.takeRequest()

        server.enqueue(etagBody("\"t2\"", "jpeg-two"))
        fetcher.fetchBytes(thumb("v1"))
        assertNull(server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun `the keyer issues sid, path and version, and evict drops the memory entries`() = runTest {
        val key = fetcher.issueKey(thumb("sha-abc"))
        assertEquals("s1|outbox/a.png|sha-abc", key)

        val removedMemory = mutableListOf<MemoryCache.Key>()
        fetcher.evict("s1", fakeLoader(setOf(MemoryCache.Key(key), MemoryCache.Key("other")), removedMemory))

        assertEquals(listOf(MemoryCache.Key(key)), removedMemory)
    }

    @Test
    fun `evictFile drops only that file, every version of it`() = runTest {
        val other = ThumbRequest("s1", "outbox/b.png", "v1")
        server.enqueue(etagBody("\"t1\"", "jpeg-a"))
        fetcher.fetchBytes(thumb("v1"))
        server.takeRequest()
        server.enqueue(etagBody("\"t2\"", "jpeg-b"))
        fetcher.fetchBytes(other)
        server.takeRequest()

        fetcher.evictFile("s1", "outbox/a.png")

        server.enqueue(etagBody("\"t3\"", "jpeg-a-two"))
        fetcher.fetchBytes(thumb("v1"))
        assertNull(server.takeRequest().headers["If-None-Match"])
        server.enqueue(etagBody("\"t4\"", "jpeg-b-two"))
        fetcher.fetchBytes(other)
        assertEquals("\"t2\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun `the store is bounded, and the eldest thumb goes first`() = runTest {
        val big = ByteArray(1024 * 1024) { 'x'.code.toByte() }
        repeat(5) { i ->
            server.enqueue(etagBody("\"t$i\"", String(big, Charsets.ISO_8859_1)))
            fetcher.fetchBytes(ThumbRequest("s1", "outbox/$i.png", "v1"))
            server.takeRequest()
        }
        // Five 1 MiB thumbs over the 4 MiB cap: the first no longer revalidates.
        server.enqueue(etagBody("\"t9\"", "small"))
        fetcher.fetchBytes(ThumbRequest("s1", "outbox/0.png", "v1"))
        assertNull(server.takeRequest().headers["If-None-Match"])
    }

    /** An ImageLoader whose memory cache records removals; everything else answers with its zero value. */
    private fun fakeLoader(memoryKeys: Set<MemoryCache.Key>, removedMemory: MutableList<MemoryCache.Key>): ImageLoader {
        fun zero(type: Class<*>): Any? = when (type) {
            Long::class.javaPrimitiveType -> 0L
            Boolean::class.javaPrimitiveType -> false
            else -> null
        }
        val memory = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(MemoryCache::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getKeys" -> memoryKeys
                "remove" -> { removedMemory += args[0] as MemoryCache.Key; true }
                else -> zero(method.returnType)
            }
        } as MemoryCache
        return Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(ImageLoader::class.java),
        ) { _, method, _ ->
            if (method.name == "getMemoryCache") memory else zero(method.returnType)
        } as ImageLoader
    }
}
