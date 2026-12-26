package top.pietrasik.portcullis.feature.panel

import androidx.annotation.StringRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.source.MediaSource
import coil3.ImageLoader
import coil3.compose.AsyncImage
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.LocalBodyTop
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.feature.panel.models.GenAutotag
import top.pietrasik.portcullis.feature.panel.models.GenCounts
import top.pietrasik.portcullis.feature.panel.models.GenJobCard
import top.pietrasik.portcullis.feature.panel.models.GenOverview
import top.pietrasik.portcullis.feature.panel.models.GenPage
import top.pietrasik.portcullis.feature.panel.models.GenSweep
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * The gallery: one page of `GET /gen/jobs` as cards, newest first, through a filter, a search and a
 * walk back into it.
 *
 * A job and a picture are one thing here — the state, the pin and the tags are the picture's — so a
 * card carries both rather than the screen offering two ways to ask the same question.
 *
 * [scroll] is the screen's own scroll: a turn puts it back at the page controls rather than
 * leaving it wherever the page that went away ended.
 */
@Composable
internal fun GallerySection(
    api: PanelApi,
    cadences: PollCadences,
    images: ImageLoader,
    sources: MediaSource.Factory,
    overview: GenOverview?,
    listed: Int,
    scroll: ScrollState,
    open: Boolean,
    onSessionGone: () -> Unit,
    onToggle: () -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf(GenFilter.All) }
    var reach by rememberSaveable { mutableStateOf(Reach.Day) }
    var typed by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    var curating by rememberSaveable { mutableStateOf<String?>(null) }
    var tagging by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    // The search box and a card's sweep mark ask the same question, so both go through one door.
    val search: (String) -> Unit = { query = it; typed = it }
    val since = remember(reach) { reach.cutoff() }
    val batch = remember { Batch() }
    val context = LocalContext.current
    val zip = remember(api) { Download(context.applicationContext) }

    // The cursors belong to the question that minted them, so a new filter, window or search starts
    // a fresh walk rather than resuming one into a page it does not belong to — and the select with
    // it, since its ids are the page's.
    var walk by rememberSaveable(filter, reach, query, stateSaver = WalkSaver) { mutableStateOf(Walk()) }

    val asked = Question(filter, since, listed, walk.cursor, query)
    val choosing = rememberSaveable(asked, saver = SelectionSaver) { Selection() }
    val page = polled(api, cadences, PanelPoll.GenJobs, open, asked) {
        millis -> genJobs(filter, since, listed, walk.cursor, query, intervalMillis = millis)
    }
    RefusalEffect(page.value.failure.isSessionGone, onSessionGone)

    // A turn empties the page and drags the scroll to the top with it: a stepped walk is
    // remembered, and the row under the cards puts the scroll back once the new page has landed.
    val bodyTop = LocalBodyTop.current
    var anchor by remember { mutableIntStateOf(0) }
    var stepped by remember(filter, reach, query) { mutableStateOf<Walk?>(null) }
    val step: (Walk) -> Unit = { stepped = it; walk = it }
    val restore = rememberCoroutineScope()

    RefusalEffect(batch.refusal.isSessionGone, onSessionGone)
    RefusalEffect(zip.failure.isSessionGone, onSessionGone)

    // What the select is on, in the page's own order.
    val held = choosing.ids
    val chosen = page.value.body?.jobs.orEmpty().filter { it.id in held }
    val all = page.value.body?.jobs.orEmpty().map { it.id }

    // A batch's answers land on the page the poll writes, and only the ids the call set out with
    // leave the select — a select made while the call was out is left alone. What the route refused
    // stays chosen, so the refusal is still beside the cards it is about.
    val settle: (List<String>, List<Fix>) -> Unit = { acted, fixes ->
        page.value.body?.let { body ->
            page.adopt(body.settled(fixes))
            val refused = fixes.filterIsInstance<Fix.Refused>().map { it.id }.toSet()
            choosing.drop(acted.filterNot { it in refused })
            // The sheet was about the selection this replaced, so it does not stand over the next one.
            tagging = false
        }
    }

    // The dialogs were about a select, so a select the page no longer holds takes the request to
    // raise them with it, rather than meeting the next select it is raised over.
    LaunchedEffect(page.value.body != null, chosen, held) {
        if (page.value.body == null) return@LaunchedEffect
        if (chosen.isEmpty()) tagging = false
        if (held.isEmpty()) deleting = false
    }

    // The title is the fold's way in and the slab's body is not: a tap that misses one of the many
    // controls in here should do nothing rather than shut the gallery.
    Slab {
        Header(stringResource(R.string.gen_gallery), open, onToggle)
        if (open) {
            FilterRow(overview?.counts, filter) { filter = it }
            ReachRow(reach) { reach = it }
            Search(overview?.tags.orEmpty(), typed, onType = { typed = it }, onCommit = search)

            // A search the route cannot parse answers 400 naming the position, and the window it
            // refused is still on screen — so the reason goes under the field, not in its place.
            (page.value.failure as? PollFailure.Refused)?.detail?.let { Footnote(it, Tone.Crit) }

            if (choosing.active) {
                SelectRow(
                    choosing = choosing,
                    batch = batch,
                    chosen = chosen,
                    all = all,
                    api = api,
                    zip = zip,
                    settle = settle,
                    onTag = { tagging = true },
                    onAskDelete = { deleting = true },
                )
            }

            PageRow(page.value.body, walk, onStep = step, modifier = Modifier.onGloballyPositioned {
                // Unscrolled: only the controls above it moving change it.
                anchor = it.positionInWindow().y.roundToInt() - scroll.value
            })

            val progressOf = remember(overview) { overview?.active.orEmpty().associate { it.id to it.progress } }
            States(page.value) { body ->
                if (body.jobs.isEmpty()) {
                    EmptyState(stringResource(nothingFound(query, filter, reach)))
                } else {
                    Cards(
                        body.jobs,
                        api,
                        images,
                        progressOf,
                        held,
                        // A tap is the select's while one stands, so reaching for a second card does
                        // not open the one under the thumb.
                        onOpen = { id -> if (choosing.active) choosing.toggle(id) else viewing = id },
                        onChoose = choosing::press,
                        onSweep = { id -> if (!choosing.active) search("$SWEEP_FILTER$id") },
                    )
                }
            }

            // The row stands at both ends: at the widest page a gallery runs to many screens, and
            // paging off the last card should not cost a flick back up to the first.
            PageRow(page.value.body, walk, onStep = step, modifier = Modifier.onGloballyPositioned {
                // The landed page has moved this row, so the scroll can reach the anchor now.
                if (page.value.body != null && walk == stepped) {
                    stepped = null
                    restore.launch { scroll.scrollTo(anchor - bodyTop.value) }
                }
            })
        }

        // A card is read back out of the page rather than held here, so an edit lands on the screen
        // through the same body the poll writes and the cell behind it agrees.
        val adopt: (String, GenJobCard) -> Unit = { id, card ->
            page.value.body?.let { page.adopt(it.marked(id, card)) }
        }

        viewing?.let { id ->
            page.value.body?.jobs?.firstOrNull { it.id == id }?.let { job ->
                GenViewer(
                    job = job,
                    api = api,
                    images = images,
                    sources = sources,
                    onCurate = { curating = id },
                    onClosed = { viewing = null },
                    onGone = { page.value.body?.let { body -> page.adopt(body.without(id)) } },
                    onSessionGone = onSessionGone,
                )
            }
        }

        curating?.let { id ->
            page.value.body?.jobs?.firstOrNull { it.id == id }?.let { job ->
                CurationSheet(
                    job = job,
                    vocab = overview?.tags.orEmpty(),
                    target = overview?.autotagTarget,
                    api = api,
                    // The page is read again when the edit lands: the poll may have moved it since the
                    // sheet was raised, and an edit applied to a stale body would undo that tick.
                    onEdited = { edited -> adopt(id, edited) },
                    onDismiss = { curating = null },
                )
            }
        }

        // Both stand while there is something to act on, so a select the route emptied takes the
        // dialog that was about it with it.
        if (tagging && chosen.isNotEmpty()) {
            BatchTagSheet(
                chosen = chosen,
                vocab = overview?.tags.orEmpty(),
                batch = batch,
                retag = { add, drop ->
                    val acted = held.toList()
                    batch.run({ api.tagGenJobs(acted, add, drop).batched { it.fixes() } }) { settle(acted, it) }
                },
                onDismiss = { tagging = false },
            )
        }

        if (deleting && held.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { deleting = false },
                confirmButton = {
                    TextButton(onClick = {
                        deleting = false
                        val acted = held.toList()
                        batch.run({ api.removeGenJobs(acted).batched { it.fixes() } }) { settle(acted, it) }
                    }) { Text(stringResource(R.string.gen_view_delete)) }
                },
                dismissButton = {
                    TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.panel_cancel)) }
                },
                text = {
                    Text(
                        LocalResources.current.getQuantityString(
                            R.plurals.gen_select_delete_ask,
                            held.size,
                            held.size,
                        ),
                    )
                },
            )
        }
    }
}

