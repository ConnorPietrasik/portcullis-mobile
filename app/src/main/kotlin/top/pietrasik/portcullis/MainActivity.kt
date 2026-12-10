package top.pietrasik.portcullis

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import okhttp3.Cookie
import top.pietrasik.portcullis.core.auth.KeystoreSessionStore
import top.pietrasik.portcullis.core.auth.SessionUnlock
import top.pietrasik.portcullis.core.auth.StoredSession
import top.pietrasik.portcullis.core.auth.UnlockAvailability

class MainActivity : ComponentActivity() {

    // An activity has no base context until the system attaches it, so anything touching the
    // filesystem has to wait for onCreate instead of running in a property initializer.
    private val vault by lazy { KeystoreSessionStore(applicationContext) }

    private var session by mutableStateOf<StoredSession>(StoredSession.Absent)
    private var lastFailure by mutableStateOf<String?>(null)

    private val localNetworkGranted = mutableStateOf(false)

    private lateinit var unlock: SessionUnlock

    private val requestLocalNetwork =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            localNetworkGranted.value = grantedLocalNetwork()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // SystemBarStyle.auto reads this as a dark surface: light glyphs on a light
        // background. windowLightStatusBar is overridden by enableEdgeToEdge.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        localNetworkGranted.value = grantedLocalNetwork()

        // Registered during creation: the Activity Result API refuses later than this.
        unlock = SessionUnlock.register(this) { result ->
            if (result.isSuccess()) {
                session = vault.read()
                lastFailure = null
            } else {
                lastFailure = result.error()?.errString?.toString()
            }
        }
        session = vault.read()

        setContent {
            MaterialTheme {
                SessionScreen(
                    availability = SessionUnlock.availability(this),
                    session = session,
                    failure = lastFailure,
                    onUnlock = {
                        unlock.launch(
                            title = getString(R.string.app_name),
                            subtitle = getString(R.string.unlock_subtitle),
                        )
                    },
                    // Stands in for the login flow until phase 3, so the gate can be exercised.
                    onStoreTestSession = {
                        runCatching { vault.save(testSession()) }
                            .onFailure { lastFailure = it.message }
                        session = vault.read()
                    },
                    onForget = {
                        vault.clear()
                        session = vault.read()
                    },
                )
                if (!localNetworkGranted.value) {
                    AlertDialog(
                        onDismissRequest = {},
                        confirmButton = {
                            TextButton(onClick = {
                                requestLocalNetwork.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                            }) { Text(stringResource(R.string.allow)) }
                        },
                        text = { Text(stringResource(R.string.local_network_rationale)) },
                    )
                }
            }
        }
    }

    private fun grantedLocalNetwork(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
}

// packageName proves which sandbox is running, and needs no buildFeatures toggle.
private fun scaffoldDetail(packageName: String): String = buildString {
    appendLine("package $packageName")
    appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    append("phase 2: session vault")
}

@Composable
private fun SessionScreen(
    availability: UnlockAvailability,
    session: StoredSession,
    failure: String?,
    onUnlock: () -> Unit,
    onStoreTestSession: () -> Unit,
    onForget: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
            Text(text = scaffoldDetail(LocalContext.current.packageName))
            Text(text = stringResource(R.string.availability, availabilityLabel(availability)))
            Text(text = stringResource(R.string.session_state, sessionLabel(session)))
            failure?.let { Text(text = it, style = MaterialTheme.typography.bodySmall) }

            Button(onClick = onUnlock, enabled = availability == UnlockAvailability.Available) {
                Text(stringResource(R.string.unlock))
            }
            if (BuildConfig.DEBUG) {
                Button(onClick = onStoreTestSession) { Text(stringResource(R.string.store_test_session)) }
                Button(onClick = onForget) { Text(stringResource(R.string.forget)) }
            }
        }
    }
}

private fun availabilityLabel(availability: UnlockAvailability): String = when (availability) {
    UnlockAvailability.Available -> "available"
    UnlockAvailability.Unavailable -> "unavailable"
}

private fun sessionLabel(session: StoredSession): String = when (session) {
    StoredSession.Absent -> "none stored"
    StoredSession.Locked -> "stored, locked"
    is StoredSession.Ready -> "unlocked"
    StoredSession.Unusable -> "undecryptable, sign in again"
}

private fun testSession(): Cookie = Cookie.Builder()
    .name("authelia_session")
    .value("phase-2-harness")
    .domain("pietrasik.top")
    .path("/")
    .secure()
    .httpOnly()
    .build()