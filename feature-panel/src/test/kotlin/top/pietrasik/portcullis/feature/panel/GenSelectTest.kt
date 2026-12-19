package top.pietrasik.portcullis.feature.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.panel.models.GenBatchResult
import top.pietrasik.portcullis.feature.panel.models.GenBatchResults
import top.pietrasik.portcullis.feature.panel.models.GenJobCard
import top.pietrasik.portcullis.feature.panel.models.GenMedia
import top.pietrasik.portcullis.feature.panel.models.GenPage
import top.pietrasik.portcullis.feature.panel.models.GenSavedResult
import top.pietrasik.portcullis.feature.panel.models.GenSavedResults
import top.pietrasik.portcullis.feature.panel.models.GenTaggedResult
import top.pietrasik.portcullis.feature.panel.models.GenTaggedResults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.math.BigDecimal

/**
 * A long press's select: what it holds, and what the batch routes' answers do to the page they
 * land on.
 */
class GenSelectTest {

    @Test
    fun `a long press starts the select on its own card`() {
        val choosing = Selection()
        assertFalse(choosing.active)
        choosing.press("job-1")
        assertTrue(choosing.active)
        assertEquals(listOf("job-1"), choosing.ids)
    }

    // A long press inside a select that already stands joins it rather than starting over, or
    // reaching for a second card would drop the first.
    @Test
    fun `a long press joins a select that already stands`() {
        val choosing = Selection()
        choosing.press("job-1")
        choosing.press("job-2")
        assertEquals(listOf("job-1", "job-2"), choosing.ids)
    }

    // A long press only ever adds, so reaching for a card that is already chosen does not take it back out.
    @Test
    fun `a long press on a chosen card leaves the select alone`() {
        val choosing = Selection()
        choosing.press("job-1")
        choosing.press("job-1")
        choosing.press("job-2")
        assertEquals(listOf("job-1", "job-2"), choosing.ids)
    }

    @Test
    fun `a tap toggles, and the last one off empties it`() {
        val choosing = Selection()
        choosing.press("job-1")
        choosing.toggle("job-1")
        assertFalse(choosing.active)
        choosing.toggle("job-2")
        choosing.toggle("job-1")
        assertEquals(listOf("job-2", "job-1"), choosing.ids)
    }

    @Test
    fun `choosing all adds the rest of the page and leaves what was chosen alone`() {
        val choosing = Selection()
        choosing.press("job-3")
        choosing.chooseAll(listOf("job-1", "job-2", "job-3"))
        assertEquals(listOf("job-3", "job-1", "job-2"), choosing.ids)
    }

    // The ids a batch settled leave the select; a refusal stays chosen, so a retry has something
    // to act on.
    @Test
    fun `dropping takes out only what the batch settled`() {
        val choosing = Selection()
        choosing.chooseAll(listOf("job-1", "job-2", "job-3"))
        choosing.drop(listOf("job-1", "job-2"))
        assertEquals(listOf("job-3"), choosing.ids)
        choosing.drop(emptyList())
        assertTrue(choosing.active)
    }

    @Test
    fun `a deletion takes its card off the page and nothing else`() {
        val page = page(card("job-1"), card("job-2"))
        val settled = page.settled(listOf(Fix.Removed("job-1")))
        assertEquals(listOf("job-2"), settled.jobs.map(GenJobCard::id))
    }

    // The poll ticks while the call is out, so a fix lands on the card the page holds now — a whole
    // card carried back from the call would put the newer one's state back.
    @Test
    fun `a fix lands on the card the page holds now`() {
        val settled = page(card("job-1", state = GenJobCard.State.running), card("job-2"))
            .settled(listOf(Fix.Pinned("job-1", saved = true)))
        assertEquals(GenJobCard.State.running, settled.jobs[0].state)
        assertTrue(settled.jobs[0].saved == true)
        assertFalse(settled.jobs[1].saved == true)
    }

