package co.quodrumglas.mopidyandroid.ui.nowplaying

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.content.Context
import android.content.ContextWrapper
import co.quodrumglas.mopidyandroid.MainActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import co.quodrumglas.mopidyandroid.data.model.PlaybackState
import co.quodrumglas.mopidyandroid.data.model.TlTrack

/**
 * The Now Playing screen: current track info + transport controls.
 *
 * Compose note: this re-renders whenever [NowPlayingViewModel.uiState] changes,
 * which happens both from user actions AND from server-pushed events. So if the
 * track is changed from another Mopidy client, this screen updates on its own.
 */
@Composable
fun NowPlayingScreen(
    modifier: Modifier = Modifier,
    viewModel: NowPlayingViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // --- Hardware volume-key interception (only while this screen is shown) ---
    // We register a handler with the hosting Activity for the lifetime of this
    // composable. Each VOLUME_UP/DOWN press nudges the server volume by STEP and
    // shows the transient side popup. When the server has no mixer (volume is
    // null) we return false so the key falls through to the phone's own volume.
    val context = LocalContext.current
    // rememberUpdatedState so the long-lived handler always sees the latest
    // volume without being re-registered on every change.
    val currentVolume by rememberUpdatedState(uiState.volume)
    // Bumped on each handled key press; drives the popup's auto-dismiss timer.
    var keyTick by remember { mutableIntStateOf(0) }
    var showPopup by remember { mutableStateOf(false) }
    // When non-null, the track-info dialog is shown for this track.
    var infoTrack by remember { mutableStateOf<co.quodrumglas.mopidyandroid.data.model.Track?>(null) }

    DisposableEffect(context) {
        val activity = context.findActivity()
        activity?.onVolumeKey = handler@{ isUp ->
            val vol = currentVolume ?: return@handler false // no mixer -> phone volume
            val next = (vol + if (isUp) VOLUME_KEY_STEP else -VOLUME_KEY_STEP)
                .coerceIn(0, 100)
            viewModel.onSetVolume(next)
            showPopup = true
            keyTick++
            true
        }
        onDispose { activity?.onVolumeKey = null }
    }

    // Auto-dismiss the popup ~2s after the last handled key press.
    LaunchedEffect(showPopup, keyTick) {
        if (showPopup) {
            kotlinx.coroutines.delay(VOLUME_POPUP_TIMEOUT_MS)
            showPopup = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // Drag handle hinting that this screen pulls down to reveal Browse,
        // like the home-gesture pill / bottom-sheet handles.
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 14.dp)
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
        )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .padding(top = 12.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (uiState.serverName.isNotBlank()) {
            Text(
                text = uiState.serverName,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }

        // Cover art sits above the song details.
        CoverArt(imageUrl = uiState.coverArtUrl)

        Spacer(Modifier.height(24.dp))

        TrackInfo(
            tlTrack = uiState.tlTrack,
            streamTitle = uiState.streamTitle,
            onInfo = { uiState.tlTrack?.track?.let { infoTrack = it } },
        )

        Spacer(Modifier.height(24.dp))

        // Seek bar sits between the song details and the controls.
        SeekBar(
            positionMs = uiState.positionMs,
            durationMs = uiState.durationMs,
            enabled = uiState.playbackState != PlaybackState.STOPPED,
            onSeek = viewModel::onSeek,
        )

        Spacer(Modifier.height(16.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Shuffle on the far left, highlighted when on.
            IconButton(onClick = viewModel::onToggleRandom) {
                Icon(
                    imageVector = Icons.Filled.Shuffle,
                    contentDescription = if (uiState.random) "Shuffle on" else "Shuffle off",
                    tint = if (uiState.random) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(32.dp),
                )
            }

            IconButton(onClick = viewModel::onPrevious, enabled = uiState.hasPrevious) {
                Icon(
                    imageVector = Icons.Filled.SkipPrevious,
                    contentDescription = "Previous",
                    modifier = Modifier.size(40.dp),
                )
            }

            FilledIconButton(
                onClick = viewModel::onPlayPause,
                modifier = Modifier.size(56.dp),
            ) {
                val isPlaying = uiState.playbackState == PlaybackState.PLAYING
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    modifier = Modifier.size(32.dp),
                )
            }

            IconButton(onClick = viewModel::onNext, enabled = uiState.hasNext) {
                Icon(
                    imageVector = Icons.Filled.SkipNext,
                    contentDescription = "Next",
                    modifier = Modifier.size(40.dp),
                )
            }

            // Repeat cycle on the far right: off (dim) -> all -> one.
            IconButton(onClick = viewModel::onCycleRepeat) {
                val repeatOn = uiState.repeatMode != RepeatMode.OFF
                Icon(
                    imageVector = if (uiState.repeatMode == RepeatMode.ONE) {
                        Icons.Filled.RepeatOne
                    } else {
                        Icons.Filled.Repeat
                    },
                    contentDescription = when (uiState.repeatMode) {
                        RepeatMode.OFF -> "Repeat off"
                        RepeatMode.ALL -> "Repeat all"
                        RepeatMode.ONE -> "Repeat one"
                    },
                    tint = if (repeatOn) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(32.dp),
                )
            }
        }

        // Stop sits on its own row, centered under play/pause.
        IconButton(onClick = viewModel::onStop) {
            Icon(
                imageVector = Icons.Filled.Stop,
                contentDescription = "Stop",
                modifier = Modifier.size(32.dp),
            )
        }

        if (uiState.isLoading) {
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator()
        }

        uiState.errorText?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }
    }

        // Transient volume popup, pinned to the right edge, driven by the
        // hardware volume keys. Slides in from the right and fades; auto-hides
        // ~2s after the last key press (see the LaunchedEffect above).
        AnimatedVisibility(
            visible = showPopup && uiState.volume != null,
            enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            VolumePopup(
                volume = uiState.volume ?: 0,
                isMuted = uiState.isMuted,
                onToggleMute = {
                    viewModel.onToggleMute()
                    keyTick++ // keep the popup alive when the user taps mute
                },
            )
        }

        // Full-metadata dialog for the current track (opened via the info icon).
        co.quodrumglas.mopidyandroid.ui.components.TrackInfoDialog(
            track = infoTrack,
            onDismiss = { infoTrack = null },
        )
    }
}

