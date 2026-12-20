package top.pietrasik.portcullis.feature.servitor

import java.io.IOException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.PollFailure

/** The wording a failure earns. The words are the screen's; the choice is a rule worth pinning. */
class ServitorScreenTest {

    // Library unit tests see every R.string as 0, so the branch is pinned by the sentinel: a
    // refusal must not fall through to the caller's line. Which refusal line it takes is the
    // merged app's business, not this test's.
    @Test
    fun `a refusal does not take the caller's line`() {
        assertNotEquals(ANY, PollFailure.Refused(401, "gone").messageRes(ANY))
        assertNotEquals(ANY, PollFailure.Refused(403, "admins only").messageRes(ANY))
    }

    // A dead link and an answer that carried no list are the same to the phone: nothing to read. The
    // line it falls back to is the caller's, because the two screens read different things.
    @Test
    fun `everything else that left no body reads the same`() {
        assertEquals(ANY, PollFailure.Unreachable(IOException("dead wifi")).messageRes(ANY))
        val noFailure: PollFailure? = null
        assertEquals(ANY, noFailure.messageRes(ANY))
    }

    // A refusal has its own line whatever it named; the caller's is for everything else.
    @Test
    fun `the caller's line is what a failure that is not a refusal gets`() {
        assertEquals(111, PollFailure.Unreachable(IOException("dead wifi")).messageRes(111))
        assertEquals(222, PollFailure.Unreachable(IOException("dead wifi")).messageRes(222))
        val noFailure: PollFailure? = null
        assertEquals(333, noFailure.messageRes(333))
    }

    private companion object {
        /** A stand-in for either screen's own line: these tests are about the choice, not the words. */
        const val ANY = 42
    }
}
