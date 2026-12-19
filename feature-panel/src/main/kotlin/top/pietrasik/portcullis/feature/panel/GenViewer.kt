package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.exoplayer.source.MediaSource
import coil3.ImageLoader
import coil3.compose.SubcomposeAsyncImage
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.core.ui.RefusalEffect
import top.pietrasik.portcullis.feature.panel.models.GenBatchResult
import top.pietrasik.portcullis.feature.panel.models.GenJob
import top.pietrasik.portcullis.feature.panel.models.GenJobCard

/**
 * One picture, whole: the artifact at the size it was rendered, what was asked for to get it, and
 * what can be done to it from here.
 *
 * The gallery's cards carry a projection of the record — the prompt clipped, and the enhanced rewrite
 * not on the wire at all — so the viewer reads the full one by id. The card stands underneath until
 * that answers, which is a beat rather than a state.
 */
@Composable
internal fun GenViewer(
    job: GenJobCard,
    api: PanelApi,
    images: ImageLoader,
    sources: MediaSource.Factory,
    onCurate: () -> Unit,
    onClosed: () -> Unit,
    onGone: () -> Unit,
    onSessionGone: () -> Unit,
) {
    val record = remember(api, job.id) { mutableStateOf(Poll<GenJob>()) }
    LaunchedEffect(api, job.id) { record.value = api.genJob(job.id) }
    RefusalEffect(record.value.failure.isSessionGone, onSessionGone)

    val removal = remember(api, job.id) { Curate() }
    val context = LocalContext.current
    val save = remember(api, job.id) { Download(context.applicationContext) }
    RefusalEffect(save.failure.isSessionGone, onSessionGone)
    RefusalEffect(removal.refusal.isSessionGone, onSessionGone)
    // A removal that took the record with it has nothing left to look at.
    LaunchedEffect(removal.gone) {
        if (removal.gone) {
            onGone()
            onClosed()
        }
    }

    var asking by remember(job.id) { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onClosed,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding() // edge-to-edge is on
                    .verticalScroll(rememberScrollState())
                    .padding(Pad),
                verticalArrangement = Arrangement.spacedBy(Gutter),
            ) {
                Head(job, onClosed)
                Picture(job, api, images, sources)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val artifact = job.artifact
                    if (artifact != null) {
                        Option(
                            stringResource(if (save.busy) R.string.gen_view_saving else R.string.gen_view_download),
                            chosen = false,
                            enabled = !save.busy,
                        ) {
                            save.run(artifact.fileName(), artifact.mime) { api.downloadGenFile(artifact.url, it) }
                        }
                    }
                    Option(stringResource(R.string.gen_view_tags), chosen = false) { onCurate() }
                    Option(stringResource(R.string.gen_view_delete), chosen = false, enabled = !removal.busy) {
                        asking = true
                    }
                }
                // What the calls came back saying, under the row: an answer in it would squeeze the
                // controls beside it.
                Why(removal.refusal, removal.refused)
                save.saved?.let { Footnote(stringResource(R.string.gen_view_saved, it), Tone.Fine) }
                // A refusal names itself; anything else that stopped the bytes only says they did not land.
                when (val stopped = save.failure) {
                    null -> Unit
                    is PollFailure.Refused -> Why(stopped)
                    else -> Footnote(stringResource(R.string.gen_view_download_failed), Tone.Crit)
                }
                Words(job, record.value.body)
                Why(record.value.failure)
            }
        }
    }

    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    removal.run(
                        onEdited = {}, // a removal lands on no card
                        call = { api.removeGenJobs(listOf(job.id)) },
                        answer = { answer ->
                            val one = answer.body?.results?.singleOrNull()
                            when {
                                one == null -> Curated()
                                !one.ok -> Curated(refused = one.error)
                                // A cancel keeps the record as history; only a removal ends the picture.
                                else -> Curated(gone = one.action == GenBatchResult.Action.deleted)
                            }
                        },
                    )
                }) { Text(stringResource(R.string.gen_view_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { asking = false }) { Text(stringResource(R.string.panel_cancel)) }
            },
            text = { Text(stringResource(R.string.gen_view_delete_ask, job.number)) },
        )
    }
}

@Composable
private fun Head(job: GenJobCard, onClosed: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "#${job.number}",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            job.state.value,
            style = MaterialTheme.typography.bodySmall,
            color = job.state.tone()?.color() ?: MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Option(CLOSE, chosen = false, onClick = onClosed)
    }
}

/**
 * The picture, at the file's own size and pinchable into it — or, for a clip, the clip itself.
 *
 * A clip is never read as a picture: an MP4 decoded as an image would fail and say "removed".
 */
