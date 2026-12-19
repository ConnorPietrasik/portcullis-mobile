package top.pietrasik.portcullis.feature.servitor

import java.io.IOException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.ui.R as UiR

/** The wording a failure earns. The words are the screen's; the choice is a rule worth pinning. */
class ServitorScreenTest {

    @Test
    fun `only a refused session outranks the refusal it is`() {
        assertEquals(UiR.string.session_gone, PollFailure.Refused(401, "gone").messageRes)
        assertEquals(R.string.servitor_refused, PollFailure.Refused(403, "admins only").messageRes)
    }

    // A dead link and an answer that carried no list are the same to the phone: no sessions to read.
    @Test
    fun `everything else that left no body reads the same`() {
        assertEquals(R.string.servitor_unreadable, PollFailure.Unreachable(IOException("dead wifi")).messageRes)
        val noFailure: PollFailure? = null
        assertEquals(R.string.servitor_unreadable, noFailure.messageRes)
    }
}
