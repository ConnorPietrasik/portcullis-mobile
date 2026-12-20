package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.ApiResponse
import top.pietrasik.portcullis.core.network.Held
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.StreamUpdate
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.core.network.once
import top.pietrasik.portcullis.core.network.sse
import top.pietrasik.portcullis.feature.servitor.models.DialogAnswerBody
import top.pietrasik.portcullis.feature.servitor.models.Dialogs
import top.pietrasik.portcullis.feature.servitor.models.Disposition
import top.pietrasik.portcullis.feature.servitor.models.ForkBody
import top.pietrasik.portcullis.feature.servitor.models.Forked
import top.pietrasik.portcullis.feature.servitor.models.Messages
import top.pietrasik.portcullis.feature.servitor.models.Ok
import top.pietrasik.portcullis.feature.servitor.models.PromptBody
import top.pietrasik.portcullis.feature.servitor.models.ReleaseBody
import top.pietrasik.portcullis.feature.servitor.models.Released
import top.pietrasik.portcullis.feature.servitor.models.SessionList
import top.pietrasik.portcullis.feature.servitor.models.SessionRow
import top.pietrasik.portcullis.feature.servitor.models.SteerBody
import java.time.Duration

/**
 * The servitor's endpoints, hand-written as PanelApi's are: a generated client routes a 304 into its
 * error branch, and servitor answers 304 on the listings.
 */
class ServitorApi(private val api: ApiClient, private val base: HttpUrl) {

    private val held = Held<SessionList>()

    /** Abort waits out a two-minute settle; release adds a kill and a sweep; a fork aborts a live run first. */
    private val stopping = api.withReadTimeout(Duration.ofSeconds(STOPPING_SEC))

    /** Writes wait on a respawn plus the server's 30s prompt RPC. */
    private val writing = api.withReadTimeout(Duration.ofSeconds(WRITING_SEC))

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
     * moved on. No `?kinds=` filter: filtering saves event bytes but costs a refetch per kind
     * forgotten.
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

    /** The session's own row: the title, and the `busy` a run already in flight is read from. */
    suspend fun session(sid: String): Poll<SessionRow> =
        once { api.send(get(route(sid)).build(), SessionRow.serializer()) }

    /** Authoritative rows and the cursor the tail resumes from. [ask] is one parameter per entry. */
    suspend fun messages(sid: String, ask: List<String>): Poll<Messages> = once {
        api.send(get(wants(route(sid, "messages"), ask)).build(), Messages.serializer())
    }

    /** Live tail from [after] (the snapshot's cursor); the route takes no head. [after] is the
     * first-connect position; reconnects resume by `Last-Event-ID`, which the server puts above it. */
    fun tail(sid: String, after: Int?, ask: List<String>): Flow<StreamUpdate> {
        val opening = wants(route(sid, "events"), ask).newBuilder()
            .apply { after?.let { addQueryParameter(After, it.toString()) } }
            .build()
        return api.sse(stream(opening), SilenceMillis, reattach = stream(opening))
    }

    suspend fun prompt(sid: String, text: String): Poll<Disposition> =
        write(route(sid, Prompt), apiJson.encodeToString(PromptBody.serializer(), PromptBody(text)), Disposition.serializer(), writing)

    suspend fun steer(sid: String, text: String): Poll<Disposition> =
        write(route(sid, Steer), apiJson.encodeToString(SteerBody.serializer(), SteerBody(text)), Disposition.serializer(), writing)

    suspend fun followUp(sid: String, text: String): Poll<Disposition> =
        write(route(sid, FollowUp), apiJson.encodeToString(SteerBody.serializer(), SteerBody(text)), Disposition.serializer(), writing)

    /** Fork from a previous user message: the session rewinds in place, so the caller re-reads it. */
    suspend fun fork(sid: String, entryId: String): Poll<Forked> =
        write(route(sid, Fork), apiJson.encodeToString(ForkBody.serializer(), ForkBody(entryId)), Forked.serializer(), stopping)

    suspend fun abort(sid: String): Poll<Ok> = write(route(sid, Abort), null, Ok.serializer(), stopping)

    /** Pending extension dialogs. 409 means the process is dead, so the set is empty. */
    suspend fun dialogs(sid: String): Poll<Dialogs> = once {
        api.send(get(route(sid, DialogsRoute)).build(), Dialogs.serializer())
    }

    /** Unblocks the child parked on [dialogId]; 404 means the dialog is already resolved or the session is gone. */
    suspend fun answerDialog(sid: String, dialogId: String, body: DialogAnswerBody): Poll<Ok> =
        write(route(sid, DialogsRoute, dialogId, Answer), apiJson.encodeToString(DialogAnswerBody.serializer(), body), Ok.serializer())

    suspend fun release(sid: String, reason: String): Poll<Released> =
        write(route(sid, Release), apiJson.encodeToString(ReleaseBody.serializer(), ReleaseBody(reason)), Released.serializer(), stopping)

    private fun get(url: HttpUrl) = Request.Builder().url(url)

    private suspend fun <T> write(url: HttpUrl, json: String?, decode: KSerializer<T>, client: ApiClient = api): Poll<T> {
        val body = json?.toRequestBody(JSON) ?: RequestBody.EMPTY
        return once { client.send(Request.Builder().url(url).post(body).build(), decode) }
    }

    private fun wants(url: HttpUrl, ask: List<String>): HttpUrl =
        ask.fold(url) { carrying, entry -> carrying.newBuilder().addQueryParameter(Want, entry).build() }

    private suspend fun listing(): ApiResponse<SessionList> =
        api.send(held.revalidating(Request.Builder().url(root())).build(), SessionList.serializer())
            .also { held.remember(it) }

    private fun route(sid: String, vararg rest: String): HttpUrl =
        root().newBuilder().addPathSegment(sid).apply { rest.forEach(::addPathSegment) }.build()

    private fun root() = requireNotNull(base.resolve(Sessions)) { "servitor base must be absolute: $base" }
}

/** Servitor's heartbeat is 15s unless an operator moved it, so silence is four of those. */
internal const val SilenceMillis = 60_000L

/** Past abort's two-minute settle wait, with headroom for release's kill and sweep. */
private const val STOPPING_SEC = 180L

/** Respawn (up to two attempts) plus the server's 30s prompt RPC. */
private const val WRITING_SEC = 90L

/** 404: the session is released, so the screen leaves. */
internal val PollFailure?.isReleased: Boolean
    get() = this is PollFailure.Refused && status == 404

/** Done: released, or already free — the server's no-op for a row it had already released. */
internal val Released.done: Boolean
    get() = !quarantined && (released || errors.isEmpty())

/** Started a run: everything except the two values that started nothing. */
internal val Disposition.started: Boolean
    get() = disposition !in Quiet

/** Nothing was sent: no transcript to resume. */
internal val Disposition.nothing: Boolean
    get() = disposition == Idle

private const val Idle = "idle_no_transcript"

private val Quiet = setOf("handled", Idle)

private const val Accept = "Accept"
private const val EventStream = "text/event-stream"
private const val Sessions = "api/v1/sessions"
private const val Head = "head=1"
private const val Want = "want"
private const val After = "after"
private const val Prompt = "prompt"
private const val Steer = "steer"
private const val FollowUp = "follow-up"
private const val Fork = "fork"
private const val Abort = "abort"
private const val Release = "release"
private const val DialogsRoute = "dialogs"
private const val Answer = "answer"
private val JSON = "application/json".toMediaType()
