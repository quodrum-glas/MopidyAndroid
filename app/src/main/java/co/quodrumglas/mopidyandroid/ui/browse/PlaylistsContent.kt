package co.quodrumglas.mopidyandroid.ui.browse

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.Track
import co.quodrumglas.mopidyandroid.ui.components.RevealAction
import co.quodrumglas.mopidyandroid.ui.components.AddToPlaylistDialog
import co.quodrumglas.mopidyandroid.ui.components.RevealController
import co.quodrumglas.mopidyandroid.ui.components.RevealRow
import co.quodrumglas.mopidyandroid.ui.components.rememberRevealController

/**
 * The Playlists view shown in the Browse middle. Two levels:
 *   - Playlist list: each row swipe-right ADDS the playlist to the queue,
 *     swipe-left REPLACES the queue with it (and plays). Tap opens the
 *     playlist's tracks.
 *   - Opened playlist: its tracks; tap a track to play it; a back row returns
 *     to the list.
 */
@Composable
fun PlaylistsContent(
    modifier: Modifier = Modifier,
    resetSignal: Int = 0,
    viewModel: PlaylistsViewModel = viewModel(),
    settingsViewModel: SettingsViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val coverArt by viewModel.coverArt.collectAsStateWithLifecycle()
    val trackDetails by viewModel.trackDetails.collectAsStateWithLifecycle()
    val density by settingsViewModel.listDensity.collectAsStateWithLifecycle()

    // Re-tapping the active Playlists tab (resetSignal bumps) closes any opened
    // playlist, back to the list. The initial 0 is ignored.
    LaunchedEffect(resetSignal) {
        if (resetSignal > 0) viewModel.closePlaylist()
    }

    // The playlist track whose add-to-playlist picker is open, or null.
    var addToPlaylistFor by remember { mutableStateOf<Ref?>(null) }
    // The playlist track pending a remove-confirmation, or null.
    var pendingRemove by remember { mutableStateOf<Ref?>(null) }
    // The playlist (root item) pending a delete-confirmation, or null.
    var pendingDelete by remember { mutableStateOf<Ref?>(null) }
    // When non-null, the track-info dialog is shown for this track.
    var infoTrack by remember { mutableStateOf<Track?>(null) }

    // Scroll state for the root playlist list, hoisted so it survives opening
    // and closing a playlist - going back keeps the list where it was.
    val rootListState = rememberLazyListState()

    // System back, when a playlist is open, returns to the playlist list
    // (rather than letting back propagate up to close Browse / the app).
    BackHandler(enabled = uiState.opened != null) {
        viewModel.closePlaylist()
    }

    // One-shot messages (add/replace results) via toast.
    val context = LocalContext.current
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    PullToRefreshBox(
        // Only the pull-refresh wheel on a genuine refresh of the already-
        // populated playlist list; initial load / opening a playlist use their
        // own centered spinners, so we avoid two wheels at once.
        isRefreshing = uiState.isLoading && uiState.opened == null &&
            uiState.playlists.isNotEmpty(),
        onRefresh = viewModel::refresh,
        modifier = modifier,
    ) {
        when {
            uiState.isLoading && uiState.playlists.isEmpty() && uiState.opened == null -> {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
            uiState.errorText != null -> {
                Text(
                    text = uiState.errorText!!,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            uiState.opened != null -> {
                OpenedPlaylist(
                    title = uiState.opened?.name ?: "Playlist",
                    items = uiState.openedItems,
                    isLoading = uiState.isLoading,
                    coverArt = coverArt,
                    trackDetails = trackDetails,
                    onRequestVisible = viewModel::requestForVisible,
                    onBack = viewModel::closePlaylist,
                    onAppendAll = viewModel::addAllToQueue,
                    onReplaceAll = viewModel::replaceQueueWithAll,
                    onAddItem = viewModel::addItemToQueue,
                    onPlayNow = viewModel::playNow,
                    onPlayNext = viewModel::playNext,
                    onRemoveFromPlaylist = { pendingRemove = it },
                    onAddToPlaylist = { addToPlaylistFor = it },
                    onShowInfo = { infoTrack = it },
                    trackVertical = density.trackVertical,
                )
            }
            uiState.playlists.isEmpty() -> {
                Text(
                    text = "No playlists.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            else -> {
                // One-at-a-time reveal controller for the root playlist list.
                val listReveal = rememberRevealController()
                LazyColumn(
                    state = rootListState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    itemsIndexed(uiState.playlists, key = { i, it -> "$i:${it.uri}" }) { _, playlist ->
                        PlaylistRow(
                            playlist = playlist,
                            controller = listReveal,
                            onOpen = { viewModel.openPlaylist(playlist) },
                            onAdd = { viewModel.addToQueue(playlist) },
                            onReplace = { viewModel.replaceQueue(playlist) },
                            onDelete = { pendingDelete = playlist },
                            vertical = density.navVertical,
                        )
                    }
                }
            }
        }
    }

    // Add-to-playlist picker for a swiped track (reuses the loaded playlists).
    addToPlaylistFor?.let { ref ->
        AddToPlaylistDialog(
            playlists = uiState.playlists,
            onPick = { uri, name ->
                viewModel.addToExistingPlaylist(uri, name, ref.uri, ref.name)
                addToPlaylistFor = null
            },
            onCreate = { name ->
                viewModel.createPlaylistAndAdd(name, ref.uri, ref.name)
                addToPlaylistFor = null
            },
            onDismiss = { addToPlaylistFor = null },
        )
    }

    // Confirm before removing a track from the stored playlist.
    pendingRemove?.let { ref ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
            title = { Text("Remove from playlist?") },
            text = {
                Text("Remove \"${ref.name ?: "this track"}\" from this playlist?")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeFromOpenedPlaylist(ref.uri)
                    pendingRemove = null
                }) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemove = null }) { Text("Cancel") }
            },
        )
    }

    // Confirm before deleting a whole playlist (irreversible on the server).
    pendingDelete?.let { ref ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
            title = { Text("Delete playlist?") },
            text = {
                Text("Permanently delete \"${ref.name ?: "this playlist"}\"? This can't be undone.")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deletePlaylist(ref)
                    pendingDelete = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            },
        )
    }

    co.quodrumglas.mopidyandroid.ui.components.TrackInfoDialog(
        track = infoTrack,
        onDismiss = { infoTrack = null },
    )
}

