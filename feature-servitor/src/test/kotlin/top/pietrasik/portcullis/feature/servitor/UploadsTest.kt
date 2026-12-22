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
}
