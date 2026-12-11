package co.quodrumglas.mopidyandroid.ui.queue

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.data.CoverArtCache
import co.quodrumglas.mopidyandroid.data.MopidyRepository
import co.quodrumglas.mopidyandroid.data.PlaybackActions
import co.quodrumglas.mopidyandroid.data.model.PlaybackEvent
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.TlTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Drives the play-queue screen.
 *
 * A read handler over the live queue feed (reloads on tracklist_changed, moves
 * the highlight on track_playback_*), plus queue-specific writes (play a tapped
 * entry, optimistic remove, clear, save-as-playlist). Cover art and the
 * add-to-playlist flow are delegated to the app-wide shared services.
 */
class QueueViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MopidyApp
    private val repository: MopidyRepository = app.repository
    private val coverArtCache: CoverArtCache = app.coverArtCache
    private val actions: PlaybackActions = app.playbackActions

    private val _uiState = MutableStateFlow(QueueUiState())
    val uiState: StateFlow<QueueUiState> = _uiState.asStateFlow()

    /** Shared app-wide cover-art cache. */
    val coverArt: StateFlow<Map<String, String?>> = coverArtCache.images

    /** Stored playlists for the add-to-playlist picker; loaded on demand. */
    private val _playlists = MutableStateFlow<List<Ref>>(emptyList())
    val playlists: StateFlow<List<Ref>> = _playlists.asStateFlow()

    init {
        observePlaybackEvents()
        observeReconnect()
        refresh()
    }

    /** Reload the queue whenever the socket (re)connects after a drop. */
    private fun observeReconnect() {
        viewModelScope.launch {
            var wasConnected = false
            repository.connectionState.collect { state ->
                val connected = state is co.quodrumglas.mopidyandroid.data.ConnectionState.Connected
                if (connected && !wasConnected) refresh()
                wasConnected = connected
            }
        }
    }

    /** React to server pushes: reload on queue changes, re-highlight on track changes. */
    private fun observePlaybackEvents() {
        viewModelScope.launch {
            repository.playbackEvents.collect { event ->
                when (event) {
                    PlaybackEvent.TracklistChanged ->
                        if (dragging) reloadAfterDrag = true else loadQueue()
                    is PlaybackEvent.TrackStarted ->
                        _uiState.value = _uiState.value.copy(currentTlid = event.tlTrack?.tlid)
                    is PlaybackEvent.TrackEnded ->
                        _uiState.value = _uiState.value.copy(currentTlid = null)
                    else -> Unit
                }
            }
        }
    }

    /** Load the full queue and the current highlight in one pass. */
    fun refresh() {
        _uiState.value = _uiState.value.copy(isLoading = true, errorText = null)
        loadQueue()
        viewModelScope.launch {
            runCatching { repository.getCurrentTlid() }
                .onSuccess { tlid -> _uiState.value = _uiState.value.copy(currentTlid = tlid) }
        }
    }

    /** (Re)load just the queue list, preserving the current highlight. */
    private fun loadQueue() {
        viewModelScope.launch {
            runCatching { repository.getTlTracks() }
                .onSuccess { tracks ->
                    // Don't swap the list out from under a drag in progress.
                    if (dragging) {
                        reloadAfterDrag = true
                        return@onSuccess
                    }
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        tracks = tracks,
                        errorText = null,
                    )
                }
                .onFailure { t ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        errorText = t.message ?: "Failed to load the queue",
                    )
                }
        }
    }

    /** Play the queue entry with the given [tlid] immediately. */
    fun playTrack(tlid: Int) {
        viewModelScope.launch { runCatching { repository.playTlid(tlid) } }
    }

    /** Optimistically remove the queue entry [tlid]; reconcile from the event. */
    fun removeTrack(tlid: Int) {
        _uiState.value = _uiState.value.copy(
            tracks = _uiState.value.tracks.filterNot { it.tlid == tlid },
        )
        viewModelScope.launch {
            runCatching { repository.removeTrack(tlid) }.onFailure { loadQueue() }
        }
    }

    // Drag-to-reorder. While a drag is in progress the list is reordered only
    // locally and server reloads are held back (they'd snap rows back mid-drag);
    // the drop sends a single core.tracklist.move.
    private var dragging = false
    private var reloadAfterDrag = false

    /** A drag has picked up a row. */
    fun startDrag() {
        dragging = true
    }

    /** Move the row [fromTlid] into the slot of [toTlid], locally only. */
    fun moveTrackLocally(fromTlid: Int, toTlid: Int) {
        val list = _uiState.value.tracks
        val from = list.indexOfFirst { it.tlid == fromTlid }
        val to = list.indexOfFirst { it.tlid == toTlid }
        if (from < 0 || to < 0 || from == to) return
        val reordered = list.toMutableList().apply { add(to, removeAt(from)) }
        _uiState.value = _uiState.value.copy(tracks = reordered)
    }

    /**
     * The drag of [tlid], picked up at [fromIndex], was dropped: send the one
     * server move. `tracklist_changed` then reloads to reconcile, and a failure
     * reloads to undo the local reorder.
     */
    fun commitDrag(tlid: Int, fromIndex: Int) {
        dragging = false
        val pendingReload = reloadAfterDrag
        reloadAfterDrag = false
        val toIndex = _uiState.value.tracks.indexOfFirst { it.tlid == tlid }
        if (toIndex < 0 || toIndex == fromIndex) {
            if (pendingReload) loadQueue()
            return
        }
        viewModelScope.launch {
            runCatching { repository.moveTrack(fromIndex, toIndex) }.onFailure { loadQueue() }
        }
    }

    /** Batched cover art for the visible rows (delegates to the shared cache). */
    fun requestCoverArtFor(uris: List<String>) = coverArtCache.requestFor(uris)

    /** Clear the whole queue. */
    fun clearQueue() {
        viewModelScope.launch {
            runCatching { repository.clearTracklist() }
                .onFailure { t ->
                    _uiState.value = _uiState.value.copy(
                        message = t.message ?: "Failed to clear the queue",
                    )
                }
        }
    }

    /** Save the current queue as a new stored playlist named [name]. */
    fun saveQueueAsPlaylist(name: String) {
        val tracks = _uiState.value.tracks
        if (name.isBlank() || tracks.isEmpty()) return
        viewModelScope.launch {
            val msg = runCatching {
                val uri = repository.createPlaylist(name)
                    ?: error("Server wouldn't create the playlist")
                repository.savePlaylist(uri, name, tracks)
                "Saved \"$name\""
            }.getOrElse { t -> t.message ?: "Failed to save the playlist" }
            _uiState.value = _uiState.value.copy(message = msg)
        }
    }

    // --- Add-to-playlist (delegates to shared PlaybackActions) ------------

    fun loadPlaylists() {
        viewModelScope.launch {
            runCatching { repository.getPlaylists() }.onSuccess { _playlists.value = it }
        }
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

    fun consumeMessage() {
        _uiState.value = _uiState.value.copy(message = null)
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

/** Immutable snapshot of the play-queue screen. */
data class QueueUiState(
    val tracks: List<TlTrack> = emptyList(),
    val currentTlid: Int? = null,
    val isLoading: Boolean = false,
    val errorText: String? = null,
    val message: String? = null,
)