/**
 * A playlist row. Per the app-wide rule, playlist-directed actions sit on the
 * LEFT (swipe right) and queue-directed actions on the RIGHT (swipe left):
 *   swipe right reveals DELETE playlist; swipe left reveals ADD to queue and
 *   REPLACE queue & play. You tap the revealed button to act, so a stray or
 *   long swipe never fires an action. Tap the row to open its tracks.
 */
@Composable
private fun PlaylistRow(
    playlist: Ref,
    controller: RevealController,
    onOpen: () -> Unit,
    onAdd: () -> Unit,
    onReplace: () -> Unit,
    onDelete: () -> Unit,
    vertical: Int = 10,
    modifier: Modifier = Modifier,
) {
    RevealRow(
        rowKey = playlist.uri,
        controller = controller,
        modifier = modifier,
        onClick = onOpen,
        leftActions = listOf(
            RevealAction(
                icon = Icons.Filled.Delete,
                label = "Delete playlist",
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
                onAction = onDelete,
            ),
        ),
        rightActions = listOf(
            RevealAction(
                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                label = "Add to queue",
                container = MaterialTheme.colorScheme.secondaryContainer,
                content = MaterialTheme.colorScheme.onSecondaryContainer,
                onAction = onAdd,
            ),
            RevealAction(
                icon = Icons.Filled.PlayArrow,
                label = "Replace queue and play",
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
                onAction = onReplace,
            ),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = vertical.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = playlist.name ?: playlist.uri,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The opened-playlist view: a sticky header (back, title, Append, Replace) that
 * stays pinned while the track list scrolls beneath it.
 */
@OptIn(FlowPreview::class)
@Composable
private fun OpenedPlaylist(
    title: String,
    items: List<Ref>,
    isLoading: Boolean,
    coverArt: Map<String, String?>,
    trackDetails: Map<String, Track>,
    onRequestVisible: (List<String>) -> Unit,
    onBack: () -> Unit,
    onAppendAll: () -> Unit,
    onReplaceAll: () -> Unit,
    onAddItem: (Ref) -> Unit,
    onPlayNow: (Ref) -> Unit,
    onPlayNext: (Ref) -> Unit,
    onRemoveFromPlaylist: (Ref) -> Unit,
    onAddToPlaylist: (Ref) -> Unit,
    onShowInfo: (Track) -> Unit,
    trackVertical: Int = 6,
    modifier: Modifier = Modifier,
) {
    val revealController = rememberRevealController()
    val listState = rememberLazyListState()

    // For rows actually visible, lazily fetch cover art AND resolve full track
    // details (artist/album/length). Names come from the Refs immediately, so
    // the list renders at once and the rest fills in as you scroll. The
    // ViewModel dedupes both, so re-visiting a row is cheap.
    LaunchedEffect(listState, items) {
        snapshotFlow {
            // Item keys are prefixed ("$i:uri") to tolerate duplicate uris, so
            // strip the leading "index:" to recover the raw uri. (uris contain
            // colons, so split on the FIRST colon only.)
            listState.layoutInfo.visibleItemsInfo
                .mapNotNull { it.key as? String }
                .map { it.substringAfter(':') }
        }
            // Coalesce scroll frames into one batched request per settled window.
            .debounce(120)
            .distinctUntilChanged()
            .collect { visibleKeys ->
                if (visibleKeys.isNotEmpty()) onRequestVisible(visibleKeys)
            }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
    ) {
        stickyHeader {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to playlists",
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val enabled = items.isNotEmpty()
                // Append all to queue.
                IconButton(onClick = onAppendAll, enabled = enabled) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = "Append all to queue",
                    )
                }
                // Replace queue with all and play.
                IconButton(onClick = onReplaceAll, enabled = enabled) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Replace queue and play all",
                    )
                }
            }
        }
        if (isLoading) {
            item {
                Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        }
        itemsIndexed(items, key = { i, it -> "$i:${it.uri}" }) { _, ref ->
            PlaylistTrackRow(
                ref = ref,
                details = trackDetails[ref.uri],
                coverArtUrl = coverArt[ref.uri],
                controller = revealController,
                onTapAdd = { onAddItem(ref) },
                onPlayNow = { onPlayNow(ref) },
                onPlayNext = { onPlayNext(ref) },
                onRemoveFromPlaylist = { onRemoveFromPlaylist(ref) },
                onAddToPlaylist = { onAddToPlaylist(ref) },
                onInfo = { trackDetails[ref.uri]?.let(onShowInfo) },
                vertical = trackVertical,
            )
        }
    }
}

