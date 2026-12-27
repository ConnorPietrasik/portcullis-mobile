package top.pietrasik.portcullis.feature.servitor

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.feature.servitor.models.Disposition

/** One [Send] per session, so leaving and returning does not restart a send. */
class Sends {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val bySid = mutableMapOf<String, Send>()

    fun forSid(sid: String): Send = bySid.getOrPut(sid) { Send(scope) }

    /** Drops a released session's send. A send already running lands, and reports to nobody. */
    fun forget(sid: String) {
        bySid.remove(sid)?.forget()
    }
}

/**
 * A write on a scope nothing cancels: the user asked for the message to be sent, and navigating
 * away is not a reason to drop it. One send at a time per session, and the flag outlives the
 * screen, so reopening a session while its send is still running cannot start a second one.
 */
class Send(private val scope: CoroutineScope) {

    private val _sending = mutableStateOf(false)

    /** True while the write is in flight, wherever the screen that started it is now. */
    val sending: State<Boolean> = _sending

    private var forgotten = false

    /** Starts a send, or returns false when one is already running or the session is forgotten. */
    fun send(
        api: ServitorApi,
        sid: String,
        queue: Boolean,
        running: Boolean,
        text: String,
        onAnswer: (Poll<Disposition>) -> Unit,
    ): Boolean {
        if (_sending.value || forgotten) return false
        _sending.value = true
        scope.launch {
            try {
                val answer = when {
                    queue -> api.followUp(sid, text)
                    running -> api.steer(sid, text)
                    else -> api.prompt(sid, text)
                }
                if (!forgotten) onAnswer(answer)
            } finally {
                _sending.value = false
            }
        }
        return true
    }

    /** A released session has no screen left to report to. */
    fun forget() {
        forgotten = true
    }
}
