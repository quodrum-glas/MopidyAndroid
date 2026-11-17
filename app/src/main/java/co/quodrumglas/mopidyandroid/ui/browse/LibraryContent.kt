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
 * The Library browse view: a directory tree (core.library.browse). It renders
 * through the shared [BrowseScreen]; Library's specifics are N-level navigation
 * (depth drives the scroll memory), an always-present folder header and
 * pull-to-refresh. Entries are navigable (directory / album / artist) or tracks.
 */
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

    var addToPlaylistFor by remember { mutableStateOf<Ref?>(null) }
    var infoTrack by remember { mutableStateOf<Track?>(null) }
    LaunchedEffect(Unit) { viewModel.loadPlaylists() }

    // Re-tapping the active Library tab (resetSignal bumps) jumps to the root.
    LaunchedEffect(resetSignal) {
        if (resetSignal > 0) viewModel.goToRoot()
    }

    // System back steps up one folder before letting back bubble up.
    BackHandler(enabled = uiState.canGoUp) { viewModel.goUp() }

    val hasTracks = uiState.items.any { it.type == "track" }
    val config = BrowseConfig(
        sections = listOf(BrowseSection(refs = uiState.items)),
        isLoading = uiState.isLoading,
        error = uiState.errorText,
        emptyText = "Nothing here",
        trackDetails = trackDetails,
        coverArt = coverArt,
        title = uiState.title,
        canGoUp = uiState.canGoUp,
        onUp = viewModel::goUp,
        alwaysShowHeader = true,
        onRefresh = viewModel::refresh,
        onAppendAll = if (hasTracks) viewModel::appendAllTracks else null,
        onReplaceAll = if (hasTracks) viewModel::replaceWithAllTracks else null,
        onEnter = viewModel::enter,
        onTapTrack = viewModel::addItemToQueue,
        onPlayNow = viewModel::playNow,
        onPlayNext = viewModel::playNext,
        onAddToPlaylist = { addToPlaylistFor = it },
        onShowInfo = { ref -> trackDetails[ref.uri]?.let { infoTrack = it } },
        requestVisible = viewModel::requestForVisible,
    )

    BrowseScreen(
        config = config,
        levelKey = uiState.depth,
        message = uiState.message,
        onConsumeMessage = viewModel::consumeMessage,
        trackVertical = density.trackVertical,
        navVertical = density.navVertical,
        modifier = modifier,
    )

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

    TrackInfoDialog(
        track = infoTrack,
        onDismiss = { infoTrack = null },
    )
}
