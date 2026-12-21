package top.pietrasik.portcullis.feature.servitor

import android.graphics.Canvas
import coil3.Image
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.FileSystem
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.servitor.models.OutboxFile
import top.pietrasik.portcullis.feature.servitor.models.UploadRow
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** One thumb, addressed as the download is: `outbox/<path>` or `uploads/<name>`. */
data class ThumbRequest(val sid: String, val addressed: String, val version: String)

/** The version a cache key names: the sha once it lands, else the row's size and mtime. */
internal val OutboxFile.thumbVersion: String get() = sha256 ?: "$propertySize:${mtime.toPlainString()}"

internal val UploadRow.thumbVersion: String get() = sha256

internal fun OutboxFile.thumbRequest(sid: String) = ThumbRequest(sid, addressed, thumbVersion)

internal fun UploadRow.thumbRequest(sid: String) = ThumbRequest(sid, addressed, thumbVersion)

/** What a thumb fetch came back as. */
internal sealed interface ThumbFetch {
    data class Served(val bytes: ByteArray) : ThumbFetch
    data object NoRendition : ThumbFetch
    data object FileGone : ThumbFetch
    data object SessionGone : ThumbFetch
}

/** The fetch answered, but there is no thumb to show: no rendition, file or session gone. */
internal object NoThumb : Image {
    override val size: Long get() = 0L
    override val width: Int get() = 0
    override val height: Int get() = 0
    override val shareable: Boolean get() = true
    override fun draw(canvas: Canvas) = Unit
}

/** Thumbs via the shared client, revalidated by the last ETag. Memory only: no disk cache. */
class ThumbFetcher(private val http: OkHttpClient, private val base: HttpUrl) : Fetcher.Factory<ThumbRequest> {

    private data class Stored(val bytes: ByteArray, val etag: String?)

    private val lock = Any()

    // LRU by access, bounded by bytes: a thumb is revalidated before it is shown again.
    private val store = object : LinkedHashMap<String, Stored>(64, 0.75f, true) {}

    // Bumped on evict, so a fetch in flight at the evict discards its answer instead of
    // restoring what was just dropped. One per session, one per addressed file.
    private val sidGenerations = ConcurrentHashMap<String, AtomicLong>()
    private val fileGenerations = ConcurrentHashMap<String, AtomicLong>()

    @Volatile
    private var loader: ImageLoader? = null

    val keyer: Keyer<ThumbRequest> = Keyer { data, _ -> issueKey(data) }

    override fun create(data: ThumbRequest, options: Options, imageLoader: ImageLoader): Fetcher {
        loader = imageLoader
        return Fetch(data, options)
    }

    internal fun issueKey(data: ThumbRequest): String = "${data.sid}|${data.addressed}|${data.version}"

    /** Fetches one thumb, revalidating with the held validator. */
    internal suspend fun fetchBytes(data: ThumbRequest): ThumbFetch {
        val key = "${data.sid}|${data.addressed}"
        val sidGen = generation(sidGenerations, data.sid)
        val fileGen = generation(fileGenerations, key)
        val request = Request.Builder().url(thumbUrl(data))
            .apply { peek(key)?.etag?.let { header(IfNoneMatch, it) } }
            .build()
        val raw = await(http.newCall(request))
        currentCoroutineContext().ensureActive()
        return when (raw.code) {
            OK -> {
                if (!putIfCurrent(key, data.sid, raw.bytes, raw.etag, sidGen, fileGen)) throw IOException("evicted: $key")
                ThumbFetch.Served(raw.bytes)
            }

            NotModified -> ThumbFetch.Served(serve304(key, data.sid, sidGen, fileGen, raw.etag))
            NotAcceptable -> ThumbFetch.NoRendition
            NotFound -> when (detail(raw.bytes)) {
                NoSuchSession -> {
                    evict(data.sid)
                    ThumbFetch.SessionGone
                }
                NoSuchFile -> ThumbFetch.FileGone
                else -> throw IOException("HTTP $NotFound from ${raw.requestUrl}")
            }
            else -> throw IOException("HTTP ${raw.code} from ${raw.requestUrl}")
        }
    }

    /** Drops a session's stored thumbs and Coil memory entries. */
    fun evict(sid: String, loader: ImageLoader? = this.loader) {
        bump(sidGenerations, sid)
        synchronized(lock) {
            val keys = store.keys.filter { it.startsWith("$sid|") }
            keys.forEach { store.remove(it) }
        }
        removeMemory("$sid|", loader)
    }

