package top.pietrasik.portcullis.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSource
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * What a call came back as.
 *
 * A refusal is a value because a screen branches on it: a 401 means sign in again, a 403 means
 * the edge said no. A server that never answered is not a case here — it throws.
 */
sealed interface ApiResponse<out T> {
    /** [etag] is what the next poll should send as `If-None-Match`. */
    data class Success<T>(val body: T, val etag: String?) : ApiResponse<T>

    /** The body did not change, so the etag already held is still the current one. */
    data object NotModified : ApiResponse<Nothing>

    /** The server took the request and answered with no content (204/205):
     * there is no body to decode, and that is a success, not a broken one. */
    data object NoContent : ApiResponse<Nothing>

    /** [body] is null when the refusal was not JSON — Traefik's own 403 is an HTML page. */
    data class Refused(val status: Int, val body: JsonElement?) : ApiResponse<Nothing>
}

val ApiResponse.Refused.detail: JsonElement?
    get() = (body as? JsonObject)?.get("detail")

/** Refusal reason: `detail` from a typed refusal, else `error`. `detail` wins whatever it holds. */
val ApiResponse.Refused.reason: JsonElement?
    get() = detail ?: (body as? JsonObject)?.get("error")

/**
 * Sends one request through [client] — which is where the DNS override and the session cookie jar
 * live — and maps the outcome.
 *
 * Nothing is retried, POST included: the action and GPU endpoints are not idempotent.
 */
class ApiClient(private val client: OkHttpClient) {

    /**
     * The same client with a longer read timeout, for the calls that outlast a poll's.
     *
     * `newBuilder` shares the connection pool, the dispatcher, the cookie jar and the DNS override,
     * so the app still has one client. Raising the shared client's own timeout instead would leave a
     * hung poll hanging for as long.
     */
    fun withReadTimeout(readTimeout: Duration): ApiClient =
        ApiClient(client.newBuilder().readTimeout(readTimeout).build())

    /** The same client with both timeouts raised, for a call that streams bytes both ways. */
    fun withTimeouts(readTimeout: Duration, writeTimeout: Duration): ApiClient =
        ApiClient(client.newBuilder().readTimeout(readTimeout).writeTimeout(writeTimeout).build())

    /**
     * Opens [request] as a WebSocket on a pinging derivation of the one client, so an idle
     * socket stays alive without a second identity. The caller owns the socket.
     */
    fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
        client.newBuilder().pingInterval(Duration.ofSeconds(15)).build().newWebSocket(request, listener)

    suspend fun <T> send(request: Request, decode: KSerializer<T>): ApiResponse<T> {
        val raw = await(client.newCall(request))
        return when {
            raw.code == 304 -> ApiResponse.NotModified
            raw.code == 204 || raw.code == 205 -> ApiResponse.NoContent
            !raw.successful -> ApiResponse.Refused(raw.code, refusalBody(raw.body))
            // An empty body on a success is a broken response, not a model to fail decoding.
            raw.body.isBlank() ->
                throw IOException("HTTP ${raw.code} from ${request.url} had an empty body where a JSON model was expected")
            else -> ApiResponse.Success(apiJson.decodeFromString(decode, raw.body), raw.etag)
        }
    }

    /**
     * Reads a body that never ends: [read] runs over it until it ends or the caller goes away. A
     * successful body is never held; only a refusal is read whole, to reach the detail in it.
     *
     * The read timeout is the caller's to set, because what counts as a stall is the server's —
     * derive one with [withReadTimeout] for a call that outlasts a poll's.
     */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun stream(
        request: Request,
        read: suspend (BufferedSource) -> Unit,
    ): ApiResponse<Unit> = withContext(Dispatchers.IO) {
        val call = client.newCall(request)
        // The read below blocks a thread, so it is still waiting when the cancellation arrives and
        // nothing else will tear the call down: the cancellation has to do it. The ordinary
        // completion handler waits on the completion that this is what unblocks.
        coroutineContext.job.invokeOnCompletion(onCancelling = true) {
            if (it != null) call.cancel()
        }
        call.execute().use { raw ->
            when {
                !raw.isSuccessful -> ApiResponse.Refused(raw.code, refusalBody(raw.body.string()))
                else -> ApiResponse.Success(read(raw.body.source()), raw.header("ETag"))
            }
        }
    }

    /**
     * Sends one request and copies a successful body into [to], which stays the caller's to close.
     *
     * The copy goes in chunks rather than into memory, because a stored file is only bounded by the
     * disk behind it. Cancelling the caller cancels the call, which unblocks a stalled read.
     */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun copyTo(request: Request, to: OutputStream): ApiResponse<Unit> = withContext(Dispatchers.IO) {
        val call = client.newCall(request)
        coroutineContext.job.invokeOnCompletion(onCancelling = true) { if (it != null) call.cancel() }
        try {
            call.execute().use { raw ->
                when {
                    !raw.isSuccessful -> ApiResponse.Refused(raw.code, refusalBody(raw.body.string()))
                    else -> {
                        raw.body.copyTo(coroutineContext.job, to)
                        ApiResponse.Success(Unit, raw.header("ETag"))
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: IOException) {
            // Cancelling the call dies as a SocketException, not a CancellationException:
            // a cancelled job must not read as a failed read.
            ensureActive()
            throw cause
        }
    }

    /**
     * Cancelling the caller cancels the request. Reading stays on OkHttp's thread and decoding
     * happens after the resume, so a payload that does not match its model throws into the caller
     * rather than into the callback, where nothing would collect it. A read that fails likewise
     * resumes with the exception, never simply vanishes.
     */
    private suspend fun await(call: Call): Raw = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) = response.use {
                val raw = runCatching {
                    Raw(it.code, it.isSuccessful, it.header("ETag"), if (it.code == 304) "" else it.body.string())
                }
                raw.fold(continuation::resume, continuation::resumeWithException)
            }
        })
    }

    private class Raw(val code: Int, val successful: Boolean, val etag: String?, val body: String)
}

/** A refusal from the edge is HTML as often as JSON, so an unparseable body is not an error. */
private fun refusalBody(text: String): JsonElement? =
    text.ifBlank { null }?.let { runCatching { apiJson.parseToJsonElement(it) }.getOrNull() }

/** The body, one chunk at a time, and nothing of it held in between. */
private suspend fun ResponseBody.copyTo(job: Job, to: OutputStream) {
    val chunk = ByteArray(Chunk)
    while (true) {
        job.ensureActive()
        val read = byteStream().read(chunk)
        if (read < 0) return
        to.write(chunk, 0, read)
    }
}

private const val Chunk = 8192
