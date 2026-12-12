package top.pietrasik.portcullis

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.delay
import top.pietrasik.portcullis.core.network.LanOverride
import top.pietrasik.portcullis.core.ui.ScaffoldScreen

/**
 * Reachability and navigation, and nothing else.
 *
 * The panel's own Overview polls six endpoints and would drag the ETag machinery into the first
 * screen on a metered link; stats get their own screen.
 */
@Composable
internal fun HomeScreen(
    lan: LanOverride,
    onOpen: (NavKey) -> Unit,
    onSignOut: () -> Unit,
) {
    // verdict() reads a cache the network callback fills, so polling it costs nothing; the probe
    // itself runs when the network changes, not here.
    var verdict by remember { mutableStateOf(lan.verdict()) }
    LaunchedEffect(Unit) {
        while (true) {
            verdict = lan.verdict()
            delay(VERDICT_POLL_MS)
        }
    }

    ScaffoldScreen(title = stringResource(R.string.app_name)) {
        Text(
            text = when (verdict) {
                true -> stringResource(R.string.reachability_home)
                false -> stringResource(R.string.reachability_public)
                null -> stringResource(R.string.reachability_unknown)
            },
        )
        Text(text = stringResource(R.string.lan_address, BuildConfig.LAN_SERVER_IP))

        Button(onClick = { onOpen(Panel) }) { Text(stringResource(R.string.portcullis)) }
        Button(onClick = { onOpen(Servitor) }) { Text(stringResource(R.string.servitor)) }

        TextButton(onClick = onSignOut) { Text(stringResource(R.string.sign_out)) }
    }
}

private const val VERDICT_POLL_MS = 2_000L