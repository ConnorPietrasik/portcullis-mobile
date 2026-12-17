package top.pietrasik.portcullis.feature.panel

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.images.CREATE_MAX_BYTES
import top.pietrasik.portcullis.core.images.Prepared
import top.pietrasik.portcullis.core.images.prepare
import top.pietrasik.portcullis.core.video.Prepared as Scaled
import top.pietrasik.portcullis.core.video.prepare as prepareClip
import top.pietrasik.portcullis.feature.panel.models.GenModelInfo

/** create's own caps on what a job carries: ten pictures for an edit's sources, nine references for
 *  a video's conditioning, three source clips for a v2v. A batch that does not fit is refused whole. */
private const val PICK_MAX = 10
private const val IMAGE_CAP = 10
private const val VIDEO_CAP = 9
private const val CLIP_CAP = 3

/** The largest picture NoctQ-V4 makes, in pixels — gen_jobs' `max_px`, which radiance answers a
 *  request over with a 400. Stands for a video's conditioning pictures too, none of which
 *  declares a `max_px` of its own. */
private const val SOURCE_MAX_PX = 4_300_800L

/** A video's conditioning mode, and the media it reads as (pictures, clips) counts — create's own
 *  bounds, so the form cannot build a job the door would refuse. t2v reads nothing. */
internal data class Mode(val slug: String, @StringRes val label: Int, val pictures: IntRange, val clips: IntRange)

internal val MODE_TEXT = Mode("t2v", R.string.gen_compose_mode_t2v, 0..0, 0..0)

/** The conditioning modes a video reads media under. V2V is the one that reads clips. */
internal val MODE_FIRST = Mode("i2v", R.string.gen_compose_mode_i2v, 1..1, 0..0)
internal val MODE_PAIR = Mode("fl2v", R.string.gen_compose_mode_fl2v, 2..2, 0..0)
internal val MODE_REFS = Mode("ref2v", R.string.gen_compose_mode_ref2v, 1..9, 0..0)
internal val MODE_V2V = Mode("v2v", R.string.gen_compose_mode_v2v, 0..9, 1..3)

internal val VIDEO_MODES = listOf(MODE_TEXT, MODE_FIRST, MODE_PAIR, MODE_REFS, MODE_V2V)

/** The mode a draft's pick names. Blank is t2v, which is what a fresh form holds and what a video
 *  with nothing aboard rides. */
internal fun modeOf(slug: String): Mode = VIDEO_MODES.firstOrNull { it.slug == slug.trim() } ?: MODE_TEXT

/** Whether the media aboard are what [mode] reads. Anything else is a job create refuses by count,
 *  so the queue stays dark rather than spending a round trip on it. */
internal fun mediaFit(mode: Mode, pictures: Int, clips: Int): Boolean =
    pictures in mode.pictures && clips in mode.clips

/** One picked picture, ready to ride a create body. */
internal class Attachment(val uri: Uri, val picture: Prepared) {

    val dataUrl: String = picture.dataUrl()

    val width: Int get() = picture.width

    val height: Int get() = picture.height
}

/**
 * An edit's first picture's mask: a png of that picture's exact size, punched transparent over the
 * part of the picture the model may repaint.
 *
 * Held in memory as its picture is, for the same reason — the data URL would not survive a Bundle.
 */
internal class Masked(val picture: Prepared) {

    val dataUrl: String = picture.dataUrl()

    val width: Int get() = picture.width

    val height: Int get() = picture.height
}

/**
 * Whether create would take pictures for a job on [info], so the row that attaches them stands.
 *
 * The overview's per-model flag is the server's own word for it on an image model: true reads
 * them, and false or absent answers create with a 501 — the flag absent is not a maybe there.
 * A video's flag is silent and its mode says instead: t2v reads no pictures.
 */
internal fun takesPictures(info: GenModelInfo, mode: Mode): Boolean =
    if (info.kind == GenModelInfo.Kind.video) mode.pictures.last > 0 else info.edits == true

/** The most pictures a job of [info]'s class carries. */
internal fun capFor(info: GenModelInfo): Int =
    if (info.kind == GenModelInfo.Kind.video) VIDEO_CAP else IMAGE_CAP

/** The most source clips a job of [info]'s class carries — a v2v's, and no image model's. */
internal fun clipCapFor(info: GenModelInfo): Int =
    if (info.kind == GenModelInfo.Kind.video) CLIP_CAP else 0

/**
 * Whether create would take a mask for [info]'s model, so one may be painted for it and one rides
 * its create body.
 *
 * A mask is the first picture's and an image model's: create refuses one on a video, and a model
 * that reads no pictures has no edit to mask. A painted mask survives a switch to one that takes
 * none, so it rides again when an editing model comes back.
 */