/**
 * What a select can do: what it weighs, and the batch calls over it.
 *
 * It stands under the search rather than in a bar over the cards, which would cover the pictures
 * being chosen, and clear of the filter chips, which are another question about the same page. A
 * control stands down while the call it would make is in flight, which is this app's one signal for
 * waiting.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectRow(
    choosing: Selection,
    batch: Batch,
    chosen: List<GenJobCard>,
    all: List<String>,
    api: PanelApi,
    zip: Download,
    settle: (List<String>, List<Fix>) -> Unit,
    onTag: () -> Unit,
    onAskDelete: () -> Unit,
) {
    val open = !batch.busy
    val ids = choosing.ids.toList()
    val weight = weightOf(chosen)?.let { filesize(it) }
    // Unpinning is offered only where every chosen card is already pinned, so the word never has to
    // mean "whatever the majority wants".
    val unpin = chosen.isNotEmpty() && chosen.all { it.saved == true }

    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        val count = stringResource(R.string.gen_select_chosen, choosing.ids.size)
        Footnote(listOfNotNull(count, weight).joinToString(" $DASH "), modifier = Modifier.weight(1f))
        Option(stringResource(R.string.gen_select_all), chosen = false, enabled = open) { choosing.chooseAll(all) }
        Option(CLOSE, chosen = false, enabled = open, onClick = choosing::clear)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Option(
            stringResource(if (unpin) R.string.gen_select_unkeep else R.string.gen_select_keep),
            chosen = false,
            enabled = open && chosen.isNotEmpty(),
        ) {
            batch.run({ api.saveGenJobs(ids, !unpin).batched { it.fixes() } }) { settle(ids, it) }
        }
        Option(
            stringResource(R.string.gen_curate_tags),
            chosen = false,
            enabled = open && chosen.isNotEmpty(),
            onClick = onTag,
        )
        Option(
            stringResource(if (zip.busy) R.string.gen_view_saving else R.string.gen_view_download),
            chosen = false,
            enabled = open && weight != null && !zip.busy,
        ) {
            zip.run(archiveName(), "application/zip") { api.archiveGenJobs(ids, it) }
        }
        Option(
            stringResource(R.string.gen_view_delete),
            chosen = false,
            enabled = open && chosen.isNotEmpty(),
            onClick = onAskDelete,
        )
    }

    zip.saved?.let { Footnote(stringResource(R.string.gen_view_saved, it), Tone.Fine) }
    // A refusal names itself; anything else that stopped the bytes only says they did not land.
    when (val stopped = zip.failure) {
        null -> Unit
        is PollFailure.Refused -> Why(stopped)
        else -> Footnote(stringResource(R.string.gen_view_download_failed), Tone.Crit)
    }
    Why(batch.refusal)
    refusalLines(batch.refused).forEach { Footnote(it, Tone.Crit) }
}

/**
 * Tags across a select: the store's vocabulary to pick from, a name to type, and the names the
 * chosen cards already carry to drop.
 */
