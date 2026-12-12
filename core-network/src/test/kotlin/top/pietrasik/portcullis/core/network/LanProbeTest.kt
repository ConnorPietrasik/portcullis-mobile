package top.pietrasik.portcullis.core.network

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

class LanProbeTest {

    @Test
    fun `a listening socket is reachable`() {
        ServerSocket(0).use { s ->
            assertTrue(LanProbe(InetSocketAddress("127.0.0.1", s.localPort)).reachable())
        }
    }

    @Test
    fun `a closed port is not`() {
        val address = InetSocketAddress(InetAddress.getLoopbackAddress(), 1)
        assertFalse(LanProbe(address, timeoutMillis = 500).reachable())
    }

    @Test
    fun `an unusable address is not`() {
        assertFalse(LanProbe("203.0.113.0", port = 1, timeoutMillis = 250).reachable())
    }
}
