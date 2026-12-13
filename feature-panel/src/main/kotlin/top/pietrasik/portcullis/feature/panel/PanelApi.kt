package top.pietrasik.portcullis.feature.panel

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.ApiResponse
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.panel.models.ActionBody
import top.pietrasik.portcullis.feature.panel.models.ActionResult
import top.pietrasik.portcullis.feature.panel.models.Actions
import top.pietrasik.portcullis.feature.panel.models.ContainerAction
import top.pietrasik.portcullis.feature.panel.models.Containers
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
import java.time.Duration

/**
 * The panel's endpoints: what the web pages poll, and the calls that change the server.
 *
 * The requests are hand-written rather than generated because the generated `ApiClient` routes a
 * 304 into its error branch. None of these revalidates: the ETag/304 support in
 * the spec is on the gen endpoints, so there is no etag to hand back here.
 */
class PanelApi(private val api: ApiClient, base: HttpUrl) {

    private val base = base.toString().let { if (it.endsWith("/")) it else "$it/" }.toHttpUrl()

    /**
     * The mutations, on a client that will wait them out.
     *
     * panel-do budgets 60s for a container verb and 5 minutes for a service, and panel-api clamps
     * each subprocess to `min(timeout_sec + 10, 660)` seconds — so the ten seconds OkHttp defaults
     * to would abandon a start that is still running. [ApiClient.withReadTimeout] shares the
     * connection pool, the cookie jar and the DNS override, so this is still one client.
     */
    private val writes = api.withReadTimeout(Duration.ofSeconds(ACTION_TIMEOUT_SEC))

    /** GPU, CPU, memory, disks, network and sensors. The fastest poll on the screen. */
    fun metrics(intervalMillis: Long = METRICS_MS): Flow<Poll<Metrics>> =
        poll(intervalMillis) { send("metrics", Metrics.serializer()) }

    /**
     * The GPU pool: which service holds each card *now*, and the instances that could.
     *
     * Not the same question as [metrics]'s `reserved_for`, which is the ledger's allocation and
     * outlives a service that has been stopped.
     */
    fun gpus(intervalMillis: Long = GLANCE_MS): Flow<Poll<GpuPool>> =
        poll(intervalMillis) { send("gpus", GpuPool.serializer()) }

    /** The last update run and what it did, newest first. */
    fun update(): Flow<Poll<UpdateReport>> = poll(UPDATE_MS) { send("update", UpdateReport.serializer()) }

    /** What the repo would move to. Expensive to compute, so the slowest poll. */
    fun updatePreview(): Flow<Poll<UpdatePreview>> = poll(PREVIEW_MS) { send("update/preview", UpdatePreview.serializer()) }

    fun containers(): Flow<Poll<Containers>> = poll(CONTAINERS_MS) { send("containers", Containers.serializer()) }

    /**
     * What the deployed compose defines, whether or not a container is up for it.
     *
     * The slowest poll here: the set only moves when the stack is deployed.
     */
    fun stackServices(intervalMillis: Long = STACK_SERVICES_MS): Flow<Poll<StackServices>> =
        poll(intervalMillis) { send("stack-services", StackServices.serializer()) }

    fun llmSettings(): Flow<Poll<LlmSettings>> = poll(LLM_MS) { send("settings/llm", LlmSettings.serializer()) }

    /** A process list nobody reads while they are not looking at it, so nothing polls it here. */
    fun procs(): Flow<Poll<Procs>> = poll(PROCS_MS) { send("procs", Procs.serializer()) }

    // ───────────────────────────── the ones that change something ─────────────────────────────

    /**
     * panel-do's registry, which is the only thing that says an action asks before it runs.
     *
     * As slow as [STACK_SERVICES_MS]: the registry moves only when panel-do does.
     */
    fun actions(intervalMillis: Long = STACK_SERVICES_MS): Flow<Poll<Actions>> =
        poll(intervalMillis) { send("actions", Actions.serializer()) }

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

    private suspend fun <T> send(path: String, decode: KSerializer<T>): ApiResponse<T> {
        val url = requireNotNull(base.resolve(path)) { "panel base must be absolute: $base" }
        return api.send(Request.Builder().url(url).build(), decode)
    }

    /** A POST, encoded as JSON when the route takes a body and left empty when it does not. */
    private suspend fun <T> post(path: String, json: String?, decode: KSerializer<T>): Poll<T> {
        val url = requireNotNull(base.resolve(path)) { "panel base must be absolute: $base" }
        val body = json?.toRequestBody(JSON) ?: RequestBody.EMPTY
        return once { writes.send(Request.Builder().url(url).post(body).build(), decode) }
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
        const val UPDATE_MS = 10_000L
        const val PREVIEW_MS = 30_000L
        const val STACK_SERVICES_MS = 60_000L

        /** Past panel-api's clamp of 660 seconds on an action's subprocess. */
        const val ACTION_TIMEOUT_SEC = 700L
    }
}

private val JSON = "application/json".toMediaType()
