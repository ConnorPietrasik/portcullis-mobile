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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.res.stringResource
import top.pietrasik.portcullis.core.ui.ScaffoldScreen

class MainActivity : ComponentActivity() {

    private val localNetworkGranted = mutableStateOf(false)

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

        setContent {
            MaterialTheme {
                ScaffoldScreen(
                    title = stringResource(R.string.app_name),
                    detail = scaffoldDetail(packageName),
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
    append("phase 1: LAN override")
}