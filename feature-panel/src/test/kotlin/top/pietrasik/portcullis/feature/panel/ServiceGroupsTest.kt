package top.pietrasik.portcullis.feature.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.panel.models.Action
import top.pietrasik.portcullis.feature.panel.models.Actions
import top.pietrasik.portcullis.feature.panel.models.Container
import top.pietrasik.portcullis.feature.panel.models.Containers
import top.pietrasik.portcullis.feature.panel.models.GpuInstance
import top.pietrasik.portcullis.feature.panel.models.GpuPoolCard
import top.pietrasik.portcullis.feature.panel.models.GpuReservation
import top.pietrasik.portcullis.feature.panel.models.StackService
import top.pietrasik.portcullis.feature.panel.models.StackServices

class ServiceGroupsTest {

    private fun container(service: String?, category: String?) = Container(
        id = "0123456789ab",
        name = service ?: "unlabelled",
        `private` = false,
        image = "an-image:latest",
        state = "running",
        status = "Up About an hour",
        service = service,
        category = category,
    )

    private fun defined(name: String, category: String) =
        StackService(name = name, image = "an-image:latest", display = name, restart = "no", category = category)

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/panel/$name.json")).readBytes().decodeToString()

    private fun instance(assigned: List<Int>?, holding: List<Int>?) = GpuInstance(
        name = "gpu-tp2",
        display = "LLM TP2",
        cardsNeeded = 2,
        state = "running",
        running = true,
        autostart = false,
        `private` = false,
        assigned = assigned,
        holding = holding,
    )

    @Test
    fun `the label is the category, and the blank ones are not`() {
        assertEquals("LLM", categoryOf("LLM"))
        assertEquals("LLM", categoryOf("  LLM  "))
        assertEquals(OtherCategory, categoryOf(null))
        assertEquals(OtherCategory, categoryOf(" "))
    }

    // A pinned category nobody is in must not appear as an empty group above the real ones.
    @Test
    fun `the pinned categories come first and the rest alphabetically`() {
        val present = listOf("Search", OtherCategory, "Gen", "Web", "Panel", "LLM")

        assertEquals(listOf("LLM", "Panel", "Web", "Gen", "Search", OtherCategory), orderedCategories(present))
        assertEquals(listOf("Panel", "Search"), orderedCategories(listOf("Search", "Panel")))
    }

    @Test
    fun `a group holds its rows in the order the panel listed them`() {
        val containers = listOf(
            container("searxng", "Search"),
            container("traefik", "Panel"),
            container("gpu-tp2", "LLM"),
            container("portfolio", null),
        )

        assertEquals(
            listOf("LLM" to listOf("gpu-tp2"), "Panel" to listOf("traefik"), "Search" to listOf("searxng"), OtherCategory to listOf("portfolio")),
            byCategory(containers) { it.category }.map { it.name to it.rows.map { c -> c.service!! } },
        )
    }

    // A container the compose file does not define is not a service to bring up; the label is the
    // only thing that says a name belongs to the deployed stack.
    @Test
    fun `only the defined services with no container are missing`() {
        val defined = listOf(defined("gpu-tp2-3", "LLM"), defined("traefik", "Panel"))
        val containers = listOf(container("traefik", "Panel"), container(null, "Panel"))

        assertEquals(listOf("gpu-tp2-3"), withoutContainers(defined, containers).map { it.name })
    }

    // The fixtures are the payloads the panel answers with: a container labelled differently from
    // the stack's own name would read as a service left down. gpu-tp2-3 is the pruned one.
    @Test
    fun `the shipped fixtures agree on the compose service name`() {
        val defined = apiJson.decodeFromString(StackServices.serializer(), fixture("stack-services")).services
        val running = apiJson.decodeFromString(Containers.serializer(), fixture("containers")).containers

        assertEquals(listOf("gpu-tp2-3"), withoutContainers(defined, running).map { it.name })
    }

    // Only both being known makes it a drift: an instance that was never assigned, or is not up,
    // has nothing to disagree with.
    @Test
    fun `drift is the ledger and the container disagreeing about a card`() {
        assertTrue(instance(listOf(0, 1), listOf(0, 2)).drifted)
        assertFalse(instance(listOf(0, 1), listOf(0, 1)).drifted)
        assertFalse(instance(null, null).drifted)
        assertFalse(instance(listOf(0), null).drifted)
    }

    // The same set on either side agrees however it was written.
    @Test
    fun `drift is the set of cards, not their order`() {
        assertFalse(instance(listOf(1, 0), listOf(0, 1)).drifted)
        assertTrue(instance(listOf(0, 1), listOf(1, 0, 2)).drifted)
    }

