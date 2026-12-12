package top.pietrasik.portcullis

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.auth.SessionUnlock
import top.pietrasik.portcullis.core.auth.StoredSession
import top.pietrasik.portcullis.core.ui.PortcullisTheme
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.feature.panel.PanelScreen
import top.pietrasik.portcullis.feature.servitor.ServitorScreen

class MainActivity : ComponentActivity() {

    private val graph: AppGraph get() = (application as PortcullisApp).graph

    private var session by mutableStateOf<StoredSession>(StoredSession.Absent)

    private var lanGranted by mutableStateOf(false)

    private lateinit var unlock: SessionUnlock

    private val requestLanPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            lanGranted = grantedLanPermission()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // auto follows the theme's own light or dark surface; a fixed style paints light glyphs
        // onto whichever background the theme happens not to be using.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        lanGranted = grantedLanPermission()

        // Registered during creation: the Activity Result API refuses later than this.
        unlock = SessionUnlock.register(this) { result ->
            if (result.isSuccess()) session = graph.vault.read()
        }
        session = graph.vault.read()

        setContent {
            PortcullisTheme {
                Gate(
                    graph = graph,
                    session = session,
                    onUnlock = {
                        unlock.launch(
                            title = getString(R.string.app_name),
                            subtitle = getString(R.string.unlock_subtitle),
                        )
                    },
                    onSessionRead = { session = graph.vault.read() },
                )
                if (!lanGranted) {
                    AlertDialog(
                        onDismissRequest = {},
                        confirmButton = {
                            TextButton(onClick = {
                                requestLanPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                            }) { Text(stringResource(R.string.allow)) }
                        },
                        text = { Text(stringResource(R.string.local_network_rationale)) },
                    )
                }
            }
        }
    }

    private fun grantedLanPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
}

/**
 * What the session state allows: a locked vault offers the prompt, an empty one offers the portal,
 * and an open one gets the app.
 */
@Composable
private fun Gate(
    graph: AppGraph,
    session: StoredSession,
    onUnlock: () -> Unit,
    onSessionRead: () -> Unit,
) {
    when (session) {
        is StoredSession.Ready -> SignedIn(graph, onSessionRead)
        StoredSession.Locked -> LockedScreen(onUnlock)
        StoredSession.Absent, StoredSession.Unusable ->
            LoginScreen(graph = graph, onSignedIn = onSessionRead, onUnlock = onUnlock)
    }
}

@Composable
private fun LockedScreen(onUnlock: () -> Unit) {
    // A cold start that found a locked vault asks at once, so opening the app is the only place
    // a prompt appears. Saved so a rotation does not ask again.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!asked) {
            asked = true
            onUnlock()
        }
    }

    ScaffoldScreen(title = stringResource(R.string.app_name)) {
        Text(text = stringResource(R.string.locked_explanation))
        Button(onClick = onUnlock) { Text(stringResource(R.string.unlock)) }
    }
}

@Composable
private fun SignedIn(graph: AppGraph, onSessionRead: () -> Unit) {
    // The stack belongs to the app and starts at Home: signing in is what put us here, so there
    // is nothing behind it worth going back to.
    val backStack = rememberNavBackStack(Home)
    val scope = rememberCoroutineScope()

    NavDisplay(
        backStack = backStack,
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
        entryProvider = entryProvider {
            entry<Home> {
                HomeScreen(
                    graph = graph,
                    onOpen = { key: NavKey -> backStack.add(key) },
                    onSignOut = {
                        scope.launch {
                            graph.signOut()
                            onSessionRead()
                        }
                    },
                )
            }
            entry<Panel> {
                // Sections can see the same refusal in one frame; only the first signs out.
                var signingOut by remember { mutableStateOf(false) }
                PanelScreen(
                    api = graph.panel,
                    onSessionGone = {
                        if (!signingOut) {
                            signingOut = true
                            scope.launch {
                                graph.signOut()
                                onSessionRead()
                            }
                        }
                    },
                )
            }
            entry<Servitor> { ServitorScreen() }
        },
    )
}