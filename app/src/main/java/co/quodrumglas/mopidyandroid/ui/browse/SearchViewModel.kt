package co.quodrumglas.mopidyandroid.ui.browse

import android.app.Application
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.data.model.Album
import co.quodrumglas.mopidyandroid.data.model.Artist
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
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
        lastQuery = null
        drillUri = null
        _playlists.value = emptyList()
        _availableSchemes.value = emptyList()
        loadSchemes()
    }

    private val settings = app.settingsRepository

    /** URI schemes of the backends on the connected server; empty until loaded. */
    private val _availableSchemes = MutableStateFlow<List<String>>(emptyList())
    val availableSchemes: StateFlow<List<String>> = _availableSchemes.asStateFlow()

    /** The schemes searches are limited to; null means every backend. */
    val selectedSchemes: StateFlow<Set<String>?> = settings.searchSchemes.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null,
    )

    init {
        loadSchemes()
    }

    /** Ask the server which backends it has. Safe to call again (e.g. after connecting). */
    fun loadSchemes() {
        viewModelScope.launch {
            runCatching { repository.getUriSchemes() }
                .onSuccess { schemes ->
                    _availableSchemes.value = schemes.filterNot { it in NON_SEARCHABLE_SCHEMES }.sorted()
                }
        }
    }

    /** Persist the scheme selection; null (or every scheme ticked) searches all backends. */
    fun setSelectedSchemes(schemes: Set<String>?) {
        val all = _availableSchemes.value.toSet()
        val value = if (schemes == null || (all.isNotEmpty() && schemes.containsAll(all))) null else schemes
        viewModelScope.launch { settings.setSearchSchemes(value) }
    }

    /** Stored playlists for the add-to-playlist picker; loaded on demand. */
    private val _playlists = MutableStateFlow<List<Ref>>(emptyList())
    val playlists: StateFlow<List<Ref>> = _playlists.asStateFlow()

    /** The query and drill-down last run, so pull-to-refresh can repeat them. */
    private var lastQuery: Map<String, List<String>>? = null
    private var drillUri: String? = null

    /**
     * Run a search from the form's rows, given as (Mopidy field, text) pairs.
     * Blank texts are skipped and texts for the same field are combined.
     */
    fun search(rows: List<Pair<String, String>>) {
        val query = rows
            .filter { it.second.isNotBlank() }
            .groupBy({ it.first }, { it.second.trim() })
        if (query.isEmpty()) return
        lastQuery = query
        drillUri = null
        // Toast what is being sent, so it is clear which fields ran.
        _uiState.value = _uiState.value.copy(message = "Searching ${summarize(query)}")
        runSearch(query)
    }

    /** "Artist: AC/DC · Album: Back in Black", used in the search toast. */
    private fun summarize(query: Map<String, List<String>>): String =
        query.entries.joinToString(" · ") { (field, values) ->
            val label = SearchScope.entries.firstOrNull { it.field == field }?.label ?: field
            "$label: ${values.joinToString(", ")}"
        }

    /** Pull-to-refresh: repeat the open drill-down, else the last search. */
    fun refresh() {
        val uri = drillUri
        val name = _uiState.value.drillInto
        val query = lastQuery
        when {
            uri != null && name != null -> drillInto(uri, name)
            query != null -> runSearch(query)
        }
    }

    private fun runSearch(query: Map<String, List<String>>) {
        _uiState.value = _uiState.value.copy(
            isLoading = true,
            errorText = null,
            drillInto = null,
            drillItems = emptyList(),
        )
        viewModelScope.launch {
            runCatching {
                // Saved schemes may belong to another server; keep only ones this
                // server has, and fall back to all backends if none are left.
                val chosen = settings.searchSchemes.first().orEmpty()
                val available = _availableSchemes.value.toSet()
                val effective = if (available.isEmpty()) chosen else chosen.intersect(available)
                repository.searchLibrary(query, effective)
            }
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
        drillUri = uri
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
        drillUri = null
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

    private companion object {
        /**
         * Schemes of the backends bundled with Mopidy itself, none of which
         * implement library search: file (browse/lookup), m3u (playlists) and
         * stream (lookup). Every other scheme is assumed to come from a plugin
         * that does support search.
         */
        val NON_SEARCHABLE_SCHEMES = setOf(
            "file", "m3u", "http", "https", "mms", "rtmp", "rtmps", "rtsp",
        )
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
