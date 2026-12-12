package top.pietrasik.portcullis

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.pietrasik.portcullis.core.network.LanOverride
import top.pietrasik.portcullis.core.network.LanProbe

// Phase 1's probe, on real Wi-Fi. The permission assertion is here because without it a
// blocked connect and a dead server are the same timeout.
@RunWith(AndroidJUnit4::class)
class LanProbeDeviceTest {

    @Test
    fun theLocalNetworkPermissionIsGranted() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(
            android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK),
        )
    }

    @Test
    fun theServerAnswersAtItsLanAddress() {
        assertTrue(LanProbe(BuildConfig.LAN_SERVER_IP).reachable())
    }

    // The whole override, end to end: our domain leaves for the LAN address and comes back
    // over a valid TLS connection. Authelia's 401 is the expected answer, not a failure —
    // reaching it at all proves the connect went where we meant.
    @Test
    fun ourDomainReachesTheServerThroughTheLan() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val override = LanOverride(context, "pietrasik.top", BuildConfig.LAN_SERVER_IP)

        val request = Request.Builder().url("https://panel.pietrasik.top/").build()
        OkHttpClient.Builder().dns(override.dns).build().newCall(request).execute().use { response ->
            assertTrue("got ${response.code}", response.code in setOf(302, 401))
        }
    }
}