@Composable
private fun BatchTagSheet(
    chosen: List<GenJobCard>,
    vocab: Map<String, Int>,
    batch: Batch,
    retag: (List<String>, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val carried = chosen.flatMap { it.tags.orEmpty() }.distinct()
    val add: (List<String>) -> Unit = { retag(it, emptyList()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = {},
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.gen_select_chosen, chosen.size), modifier = Modifier.weight(1f))
                Option(CLOSE, chosen = false, onClick = onDismiss)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (carried.isEmpty()) {
                    Footnote(stringResource(R.string.gen_curate_no_tags))
                } else {
                    carried.chunked(TagsPerRow).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { tag ->
                                Option("$tag $CLOSE", chosen = false, enabled = !batch.busy) {
                                    retag(emptyList(), listOf(tag))
                                }
                            }
                        }
                    }
                }

                AddTag(carried, vocab, busy = batch.busy, onAdd = add)
                Why(batch.refusal)
                refusalLines(batch.refused).forEach { Footnote(it, Tone.Crit) }
            }
        },
    )
}

/**
 * Which wording an empty window gets: anything narrowed matches nothing, and only a store with
 * nothing in it is empty.
 */
private fun nothingFound(query: String, filter: GenFilter, reach: Reach): Int = when {
    query.isNotBlank() -> R.string.gen_no_match_search
    filter != GenFilter.All || reach != Reach.All -> R.string.gen_no_match
    else -> R.string.gen_no_jobs
}

