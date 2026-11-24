package co.quodrumglas.mopidyandroid.ui.browse

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
 * The Playlists view, rendered through the shared [BrowseScreen]. Two levels:
 *   - Playlist list: tap opens a playlist; swipe right deletes it, swipe left
 *     adds it to the queue or replaces the queue with it.
 *   - Opened playlist: its tracks, with the usual track swipes plus remove.
 * Playlists are mutable, so this is the only tab that supplies the delete and
 * remove actions; both ask for confirmation first.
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
    val availableSchemes by viewModel.availableSchemes.collectAsStateWithLifecycle()
    val selectedSchemes by viewModel.selectedSchemes.collectAsStateWithLifecycle()
    var schemeMenuOpen by remember { mutableStateOf(false) }
    // null means every backend; the menu shows that as all boxes ticked.
    val checkedSchemes = selectedSchemes ?: availableSchemes.toSet()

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
    var infoTrack by remember { mutableStateOf<Track?>(null) }

    // System back, when a playlist is open, returns to the playlist list.
    BackHandler(enabled = uiState.opened != null) { viewModel.closePlaylist() }

    val opened = uiState.opened
    // Everything inside a playlist is a track, whatever type the server tags it with.
    val items = if (opened != null) {
        uiState.openedItems.map { it.copy(type = "track") }
    } else {
        // Saved schemes may belong to another server; keep only ones this server
        // has, and show everything if none are left.
        val chosen = selectedSchemes.orEmpty().intersect(availableSchemes.toSet())
        if (chosen.isEmpty()) {
            uiState.playlists
        } else {
            uiState.playlists.filter { it.uri.substringBefore(':') in chosen }
        }
    }
    val hasItems = opened != null && uiState.openedItems.isNotEmpty()
    val config = BrowseConfig(
        sections = listOf(
            BrowseSection(refs = items, iconFor = { Icons.AutoMirrored.Filled.QueueMusic }),
        ),
        isLoading = uiState.isLoading,
        error = uiState.errorText,
        emptyText = if (opened != null) "This playlist is empty." else "No playlists.",
        trackDetails = trackDetails,
        coverArt = coverArt,
        title = opened?.let { it.name ?: "Playlist" } ?: "Playlists",
        canGoUp = opened != null,
        onUp = viewModel::closePlaylist,
        alwaysShowHeader = true,
        headerActions = {
            // Source filter, only on the playlist list and only when the server
            // reports which backends provide playlists.
            if (opened == null && availableSchemes.isNotEmpty()) {
                Box {
                    IconButton(onClick = {
                        viewModel.loadSchemes()
                        schemeMenuOpen = true
                    }) {
                        Icon(
                            imageVector = Icons.Filled.FilterList,
                            contentDescription = "Playlist sources",
                            tint = if (selectedSchemes != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = schemeMenuOpen,
                        onDismissRequest = { schemeMenuOpen = false },
                    ) {
                        availableSchemes.forEach { scheme ->
                            val checked = scheme in checkedSchemes
                            DropdownMenuItem(
                                leadingIcon = {
                                    Checkbox(checked = checked, onCheckedChange = null)
                                },
                                text = { Text(scheme) },
                                onClick = {
                                    val next =
                                        if (checked) checkedSchemes - scheme else checkedSchemes + scheme
                                    // Unticking everything would show nothing; keep at least one.
                                    if (next.isNotEmpty()) {
                                        viewModel.setSelectedSchemes(next, availableSchemes.toSet())
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
        onRefresh = viewModel::refresh,
        onAppendAll = if (hasItems) viewModel::addAllToQueue else null,
        onReplaceAll = if (hasItems) viewModel::replaceQueueWithAll else null,
        onEnter = viewModel::openPlaylist,
        onTapTrack = viewModel::addItemToQueue,
        onPlayNow = viewModel::playNow,
        onPlayNext = viewModel::playNext,
        onAddToPlaylist = { addToPlaylistFor = it },
        onShowInfo = { ref -> trackDetails[ref.uri]?.let { infoTrack = it } },
        onAddNavToQueue = viewModel::addToQueue,
        onReplaceQueueWithNav = viewModel::replaceQueue,
        onDeleteNav = { pendingDelete = it },
        onRemoveTrack = { pendingRemove = it },
        requestVisible = viewModel::requestForVisible,
    )

    BrowseScreen(
        config = config,
        levelKey = if (opened != null) 1 else 0,
        message = uiState.message,
        onConsumeMessage = viewModel::consumeMessage,
        trackVertical = density.trackVertical,
        navVertical = density.navVertical,
        modifier = modifier,
    )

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

    TrackInfoDialog(
        track = infoTrack,
        onDismiss = { infoTrack = null },
    )
}
