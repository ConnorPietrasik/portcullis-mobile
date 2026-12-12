package top.pietrasik.portcullis.feature.panel

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.ApiResponse
import top.pietrasik.portcullis.feature.panel.models.Containers
import top.pietrasik.portcullis.feature.panel.models.LlmSettings
import top.pietrasik.portcullis.feature.panel.models.Metrics
import top.pietrasik.portcullis.feature.panel.models.Procs
import top.pietrasik.portcullis.feature.panel.models.UpdatePreview
import top.pietrasik.portcullis.feature.panel.models.UpdateReport

/**
 * The read-only overview: the six endpoints the panel's own Overview page polls, and nothing that
 * changes the server.
 *
 * The requests are hand-written rather than generated because the generated `ApiClient` routes a
 * 304 into its error branch — see PLAN.md. None of these six revalidates: the ETag/304 support in
 * the spec is on the gen endpoints, so there is no etag to hand back here.
 */
class PanelApi(private val api: ApiClient, base: HttpUrl) {

    private val base = base.toString().let { if (it.endsWith("/")) it else "$it/" }.toHttpUrl()

    /** GPU, CPU, memory, disks, network and sensors. The fastest poll on the screen. */
    fun metrics(): Flow<Poll<Metrics>> = poll(METRICS_MS) { send("metrics", Metrics.serializer()) }

    /** The last update run and what it did, newest first. */
    fun update(): Flow<Poll<UpdateReport>> = poll(UPDATE_MS) { send("update", UpdateReport.serializer()) }

    /** What the repo would move to. Expensive to compute, so the slowest poll. */
    fun updatePreview(): Flow<Poll<UpdatePreview>> = poll(PREVIEW_MS) { send("update/preview", UpdatePreview.serializer()) }

    fun containers(): Flow<Poll<Containers>> = poll(CONTAINERS_MS) { send("containers", Containers.serializer()) }

    fun llmSettings(): Flow<Poll<LlmSettings>> = poll(LLM_MS) { send("settings/llm", LlmSettings.serializer()) }

    /** A process list nobody reads while they are not looking at it, so nothing polls it here. */
    fun procs(): Flow<Poll<Procs>> = poll(PROCS_MS) { send("procs", Procs.serializer()) }

    private suspend fun <T> send(path: String, decode: KSerializer<T>): ApiResponse<T> {
        val url = requireNotNull(base.resolve(path)) { "panel base must be absolute: $base" }
        return api.send(Request.Builder().url(url).build(), decode)
    }

    companion object {
        // The web Overview's floors, which a phone on a metered link has no reason to beat.
        const val METRICS_MS = 2_000L
        const val CONTAINERS_MS = 4_000L
        const val PROCS_MS = 3_000L
        const val LLM_MS = 3_000L
        const val UPDATE_MS = 10_000L
        const val PREVIEW_MS = 30_000L
    }
}
