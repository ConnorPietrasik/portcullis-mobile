package top.pietrasik.portcullis.core.network

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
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

    suspend fun <T> send(request: Request, decode: KSerializer<T>): ApiResponse<T> {
        val raw = await(client.newCall(xhrHint(request)))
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
     * Every call declares itself an XHR. That is what makes Authelia answer an expired session
     * with a 401 instead of a 302 into the portal, which OkHttp would follow into a 200 full of
     * HTML — the same trick `:core-auth`'s login client uses. A caller that set the header keeps
     * its own value.
     */
    private fun xhrHint(request: Request): Request =
        if (request.header("X-Requested-With") != null) request
        else request.newBuilder().header("X-Requested-With", "XMLHttpRequest").build()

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
