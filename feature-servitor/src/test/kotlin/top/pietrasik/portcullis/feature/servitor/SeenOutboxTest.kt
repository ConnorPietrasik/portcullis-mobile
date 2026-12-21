package top.pietrasik.portcullis.feature.servitor

import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.feature.servitor.models.OutboxFile

/** Unseen is a version not yet marked: a new path, or the same path rewritten. */
class SeenOutboxTest {

    private fun row(path: String, size: Int = 1, sha: String? = "abc") =
        OutboxFile(path, size, BigDecimal("1797051234.5"), sha, "text/markdown", true)

    @Test
    fun `a listing never seen is unseen, and marking it seen clears it`() {
        val seen = SeenOutbox()
        val outbox = listOf(row("a.md"), row("b.md"))

        assertTrue(seen.hasUnseen("s1", outbox))

        seen.markSeen("s1", outbox)

        assertFalse(seen.hasUnseen("s1", outbox))
    }

    // The sha landing on a version already seen by size+mtime is not a rewrite.
    @Test
    fun `a sha landing on a seen version is not unseen`() {
        val seen = SeenOutbox()
        seen.markSeen("s1", listOf(row("a.md", sha = null)))

        assertFalse(seen.hasUnseen("s1", listOf(row("a.md", sha = "abc"))))
    }

    // A rewrite seen by sha, then the sha dropping back to size+mtime, is still seen.
    @Test
    fun `a seen sha falling back to size+mtime is not unseen`() {
        val seen = SeenOutbox()
        seen.markSeen("s1", listOf(row("a.md", sha = "abc")))

        assertFalse(seen.hasUnseen("s1", listOf(row("a.md", sha = null))))
    }

    @Test
    fun `a rewritten file is unseen again, and sessions do not share seen state`() {
        val seen = SeenOutbox()
        seen.markSeen("s1", listOf(row("a.md")))

        assertTrue(seen.hasUnseen("s1", listOf(row("a.md", size = 9, sha = "zzz"))))
        assertTrue(seen.hasUnseen("s2", listOf(row("a.md"))))
        assertFalse(seen.hasUnseen("s1", emptyList()))
    }
}
