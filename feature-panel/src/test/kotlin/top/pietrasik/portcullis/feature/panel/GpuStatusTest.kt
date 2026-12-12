package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.GpuCard
import top.pietrasik.portcullis.feature.panel.models.GpuInstance
import top.pietrasik.portcullis.feature.panel.models.GpuPool
import top.pietrasik.portcullis.feature.panel.models.GpuPoolCard
import top.pietrasik.portcullis.feature.panel.models.GpuReservation
import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.Test

class GpuStatusTest {

    private fun card(
        util: Int? = null,
        edge: Double? = null,
        junction: Double? = null,
        mem: Double? = null,
        rocrIndex: Int = 0,
    ) = GpuCard(
        card = "card0",
        rocrIndex = rocrIndex,
        driver = "amdgpu",
        pciId = "1002:7551",
        pciSlot = "03:00.0",
        utilPct = util,
        tempEdgeC = edge?.let(::BigDecimal),
        tempJunctionC = junction?.let(::BigDecimal),
        tempMemC = mem?.let(::BigDecimal),
    )

    @Test
    fun `a card is described by how busy it is`() {
        assertEquals(GpuState.Idle, gpuState(card(util = 0)))
        assertEquals(GpuState.Light, gpuState(card(util = 4)))
        assertEquals(GpuState.Working, gpuState(card(util = 25)))
        assertEquals(GpuState.Saturated, gpuState(card(util = 90)))
    }

    // The web's warn and crit are a fraction of each sensor's own peak, and the peak differs by
    // sensor, so one reading can be a warning on a card with a junction and a throttle on one
    // without.
    @Test
    fun `heat is read against the sensor the card has`() {
        assertEquals(GpuState.Hot, gpuState(card(junction = 95.0)))
        assertEquals(GpuState.Throttling, gpuState(card(edge = 95.0)))
        assertEquals(GpuState.Hot, gpuState(card(util = 40, edge = 85.0)))
        assertEquals(GpuState.Throttling, gpuState(card(junction = 110.0)))
    }

    // The mem sensor has its own peak and fractions, so a card that is cool at the die can
    // still be running its memory too hot to be fine.
    @Test
    fun `mem heat outranks busyness`() {
        assertEquals(GpuState.Hot, gpuState(card(util = 99, mem = 95.0)))
        assertEquals(GpuState.Throttling, gpuState(card(util = 99, mem = 105.0)))
        assertEquals(GpuState.Saturated, gpuState(card(util = 99, mem = 85.0)))
    }

    // A card doing its job is not a card in trouble, and colouring a busy card the same as a hot
    // one is how a dashboard gets ignored.
    @Test
    fun `heat outranks busyness, and busyness is not heat`() {
        assertEquals(GpuState.Hot, gpuState(card(util = 99, junction = 95.0)))
        assertEquals(GpuState.Saturated, gpuState(card(util = 99, junction = 60.0)))
    }

    @Test
    fun `a card that reports nothing says so`() {
        assertEquals(GpuState.NoReadings, gpuState(card()))
    }

    // The web names a card by the instance holding it, and by that instance's display name rather
    // than the container name, so both ends of that are worth pinning.
    @Test
    fun `a card is named by the instance that has it`() {
        val pool = GpuPool(
            cards = 2,
            pool = listOf(
                GpuPoolCard(index = 0, holder = "vllm", reserved = GpuReservation(`for` = "vllm")),
                GpuPoolCard(index = 1, reserved = GpuReservation(`for` = "gpu-writer")),
                GpuPoolCard(index = 2),
            ),
            instances = listOf(
                GpuInstance(
                    name = "vllm",
                    display = "Qwen 3 235B",
                    cardsNeeded = 1,
                    state = "running",
                    running = true,
                    autostart = true,
                    `private` = false,
                ),
            ),
            autostart = emptyList(),
            warnings = emptyList(),
        )

        val claims = holdersOf(pool)
        // Held now, and shown by its display name rather than the service's.
        assertEquals(Claim("Qwen 3 235B", held = true), claims[0])
        // Reserved for a service that is not up: the same name, and not held.
        assertEquals(Claim("gpu-writer", held = false), claims[1])
        assertNull(claims[2])
    }

    // The readings carry the ledger's reservation and the pool carries who is on the card now, and
    // a service that was given a card and started holds it without the ledger saying so. Reading
    // only one of them is how a box with seven busy cards reports seven free ones.
    @Test
    fun `a card in use is claimed by the pool even when the ledger says nothing`() {
        val pool = GpuPool(
            cards = 2,
            pool = listOf(GpuPoolCard(index = 0, holder = "vllm")),
            instances = emptyList(),
            autostart = emptyList(),
            warnings = emptyList(),
        )
        val cards = listOf(card(rocrIndex = 0), card(rocrIndex = 1))

        assertEquals(Claim("vllm", held = true), claimsOf(cards, pool)[0])
        assertNull(claimsOf(cards, pool)[1])
    }

    // A reservation outlives the service it was given to, so it is a claim — of a card nothing is
    // holding, which is why it is not held.
    @Test
    fun `the ledger's reservation stands in until the pool answers`() {
        val cards = listOf(card(rocrIndex = 0).copy(reservedFor = "gpu-writer"))

        assertEquals(Claim("gpu-writer", held = false), claimsOf(cards, pool = null)[0])
        assertNull(claimsOf(emptyList(), pool = null).keys.firstOrNull())
    }

    @Test
    fun `a service the pool has no display for is named by its own name`() {
        val pool = GpuPool(
            cards = 1,
            pool = listOf(GpuPoolCard(index = 0, holder = "gpu-tp4")),
            instances = emptyList(),
            autostart = emptyList(),
            warnings = emptyList(),
        )

        assertEquals(Claim("gpu-tp4", held = true), holdersOf(pool)[0])
    }
}
