package co.quodrumglas.mopidyandroid.ui.browse

import android.app.Application
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.data.model.Album
import co.quodrumglas.mopidyandroid.data.model.Artist
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Drives the Search view. Screen-specific state only (query results + the
 * album/artist drill-down). Cover art, full-track details and the
 * play/queue/playlist actions are delegated to the app-wide shared services.
 */
class SearchViewModel(application: Application) : BrowseViewModel(application) {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    override fun emitMessage(message: String) {
        _uiState.value = _uiState.value.copy(message = message)
    }

    /** Results from another server mean nothing here: back to an empty search. */
    override fun onServerChanged() {
        _uiState.value = SearchUiState()
        _playlists.value = emptyList()
    }

    /** Stored playlists for the add-to-playlist picker; loaded on demand. */
    private val _playlists = MutableStateFlow<List<Ref>>(emptyList())
    val playlists: StateFlow<List<Ref>> = _playlists.asStateFlow()

    /** Run a search for [query] under the Mopidy [field] (any/artist/album/track_name). */
    fun search(field: String, query: String) {
        if (query.isBlank()) return
        _uiState.value = _uiState.value.copy(
            isLoading = true,
            errorText = null,
            drillInto = null,
            drillItems = emptyList(),
        )
        viewModelScope.launch {
            runCatching { repository.searchLibrary(field, query.trim()) }
                .onSuccess { res ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        hasSearched = true,
                        artists = res.artists,
                        albums = res.albums,
                        tracks = res.tracks,
                    )
                }
                .onFailure { t ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        hasSearched = true,
                        errorText = t.message ?: "Search failed",
                    )
                }
        }
    }

    /** Drill into an album/artist result: browse its uri, shown over the results. */
    fun drillInto(uri: String, name: String) {
        _uiState.value = _uiState.value.copy(
            drillInto = name,
            drillItems = emptyList(),
            isLoading = true,
        )
        viewModelScope.launch {
            runCatching { repository.browseLibrary(uri) }
                .onSuccess { refs ->
                    _uiState.value = _uiState.value.copy(isLoading = false, drillItems = refs)
                }
                .onFailure { t ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        errorText = t.message ?: "Failed to open",
                    )
                }
        }
    }

    /** Return from a drill-down back to the search results. */
    fun closeDrill() {
        _uiState.value = _uiState.value.copy(drillInto = null, drillItems = emptyList())
    }

    // --- Track actions (thin wrappers over the shared primitives) ---------

    fun addUriToQueue(uri: String, name: String?) = queueUri(uri, name)

    fun playNow(uri: String, name: String?) = playUriNow(uri, name)

    fun playNext(uri: String, name: String?) = playUriNext(uri, name)

    private fun drillTrackUris(): List<String> =
        _uiState.value.drillItems.filter { it.type == "track" }.map { it.uri }

    fun appendDrillTracks() = queueUris(drillTrackUris())

    fun replaceWithDrillTracks() = replaceWithUris(drillTrackUris())

    fun loadPlaylists() {
        viewModelScope.launch {
            runCatching { repository.getPlaylists() }.onSuccess { _playlists.value = it }
        }
    }

    /** Create a new playlist with one track, then reload the picker list. */
    fun createPlaylistAndAdd(name: String, trackUri: String, trackName: String?) =
        createPlaylistAndAdd(name, trackUri, trackName) { loadPlaylists() }

    fun consumeMessage() {
        _uiState.value = _uiState.value.copy(message = null)
    }
}

/** Immutable snapshot of the Search view. */
data class SearchUiState(
    val hasSearched: Boolean = false,
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val tracks: List<Track> = emptyList(),
    /** When non-null, we're drilled into an album/artist with this name. */
    val drillInto: String? = null,
    /** The browsed items of the drilled-into album/artist. */
    val drillItems: List<Ref> = emptyList(),
    val isLoading: Boolean = false,
    val errorText: String? = null,
    val message: String? = null,
)
