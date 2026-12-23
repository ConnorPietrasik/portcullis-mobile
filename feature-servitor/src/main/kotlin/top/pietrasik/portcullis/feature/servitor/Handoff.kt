package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** The globe's state: a waiting handoff outranks the browser's up/down. */
internal enum class BrowserMarkState { Off, Up, Handoff }

internal fun browserMarkState(handoff: String?, up: Boolean): BrowserMarkState = when {
    handoff != null -> BrowserMarkState.Handoff
    up -> BrowserMarkState.Up
    else -> BrowserMarkState.Off
}

/** The browser mark in the session title: grey off, blue on, red while a handoff waits. Tapping opens the browser page. */
@Composable
internal fun BrowserMark(up: Boolean, handoff: String?, onClick: () -> Unit) {
    val tint = when (browserMarkState(handoff, up)) {
        BrowserMarkState.Handoff -> MaterialTheme.colorScheme.error
        BrowserMarkState.Up -> BrowserUp
        BrowserMarkState.Off -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    IconButton(onClick = onClick) {
        Icon(
            painterResource(R.drawable.ic_globe),
            contentDescription = handoff?.let { stringResource(R.string.servitor_handoff, it) }
                ?: stringResource(R.string.servitor_browser),
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
    }
}

private val BrowserUp = Color(0xFF4A90D9)

/** The handoff flag as a badge: a globe in [tint]. The note rides as the content description. */
@Composable
internal fun HandoffBadge(
    note: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.error,
) {
    Icon(
        painterResource(R.drawable.ic_globe),
        contentDescription = stringResource(R.string.servitor_handoff, note),
        tint = tint,
        modifier = modifier.size(24.dp),
    )
}
