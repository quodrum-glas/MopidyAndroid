package co.quodrumglas.mopidyandroid.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import co.quodrumglas.mopidyandroid.data.model.Track

/**
 * Full-metadata dialog for a single [track]. Shows every field the server
 * reported, skipping any that are null/blank, so radio streams and sparsely
 * tagged files don't show empty rows.
 */
@Composable
fun TrackInfoDialog(
    track: Track?,
    onDismiss: () -> Unit,
) {
    if (track == null) return

    val artists = track.artists.mapNotNull { it.name }.joinToString(", ")
    val album = track.album?.name.orEmpty()
    val albumArtists = track.album?.artists?.mapNotNull { it.name }?.joinToString(", ").orEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
        title = { Text(track.name?.ifBlank { null } ?: "Track info") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                InfoRow("Artist", artists)
                InfoRow("Album", album)
                InfoRow("Album artist", albumArtists.takeIf { it != artists })
                InfoRow("Length", track.length?.let { formatDuration(it) })
                InfoRow("Track", track.trackNo?.toString())
                InfoRow("Disc", track.discNo?.toString())
                InfoRow("Genre", track.genre)
                InfoRow("Date", track.date)
                InfoRow("Bitrate", track.bitrate?.let { "$it kbps" })
                InfoRow("Comment", track.comment)
                InfoRow("MusicBrainz", track.musicbrainzId)
                InfoRow("URI", track.uri)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

/** One label/value line; renders nothing when [value] is null or blank. */
@Composable
private fun InfoRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(96.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Spacer(Modifier.height(8.dp))
}

/** ms -> "m:ss" or "h:mm:ss". */
private fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
