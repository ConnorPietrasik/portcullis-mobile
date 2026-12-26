package top.pietrasik.portcullis.feature.panel

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.ApiResponse
import top.pietrasik.portcullis.core.network.Held
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.core.network.once
import top.pietrasik.portcullis.core.network.poll
import top.pietrasik.portcullis.feature.panel.models.ActionBody
import top.pietrasik.portcullis.feature.panel.models.ActionResult
import top.pietrasik.portcullis.feature.panel.models.Actions
import top.pietrasik.portcullis.feature.panel.models.ContainerAction
import top.pietrasik.portcullis.feature.panel.models.Containers
import top.pietrasik.portcullis.feature.panel.models.GenAutotagResults
import top.pietrasik.portcullis.feature.panel.models.GenBatchBody
import top.pietrasik.portcullis.feature.panel.models.GenBatchResults
import top.pietrasik.portcullis.feature.panel.models.GenCounts
import top.pietrasik.portcullis.feature.panel.models.GenJob
import top.pietrasik.portcullis.feature.panel.models.GenJobBody
import top.pietrasik.portcullis.feature.panel.models.GenOverview
import top.pietrasik.portcullis.feature.panel.models.GenPage
import top.pietrasik.portcullis.feature.panel.models.GenSaveBody
import top.pietrasik.portcullis.feature.panel.models.GenSavedResults
import top.pietrasik.portcullis.feature.panel.models.GenSettingsSaved
import top.pietrasik.portcullis.feature.panel.models.GenSweepBody
import top.pietrasik.portcullis.feature.panel.models.GenSweepResults
import top.pietrasik.portcullis.feature.panel.models.GenTaggedResults
import top.pietrasik.portcullis.feature.panel.models.GenTagsBody
import top.pietrasik.portcullis.feature.panel.models.GpuAssignBody
import top.pietrasik.portcullis.feature.panel.models.GpuAutostartBody
import top.pietrasik.portcullis.feature.panel.models.GpuPool
import top.pietrasik.portcullis.feature.panel.models.GpuReserveBody
import top.pietrasik.portcullis.feature.panel.models.GpuServiceBody
import top.pietrasik.portcullis.feature.panel.models.GpuUnreserveBody
import top.pietrasik.portcullis.feature.panel.models.LlmSettings
import top.pietrasik.portcullis.feature.panel.models.Metrics
import top.pietrasik.portcullis.feature.panel.models.Procs
import top.pietrasik.portcullis.feature.panel.models.StackServices
import top.pietrasik.portcullis.feature.panel.models.UpdatePreview
import top.pietrasik.portcullis.feature.panel.models.UpdateReport
import java.io.OutputStream
import java.net.URLEncoder
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * The panel's endpoints: what the web pages poll, and the calls that change the server.
 *
 * The requests are hand-written rather than generated because the generated `ApiClient` routes a
 * 304 into its error branch. Only the two gen routes revalidate; the rest have no etag to hand back.
 */
class PanelApi(private val api: ApiClient, base: HttpUrl) {

    private val base = base.toString().let { if (it.endsWith("/")) it else "$it/" }.toHttpUrl()

    /**
     * The calls that outlast a poll's — the mutations and a download — on a client that will wait
     * them out.
     *
     * panel-do budgets 60s for a container verb and 5 minutes for a service, and panel-api clamps
     * each subprocess to `min(timeout_sec + 10, 660)` seconds — so the ten seconds OkHttp defaults
     * to would abandon a start that is still running. A full-size artifact on a metered link is the
     * other one. [ApiClient.withReadTimeout] shares the connection pool, the cookie jar and the DNS
     * override, so this is still one client.
     */
    private val writes = api.withReadTimeout(Duration.ofSeconds(ACTION_TIMEOUT_SEC))

    /**
     * What each route last answered with; an entry holds nothing until its first success.
     *
     * A poll resumes on whichever dispatcher its collector runs on, so the entries are concurrent
     * rather than confined to one thread by luck.
     */
    private val held = ConcurrentHashMap<String, Held<Any>>()