/**
 * A playlist track row in the queue-row visual style (thumbnail + title).
 * Tap = add to queue. Swipe RIGHT (start-to-end) = add to playlist / remove
 * from playlist; swipe LEFT (end-to-start) = play now / play next. Like the
 * queue screen, the row never actually dismisses: we veto the settle
 * (confirmValueChange returns false) and fire the action, so the row springs
 * back.
 *
 * The thumbnail is a music-note placeholder: playlist items come from
 * get_items as lightweight Refs with no cover art, and we deliberately avoid a
 * per-track image fetch here.
 */
@Composable
private fun PlaylistTrackRow(
    ref: Ref,
    details: Track?,
    coverArtUrl: String?,
    controller: RevealController,
    onTapAdd: () -> Unit,
    onPlayNow: () -> Unit,
    onPlayNext: () -> Unit,
    onRemoveFromPlaylist: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onInfo: () -> Unit,
    vertical: Int = 6,
    modifier: Modifier = Modifier,
) {
    RevealRow(
        rowKey = ref.uri,
        controller = controller,
        modifier = modifier,
        onClick = onTapAdd,
        onLongPress = onInfo,
        leftActions = listOf(
            RevealAction(
                icon = Icons.Filled.LibraryAdd,
                label = "Add to playlist",
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
                onAction = onAddToPlaylist,
            ),
            RevealAction(
                icon = Icons.Filled.Delete,
                label = "Remove from playlist",
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
                onAction = onRemoveFromPlaylist,
            ),
        ),
        rightActions = listOf(
            RevealAction(
                icon = Icons.Filled.PlayArrow,
                label = "Play now",
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
                onAction = onPlayNow,
            ),
            RevealAction(
                icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                label = "Play next",
                container = MaterialTheme.colorScheme.secondaryContainer,
                content = MaterialTheme.colorScheme.onSecondaryContainer,
                onAction = onPlayNext,
            ),
        ),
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
                    text = ref.name?.ifBlank { null } ?: details?.name ?: ref.uri,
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
                    text = formatTime(lengthMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
