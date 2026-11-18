package co.quodrumglas.mopidyandroid.data

import co.quodrumglas.mopidyandroid.data.settings.Server
import co.quodrumglas.mopidyandroid.data.settings.ServerSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * App-wide cover-art cache, shared by every list screen (Queue, Library,
 * Playlists, Search).
 *
 * Why one of these instead of a copy per ViewModel: art is fetched in batches
 * (one core.library.get_images call for a whole visible window) and cached by
 * track uri across screens - so art loaded while browsing Library is already
 * warm when the same track shows up in the Queue or a Playlist. Callers just
 * read [images] and ask for a window via [requestFor]; each uri is fetched at
 * most once.
 *
 * Mirrors mopidy-mobile's single `coverart` service.
 */
class CoverArtCache(
    private val repository: MopidyRepository,
    settingsRepository: ServerSettingsRepository,
    private val scope: CoroutineScope =
        CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate),
) {
    private val _images = MutableStateFlow<Map<String, String?>>(emptyMap())
    /** uri -> resolved absolute image URL (null once fetched but no art exists). */
    val images: StateFlow<Map<String, String?>> = _images.asStateFlow()

    private var activeServer: Server? = null

    init {
        scope.launch {
            settingsRepository.activeServer.collect { activeServer = it }
        }
        // Art cached for one server is wrong for another; start clean.
        scope.launch {
            repository.serverEpoch.drop(1).collect { _images.value = emptyMap() }
        }
    }

    /**
     * Fetch art for the uris in [uris] not already known, in ONE batched
     * get_images call. In-flight uris are marked (null) so overlapping windows
     * don't refetch.
     */
    fun requestFor(uris: List<String>) {
        val need = uris.filterNot { _images.value.containsKey(it) }
        if (need.isEmpty()) return
        _images.value = _images.value + need.associateWith { null }
        scope.launch {
            val raw = runCatching { repository.getImagesFor(need) }.getOrDefault(emptyMap())
            _images.value = _images.value + need.associateWith { resolveImageUrl(raw[it]) }
        }
    }

    /** Absolute http(s) URIs pass through; relative ones join the server base URL. */
    private fun resolveImageUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        val base = activeServer?.toHttpBaseUrl() ?: return null
        return base.trimEnd('/') + "/" + raw.trimStart('/')
    }
}
