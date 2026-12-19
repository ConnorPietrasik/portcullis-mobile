package top.pietrasik.portcullis.feature.panel

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.panel.models.Cpu
import top.pietrasik.portcullis.feature.panel.models.HostInfo
import top.pietrasik.portcullis.feature.panel.models.Metrics
import top.pietrasik.portcullis.feature.panel.models.Net
import top.pietrasik.portcullis.feature.panel.models.Ram
import top.pietrasik.portcullis.feature.panel.models.Swap
import java.io.IOException
import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TraceTest {

    private fun metrics(usagePct: Double?) = Metrics(
        ts = 0,
        host = HostInfo("forge", "6.18.9"),
        gpus = emptyList(),
        cpu = Cpu(cores = 32, model = "x", usagePct = usagePct?.let(::BigDecimal)),
        ram = Ram(),
        swap = Swap(),
        disks = emptyList(),
        load = emptyList(),
        net = Net(ifaces = emptyList()),
        sensors = emptyList(),
    )

    /** One [Poll] per body, a failed attempt standing in for a null. */
    private fun polled(vararg bodies: Metrics?): Flow<Poll<Metrics>> = flow {
        bodies.forEach { body ->
            emit(
                if (body == null) {
                    Poll(failure = PollFailure.Unreachable(IOException("blip")))
                } else {
                    Poll(body)
                },
            )
        }
    }

    @Test
    fun `every answer leaves a reading behind`() = runTest {
        val published = polled(metrics(1.0), metrics(2.0)).traced(10).toList()

        assertEquals(listOf(1, 2), published.map { it.recent.size })
        // The poll that produced them travels along, so a screen never has to hold two states.
        assertEquals(2.0, published.last().poll.body!!.cpu.usagePct?.toDouble())
    }

    // A failed attempt carries no body, and inventing one would draw a dip that never happened.
    @Test
    fun `a failed attempt adds nothing`() = runTest {
        val published = polled(metrics(1.0), null, metrics(3.0)).traced(10).toList()

        assertEquals(listOf(1, 1, 2), published.map { it.recent.size })
    }

    @Test
    fun `a seed is not a reading`() = runTest {
        val published =
            flow {
                emit(Poll(metrics(1.0), seeded = true))
                emit(Poll(metrics(2.0)))
            }.traced(10).toList()

        assertEquals(listOf(0, 1), published.map { it.recent.size })
    }

    @Test
    fun `the buffer stops growing`() = runTest {
        val published = polled(*(1..5).map { metrics(it.toDouble()) }.toTypedArray()).traced(3).toList()

        assertEquals(listOf(1, 2, 3, 3, 3), published.map { it.recent.size })
        assertEquals(listOf(3.0, 4.0, 5.0), published.last().recent.map { it.cpu.usagePct?.toDouble() })
    }

    @Test
    fun `a reading the body did not carry is a gap`() {
        val series = Traced(recent = listOf(metrics(1.0), metrics(null))).series { it.cpu.usagePct?.toDouble() }

        assertEquals(listOf(1.0, null), series)
        assertEquals(emptyList<IntRange>(), segments(series))
    }

    // A gap in the middle is two lines, and one reading on its own is not a line at all.
    @Test
    fun `a gap breaks the trace rather than closing it`() {
        assertEquals(listOf(0..1, 3..5), segments(listOf(1.0, 2.0, null, 4.0, 5.0, 6.0)))
        assertEquals(listOf(0..1), segments(listOf(1.0, 2.0, null, 4.0)))
        assertEquals(emptyList<IntRange>(), segments(listOf(1.0, null, 2.0)))
    }

    // Autoscaling is what makes a two-degree drift visible where a 0…100 axis would flatten it.
    @Test
    fun `a trace is scaled to its own range`() {
        val autoscaled = axisOf(listOf(44.0, 45.0, 44.5), floor = 20.0)

        assertEquals(43.6, autoscaled.min, 0.001)
        assertEquals(45.4, autoscaled.max, 0.001)
    }

    // A ceiling clamps the top of the scale rather than setting it — the padding is what makes a
    // quiet reading fill the height either way.
    @Test
    fun `a ceiling stops the scale running past the top of the reading`() {
        val clamped = axisOf(listOf(95.0, 96.0), floor = 0.0, ceiling = 100.0)

        assertEquals(91.0, clamped.min, 0.001)
        assertEquals(100.0, clamped.max, 0.001)
    }

    // A reading on its own has no range to scale, and a trace with no height draws nothing.
    @Test
    fun `a trace of one reading still has a height`() {
        val single = axisOf(listOf(20.5), floor = 20.0)

        assertEquals(1.0, single.max - single.min, 0.001)
        assertEquals(Axis(0.0, 1.0), axisOf(emptyList()))
    }
}
