package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.panel.models.GenAutotag
import top.pietrasik.portcullis.feature.panel.models.GenJobCard
import top.pietrasik.portcullis.feature.panel.models.GenPage
import top.pietrasik.portcullis.feature.panel.models.GenTarget

/**
 * One job's curation: the pin, its tags, and the auto-tag mark.
 *
 * Every call is the batch endpoint with a single id, so the answer is per id and a job the route
 * refuses says so here rather than failing quietly.
 */
@Composable
internal fun CurationSheet(
    job: GenJobCard,
    vocab: Map<String, Int>,
    target: GenTarget?,
    api: PanelApi,
    onEdited: (GenJobCard) -> Unit,
    onDismiss: () -> Unit,
) {
    val curate = remember(job.id) { Curate() }
    val tags = job.tags.orEmpty()
    // Every tag edit is the same call over one id, however it was raised.
    val retag: (List<String>, List<String>) -> Unit = { add, remove ->
        curate.run(onEdited, { api.tagGenJobs(listOf(job.id), add, remove) }) { answer ->
            val named = answer.body?.results?.singleOrNull()
            when {
                named == null -> Curated()
                !named.ok -> Curated(refused = named.error)
                else -> Curated(job = job.copy(tags = named.tags))
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = {},
        // Every call has landed by the time the sheet closes, so the way out is a mark in the corner
        // rather than a word that promises a cancel.
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("#${job.number}", modifier = Modifier.weight(1f))
                Option(CLOSE, chosen = false, onClick = onDismiss)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Tick(job.saved == true, stringResource(R.string.gen_curate_keep), enabled = !curate.busy) {
                    curate.run(onEdited, { api.saveGenJobs(listOf(job.id), job.saved != true) }) { answer ->
                        val pin = answer.body?.results?.singleOrNull()
                        when {
                            pin == null -> Curated()
                            !pin.ok -> Curated(refused = pin.error)
                            else -> Curated(job = job.copy(saved = pin.saved))
                        }
                    }
                }

                Text(stringResource(R.string.gen_curate_tags), style = MaterialTheme.typography.labelSmall)
                if (tags.isEmpty()) {
                    Footnote(stringResource(R.string.gen_curate_no_tags))
                } else {
                    val added = autoTags(tags, job.autotag?.added)
                    tags.chunked(TagsPerRow).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { tag ->
                                // The ✕ is the removal, and a name the job no longer carries is a no-op
                                // to the route — so a chip another tab already cleared cannot be wrong.
                                val label = if (tag in added) "$AUTO_MARK $tag $CLOSE" else "$tag $CLOSE"
                                Option(label, chosen = false, enabled = !curate.busy) {
                                    retag(emptyList(), listOf(tag))
                                }
                            }
                        }
                    }
                }

                AddTag(job.tags.orEmpty(), vocab, busy = curate.busy) { add -> retag(add, emptyList()) }
                AutotagMark(job, target, curate) {
                    curate.run(onEdited, { api.autotagGenJobs(listOf(job.id)) }) { answer ->
                        val pass = answer.body?.results?.singleOrNull()
                        when {
                            pass == null -> Curated()
                            !pass.ok -> Curated(refused = pass.error)
                            else -> Curated(job = job.copy(autotag = pass.autotag))
                        }
                    }
                }

                // The route's words about the id, or the refusal of the call itself; one or the other.
                Why(curate.refusal, curate.refused)
            }
        },
    )
}

/**
 * A name to add, with the store's vocabulary to pick from.
 *
 * [carried] is what the job or the select already has, so the suggestions narrow to names it does
 * not have.
 */
@Composable
internal fun AddTag(carried: List<String>, vocab: Map<String, Int>, busy: Boolean, onAdd: (List<String>) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val name = normTag(typed)
    val open = !busy

    OutlinedTextField(
        value = typed,
        onValueChange = { typed = it },
        label = { Text(stringResource(R.string.gen_curate_add)) },
        singleLine = true,
        enabled = open,
        modifier = Modifier.fillMaxWidth(),
    )
    if (typed.isNotBlank() && !tagTyped(name)) {
        Footnote(stringResource(R.string.gen_curate_gate), Tone.Crit)
    }
    // Adding what was typed is a control of its own rather than the keyboard's done key: a name that is
    // not a tag yet should stay under the gate's wording instead of vanishing into a keypress.
    Option(
        stringResource(R.string.gen_curate_add_tag),
        chosen = false,
        enabled = open && tagTyped(name),
        onClick = {
            typed = ""
            onAdd(listOf(name))
        },
    )
    // The suggestions are the store's own vocabulary, most used first, and typing narrows them.
    tagSuggestions(carried, vocab, typed).take(Suggestions).chunked(TagsPerRow).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            row.forEach { tag ->
                Option(tag, chosen = false, enabled = open) {
                    typed = ""
                    onAdd(listOf(tag))
                }
            }
        }
    }
}