    @Test
    fun `only a gpu- name is one of the pool's instances`() {
        assertTrue(gpuService("gpu-tp2"))
        assertFalse(gpuService("tp2"))
        assertFalse(gpuService("writer"))
        assertFalse(gpuService(null))
    }

    // A card the instance already has is never fenced: disabling it would leave the picker with a
    // set it cannot complete, and the server re-checks the fence when the assignment lands.
    @Test
    fun `the picker fences another's card and never one this instance already has`() {
        val mine = instance(listOf(0, 1), listOf(0, 1))

        assertTrue(GpuPoolCard(index = 2, holder = "gpu-tp4").fenced(mine))
        assertTrue(GpuPoolCard(index = 3, reserved = GpuReservation(`for` = "gpu-tp4")).fenced(mine))
        assertFalse(GpuPoolCard(index = 1, holder = "gpu-tp4").fenced(mine))
        assertFalse(GpuPoolCard(index = 4).fenced(mine))
        // Held by this instance, and reserved for it: neither is another's claim.
        assertFalse(GpuPoolCard(index = 0, holder = "gpu-tp2").fenced(mine))
        assertFalse(GpuPoolCard(index = 5, reserved = GpuReservation(`for` = "gpu-tp2")).fenced(mine))
    }

    // The server refuses a dedication another instance's hold or another's reservation blocks —
    // and allows the one that makes a running instance's claim official.
    @Test
    fun `a dedication is open to the instance that could own the card`() {
        val free = GpuPoolCard(index = 0)
        val held = GpuPoolCard(index = 1, holder = "gpu-tp2")
        val reserved = GpuPoolCard(index = 2, reserved = GpuReservation(`for` = "gpu-tp2"))
        val heldAndReserved = GpuPoolCard(index = 3, holder = "gpu-tp2", reserved = GpuReservation(`for` = "gpu-tp2"))
        val heldAndDedicatedElsewhere = GpuPoolCard(index = 4, holder = "gpu-tp2", reserved = GpuReservation(`for` = "gpu-tp4"))

        assertTrue(free.reservableFor("gpu-tp2"))
        // The make-it-official case: the owner may dedicate the card it already holds or holds by reservation.
        assertTrue(held.reservableFor("gpu-tp2"))
        assertTrue(reserved.reservableFor("gpu-tp2"))
        assertTrue(heldAndReserved.reservableFor("gpu-tp2"))
        // Another's claim blocks.
        assertFalse(held.reservableFor("gpu-tp4"))
        assertFalse(reserved.reservableFor("gpu-tp4"))
        assertFalse(heldAndReserved.reservableFor("gpu-tp4"))
        assertFalse(heldAndDedicatedElsewhere.reservableFor("gpu-tp2"))
        assertFalse(heldAndDedicatedElsewhere.reservableFor("gpu-tp4"))
        // No service picked yet: any card one instance could take is open, and the one card no
        // instance can take is the held-and-dedicated-elsewhere one.
        assertTrue(free.reservableFor(null))
        assertTrue(held.reservableFor(null))
        assertTrue(reserved.reservableFor(null))
        assertTrue(heldAndReserved.reservableFor(null))
        assertFalse(heldAndDedicatedElsewhere.reservableFor(null))
    }

    // An instance that is not up holds nothing, so the picker seeds it with what the ledger has it.
    @Test
    fun `the picker seeds a stopped instance with the ledger's cards`() {
        assertEquals(listOf(0, 1), instance(listOf(0, 1), null).seeded)
        assertEquals(listOf(2), instance(null, listOf(2)).seeded)
        assertEquals(emptyList<Int>(), instance(null, null).seeded)
    }

    @Test
    fun `the registry says which actions ask, and silence asks`() {
        val registry = Actions(
            listOf(
                action("start-container", confirm = false),
                action("stop-container", confirm = true),
            ),
        )

        assertFalse(registry.confirms(Privileged.StartContainer))
        assertTrue(registry.confirms(Privileged.StopContainer))
        // Not in the registry, and no registry at all: asking is the safe reading of neither.
        assertTrue(registry.confirms(Privileged.GpuStop))
        assertTrue(null.confirms(Privileged.StopContainer))
    }

    private fun action(name: String, confirm: Boolean) = Action(
        name = name,
        summary = "",
        group = "containers",
        arity = 1,
        patterns = emptyList(),
        timeoutSec = 60,
        confirm = confirm,
    )
}
