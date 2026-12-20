package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.Actions
import top.pietrasik.portcullis.feature.panel.models.Container
import top.pietrasik.portcullis.feature.panel.models.GpuInstance
import top.pietrasik.portcullis.feature.panel.models.GpuPoolCard
import top.pietrasik.portcullis.feature.panel.models.StackService

/**
 * How the services tab groups what it reads, and the rules its controls follow.
 *
 * The categories are the `panel.category` compose label, so nothing here names a service: a
 * container the label does not cover lands in [OtherCategory], which is a bucket rather than an
 * opinion about what belongs where.
 */

/** Where an unlabelled row lands. The compose file's own label is the only thing that sorts rows. */
internal const val OtherCategory = "Other"

/** The categories worth putting at the top; everything else follows in alphabetical order. */
private val Pinned = listOf("LLM", "Panel", "Web")

/** What a GPU instance's compose service is called, by the convention the pool's own names follow. */
private const val GpuPrefix = "gpu-"

/** A category and the rows under it. */
internal data class Category<T>(val name: String, val rows: List<T>)

internal fun categoryOf(category: String?): String =
    category?.trim()?.takeIf(String::isNotEmpty) ?: OtherCategory

/** [Pinned] first in its own order, then the rest alphabetically, then [OtherCategory] last. */
internal fun orderedCategories(present: Collection<String>): List<String> =
    Pinned.filter { it in present } +
        present.filterNot { it in Pinned || it == OtherCategory }.sorted() +
        listOf(OtherCategory).filter { it in present }

internal fun <T> byCategory(rows: Collection<T>, category: (T) -> String?): List<Category<T>> {
    val grouped = rows.groupBy { categoryOf(category(it)) }
    return orderedCategories(grouped.keys).map { Category(it, grouped.getValue(it)) }
}

/**
 * The services the compose file defines and the host is not running a container for: pruned, or
 * left down by an update on purpose.
 *
 * A container with no `service` is not one of them — the compose file is not what started it.
 */
internal fun withoutContainers(services: List<StackService>, containers: List<Container>): List<StackService> {
    val have = containers.mapNotNull { it.service }.toSet()
    return services.filterNot { it.name in have }
}

/**
 * Whether the ledger's cards and the container's live pins disagree, which is how a card another
 * instance has taken looks from here.
 *
 * Only both being known makes it a drift: an instance that was never assigned, or is not up, has
 * nothing to disagree with. The order of the two lists is not part of it — the same set on either
 * side agrees however it was written.
 */
internal val GpuInstance.drifted: Boolean
    get() = assigned != null && holding != null && assigned.toSet() != holding.toSet()

/**
 * Whether a compose service is one of the GPU instances.
 *
 * Its start has to go through the pool: the container's env is fixed at creation, so starting it
 * outright would put it back on the cards it was created with.
 */
internal fun gpuService(name: String?): Boolean = name?.startsWith(GpuPrefix) == true

/** The cards an instance is seeded with in the picker: what it holds now, else what the ledger has it. */
internal val GpuInstance.seeded: List<Int>
    get() = holding ?: assigned ?: emptyList()

/**
 * Whether the picker fences a card off: one another instance holds, or the ledger has reserved for
 * another.
 *
 * A card the instance already has is never fenced — disabling it would strand the picker with a set
 * it cannot complete — and the server re-checks the fence when the assignment lands.
 */
internal fun GpuPoolCard.fenced(instance: GpuInstance): Boolean {
    if (index in instance.seeded) return false
    val held = holder != null && holder != instance.name
    val reserved = reserved != null && reserved.`for` != instance.name
    return held || reserved
}

/**
 * Whether [service] could take this card as a dedication — which includes a card it already holds
 * or the ledger already reserved for it, the "make the claim official" case the server allows.
 *
 * The server refuses a dedication another instance's hold or another's reservation blocks, so
 * without a service picked yet, only the one card no instance can take is closed: held by one and
 * reserved for another.
 */
internal fun GpuPoolCard.reservableFor(service: String?): Boolean {
    if (service == null) return holder == null || reserved == null || holder == reserved.`for`
    return (holder == null || holder == service) && (reserved == null || reserved.`for` == service)
}

/** The panel-do action a control runs, and so the registry entry its confirm flag comes from. */
internal enum class Privileged(val registry: String) {
    StartContainer("start-container"),
    StopContainer("stop-container"),
    RestartContainer("restart-container"),
    StartService("start-service"),
    GpuApply("gpu-apply"),
    GpuStop("gpu-stop"),
}

/**
 * Whether panel-do says an action asks before it runs.
 *
 * The binary's registry is the only authority on that, so an action it has not answered for asks.
 */
internal fun Actions?.confirms(action: Privileged): Boolean =
    this?.actions?.find { it.name == action.registry }?.confirm ?: true
