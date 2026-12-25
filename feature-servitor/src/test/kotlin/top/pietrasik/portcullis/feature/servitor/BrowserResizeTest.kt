package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.feature.servitor.models.BrowserScreen

class BrowserResizeTest {

    @Test
    fun `a size inside a known display needs no confirmation`() {
        assertFalse(resizeNeedsConfirm(BrowserScreen(1440, 900), 800, 600))
        assertFalse(resizeNeedsConfirm(BrowserScreen(1440, 900), 1440, 900))
    }

    @Test
    fun `a grow past a known display asks first`() {
        assertTrue(resizeNeedsConfirm(BrowserScreen(1440, 900), 1920, 1080))
        assertTrue(resizeNeedsConfirm(BrowserScreen(1440, 900), 1440, 901))
    }

    @Test
    fun `any size with an unknown display asks first`() {
        assertTrue(resizeNeedsConfirm(null, 800, 600))
    }

    @Test
    fun `custom sizes parse inside the range`() {
        assertEquals(800 to 600, parseCustomSize("800", "600"))
        assertEquals(320 to 240, parseCustomSize(" 320 ", "240"))
        assertEquals(2560 to 1440, parseCustomSize("2560", "1440"))
    }

    @Test
    fun `custom sizes outside the range or not numbers are refused`() {
        assertNull(parseCustomSize("319", "600"))
        assertNull(parseCustomSize("800", "1441"))
        assertNull(parseCustomSize("800", ""))
        assertNull(parseCustomSize("wide", "600"))
    }
}
