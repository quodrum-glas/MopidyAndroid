package co.quodrumglas.mopidyandroid.ui.browse

import android.app.Application
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.data.model.Ref
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Drives the Playlists view. Screen-specific state only (the playlist list, the
 * opened playlist and its item Refs). Cover art, full-track details and the
 * play/queue/playlist actions are delegated to the app-wide shared services.
 *
 * Playlist items arrive as lightweight Refs (names render instantly); details
 * and art fill in per visible row via the shared caches.
 */
class PlaylistsViewModel(application: Application) : BrowseViewModel(application) {

    private val _uiState = MutableStateFlow(PlaylistsUiState())
    val uiState: StateFlow<PlaylistsUiState> = _uiState.asStateFlow()

    override fun emitMessage(message: String) {
        _uiState.value = _uiState.value.copy(message = message)
    }

    /** Another server has its own playlists: drop these and load the new ones. */
    override fun onServerChanged() {
        _uiState.value = PlaylistsUiState()
        _availableSchemes.value = emptyList()
        loadPlaylists()
        loadSchemes()
    }

    private val settings = app.settingsRepository

    /** URI schemes of the server's playlist backends; empty until loaded or unsupported. */
    private val _availableSchemes = MutableStateFlow<List<String>>(emptyList())
    val availableSchemes: StateFlow<List<String>> = _availableSchemes.asStateFlow()

    /** The schemes the list is limited to; null means every backend. */
    val selectedSchemes: StateFlow<Set<String>?> = settings.playlistSchemes.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null,
    )

    /** Ask the server which backends provide playlists. */
    fun loadSchemes() {
        viewModelScope.launch {
            runCatching { repository.getPlaylistUriSchemes() }
                .onSuccess { _availableSchemes.value = it.sorted() }
        }
    }

    /** Persist the scheme selection; null (or every scheme ticked) shows all backends. */
    fun setSelectedSchemes(schemes: Set<String>?, available: Set<String>) {
        val value = if (schemes == null || (available.isNotEmpty() && schemes.containsAll(available))) null else schemes
        viewModelScope.launch { settings.setPlaylistSchemes(value) }
    }

    init {
        loadPlaylists()
        loadSchemes()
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

    fun addItemToQueue(item: Ref) = queueUri(item.uri, item.name)

    fun playNow(item: Ref) = playUriNow(item.uri, item.name)

    fun playNext(item: Ref) = playUriNext(item.uri, item.name)

    fun addAllToQueue() = queueUris(_uiState.value.openedItems.map { it.uri })

    fun replaceQueueWithAll() = replaceWithUris(_uiState.value.openedItems.map { it.uri })

    /** Create a new playlist with one track, then reload the list. */
    fun createPlaylistAndAdd(name: String, trackUri: String, trackName: String?) =
        createPlaylistAndAdd(name, trackUri, trackName) { loadPlaylists() }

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
