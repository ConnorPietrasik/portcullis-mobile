package top.pietrasik.portcullis

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * The one-shot guard for a dropped session: several panes can see the same refusal in one frame,
 * and only the first is allowed to act on it.
 */
@Composable
internal fun rememberSessionGone(onGone: () -> Unit): () -> Unit {
    var gone by rememberSaveable { mutableStateOf(false) }
    val currentOnGone by rememberUpdatedState(onGone)
    return {
        if (!gone) {
            gone = true
            currentOnGone()
        }
    }
}
