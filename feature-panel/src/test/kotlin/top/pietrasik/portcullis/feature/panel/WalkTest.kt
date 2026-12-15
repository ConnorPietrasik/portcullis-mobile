package top.pietrasik.portcullis.feature.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The walk back through the history, and the word it is written as. */
class WalkTest {

    @Test
    fun `a fresh walk is the newest page`() {
        val walk = Walk()

        assertEquals(Walk.Newest, walk.cursor)
        assertFalse(walk.deeper)
        // There is no page above the newest one, so stepping up stands where it is.
        assertEquals(walk, walk.newer())
    }

    @Test
    fun `each page is a step down the walk and back up it`() {
        val walk = Walk().older(121).older(97)

        assertEquals(listOf(Walk.Newest, 121, 97), walk.cursors)
        assertEquals(97, walk.cursor)
        assertTrue(walk.deeper)
        assertEquals(121, walk.newer().cursor)
        assertEquals(Walk(), walk.newer().newer())
    }

    // A walk outlives the rotation that made it, so it is written as one word and read back as one —
    // and a word that is not one is the newest page rather than a crash.
    @Test
    fun `a walk reads back the word it was written as`() {
        val walk = Walk().older(121).older(97)

        assertEquals("0,121,97", walk.text())
        assertEquals(walk, Walk.read(walk.text()))
        assertEquals(Walk(), Walk.read(""))
        assertEquals(Walk(), Walk.read("nonsense"))
    }
}