    @Suppress("UNCHECKED_CAST") // The route is the key the body was stored under.
    private fun <T> cached(key: String): T? = held[key]?.body as T?

    /** GPU, CPU, memory, disks, network and sensors. The fastest poll on the screen. */
    fun metrics(intervalMillis: Long = METRICS_MS): Flow<Poll<Metrics>> =
        poll(intervalMillis, cached<Metrics>("metrics")) { send("metrics", Metrics.serializer()) }

    /**
     * The GPU pool: which service holds each card *now*, and the instances that could.
     *
     * Not the same question as [metrics]'s `reserved_for`, which is the ledger's allocation and
     * outlives a service that has been stopped.
     */
    fun gpus(intervalMillis: Long = GLANCE_MS): Flow<Poll<GpuPool>> =
        poll(intervalMillis, cached<GpuPool>("gpus")) { send("gpus", GpuPool.serializer()) }

    /** The last update run and what it did, newest first. */
    fun update(intervalMillis: Long = UPDATE_MS): Flow<Poll<UpdateReport>> =
        poll(intervalMillis, cached<UpdateReport>("update")) { send("update", UpdateReport.serializer()) }

    /** What the repo would move to. Expensive to compute, so the slowest poll. */
    fun updatePreview(intervalMillis: Long = PREVIEW_MS): Flow<Poll<UpdatePreview>> =
        poll(intervalMillis, cached<UpdatePreview>("update/preview")) { send("update/preview", UpdatePreview.serializer()) }

    fun containers(intervalMillis: Long = CONTAINERS_MS): Flow<Poll<Containers>> =
        poll(intervalMillis, cached<Containers>("containers")) { send("containers", Containers.serializer()) }

    /**
     * What the deployed compose defines, whether or not a container is up for it.
     *
     * The slowest poll here: the set only moves when the stack is deployed.
     */
    fun stackServices(intervalMillis: Long = STACK_SERVICES_MS): Flow<Poll<StackServices>> =
        poll(intervalMillis, cached<StackServices>("stack-services")) { send("stack-services", StackServices.serializer()) }

    fun llmSettings(intervalMillis: Long = LLM_MS): Flow<Poll<LlmSettings>> =
        poll(intervalMillis, cached<LlmSettings>("settings/llm")) { send("settings/llm", LlmSettings.serializer()) }

    /** A process list nobody reads while they are not looking at it, so nothing polls it here. */
    fun procs(intervalMillis: Long = PROCS_MS): Flow<Poll<Procs>> =
        poll(intervalMillis, cached<Procs>("procs")) { send("procs", Procs.serializer()) }

    /**
     * The gen overview: the slots, the settings and the in-flight set. Revalidates by etag, so an
     * idle tick costs headers and a 304 leaves the body on screen standing.
     */
    fun gen(intervalMillis: Long = GEN_MS): Flow<Poll<GenOverview>> =
        poll(intervalMillis, cached<GenOverview>("gen")) { send("gen", GenOverview.serializer(), revalidate = true) }

    /**
     * One window of the job history, newest first, through [filter], a recency window, a page of the
     * walk backwards and a search.
     *
     * [since] is an instant in epoch seconds and 0 for no window; [cursor] is the previous page's
     * `next` and 0 for the newest page; [q] is the route's own query language, where a bare word is a
     * tag and quotes reach the record's text. All of it is part of the cache key, so each question
     * keeps its own body and its own etag, and a page read again costs headers rather than bytes.
     */
    fun genJobs(
        filter: GenFilter,
        since: Long,
        limit: Int = JOB_PAGE,
        cursor: Int = 0,
        q: String = "",
        intervalMillis: Long = GEN_MS,
    ): Flow<Poll<GenPage>> {
        val window = since.takeIf { it > 0 }?.let { "&since=$it" }.orEmpty()
        val page = cursor.takeIf { it > 0 }?.let { "&cursor=$it" }.orEmpty()
        // Both default on the route, so the newest page and an empty search stay the key they were.
        val search = q.takeIf(String::isNotBlank)?.let { "&q=${escape(it)}" }.orEmpty()
        val key = "gen/jobs?limit=$limit&filter=${filter.slug}$window$page$search"
        return poll(intervalMillis, cached<GenPage>(key)) { send(key, GenPage.serializer(), revalidate = true) }
    }

