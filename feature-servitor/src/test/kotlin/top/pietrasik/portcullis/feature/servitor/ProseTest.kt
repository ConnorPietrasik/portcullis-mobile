package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** What a live prose part feeds the streaming state: only the new suffix, or a restart. */
class ProseTest {

    @Test
    fun `an extension feeds only the new suffix`() {
        assertEquals(" world", proseSuffix("hello", "hello world"))
    }

    @Test
    fun `the first body feeds whole`() {
        assertEquals("hello", proseSuffix("", "hello"))
    }

    @Test
    fun `an unchanged body feeds nothing`() {
        assertEquals("", proseSuffix("hello", "hello"))
    }

    @Test
    fun `a correction restarts`() {
        assertNull(proseSuffix("hello world", "hello there"))
    }

    @Test
    fun `a shorter body restarts`() {
        assertNull(proseSuffix("hello world", "hello"))
    }
}
