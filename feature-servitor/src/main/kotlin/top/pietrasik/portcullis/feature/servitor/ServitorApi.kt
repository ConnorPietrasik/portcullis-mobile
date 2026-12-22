package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.network.StreamUpdate
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.core.network.once
import top.pietrasik.portcullis.core.network.sse
import top.pietrasik.portcullis.feature.servitor.models.DialogAnswerBody
import top.pietrasik.portcullis.feature.servitor.models.Dialogs
import top.pietrasik.portcullis.feature.servitor.models.Disposition
import top.pietrasik.portcullis.feature.servitor.models.ForkBody
import top.pietrasik.portcullis.feature.servitor.models.Forked
import top.pietrasik.portcullis.feature.servitor.models.KeepBody
import top.pietrasik.portcullis.feature.servitor.models.Kept
import top.pietrasik.portcullis.feature.servitor.models.Lib
import top.pietrasik.portcullis.feature.servitor.models.Messages
import top.pietrasik.portcullis.feature.servitor.models.Ok
import top.pietrasik.portcullis.feature.servitor.models.PromptBody
import top.pietrasik.portcullis.feature.servitor.models.ReleaseBody
import top.pietrasik.portcullis.feature.servitor.models.Released
import top.pietrasik.portcullis.feature.servitor.models.OutboxFile
import top.pietrasik.portcullis.feature.servitor.models.Removed
import top.pietrasik.portcullis.feature.servitor.models.RenameBody
import top.pietrasik.portcullis.feature.servitor.models.Renamed
import top.pietrasik.portcullis.feature.servitor.models.SessionFileList
import top.pietrasik.portcullis.feature.servitor.models.SessionList
import top.pietrasik.portcullis.feature.servitor.models.SessionRow
import top.pietrasik.portcullis.feature.servitor.models.SteerBody
import top.pietrasik.portcullis.feature.servitor.models.StoredRow
import java.io.OutputStream
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * The servitor's endpoints, hand-written as PanelApi's are: a generated client routes a 304 into its
 * error branch, and servitor answers 304 on the listings.
 */