    /**
     * One record in full, by id.
     *
     * The page's cards are a projection of the record: the prompt clipped, and the enhanced rewrites
     * left off entirely, because those are the fields that would re-send the whole page on every
     * tick. Anything that has to show what a picture was asked for reads it from here.
     *
     * Nothing is held for it: the route is no-cache, since a record can be deleted under a copy of
     * it, so there is no etag to hand back.
     */
    suspend fun genJob(id: String): Poll<GenJob> = once { send("gen/jobs/$id", GenJob.serializer(), cache = false) }

    /** A stored file's root-relative path — `/gen/job-7-thumb.webp` — on the panel's host. */
    fun mediaUrl(path: String): String = base.newBuilder().encodedPath(path).build().toString()

    /**
     * A stored file's bytes into [to], which stays the caller's to close.
     *
     * [path] is the record's own `url` rather than the thumb stored beside it, so what arrives is the
     * artifact the gallery has only ever shown small.
     */
    suspend fun downloadGenFile(path: String, to: OutputStream): Poll<Unit> =
        once { writes.copyTo(Request.Builder().url(mediaUrl(path)).build(), to) }

    /**
     * The selection's artifacts as one ZIP into [to], with a prompts.txt manifest beside them.
     *
     * A file already gone from the server's disk is skipped rather than stopping the pack; a
     * selection with nothing left to pack answers 404.
     */
    suspend fun archiveGenJobs(ids: List<String>, to: OutputStream): Poll<Unit> =
        once {
            val body = apiJson.encodeToString(GenBatchBody.serializer(), GenBatchBody(ids)).toRequestBody(JSON)
            val request = Request.Builder()
                .url(requireNotNull(base.resolve("gen/jobs/archive")) { "panel base must be absolute: $base" })
                .method("POST", body)
                .build()
            writes.copyTo(request, to)
        }

    // ───────────────────────────── the ones that change something ─────────────────────────────

    /**
     * panel-do's registry, which is the only thing that says an action asks before it runs.
     *
     * As slow as [STACK_SERVICES_MS]: the registry moves only when panel-do does.
     */
    fun actions(intervalMillis: Long = STACK_SERVICES_MS): Flow<Poll<Actions>> =
        poll(intervalMillis, cached<Actions>("actions")) { send("actions", Actions.serializer()) }

    /**
     * A container verb, one of `start`, `stop` or `restart`.
     *
     * A refusal is a 502 carrying panel-do's last stderr line, or a 504 when the verb ran out of
     * time — the action itself ran, and failed.
     */
    suspend fun containerAction(cid: String, verb: String): Poll<ContainerAction> =
        post("containers/$cid/$verb", null, ContainerAction.serializer())

    /**
     * A panel-do action by name, with its arguments.
     *
     * A non-zero exit is a 200 whose `ok` is false and whose `stderr` says why: only the spawn
     * failing, or timing out, is a refusal.
     */
    suspend fun runAction(name: String, vararg args: String): Poll<ActionResult> =
        post("action/$name", apiJson.encodeToString(ActionBody(args.toList())), ActionResult.serializer())

    /** The cards [service] runs on, as `"0,1"` — or `"auto"`, the default, which leaves the choice to the pool. */
    suspend fun gpuAssign(service: String, cards: String = "auto"): Poll<GpuPool> =
        post("gpus/assign", apiJson.encodeToString(GpuAssignBody(service, cards)), GpuPool.serializer())

    /**
     * Brings a GPU instance up through the pool rather than through the container API: its env is
     * fixed at creation, so a raw start would resurrect cards another instance now owns.
     */
    suspend fun gpuStart(service: String): Poll<GpuPool> =
        post("gpus/start", apiJson.encodeToString(GpuServiceBody(service)), GpuPool.serializer())

