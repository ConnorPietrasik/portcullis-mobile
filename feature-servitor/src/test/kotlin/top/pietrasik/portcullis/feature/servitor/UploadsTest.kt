package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UploadsTest {

    @Test
    fun `plain, nested and separator-collapsed names are valid`() {
        assertTrue(isValidUploadName("a.bin"))
        assertTrue(isValidUploadName("notes/report.md"))
        assertTrue(isValidUploadName(".hidden"))
        assertTrue(isValidUploadName("a..b"))
        // The server collapses bare separators and treats backslash as one.
        assertTrue(isValidUploadName("a//b"))
        assertTrue(isValidUploadName("/a.bin"))
        assertTrue(isValidUploadName("a/"))
        assertTrue(isValidUploadName("a\\b"))
    }

    @Test
    fun `a shrunk name takes the jpg extension, keeping its folder`() {
        assertEquals("photos/IMG_001.jpg", jpegName("photos/IMG_001.heic"))
        assertEquals("photo.jpg", jpegName("photo.png"))
        assertEquals("photo.jpg", jpegName("photo"))
        assertEquals("photo.jpg", jpegName("photo."))
        assertEquals(".hidden.jpg", jpegName(".hidden"))
        assertEquals("a/.hidden.jpg", jpegName("a/.hidden"))
        assertEquals("a/b.tar.jpg", jpegName("a/b.tar.gz"))
        assertEquals("a\\photo.jpg", jpegName("a\\photo.webp"))
    }

    @Test
    fun `blank, all-dot and NUL names are not valid`() {
        assertFalse(isValidUploadName(""))
        assertFalse(isValidUploadName("  "))
        assertFalse(isValidUploadName("/"))
        assertFalse(isValidUploadName("."))
        assertFalse(isValidUploadName(".."))
        assertFalse(isValidUploadName("..."))
        assertFalse(isValidUploadName("../a"))
        assertFalse(isValidUploadName("a/../b"))
        assertFalse(isValidUploadName("a/.../b"))
        assertFalse(isValidUploadName("a/ /b"))
        assertFalse(isValidUploadName("a\u0000b"))
    }

    @Test
    fun `no attachments sends the text unchanged`() {
        assertEquals("use it", attachedMessage(emptyList(), "use it"))
    }

    @Test
    fun `attachments mark the outgoing text, one line per file`() {
        assertEquals(
            "[Attached: inbox/photos/IMG_001.jpg]\n\nuse it",
            attachedMessage(listOf("inbox/photos/IMG_001.jpg"), "use it"),
        )
        assertEquals(
            "[Attached: inbox/a.bin]\n[Attached: outbox/b.md]\n\nuse it",
            attachedMessage(listOf("inbox/a.bin", "outbox/b.md"), "use it"),
        )
    }

    @Test
    fun `attachments alone send the markers only`() {
        assertEquals("[Attached: inbox/a.bin]", attachedMessage(listOf("inbox/a.bin"), ""))
    }

    @Test
    fun `attachments dedup by path and remove by path`() {
        val attachments = Attachments()
        attachments.add("inbox/a.bin")
        attachments.add("inbox/a.bin")
        attachments.add("outbox/b.md")
        assertEquals(listOf("inbox/a.bin", "outbox/b.md"), attachments.items.value)
        attachments.removeAll(listOf("inbox/a.bin"))
        assertEquals(listOf("outbox/b.md"), attachments.items.value)
    }

    @Test
    fun `a rename follows the attachment, a retain drops the dead`() {
        val attachments = Attachments()
        attachments.add("inbox/a.bin")
        attachments.add("outbox/b.md")
        attachments.rename("inbox/a.bin", "inbox/c.bin")
        assertEquals(listOf("inbox/c.bin", "outbox/b.md"), attachments.items.value)
        attachments.retain(setOf("inbox/c.bin"))
        assertEquals(listOf("inbox/c.bin"), attachments.items.value)
    }

    @Test
    fun `a delta retain drops dead outbox attachments but keeps inbox ones`() {
        val attachments = Attachments()
        attachments.add("inbox/a.bin")
        attachments.add("outbox/b.md")
        attachments.add("outbox/gone.md")
        attachments.retainOutbox(setOf("outbox/b.md"))
        assertEquals(listOf("inbox/a.bin", "outbox/b.md"), attachments.items.value)
    }
}
