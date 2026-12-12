package top.pietrasik.portcullis.core.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.InetAddress

class LanDnsTest {

    private val lan = InetAddress.getByName("10.0.0.187")
    private val public = InetAddress.getByName("98.37.35.65")

    private fun dns(reachable: Boolean) = LanDns("pietrasik.top", lan, { reachable }) { listOf(public) }

    @Test
    fun `the apex and every subdomain resolve to the LAN address`() {
        val d = dns(reachable = true)
        assertEquals(listOf(lan), d.lookup("pietrasik.top"))
        assertEquals(listOf(lan), d.lookup("panel.pietrasik.top"))
        assertEquals(listOf(lan), d.lookup("a.b.servitor.pietrasik.top"))
    }

    @Test
    fun `matching ignores case`() {
        assertEquals(listOf(lan), dns(reachable = true).lookup("Panel.Pietrasik.TOP"))
    }

    @Test
    fun `the suffix must start on a label boundary`() {
        val d = dns(reachable = true)
        assertEquals(listOf(public), d.lookup("notpietrasik.top"))
        assertEquals(listOf(public), d.lookup("evilpietrasik.top.example.com"))
    }

    @Test
    fun `unrelated names go to system DNS`() {
        assertEquals(listOf(public), dns(reachable = true).lookup("example.com"))
    }

    @Test
    fun `when the LAN is unreachable nothing is overridden`() {
        val d = dns(reachable = false)
        assertEquals(listOf(public), d.lookup("pietrasik.top"))
        assertEquals(listOf(public), d.lookup("panel.pietrasik.top"))
    }
}