    @Test
    fun `a retag lands on its own card`() {
        val settled = page(card("job-1"), card("job-2"))
            .settled(listOf(Fix.Retagged("job-1", listOf("fox"))))
        assertEquals(listOf("fox"), settled.jobs[0].tags)
    }

    @Test
    fun `a canceled job keeps its card for the poll to bring back`() {
        val results = GenBatchResults(
            listOf(
                GenBatchResult("job-1", ok = true, action = GenBatchResult.Action.deleted),
                GenBatchResult("job-2", ok = true, action = GenBatchResult.Action.canceled),
                GenBatchResult("job-3", ok = false, error = "no such job"),
            ),
        )
        assertEquals(
            listOf(Fix.Removed("job-1"), Fix.Refused("job-3", "no such job")),
            results.fixes(),
        )
    }

    @Test
    fun `each route's answer is one fix per id`() {
        assertEquals(
            listOf(Fix.Pinned("job-1", saved = false)),
            GenSavedResults(listOf(GenSavedResult("job-1", ok = true, saved = false))).fixes(),
        )
        assertEquals(
            listOf(Fix.Refused("job-1", "no such job")),
            GenSavedResults(listOf(GenSavedResult("job-1", ok = false, error = "no such job"))).fixes(),
        )
        assertEquals(
            listOf(Fix.Retagged("job-1", emptyList())),
            GenTaggedResults(listOf(GenTaggedResult("job-1", ok = true, tags = null))).fixes(),
        )
    }

    // A call that never answered has no body, and reading one out of it would adopt the page and
    // wipe the refusal the screen has to act on.
    @Test
    fun `a call that never answered carries no fixes`() {
        val poll = Poll<GenSavedResults>(failure = PollFailure.Unreachable(IllegalStateException()))
        assertNull(poll.batched { it.fixes() }.body)
    }

    // A selection the route only canceled answers with fixes for none of its ids, and the body
    // still arrived — the select settles on it all the same. A call that never answered, however,
    // settles nothing: the select stays as it was, for the refusal to stand beside.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a body that carries no fixes still settles`() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val batch = Batch()
            var settled: List<Fix>? = null
            batch.run({ Poll(emptyList<Fix>()) }) { settled = it }
            assertEquals(emptyList<Fix>(), settled)

            var missed = false
            batch.run({
                Poll<GenSavedResults>(failure = PollFailure.Unreachable(IllegalStateException())).batched { it.fixes() }
            }) { missed = true }
            assertFalse(missed)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `refusals are one line per reason, the widest first`() {
        val refused = List(4) { Fix.Refused("job-$it", "no picture") } + Fix.Refused("job-9", "no such job")
        assertEquals(listOf("no picture ×4", "no such job"), refusalLines(refused))
        assertEquals(listOf("no picture ×4"), refusalLines(refused, lines = 1))
        assertEquals(listOf("no picture"), refusalLines(listOf(Fix.Refused("job-1", "no picture"))))
        assertEquals(emptyList<String>(), refusalLines(listOf(Fix.Refused("job-1", null))))
    }

    @Test
    fun `what the select weighs comes from the artifacts it has`() {
        assertEquals(3 * BytePerMiB, weightOf(listOf(card("job-1", size = 2 * BytePerMiB), card("job-2", size = BytePerMiB))))
        assertEquals(600 * BytePerKiB, weightOf(listOf(card("job-1", size = 600 * BytePerKiB))))
        assertNull(weightOf(listOf(card("job-1"))))
        assertNull(weightOf(emptyList()))
    }

    private fun page(vararg cards: GenJobCard) = GenPage(cards.toList(), next = null)

    private fun card(
        id: String,
        state: GenJobCard.State = GenJobCard.State.completed,
        size: Long? = null,
    ) = GenJobCard(
        id = id,
        model = "flux",
        kind = GenJobCard.Kind.image,
        prompt = "a fox",
        enhance = false,
        state = state,
        createdAt = BigDecimal.ONE,
        artifact = size?.let { GenMedia("/gen/$id.png", "image/png", it.toInt()) },
    )
}
