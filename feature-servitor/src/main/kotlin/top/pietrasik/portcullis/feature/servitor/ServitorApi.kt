package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.ApiResponse
import top.pietrasik.portcullis.core.network.reason
import top.pietrasik.portcullis.core.network.Held
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.network.StreamUpdate
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.core.network.once
import top.pietrasik.portcullis.core.network.sse
import top.pietrasik.portcullis.feature.servitor.models.BrowserHandoff
import top.pietrasik.portcullis.feature.servitor.models.BrowserHandoffBody
import top.pietrasik.portcullis.feature.servitor.models.BrowserResizeBody
import top.pietrasik.portcullis.feature.servitor.models.BrowserResized
import top.pietrasik.portcullis.feature.servitor.models.BrowserStarted
import top.pietrasik.portcullis.feature.servitor.models.BrowserStatus
import top.pietrasik.portcullis.feature.servitor.models.BrowserStopped
import top.pietrasik.portcullis.feature.servitor.models.BrowserWatch
import top.pietrasik.portcullis.feature.servitor.models.BrowserWiped
import top.pietrasik.portcullis.feature.servitor.models.BrowserWatchBody
import top.pietrasik.portcullis.feature.servitor.models.Capabilities
import top.pietrasik.portcullis.feature.servitor.models.Delivered
import top.pietrasik.portcullis.feature.servitor.models.Deleted
import top.pietrasik.portcullis.feature.servitor.models.DialogAnswerBody
import top.pietrasik.portcullis.feature.servitor.models.Dialogs
import top.pietrasik.portcullis.feature.servitor.models.Disposition
import top.pietrasik.portcullis.feature.servitor.models.ForkBody
import top.pietrasik.portcullis.feature.servitor.models.Forked
import top.pietrasik.portcullis.feature.servitor.models.KeepBody
import top.pietrasik.portcullis.feature.servitor.models.Kept
import top.pietrasik.portcullis.feature.servitor.models.Learning
import top.pietrasik.portcullis.feature.servitor.models.LearningFile
import top.pietrasik.portcullis.feature.servitor.models.LearningWrite
import top.pietrasik.portcullis.feature.servitor.models.Learnings
import top.pietrasik.portcullis.feature.servitor.models.LearningsAcceptBody
import top.pietrasik.portcullis.feature.servitor.models.LearningsBody
import top.pietrasik.portcullis.feature.servitor.models.Lib
import top.pietrasik.portcullis.feature.servitor.models.Messages
import top.pietrasik.portcullis.feature.servitor.models.ModelBody
import top.pietrasik.portcullis.feature.servitor.models.ModelCatalog
import top.pietrasik.portcullis.feature.servitor.models.ModelSwitch
import top.pietrasik.portcullis.feature.servitor.models.NameBody
import top.pietrasik.portcullis.feature.servitor.models.Named
import top.pietrasik.portcullis.feature.servitor.models.Ok
import top.pietrasik.portcullis.feature.servitor.models.Preset
import top.pietrasik.portcullis.feature.servitor.models.PresetBody
import top.pietrasik.portcullis.feature.servitor.models.PromptBody
import top.pietrasik.portcullis.feature.servitor.models.ReleaseBody
import top.pietrasik.portcullis.feature.servitor.models.Released
import top.pietrasik.portcullis.feature.servitor.models.OutboxFile
import top.pietrasik.portcullis.feature.servitor.models.Removed
import top.pietrasik.portcullis.feature.servitor.models.RenameBody
import top.pietrasik.portcullis.feature.servitor.models.StagedCancelled
import top.pietrasik.portcullis.feature.servitor.models.StagedList
import top.pietrasik.portcullis.feature.servitor.models.StagedOffset
import top.pietrasik.portcullis.feature.servitor.models.StagedOpened
import top.pietrasik.portcullis.feature.servitor.models.Renamed
import top.pietrasik.portcullis.feature.servitor.models.SessionCapabilities
import top.pietrasik.portcullis.feature.servitor.models.SessionCreated
import top.pietrasik.portcullis.feature.servitor.models.SessionFileList
import top.pietrasik.portcullis.feature.servitor.models.SessionList
import top.pietrasik.portcullis.feature.servitor.models.SessionRow
import top.pietrasik.portcullis.feature.servitor.models.StableBody
import top.pietrasik.portcullis.feature.servitor.models.StartBody
import top.pietrasik.portcullis.feature.servitor.models.SteerBody
import top.pietrasik.portcullis.feature.servitor.models.StoredRow
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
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

    /** One Held per session's model catalog. */
    private val modelHeld = ConcurrentHashMap<String, Held<ModelCatalog>>()

    /** One Held per `GET /learnings` filter, keyed by status value; "" is the unfiltered one. */
    private val learningHeld = ConcurrentHashMap<String, Held<Learnings>>()

    /** A stored file's bytes outlast a poll's; the download client waits for them. */
    private val downloading = api.withReadTimeout(Duration.ofSeconds(DOWNLOADING_SEC))

    /** Abort waits out a two-minute settle; release adds a kill and a sweep; a fork aborts a live run first. */
    private val stopping = api.withReadTimeout(Duration.ofSeconds(STOPPING_SEC))

    /** Writes wait on a respawn plus the server's 30s prompt RPC. */
    private val writing = api.withReadTimeout(Duration.ofSeconds(WRITING_SEC))

    /** Uploads stream both ways over a metered link; both timeouts are idle bounds, not totals. */
    private val uploading = api.withTimeouts(Duration.ofSeconds(UPLOADING_SEC), Duration.ofSeconds(UPLOADING_SEC))

    /** Create and preset writes omit unset optionals: `apiJson` would encode them as nulls and defaults. */
    private val omitJson = Json { explicitNulls = false; encodeDefaults = false }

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

    /** The picker. No ETag, so always fresh. */
    suspend fun capabilities(): Poll<Capabilities> = once {
        api.send(get(capabilitiesUrl()).build(), Capabilities.serializer())
    }

    suspend fun createSession(body: StartBody): Poll<SessionCreated> =
        write(root(), omitJson.encodeToString(StartBody.serializer(), body), SessionCreated.serializer(), writing)

    /** Saves a preset; a human-saved id upserts, a shipped one answers 409. */
    suspend fun savePreset(body: PresetBody): Poll<Preset> =
        write(presetsUrl(), omitJson.encodeToString(PresetBody.serializer(), body), Preset.serializer())

    /** Deletes a human-saved preset; a shipped one answers 409, an unknown id 404. */
    suspend fun deletePreset(presetId: String): Poll<Deleted> = once {
        api.send(Request.Builder().url(presetsUrl().newBuilder().addPathSegment(presetId).build()).delete().build(), Deleted.serializer())
    }

    /** The browser's live state. No ETag, so always fresh. */
    suspend fun browserStatus(sid: String): Poll<BrowserStatus> = once {
        api.send(get(route(sid, BrowserRoute)).build(), BrowserStatus.serializer())
    }

    /** Brings the browser up; one already answering is a no-op. Chromium takes seconds to answer, so this rides the long timeout. */
    suspend fun browserEnsure(sid: String): Poll<BrowserStarted> =
        write(route(sid, BrowserRoute), null, BrowserStarted.serializer(), writing)

    /** Stops the browser stack. The profile survives. */
    suspend fun browserStop(sid: String): Poll<BrowserStopped> =
        write(route(sid, BrowserRoute, Stop), null, BrowserStopped.serializer(), writing)

    /** Resizes the window, or fills it when `maximized`. Past the live framebuffer the stack re-raises at the new geometry, so this rides the long timeout like the other browser writes. */
    suspend fun browserResize(sid: String, body: BrowserResizeBody): Poll<BrowserResized> =
        write(
            route(sid, BrowserRoute, Resize),
            omitJson.encodeToString(BrowserResizeBody.serializer(), body),
            BrowserResized.serializer(),
            writing,
        )

    /** Stops the browser and deletes the slot's durable profile: saved logins and credentials. */
    suspend fun browserWipe(sid: String): Poll<BrowserWiped> =
        write(route(sid, BrowserRoute, Wipe), null, BrowserWiped.serializer(), writing)

    /** Clears the handoff: a null note is the human taking it back. Clearing may stop the browser, so it rides the long timeout like the other browser writes. */
    suspend fun browserClearHandoff(sid: String): Poll<BrowserHandoff> =
        write(
            route(sid, BrowserRoute, Handoff),
            apiJson.encodeToString(BrowserHandoffBody.serializer(), BrowserHandoffBody(null)),
            BrowserHandoff.serializer(),
            writing,
        )

    /** Asks for, or stops, the session's frame cast. */
    suspend fun browserWatch(sid: String, on: Boolean): Poll<BrowserWatch> =
        write(
            route(sid, BrowserRoute, Watch),
            apiJson.encodeToString(BrowserWatchBody.serializer(), BrowserWatchBody(on)),
            BrowserWatch.serializer(),
        )

    /** One frame's JPEG, by the sequence a `browser_frame` pointer named. A 404 is a rolled-over seq. */
    suspend fun browserFrame(sid: String, seq: Int): Poll<ByteArray> {
        val out = ByteArrayOutputStream()
        val answer = try {
            api.copyTo(Request.Builder().url(route(sid, BrowserRoute, Frame, seq.toString())).build(), out)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Exception) {
            return Poll(failure = PollFailure.Unreachable(cause))
        }
        return when (answer) {
            is ApiResponse.Success -> Poll(out.toByteArray())
            is ApiResponse.Refused -> Poll(failure = answer.pollFailure())
            else -> Poll(failure = PollFailure.Unreachable(IOException("frame answered ${answer::class.simpleName}")))
        }
    }

    /** The interactive viewer's pipe: raw RFB bytes to the slot's screen. The caller owns the socket. */
    fun browserSocket(sid: String, listener: WebSocketListener): WebSocket =
        api.newWebSocket(Request.Builder().url(browserWsUrl(sid)).build(), listener)

    internal fun browserWsUrl(sid: String): String {
        val wsScheme = if (base.scheme == "https") "wss" else "ws"
        val defaultPort = base.scheme == "https" && base.port == 443 || base.scheme != "https" && base.port == 80
        val port = if (defaultPort) "" else ":${base.port}"
        return "$wsScheme://${base.host}$port${route(sid, BrowserRoute, Ws).encodedPath}"
    }

    /** What the session was launched with. It never moves afterwards, so it is read, not held. */
    suspend fun sessionCapabilities(sid: String): Poll<SessionCapabilities> = once {
        api.send(get(route(sid, CapabilitiesRoute)).build(), SessionCapabilities.serializer())
    }

    /** The session's own row: the title, and the `busy` a run already in flight is read from. */
    suspend fun session(sid: String): Poll<SessionRow> =
        once { api.send(get(route(sid)).build(), SessionRow.serializer()) }

    /** The models this session may switch to: its own config version's catalog, revalidating. */
    suspend fun models(sid: String): Poll<ModelCatalog> {
        val held = modelHeld.computeIfAbsent(sid) { Held() }
        val poll = once(held.body) {
            api.send(held.revalidating(Request.Builder().url(route(sid, ModelsRoute))).build(), ModelCatalog.serializer())
                .also { held.remember(it) }
        }
        if (poll.failure.isNoSuchSession) modelHeld.remove(sid, held)
        return poll
    }

    /** Switches the session's model; the answer carries the new model. Mid-run switches are allowed. */
    suspend fun switchModel(sid: String, provider: String, modelId: String): Poll<ModelSwitch> =
        write(
            route(sid, ModelRoute),
            apiJson.encodeToString(ModelBody.serializer(), ModelBody(provider, modelId)),
            ModelSwitch.serializer(),
            writing,
        )

    /** Pins or unpins the session; the answer is only `Ok`, so the flag is read back from the row. */
    suspend fun setStable(sid: String, stable: Boolean): Poll<Ok> =
        write(route(sid, StableRoute), apiJson.encodeToString(StableBody.serializer(), StableBody(stable)), Ok.serializer())

    /** Renames the session; the answer carries the settled display name. */
    suspend fun rename(sid: String, name: String): Poll<Named> =
        write(route(sid, NameRoute), apiJson.encodeToString(NameBody.serializer(), NameBody(name)), Named.serializer())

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

    /**
     * Uploads [source] under [name] as one staged upload: open, append chunks at the server's
     * offset, complete. A dropped chunk resumes from the server's size, never from zero.
     * [onOpened] reports the staged id for an explicit cancel; [onProgress] reports bytes landed.
     *
     * A delivered upload whose complete body was lost answers with a null body and no failure:
     * the landed name is unknown, not the requested one.
     */
    suspend fun uploadFile(
        sid: String,
        name: String,
        source: UploadSource,
        onOpened: (String) -> Unit = {},
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): Poll<Delivered> {
        val opened = try {
            uploading.send(
                Request.Builder()
                    .url(route(sid, Staged).newBuilder().addQueryParameter(Name, name).build())
                    .post(RequestBody.EMPTY).build(),
                StagedOpened.serializer(),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Exception) {
            return Poll(failure = PollFailure.Unreachable(cause))
        }
        val uid = when (opened) {
            is ApiResponse.Success -> opened.body.uploadId.also(onOpened)
            is ApiResponse.Refused -> return Poll(failure = opened.pollFailure())
            else -> return Poll(failure = PollFailure.Unreachable(IOException("staged open answered ${opened::class.simpleName}")))
        }
        suspend fun abandon(failure: PollFailure): Poll<Delivered> {
            cancelStaged(sid, uid)
            return Poll(failure = failure)
        }
        var offset = opened.body.offset.toLong()
        var input: InputStream? = null
        // The next byte [input] will read. Kept open while the server's resume
        // point is exactly there; reopened only when it is not.
        var readAt = -1L
        var lastResume = offset
        var stuck = 0
        try {
            while (true) {
                val total = source.size
                val data = try {
                    withContext(Dispatchers.IO) {
                        if (input == null || readAt != offset) {
                            input?.close()
                            input = null
                            input = source.openAt(offset)
                            readAt = offset
                        }
                        readUpTo(requireNotNull(input)).also { readAt += it.size }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (cause: Exception) {
                    return abandon(PollFailure.Unreachable(cause))
                }
                if (data.isEmpty()) {
                    // EOF at or past the reported size ends the upload; the reported
                    // size is a hint, so a source that outgrew it still lands whole.
                    if (total != null && offset < total) {
                        return abandon(PollFailure.Unreachable(IOException("source ended at $offset of $total")))
                    }
                    break
                }
                val sent = offset
                val resume = try {
                    when (val answer = uploading.send(chunkRequest(sid, uid, offset, data), StagedOffset.serializer())) {
                        is ApiResponse.Success -> answer.body.offset.toLong()
                        // 409 and 499 both carry the server's size: the offset to resume from.
                        is ApiResponse.Refused -> if (answer.status == 409 || answer.status == 499) {
                            answer.body.offsetOrNull() ?: return abandon(answer.pollFailure())
                        } else return abandon(answer.pollFailure())
                        else -> return abandon(PollFailure.Unreachable(IOException("chunk answered ${answer::class.simpleName}")))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (cause: Exception) {
                    // The socket died or the answer would not decode; what landed is
                    // fsynced server-side. If the list will not say how much, retry
                    // from [sent]: a 409 self-heals the offset, and [stuck] bounds it.
                    serverOffset(sid, uid) ?: sent
                }
                if (resume < 0) {
                    return abandon(PollFailure.Unreachable(IOException("server holds $resume")))
                }
                if (resume <= lastResume) {
                    if (++stuck >= MAX_STUCK) return abandon(PollFailure.Unreachable(IOException("chunk at $sent never landed")))
                } else stuck = 0
                lastResume = resume
                offset = resume
                onProgress(offset, total)
            }
        } finally {
            runCatching { input?.close() }
        }
        // A lost response may follow a delivery that already consumed the part: a
        // second complete then answers with the body, or 404 when the first landed.
        var completeAttempts = 0
        var done: ApiResponse<Delivered>? = null
        while (done == null) {
            try {
                done = uploading.send(
                    Request.Builder().url(route(sid, Staged, uid, Complete)).post(RequestBody.EMPTY).build(),
                    Delivered.serializer(),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (cause: Exception) {
                if (++completeAttempts >= MAX_COMPLETE_ATTEMPTS) {
                    // Both answers were lost: a part the list no longer holds was delivered.
                    if (stagedGone(sid, uid) == true) return Poll<Delivered>()
                    cancelStaged(sid, uid)
                    return Poll(failure = PollFailure.Unreachable(cause))
                }
            }
        }
        return when (done) {
            is ApiResponse.Success -> Poll(done.body)
            is ApiResponse.Refused -> if (completeAttempts > 0 && done.status == 404) {
                // Delivered by the first complete; only its body was lost.
                Poll<Delivered>()
            } else {
                cancelStaged(sid, uid)
                Poll(failure = done.pollFailure())
            }
            else -> {
                cancelStaged(sid, uid)
                Poll(failure = PollFailure.Unreachable(IOException("complete answered ${done::class.simpleName}")))
            }
        }
    }

    /** Cancels a staged upload before its TTL; the only early death a staged part has. */
    suspend fun cancelStaged(sid: String, uploadId: String): Poll<StagedCancelled> =
        once { api.send(Request.Builder().url(route(sid, Staged, uploadId)).delete().build(), StagedCancelled.serializer()) }

    /** True when the staged list confirms [uploadId] is gone, false when it holds it, null when the list will not say. */
    private suspend fun stagedGone(sid: String, uploadId: String): Boolean? {
        val answer = try {
            uploading.send(Request.Builder().url(route(sid, Staged)).build(), StagedList.serializer())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Exception) {
            return null
        }
        return when (answer) {
            is ApiResponse.Success -> answer.body.staged.none { it.uploadId == uploadId }
            else -> null
        }
    }

    /** The server's landed size for [uploadId], or null when the list will not say. */
    private suspend fun serverOffset(sid: String, uploadId: String): Long? {
        val answer = try {
            uploading.send(Request.Builder().url(route(sid, Staged)).build(), StagedList.serializer())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Exception) {
            return null
        }
        return when (answer) {
            is ApiResponse.Success -> answer.body.staged.firstOrNull { it.uploadId == uploadId }?.propertySize?.toLong()
            else -> null
        }
    }

    private fun chunkRequest(sid: String, uploadId: String, offset: Long, data: ByteArray) =
        Request.Builder()
            .url(route(sid, Staged, uploadId, ChunkRoute).newBuilder().addQueryParameter(Offset, offset.toString()).build())
            .put(data.toRequestBody(OCTET))
            .build()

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

    /** The queue and the installed ledgers, revalidating per status filter. */
    suspend fun learnings(status: Learning.Status? = null): Poll<Learnings> {
        val held = learningHeld.computeIfAbsent(status?.value ?: "") { Held() }
        return once(held.body) {
            api.send(
                held.revalidating(Request.Builder().url(learningsUrl(status))).build(),
                Learnings.serializer(),
            ).also { held.remember(it) }
        }
    }

    /** Installs proposals into the library; a [host] retargets every id in the batch. */
    suspend fun acceptLearnings(ids: List<String>, host: String? = null): Poll<LearningWrite> =
        write(
            learningsRoot().newBuilder().addPathSegment(AcceptRoute).build(),
            apiJson.encodeToString(
                LearningsAcceptBody.serializer(),
                LearningsAcceptBody(ids, host?.takeIf(String::isNotBlank)),
            ),
            LearningWrite.serializer(),
        )

    /** Refuses proposals; the rows stay decided. */
    suspend fun rejectLearnings(ids: List<String>): Poll<LearningWrite> =
        write(
            learningsRoot().newBuilder().addPathSegment(RejectRoute).build(),
            apiJson.encodeToString(LearningsBody.serializer(), LearningsBody(ids)),
            LearningWrite.serializer(),
        )

    /** Puts decided rows back to pending. */
    suspend fun restoreLearnings(ids: List<String>): Poll<LearningWrite> =
        write(
            learningsRoot().newBuilder().addPathSegment(RestoreRoute).build(),
            apiJson.encodeToString(LearningsBody.serializer(), LearningsBody(ids)),
            LearningWrite.serializer(),
        )

    /** Drops one installed fact; its queue row is marked rejected. */
    suspend fun pruneInstalled(host: String, learningId: String): Poll<LearningFile> = once {
        api.send(
            Request.Builder().url(
                learningsRoot().newBuilder()
                    .addPathSegment(InstalledRoute).addPathSegment(host).addPathSegment(learningId).build(),
            ).delete().build(),
            LearningFile.serializer(),
        )
    }

    private fun learningsUrl(status: Learning.Status?): HttpUrl =
        learningsRoot().newBuilder().apply {
            status?.let { addQueryParameter(StatusQuery, it.value) }
        }.build()

    private fun learningsRoot() = requireNotNull(base.resolve(LearningsPath)) { "servitor base must be absolute: $base" }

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
            modelHeld.remove(sid)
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

    private fun capabilitiesUrl() = requireNotNull(base.resolve(CapabilitiesPath)) { "servitor base must be absolute: $base" }

    private fun presetsUrl() = requireNotNull(base.resolve(Presets)) { "servitor base must be absolute: $base" }
}

/** A byte source for an upload: reopened at the server's offset after a dropped chunk. */
interface UploadSource {
    /** Reported total bytes, or null when the source will not say; progress only, never the end. */
    val size: Long?

    /** Drops any grant held for the source once the upload is delivered or cleared. */
    fun release() {}

    /** A stream positioned at [offset], skipping forward from the start. */
    suspend fun openAt(offset: Long): InputStream
}

/** Up to [ChunkBytes] from [input], fewer only at EOF. */
private fun readUpTo(input: InputStream): ByteArray {
    val buffer = ByteArray(ChunkBytes)
    var filled = 0
    while (filled < buffer.size) {
        val read = input.read(buffer, filled, buffer.size - filled)
        if (read < 0) break
        filled += read
    }
    return buffer.copyOf(filled)
}

private fun ApiResponse.Refused.pollFailure(): PollFailure =
    PollFailure.Refused(status, (reason as? JsonPrimitive)?.content)

/** The `offset` a 409/499 body carries, or null when it does not. */
private fun JsonElement?.offsetOrNull(): Long? =
    ((this as? JsonObject)?.get(Offset) as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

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

/** Idle bounds for an upload over a metered link: a chunk in flight may stall, not hang forever. */
private const val UPLOADING_SEC = 300L

/** One chunk: large enough to amortise a request, small enough to resume cheaply. */
private const val ChunkBytes = 1024 * 1024

/** Consecutive chunks that land nothing before the upload gives up. */
private const val MAX_STUCK = 5

/** Complete attempts before a lost response is given up as unreachable. */
private const val MAX_COMPLETE_ATTEMPTS = 2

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
private const val CapabilitiesPath = "api/v1/capabilities"
private const val LearningsPath = "api/v1/learnings"
private const val StatusQuery = "status"
private const val AcceptRoute = "accept"
private const val RejectRoute = "reject"
private const val RestoreRoute = "restore"
private const val InstalledRoute = "installed"
private const val Presets = "api/v1/presets"
private const val CapabilitiesRoute = "capabilities"
private const val BrowserRoute = "browser"
private const val Resize = "resize"
private const val Stop = "stop"
private const val Wipe = "wipe"
private const val Handoff = "handoff"
private const val Watch = "watch"
private const val Frame = "frame"
private const val Ws = "ws"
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
private const val NameRoute = "name"
private const val ModelsRoute = "models"
private const val ModelRoute = "model"
private const val StableRoute = "stable"
private const val DialogsRoute = "dialogs"
private const val Answer = "answer"
private const val Staged = "staged"
private const val ChunkRoute = "chunk"
private const val Complete = "complete"
private const val Name = "name"
private const val Offset = "offset"
private val JSON = "application/json".toMediaType()
private val OCTET = "application/octet-stream".toMediaType()
