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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.media3.exoplayer.source.MediaSource
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.auth.Authelia
import top.pietrasik.portcullis.core.auth.KeystoreSessionStore
import top.pietrasik.portcullis.core.auth.SessionCookieJar
import top.pietrasik.portcullis.core.auth.SessionUnlock
import top.pietrasik.portcullis.core.auth.StoredSession
import top.pietrasik.portcullis.core.network.LanOverride
import top.pietrasik.portcullis.core.network.NetworkMetering
import top.pietrasik.portcullis.core.ui.Folds
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.core.ui.LoadingState
import top.pietrasik.portcullis.core.ui.PortcullisTheme
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.feature.images.ShrinkScreen
import top.pietrasik.portcullis.feature.panel.GenComposeScreen
import top.pietrasik.portcullis.feature.panel.GenScreen
import top.pietrasik.portcullis.feature.panel.GenSettingsScreen
import top.pietrasik.portcullis.feature.panel.PageLimit
import top.pietrasik.portcullis.feature.panel.PanelApi
import top.pietrasik.portcullis.feature.panel.PanelScreen
import top.pietrasik.portcullis.feature.panel.PanelSettingsScreen
import top.pietrasik.portcullis.feature.servitor.Bodies
import top.pietrasik.portcullis.feature.servitor.FramesPref
import top.pietrasik.portcullis.feature.servitor.Downloads
import top.pietrasik.portcullis.feature.servitor.Uploads
import top.pietrasik.portcullis.feature.servitor.ServitorApi
import top.pietrasik.portcullis.feature.servitor.BrowserScreen
import top.pietrasik.portcullis.feature.servitor.CreateScreen
import top.pietrasik.portcullis.feature.servitor.ServitorScreen
import top.pietrasik.portcullis.feature.servitor.FilesScreen
import top.pietrasik.portcullis.feature.servitor.LearningsScreen
import top.pietrasik.portcullis.feature.servitor.ShelvesScreen
import top.pietrasik.portcullis.feature.servitor.SeenOutbox
import top.pietrasik.portcullis.feature.servitor.Sends
import top.pietrasik.portcullis.feature.servitor.SessionScreen
import top.pietrasik.portcullis.feature.servitor.SessionSettingsScreen
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var vault: KeystoreSessionStore

    @Inject
    lateinit var lan: LanOverride

    @Inject
    lateinit var authelia: Authelia

    @Inject
    lateinit var cookies: SessionCookieJar

    @Inject
    lateinit var panel: PanelApi

    @Inject
    lateinit var servitor: ServitorApi

    @Inject
    lateinit var metering: NetworkMetering

    @Inject
    lateinit var images: ImageLoader

    @Inject
    lateinit var sources: MediaSource.Factory

    @Inject
    lateinit var folds: Folds

    @Inject
    lateinit var pageLimit: PageLimit

    @Inject
    lateinit var cadences: PollCadences

    @Inject
    lateinit var bodies: Bodies

    @Inject
    lateinit var framePref: FramesPref

    @Inject
    lateinit var seenOutbox: SeenOutbox

    @Inject
    lateinit var downloads: Downloads

    @Inject
    lateinit var uploads: Uploads

    @Inject
    lateinit var sends: Sends

    @Inject
    lateinit var signOut: SignOut

    private var session by mutableStateOf<StoredSession>(StoredSession.Absent)

    private var lanGranted by mutableStateOf(false)

    private lateinit var unlock: SessionUnlock

    private val requestLanPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            lanGranted = grantedLanPermission()
            // The grant is what makes a probe possible, and nothing was probed without it.
            lan.refresh()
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
            if (result.isSuccess()) session = vault.read()
        }
        session = vault.read()

        setContent {
            val onSessionRead = { session = vault.read() }
            val onUnlock = {
                unlock.launch(
                    title = getString(R.string.app_name),
                    subtitle = getString(R.string.unlock_subtitle),
                )
            }

            PortcullisTheme {
                // What the session state allows: a locked vault offers the prompt, an empty one
                // offers the portal, and an open one gets the app.
                when (session) {
                    is StoredSession.Ready ->
                        SignedIn(
                            lan, panel, servitor, metering, images, sources, folds, pageLimit, cadences, bodies, framePref, seenOutbox, downloads, uploads, sends, signOut, onSessionRead,
                        )

                    StoredSession.Locked -> LockedScreen(onUnlock)
                    StoredSession.Absent, StoredSession.Unusable ->
                        LoginScreen(authelia, cookies, onSessionRead, onUnlock)
                }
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
private fun SignedIn(
    lan: LanOverride,
    panel: PanelApi,
    servitor: ServitorApi,
    metering: NetworkMetering,
    images: ImageLoader,
    sources: MediaSource.Factory,
    folds: Folds,
    pageLimit: PageLimit,
    cadences: PollCadences,
    bodies: Bodies,
    framePref: FramesPref,
    seenOutbox: SeenOutbox,
    downloads: Downloads,
    uploads: Uploads,
    sends: Sends,
    signOut: SignOut,
    onSessionRead: () -> Unit,
) {
    // The stack belongs to the app and starts at Home: signing in is what put us here, so there
    // is nothing behind it worth going back to.
    val backStack = rememberNavBackStack(Home)
    val scope = rememberCoroutineScope()

    // A screen can see the same refusal in one frame; only the first signs out.
    val onSessionGone = rememberSessionGone {
        signOut.ifGone().also { if (it) onSessionRead() }
    }

    NavDisplay(
        backStack = backStack,
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
        transitionSpec = forwardTransition,
        popTransitionSpec = backTransition,
        predictivePopTransitionSpec = predictiveBackTransition,
        entryProvider = entryProvider {
            entry<HomeSettings> {
                if (cadences.ready.value) HomeSettingsScreen(cadences = cadences)
            }
            entry<Home> {
                if (cadences.ready.value) {
                    HomeScreen(
                        lan = lan,
                        panel = panel,
                        cadences = cadences,
                        onOpenSettings = { backStack.add(HomeSettings) },
                        onOpen = { key: NavKey -> backStack.add(key) },
                        onSignOut = {
                            scope.launch {
                                // Asked for by name, so the portal is not asked whether to agree.
                                signOut()
                                onSessionRead()
                            }
                        },
                        onSessionGone = onSessionGone,
                    )
                }
            }
            // Screens wait on the stores they read, so a stored value is never drawn as its default first.
            entry<Panel> {
                if (folds.ready.value && cadences.ready.value) {
                    PanelScreen(
                        api = panel,
                        folds = folds,
                        cadences = cadences,
                        onOpenSettings = { backStack.add(PanelSettings) },
                        onSessionGone = onSessionGone,
                    )
                }
            }
            entry<PanelSettings> {
                if (cadences.ready.value) PanelSettingsScreen(cadences = cadences)
            }
            entry<Gen> {
                if (folds.ready.value && pageLimit.ready.value && cadences.ready.value) {
                    GenScreen(
                        api = panel,
                        images = images,
                        sources = sources,
                        folds = folds,
                        listed = pageLimit,
                        cadences = cadences,
                        onOpenCompose = { backStack.add(GenCompose) },
                        onOpenSettings = { backStack.add(GenSettings) },
                        onSessionGone = onSessionGone,
                    )
                }
            }
            entry<GenCompose> {
                if (cadences.ready.value) {
                    GenComposeScreen(
                        api = panel,
                        images = images,
                        cadences = cadences,
                        onSessionGone = onSessionGone,
                    )
                }
            }
            entry<GenSettings> {
                if (pageLimit.ready.value && cadences.ready.value) {
                    GenSettingsScreen(
                        api = panel,
                        listed = pageLimit,
                        cadences = cadences,
                        onSessionGone = onSessionGone,
                    )
                }
            }
            entry<Servitor> {
                ServitorScreen(
                    api = servitor,
                    seen = seenOutbox,
                    downloads = downloads,
                    uploads = uploads,
                    sends = sends,
                    onOpen = { row -> backStack.add(ServitorSession(row.id, row.displayName)) },
                    onOpenCreate = { backStack.add(ServitorCreate) },
                    onOpenShelves = { backStack.add(ServitorShelves) },
                    onOpenLearnings = { backStack.add(ServitorLearnings) },
                    onSessionGone = onSessionGone,
                )
            }
            entry<ServitorCreate> {
                CreateScreen(
                    api = servitor,
                    // Drop the form first, so back returns to the list.
                    onCreated = { created, name ->
                        if (backStack.lastOrNull() is ServitorCreate) backStack.removeAt(backStack.lastIndex)
                        backStack.add(ServitorSession(created.sessionId, name ?: created.slot))
                    },
                    onSessionGone = onSessionGone,
                )
            }
            entry<ServitorSession> {
                // Pop once, and only if this session is still on top: several paths report a
                // release, and a delayed one must not pop the list behind it. The sid is the
                // identity, not the type — a late report for a session the user has left must not
                // eject the one they are in.
                var released by rememberSaveable { mutableStateOf(false) }
                val onReleased = {
                    if (!released && (backStack.lastOrNull() as? ServitorSession)?.sid == it.sid) {
                        released = true
                        seenOutbox.forget(it.sid)
                        downloads.forget(it.sid)
                        uploads.forget(it.sid)
                        sends.forget(it.sid)
                        backStack.removeAt(backStack.lastIndex)
                    }
                }
                if (bodies.ready.value && framePref.ready.value) {
                    SessionScreen(
                        api = servitor,
                        sid = it.sid,
                        name = it.name,
                        bodies = bodies,
                        frames = framePref,
                        metering = metering,
                        seen = seenOutbox,
                        uploads = uploads,
                        sends = sends,
                        onOpenFiles = { backStack.add(ServitorFiles(it.sid, it.name)) },
                        onOpenBrowser = { backStack.add(ServitorBrowser(it.sid)) },
                        onOpenSettings = { backStack.add(ServitorSessionSettings(it.sid)) },
                        onReleased = onReleased,
                        onSessionGone = onSessionGone,
                    )
                } else {
                    ScaffoldScreen(title = it.name) { LoadingState(stringResource(R.string.loading)) }
                }
            }
            entry<ServitorFiles> {
                // Pop once, and only while this session is still on top: several paths report a
                // release, and a delayed one must not pop a session opened since. A release from
                // here pops the files page and the session behind it.
                var released by rememberSaveable { mutableStateOf(false) }
                val onReleased = {
                    if (!released && (backStack.lastOrNull() as? ServitorFiles)?.sid == it.sid) {
                        released = true
                        seenOutbox.forget(it.sid)
                        downloads.forget(it.sid)
                        uploads.forget(it.sid)
                        sends.forget(it.sid)
                        while (backStack.lastOrNull().sidOf() == it.sid) {
                            backStack.removeAt(backStack.lastIndex)
                        }
                    }
                }
                FilesScreen(
                    api = servitor,
                    sid = it.sid,
                    name = it.name,
                    seen = seenOutbox,
                    downloads = downloads,
                    uploads = uploads,
                    metering = metering,
                    images = images,
                    onReleased = onReleased,
                    onSessionGone = onSessionGone,
                )
            }
            entry<ServitorBrowser> {
                // A release from here pops the browser page and the session behind it.
                var released by rememberSaveable { mutableStateOf(false) }
                val onReleased = {
                    if (!released && (backStack.lastOrNull() as? ServitorBrowser)?.sid == it.sid) {
                        released = true
                        seenOutbox.forget(it.sid)
                        downloads.forget(it.sid)
                        uploads.forget(it.sid)
                        sends.forget(it.sid)
                        while (backStack.lastOrNull().sidOf() == it.sid) {
                            backStack.removeAt(backStack.lastIndex)
                        }
                    }
                }
                BrowserScreen(
                    api = servitor,
                    sid = it.sid,
                    onReleased = onReleased,
                    onSessionGone = onSessionGone,
                )
            }
            entry<ServitorSessionSettings> {
                // A release from here pops the settings page and the session behind it.
                var released by rememberSaveable { mutableStateOf(false) }
                val onReleased = {
                    if (!released &&
                        (backStack.lastOrNull() as? ServitorSessionSettings)?.sid == it.sid
                    ) {
                        released = true
                        seenOutbox.forget(it.sid)
                        downloads.forget(it.sid)
                        uploads.forget(it.sid)
                        sends.forget(it.sid)
                        while (backStack.lastOrNull().sidOf() == it.sid) {
                            backStack.removeAt(backStack.lastIndex)
                        }
                    }
                }
                if (bodies.ready.value) {
                    SessionSettingsScreen(
                        api = servitor,
                        sid = it.sid,
                        bodies = bodies,
                        onReleased = onReleased,
                        onSessionGone = onSessionGone,
                    )
                }
            }
            entry<ServitorShelves> {
                ShelvesScreen(
                    api = servitor,
                    downloads = downloads,
                    onSessionGone = onSessionGone,
                )
            }
            entry<ServitorLearnings> {
                LearningsScreen(
                    api = servitor,
                    onSessionGone = onSessionGone,
                )
            }
            entry<Shrink> { ShrinkScreen() }
        },
    )
}
