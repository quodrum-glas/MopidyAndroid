package co.quodrumglas.mopidyandroid.ui.browse

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.data.CoverArtCache
import co.quodrumglas.mopidyandroid.data.MopidyRepository
import co.quodrumglas.mopidyandroid.data.PlaybackActions
import co.quodrumglas.mopidyandroid.data.TrackDetailsCache
import co.quodrumglas.mopidyandroid.data.model.Ref
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Drives the Playlists view. Screen-specific state only (the playlist list, the
 * opened playlist and its item Refs). Cover art, full-track details and the
 * play/queue/playlist actions are delegated to the app-wide shared services.
 *
 * Playlist items arrive as lightweight Refs (names render instantly); details
 * and art fill in per visible row via the shared caches.
 */
class PlaylistsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MopidyApp
    private val repository: MopidyRepository = app.repository
    private val coverArtCache: CoverArtCache = app.coverArtCache
    private val trackDetailsCache: TrackDetailsCache = app.trackDetailsCache
    private val actions: PlaybackActions = app.playbackActions

    private val _uiState = MutableStateFlow(PlaylistsUiState())
    val uiState: StateFlow<PlaylistsUiState> = _uiState.asStateFlow()

    val coverArt: StateFlow<Map<String, String?>> = coverArtCache.images
    val trackDetails get() = trackDetailsCache.details

    init {
        loadPlaylists()
    }

    /** Pull-to-refresh: reload the opened playlist if one is open, else the list. */
    fun refresh() {
        val opened = _uiState.value.opened
        if (opened != null) openPlaylist(opened) else loadPlaylists()
    }

    /** (Re)load the list of playlists. */
    fun loadPlaylists() {
        _uiState.value = _uiState.value.copy(isLoading = true, errorText = null)
        viewModelScope.launch {
            runCatching { repository.getPlaylists() }
                .onSuccess { lists ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        playlists = lists,
                        errorText = null,
                    )
                }
                .onFailure { t ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        errorText = t.message ?: "Failed to load playlists",
                    )
                }
        }
    }

    /** Open a playlist and show its items (lightweight Refs) immediately. */
    fun openPlaylist(playlist: Ref) {
        _uiState.value = _uiState.value.copy(
            opened = playlist,
            openedItems = emptyList(),
            isLoading = true,
        )
        viewModelScope.launch {
            runCatching { repository.getPlaylistItems(playlist.uri) }
                .onSuccess { refs ->
                    if (_uiState.value.opened?.uri == playlist.uri) {
                        _uiState.value = _uiState.value.copy(isLoading = false, openedItems = refs)
                    }
                }
                .onFailure { t ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        errorText = t.message ?: "Failed to load playlist items",
                    )
                }
        }
    }

    /** Batched lazy resolve (details + art) for the visible track [uris]. */
    fun requestForVisible(uris: List<String>) {
        trackDetailsCache.requestFor(uris)
        coverArtCache.requestFor(uris)
    }

    /** Return from an opened playlist's tracks to the playlist list. */
    fun closePlaylist() {
        _uiState.value = _uiState.value.copy(opened = null, openedItems = emptyList())
    }

    // --- Whole-playlist actions (swipe on a playlist-list row) ------------

    fun addToQueue(playlist: Ref) = withPlaylistUris(playlist, "Failed to add") { uris ->
        actions.addAllToQueue(uris)
    }

    fun replaceQueue(playlist: Ref) = withPlaylistUris(playlist, "Failed to replace") { uris ->
        actions.replaceQueue(uris)
    }

    /** Delete a whole playlist, surface a status message, then reload the list. */
    fun deletePlaylist(playlist: Ref) {
        viewModelScope.launch {
            val msg = runCatching {
                actions.deletePlaylist(playlist.uri, playlist.name)
            }.fold(
                onSuccess = { it },
                onFailure = {
                    if (repository.isHandledByReconnect()) null else (it.message ?: "Failed to delete playlist")
                },
            )
            if (msg != null) _uiState.value = _uiState.value.copy(message = msg)
            loadPlaylists()
        }
    }

    // --- Single-track actions (opened-playlist rows) ----------------------

    fun addItemToQueue(item: Ref) = runAction("Failed to add track") {
        actions.addToQueue(item.uri, item.name)
    }

    fun playNow(item: Ref) = runAction("Failed to play track") {
        actions.playNow(item.uri, item.name)
    }

    fun playNext(item: Ref) = runAction("Failed to queue track") {
        actions.playNext(item.uri, item.name)
    }

    fun addAllToQueue() {
        val uris = _uiState.value.openedItems.map { it.uri }
        if (uris.isEmpty()) return
        runAction("Failed to add tracks") { actions.addAllToQueue(uris) }
    }

    fun replaceQueueWithAll() {
        val uris = _uiState.value.openedItems.map { it.uri }
        if (uris.isEmpty()) return
        runAction("Failed to replace queue") { actions.replaceQueue(uris) }
    }

    fun addToExistingPlaylist(
        playlistUri: String,
        playlistName: String?,
        trackUri: String,
        trackName: String?,
    ) = runAction("Failed to add to playlist") {
        actions.addToPlaylist(playlistUri, playlistName, trackUri, trackName)
    }

    fun createPlaylistAndAdd(name: String, trackUri: String, trackName: String?) {
        runAction("Failed to create playlist") {
            actions.createPlaylistAndAdd(name, trackUri, trackName)
        }
        loadPlaylists()
    }

    /** Remove a track from the currently opened playlist, then reload it. */
    fun removeFromOpenedPlaylist(trackUri: String) {
        val opened = _uiState.value.opened ?: return
        viewModelScope.launch {
            val msg = runCatching {
                actions.removeFromPlaylist(opened.uri, opened.name, trackUri)
            }.fold(
                onSuccess = { it },
                onFailure = {
                    if (repository.isHandledByReconnect()) null else (it.message ?: "Failed to remove from playlist")
                },
            )
            if (msg != null) _uiState.value = _uiState.value.copy(message = msg)
            openPlaylist(opened)
        }
    }

    fun consumeMessage() {
        _uiState.value = _uiState.value.copy(message = null)
    }

    /** Resolve a playlist's uris (fresh get_items) then run [action]. */
    private fun withPlaylistUris(
        playlist: Ref,
        fallback: String,
        action: suspend (List<String>) -> String,
    ) {
        viewModelScope.launch {
            val msg = runCatching {
                val uris = repository.getPlaylistItems(playlist.uri).map { it.uri }
                if (uris.isEmpty()) "Playlist is empty" else action(uris)
            }.fold(
                onSuccess = { it },
                onFailure = { if (repository.isHandledByReconnect()) null else (it.message ?: fallback) },
            )
            if (msg != null) _uiState.value = _uiState.value.copy(message = msg)
        }
    }

    private fun runAction(fallback: String, block: suspend () -> String) {
        viewModelScope.launch {
            val msg = runCatching { block() }.fold(
                onSuccess = { it },
                onFailure = { if (repository.isHandledByReconnect()) null else (it.message ?: fallback) },
            )
            if (msg != null) _uiState.value = _uiState.value.copy(message = msg)
        }
    }
}

/** Immutable snapshot of the Playlists view. */
data class PlaylistsUiState(
    val playlists: List<Ref> = emptyList(),
    val opened: Ref? = null,
    /** Items (lightweight Refs) of the opened playlist; names show at once. */
    val openedItems: List<Ref> = emptyList(),
    val isLoading: Boolean = false,
    val errorText: String? = null,
    val message: String? = null,
)