/**
 * A compact, transient volume indicator shown at the right edge while the
 * hardware volume keys are in use. A vertical slider (a rotated [Slider]) with
 * a mute toggle underneath. This is read-only for the slider itself: the keys
 * drive the value; the bar just reflects it. The mute button is tappable.
 */
@Composable
private fun VolumePopup(
    volume: Int,
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(end = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "$volume",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // A vertical bar: lay out a horizontal Slider inside a tall, narrow Box
        // and rotate it 270 degrees so it fills vertically. The Box dimensions
        // are swapped (height drives the slider's visual length).
        Box(
            modifier = Modifier
                .height(180.dp)
                .width(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Slider(
                value = volume / 100f,
                onValueChange = {},
                enabled = false,
                modifier = Modifier
                    .width(180.dp)
                    .graphicsLayer { rotationZ = 270f },
            )
        }
        IconButton(onClick = onToggleMute) {
            Icon(
                imageVector = if (isMuted) {
                    Icons.AutoMirrored.Filled.VolumeOff
                } else {
                    Icons.AutoMirrored.Filled.VolumeUp
                },
                contentDescription = if (isMuted) "Unmute" else "Mute",
                tint = if (isMuted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * Square cover art. Shows the loaded image when [imageUrl] is available,
 * otherwise a muted placeholder with a music-note icon. AsyncImage loads and
 * caches the bitmap off the main thread via Coil.
 */
@Composable
private fun CoverArt(
    imageUrl: String?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        // Fill the available width (capped so it stays sane in landscape) and
        // force a square via aspectRatio. This makes the art noticeably bigger
        // on a phone than the old fixed 240.dp while never overflowing.
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
                contentDescription = "Cover art",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(96.dp),
            )
        }
    }
}

@Composable
private fun TrackInfo(
    tlTrack: TlTrack?,
    streamTitle: String?,
    onInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = tlTrack?.track
    // The live stream title (radio), if any - the real "now playing".
    val stream = streamTitle?.ifBlank { null }
    val streaming = stream != null
    val trackName = track?.name?.ifBlank { null }
    // On a stream the embedded title is the real "now playing", so promote it
    // to the headline and demote the track/stream name to a subtitle. Only show
    // "Nothing playing" when there's genuinely nothing.
    val headline = stream ?: trackName ?: "Nothing playing"
    // Subtitle sources: when streaming, the track/stream name is the station
    // label; otherwise fall back to artist.
    val artist = track?.artists?.mapNotNull { it.name }?.joinToString(", ").orEmpty()
    val album = track?.album?.name.orEmpty()
    val subtitle = if (streaming) (trackName ?: track?.uri.orEmpty()) else artist

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Title / artist / album, left-aligned, taking the available width.
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = headline,
                style = MaterialTheme.typography.headlineSmall,
                color = if (streaming) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Album only matters for a regular track, not a stream.
            if (!streaming && album.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = album,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Info affordance on the right, enabled only when there's a track.
        IconButton(onClick = onInfo, enabled = track != null) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = "Track info",
            )
        }
    }
}

/**
 * Seek bar with elapsed/total time.
 *
 * Compose note: while the user drags, we track the dragged value locally
 * (dragValue) and ignore incoming [positionMs] updates, so the thumb doesn't
 * jump around as the 1s ticker or events arrive mid-drag. On release we commit
 * the seek. When not dragging, the slider simply follows [positionMs].
 *
 * When [enabled] is false (playback stopped, or the track has no known length)
 * the whole bar is greyed out and can't be dragged.
 */
@Composable
private fun SeekBar(
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasDuration = durationMs > 0L
    // Only interactive when playback is active AND the track length is known.
    val isEnabled = enabled && hasDuration
    var isDragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    // Fraction (0..1) the slider should show right now.
    val sliderValue = if (isDragging) {
        dragValue
    } else if (hasDuration) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    // Time to show on the left: the dragged position while dragging, else live.
    val shownPositionMs = if (isDragging && hasDuration) {
        (dragValue * durationMs).toLong()
    } else {
        positionMs
    }

    // Grey the labels to match the slider's disabled look.
    val labelColor = if (isEnabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Slider(
            value = sliderValue,
            onValueChange = {
                isDragging = true
                dragValue = it
            },
            onValueChangeFinished = {
                if (isEnabled) onSeek((dragValue * durationMs).toLong())
                isDragging = false
            },
            enabled = isEnabled,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatTime(shownPositionMs),
                style = MaterialTheme.typography.labelMedium,
                color = labelColor,
            )
            Text(
                text = if (hasDuration) formatTime(durationMs) else "--:--",
                style = MaterialTheme.typography.labelMedium,
                color = labelColor,
            )
        }
    }
}

/** Format a millisecond duration as m:ss (or h:mm:ss for long tracks). */
private fun formatTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/** How many volume percent each hardware key press changes the server volume. */
private const val VOLUME_KEY_STEP = 5

/** How long the transient volume popup stays up after the last key press. */
private const val VOLUME_POPUP_TIMEOUT_MS = 2000L

/**
 * Walk the Context wrapper chain to the hosting [MainActivity], or null.
 *
 * Compose's LocalContext can be a ContextWrapper (e.g. themed), so the Activity
 * isn't always the direct context; we unwrap until we find it.
 */
private fun Context.findActivity(): MainActivity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is MainActivity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
