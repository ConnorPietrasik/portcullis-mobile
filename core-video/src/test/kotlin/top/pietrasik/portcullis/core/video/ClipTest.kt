package top.pietrasik.portcullis.core.video

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The gates a picked clip goes through before it rides, which are create's own: the format by magic,
 * the byte cap, and the side the model keeps however big the file is.
 */
class ClipTest {

    @Test
    fun `the format is read off the leading bytes`() {
        assertEquals("video/mp4", sniff(mp4()))
        assertEquals("video/webm", sniff(webm()))
        // A phone's own container is not one create takes, and the export is what makes it one.
        assertNull(sniff("moov".toByteArray()))
        assertNull(sniff(ByteArray(0)))
    }

    @Test
    fun `a quarter turn trades the sides a clip shows`() {
        assertEquals(1920 to 1080, shown(1920, 1080, 0))
        assertEquals(1080 to 1920, shown(1920, 1080, 90))
        assertEquals(1080 to 1920, shown(1920, 1080, 270))
    }

    @Test
    fun `only a clip inside every gate rides as it stands`() {
        assertTrue(rides(Probe("video/mp4", 256, 144, 0, 4.0, 30, 8L * 1024 * 1024)))
        assertTrue(rides(Probe("video/webm", 256, 256, 0, 4.0, 30, CLIP_MAX_BYTES)))
        // An undeclared frame rate rides; one past the cap does not.
        assertTrue(rides(Probe("video/mp4", 240, 135, 0, 4.0, 0, 1024)))
        assertFalse(rides(Probe("video/mp4", 240, 135, 0, 4.0, 60, 1024)))
        // Too big for the model to use, past the byte gate, or in a format the door refuses.
        assertFalse(rides(Probe("video/mp4", 3840, 2160, 0, 4.0, 30, 8L * 1024 * 1024)))
        assertFalse(rides(Probe("video/mp4", 1280, 720, 0, 4.0, 30, 8L * 1024 * 1024)))
        assertFalse(rides(Probe("video/mp4", 240, 135, 0, 4.0, 30, CLIP_MAX_BYTES + 1)))
        // A format the door refuses leaves the mime unread, which is a phone's `.mov`.
        assertFalse(rides(Probe(null, 240, 135, 0, 4.0, 30, 1024)))
        // A size the resolver would not say is no reason to ride it unread.
        assertFalse(rides(Probe("video/mp4", 240, 135, 0, 4.0, 30, 0)))
        // A rotation tag rides nowhere unread: the export is what turns it into pixels.
        assertFalse(rides(Probe("video/mp4", 144, 256, 90, 4.0, 30, 1024)))
    }

    @Test
    fun `the bitrate takes what the cap allows and stops at both ends of the band`() {
        val cap = 32L * 1024 * 1024
        assertEquals(800_000, bitrateFor(cap, 1.0))
        assertEquals(800_000, bitrateFor(cap, 82.0))
        // A long clip gives up bitrate before it gives up length, down to the floor and no further.
        assertEquals(335_544, bitrateFor(cap, 600.0))
        assertEquals(200_000, bitrateFor(cap, 3600.0))
        assertEquals(800_000, bitrateFor(cap, 0.0))
        assertEquals(800_000, bitrateFor(cap, 0.4))
    }

    private fun mp4() = byteArrayOf(0, 0, 0, -1) + "ftyp".toByteArray() + byteArrayOf(0, 0, 2, 0)
    private fun webm() = byteArrayOf(0x1A, 0x45, -0x21, -0x5D)
}
