package top.pietrasik.portcullis.feature.panel

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.panel.models.GenBatchResult
import top.pietrasik.portcullis.feature.panel.models.GenBatchResults
import top.pietrasik.portcullis.feature.panel.models.GenJobCard
import top.pietrasik.portcullis.feature.panel.models.GenPage
import top.pietrasik.portcullis.feature.panel.models.GenSavedResults
import top.pietrasik.portcullis.feature.panel.models.GenTaggedResults

/**
 * The cards a long press is selecting, by id and in the order they were chosen.
 *
 * Ids rather than cards: the page polls, so the card under the thumb is replaced every few seconds,
 * and every batch route takes ids. One the page has since lost is one the route refuses per id.
 */
internal class Selection {

    private val held = mutableStateListOf<String>()

    /** The chosen ids, in the order they were chosen. */
    val ids: List<String> get() = held

    /** True once anything is chosen, which is what raises the select's row. */
    val active: Boolean get() = held.isNotEmpty()

    /** A long press: the select starts on this card, and joins it while one already stands. */
    fun press(id: String) {
        if (id !in held) held.add(id)
    }

    /** A tap while the select stands. */
    fun toggle(id: String) {
        if (!held.remove(id)) held.add(id)
    }

    /** The rest of the page on top of what is chosen — the batch routes take any ids. */
    fun chooseAll(ids: List<String>) {
        ids.forEach { if (it !in held) held.add(it) }
    }

    /** Takes [ids] out of what is chosen. */
    fun drop(ids: Collection<String>) {
        held.removeAll(ids.toSet())
    }

    fun clear() {
        held.clear()
    }
}

/**
 * One batch call about the whole selection, read in a scope of its own.
 *
 * The screen's scope would cancel the POST when the select ended and the route has probably already
 * written the records by then — as [Curate] does for one card.
 */
internal class Batch {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _busy = mutableStateOf(false)

    /** True while a call is in flight. */
    val busy: Boolean get() = _busy.value

    private val _refusal = mutableStateOf<PollFailure?>(null)

    /** The call's refusal — no answer at all, as opposed to an answer that refused some ids. */
    val refusal: PollFailure? get() = _refusal.value

    private val _refused = mutableStateOf<List<Fix.Refused>>(emptyList())

    /** The ids the route left alone, which arrive inside a 200. */
    val refused: List<Fix.Refused> get() = _refused.value

    /** Runs [call] and hands its fixes to [onto], which is not called when the call never answered. */
    fun run(call: suspend () -> Poll<List<Fix>>, onto: (List<Fix>) -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _refusal.value = null
        _refused.value = emptyList()
        scope.launch {
            val poll = call()
            val came = poll.body
            _busy.value = false
            _refusal.value = poll.failure
            _refused.value = came.orEmpty().filterIsInstance<Fix.Refused>()
            if (came != null) onto(came)
        }
    }
}

/**
 * One id's answer from a batch: what the route changed about its card, or why it left it alone.
 *
 * Every gen batch answers per id inside a 200, so a selection spanning a picture and a video comes
 * back half done and has to say so a card at a time.
 */
internal sealed interface Fix {

    /** The id this is about; a route answers each id once. */
    val id: String

    /** The record lost its files, so its card leaves the page. */
    data class Removed(override val id: String) : Fix

    /** Pinned or unpinned, and [saved] is the mark the record now carries. */
    data class Pinned(override val id: String, val saved: Boolean?) : Fix

    /** Retagged, and [tags] is the whole list the record now carries. */
    data class Retagged(override val id: String, val tags: List<String>) : Fix

    /** The route refused this id and left it alone, saying why. */
    data class Refused(override val id: String, val error: String?) : Fix
}

/**
 * A removal's answers. Only a deletion ends the picture; a canceled job keeps its record as history,
 * and the poll brings its new state.
 */
internal fun GenBatchResults.fixes(): List<Fix> = results.mapNotNull {
    when {
        !it.ok -> Fix.Refused(it.id, it.error)
        it.action == GenBatchResult.Action.deleted -> Fix.Removed(it.id)
        else -> null
    }
}

internal fun GenSavedResults.fixes(): List<Fix> = results.map {
    if (it.ok) Fix.Pinned(it.id, it.saved) else Fix.Refused(it.id, it.error)
}

internal fun GenTaggedResults.fixes(): List<Fix> = results.map {
    if (it.ok) Fix.Retagged(it.id, it.tags.orEmpty()) else Fix.Refused(it.id, it.error)
}

/** A call's answer read as one fix per id, and none at all when the call never answered. */
internal fun <T> Poll<T>.batched(read: (T) -> List<Fix>): Poll<List<Fix>> = Poll(body?.let(read), failure)

/**
 * The page with a batch's answers written into it.
 *
 * A fix lands on the card the page holds now rather than the one the call set out with: the poll
 * ticks while the call is out, and rewriting a whole card would put an older one back.
 */
internal fun GenPage.settled(fixes: List<Fix>): GenPage {
    val byId = fixes.associateBy(Fix::id)
    return copy(
        jobs = jobs
            .filterNot { byId[it.id] is Fix.Removed }
            .map { card ->
                when (val fix = byId[card.id]) {
                    is Fix.Pinned -> card.copy(saved = fix.saved)
                    is Fix.Retagged -> card.copy(tags = fix.tags)
                    else -> card
                }
            },
    )
}

/**
 * The refusals as lines: one per distinct reason, the widest first, and no more than [lines].
 *
 * One reason usually covers many ids, and a line per id would put the same sentence on the screen a
 * dozen times. A refusal that says nothing contributes no line.
 */
internal fun refusalLines(refused: List<Fix.Refused>, lines: Int = 3): List<String> =
    refused.mapNotNull { it.error?.takeIf(String::isNotBlank) }
        .groupingBy { it }.eachCount().entries
        .sortedByDescending { it.value }
        .take(lines)
        .map { (why, ids) -> if (ids > 1) "$why ×$ids" else why }

/** What the chosen cards' artifacts weigh, in bytes, and null when none of them has one. */
internal fun weightOf(chosen: List<GenJobCard>): Long? =
    chosen.sumOf { it.artifact?.propertySize?.toLong() ?: 0L }.takeIf { it > 0L }