/**
 * The auto-tag mark — the only way a picture that is already finished gets tagged, and how a `done` one
 * is tagged again.
 *
 * The control stands down where the route would refuse the id: a video has no picture to read, and a
 * failed or canceled job has none coming. Nor while a pass is owed or running, where a second mark
 * would only reset the clock.
 */
@Composable
private fun AutotagMark(job: GenJobCard, target: GenTarget?, curate: Curate, onMark: () -> Unit) {
    val pass = job.autotag
    val owed = pass?.state == GenAutotag.State.pending || pass?.state == GenAutotag.State.running
    val picture = job.kind == GenJobCard.Kind.image &&
        job.state != GenJobCard.State.failed &&
        job.state != GenJobCard.State.canceled
    val reachable = target?.ok == true

    Option(
        stringResource(
            when (pass?.state) {
                GenAutotag.State.pending -> R.string.gen_tagging_soon
                GenAutotag.State.running -> R.string.gen_tagging
                // A landed pass is re-runnable and so is a failed one: the failure is terminal for the
                // pass, and marking the job again is the only retry there is.
                GenAutotag.State.done, GenAutotag.State.failed -> R.string.gen_curate_tag_again
                null -> R.string.gen_curate_tag_now
            },
        ),
        chosen = false,
        enabled = picture && reachable && !owed && !curate.busy,
        onClick = onMark,
    )
    when {
        !picture -> Footnote(stringResource(R.string.gen_curate_tag_no_picture))
        !reachable -> Footnote(
            target?.reason?.takeIf(String::isNotBlank) ?: stringResource(R.string.gen_autotag_no_target),
            Tone.Warn,
        )
        pass?.state == GenAutotag.State.failed ->
            pass.error?.takeIf(String::isNotBlank)?.let { Footnote(it, Tone.Crit) }
    }
}

/**
 * One id's answer from a batch: the card as it now stands, the reason the route refused it, or that
 * there is no record left to stand on.
 */
internal data class Curated(
    val job: GenJobCard? = null,
    val refused: String? = null,
    val gone: Boolean = false,
)

/** The page with [id]'s card replaced by [card], so an edit lands where the poll writes. */
internal fun GenPage.marked(id: String, card: GenJobCard): GenPage =
    copy(jobs = jobs.map { if (it.id == id) card else it })

/** The page without [id]'s card, so a removal lands where the poll writes. */
internal fun GenPage.without(id: String): GenPage = copy(jobs = jobs.filterNot { it.id == id })

/**
 * One call about one job at a time, while its viewer or its sheet stands.
 *
 * The screen's scope would cancel the POST when the sheet went away, and the route has probably
 * already written the record by then — so the answer is read in a scope of its own, the way the
 * composer's queue and the settings' save are.
 */
internal class Curate {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _busy = mutableStateOf(false)

    /** True while a call is in flight. */
    val busy: Boolean get() = _busy.value

    private val _refusal = mutableStateOf<PollFailure?>(null)

    /** The call's refusal — no answer at all, as opposed to an answer that refused this job. */
    val refusal: PollFailure? get() = _refusal.value

    private val _refused = mutableStateOf<String?>(null)

    /** The route's own words about the id, which arrive inside a 200. */
    val refused: String? get() = _refused.value

    private val _gone = mutableStateOf(false)

    /** True once the route has answered that there is no record left to stand on. */
    val gone: Boolean get() = _gone.value

    fun <T> run(
        onEdited: (GenJobCard) -> Unit,
        call: suspend () -> Poll<T>,
        answer: (Poll<T>) -> Curated,
    ) {
        if (_busy.value) return
        _busy.value = true
        _refusal.value = null
        _refused.value = null
        _gone.value = false
        scope.launch {
            val poll = call()
            val came = answer(poll)
            _busy.value = false
            _refusal.value = poll.failure
            _refused.value = came.refused
            _gone.value = came.gone
            came.job?.let(onEdited)
        }
    }
}

private const val Suggestions = 6

/** The mark that takes a name off a job, and closes the sheet. */
private const val CLOSE = "✕"