/** What the window was asked, so a new question starts empty rather than showing the last answer under it. */
private data class Question(val filter: GenFilter, val since: Long, val limit: Int, val cursor: Int, val query: String)

/**
 * The field, and the store's own vocabulary to ask with.
 *
 * The query is committed rather than followed keystroke by keystroke: every change would be a new
 * question, and a new question is a new request on a metered link.
 */
@Composable
private fun Search(vocab: Map<String, Int>, typed: String, onType: (String) -> Unit, onCommit: (String) -> Unit) {
    OutlinedTextField(
        value = typed,
        onValueChange = onType,
        label = { Text(stringResource(R.string.gen_search)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onCommit(typed) }),
        trailingIcon = { if (typed.isNotBlank()) Option(CLOSE, chosen = false) { onCommit("") } },
        modifier = Modifier.fillMaxWidth(),
    )
    // A bare word is a tag, and the vocabulary arrives most used first — so the likeliest question on
    // a phone is one tap rather than a typed expression.
    if (typed.isBlank()) {
        tagSuggestions(emptyList(), vocab, "").take(Suggestions).chunked(TagsPerRow).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { tag -> Option(tag, chosen = false) { onCommit(tag) } }
            }
        }
    }
}

/**
 * The window as rows of two cards rather than a `LazyVerticalGrid`: the screen is one scrolling
 * column, and a lazy grid inside it is handed an infinite height.
 */
@Composable
private fun Cards(
    jobs: List<GenJobCard>,
    api: PanelApi,
    images: ImageLoader,
    progressOf: Map<String, BigDecimal?>,
    held: List<String>,
    onOpen: (String) -> Unit,
    onChoose: (String) -> Unit,
    onSweep: (String) -> Unit,
) {
    jobs.chunked(PerRow).forEach { row ->
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Gutter)) {
            row.forEach { job ->
                Card(
                    job = job,
                    progress = progressOf[job.id],
                    chosen = job.id in held,
                    api = api,
                    images = images,
                    modifier = Modifier.weight(1f),
                    onOpen = { onOpen(job.id) },
                    onChoose = { onChoose(job.id) },
                    onSweep = onSweep,
                )
            }
            // An odd card out keeps its neighbour's width rather than the whole row's.
            if (row.size < PerRow) Spacer(Modifier.weight(1f))
        }
    }
}