    /** Stops a GPU instance, keeping the container and releasing its cards. */
    suspend fun gpuStop(service: String): Poll<GpuPool> =
        post("gpus/stop", apiJson.encodeToString(GpuServiceBody(service)), GpuPool.serializer())

    /** Adds or drops [service] from the instances started at boot. */
    suspend fun gpuAutostart(service: String, enabled: Boolean): Poll<GpuPool> =
        post("gpus/autostart", apiJson.encodeToString(GpuAutostartBody(service, enabled)), GpuPool.serializer())

    /** Dedicates a card to [service], so the auto-grab never hands it out. */
    suspend fun gpuReserve(card: Int, service: String): Poll<GpuPool> =
        post("gpus/reserve", apiJson.encodeToString(GpuReserveBody(card, service)), GpuPool.serializer())

    /** Gives a reservation back to the pool. */
    suspend fun gpuUnreserve(card: Int): Poll<GpuPool> =
        post("gpus/unreserve", apiJson.encodeToString(GpuUnreserveBody(card)), GpuPool.serializer())

    /**
     * Queues a job, and answers with the record as the server has just made it — which is how the
     * composer names what it queued. The queue picks the job up on its own tick.
     */
    suspend fun createGenJob(body: GenJobBody): Poll<GenJob> =
        post("gen/jobs", apiJson.encodeToString(GenJobBody.serializer(), body), GenJob.serializer())

    /**
     * The same ask to every image model the slots host, [GenSweepBody.shots] samples each.
     *
     * The answer is a row per (model, shot): a model the door refuses carries its own
     * `error` there, and only a sweep that queued nothing at all answers 400.
     */
    suspend fun sweep(body: GenSweepBody): Poll<GenSweepResults> =
        post("gen/sweep", apiJson.encodeToString(GenSweepBody.serializer(), body), GenSweepResults.serializer())

    /**
     * Pins or unpins [ids] for the gallery: a saved record is spared the store's count trim and the
     * age GC, so it is the one thing that keeps a picture.
     */
    suspend fun saveGenJobs(ids: List<String>, saved: Boolean): Poll<GenSavedResults> =
        post(
            "gen/jobs/save",
            apiJson.encodeToString(GenSaveBody.serializer(), GenSaveBody(ids, saved)),
            GenSavedResults.serializer(),
        )

    /**
     * Adds and removes tag names across [ids]. Removing a name a job does not carry is a no-op per
     * id rather than a refusal, so a stale chip's ✕ still answers.
     */
    suspend fun tagGenJobs(ids: List<String>, add: List<String>, remove: List<String>): Poll<GenTaggedResults> =
        post(
            "gen/jobs/tags",
            apiJson.encodeToString(GenTagsBody.serializer(), GenTagsBody(ids, add, remove)),
            GenTaggedResults.serializer(),
        )

    /**
     * Marks [ids] for the auto-tag post-pass — the only way a picture that is already finished ever
     * gets tagged, and how a `done` one is tagged again.
     */
    suspend fun autotagGenJobs(ids: List<String>): Poll<GenAutotagResults> =
        post("gen/jobs/autotag", apiJson.encodeToString(GenBatchBody.serializer(), GenBatchBody(ids)), GenAutotagResults.serializer())

    /**
     * Cancels or deletes [ids] — the one path every id goes through.
     *
     * A job in flight is marked canceled and stays as history; a finished one loses its record and
     * its files. The answer says which happened per id, so a stale control still answers.
     */
    suspend fun removeGenJobs(ids: List<String>): Poll<GenBatchResults> =
        post(
            "gen/jobs/remove",
            apiJson.encodeToString(GenBatchBody.serializer(), GenBatchBody(ids)),
            GenBatchResults.serializer(),
        )

