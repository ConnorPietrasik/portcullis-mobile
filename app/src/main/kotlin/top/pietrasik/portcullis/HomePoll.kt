package top.pietrasik.portcullis

import androidx.annotation.StringRes
import top.pietrasik.portcullis.core.network.PollCadence
import top.pietrasik.portcullis.core.ui.PollEndpoint

/** Home-only polls; the GPU pane polls are PanelPoll entries. */
enum class HomePoll(
    override val key: String,
    @StringRes val label: Int,
    override val default: PollCadence,
) : PollEndpoint {

    /** LAN verdict. Metered figure is slow: the address cannot answer away from home. */
    Verdict("home.verdict", R.string.home_poll_verdict, PollCadence(2_000L, 60_000L)),
}
