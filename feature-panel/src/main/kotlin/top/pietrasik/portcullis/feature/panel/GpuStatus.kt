package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.GpuCard
import top.pietrasik.portcullis.feature.panel.models.GpuPool
import java.math.BigDecimal

/**
 * What a card is doing, in the web Overview's words and at its temperatures.
 *
 * The two screens are read by the same person, and a phone calling 95°C fine while the browser
 * calls the same card HOT is worse than either being wrong on its own.
 */
enum class GpuState { Idle, Light, Working, Saturated, Hot, Throttling, NoReadings }

/** The temperature that matters: junction throttles the card, edge is what a card without one has. */
fun gpuTemp(card: GpuCard): BigDecimal? = card.tempJunctionC ?: card.tempEdgeC

/**
 * Who a card is with. [held] tells the two claims apart: a service holds the card now, or the
 * ledger has it reserved for one that may well be stopped.
 */
internal data class Claim(val name: String, val held: Boolean)

/** The pool's holders, by the card index the pool counts in. */
internal fun holdersOf(pool: GpuPool): Map<Int, Claim> {
    val display = pool.instances.associate { it.name to it.display }
    return pool.pool.mapNotNull { card ->
        val holder = card.holder
        val service = holder ?: card.reserved?.`for`
        if (service == null) null else card.index to Claim(display[service] ?: service, held = holder != null)
    }.toMap()
}

/**
 * Who has each card, by the index [gpuLabel] counts in.
 *
 * The pool's holder where it has one, and the ledger's reservation where the pool has not answered
 * or does not list the card: a stopped service still holds its reservation, so the two are not the
 * same question and only one of them says who is on the card *now*.
 *
 * A card nobody has claimed is absent rather than mapped to nothing, because "free" would be a lie
 * on either count.
 */
internal fun claimsOf(cards: List<GpuCard>, pool: GpuPool?): Map<Int, Claim> {
    val held = pool?.let(::holdersOf).orEmpty()
    return cards.mapNotNull { card ->
        val claim = held[card.rocrIndex] ?: card.reservedFor?.let { Claim(it, held = false) }
        claim?.let { card.rocrIndex to it }
    }.toMap()
}

fun gpuState(card: GpuCard): GpuState {
    // Warn and crit are fractions of the sensor the card has — 120°C junction, 110°C edge, 110°C
    // mem — so the peaks and the fractions live in [Levels] and are not written down twice here.
    val die = if (card.tempJunctionC != null) Levels.junction else Levels.edge
    val temp = gpuTemp(card)?.toDouble()
    val mem = card.tempMemC?.toDouble()
    val util = card.utilPct?.toDouble()
    return when {
        die.tone(temp) == Tone.Crit -> GpuState.Throttling
        Levels.memTemp.tone(mem) == Tone.Crit -> GpuState.Throttling
        die.tone(temp) == Tone.Warn -> GpuState.Hot
        Levels.memTemp.tone(mem) == Tone.Warn -> GpuState.Hot
        util == null -> GpuState.NoReadings
        util >= SATURATED_PCT -> GpuState.Saturated
        util >= WORKING_PCT -> GpuState.Working
        util > LIGHT_PCT -> GpuState.Light
        else -> GpuState.Idle
    }
}

/**
 * Whether the card is hot enough to be a fault rather than work. The pane says so by colouring the
 * temperature, not by a word: the slot beside a card's label names who has it.
 */
val GpuState.alarming: Boolean
    get() = this == GpuState.Hot || this == GpuState.Throttling

/** A card working hard is working, not broken: only heat is a fault here. */
private const val SATURATED_PCT = 90
private const val WORKING_PCT = 25
private const val LIGHT_PCT = 3
