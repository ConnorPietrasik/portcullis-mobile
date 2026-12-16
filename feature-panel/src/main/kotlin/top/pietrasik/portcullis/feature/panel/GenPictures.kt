package top.pietrasik.portcullis.feature.panel

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import top.pietrasik.portcullis.core.images.prepare
import top.pietrasik.portcullis.feature.panel.models.GenModelInfo

/** create's own caps on the pictures a job carries: ten for an edit's sources, nine references
 *  for a video's conditioning. The picker asks for the larger of the two; a batch that does not
 *  fit is refused whole. */
private const val PICK_MAX = 10
private const val IMAGE_CAP = 10
private const val VIDEO_CAP = 9

/** The conditioning modes a video reads pictures under. v2v is absent: it conditions on clips,
 *  which this composer does not send. */
internal const val MODE_FIRST = "i2v"
internal const val MODE_PAIR = "fl2v"
internal const val MODE_REFS = "ref2v"

/** One picked picture, ready to ride a create body. */
internal class Attachment(val uri: Uri, val dataUrl: String, val width: Int, val height: Int)

/**
 * Whether the model would take pictures at all.
 *
 * The overview's per-model flag is the server's own word for it on an image model: true reads
 * them, and false or absent answers create with a 501 — the flag absent is not a maybe there.
 * A video model reads pictures through its mode whatever the flag says, so the flag is silent.
 */
internal fun takesPictures(info: GenModelInfo): Boolean =
    info.kind == GenModelInfo.Kind.video || info.edits == true

/** The most pictures a job of [info]'s class carries. */
internal fun capFor(info: GenModelInfo): Int =
    if (info.kind == GenModelInfo.Kind.video) VIDEO_CAP else IMAGE_CAP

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

    /** Adds [picks] whole: a batch past the room left is refused rather than trimmed. Each is
     *  prepared past [SideMax], so the frame any of them gives can be sent as typed. */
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
                runCatching { prepare(context, uri, SideMax) }.getOrNull()
                    // Past create's byte gate nothing would ride, so the pick counts as missed.
                    ?.takeIf { it.bytes <= CREATE_MAX_BYTES }
                    ?.let { Attachment(uri, it.dataUrl(), it.width, it.height) }
            }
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
 * picker needs no permission — it hands back only what was chosen — and each pick is read and
 * shrunk at the door, so what rides is always under create's gates. The row itself stands only
 * where [takesPictures] says create would take them.
 */
@Composable
internal fun Pictures(info: GenModelInfo, attachments: Attachments, images: ImageLoader) {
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
        if (attachments.busy) Footnote(stringResource(R.string.gen_compose_reading))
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

/** A video's conditioning mode, shown once pictures ride; a blank pick defaults to ref2v. */
@Composable
internal fun Conditioning(draft: MutableState<Draft>) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Option(stringResource(R.string.gen_compose_mode_first), chosen = draft.value.mode == MODE_FIRST) {
            draft.value = draft.value.copy(mode = MODE_FIRST)
        }
        Option(stringResource(R.string.gen_compose_mode_pair), chosen = draft.value.mode == MODE_PAIR) {
            draft.value = draft.value.copy(mode = MODE_PAIR)
        }
        Option(stringResource(R.string.gen_compose_mode_refs), chosen = draft.value.mode == MODE_REFS) {
            draft.value = draft.value.copy(mode = MODE_REFS)
        }
    }
}

private val ThumbSize = 56.dp
