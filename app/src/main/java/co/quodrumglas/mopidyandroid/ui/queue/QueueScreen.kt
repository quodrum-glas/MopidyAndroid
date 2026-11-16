package co.quodrumglas.mopidyandroid.ui.queue

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import co.quodrumglas.mopidyandroid.data.model.TlTrack
import co.quodrumglas.mopidyandroid.ui.browse.SettingsViewModel
import co.quodrumglas.mopidyandroid.ui.components.AddToPlaylistDialog
import co.quodrumglas.mopidyandroid.ui.components.RevealAction
import co.quodrumglas.mopidyandroid.ui.components.RevealController
import co.quodrumglas.mopidyandroid.ui.components.RevealRow
import co.quodrumglas.mopidyandroid.ui.components.rememberRevealController

/**
 * The play-queue screen: a read-only list of the queued tracks with the
 * currently playing one highlighted. Reached by swiping right from Now Playing.
 *
 * Compose note: like Now Playing, this re-renders whenever
 * [QueueViewModel.uiState] changes, which includes server-pushed events. So if
 * the queue or current track changes from another Mopidy client, the list and
 * highlight update on their own.
 */
@Composable
fun QueueScreen(
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    viewModel: QueueViewModel = viewModel(),
    settingsViewModel: SettingsViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val coverArt by viewModel.coverArt.collectAsStateWithLifecycle()
    val density by settingsViewModel.listDensity.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    var menuOpen by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }

    // Swipe-reveal: one row open at a time.
    val revealController = rememberRevealController()
    // The track whose "add to playlist" picker is open, or null.
    var addToPlaylistFor by remember { mutableStateOf<TlTrack?>(null) }
    // When non-null, the track-info dialog is shown for this track.
    var infoTrack by remember { mutableStateOf<TlTrack?>(null) }
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.loadPlaylists() }

    // Long-press drag-to-reorder state. draggingTlid identifies the picked-up
    // row; dragAccumY is the finger travel since the last swap. When it crosses
    // one row's height we swap with the neighbour (optimistic move) and reset.
    var draggingTlid by remember { mutableStateOf<Int?>(null) }
    var dragAccumY by remember { mutableFloatStateOf(0f) }
    var rowHeightPx by remember { mutableFloatStateOf(1f) }

    // Surface one-shot messages (save/clear results) as a toast, then consume.
    val context = LocalContext.current
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    // Auto-scroll the currently playing track into view. We only do this when
    // the current track changes (not on every recomposition) so we don't fight
    // the user's own scrolling while they browse the queue.
    LaunchedEffect(uiState.currentTlid, uiState.tracks) {
        val tlid = uiState.currentTlid ?: return@LaunchedEffect
        val index = uiState.tracks.indexOfFirst { it.tlid == tlid }
        if (index >= 0) listState.scrollToItem(index)
    }

    // Batch cover-art for visible rows in one get_images call per window
    // (rows are keyed by tlid; map those to track uris).
    LaunchedEffect(listState, uiState.tracks) {
        val byTlid = uiState.tracks.associate { it.tlid to it.track.uri }
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int }
        }.collect { visibleTlids ->
            val uris = visibleTlids.mapNotNull { byTlid[it] }
            if (uris.isNotEmpty()) viewModel.requestCoverArtFor(uris)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Queue header icon: tap for queue actions (clear / save).
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = "Queue actions",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(Icons.Filled.Delete, contentDescription = null)
                        },
                        text = { Text("Clear") },
                        enabled = uiState.tracks.isNotEmpty(),
                        onClick = {
                            menuOpen = false
                            showClearConfirm = true
                        },
                    )
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                        },
                        text = { Text("Save to playlist") },
                        enabled = uiState.tracks.isNotEmpty(),
                        onClick = {
                            menuOpen = false
                            showSaveDialog = true
                        },
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            // Back to Now Playing (the page to the right in the pager).
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "Back to Now Playing",
                )
            }
        }

        when {
            uiState.isLoading && uiState.tracks.isEmpty() -> {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            uiState.errorText != null -> {
                Text(
                    uiState.errorText!!,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            uiState.tracks.isEmpty() -> {
                Text(
                    "The queue is empty.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(uiState.tracks, key = { _, it -> it.tlid }) { _, tlTrack ->
                        QueueRow(
                            tlTrack = tlTrack,
                            isCurrent = tlTrack.tlid == uiState.currentTlid,
                            coverArtUrl = coverArt[tlTrack.track.uri],
                            controller = revealController,
                            isDragging = draggingTlid == tlTrack.tlid,
                            dragOffsetY = if (draggingTlid == tlTrack.tlid) dragAccumY else 0f,
                            onRowHeight = { rowHeightPx = it },
                            onDragStart = {
                                draggingTlid = tlTrack.tlid
                                dragAccumY = 0f
                            },
                            onDrag = { delta ->
                                dragAccumY += delta
                                // When accumulated travel exceeds one row, swap
                                // with the neighbour in that direction.
                                val from = uiState.tracks.indexOfFirst { it.tlid == draggingTlid }
                                if (from >= 0) {
                                    if (dragAccumY > rowHeightPx && from < uiState.tracks.lastIndex) {
                                        viewModel.moveTrack(from, from + 1)
                                        dragAccumY -= rowHeightPx
                                    } else if (dragAccumY < -rowHeightPx && from > 0) {
                                        viewModel.moveTrack(from, from - 1)
                                        dragAccumY += rowHeightPx
                                    }
                                }
                            },
                            onDragEnd = {
                                draggingTlid = null
                                dragAccumY = 0f
                            },
                            onPlay = { viewModel.playTrack(tlTrack.tlid) },
                            onRemove = { viewModel.removeTrack(tlTrack.tlid) },
                            onAddToPlaylist = { addToPlaylistFor = tlTrack },
                            onInfo = { infoTrack = tlTrack },
                            vertical = density.trackVertical,
                        )
                    }
                }
            }
        }
    }

    // Confirm before clearing the whole queue.
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
            title = { Text("Clear queue?") },
            text = { Text("This removes all tracks from the current queue.") },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    viewModel.clearQueue()
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            },
        )
    }

    // Name-entry dialog for saving the queue as a new playlist.
    if (showSaveDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            icon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
            title = { Text("Save to playlist") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Playlist name") },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        showSaveDialog = false
                        viewModel.saveQueueAsPlaylist(name.trim())
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) { Text("Cancel") }
            },
        )
    }

    // Add-to-playlist picker for a swiped track.
    addToPlaylistFor?.let { tl ->
        AddToPlaylistDialog(
            playlists = playlists,
            onPick = { uri, name ->
                viewModel.addToExistingPlaylist(uri, name, tl.track.uri, tl.track.name)
                addToPlaylistFor = null
            },
            onCreate = { name ->
                viewModel.createPlaylistAndAdd(name, tl.track.uri, tl.track.name)
                addToPlaylistFor = null
            },
            onDismiss = { addToPlaylistFor = null },
        )
    }

    co.quodrumglas.mopidyandroid.ui.components.TrackInfoDialog(
        track = infoTrack?.track,
        onDismiss = { infoTrack = null },
    )
}