/**
 * One card: the picture, what it is doing over it, and the words under it. A failure wears a rim, and
 * its reason stays in the card's own lines.
 *
 * A long press is the select's way in, so the card takes both gestures and a chosen one wears the
 * accent over the failure's rim — the rim's reason is still in the card's lines either way.
 */
@Composable
private fun Card(
    job: GenJobCard,
    progress: BigDecimal?,
    chosen: Boolean,
    api: PanelApi,
    images: ImageLoader,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onChoose: () -> Unit,
    onSweep: (String) -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val haptics = LocalHapticFeedback.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(CardCorner))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = Plate))
            .border(
                width = 1.dp,
                color = when {
                    chosen -> MaterialTheme.colorScheme.primary
                    job.state == GenJobCard.State.failed -> Tone.Crit.color()
                    else -> Color.Transparent
                },
                shape = RoundedCornerShape(CardCorner),
            )
            .combinedClickable(
                interactionSource = null,
                indication = ripple(),
                onClick = onOpen,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onChoose()
                },
            ),
    ) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(Aspect)) {
            val thumb = job.artifact?.thumb
            if (thumb != null) {
                AsyncImage(
                    model = api.mediaUrl(thumb),
                    contentDescription = null,
                    imageLoader = images,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                Blank(job, Modifier.align(Alignment.Center))
            }
            if (chosen) Chosen(Modifier.align(Alignment.TopStart).padding(Mark))
            if (job.saved == true) {
                // The pin, which is the one mark that says a picture outlives the GC.
                Text(STAR, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.TopEnd).padding(Mark))
            }
            if (progress != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = Scrim))
                        .padding(horizontal = Mark, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Bar(progress.toDouble() / 100, MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    Footnote("${plain(progress)}%")
                }
            }
        }
        Column(Modifier.padding(Pad), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "#${job.number}",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(job.state.value, style = MaterialTheme.typography.bodySmall, color = job.state.tone()?.color() ?: muted)
            }
            // The prompt is the server's clipped one and the negative is the same request's second
            // half. The enhanced rewrite is not on the card at all.
            Text(
                buildString {
                    append(job.prompt)
                    job.negativePrompt?.takeIf(String::isNotBlank)?.let { append(" · not $it") }
                },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val moved = elapsed(
                if (job.state.live) job.startedAt ?: job.createdAt else job.finishedAt ?: job.createdAt,
            )
            // One fact to a line: a half-width card wraps a joined line, and the wrap leaves a line
            // starting with its own separator.
            moved?.let { Footnote(stringResource(R.string.gen_ago, it)) }
            Footnote(listOfNotNull(job.model, job.slot).joinToString(" · "))
            job.sweep?.let { SweepMark(it, onSweep) }
            TagChips(job)
            Pass(job)
            job.error?.takeIf(String::isNotBlank)?.let { Footnote(it, Tone.Crit) }
        }
    }
}

/**
 * Which row of a sweep this card is, and a tap that narrows the gallery to its sweep.
 *
 * A sweep's rows are otherwise indistinguishable from one another's, and reading them side by side is
 * the point of queuing them together.
 */
@Composable
private fun SweepMark(sweep: GenSweep, onPick: (String) -> Unit) {
    Chip(
        stringResource(R.string.gen_sweep_row, sweep.idx, sweep.n),
        Modifier.clickable(interactionSource = null, indication = ripple()) { onPick(sweep.id) },
    )
}