    /** Drops one file's stored thumb and Coil memory entries, every version of it. */
    fun evictFile(sid: String, addressed: String, loader: ImageLoader? = this.loader) {
        val key = "$sid|$addressed"
        bump(fileGenerations, key)
        synchronized(lock) { store.remove(key) }
        removeMemory("$key|", loader)
    }

    private fun removeMemory(prefix: String, loader: ImageLoader?) {
        val cache = loader?.memoryCache ?: return
        cache.keys.filter { it.key.startsWith(prefix) }.forEach { cache.remove(it) }
    }

    private fun peek(key: String): Stored? = synchronized(lock) { store[key] }

    /** Stores only if no evict has bumped a generation since the fetch started. */
    private fun putIfCurrent(key: String, sid: String, bytes: ByteArray, etag: String?, sidGen: Long, fileGen: Long): Boolean = synchronized(lock) {
        if (generation(sidGenerations, sid) != sidGen || generation(fileGenerations, key) != fileGen) return@synchronized false
        store[key] = Stored(bytes, etag)
        while (store.size > 1 && store.values.sumOf { it.bytes.size } > MaxStoreBytes) {
            store.remove(store.entries.iterator().next().key)
        }
        true
    }

    /** The stored bytes for a 304, taking the 304's ETag as the validator. */
    private fun serve304(key: String, sid: String, sidGen: Long, fileGen: Long, etag: String?): ByteArray = synchronized(lock) {
        if (generation(sidGenerations, sid) != sidGen || generation(fileGenerations, key) != fileGen) throw IOException("evicted: $key")
        val stored = store[key] ?: throw IOException("304 for $key with no stored bytes")
        if (etag != null) store[key] = Stored(stored.bytes, etag)
        stored.bytes
    }

    private fun generation(map: ConcurrentHashMap<String, AtomicLong>, key: String): Long =
        map.computeIfAbsent(key) { AtomicLong() }.get()

    private fun bump(map: ConcurrentHashMap<String, AtomicLong>, key: String) {
        map.computeIfAbsent(key) { AtomicLong() }.incrementAndGet()
    }

    private suspend fun await(call: Call): RawThumb = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val raw = runCatching {
                    response.use { RawThumb(it.code, it.header(ETag), it.body.bytes(), it.request.url.toString()) }
                }
                raw.fold(
                    { if (continuation.isActive) continuation.resume(it) },
                    { if (continuation.isActive) continuation.resumeWithException(it as? IOException ?: IOException(it.message, it)) },
                )
            }
        })
    }

    private data class RawThumb(val code: Int, val etag: String?, val bytes: ByteArray, val requestUrl: String)

    /** No rendition and gone answers are a successful [NoThumb], not a failure. */
    internal fun fetchResultFor(result: ThumbFetch, fileSystem: FileSystem): FetchResult = when (result) {
        is ThumbFetch.Served -> SourceFetchResult(ImageSource(Buffer().write(result.bytes), fileSystem), Jpeg, DataSource.NETWORK)
        ThumbFetch.NoRendition, ThumbFetch.FileGone, ThumbFetch.SessionGone -> ImageFetchResult(NoThumb, false, DataSource.NETWORK)
    }

    private inner class Fetch(private val data: ThumbRequest, private val options: Options) : Fetcher {
        override suspend fun fetch(): FetchResult = fetchResultFor(fetchBytes(data), options.fileSystem)
    }

    private fun thumbUrl(data: ThumbRequest): HttpUrl =
        requireNotNull(base.resolve(Sessions)) { "servitor base must be absolute: $base" }
            .newBuilder().addPathSegment(data.sid).addPathSegment(Thumbs).addPathSegments(data.addressed).build()

    private fun detail(bytes: ByteArray): String? = runCatching {
        (apiJson.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? kotlinx.serialization.json.JsonObject)
            ?.get("detail")?.let { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }
    }.getOrNull()

    private companion object {
        const val Sessions = "api/v1/sessions"
        const val Thumbs = "thumbs"
        const val IfNoneMatch = "If-None-Match"
        const val ETag = "ETag"
        const val Jpeg = "image/jpeg"
        const val NoSuchSession = "no such session"
        const val NoSuchFile = "no such file"
        const val OK = 200
        const val NotModified = 304
        const val NotFound = 404
        const val NotAcceptable = 406
        const val MaxStoreBytes = 4 * 1024 * 1024
    }
}