/**
 * A single queue row: shows title, artist(s) and duration. Tap to play this
 * entry now; swipe right (start-to-end) to remove it from the queue. The
 * currently playing row gets a tinted background and primary text colour so it
 * stands out while scrolling.
 */
@Composable
private fun QueueRow(
    tlTrack: TlTrack,
    isCurrent: Boolean,
    coverArtUrl: String?,
    controller: RevealController,
    isDragging: Boolean,
    dragOffsetY: Float,
    onRowHeight: (Float) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onInfo: () -> Unit,
    vertical: Int = 6,
    modifier: Modifier = Modifier,
) {
    // While this row is being dragged, lift it visually (offset + raise above
    // siblings). A long-press anywhere on the row picks it up; vertical drags
    // then reorder. The long-press requirement keeps this from fighting the
    // horizontal swipe-reveal or the list scroll.
    val rowModifier = modifier
        .onSizeChanged { onRowHeight(it.height.toFloat()) }
        .zIndex(if (isDragging) 1f else 0f)
        .graphicsLayer { translationY = if (isDragging) dragOffsetY else 0f }
        .pointerInput(tlTrack.tlid) {
            detectDragGesturesAfterLongPress(
                onDragStart = { onDragStart() },
                onDragEnd = { onDragEnd() },
                onDragCancel = { onDragEnd() },
                onDrag = { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.y)
                },
            )
        }

    RevealRow(
        rowKey = tlTrack.tlid,
        controller = controller,
        modifier = rowModifier,
        onClick = onPlay,
        leftActions = listOf(
            RevealAction(
                icon = Icons.Filled.Delete,
                label = "Remove from queue",
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
                onAction = onRemove,
            ),
            RevealAction(
                icon = Icons.Filled.LibraryAdd,
                label = "Add to playlist",
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
                onAction = onAddToPlaylist,
            ),
        ),
        rightActions = emptyList(),
    ) {
        QueueRowContent(
            tlTrack = tlTrack,
            isCurrent = isCurrent,
            coverArtUrl = coverArtUrl,
            onInfo = onInfo,
            vertical = vertical,
        )
    }
}

/** The visual content of a queue row, independent of swipe behaviour. */
@Composable
private fun QueueRowContent(
    tlTrack: TlTrack,
    isCurrent: Boolean,
    coverArtUrl: String?,
    onInfo: () -> Unit,
    vertical: Int = 6,
    modifier: Modifier = Modifier,
) {
    val track = tlTrack.track
    val title = track.name?.ifBlank { null } ?: track.uri
    val artist = track.artists.mapNotNull { it.name }.joinToString(", ")
    // Album comes straight from the track data already in the queue, no call.
    val album = track.album?.name.orEmpty()

    val titleColor =
        if (isCurrent) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurface
    val background =
        if (isCurrent) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surface

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(background)
            .padding(horizontal = 8.dp, vertical = vertical.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Leading cover-art thumbnail ("picon"), like Now Playing. Shows the
        // art once loaded, otherwise a music-note placeholder in a tinted box.
        QueueThumbnail(imageUrl = coverArtUrl, onClick = onInfo)
        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (artist.isNotBlank()) {
                Text(
                    text = artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
        track.length?.let { lengthMs ->
            Spacer(Modifier.width(12.dp))
            Text(
                text = formatTime(lengthMs),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * A small square cover-art thumbnail for a queue row. Shows the loaded image
 * when available, otherwise a muted placeholder with a music-note icon.
 */
@Composable
private fun QueueThumbnail(
    imageUrl: String?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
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
