package top.pietrasik.portcullis.feature.panel

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import top.pietrasik.portcullis.core.ui.EmptyState
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.feature.panel.models.GenArtifact
import top.pietrasik.portcullis.feature.panel.models.GenCounts
import top.pietrasik.portcullis.feature.panel.models.GenJobCard
import top.pietrasik.portcullis.feature.panel.models.GenOverview
import java.math.BigDecimal

/** The jobs: the history newest first, through a filter and a reach back into it. */
@Composable
internal fun QueueSection(
    api: PanelApi,
    images: ImageLoader,
    overview: GenOverview?,
    limit: Int,
    open: Boolean,
    onSessionGone: () -> Unit,
    onToggle: () -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf(GenFilter.All) }
    var reach by rememberSaveable { mutableStateOf(Reach.Day) }
    val since = remember(reach) { reach.cutoff() }

    val page = polled(api, open, filter to since to limit) { genJobs(filter, since, limit) }
    RefusalEffect(page.value.failure, onSessionGone)

    Slab(onClick = onToggle) {
        Header(stringResource(R.string.gen_queue), open)
        if (open) {
            FilterRow(overview?.counts, filter) { filter = it }
            val progressOf = remember(overview) {
                overview?.active.orEmpty().associate { it.id to it.progress }
            }
            States(page.value) { body ->
                if (body.jobs.isEmpty()) {
                    EmptyState(
                        stringResource(
                            when {
                                filter != GenFilter.All -> R.string.gen_no_match
                                else -> R.string.gen_no_jobs
                            },
                        ),
                    )
                } else {
                    body.jobs.forEach { JobRow(it, progressOf[it.id], api, images) }
                    if (body.next != null) Footnote(stringResource(R.string.gen_capped))
                }
                reach.wider()?.let { wider ->
                    Option(stringResource(R.string.gen_widen, stringResource(wider.label)), chosen = false) {
                        reach = wider
                    }
                }
            }
        }
    }
}

/**
 * How far back the queue reaches, and the rungs "show" widens through.
 *
 * The widths are not calendar rules — a month is thirty days — because the route takes an instant,
 * so the ladder stays honest about what it sends.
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

    /** The rung this widens to, and null at the end of the ladder. */
    fun wider(): Reach? = entries.getOrNull(ordinal + 1)
}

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

/** One job: what was asked for, where it got to, and what came of it. */
@Composable
private fun JobRow(job: GenJobCard, progress: BigDecimal?, api: PanelApi, images: ImageLoader) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val live = job.state.live
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        job.artifact?.Thumb(api, images)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(job.id.removePrefix("job-").let { "#$it" }, style = MaterialTheme.typography.titleSmall)
                Text(
                    job.state.value,
                    style = MaterialTheme.typography.bodySmall,
                    color = job.state.tone()?.color() ?: muted,
                )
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
                if (live) job.startedAt ?: job.createdAt else job.finishedAt ?: job.createdAt,
            )
            Footnote(
                listOfNotNull(job.model, job.slot, moved?.let { stringResource(R.string.gen_ago, it) })
                    .joinToString(" · "),
            )
            progress?.let { percent ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Bar(percent.toDouble() / 100, MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    Footnote("${plain(percent)}%")
                }
            }
            job.error?.takeIf(String::isNotBlank)?.let { Footnote(it, Tone.Crit) }
        }
    }
}

/**
 * The thumb rather than the artifact: a 640px webp where the file is whatever the model wrote, on a
 * metered link. A job whose thumb never wrote shows nothing rather than pulling the whole picture
 * down to shrink it.
 */
@Composable
private fun GenArtifact.Thumb(api: PanelApi, images: ImageLoader) {
    val path = thumb ?: return
    AsyncImage(
        model = api.mediaUrl(path),
        contentDescription = null,
        imageLoader = images,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(ThumbSize)
            .clip(RoundedCornerShape(ThumbCorner))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = ThumbPlaceholder)),
    )
}

private val ThumbSize = 56.dp
private val ThumbCorner = 10.dp
private const val ThumbPlaceholder = 0.14f

/** The states a job is still moving through; the rest are the history. */
private val InFlight = setOf(
    GenJobCard.State.queued,
    GenJobCard.State.starting,
    GenJobCard.State.enhancing,
    GenJobCard.State.loading,
    GenJobCard.State.running,
)

private val GenJobCard.State.live: Boolean get() = this in InFlight

/** Colour only where there is something to do about it, which is a job that failed. */
private fun GenJobCard.State.tone(): Tone? = if (this == GenJobCard.State.failed) Tone.Crit else null

private const val FiltersPerRow = 3
