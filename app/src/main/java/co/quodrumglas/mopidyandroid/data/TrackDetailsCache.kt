package co.quodrumglas.mopidyandroid.data

import co.quodrumglas.mopidyandroid.data.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * App-wide cache of full [Track] details (artist/album/length) keyed by uri,
 * shared by every list screen.
 *
 * Playlist/Library/Search items arrive as lightweight Refs (name only); rows
 * render instantly from those, and this resolves the rest in batches (one
 * core.library.lookup for a whole visible window), cached across screens.
 */
class TrackDetailsCache(
    private val repository: MopidyRepository,
    private val scope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val _details = MutableStateFlow<Map<String, Track>>(emptyMap())
    /** uri -> resolved Track. */
    val details: StateFlow<Map<String, Track>> = _details.asStateFlow()

    init {
        // Details cached for one server are wrong for another; start clean.
        scope.launch {
            repository.serverEpoch.drop(1).collect { _details.value = emptyMap() }
        }
    }

    /** Resolve details for the not-yet-known uris in [uris] in ONE lookup call. */
    fun requestFor(uris: List<String>) {
        val need = uris.filterNot { _details.value.containsKey(it) }
        if (need.isEmpty()) return
        scope.launch {
            val tracks = runCatching { repository.lookupTracks(need) }
                .getOrDefault(emptyList())
                .associateBy { it.uri }
            if (tracks.isNotEmpty()) _details.value = _details.value + tracks
        }
    }
}