class ServitorApi(
    private val api: ApiClient,
    private val base: HttpUrl,
    private val thumbs: ThumbFetcher,
) {

    private val held = Held<SessionList>()

    /** One Held per session's file listing. */
    private val fileHeld = ConcurrentHashMap<String, Held<SessionFileList>>()

    /** One Held each for the two shelves: `GET /files` and `GET /files/lib`. */
    private val keepHeld = Held<Kept>()
    private val libHeld = Held<Lib>()

    /** A stored file's bytes outlast a poll's; the download client waits for them. */
    private val downloading = api.withReadTimeout(Duration.ofSeconds(DOWNLOADING_SEC))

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

    /** The session's files, revalidating: a 304 leaves the last answer standing. */
    suspend fun files(sid: String): Poll<SessionFileList> {
        val held = fileHeld.computeIfAbsent(sid) { Held() }
        val poll = once(held.body) { fetchFiles(sid, held) }
        // A gone session's listing can never answer again; drop the pair and its thumbs.
        if (poll.failure.isNoSuchSession) {
            fileHeld.remove(sid, held)
            thumbs.evict(sid)
        }
        return poll
    }

    private suspend fun fetchFiles(sid: String, held: Held<SessionFileList>): ApiResponse<SessionFileList> {
        val wasDelta = held.deltaApplied
        val response = api.send(
            held.revalidating(Request.Builder().url(route(sid, FilesRoute))).build(),
            SessionFileList.serializer(),
        )
        held.remember(response)
        // A 304 after a delta dropped the pair, so re-fetch unconditionally now rather
        // than leave the delta-applied body standing until the next trigger.
        return if (response is ApiResponse.NotModified && wasDelta) {
            api.send(Request.Builder().url(route(sid, FilesRoute)).build(), SessionFileList.serializer())
                .also { held.remember(it) }
        } else response
    }

    /**
     * Applies a `files_changed` delta to the held listing in place, validator unchanged.
     * Returns the new listing, or null when nothing is held yet or the frame does not parse:
     * the next fetch is authoritative either way.
     */
    fun applyFilesDelta(sid: String, data: String): SessionFileList? {
        val held = fileHeld[sid] ?: return null
        val frame = data.bodyOrNull() ?: return null
        // Parse the frame before touching the held pair: a frame that does not parse leaves it alone.
        val (upserts, removed) = runCatching {
            frame.rows("added") + frame.rows("changed") to frame.removedPaths()
        }.getOrNull() ?: return null
        // Nothing moved: leave the pair, and its validator, exactly as held.
        if (upserts.isEmpty() && removed.isEmpty()) return null
        return held.apply { current ->
            val outbox = current.outbox.toMutableList()
            for (entry in upserts) {
                val at = outbox.indexOfFirst { it.path == entry.path }
                if (at >= 0) outbox[at] = entry else outbox += entry
            }
            if (removed.isNotEmpty()) {
                outbox.removeAll { it.path in removed }
                removed.forEach { thumbs.evictFile(sid, "outbox/$it") }
            }
            current.copy(outbox = outbox)
        }
    }

    /** One file's bytes into [to], addressed as `outbox/<path>` or `uploads/<name>`. */
    suspend fun downloadFile(sid: String, addressed: String, to: OutputStream): Poll<Unit> =
        once { downloading.copyTo(Request.Builder().url(fileUrl(sid, addressed)).build(), to) }

    /** Renames or moves one file inside its own area. [to] is a bare name or path within that area. */
    suspend fun renameFile(sid: String, addressed: String, to: String): Poll<Renamed> {
        val answer = patch(
            fileUrl(sid, addressed),
            apiJson.encodeToString(RenameBody.serializer(), RenameBody(renameTarget(addressed, to))),
            Renamed.serializer(),
        )
        if (answer.body != null) thumbs.evictFile(sid, addressed)
        else if (answer.failure.isNoSuchSession) thumbs.evict(sid)
        return answer
    }

    /** Deletes one file from its own area, addressed as `outbox/<path>` or `uploads/<name>`. */
    suspend fun deleteFile(sid: String, addressed: String): Poll<Removed> {
        val answer = once { api.send(Request.Builder().url(fileUrl(sid, addressed)).delete().build(), Removed.serializer()) }
        if (answer.body != null) thumbs.evictFile(sid, addressed)
        else if (answer.failure.isNoSuchSession) thumbs.evict(sid)
        return answer
    }

    /**
     * Deletes each addressed file, one request per file, in order. A file-level refusal leaves
     * the rest to be tried; a session-level one stops the batch, since no further request can
     * answer. The first failure is the answer's; a clean sweep answers with a body.
     */
    suspend fun deleteFiles(sid: String, addressed: List<String>): Poll<Unit> {
        var firstFailure: PollFailure? = null
        for (path in addressed) {
            val answer = deleteFile(sid, path)
            if (answer.body != null) continue
            if (answer.failure.isSessionGone || answer.failure.isNoSuchSession) return Poll(failure = answer.failure)
            firstFailure ?: run { firstFailure = answer.failure }
        }
        return if (firstFailure != null) Poll(failure = firstFailure) else Poll(Unit)
    }

    /** A selection's files as one ZIP into [to], one repeated `path=` per addressed entry. */
    suspend fun downloadArchive(sid: String, addressed: List<String>, to: OutputStream): Poll<Unit> =
        once {
            val url = route(sid, FilesRoute, Archive).newBuilder()
                .apply { addressed.forEach { addQueryParameter(Path, it) } }.build()
            downloading.copyTo(Request.Builder().url(url).build(), to)
        }

    private fun fileUrl(sid: String, addressed: String): HttpUrl =
        root().newBuilder().addPathSegment(sid).addPathSegment(FilesRoute).addPathSegments(addressed).build()

    /** The keep shelf, revalidating: a 304 leaves the last answer standing. */
    suspend fun kept(): Poll<Kept> = once(keepHeld.body) { fetchKept() }

    private suspend fun fetchKept(): ApiResponse<Kept> =
        api.send(keepHeld.revalidating(Request.Builder().url(shelfRoot())).build(), Kept.serializer())
            .also { keepHeld.remember(it) }

    /** The library shelf, revalidating: a 304 leaves the last answer standing. */
    suspend fun lib(): Poll<Lib> = once(libHeld.body) { fetchLib() }

    private suspend fun fetchLib(): ApiResponse<Lib> =
        api.send(libHeld.revalidating(Request.Builder().url(libShelfUrl())).build(), Lib.serializer())
            .also { libHeld.remember(it) }

    /** Keeps [addressed] past the session. [asName] null keeps the source's own name. */
    suspend fun keepFile(sid: String, addressed: String, asName: String? = null): Poll<StoredRow> =
        write(
            route(sid, FilesRoute, Keep),
            apiJson.encodeToString(KeepBody.serializer(), KeepBody(addressed, asName)),
            StoredRow.serializer(),
            writing,
        )

    /** Saves [addressed] into the shared library. [asName] null keeps the source's own name. */
    suspend fun saveToLib(sid: String, addressed: String, asName: String? = null): Poll<StoredRow> =
        write(
            route(sid, FilesRoute, LibRoute),
            apiJson.encodeToString(KeepBody.serializer(), KeepBody(addressed, asName)),
            StoredRow.serializer(),
            writing,
        )

    /** One kept file's bytes into [to], addressed by the shelf row's `path`, as-is. */
    suspend fun downloadKept(path: String, to: OutputStream): Poll<Unit> =
        once { downloading.copyTo(Request.Builder().url(shelfUrl(Keep, path)).build(), to) }

    /** One library file's bytes into [to], addressed by the shelf row's `path`, as-is. */
    suspend fun downloadLib(path: String, to: OutputStream): Poll<Unit> =
        once { downloading.copyTo(Request.Builder().url(shelfUrl(LibRoute, path)).build(), to) }

    /** Un-keeps [path]: the only way kept bytes are ever removed. */
    suspend fun deleteKept(path: String): Poll<Removed> =
        once { api.send(Request.Builder().url(shelfUrl(Keep, path)).delete().build(), Removed.serializer()) }

    /** Deletes [path] from the library; a repo-pushed file re-lands on the next sync. */
    suspend fun deleteLib(path: String): Poll<Removed> =
        once { api.send(Request.Builder().url(shelfUrl(LibRoute, path)).delete().build(), Removed.serializer()) }

    private fun shelfUrl(shelf: String, path: String): HttpUrl =
        shelfRoot().newBuilder().addPathSegment(shelf).addPathSegments(path).build()

    private fun libShelfUrl(): HttpUrl = shelfRoot().newBuilder().addPathSegment(LibRoute).build()

    private fun shelfRoot() = requireNotNull(base.resolve(Files)) { "servitor base must be absolute: $base" }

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

    suspend fun release(sid: String, reason: String): Poll<Released> {
        val answer = write(route(sid, Release), apiJson.encodeToString(ReleaseBody.serializer(), ReleaseBody(reason)), Released.serializer(), stopping)
        // Done, or already gone: the held listing and the session's thumbs answer nothing ever again.
        if (answer.body?.done == true || answer.failure.isNoSuchSession) {
            fileHeld.remove(sid)
            thumbs.evict(sid)
        }
        return answer
    }

    /** Drops a released session's thumbs. */
    internal fun evictThumbs(sid: String) = thumbs.evict(sid)

    private fun get(url: HttpUrl) = Request.Builder().url(url)

    private suspend fun <T> write(url: HttpUrl, json: String?, decode: KSerializer<T>, client: ApiClient = api): Poll<T> =
        once { client.send(Request.Builder().url(url).post(json?.toRequestBody(JSON) ?: RequestBody.EMPTY).build(), decode) }

    private suspend fun <T> patch(url: HttpUrl, json: String, decode: KSerializer<T>): Poll<T> =
        once { api.send(Request.Builder().url(url).patch(json.toRequestBody(JSON)).build(), decode) }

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

/** A stored file on a metered link can take longer than a write. */
private const val DOWNLOADING_SEC = 300L

private fun JsonObject.rows(key: String): List<OutboxFile> =
    when (val raw = this[key]) {
        null -> emptyList()
        is JsonArray -> apiJson.decodeFromJsonElement(ListSerializer(OutboxFile.serializer()), raw)
        else -> throw IllegalArgumentException("$key is not an array")
    }

private fun JsonObject.removedPaths(): List<String> =
    when (val raw = this["removed"]) {
        null -> emptyList()
        is JsonArray -> raw.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull ?: throw IllegalArgumentException("removed entry is not a string") }
        else -> throw IllegalArgumentException("removed is not an array")
    }

