package top.pietrasik.portcullis.feature.servitor

import androidx.compose.ui.geometry.Offset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.servitor.models.BrowserCdp
import top.pietrasik.portcullis.feature.servitor.models.BrowserGolden
import top.pietrasik.portcullis.feature.servitor.models.BrowserProfile
import top.pietrasik.portcullis.feature.servitor.models.BrowserStatus

class ViewerTest {

    private fun status(wanted: Boolean, vncPort: Int) = BrowserStatus(
        sessionId = "s1",
        wanted = wanted,
        up = false,
        slot = "slot1",
        display = 0,
        cdpPort = 0,
        vncPort = vncPort,
        cdpUrl = "",
        cdp = BrowserCdp(answering = false, browser = null),
        window = null,
        screen = null,
        vncPortOpen = false,
        xvfbSocket = false,
        processes = 0,
        profile = BrowserProfile(path = "", exists = false, files = 0, bytes = 0, ageDays = null, durable = true),
        golden = BrowserGolden(path = "", exists = false, propertyEntries = 0, mode = null, owner = null),
        log = "",
        handoff = null,
        watching = false,
        subject = null,
        problems = emptyList(),
    )

    @Test
    fun `a released session is 4404`() {
        assertEquals(4404, terminalCode(Poll(failure = PollFailure.Refused(404, "no such session"))))
    }

    @Test
    fun `a session without a browser is 4404`() {
        assertEquals(4404, terminalCode(Poll(body = status(wanted = false, vncPort = 0))))
    }

    @Test
    fun `a wanted browser with no plan is 4409`() {
        assertEquals(4409, terminalCode(Poll(body = status(wanted = true, vncPort = 0))))
    }

    @Test
    fun `a planned browser is not terminal`() {
        assertNull(terminalCode(Poll(body = status(wanted = true, vncPort = 5901))))
    }

    @Test
    fun `an unreachable probe is not terminal`() {
        assertNull(terminalCode(Poll(failure = PollFailure.Unreachable(IllegalStateException()))))
    }

    @Test
    fun `fitSize fits the aspect inside the viewport`() {
        assertEquals(1000 to 500, fitSize(1000, 1000, 2f))
        assertEquals(500 to 1000, fitSize(1000, 1000, 0.5f))
        assertEquals(1000 to 1000, fitSize(1000, 1000, 1f))
    }

    @Test
    fun `pinch zooms about the centroid and unzooms back to the fit`() {
        val transform = ViewerTransform()
        transform.applyPinch(Offset(500f, 500f), Offset(500f, 500f), 2f, 1000, 1000, 1f)
        assertEquals(2f, transform.scale)
        assertEquals(0f, transform.offsetX)
        assertEquals(0f, transform.offsetY)
        transform.applyPinch(Offset(500f, 500f), Offset(500f, 500f), 0.5f, 1000, 1000, 1f)
        assertEquals(1f, transform.scale)
        assertEquals(0f, transform.offsetX)
        assertEquals(0f, transform.offsetY)
    }

    @Test
    fun `pinch with a drifting centroid zooms on the content under the old centroid`() {
        // Fingers spread asymmetrically: the centroid moves 50px right as the
        // distance grows 400 -> 700. The zoom must keep the content that was
        // under the old centroid under the new one, not chase the drift.
        val transform = ViewerTransform()
        transform.applyPinch(Offset(700f, 1650f), Offset(750f, 1650f), 700f / 400f, 1440, 2700, 1440f / 900f)
        assertEquals(1.75f, transform.scale)
        val rect = transform.drawnRect(1440, 2700, 1440f / 900f)
        assertEquals(700f * 1.75f, 750f - rect.left)
    }

    @Test
    fun `pinch about a corner keeps that corner put`() {
        val transform = ViewerTransform()
        transform.applyPinch(Offset(0f, 0f), Offset(0f, 0f), 2f, 1000, 1000, 1f)
        val rect = transform.drawnRect(1000, 1000, 1f)
        assertEquals(0f, rect.left)
        assertEquals(0f, rect.top)
        assertEquals(2000f, rect.width)
    }

