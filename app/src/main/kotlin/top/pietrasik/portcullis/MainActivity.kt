package top.pietrasik.portcullis

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.res.stringResource
import top.pietrasik.portcullis.core.ui.ScaffoldScreen

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // SystemBarStyle.auto reads this as a dark surface: light glyphs on a light
        // background. windowLightStatusBar is overridden by enableEdgeToEdge.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        setContent {
            MaterialTheme {
                ScaffoldScreen(
                    title = stringResource(R.string.app_name),
                    detail = scaffoldDetail(packageName),
                )
            }
        }
    }
}

// packageName proves which sandbox is running, and needs no buildFeatures toggle.
private fun scaffoldDetail(packageName: String): String = buildString {
    appendLine("package $packageName")
    appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    append("phase 0: toolchain and adb loop")
}