@Composable
private fun Picture(
    job: GenJobCard,
    api: PanelApi,
    images: ImageLoader,
    sources: MediaSource.Factory,
) {
    val artifact = job.artifact
    val frame = when (job.kind) {
        GenJobCard.Kind.video -> artifact?.thumb
        GenJobCard.Kind.image -> artifact?.url
    }?.let { api.mediaUrl(it) }
    val tall = LocalWindowInfo.current.containerSize.height
    val height = with(LocalDensity.current) { (tall * Share).toDp() }

    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            // The clip is what keeps a zoomed picture inside its own area.
            .clip(RoundedCornerShape(CardCorner)),
    ) {
        val clip = artifact?.takeIf { job.kind == GenJobCard.Kind.video }
        when {
            clip != null -> Clip(api.mediaUrl(clip.url), frame, images, sources)
            frame != null -> Zoom(frame, images)
            else ->
                Footnote(
                    stringResource(
                        if (job.state.live) R.string.gen_rendering else R.string.gen_nothing,
                    ),
                    modifier = Modifier.align(Alignment.Center),
                )
        }
    }
}

/**
 * A picture you can get into: pinch to zoom, drag to pan, and pinching back out puts it where it
 * started.
 */
@Composable
private fun Zoom(url: String, images: ImageLoader) {
    var room by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(url) { mutableFloatStateOf(1f) }
    var pan by remember(url) { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { centre, change, moved, _ ->
        val held = (zoom * change).coerceIn(1f, MaxZoom)
        // The layer scales about its own middle, so the pinch's centre has to be carried there and
        // back or a zoom would slide the picture out from under the fingers.
        val about = centre - Offset(room.width / 2f, room.height / 2f)
        pan = if (held <= 1f) Offset.Zero else (pan - about) * (held / zoom) + about + moved
        zoom = held
    }

    SubcomposeAsyncImage(
        model = url,
        contentDescription = null,
        imageLoader = images,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { room = it }
            .transformable(transform)
            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y),
        loading = { Centered { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) } },
        // A thumb the age GC took, or a picture whose record was trimmed: the file is simply not
        // there, which is not the same as one that failed to arrive.
        error = { Centered { Footnote(stringResource(R.string.gen_view_missing)) } },
    )
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

/**
 * The record's own words: the prompt as typed, the rewrite that rendered, and the two negatives.
 *
 * [record] is the full one, and until it lands the card's clipped prompt stands in.
 */
@Composable
private fun Words(job: GenJobCard, record: GenJob?) {
    val words = record?.let(GenJob::words) ?: job.words()
    Fact(stringResource(R.string.gen_view_prompt), words.prompt)
    words.enhanced?.takeIf(String::isNotBlank)
        ?.let { Fact(stringResource(R.string.gen_view_enhanced), it) }
    words.negative?.takeIf(String::isNotBlank)
        ?.let { Fact(stringResource(R.string.gen_view_negative), it) }
    words.enhancedNegative?.takeIf(String::isNotBlank)
        ?.let { Fact(stringResource(R.string.gen_view_enhanced_negative), it) }
    words.params.takeIf(String::isNotBlank)?.let { Fact(stringResource(R.string.gen_view_params), it) }

    Footnote(listOfNotNull(job.model, job.slot).joinToString(" · "))
    job.error?.takeIf(String::isNotBlank)?.let { Footnote(it, Tone.Crit) }
}

/** One fact of the record: its name over its value, the value whole rather than clipped. */
@Composable
private fun Fact(label: String, value: String) {
    Footnote(label)
    Text(value, style = MaterialTheme.typography.bodySmall)
}

/** The record's words, whichever record the viewer is holding. */
private data class Worded(
    val prompt: String,
    val negative: String?,
    val enhanced: String?,
    val enhancedNegative: String?,
    val params: String,
)

/** A card's prompt is the server's clipped one, and the enhanced rewrite is not on its wire at all. */
private fun GenJobCard.words() = Worded(prompt, negativePrompt, null, null, "")

private fun GenJob.words() =
    Worded(prompt, negativePrompt, enhancedPrompt, enhancedNegative, params.joined())

/** The record's params as one line: `size 1344x768 · seed -1`. */
private fun Map<String, JsonElement>.joined(): String =
    entries.joinToString(" · ") { (name, value) -> "$name ${(value as? JsonPrimitive)?.contentOrNull ?: value}" }

/** How much of the screen the picture gets; the record below it scrolls. */
private const val Share = 0.55f

private const val MaxZoom = 6f
private val CardCorner = 10.dp
private val Pad = 16.dp
private val Gutter = 10.dp
private const val CLOSE = "✕"
