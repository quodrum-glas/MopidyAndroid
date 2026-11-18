package co.quodrumglas.mopidyandroid.ui.browse

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.data.CoverArtCache
import co.quodrumglas.mopidyandroid.data.MopidyRepository
import co.quodrumglas.mopidyandroid.data.PlaybackActions
import co.quodrumglas.mopidyandroid.data.TrackDetailsCache
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Shared base for the three Browse-area view models (Library, Search,
 * Playlists). Each screen has its own navigation model and UiState, but the
 * supporting plumbing is identical and lives here:
 *
 *  - the app-wide shared services ([repository], caches, [actions]),
 *  - lazy cover-art / track-detail resolution for the currently visible rows,
 *  - the queue / play / add-to-playlist track actions,
 *  - the reconnect-aware "run an action, fold its result into a one-shot
 *    status message" plumbing ([runAction]).
 *
 * The action primitives here are uri-based and use distinct names (playUriNow,
 * queueUris, ...) so each subclass can keep its own screen-facing method names
 * (playNow(ref), ...) as thin wrappers without clashing. Subclasses own their
 * uiState and implement [emitMessage] so the base can surface a status message
 * without knowing the concrete UiState type.
 */
abstract class BrowseViewModel(application: Application) : AndroidViewModel(application) {

    protected val app = application as MopidyApp
    protected val repository: MopidyRepository = app.repository
    protected val coverArtCache: CoverArtCache = app.coverArtCache
    protected val trackDetailsCache: TrackDetailsCache = app.trackDetailsCache
    protected val actions: PlaybackActions = app.playbackActions

    /** Shared app-wide caches (read straight through). */
    val coverArt: StateFlow<Map<String, String?>> = coverArtCache.images
    val trackDetails get() = trackDetailsCache.details

    init {
        // These view models outlive a server switch, so each one clears what it
        // holds from the previous server. The first value is the current server
        // and needs no reset.
        viewModelScope.launch {
            repository.serverEpoch.drop(1).collect { onServerChanged() }
        }
    }

    /** Drop everything loaded from the previous server and start over. */
    protected abstract fun onServerChanged()

    /** Batched lazy resolve (details + art) for the visible track [uris]. */
    fun requestForVisible(uris: List<String>) {
        trackDetailsCache.requestFor(uris)
        coverArtCache.requestFor(uris)
    }

    // --- Single-track action primitives (uri-based) ----------------------

    protected fun queueUri(uri: String, name: String?) = runAction("Failed to add track") {
        actions.addToQueue(uri, name)
    }

    protected fun playUriNow(uri: String, name: String?) = runAction("Failed to play track") {
        actions.playNow(uri, name)
    }

    protected fun playUriNext(uri: String, name: String?) = runAction("Failed to queue track") {
        actions.playNext(uri, name)
    }

    // --- Whole-list action primitives (uri-based) ------------------------

    protected fun queueUris(uris: List<String>) {
        if (uris.isEmpty()) return
        runAction("Failed to add tracks") { actions.addAllToQueue(uris) }
    }

    protected fun replaceWithUris(uris: List<String>) {
        if (uris.isEmpty()) return
        runAction("Failed to replace queue") { actions.replaceQueue(uris) }
    }

    // --- Add-to-playlist picker ------------------------------------------

    fun addToExistingPlaylist(
        playlistUri: String,
        playlistName: String?,
        trackUri: String,
        trackName: String?,
    ) = runAction("Failed to add to playlist") {
        actions.addToPlaylist(playlistUri, playlistName, trackUri, trackName)
    }

    /**
     * Create a new playlist with one track. [onCreated] runs after the action
     * (e.g. to reload the picker's playlist list).
     */
    fun createPlaylistAndAdd(
        name: String,
        trackUri: String,
        trackName: String?,
        onCreated: () -> Unit = {},
    ) {
        runAction("Failed to create playlist") {
            actions.createPlaylistAndAdd(name, trackUri, trackName)
        }
        onCreated()
    }

    // --- Shared plumbing --------------------------------------------------

    /**
     * Run a shared [block], folding its result/error into a one-shot status
     * message. Errors already handled by the reconnect flow are swallowed.
     */
    protected fun runAction(fallback: String, block: suspend () -> String) {
        viewModelScope.launch {
            val msg = runCatching { block() }.fold(
                onSuccess = { it },
                onFailure = { if (repository.isHandledByReconnect()) null else (it.message ?: fallback) },
            )
            if (msg != null) emitMessage(msg)
        }
    }

    /** Surface a one-shot status message by writing it into the concrete UiState. */
    protected abstract fun emitMessage(message: String)
}