    /**
     * The gen settings, changed.
     *
     * A PATCH merges the body into the stored document at every depth, where a null deletes a key,
     * and validates the whole merged result before writing any of it — so a patch that would leave
     * the settings inconsistent applies nothing.
     */
    suspend fun patchGenSettings(patch: JsonElement): Poll<GenSettingsSaved> =
        patch("gen/settings", apiJson.encodeToString(JsonElement.serializer(), patch), GenSettingsSaved.serializer())

    /**
     * [key] is the route as it goes on the wire, query included, and names the [held] entry.
     *
     * [revalidate] sends the etag that entry already holds, and [cache] false neither reads nor
     * writes it — for a call whose answer must never stand in for the next one's.
     */
    private suspend fun <T : Any> send(
        key: String,
        decode: KSerializer<T>,
        revalidate: Boolean = false,
        cache: Boolean = true,
    ): ApiResponse<T> {
        val url = requireNotNull(base.resolve(key)) { "panel base must be absolute: $base" }
        // A route that does neither gets no entry, or a key carrying a server-minted id would stay in
        // the map for the life of the process.
        val entry = if (revalidate || cache) held.computeIfAbsent(key) { Held() } else null
        val request = Request.Builder().url(url).also { if (revalidate) entry?.revalidating(it) }.build()
        return api.send(request, decode).also { if (cache) entry?.remember(it) }
    }

    /** A POST, encoded as JSON when the route takes a body and left empty when it does not. */
    private suspend fun <T> post(path: String, json: String?, decode: KSerializer<T>): Poll<T> =
        write("POST", path, json, decode)

    /** A PATCH of a document the server merges rather than replaces. */
    private suspend fun <T> patch(path: String, json: String, decode: KSerializer<T>): Poll<T> =
        write("PATCH", path, json, decode)

    private suspend fun <T> write(method: String, path: String, json: String?, decode: KSerializer<T>): Poll<T> {
        val url = requireNotNull(base.resolve(path)) { "panel base must be absolute: $base" }
        val body = json?.toRequestBody(JSON) ?: RequestBody.EMPTY
        return once { writes.send(Request.Builder().url(url).method(method, body).build(), decode) }
    }

    companion object {
        // The web Overview's floors, which a phone on a metered link has no reason to beat.
        const val METRICS_MS = 2_000L
        const val CONTAINERS_MS = 4_000L
        const val PROCS_MS = 3_000L
        const val LLM_MS = 3_000L
        /**
         * Who holds a card changes when a service starts or stops, and the home screen is looked at
         * on the way past: neither is a two-second event.
         */
        const val GLANCE_MS = 5_000L
        /** Cheap to re-check: a 304 is what an unchanged overview answers with. */
        const val GEN_MS = 5_000L
        const val UPDATE_MS = 10_000L
        const val PREVIEW_MS = 30_000L
        const val STACK_SERVICES_MS = 60_000L

        /** How many records one window of the history carries. A phone scrolls, so it takes more than a screenful. */
        const val JOB_PAGE = 50

        /**
         * A screen that reads the fleet to offer its pickers — settings, the composer — is not on the
         * gallery's five seconds: the fleet moves when the stack is deployed.
         */
        const val FLEET_MS = 60_000L

        /** Past panel-api's clamp of 660 seconds on an action's subprocess. */
        const val ACTION_TIMEOUT_SEC = 700L
    }
}

/** Which of the history a window shows. The wire value is the name. */
enum class GenFilter {
    All,
    Active,
    Image,
    Edit,
    Video,
    Failed,
    Saved,
    ;

    /** The value the route's `filter` takes. */
    val slug: String get() = name.lowercase()

    fun count(counts: GenCounts): Int = when (this) {
        All -> counts.all
        Active -> counts.active
        Image -> counts.image
        Edit -> counts.edit
        Video -> counts.video
        Failed -> counts.failed
        Saved -> counts.saved
    }
}

/**
 * A search escaped for a query string: the query language's own characters — `"`, `|`, `&`, `(`, `)`
 * and the spaces between terms — are the ones a query string cannot carry raw.
 */
private fun escape(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

private val JSON = "application/json".toMediaType()
