package co.quodrumglas.mopidyandroid.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * A navigable (non-track) entry shared by the browse screens: directory,
 * album, artist or playlist. An icon, then the name; tap to descend.
 *
 * Swipe actions are optional, like [TrackRow]: pass a callback to show its
 * button, omit it to hide it. Swipe right reveals [onDelete]; swipe left
 * reveals [onAddToQueue] and [onReplaceQueue]. With none supplied it is a plain
 * tap row. Swipe actions also need [controller] and [rowKey] (one open row at a
 * time).
 */
@Composable
fun NavRow(
    name: String,
    icon: ImageVector,
    onClick: () -> Unit,
    vertical: Int = 10,
    modifier: Modifier = Modifier,
    controller: RevealController? = null,
    rowKey: Any? = null,
    onAddToQueue: (() -> Unit)? = null,
    onReplaceQueue: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val leftActions = buildList {
        onDelete?.let {
            add(
                RevealAction(
                    icon = Icons.Filled.Delete,
                    label = "Delete",
                    container = MaterialTheme.colorScheme.errorContainer,
                    content = MaterialTheme.colorScheme.onErrorContainer,
                    onAction = it,
                ),
            )
        }
    }
    val rightActions = buildList {
        onAddToQueue?.let {
            add(
                RevealAction(
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    label = "Add to queue",
                    container = MaterialTheme.colorScheme.secondaryContainer,
                    content = MaterialTheme.colorScheme.onSecondaryContainer,
                    onAction = it,
                ),
            )
        }
        onReplaceQueue?.let {
            add(
                RevealAction(
                    icon = Icons.Filled.PlayArrow,
                    label = "Replace queue and play",
                    container = MaterialTheme.colorScheme.primaryContainer,
                    content = MaterialTheme.colorScheme.onPrimaryContainer,
                    onAction = it,
                ),
            )
        }
    }

    if (controller != null && rowKey != null && (leftActions.isNotEmpty() || rightActions.isNotEmpty())) {
        RevealRow(
            rowKey = rowKey,
            controller = controller,
            modifier = modifier,
            onClick = onClick,
            leftActions = leftActions,
            rightActions = rightActions,
        ) {
            NavRowContent(
                name = name,
                icon = icon,
                vertical = vertical,
                modifier = Modifier.background(MaterialTheme.colorScheme.surface),
            )
        }
    } else {
        NavRowContent(
            name = name,
            icon = icon,
            vertical = vertical,
            modifier = modifier.clickable(onClick = onClick),
        )
    }
}

@Composable
private fun NavRowContent(
    name: String,
    icon: ImageVector,
    vertical: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = vertical.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The leading glyph for a navigable Ref [type], consistent across screens. */
fun navIconFor(type: String?): ImageVector = when (type) {
    "album" -> Icons.Filled.Album
    "artist" -> Icons.Filled.Person
    "playlist" -> Icons.AutoMirrored.Filled.QueueMusic
    else -> Icons.Filled.Folder
}
