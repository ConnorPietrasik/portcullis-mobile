package top.pietrasik.portcullis.core.network

import okhttp3.Request

/**
 * What one route last answered with: the body a 304 leaves standing, and the validator naming it.
 *
 * The two are held together, in one write, so a 304 can never name a body that is not the one held.
 * [revalidating] puts the held validator on a request and [remember] keeps a success's pair.
 *
 * Nothing here invalidates: a validator names the server's own bytes, so a body it has replaced
 * costs one full fetch to find out rather than a stale read.
 */
class Held<T : Any> {

    /** The body a 304 leaves standing, or null before the route has answered once. */
    val body: T? get() = last?.body

    /** Adds the held validator to [builder], which is a no-op until the route has sent one. */
    fun revalidating(builder: Request.Builder): Request.Builder =
        last?.etag?.let { builder.header(IfNoneMatch, it) } ?: builder

    /** Keeps a success's body and validator together. Anything else leaves the pair alone. */
    fun remember(response: ApiResponse<T>) {
        if (response is ApiResponse.Success) last = Entry(response.body, response.etag)
    }

    private class Entry<T>(val body: T, val etag: String?)

    @Volatile private var last: Entry<T>? = null
}

private const val IfNoneMatch = "If-None-Match"