/** The tick a chosen card wears, on a disc so it reads over a bright picture. */
@Composable
private fun Chosen(modifier: Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) { Text(TICK, style = MaterialTheme.typography.labelSmall) }
}

/**
 * What stands in for a picture the phone is not going to fetch: the wait for one that has not been
 * rendered, or the size of a file whose thumb never wrote.
 */
@Composable
private fun Blank(job: GenJobCard, modifier: Modifier = Modifier) {
    val artifact = job.artifact
    Footnote(
        when {
            artifact == null ->
                stringResource(if (job.state.live) R.string.gen_rendering else R.string.gen_nothing)
            else -> filesize(artifact.propertySize.toLong())
        },
        modifier = modifier,
    )
}

/**
 * A job's tags, the ones a pass contributed marked — the mark is the record's own `autotag.added`,
 * so a hand-typed name and a selected one never look the same by accident.
 */
@Composable
private fun TagChips(job: GenJobCard) {
    val tags = job.tags.orEmpty()
    if (tags.isEmpty()) return
    val added = autoTags(tags, job.autotag?.added)
    tags.chunked(TagsPerRow).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            row.forEach { tag -> Chip(if (tag in added) "$AUTO_MARK $tag" else tag) }
        }
    }
}

/**
 * The auto-tag pass, which is curation rather than run state: the record keeps its terminal state and
 * the block says where the pass got to. Only the two things worth a line are drawn — a pass in
 * flight, and a failure, which is terminal and has to be re-marked to retry.
 */
@Composable
private fun Pass(job: GenJobCard) {
    val mark = job.autotag
    when (mark?.state) {
        GenAutotag.State.pending -> Footnote(stringResource(R.string.gen_tagging_soon))
        GenAutotag.State.running -> Footnote(stringResource(R.string.gen_tagging))
        GenAutotag.State.failed ->
            mark.error?.takeIf(String::isNotBlank)?.let { Footnote(it, Tone.Crit) }
        else -> Unit
    }
}

/** The states a job is still moving through; the rest are the history. */
private val InFlight = setOf(
    GenJobCard.State.queued,
    GenJobCard.State.starting,
    GenJobCard.State.enhancing,
    GenJobCard.State.loading,
    GenJobCard.State.running,
)

internal val GenJobCard.State.live: Boolean get() = this in InFlight

/** Colour only where there is something to do about it, which is a job that failed. */
internal fun GenJobCard.State.tone(): Tone? = if (this == GenJobCard.State.failed) Tone.Crit else null

/**
 * How far back the window reaches.
 *
 * The widths are not calendar rules — a month is thirty days — because the route takes an instant,
 * so the rungs stay honest about what they send.
 */
enum class Reach(val seconds: Long, @StringRes val label: Int) {
    Day(86_400, R.string.gen_label_day),
    Week(604_800, R.string.gen_label_week),
    Month(2_592_000, R.string.gen_label_month),
    All(0, R.string.gen_label_all),
    ;

    /** The instant this rung's window starts at, and 0 for the whole history. */
    fun cutoff(nowSeconds: Long = System.currentTimeMillis() / 1000): Long =
        if (this == All) 0 else nowSeconds - seconds
}

/**
 * The walk back through the history: the cursors of the pages visited, and the one on screen last.
 *
 * A stack rather than one cursor because the route's `next` names only the page under the one being
 * read, so stepping back needs the pages it came from.
 */
internal data class Walk(val cursors: List<Int> = listOf(Walk.Newest)) {

    /** The cursor the page on screen asks for, and [Walk.Newest] for the newest page. */
    val cursor: Int get() = cursors.last()

    /** True when a page sits above this one. */
    val deeper: Boolean get() = cursors.size > 1

    /** The page under this one. */
    fun older(next: Int): Walk = Walk(cursors + next)

    /** The page this came from, and this one when it is the newest. */
    fun newer(): Walk = if (deeper) Walk(cursors.dropLast(1)) else this

