package co.quodrumglas.mopidyandroid.ui.browse

import android.app.Application
import androidx.lifecycle.viewModelScope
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
 * play/queue/playlist actions come from the shared [BrowseViewModel] base, so
 * that logic isn't duplicated per screen and the caches stay warm across them.
 */
class LibraryViewModel(application: Application) : BrowseViewModel(application) {

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    override fun emitMessage(message: String) {
        _uiState.value = _uiState.value.copy(message = message)
    }

    /** Stored playlists for the add-to-playlist picker; loaded on demand. */
    private val _playlists = MutableStateFlow<List<Ref>>(emptyList())
    val playlists: StateFlow<List<Ref>> = _playlists.asStateFlow()

    /** Navigation stack; last element is the current folder. */
    private val stack = ArrayDeque<Crumb>()

    /**
     * Folders the user has left, by uri, so re-entering one is instant and
     * doesn't reload. First in, first out: once more than [MAX_LEFT_FOLDERS]
     * are held, the one left longest ago is dropped. A folder is removed from
     * here when re-entered (it is on the stack again), so this only ever holds
     * folders that are not on the current path.
     */
    private val leftFolders = LinkedHashMap<String, List<Ref>>()

    private fun remember(crumb: Crumb) {
        val items = crumb.items ?: return
        val key = crumb.uri.orEmpty()
        leftFolders.remove(key) // re-insert at the newest position
        leftFolders[key] = items
        while (leftFolders.size > MAX_LEFT_FOLDERS) {
            leftFolders.remove(leftFolders.keys.first())
        }
    }

    init {
        browse(uri = null, name = "Library", push = false)
    }

    /** A different server has nothing in common with these folders: start at its root. */
    override fun onServerChanged() {
        _playlists.value = emptyList()
        browse(uri = null, name = "Library", push = false)
    }

    /** Enter a directory-like entry (directory / album / artist). */
    fun enter(ref: Ref) = browse(uri = ref.uri, name = ref.name ?: "…", push = true)

    /** Go up one level. No-op at the root. */
    fun goUp() {
        if (stack.size <= 1) return
        remember(stack.removeLast())
        show(stack.last())
    }

    /**
     * Jump straight back to the top-level library folder (re-tapping the active
     * Library tab). No-op if already at the root.
     */
    fun goToRoot() {
        if (stack.size <= 1) return
        val root = stack.first()
        // Remember the folders we are leaving, deepest last so the ones nearest
        // the root are the oldest.
        stack.drop(1).forEach(::remember)
        stack.clear()
        stack.addLast(root)
        show(root)
    }

    /** Reload the current folder from the server (pull-to-refresh). */
    fun refresh() {
        val crumb = stack.lastOrNull() ?: return
        // Keep the current items on screen while the reload runs.
        _uiState.value = _uiState.value.copy(isLoading = true, errorText = null)
        load(crumb, serverRefresh = true)
    }

    private fun browse(uri: String?, name: String, push: Boolean) {
        if (!push) {
            stack.clear()
            leftFolders.clear()
        }
        // Re-entering a folder we left reuses its items instead of reloading.
        val crumb = Crumb(uri, name, leftFolders.remove(uri.orEmpty()))
        stack.addLast(crumb)
        show(crumb)
    }

    /**
     * Show [crumb]'s folder: straight from the items it already holds (so going
     * back never reloads), otherwise load it from the server.
     */
    private fun show(crumb: Crumb) {
        val base = _uiState.value.copy(
            title = crumb.name,
            canGoUp = stack.size > 1,
            depth = stack.size,
            errorText = null,
        )
        val items = crumb.items
        if (items != null) {
            _uiState.value = base.copy(items = items, isLoading = false)
        } else {
            _uiState.value = base.copy(items = emptyList(), isLoading = true)
            load(crumb)
        }
    }

    /**
     * Load [crumb]'s folder from the server. With [serverRefresh] (pull-to-
     * refresh) the server is first asked to refresh its library for this folder,
     * so backends that cache or index data return fresh results.
     */
    private fun load(crumb: Crumb, serverRefresh: Boolean = false) {
        viewModelScope.launch {
            if (serverRefresh) repository.refreshLibrary(crumb.uri)
            runCatching { repository.browseLibrary(crumb.uri) }
                .onSuccess { refs ->
                    crumb.items = refs
                    // Ignore a result for a folder the user has already left.
                    if (stack.lastOrNull() === crumb) {
                        _uiState.value = _uiState.value.copy(isLoading = false, items = refs)
                    }
                }
                .onFailure { t ->
                    if (stack.lastOrNull() === crumb) {
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            errorText = t.message ?: "Failed to browse",
                        )
                    }
                }
        }
    }

    // --- Track actions (thin Ref wrappers over the shared primitives) -----

    fun addItemToQueue(item: Ref) = queueUri(item.uri, item.name)

    fun playNow(item: Ref) = playUriNow(item.uri, item.name)

    fun playNext(item: Ref) = playUriNext(item.uri, item.name)

    private fun currentTrackUris(): List<String> =
        _uiState.value.items.filter { it.type == "track" }.map { it.uri }

    fun appendAllTracks() = queueUris(currentTrackUris())

    fun replaceWithAllTracks() = replaceWithUris(currentTrackUris())

    /** Create a new playlist with one track, then reload the picker list. */
    fun createPlaylistAndAdd(name: String, trackUri: String, trackName: String?) =
        createPlaylistAndAdd(name, trackUri, trackName) { loadPlaylists() }

    /** Load the playlist list for the add-to-playlist picker. */
    fun loadPlaylists() {
        viewModelScope.launch {
            runCatching { repository.getPlaylists() }.onSuccess { _playlists.value = it }
        }
    }

    fun consumeMessage() {
        _uiState.value = _uiState.value.copy(message = null)
    }

    /** One level in the navigation stack, holding the items it has loaded. */
    private class Crumb(val uri: String?, val name: String, var items: List<Ref>? = null)

    private companion object {
        /** How many left-behind folders to keep before dropping the oldest. */
        const val MAX_LEFT_FOLDERS = 10
    }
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
