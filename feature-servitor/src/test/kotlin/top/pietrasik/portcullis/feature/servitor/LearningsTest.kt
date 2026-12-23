package top.pietrasik.portcullis.feature.servitor

import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.feature.servitor.models.Learning

/** Queue grouping and the provenance line, as the screen shows them. */
class LearningsTest {

    private fun row(
        host: String,
        id: String = "a1b2c3d4e5f6",
        board: String = "",
        job: String = "",
        seen: String = "",
        url: String = "",
    ) = Learning(
        id = id,
        host = host,
        title = "Title",
        verified = "verified",
        because = "because",
        board = board,
        job = job,
        url = url,
        seen = seen,
        sid = "s1",
        ts = BigDecimal("1"),
        lastSeen = BigDecimal("1"),
        hits = 1,
        status = Learning.Status.pending,
        decidedAt = null,
        sessionLive = true,
    )

    @Test
    fun `rows group by host, hosts alphabetical, order inside a host kept`() {
        val groups = byHost(
            listOf(row("b.example.com", "1"), row("a.example.com", "2"), row("b.example.com", "3")),
        ) { it.host }

        assertEquals(listOf("a.example.com", "b.example.com"), groups.map { it.first })
        assertEquals(listOf("1", "3"), groups[1].second.map { it.id })
    }

    @Test
    fun `provenance names board, job, date and posting, skipping blanks`() {
        assertEquals(
            "Example · Engineer · 2026-12-01 · https://example.com/j/1",
            learningMeta(row("h", board = "Example", job = "Engineer", seen = "2026-12-01", url = "https://example.com/j/1")),
        )
        assertEquals("Example", learningMeta(row("h", board = "Example")))
        assertNull(learningMeta(row("h")))
    }
}
