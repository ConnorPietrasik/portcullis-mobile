package top.pietrasik.portcullis.feature.panel

import androidx.annotation.StringRes
import top.pietrasik.portcullis.core.network.PollCadence
import top.pietrasik.portcullis.core.ui.PollEndpoint

enum class PollGroup(@StringRes val label: Int) {
    Panel(R.string.poll_group_panel),
    Gen(R.string.poll_group_gen),
}

/** [key] is stored; changing it orphans stored choices. */
enum class PanelPoll(
    override val key: String,
    val group: PollGroup,
    @StringRes val label: Int,
    override val default: PollCadence,
) : PollEndpoint {

    /** `/metrics` on the stats tab. */
    Metrics(
        "panel.metrics",
        PollGroup.Panel,
        R.string.poll_readings,
        PollCadence(PanelApi.METRICS_MS, 15_000L),
    ),

    /** `/metrics` beside the GPU pool. */
    Glance(
        "panel.glance",
        PollGroup.Panel,
        R.string.poll_gpu_readings,
        PollCadence(PanelApi.GLANCE_MS, 30_000L),
    ),

    /** `/gpus`: who holds each card now. */
    Gpus(
        "panel.gpus",
        PollGroup.Panel,
        R.string.poll_gpu_pool,
        PollCadence(PanelApi.GLANCE_MS, 30_000L),
    ),

    Containers(
        "panel.containers",
        PollGroup.Panel,
        R.string.panel_containers,
        PollCadence(PanelApi.CONTAINERS_MS, 30_000L),
    ),

    Procs(
        "panel.procs",
        PollGroup.Panel,
        R.string.panel_procs,
        PollCadence(PanelApi.PROCS_MS, 60_000L),
    ),

    Fleet(
        "panel.fleet",
        PollGroup.Panel,
        R.string.panel_fleet,
        PollCadence(PanelApi.LLM_MS, 60_000L),
    ),

    Update(
        "panel.update",
        PollGroup.Panel,
        R.string.panel_update,
        PollCadence(PanelApi.UPDATE_MS, 120_000L),
    ),

    /** Expensive for the server to compute. */
    Preview(
        "panel.preview",
        PollGroup.Panel,
        R.string.panel_preview,
        PollCadence(PanelApi.PREVIEW_MS, 300_000L),
    ),

    Defined(
        "panel.defined",
        PollGroup.Panel,
        R.string.panel_defined,
        PollCadence(PanelApi.STACK_SERVICES_MS, 300_000L),
    ),

    Actions(
        "panel.actions",
        PollGroup.Panel,
        R.string.poll_actions,
        PollCadence(PanelApi.STACK_SERVICES_MS, 300_000L),
    ),

    /** `/gen`; revalidates by etag. */
    Gen(
        "panel.gen",
        PollGroup.Gen,
        R.string.poll_gen_overview,
        PollCadence(PanelApi.GEN_MS, 15_000L),
    ),

    /** History window; revalidates by etag. */
    GenJobs(
        "panel.gen.jobs",
        PollGroup.Gen,
        R.string.gen_history,
        PollCadence(PanelApi.GEN_MS, 15_000L),
    ),

    /** Overview read by the composer and the settings page. */
    GenFleet(
        "panel.gen.fleet",
        PollGroup.Gen,
        R.string.gen_settings_fleet,
        PollCadence(PanelApi.FLEET_MS, 300_000L),
    ),
}
