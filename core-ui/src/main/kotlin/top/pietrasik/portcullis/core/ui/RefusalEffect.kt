package top.pietrasik.portcullis.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/** A dropped session is not something a retry fixes, so the caller leaves rather than showing a screen that can only say so. */
@Composable
fun RefusalEffect(sessionGone: Boolean, onSessionGone: () -> Unit) {
    LaunchedEffect(sessionGone) {
        if (sessionGone) onSessionGone()
    }
}