    @Test
    fun `pinch clamps at the maximum zoom`() {
        val transform = ViewerTransform()
        transform.applyPinch(Offset(500f, 500f), Offset(500f, 500f), 10f, 1000, 1000, 1f)
        assertEquals(4f, transform.scale)
        transform.applyPinch(Offset(500f, 500f), Offset(500f, 500f), 2f, 1000, 1000, 1f)
        assertEquals(4f, transform.scale)
    }

    @Test
    fun `pan is unlimited`() {
        val transform = ViewerTransform()
        transform.applyPinch(Offset(500f, 500f), Offset(100 + 500f, 100 + 500f), 1f, 1000, 1000, 1f)
        assertEquals(100f, transform.offsetX)
        assertEquals(100f, transform.offsetY)
        transform.applyPinch(Offset(500f, 500f), Offset(500f, 500f), 2f, 1000, 1000, 1f)
        transform.applyPinch(Offset(500f, 500f), Offset(100 + 500f, -100 + 500f), 1f, 1000, 1000, 1f)
        assertEquals(300f, transform.offsetX)
        assertEquals(100f, transform.offsetY)
        transform.applyPinch(Offset(500f, 500f), Offset(1000 + 500f, -1000 + 500f), 1f, 1000, 1000, 1f)
        // No limit: the image may be panned well past the viewport, even off it.
        assertEquals(1300f, transform.offsetX)
        assertEquals(-900f, transform.offsetY)
        val rect = transform.drawnRect(1000, 1000, 1f)
        assertEquals(800f, rect.left)
        assertEquals(600f, rect.bottom)
    }

    @Test
    fun `unzooming keeps the pan`() {
        val transform = ViewerTransform()
        transform.applyPinch(Offset(500f, 500f), Offset(500f, 500f), 2f, 1000, 1000, 1f)
        transform.applyPinch(Offset(500f, 500f), Offset(200 + 500f, 200 + 500f), 1f, 1000, 1000, 1f)
        transform.applyPinch(Offset(500f, 500f), Offset(500f, 500f), 0.5f, 1000, 1000, 1f)
        assertEquals(1f, transform.scale)
        assertEquals(100f, transform.offsetX)
        assertEquals(100f, transform.offsetY)
    }

    @Test
    fun `three-finger scroll turns centroid movement into wheel masks`() {
        val scroll = WheelScroll()
        scroll.add(Offset(0f, -48f))
        assertEquals(listOf(8, 8), scroll.drain())
        scroll.add(Offset(0f, 24f))
        assertEquals(listOf(16), scroll.drain())
        scroll.add(Offset(-24f, 0f))
        assertEquals(listOf(32), scroll.drain())
        scroll.add(Offset(24f, 0f))
        assertEquals(listOf(64), scroll.drain())
    }

    @Test
    fun `three-finger scroll scrolls both axes on a diagonal drag`() {
        val scroll = WheelScroll()
        scroll.add(Offset(-24f, -24f))
        assertEquals(listOf(8, 32), scroll.drain())
        scroll.add(Offset(24f, 24f))
        assertEquals(listOf(16, 64), scroll.drain())
    }

    @Test
    fun `three-finger scroll carries sub-threshold movement over`() {
        val scroll = WheelScroll()
        scroll.add(Offset(0f, 12f))
        assertEquals(emptyList<Int>(), scroll.drain())
        scroll.add(Offset(0f, 12f))
        assertEquals(listOf(16), scroll.drain())
        scroll.add(Offset(12f, 0f))
        assertEquals(emptyList<Int>(), scroll.drain())
        scroll.add(Offset(12f, 0f))
        assertEquals(listOf(64), scroll.drain())
    }

    @Test
    fun `framebufferAt maps through the zoomed rect`() {
        val transform = ViewerTransform()
        transform.applyPinch(Offset(500f, 500f), Offset(500f, 500f), 2f, 1000, 1000, 1f)
        val rect = transform.drawnRect(1000, 1000, 1f)
        // The viewport centre is still the framebuffer centre; the viewport corner is a quarter in.
        assertEquals(100 to 100, framebufferAt(Offset(500f, 500f), rect, 200, 200))
        assertEquals(50 to 50, framebufferAt(Offset(0f, 0f), rect, 200, 200))
    }
}
