package co.quodrumglas.mopidyandroid.ui.browse

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.Track
import co.quodrumglas.mopidyandroid.ui.components.AddToPlaylistDialog
import co.quodrumglas.mopidyandroid.ui.components.BrowseConfig
import co.quodrumglas.mopidyandroid.ui.components.BrowseScreen
import co.quodrumglas.mopidyandroid.ui.components.BrowseSection
import co.quodrumglas.mopidyandroid.ui.components.TrackInfoDialog

/**
 * The Search results area, rendered through the shared [BrowseScreen]. After a
 * search it shows matching artists, albums and tracks; tapping an artist or
 * album drills into it (one level, with a pinned back header) and back returns
 * to the results exactly where they were left.
 */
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

    var addToPlaylistFor by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var infoTrack by remember { mutableStateOf<Track?>(null) }
    LaunchedEffect(Unit) { viewModel.loadPlaylists() }

    // System back closes a drill-down (back to results) before letting back
    // bubble up to collapse Browse.
    val inDrill = uiState.drillInto != null
    BackHandler(enabled = inDrill) { viewModel.closeDrill() }

    // Search hits already carry artist/album/length, so use them until the
    // lazily resolved full details arrive.
    val details = remember(uiState.tracks, trackDetails) {
        uiState.tracks.associateBy { it.uri } + trackDetails
    }

    val sections = when {
        inDrill -> listOf(BrowseSection(refs = uiState.drillItems))
        // Show a plain spinner while a new search runs, not the stale results.
        uiState.isLoading -> emptyList()
        else -> listOf(
            BrowseSection(
                refs = uiState.artists.map { Ref(uri = it.uri.orEmpty(), name = it.name, type = "artist") },
            ),
            BrowseSection(
                refs = uiState.albums.map { Ref(uri = it.uri.orEmpty(), name = it.name, type = "album") },
            ),
            BrowseSection(
                refs = uiState.tracks.map { Ref(uri = it.uri, name = it.name, type = "track") },
            ),
        )
    }
    val hasDrillTracks = uiState.drillItems.any { it.type == "track" }
    val config = BrowseConfig(
        sections = sections,
        isLoading = uiState.isLoading,
        error = uiState.errorText,
        emptyText = when {
            inDrill -> "Nothing here"
            !uiState.hasSearched -> "Type and search"
            else -> "No results"
        },
        trackDetails = details,
        coverArt = coverArt,
        title = uiState.drillInto,
        canGoUp = inDrill,
        onUp = viewModel::closeDrill,
        // Nothing to repeat until a search has run.
        onRefresh = if (uiState.hasSearched || inDrill) viewModel::refresh else null,
        onAppendAll = if (hasDrillTracks) viewModel::appendDrillTracks else null,
        onReplaceAll = if (hasDrillTracks) viewModel::replaceWithDrillTracks else null,
        onEnter = { ref ->
            if (ref.uri.isNotEmpty()) {
                val fallback = when (ref.type) {
                    "artist" -> "Artist"
                    "album" -> "Album"
                    else -> "…"
                }
                viewModel.drillInto(ref.uri, ref.name ?: fallback)
            }
        },
        onTapTrack = { viewModel.addUriToQueue(it.uri, it.name) },
        onPlayNow = { viewModel.playNow(it.uri, it.name) },
        onPlayNext = { viewModel.playNext(it.uri, it.name) },
        onAddToPlaylist = { addToPlaylistFor = it.uri to it.name },
        onShowInfo = { ref -> details[ref.uri]?.let { infoTrack = it } },
        requestVisible = viewModel::requestForVisible,
    )

    BrowseScreen(
        config = config,
        levelKey = if (inDrill) 1 else 0,
        contentKey = uiState.drillInto,
        message = uiState.message,
        onConsumeMessage = viewModel::consumeMessage,
        trackVertical = density.trackVertical,
        navVertical = density.navVertical,
        modifier = modifier,
    )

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

    TrackInfoDialog(
        track = infoTrack,
        onDismiss = { infoTrack = null },
    )
}