internal fun takesMasks(info: GenModelInfo): Boolean = info.kind == GenModelInfo.Kind.image && info.edits == true

/**
 * The pictures currently attached, held in memory only.
 *
 * A draft's strings survive a saveable state; a data URL this large would not, so the pictures
 * die with the process rather than ride along in a Bundle.
 */
internal class Attachments {

    private val held = mutableStateListOf<Attachment>()

    val items: List<Attachment> get() = held

    /** True while a pick is being read and shrunk. */
    var busy by mutableStateOf(false)
        private set

    /** How many of the last picks were unreadable. */
    var missed by mutableStateOf(0)
        private set

    /** True when the last pick batch was refused for not fitting. */
    var refused by mutableStateOf(false)
        private set

    private val _mask = mutableStateOf<Masked?>(null)

    /** The first picture's mask, painted rather than picked. */
    val mask: Masked? get() = _mask.value

    fun setMask(masked: Masked?) {
        _mask.value = masked
    }

    /** Adds [picks] whole: a batch past the room left is refused rather than trimmed. Each is
     *  scaled to [SOURCE_MAX_PX], so what rides is a picture the model can draw and create will
     *  take. */
    suspend fun add(context: Context, picks: List<Uri>, cap: Int) {
        busy = true
        missed = 0
        refused = false
        if (picks.size > cap - held.size) {
            refused = true
            busy = false
            return
        }
        val read = withContext(Dispatchers.IO) {
            picks.mapNotNull { uri ->
                runCatching { prepare(context, uri, SOURCE_MAX_PX) }.getOrNull()
                    // Past create's byte gate nothing would ride, so the pick counts as missed.
                    ?.takeIf { it.bytes <= CREATE_MAX_BYTES }
                    ?.let { Attachment(uri, it) }
            }
        }
        missed = picks.size - read.size
        held.addAll(read)
        busy = false
    }

    fun remove(at: Int) {
        held.removeAt(at)
        // The mask is the FIRST picture's, and dropping that one leaves it nothing to belong to —
        // whoever is first now is a different picture.
        if (at == 0) _mask.value = null
    }
}

/** A v2v's source clip, scaled and ready to ride a create body's `clips`. */
internal class AttachedClip(prepared: Scaled) {

    val dataUrl: String = prepared.dataUrl()

    val width: Int = prepared.width

    val height: Int = prepared.height
}

/**
 * The source clips currently attached, held in memory only, as [Attachments] holds its pictures.
 *
 * Every pick is scaled to what the model keeps before it is held, which is also what turns a
 * container create would refuse into an mp4.
 */
internal class Clips {

    private val held = mutableStateListOf<AttachedClip>()

    val items: List<AttachedClip> get() = held

    /** True while a pick is being read and scaled. */
    var busy by mutableStateOf(false)
        private set

    /** How many of the last picks did not ride. */
    var missed by mutableStateOf(0)
        private set

    /** True when the last pick batch was refused for not fitting. */
    var refused by mutableStateOf(false)
        private set

    /** Adds [picks] whole: a batch past the room left is refused rather than trimmed. */
    suspend fun add(context: Context, picks: List<Uri>, cap: Int) {
        busy = true
        missed = 0
        refused = false
        if (picks.size > cap - held.size) {
            refused = true
            busy = false
            return
        }
        val read = withContext(Dispatchers.IO) {
            picks.mapNotNull { uri -> runCatching { prepareClip(context, uri) }.getOrNull()?.let(::AttachedClip) }
        }
        missed = picks.size - read.size
        held.addAll(read)
        busy = false
    }

    fun remove(at: Int) {
        held.removeAt(at)
    }
}

/**
 * The pictures a job carries, and the picker that fills them.
 *
 * An image model reads them as an edit's sources; a video model conditions on them. The system
 * picker needs no permission — it hands back only what was chosen — and each pick is read at the
 * door, so what rides is always inside both [SOURCE_MAX_PX] and create's gates. The row itself
 * stands only where [takesPictures] says create would take them, and the painter stands where
 * [takesMasks] does.
 */
