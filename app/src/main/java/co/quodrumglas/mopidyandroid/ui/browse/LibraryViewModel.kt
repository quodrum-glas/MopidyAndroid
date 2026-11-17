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
 * Drives the Library browse view: a directory tree via core.library.browse.
 *
 * Screen-specific state only (the navigation [stack], current folder items,
 * the playlist picker list). Cover art, full-track details and the actual
 * play/queue/playlist actions are delegated to the app-wide shared services
 * ([CoverArtCache], [TrackDetailsCache], [PlaybackActions]) so that logic isn't
 * duplicated per screen and the image/detail caches are warm across screens.
 */
class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MopidyApp
    private val repository: MopidyRepository = app.repository
    private val coverArtCache: CoverArtCache = app.coverArtCache
    private val trackDetailsCache: TrackDetailsCache = app.trackDetailsCache
    private val actions: PlaybackActions = app.playbackActions

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    /** Shared app-wide caches (read straight through). */
    val coverArt: StateFlow<Map<String, String?>> = coverArtCache.images
    val trackDetails get() = trackDetailsCache.details

    /** Stored playlists for the add-to-playlist picker; loaded on demand. */
    private val _playlists = MutableStateFlow<List<Ref>>(emptyList())
    val playlists: StateFlow<List<Ref>> = _playlists.asStateFlow()

    /** Navigation stack; last element is the current folder. */
    private val stack = ArrayDeque<Crumb>()

    init {
        browse(uri = null, name = "Library", push = false)
    }

    /** Enter a directory-like entry (directory / album / artist). */
    fun enter(ref: Ref) = browse(uri = ref.uri, name = ref.name ?: "…", push = true)

    /** Go up one level. No-op at the root. */
    fun goUp() {
        if (stack.size <= 1) return
        stack.removeLast()
        loadInto(stack.last().uri)
    }

    /**
     * Jump straight back to the top-level library folder (re-tapping the active
     * Library tab). No-op if already at the root.
     */
    fun goToRoot() {
        if (stack.size <= 1) return
        val root = stack.first()
        stack.clear()
        stack.addLast(root)
        loadInto(root.uri)
    }

    /** Reload the current folder (pull-to-refresh). */
    fun refresh() = loadInto(stack.lastOrNull()?.uri)

    private fun browse(uri: String?, name: String, push: Boolean) {
        if (!push) stack.clear()
        stack.addLast(Crumb(uri, name))
        loadInto(uri)
    }

    private fun loadInto(uri: String?) {
        _uiState.value = _uiState.value.copy(
            title = stack.lastOrNull()?.name ?: "Library",
            canGoUp = stack.size > 1,
            depth = stack.size,
            items = emptyList(),
            isLoading = true,
            errorText = null,
        )
        viewModelScope.launch {
            runCatching { repository.browseLibrary(uri) }
                .onSuccess { refs ->
                    _uiState.value = _uiState.value.copy(isLoading = false, items = refs)
                }
                .onFailure { t ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        errorText = t.message ?: "Failed to browse",
                    )
                }
        }
    }

    /** Batched lazy resolve (details + art) for the visible track [uris]. */
    fun requestForVisible(uris: List<String>) {
        trackDetailsCache.requestFor(uris)
        coverArtCache.requestFor(uris)
    }

    // --- Track actions (delegate to shared PlaybackActions) ---------------

    fun addItemToQueue(item: Ref) = runAction("Failed to add track") {
        actions.addToQueue(item.uri, item.name)
    }

    fun playNow(item: Ref) = runAction("Failed to play track") {
        actions.playNow(item.uri, item.name)
    }

    fun playNext(item: Ref) = runAction("Failed to queue track") {
        actions.playNext(item.uri, item.name)
    }

    private fun currentTrackUris(): List<String> =
        _uiState.value.items.filter { it.type == "track" }.map { it.uri }

    fun appendAllTracks() {
        val uris = currentTrackUris()
        if (uris.isEmpty()) return
        runAction("Failed to add tracks") { actions.addAllToQueue(uris) }
    }

    fun replaceWithAllTracks() {
        val uris = currentTrackUris()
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

    /** Load the playlist list for the add-to-playlist picker. */
    fun loadPlaylists() {
        viewModelScope.launch {
            runCatching { repository.getPlaylists() }.onSuccess { _playlists.value = it }
        }
    }

    fun consumeMessage() {
        _uiState.value = _uiState.value.copy(message = null)
    }

    /** Run a shared action, folding its result/error into the one-shot message. */
    private fun runAction(fallback: String, block: suspend () -> String) {
        viewModelScope.launch {
            val msg = runCatching { block() }.fold(
                onSuccess = { it },
                onFailure = { if (repository.isHandledByReconnect()) null else (it.message ?: fallback) },
            )
            if (msg != null) _uiState.value = _uiState.value.copy(message = msg)
        }
    }

    /** One level in the library navigation stack. */
    private data class Crumb(val uri: String?, val name: String)
}

/** Immutable snapshot of the Library browse view. */
data class LibraryUiState(
    val items: List<Ref> = emptyList(),
    val title: String = "Library",
    val canGoUp: Boolean = false,
    // Depth in the navigation stack (1 = root). Bumps on every enter/goUp so
    // the view can reset its scroll position to the top of a newly shown folder.
    val depth: Int = 1,
    val isLoading: Boolean = false,
    val errorText: String? = null,
    val message: String? = null,
)
