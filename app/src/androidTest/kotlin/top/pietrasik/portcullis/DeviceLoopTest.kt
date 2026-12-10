package top.pietrasik.portcullis

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

// Proves instrumented tests reach the device over the same Wi-Fi adb connection as
// everything else — the path phase 3's Keystore and biometric work needs.
@RunWith(AndroidJUnit4::class)
class DeviceLoopTest {

    @Test
    fun instrumentationReachesTheDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("top.pietrasik.portcullis.dev", context.packageName)
    }

    @Test
    fun deviceRunsTheAndroidVersionWeClaimToTarget() {
        // 37.0 today. If this fails the phone has moved and every SDK floor needs
        // revisiting.
        assertEquals(37, android.os.Build.VERSION.SDK_INT)
    }
}