/** The `to` a rename sends: trimmed, leading slashes dropped, and prefixed with the source's own area. */
internal fun renameTarget(addressed: String, to: String): String {
    val area = addressed.substringBefore('/')
    val clean = to.trim().trimStart('/')
    return if (clean.startsWith("$area/")) clean else "$area/$clean"
}

/** Respawn (up to two attempts) plus the server's 30s prompt RPC. */
private const val WRITING_SEC = 90L

/** 404: the session is released, so the screen leaves. */
internal val PollFailure?.isReleased: Boolean
    get() = this is PollFailure.Refused && status == 404

/** A 404 naming the session itself; file-level 404s carry other details. */
internal val PollFailure?.isNoSuchSession: Boolean
    get() = this is PollFailure.Refused && status == 404 && detail == "no such session"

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
private const val Files = "api/v1/files"
private const val Head = "head=1"
private const val Want = "want"
private const val After = "after"
private const val Prompt = "prompt"
private const val Steer = "steer"
private const val FollowUp = "follow-up"
private const val Fork = "fork"
private const val Abort = "abort"
private const val Release = "release"
private const val FilesRoute = "files"
private const val Keep = "keep"
private const val LibRoute = "lib"
private const val Archive = "archive"
private const val Path = "path"
private const val DialogsRoute = "dialogs"
private const val Answer = "answer"
private val JSON = "application/json".toMediaType()
