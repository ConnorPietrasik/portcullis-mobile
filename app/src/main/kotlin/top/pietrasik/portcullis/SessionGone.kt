package top.pietrasik.portcullis

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The one-shot guard for a dropped session: several panes can see the same refusal in one frame,
 * and only the first is allowed to act on it.
 *
 * [onGone] reports whether the session really went. A refusal it does not confirm is not a dropped
 * session, so the guard lifts and a later refusal can still act on it.
 */
@Composable
internal fun rememberSessionGone(onGone: suspend () -> Boolean): () -> Unit {
    var gone by rememberSaveable { mutableStateOf(false) }
    val currentOnGone by rememberUpdatedState(onGone)
    val scope = rememberCoroutineScope()
    return {
        if (!gone) {
            gone = true
            scope.launch {
                try {
                    if (!currentOnGone()) gone = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A check that throws confirmed nothing, so the guard lifts like a "no".
                    gone = false
                }
            }
        }
    }
}
