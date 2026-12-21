package top.pietrasik.portcullis.core.network

import okhttp3.Request

/**
 * What one route last answered with: the body a 304 leaves standing, and the validator naming it.
 *
 * The two are held together, in one write, so a 304 can never name a body that is not the one held.
 * [revalidating] puts the held validator on a request and [remember] keeps a success's pair.
 *
 * Every access is synchronised: a fetch and a delta can land on different threads, and a
 * read-modify-write split across them would lose one of the two.
 */
class Held<T : Any> {

    /** The body a 304 leaves standing, or null before the route has answered once. */
    @get:Synchronized
    val body: T? get() = last?.body

    /** Adds the held validator to [builder], which is a no-op until the route has sent one. */
    @Synchronized
    fun revalidating(builder: Request.Builder): Request.Builder =
        last?.etag?.let { builder.header(IfNoneMatch, it) } ?: builder

    /** Whether a delta has replaced the body since the fetch that issued the validator. */
    @get:Synchronized
    val deltaApplied: Boolean get() = last?.delta == true

    /** Keeps a success's body and validator together. A 304 after a delta drops the pair instead:
     * it names the pre-delta body, not the one held, so the next fetch must be unconditional.
     * Anything else leaves the pair alone. */
    @Synchronized
    fun remember(response: ApiResponse<T>) {
        when (response) {
            is ApiResponse.Success -> last = Entry(response.body, response.etag)
            ApiResponse.NotModified -> if (last?.delta == true) last = null
            else -> Unit
        }
    }

    /**
     * Applies [transform] to the held body in one write, keeping the validator and marking a
     * delta. Returns the new body, or null when nothing is held or [transform] returns null;
     * either way the pair is left alone. Reading and replacing under one lock, so a fetch
     * landing between the two cannot be overwritten by a delta built from the old body.
     */
    @Synchronized
    fun apply(transform: (T) -> T?): T? {
        val current = last ?: return null
        val next = transform(current.body) ?: return null
        last = Entry(next, current.etag, delta = true)
        return next
    }

    private class Entry<T>(val body: T, val etag: String?, val delta: Boolean = false)

    private var last: Entry<T>? = null
}

private const val IfNoneMatch = "If-None-Match"