@Composable
internal fun Pictures(info: GenModelInfo, attachments: Attachments, images: ImageLoader, onPaint: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cap = capFor(info)
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PICK_MAX)) { uris ->
            if (uris.isNotEmpty()) scope.launch { attachments.add(context, uris, cap) }
        }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Option(
            stringResource(R.string.gen_compose_add_pictures),
            chosen = false,
            enabled = attachments.items.size < cap && !attachments.busy,
        ) {
            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        if (takesMasks(info) && attachments.items.isNotEmpty()) {
            Option(stringResource(R.string.gen_compose_paint_mask), chosen = false) { onPaint() }
        }
        if (attachments.busy) Footnote(stringResource(R.string.gen_compose_reading))
    }

    attachments.mask?.takeIf { takesMasks(info) }?.let { mask ->
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Footnote(stringResource(R.string.gen_compose_mask_set, mask.width, mask.height), modifier = Modifier.weight(1f))
            Option(stringResource(R.string.gen_compose_mask_drop), chosen = false) { attachments.setMask(null) }
        }
    }

    if (attachments.items.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            attachments.items.forEachIndexed { at, item ->
                Box(
                    Modifier
                        .size(ThumbSize)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { attachments.remove(at) },
                ) {
                    AsyncImage(
                        model = item.uri,
                        contentDescription = null,
                        imageLoader = images,
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        }
        Footnote(stringResource(R.string.gen_compose_drop))
    }
    if (attachments.refused) {
        Footnote(stringResource(R.string.gen_compose_pictures_room, cap - attachments.items.size), Tone.Crit)
    }
    if (attachments.items.size > cap) {
        Footnote(stringResource(R.string.gen_compose_pictures_over, cap), Tone.Crit)
    } else if (attachments.items.size >= cap) {
        Footnote(stringResource(R.string.gen_compose_pictures_full, cap))
    }
    if (attachments.missed > 0) {
        Footnote(stringResource(R.string.gen_compose_missed, attachments.missed), Tone.Crit)
    }
}

/**
 * A v2v's source clips, and the picker that fills them.
 *
 * The picker takes any video: a container create would refuse is worth the export that turns it
 * into an mp4 anyway. The row stands for a mode that reads clips, and while any are attached, so
 * one a mode no longer reads can still be dropped.
 */
@Composable
internal fun ClipsRow(clips: Clips, cap: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(CLIP_CAP)) { uris ->
            if (uris.isNotEmpty()) scope.launch { clips.add(context, uris, cap) }
        }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Option(
            stringResource(R.string.gen_compose_add_clips),
            chosen = false,
            enabled = clips.items.size < cap && !clips.busy,
        ) {
            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
        if (clips.busy) Footnote(stringResource(R.string.gen_compose_scaling))
    }

    if (clips.items.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            clips.items.forEachIndexed { at, _ ->
                Option(stringResource(R.string.gen_compose_clip_chip, at + 1), chosen = false) { clips.remove(at) }
            }
        }
        Footnote(stringResource(R.string.gen_compose_clip_drop))
    }
    if (clips.refused) {
        Footnote(stringResource(R.string.gen_compose_pictures_room, cap - clips.items.size), Tone.Crit)
    }
    if (clips.items.size > cap) {
        Footnote(stringResource(R.string.gen_compose_pictures_over, cap), Tone.Crit)
    } else if (clips.items.size >= cap) {
        Footnote(stringResource(R.string.gen_compose_clips_full, cap))
    }
    if (clips.missed > 0) {
        Footnote(stringResource(R.string.gen_compose_missed, clips.missed), Tone.Crit)
    }
}

/** A video's conditioning: what the job reads, and the chips that pick it. T2V reads nothing, and is
 *  what a form with nothing aboard rides. */
@Composable
internal fun Conditioning(draft: MutableState<Draft>) {
    val held = modeOf(draft.value.mode)
    VIDEO_MODES.chunked(ModesPerRow).forEach { row ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            row.forEach { mode ->
                Option(stringResource(mode.label), chosen = held == mode) {
                    draft.value = draft.value.copy(mode = mode.slug)
                }
            }
        }
    }
}

/** Why the queue is dark: what [mode] reads, in the mode's own name and the counts it bounds them
 *  to. T2V says so instead, since it reads nothing at all. */
@Composable
internal fun ModeGate(mode: Mode, pictures: Int, clips: Int) {
    if (mediaFit(mode, pictures, clips)) return
    if (mode == MODE_TEXT) {
        Footnote(stringResource(R.string.gen_compose_mode_text_gate), Tone.Crit)
        return
    }
    val wants = listOfNotNull(
        mode.pictures.takeIf { it.first > 0 }?.let {
            words(it, stringResource(R.string.gen_picture), stringResource(R.string.gen_pictures))
        },
        mode.clips.takeIf { it.first > 0 }?.let {
            words(it, stringResource(R.string.gen_clip), stringResource(R.string.gen_clips))
        },
    ).joinToString(" and ")
    Footnote(stringResource(R.string.gen_compose_mode_gate, stringResource(mode.label), wants), Tone.Crit)
}

/** One end of a mode's range in words: "2 pictures", or "1–9 pictures". */
private fun words(range: IntRange, single: String, plural: String): String = when {
    range.first != range.last -> "${range.first}–${range.last} $plural"
    range.first == 1 -> "1 $single"
    else -> "${range.first} $plural"
}

private val ThumbSize = 56.dp

private const val ModesPerRow = 5
