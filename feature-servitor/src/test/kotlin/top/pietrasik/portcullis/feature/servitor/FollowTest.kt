package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** How far back the transcript has to be scrolled before the follow lets go: 100 here.
 * Rows are [ItemHeight] tall with [Gap] between them. Offsets are the layout's: negative
 * when a row is scrolled past the viewport's top. */
class FollowTest {

    @Test
    fun `a drag back within a row adds up`() {
        val follow = Follow(100)
        follow.see(3 to -300)
        follow.see(3 to -250)
        assertTrue(follow.following)
        follow.see(3 to -180)
        assertFalse(follow.following)
    }

    @Test
    fun `the row scrolled past carries its height across the boundary`() {
        val follow = Follow(100)
        follow.see(3 to -10, 4 to 400)
        follow.see(2 to -405, 3 to 5)
        assertTrue(follow.following)
        follow.see(2 to -300, 3 to 110)
        assertFalse(follow.following)
    }

    @Test
    fun `a small forward step across a boundary does not forgive the scroll back`() {
        val follow = Follow(100)
        follow.see(2 to -80, 3 to 330)
        follow.see(1 to -399, 2 to 11)
        assertTrue(follow.following)
        follow.see(2 to 9, 3 to 419)
        assertTrue(follow.following)
        follow.see(1 to -310, 2 to 100)
        assertFalse(follow.following)
    }

    @Test
    fun `further than a row between two passes is past it`() {
        val follow = Follow(100)
        follow.see(3 to -100)
        follow.see(0 to -10)
        assertFalse(follow.following)
    }

    @Test
    fun `a jump over short rows is measured, not assumed past it`() {
        val follow = Follow(100)
        follow.moved(true, listOf(Visible(3, -30, 40, 8), Visible(4, 18, 40, 8)), atTail = false)
        follow.moved(true, listOf(Visible(2, -48, 40, 8), Visible(3, 0, 40, 8)), atTail = false)
        follow.moved(true, listOf(Visible(2, -18, 40, 8), Visible(3, 30, 40, 8)), atTail = false)
        assertTrue(follow.following)
        follow.moved(true, listOf(Visible(2, 32, 40, 8), Visible(3, 80, 40, 8)), atTail = false)
        assertFalse(follow.following)
    }

    @Test
    fun `a forward jump past the whole window starts back fresh`() {
        val follow = Follow(100)
        follow.see(2 to -80, 3 to 330)
        follow.see(1 to -399, 2 to 11)
        assertTrue(follow.following)
        // No overlap with the previous window: a viewport's worth forward, so back resets.
        follow.see(4 to -10, 5 to 400)
        assertTrue(follow.following)
        follow.see(4 to 40, 5 to 450)
        assertTrue(follow.following)
    }

    @Test
    fun `a row growing between passes is not a scroll back`() {
        val follow = Follow(100)
        follow.moved(true, listOf(Visible(2, -390, 400, 10), Visible(3, 20, 400, 10)), atTail = false)
        follow.moved(true, listOf(Visible(2, -390, 500, 10), Visible(3, 120, 500, 10)), atTail = false)
        assertTrue(follow.following)
        follow.moved(true, listOf(Visible(3, -380, 500, 10)), atTail = false)
        assertTrue(follow.following)
    }

    @Test
    fun `a row below the topmost growing between passes is not a scroll back`() {
        val follow = Follow(100)
        follow.moved(true, listOf(Visible(2, -390, 400, 10), Visible(3, 20, 400, 10)), atTail = false)
        // Row 3 grows by 100; row 2, the topmost in both passes, only moved by the 10px drag.
        follow.moved(true, listOf(Visible(2, -380, 400, 10), Visible(3, 30, 500, 10)), atTail = false)
        assertTrue(follow.following)
        follow.moved(true, listOf(Visible(2, -280, 400, 10), Visible(3, 130, 500, 10)), atTail = false)
        assertFalse(follow.following)
    }

    @Test
    fun `a resized viewport is not a scroll`() {
        val follow = Follow(100)
        follow.see(3 to -300)
        follow.moved(false, listOf(Visible(0, -10, ItemHeight, Gap)), atTail = false)
        assertTrue(follow.following)
    }

    @Test
    fun `scrolling toward the tail does not carry the scroll back with it`() {
        val follow = Follow(100)
        follow.see(3 to -20)
        follow.see(3 to -400)
        follow.see(3 to -320)
        assertTrue(follow.following)
        follow.see(3 to -200)
        assertFalse(follow.following)
    }

    @Test
    fun `the tail coming back into view follows again`() {
        val follow = Follow(100)
        follow.see(3 to -400)
        follow.see(3 to -250)
        assertFalse(follow.following)
        follow.moved(true, listOf(Visible(3, -400, ItemHeight, Gap)), atTail = true)
        follow.see(3 to -350)
        assertTrue(follow.following)
    }

    @Test
    fun `atTail resets back and keeps the baseline`() {
        val follow = Follow(100)
        follow.see(3 to -300)
        follow.see(3 to -210)
        follow.moved(true, listOf(Visible(3, -210, ItemHeight, Gap)), atTail = true)
        follow.see(3 to -160)
        assertTrue(follow.following)
        follow.see(3 to -110)
        assertFalse(follow.following)
    }

    private fun Follow.see(vararg items: Pair<Int, Int>) =
        moved(true, items.map { Visible(it.first, it.second, ItemHeight, Gap) }, atTail = false)

    private companion object {
        const val ItemHeight = 400
        const val Gap = 10
    }
}
