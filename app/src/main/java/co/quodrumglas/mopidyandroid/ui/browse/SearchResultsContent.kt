package co.quodrumglas.mopidyandroid.ui.browse

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.Track
import androidx.lifecycle.viewmodel.compose.viewModel
import co.quodrumglas.mopidyandroid.ui.components.AddToPlaylistDialog
import co.quodrumglas.mopidyandroid.ui.components.RevealAction
import co.quodrumglas.mopidyandroid.ui.components.RevealController
import co.quodrumglas.mopidyandroid.ui.components.RevealRow
import co.quodrumglas.mopidyandroid.ui.components.rememberRevealController

/**
 * The Search results area: shows matching artists, albums and tracks after a
 * search. Tapping an album/artist drills into it (browse its uri) with a back
 * row returning to the results. Track rows are queue-style (tap = add,
 * swipe-left = play now, swipe-right = play next), with details/art lazy.
 */
@OptIn(ExperimentalFoundationApi::class, FlowPreview::class)
@Composable
fun SearchResultsContent(
    viewModel: SearchViewModel,
    settingsViewModel: SettingsViewModel = viewModel(),
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val coverArt by viewModel.coverArt.collectAsStateWithLifecycle()
    val trackDetails by viewModel.trackDetails.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val density by settingsViewModel.listDensity.collectAsStateWithLifecycle()

    val revealController = rememberRevealController()
    var addToPlaylistFor by remember { mutableStateOf<Pair<String, String?>?>(null) }
    // When non-null, the track-info dialog is shown for this track.
    var infoTrack by remember { mutableStateOf<Track?>(null) }

    // System back closes an album/artist drill-down (back to results) before
    // letting back bubble up to collapse Browse.
    BackHandler(enabled = uiState.drillInto != null) { viewModel.closeDrill() }
    LaunchedEffect(Unit) { viewModel.loadPlaylists() }

    val context = LocalContext.current
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    // Results and drill-down each keep their own scroll position so entering a
    // drill always starts at the top, and scrolling within the drill (or
    // backing out) never moves the results list underneath.
    val resultsListState = rememberLazyListState()
    val drillListState = rememberLazyListState()
    val inDrill = uiState.drillInto != null
    val listState = if (inDrill) drillListState else resultsListState

    // Every time we enter a (new) drill target, snap the drill list to the top.
    LaunchedEffect(uiState.drillInto) {
        if (uiState.drillInto != null) drillListState.scrollToItem(0)
    }

    // Lazy details/art for visible TRACK rows only (whether in results or a
    // drill-down). Album/artist/directory keys are skipped.
    LaunchedEffect(listState, uiState.tracks, uiState.drillItems, uiState.drillInto) {
        val trackUris = buildSet {
            uiState.tracks.forEach { add(it.uri) }
            uiState.drillItems.filter { it.type == "track" }.forEach { add(it.uri) }
        }
        snapshotFlow {
            // Item keys are prefixed ("type:index:uri") to tolerate duplicate
            // uris, so drop the two leading "type:index:" segments to recover
            // the raw uri. (uris contain colons, so only the first two colons
            // are prefix.)
            listState.layoutInfo.visibleItemsInfo
                .mapNotNull { it.key as? String }
                .map { it.substringAfter(':').substringAfter(':') }
        }
            // Coalesce scroll frames into one batched request per settled window.
            .debounce(120)
            .distinctUntilChanged()
            .collect { keys ->
                val visibleTracks = keys.filter { it in trackUris }
                if (visibleTracks.isNotEmpty()) viewModel.requestForVisible(visibleTracks)
            }
    }

    Box(modifier = modifier) {
        when {
            uiState.isLoading -> {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
            uiState.errorText != null -> {
                Text(
                    text = uiState.errorText!!,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            uiState.drillInto != null -> {
                // Drilled into an album/artist. The header (back + title +
                // play actions) stays pinned above a scrolling list.
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = viewModel::closeDrill) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to results",
                            )
                        }
                        Text(
                            text = uiState.drillInto!!,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val hasTracks = uiState.drillItems.any { it.type == "track" }
                        if (hasTracks) {
                            IconButton(onClick = viewModel::appendDrillTracks) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                    contentDescription = "Append all tracks to queue",
                                )
                            }
                            IconButton(onClick = viewModel::replaceWithDrillTracks) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "Replace queue and play all",
                                )
                            }
                        }
                    }
                    LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                        itemsIndexed(uiState.drillItems, key = { i, it -> "drill:$i:${it.uri}" }) { _, ref ->
                        if (ref.type == "track") {
                            SearchTrackRow(
                                name = ref.name,
                                uri = ref.uri,
                                details = trackDetails[ref.uri],
                                coverArtUrl = coverArt[ref.uri],
                                controller = revealController,
                                onTapAdd = { viewModel.addUriToQueue(ref.uri, ref.name) },
                                onPlayNow = { viewModel.playNow(ref.uri, ref.name) },
                                onPlayNext = { viewModel.playNext(ref.uri, ref.name) },
                                onAddToPlaylist = { addToPlaylistFor = ref.uri to ref.name },
                                onInfo = { (trackDetails[ref.uri])?.let { infoTrack = it } },
                                vertical = density.trackVertical,
                            )
                        } else {
                            NavRow(
                                name = ref.name ?: ref.uri,
                                icon = iconFor(ref.type),
                                onClick = { viewModel.drillInto(ref.uri, ref.name ?: "…") },
                                vertical = density.navVertical,
                            )
                        }
                    }
                    }
                }
            }
            !uiState.hasSearched -> {
                Text(
                    text = "Type and search",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            uiState.artists.isEmpty() && uiState.albums.isEmpty() && uiState.tracks.isEmpty() -> {
                Text(
                    text = "No results",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            else -> {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    if (uiState.artists.isNotEmpty()) {
                        itemsIndexed(uiState.artists, key = { i, it -> "artist:$i:" + (it.uri ?: it.name) }) { _, a ->
                            NavRow(
                                name = a.name ?: a.uri.orEmpty(),
                                icon = Icons.Filled.Person,
                                onClick = {
                                    a.uri?.let { viewModel.drillInto(it, a.name ?: "Artist") }
                                },
                                vertical = density.navVertical,
                            )
                        }
                    }
                    if (uiState.albums.isNotEmpty()) {
                        itemsIndexed(uiState.albums, key = { i, it -> "album:$i:" + (it.uri ?: it.name) }) { _, al ->
                            NavRow(
                                name = al.name ?: al.uri.orEmpty(),
                                icon = Icons.Filled.Album,
                                onClick = {
                                    al.uri?.let { viewModel.drillInto(it, al.name ?: "Album") }
                                },
                                vertical = density.navVertical,
                            )
                        }
                    }
                    if (uiState.tracks.isNotEmpty()) {
                        itemsIndexed(uiState.tracks, key = { i, it -> "track:$i:${it.uri}" }) { _, t ->
                            SearchTrackRow(
                                name = t.name,
                                uri = t.uri,
                                details = trackDetails[t.uri] ?: t,
                                coverArtUrl = coverArt[t.uri],
                                controller = revealController,
                                onTapAdd = { viewModel.addUriToQueue(t.uri, t.name) },
                                onPlayNow = { viewModel.playNow(t.uri, t.name) },
                                onPlayNext = { viewModel.playNext(t.uri, t.name) },
                                onAddToPlaylist = { addToPlaylistFor = t.uri to t.name },
                                onInfo = { (trackDetails[t.uri] ?: t).let { infoTrack = it } },
                                vertical = density.trackVertical,
                            )
                        }
                    }
                }
            }
        }
    }

    addToPlaylistFor?.let { (uri, name) ->
        AddToPlaylistDialog(
            playlists = playlists,
            onPick = { plUri, plName ->
                viewModel.addToExistingPlaylist(plUri, plName, uri, name)
                addToPlaylistFor = null
            },
            onCreate = { newName ->
                viewModel.createPlaylistAndAdd(newName, uri, name)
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

private fun iconFor(type: String?): ImageVector = when (type) {
    "album" -> Icons.Filled.Album
    "artist" -> Icons.Filled.Person
    "playlist" -> Icons.AutoMirrored.Filled.QueueMusic
    else -> Icons.Filled.Folder
}

/** A tappable artist/album/navigable row. */
@Composable
private fun NavRow(
    name: String,
    icon: ImageVector,
    onClick: () -> Unit,
    vertical: Int = 10,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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

/** A queue-style track row for search results / drill-downs. */
@Composable
private fun SearchTrackRow(
    name: String?,
    uri: String,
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
        rowKey = uri,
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
                    text = formatSearchTime(lengthMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatSearchTime(ms: Long): String {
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
