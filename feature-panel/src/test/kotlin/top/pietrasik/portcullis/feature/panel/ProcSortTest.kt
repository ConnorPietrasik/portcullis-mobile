package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.Proc
import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProcSortTest {

    private fun proc(name: String, cpu: Double? = null, rss: Int = 0) = Proc(
        pid = 0,
        name = name,
        rssMib = rss,
        threads = 1,
        cpuPct = cpu?.let(::BigDecimal),
    )

    @Test
    fun `the busiest comes first, by either figure`() {
        val procs = listOf(proc("idle", 1.0, 10), proc("hog", 84.0, 30), proc("middle", 20.0, 20))

        assertEquals(listOf("hog", "middle", "idle"), busiest(procs, ProcSort.Cpu).map { it.name })
        assertEquals(listOf("hog", "middle", "idle"), busiest(procs, ProcSort.Memory).map { it.name })
    }

    // /proc has no cpu figure for a process on the first sample after it is read. That is not a
    // process doing nothing, and putting it at the top of an idle box would be a lie.
    @Test
    fun `a missing reading sorts last rather than as idle`() {
        val procs = listOf(proc("unknown"), proc("busy", 0.0, 10), proc("half", 40.0, 10))

        assertEquals(listOf("half", "busy", "unknown"), busiest(procs, ProcSort.Cpu).map { it.name })
    }

    // Memory is the figure /proc always has, so ordering by it needs no such rule.
    @Test
    fun `memory is ordered by every process the panel can see`() {
        val procs = listOf(proc("small", rss = 12), proc("large", rss = 4096), proc("medium", rss = 512))

        assertEquals(listOf("large", "medium", "small"), busiest(procs, ProcSort.Memory).map { it.name })
    }

    @Test
    fun `the list is capped, and the cap is the caller's to raise`() {
        val procs = (1..12).map { proc("p$it", it.toDouble(), it) }

        assertEquals(10, busiest(procs, ProcSort.Cpu).size)
        assertEquals(12, busiest(procs, ProcSort.Cpu, limit = 12).size)
    }
}
