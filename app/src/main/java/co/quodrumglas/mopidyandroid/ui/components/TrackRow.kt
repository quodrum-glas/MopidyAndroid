package co.quodrumglas.mopidyandroid.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import co.quodrumglas.mopidyandroid.data.model.Track
import coil3.compose.AsyncImage

/**
 * A single track row in the queue-row style, shared across Library, Search and
 * Playlists. The layout (cover art, title / artist / album, duration) is the
 * same everywhere; only the available swipe actions differ per screen.
 *
 * Every action is optional: pass a callback to show its swipe button, omit it
 * (leave null) to hide that button. Left swipe reveals add-to-playlist and/or
 * remove; right swipe reveals play-now and/or play-next.
 *
 * [name] is the Ref's immediate name (renders at once); [details] fills in the
 * resolved artist / album / length lazily once loaded.
 */
@Composable
fun TrackRow(
    uri: String,
    name: String?,
    details: Track?,
    coverArtUrl: String?,
    controller: RevealController,
    onTap: () -> Unit,
    onInfo: () -> Unit,
    onAddToPlaylist: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onPlayNow: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    vertical: Int = 6,
    modifier: Modifier = Modifier,
) {
    val leftActions = buildList {
        onAddToPlaylist?.let {
            add(
                RevealAction(
                    icon = Icons.Filled.LibraryAdd,
                    label = "Add to playlist",
                    container = MaterialTheme.colorScheme.tertiaryContainer,
                    content = MaterialTheme.colorScheme.onTertiaryContainer,
                    onAction = it,
                ),
            )
        }
        onRemove?.let {
            add(
                RevealAction(
                    icon = Icons.Filled.Delete,
                    label = "Remove from playlist",
                    container = MaterialTheme.colorScheme.errorContainer,
                    content = MaterialTheme.colorScheme.onErrorContainer,
                    onAction = it,
                ),
            )
        }
    }
    val rightActions = buildList {
        onPlayNow?.let {
            add(
                RevealAction(
                    icon = Icons.Filled.PlayArrow,
                    label = "Play now",
                    container = MaterialTheme.colorScheme.primaryContainer,
                    content = MaterialTheme.colorScheme.onPrimaryContainer,
                    onAction = it,
                ),
            )
        }
        onPlayNext?.let {
            add(
                RevealAction(
                    icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                    label = "Play next",
                    container = MaterialTheme.colorScheme.secondaryContainer,
                    content = MaterialTheme.colorScheme.onSecondaryContainer,
                    onAction = it,
                ),
            )
        }
    }

    RevealRow(
        rowKey = uri,
        controller = controller,
        modifier = modifier,
        onClick = onTap,
        onLongPress = onInfo,
        leftActions = leftActions,
        rightActions = rightActions,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 8.dp, vertical = vertical.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(onClick = onInfo),
                contentAlignment = Alignment.Center,
            ) {
                if (coverArtUrl != null) {
                    AsyncImage(
                        model = coverArtUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name?.ifBlank { null } ?: details?.name ?: uri,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val artist = details?.artists?.mapNotNull { it.name }?.joinToString(", ").orEmpty()
                if (artist.isNotBlank()) {
                    Text(
                        text = artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val album = details?.album?.name.orEmpty()
                if (album.isNotBlank()) {
                    Text(
                        text = album,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            details?.length?.let { lengthMs ->
                Spacer(Modifier.width(12.dp))
                Text(
                    text = formatDuration(lengthMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Format a track length in ms as m:ss (or h:mm:ss when an hour or more). */
private fun formatDuration(ms: Long): String {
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