    /** What the saver writes: the cursors as one word. */
    fun text(): String = cursors.joinToString(Separator)

    companion object {
        /** [text] read back, and anything unreadable as the newest page. */
        fun read(text: String): Walk =
            Walk(text.split(Separator).mapNotNull(String::toIntOrNull).ifEmpty { listOf(Newest) })

        /** The newest page's cursor, which is the route's own default. */
        const val Newest = 0

        private const val Separator = ","
    }
}

private val WalkSaver = Saver<Walk, String>(save = { it.text() }, restore = { Walk.read(it) })

private val SelectionSaver = Saver<Selection, List<String>>(
    save = { ArrayList(it.ids) },
    restore = { Selection().apply { chooseAll(it) } },
)

/** The filters, three to a row. */
@Composable
private fun FilterRow(counts: GenCounts?, filter: GenFilter, onFilter: (GenFilter) -> Unit) {
    GenFilter.entries.chunked(FiltersPerRow).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            row.forEach { option ->
                val count = counts?.let { option.count(it) }
                Option(count?.let { "${option.slug} $it" } ?: option.slug, option == filter) {
                    onFilter(option)
                }
            }
        }
    }
}

/** How far back the window reaches, one rung to a chip. */
@Composable
private fun ReachRow(reach: Reach, onReach: (Reach) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Reach.entries.forEach { rung ->
            Option(stringResource(rung.label), rung == reach) { onReach(rung) }
        }
    }
}

/**
 * Which page of the history is on screen, and the step to the page either side of it.
 *
 * Both arrows stand whether or not there is anywhere to step to: a control that appears and
 * disappears under the thumb is one that gets tapped twice.
 */
@Composable
private fun PageRow(body: GenPage?, walk: Walk, onStep: (Walk) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Footnote(PageStatus(body, walk), modifier = Modifier.weight(1f))
        Option(stringResource(R.string.gen_newer), chosen = false, enabled = walk.deeper) { onStep(walk.newer()) }
        Option(stringResource(R.string.gen_older), chosen = false, enabled = body?.next != null) {
            body?.next?.let { onStep(walk.older(it)) }
        }
    }
}

/**
 * Where the page on screen sits: how far back its oldest and newest card were queued, the step of
 * the walk, and whether anything is older. The route answers no total for a filtered window, so
 * "page 3 of 12" is not a thing this screen can say.
 */
@Composable
private fun PageStatus(body: GenPage?, walk: Walk): String {
    val jobs = body?.jobs.orEmpty()
    if (jobs.isEmpty()) return ""
    // Queued at, newest first to match the grid's own order: a slow render finishes out of step
    // with the queue.
    val span = listOf(elapsed(jobs.first().createdAt), elapsed(jobs.last().createdAt)).joinToString(" ${DASH} ")
    val step = if (walk.deeper) stringResource(R.string.gen_page, walk.cursors.size) else null
    val end = if (body?.next == null) stringResource(R.string.gen_end) else null
    return listOfNotNull(span, step, end).joinToString(" · ")
}

/** The web's card proportions: a 4:3 window over the thumb, so a wide picture is not a letterbox. */
private const val Aspect = 4f / 3f
private const val PerRow = 2
private const val FiltersPerRow = 3
private const val Suggestions = 6
private val Gutter = 8.dp
private val Pad = 8.dp
private val Mark = 6.dp
private val CardCorner = 10.dp
private const val Plate = 0.10f
private const val Scrim = 0.45f
private const val STAR = "★"
private const val TICK = "✓"
private const val CLOSE = "✕"

/** The query qualifier that scopes the history to one sweep — `gen_jobs.QUERY_QUALIFIERS`' own. */
private const val SWEEP_FILTER = "sweep:"

/** A stamped name per archive — one already taken in Downloads lands as a MediaStore rename. */
private fun archiveName(): String =
    "panel-gen-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.zip"
