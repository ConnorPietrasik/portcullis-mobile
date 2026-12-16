package top.pietrasik.portcullis.feature.panel

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.indicators.ProgressIndicator
import androidx.media3.ui.compose.state.rememberErrorState
import androidx.media3.ui.compose.state.rememberPlayPauseButtonState
import coil3.ImageLoader
import coil3.compose.AsyncImage

/**
 * A clip, played in place. Nothing is fetched until the tap; [poster] is the first frame the store
 * wrote beside the file, and stands in while the clip loads.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun Clip(
    url: String,
    poster: String?,
    images: ImageLoader,
    sources: MediaSource.Factory,
) {
    val context = LocalContext.current
    var armed by remember(url) { mutableStateOf(false) }
    val player = remember(url, armed) {
        if (!armed) null else ExoPlayer.Builder(context).setMediaSourceFactory(sources).build()
    }
    DisposableEffect(player) { onDispose { player?.release() } }
    LaunchedEffect(player, url) {
        if (player != null) {
            player.setMediaItem(MediaItem.fromUri(url))
            player.prepare()
            player.playWhenReady = true
        }
    }

    val playPause = rememberPlayPauseButtonState(player)
    val failed = rememberErrorState(player).error != null

    Box(
        Modifier
            .fillMaxSize()
            .clickable { if (player == null) armed = true else playPause.onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (player == null) {
            Poster(poster, images)
        } else {
            ContentFrame(
                player = player,
                modifier = Modifier.fillMaxSize(),
                // A texture view, because the viewer clips this box to a corner radius and scrolls
                // it: a surface view would ignore both.
                surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                contentScale = ContentScale.Fit,
                shutter = { Poster(poster, images) },
            )
        }
        if (failed) {
            Footnote(stringResource(R.string.gen_view_play_failed), Tone.Crit)
        } else if (player == null || playPause.showPlay) {
            Text(PLAY, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
        }
        if (player != null && !failed) {
            Seek(player, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/**
 * Scrubbing the clip, over a scrim at the foot of the picture.
 *
 * Scrubbing mode coalesces the seeks so the picture follows the finger, but it suppresses
 * playback, so it is confined to the gesture. One tick per pixel of track.
 */
@OptIn(UnstableApi::class)
@Composable
private fun Seek(player: ExoPlayer, modifier: Modifier = Modifier) {
    var trackPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var held by remember { mutableFloatStateOf(0f) }
    // A gesture the dialog cut short must not leave the player suppressed.
    DisposableEffect(player) {
        onDispose { if (player.isScrubbingModeEnabled) player.setScrubbingModeEnabled(false) }
    }
    ProgressIndicator(player, totalTickCount = trackPx) {
        Slider(
            value = if (dragging) held else currentPositionProgress,
            onValueChange = {
                held = it
                if (!dragging) {
                    dragging = true
                    player.setScrubbingModeEnabled(true)
                }
                updateCurrentPositionProgress(it)
            },
            onValueChangeFinished = {
                updateCurrentPositionProgress(held)
                player.setScrubbingModeEnabled(false)
                dragging = false
            },
            enabled = changingProgressEnabled,
            modifier = modifier
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = Scrim))
                .onSizeChanged { trackPx = it.width },
        )
    }
}

@Composable
private fun Poster(url: String?, images: ImageLoader) {
    if (url != null) {
        AsyncImage(
            model = url,
            contentDescription = null,
            imageLoader = images,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private const val PLAY = "▶"
private const val Scrim = 0.45f
