package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import kotlinx.coroutines.Job
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `(gen, seq)` acceptance: what the tracker takes, and what it drops as stale. */
class BrowserTest {

    private fun pointer(seq: Int, gen: Int) = BrowserPointer(seq, gen, 480, 300, "https://example.test", "Example")

    @Test
    fun `the first pointer is accepted`() {
        val tracker = FrameTracker()
        assertTrue(tracker.accept(pointer(1, 1)))
        assertTrue(tracker.accept(pointer(2, 1)))
    }

    @Test
    fun `a seq at or behind the last accepted is dropped`() {
        val tracker = FrameTracker()
        assertTrue(tracker.accept(pointer(3, 1)))
        assertFalse(tracker.accept(pointer(3, 1)))
        assertFalse(tracker.accept(pointer(2, 1)))
    }

    @Test
    fun `a higher gen restarts the seq bookkeeping`() {
        val tracker = FrameTracker()
        assertTrue(tracker.accept(pointer(9, 1)))
        assertTrue(tracker.accept(pointer(1, 2)))
        assertFalse(tracker.accept(pointer(1, 2)))
    }

    @Test
    fun `a lower gen is dropped whatever its seq says`() {
        val tracker = FrameTracker()
        assertTrue(tracker.accept(pointer(1, 2)))
        assertFalse(tracker.accept(pointer(99, 1)))
        assertTrue(tracker.accept(pointer(2, 2)))
    }

    @Test
    fun `a reset forgets the gen and the seq`() {
        val tracker = FrameTracker()
        assertTrue(tracker.accept(pointer(5, 3)))
        tracker.reset()
        assertTrue(tracker.accept(pointer(1, 1)))
    }

    @Test
    fun `a pointer parses its seq and gen, and names its tab`() {
        val parsed = parseBrowserPointer("""{"seq":7,"gen":2,"w":480,"h":300,"bytes":12345,"url":"https://example.test/a","title":"A"}""")
        assertEquals(BrowserPointer(7, 2, 480, 300, "https://example.test/a", "A"), parsed)
    }

    @Test
    fun `a pointer without a seq or a gen is nothing`() {
        assertNull(parseBrowserPointer("""{"gen":1}"""))
        assertNull(parseBrowserPointer("""{"seq":1}"""))
        assertNull(parseBrowserPointer("not json"))
    }

    @Test
    fun `accepting a pointer names the tab on the view`() {
        val view = BrowserView()
        assertTrue(view.accept(pointer(1, 1)))
        assertEquals(pointer(1, 1), view.pointer.value)
        assertFalse(view.accept(pointer(1, 1)))
    }

    @Test
    fun `the frame height is natural until dragged, and the drag is bounded`() {
        val view = BrowserView()
        assertNull(view.frameHeightDp)
        assertEquals(120f, clampFrameHeight(40f))
        assertEquals(800f, clampFrameHeight(900f))
        assertEquals(300f, clampFrameHeight(300f))
    }

    @Test
    fun `clear drops the pointer and the tell-mark`() {
        val view = BrowserView()
        view.accept(pointer(1, 1))
        view.markTold()
        view.clear()
        assertNull(view.pointer.value)
        assertFalse(view.told)
    }

    @Test
    fun `a reset stops the fetch in flight and invalidates its epoch`() {
        val view = BrowserView()
        val epoch = view.beginFetch()
        val job = Job()
        view.fetchJob = job
        view.reset()
        assertTrue(job.isCancelled)
        assertNull(view.fetchJob)
        assertTrue(view.fetchEpoch > epoch)
    }

    @Test
    fun `a reset keeps the pointer and the tell-mark, but re-accepts the same pointer`() {
        val view = BrowserView()
        view.accept(pointer(1, 1))
        view.markTold()
        view.reset()
        assertEquals(pointer(1, 1), view.pointer.value)
        assertTrue(view.told)
        assertTrue(view.accept(pointer(1, 1)))
    }

    @Test
    fun `a clear stops the fetch in flight`() {
        val view = BrowserView()
        val job = Job()
        view.fetchJob = job
        view.clear()
        assertTrue(job.isCancelled)
        assertNull(view.fetchJob)
    }
}
