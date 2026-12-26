package top.pietrasik.portcullis

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.delay
import top.pietrasik.portcullis.core.network.LanOverride
import top.pietrasik.portcullis.core.ui.OnScreenEffect
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.StoneWall
import top.pietrasik.portcullis.feature.panel.GpuPane
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.feature.panel.PanelApi
import top.pietrasik.portcullis.core.ui.R as UiR

/**
 * The front door: what the host is doing, and the way in.
 *
 * One reading, the GPUs; the rest of the machine is the panel screen's. A home screen that polled
 * every endpoint would spend the metered link on numbers nobody asked for.
 */
@Composable
internal fun HomeScreen(
    lan: LanOverride,
    panel: PanelApi,
    cadences: PollCadences,
    onOpenSettings: () -> Unit,
    onOpen: (NavKey) -> Unit,
    onSignOut: () -> Unit,
) {
    // verdict() reads a cache, so polling it costs nothing; refresh() puts a probe back when the
    // cached verdict has expired, which is how a probe that ran while the phone was asleep gets
    // answered again without waiting for the network to change.
    var verdict by remember { mutableStateOf(lan.verdict()) }
    val verdictMillis = cadences.millis(HomePoll.Verdict)
    OnScreenEffect(verdictMillis) {
        while (true) {
            lan.refresh()
            verdict = lan.verdict()
            delay(verdictMillis)
        }
    }

    // The pane's two endpoints can see the same refusal in one frame; only the first signs out.
    val sessionGone = rememberSessionGone(onSignOut)

    ScaffoldScreen(
        title = stringResource(R.string.app_name),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
        actions = {
            IconButton(onClick = onOpenSettings) {
                Icon(
                    painterResource(UiR.drawable.ic_gear),
                    contentDescription = stringResource(R.string.home_settings),
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
        Reachability(verdict, lan.permissionGranted)
        Spacer(Modifier.height(4.dp))
        GpuPane(api = panel, cadences = cadences, onSessionGone = sessionGone)
        Spacer(Modifier.height(4.dp))
        Apps(onOpen)
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onSignOut) {
            Text(stringResource(R.string.sign_out), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Whether the phone is home, and so whether requests are taking the LAN or the long way round.
 *
 * A filled dot is home; an open one is not yet known to be. The address is the one the DNS
 * override points at, which is worth seeing when the dot says it is not being used. A null
 * verdict with the LAN permission missing is not "probing" — nothing will ever be probed until
 * the permission lands, so the row says that instead of promising an answer.
 */
@Composable
private fun Reachability(verdict: Boolean?, permissionGranted: Boolean) {
    val home = verdict == true
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(9.dp)
                .then(
                    if (home) {
                        Modifier.background(MaterialTheme.colorScheme.primary, CircleShape)
                    } else {
                        Modifier.border(1.5.dp, tint, CircleShape)
                    },
                ),
        )
        Text(
            stringResource(
                when {
                    verdict == true -> R.string.reachability_home
                    verdict == false -> R.string.reachability_away
                    permissionGranted -> R.string.reachability_probing
                    else -> R.string.reachability_blocked
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = tint,
        )
        Text(
            BuildConfig.LAN_SERVER_IP,
            style = MaterialTheme.typography.bodyMedium,
            color = tint.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun Apps(onOpen: (NavKey) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.home_apps),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        destinations().forEach { (key, name, blurb, icon) ->
            AppTile(key, name, blurb, icon, onOpen)
        }
    }
}

private data class Destination(
    val key: NavKey,
    @StringRes val name: Int,
    @StringRes val blurb: Int,
    @DrawableRes val icon: Int,
)

private fun destinations() = listOf(
    Destination(Panel, R.string.panel, R.string.home_panel_blurb, R.drawable.ic_panel),
    Destination(Gen, R.string.gen, R.string.home_gen_blurb, R.drawable.ic_gen),
    Destination(Servitor, R.string.servitor, R.string.home_servitor_blurb, R.drawable.ic_servitor),
    Destination(Shrink, R.string.shrink, R.string.home_shrink_blurb, R.drawable.ic_shrink),
)

@Composable
private fun AppTile(
    key: NavKey,
    @StringRes name: Int,
    @StringRes blurb: Int,
    @DrawableRes icon: Int,
    onOpen: (NavKey) -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    Slab(onClick = { onOpen(key) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(primary.copy(alpha = 0.16f))
                    .border(1.dp, primary.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(icon),
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(28.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(name), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(blurb),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                painterResource(R.drawable.ic_open),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
