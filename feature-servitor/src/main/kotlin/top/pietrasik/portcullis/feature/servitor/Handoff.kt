package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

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
