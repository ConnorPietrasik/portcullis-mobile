package top.pietrasik.portcullis.feature.images

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.images.Probe
import top.pietrasik.portcullis.core.images.Prepared
import top.pietrasik.portcullis.core.images.probe
import top.pietrasik.portcullis.core.images.saveJpeg
import top.pietrasik.portcullis.core.images.shrink
import top.pietrasik.portcullis.core.ui.ScaffoldScreen
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.core.ui.StoneWall
import java.util.Locale

/**
 * The picture tool: pick one, downscale it to a longest side, and file the result in the gallery.
 *
 * Built on :core-images, the machinery the composer runs at create's gates — with the limit a
 * field rather than a gate. The system picker needs no permission: it hands back only what was
 * chosen.
 */
@Composable
fun ShrinkScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    ScaffoldScreen(
        title = stringResource(R.string.shrink_title),
        scrollable = true,
        backdrop = { StoneWall(Modifier.matchParentSize()) },
    ) {
        Slab(Modifier.fillMaxWidth()) {
            var picked by rememberSaveable { mutableStateOf<Uri?>(null) }
            var info by remember { mutableStateOf<Probe?>(null) }
            var busy by remember { mutableStateOf(false) }
            var saved by remember { mutableStateOf<Prepared?>(null) }
            var failure by remember { mutableStateOf<Int?>(null) }
            var edge by rememberSaveable { mutableStateOf(OPENING_EDGE.toString()) }

            val launcher =
                rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                    picked = uri
                    saved = null
                    failure = null
                }

            LaunchedEffect(picked) {
                val uri = picked ?: return@LaunchedEffect
                info = null
                val result = withContext(Dispatchers.IO) { probe(context, uri) }
                info = result
                if (result == null) failure = R.string.shrink_failed
            }

            TextButton(
                onClick = {
                    launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
            ) {
                Text(stringResource(if (picked == null) R.string.shrink_pick else R.string.shrink_pick_another))
            }
            info?.let { Text(stringResource(R.string.shrink_picked, it.width, it.height, size(it.bytes))) }

            OutlinedTextField(
                value = edge,
                onValueChange = { edge = it },
                label = { Text(stringResource(R.string.shrink_edge)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
            val side = edge.trim().toIntOrNull()
            if (edge.trim().isNotEmpty() && (side == null || side !in 1..SIDE_MAX)) {
                Text(stringResource(R.string.shrink_edge_gate))
            }

            Button(
                onClick = {
                    val from = picked ?: return@Button
                    val target = side ?: return@Button
                    busy = true
                    failure = null
                    scope.launch {
                        val shrunk = withContext(Dispatchers.IO) { shrink(context, from, target) }
                        busy = false
                        if (shrunk == null) {
                            failure = R.string.shrink_failed
                            return@launch
                        }
                        val filed = withContext(Dispatchers.IO) {
                            saveJpeg(context, ALBUM, "shrunk-${System.currentTimeMillis()}.jpg", shrunk.data)
                        }
                        if (filed) saved = shrunk else failure = R.string.shrink_save_failed
                    }
                },
                enabled = picked != null && info != null && !busy && side != null && side in 1..SIDE_MAX,
            ) {
                Text(stringResource(R.string.shrink_go))
            }

            if (busy) Text(stringResource(R.string.shrink_busy))
            saved?.let { Text(stringResource(R.string.shrink_saved, it.width, it.height, size(it.bytes))) }
            failure?.let { Text(stringResource(it)) }
        }
    }
}

private fun size(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MiB", bytes.toDouble() / (1024 * 1024))
    bytes >= 1024 -> "${bytes / 1024} KiB"
    else -> "$bytes B"
}

/** A sensible opening for phone pictures: 4K and 8K shots come down to something sendable. */
private const val OPENING_EDGE = 2048

/** What a JPEG can carry on a side; past it the encoder would refuse anyway. */
private const val SIDE_MAX = 65535

private const val ALBUM = "Portcullis"
