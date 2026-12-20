package top.pietrasik.portcullis

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import top.pietrasik.portcullis.core.network.Metering
import top.pietrasik.portcullis.core.network.NetworkMetering
import top.pietrasik.portcullis.core.network.meteringOf

@RunWith(AndroidJUnit4::class)
class NetworkMeteringDeviceTest {

    // Without the permission every reading is Metered, which is indistinguishable from genuinely
    // being on cellular — the same silent failure the LAN probe's permission assertion guards.
    @Test
    fun theNetworkStatePermissionIsGranted() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(
            android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE),
        )
    }

    // The rule is pinned by NetworkMeteringTest; what only a device shows is that the callback fires
    // and lands on the network the platform reports. On wifi this also proves the callback ran,
    // because the flow begins Metered and has somewhere to arrive.
    @Test
    fun theFlowAgreesWithTheSystemAboutTheLiveNetwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val metering = NetworkMetering(context)
        metering.start()
        val expected = liveMetering(context)
        // The callback lands on the connectivity thread, so the poll is the wait for it.
        val deadline = System.currentTimeMillis() + 5_000
        while (metering.metering.value != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
        }
        assertEquals(expected, metering.metering.value)
    }

    /**
     * What the platform reports now, fed through the app's own [meteringOf] rather than a second
     * copy of the rule — a copy would agree by construction and prove nothing.
     */
    private fun liveMetering(context: Context): Metering {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
            ?: return Metering.Metered
        return meteringOf(
            capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR),
            capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        )
    }
}
