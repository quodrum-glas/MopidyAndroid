package co.quodrumglas.mopidyandroid.ui.browse

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.Track
import co.quodrumglas.mopidyandroid.ui.components.AddToPlaylistDialog
import co.quodrumglas.mopidyandroid.ui.components.RevealAction
import co.quodrumglas.mopidyandroid.ui.components.RevealController
import co.quodrumglas.mopidyandroid.ui.components.RevealRow
import co.quodrumglas.mopidyandroid.ui.components.rememberRevealController

/**
 * The Library browse view: a directory tree (core.library.browse). A sticky
 * header shows the current folder with a back button (up one level). Entries
 * are either navigable (directory / album / artist - tap to descend) or tracks
 * (queue-style rows: tap = add, swipe-left = play now, swipe-right = play next),
 * with artist/album/length and cover art resolved lazily per visible row.
 */
@OptIn(FlowPreview::class)
@Composable
fun LibraryContent(
    modifier: Modifier = Modifier,
    resetSignal: Int = 0,
    viewModel: LibraryViewModel = viewModel(),
    settingsViewModel: SettingsViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val coverArt by viewModel.coverArt.collectAsStateWithLifecycle()
    val trackDetails by viewModel.trackDetails.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val density by settingsViewModel.listDensity.collectAsStateWithLifecycle()

    val revealController = rememberRevealController()
    var addToPlaylistFor by remember { mutableStateOf<Ref?>(null) }
    // When non-null, the track-info dialog is shown for this track.
    var infoTrack by remember { mutableStateOf<Track?>(null) }
    LaunchedEffect(Unit) { viewModel.loadPlaylists() }

    // Re-tapping the active Library tab (resetSignal bumps) jumps to the root
    // folder. The initial 0 is ignored so first composition doesn't reset.
    LaunchedEffect(resetSignal) {
        if (resetSignal > 0) viewModel.goToRoot()
    }

    // System back steps up one library folder before letting back bubble up
    // (to collapse Browse). Only enabled when there's a parent level.
    BackHandler(enabled = uiState.canGoUp) { viewModel.goUp() }

    val context = LocalContext.current
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    val listState = rememberLazyListState()

    // Scroll-position stack mirroring the folder navigation stack. A single list
    // is reused across levels, so on descend we PUSH the parent's scroll and jump
    // the child to the top; on go-up we POP and restore the parent where it was.
    // The position we leave a child at is never saved (re-entering starts fresh).
    val scrollStack = remember { mutableStateListOf<Pair<Int, Int>>() }
    var prevDepth by remember { mutableStateOf(uiState.depth) }
    // Pending restore target set when going up; applied once the parent folder's
    // items have actually loaded so the scroll sticks.
    var pendingRestore by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    // Continuously remember the CURRENT level's live scroll position. We read
    // this when descending, because enter() clears items in the same state
    // update that bumps depth, so by the time the depth effect runs the list is
    // already empty and would report 0.
    val lastScroll = remember { mutableStateOf(0 to 0) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { lastScroll.value = it }
    }

    LaunchedEffect(uiState.depth) {
        val newDepth = uiState.depth
        when {
            newDepth > prevDepth -> {
                // Descending: remember where the parent was, then child at top.
                scrollStack.add(lastScroll.value)
                listState.scrollToItem(0)
            }
            newDepth < prevDepth -> {
                // Going up: pop the parent's saved position and restore it after
                // its items load (see the pendingRestore effect below).
                pendingRestore = if (scrollStack.isNotEmpty()) scrollStack.removeAt(scrollStack.lastIndex) else 0 to 0
            }
        }
        prevDepth = newDepth
    }

    // Apply a pending restore once the (parent) folder content is present.
    LaunchedEffect(pendingRestore, uiState.items, uiState.isLoading) {
        val target = pendingRestore ?: return@LaunchedEffect
        if (uiState.isLoading || uiState.items.isEmpty()) return@LaunchedEffect
        listState.scrollToItem(target.first, target.second)
        pendingRestore = null
    }

    // Resolve details + art for visible TRACK rows only, in one batched call
    // per window (directories excluded - lookup/get_images on a non-track uri
    // can hang the round-trip).
    LaunchedEffect(listState, uiState.items) {
        val trackUris = uiState.items.filter { it.type == "track" }.map { it.uri }.toSet()
        snapshotFlow {
            // Item keys are prefixed ("$i:uri") to tolerate duplicate uris, so
            // strip the leading "index:" to recover the raw uri. (uris contain
            // colons, so split on the FIRST colon only.)
            listState.layoutInfo.visibleItemsInfo
                .mapNotNull { it.key as? String }
                .map { it.substringAfter(':') }
        }
            // Coalesce scroll frames: wait for the scroll to settle, then fire
            // ONE batched request for the whole settled window (not per row).
            .debounce(120)
            .distinctUntilChanged()
            .collect { visibleKeys ->
                val visibleTracks = visibleKeys.filter { it in trackUris }
                if (visibleTracks.isNotEmpty()) viewModel.requestForVisible(visibleTracks)
            }
    }

    PullToRefreshBox(
        // Show the pull-refresh wheel only for an actual refresh (content
        // already present), not the initial load - the centered spinner below
        // covers that, so we don't get two wheels at once.
        isRefreshing = uiState.isLoading && uiState.items.isNotEmpty(),
        onRefresh = viewModel::refresh,
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
        ) {
            stickyHeader {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = viewModel::goUp, enabled = uiState.canGoUp) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Up one level",
                        )
                    }
                    Text(
                        text = uiState.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    // Append / Replace act on the current folder's tracks;
                    // only enabled when this folder actually contains tracks.
                    val hasTracks = uiState.items.any { it.type == "track" }
                    if (hasTracks) {
                        IconButton(onClick = viewModel::appendAllTracks) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                contentDescription = "Append all tracks to queue",
                            )
                        }
                        IconButton(onClick = viewModel::replaceWithAllTracks) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Replace queue and play all tracks",
                            )
                        }
                    }
                }
            }

            if (uiState.isLoading && uiState.items.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            }

            uiState.errorText?.let { err ->
                item {
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            // Tidal can return the same uri twice within a browse result
            // (e.g. a playlist listed under multiple sections), which would
            // collide as a LazyColumn key and crash on scroll. Prefix the key
            // with the index to keep it unique.
            itemsIndexed(uiState.items, key = { i, it -> "$i:${it.uri}" }) { _, ref ->
                if (ref.type == "track") {
                    LibraryTrackRow(
                        ref = ref,
                        details = trackDetails[ref.uri],
                        coverArtUrl = coverArt[ref.uri],
                        controller = revealController,
                        onTapAdd = { viewModel.addItemToQueue(ref) },
                        onPlayNow = { viewModel.playNow(ref) },
                        onPlayNext = { viewModel.playNext(ref) },
                        onAddToPlaylist = { addToPlaylistFor = ref },
                        onInfo = { trackDetails[ref.uri]?.let { infoTrack = it } },
                        vertical = density.trackVertical,
                    )
                } else {
                    LibraryDirRow(ref = ref, onOpen = { viewModel.enter(ref) }, vertical = density.navVertical)
                }
            }
        }
    }

    // Add-to-playlist picker for a swiped track.
    addToPlaylistFor?.let { ref ->
        AddToPlaylistDialog(
            playlists = playlists,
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

    co.quodrumglas.mopidyandroid.ui.components.TrackInfoDialog(
        track = infoTrack,
        onDismiss = { infoTrack = null },
    )
}

/** A navigable (non-track) entry: directory, album, or artist. Tap to descend. */
@Composable
private fun LibraryDirRow(
    ref: Ref,
    onOpen: () -> Unit,
    vertical: Int = 10,
    modifier: Modifier = Modifier,
) {
    val icon: ImageVector = when (ref.type) {
        "album" -> Icons.Filled.Album
        "artist" -> Icons.Filled.Person
        "playlist" -> Icons.AutoMirrored.Filled.QueueMusic
        else -> Icons.Filled.Folder
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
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
            text = ref.name ?: ref.uri,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A track entry in the queue-row style. Tap = add to queue; swipe RIGHT = add
 * to playlist; swipe LEFT = play now / play next. Name shows from the Ref
 * immediately; artist / album / length fill in from [details] once resolved.
 */
@Composable
private fun LibraryTrackRow(
    ref: Ref,
    details: Track?,
    coverArtUrl: String?,
    controller: RevealController,
    onTapAdd: () -> Unit,
    onPlayNow: () -> Unit,
    onPlayNext: () -> Unit,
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
                    text = formatLibraryTime(lengthMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Format a millisecond duration as m:ss (or h:mm:ss for long tracks). */
private fun formatLibraryTime(ms: Long): String {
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
