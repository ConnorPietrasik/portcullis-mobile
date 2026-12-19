package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.flow.Flow
import okhttp3.HttpUrl
import okhttp3.Request
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.ApiResponse
import top.pietrasik.portcullis.core.network.Held
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.StreamUpdate
import top.pietrasik.portcullis.core.network.once
import top.pietrasik.portcullis.core.network.sse
import top.pietrasik.portcullis.feature.servitor.models.SessionList

/**
 * The servitor's endpoints, hand-written as PanelApi's are: a generated client routes a 304 into its
 * error branch, and servitor answers 304 on the listings.
 */
class ServitorApi(private val api: ApiClient, private val base: HttpUrl) {

    private val held = Held<SessionList>()

    /**
     * Every session still held, most recent activity first. A released session is gone rather than
     * listed, so the answer needs no filtering.
     *
     * The listing revalidates, so the last answer is held: its validator makes an unchanged refetch
     * cost headers, and its body is what a 304 leaves standing. Staying current is the stream's job,
     * not a poll's.
     */
    suspend fun sessions(): Poll<SessionList> = once(held.body) { listing() }

    /**
     * The app-wide stream. Only the first connect opens at the head: the list it follows is read
     * after that snapshot, so replaying the ring would answer a question already asked.
     *
     * Every connect after it drops the head and rides `Last-Event-ID`, since asking for the head
     * again skips whatever the outage carried in silence. One that carried no frame has no position
     * to ride, so it asks from the top of the ring — the ring's bytes, or a `gap` if the ring has
     * moved on.
     */
    fun events(silentTimeoutMillis: Long): Flow<StreamUpdate> {
        val events = requireNotNull(base.resolve("api/v1/events")) { "servitor base must be absolute: $base" }
        return api.sse(
            stream(events.newBuilder().encodedQuery(Head).build()),
            silentTimeoutMillis,
            reattach = stream(events),
        )
    }

    private fun stream(url: HttpUrl) = Request.Builder().url(url).header(Accept, EventStream).build()

    private suspend fun listing(): ApiResponse<SessionList> {
        val url = requireNotNull(base.resolve("api/v1/sessions")) { "servitor base must be absolute: $base" }
        return api.send(held.revalidating(Request.Builder().url(url)).build(), SessionList.serializer())
            .also { held.remember(it) }
    }
}

private const val Accept = "Accept"
private const val EventStream = "text/event-stream"
private const val Head = "head=1"
