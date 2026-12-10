package co.quodrumglas.mopidyandroid.data

import co.quodrumglas.mopidyandroid.data.model.PlaybackEvent
import co.quodrumglas.mopidyandroid.data.settings.Server
import co.quodrumglas.mopidyandroid.data.settings.ServerSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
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
    /** Batched get_images: uri -> best raw (possibly relative) image uri. */
    private val fetchImages: suspend (List<String>) -> Map<String, String?>,
    activeServer: Flow<Server?>,
    serverEpoch: Flow<Int>,
    /** Server-pushed playback events, to re-fetch the art of a track when it's left. */
    playbackEvents: Flow<PlaybackEvent> = emptyFlow(),
    private val scope: CoroutineScope =
        CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate),
) {
    constructor(
        repository: MopidyRepository,
        settingsRepository: ServerSettingsRepository,
    ) : this(
        fetchImages = repository::getImagesFor,
        activeServer = settingsRepository.activeServer,
        serverEpoch = repository.serverEpoch,
        playbackEvents = repository.playbackEvents,
    )

    private val _images = MutableStateFlow<Map<String, String?>>(emptyMap())
    /** uri -> resolved absolute image URL (null once fetched but no art exists). */
    val images: StateFlow<Map<String, String?>> = _images.asStateFlow()

    private var activeServer: Server? = null

    /**
     * The art each uri had on its first fetch: for a stream, its default
     * (station logo) rather than a per-song cover. A stream that is left goes
     * back to this right away.
     */
    private val defaultImages = mutableMapOf<String, String>()

    /** Number of the latest [refresh] per uri; only that one's answer is applied. */
    private val latestRefresh = mutableMapOf<String, Int>()
    private var refreshCounter = 0

    /** The playing track's uri, in server event order (not "what's current now"). */
    private var playingUri: String? = null

    init {
        scope.launch {
            activeServer.collect { this@CoverArtCache.activeServer = it }
        }
        // Art cached for one server is wrong for another; start clean.
        scope.launch {
            serverEpoch.drop(1).collect {
                _images.value = emptyMap()
                defaultImages.clear()
                latestRefresh.clear()
                playingUri = null
            }
        }
        // Everything here keys on the track named by the events, in the order
        // the server sent them. Asking "what's current now" instead goes wrong
        // when the next track is confirmed quickly: by the time an answer comes
        // back, the next track is current and the left one never gets its reset.
        scope.launch {
            playbackEvents.collect { event ->
                when (event) {
                    is PlaybackEvent.TrackStarted -> {
                        val uri = event.tlTrack?.track?.uri
                        // No ended event for the previous track: treat it as left.
                        playingUri?.takeIf { it != uri }?.let(::leave)
                        playingUri = uri
                    }
                    is PlaybackEvent.TrackEnded -> {
                        (event.tlTrack?.track?.uri ?: playingUri)?.let(::leave)
                        playingUri = null
                    }
                    // A new song on the stream: its art may have changed.
                    is PlaybackEvent.StreamTitleChanged -> playingUri?.let(::refresh)
                    else -> Unit
                }
            }
        }
    }

    /**
     * [uri] stopped playing. Its song cover is dropped right away, back to
     * its default art (a stream resets to its station logo when it's left), so
     * no answer from the server has to arrive in time. A re-fetch follows, and
     * it outranks any answer still in flight from while the track played.
     */
    private fun leave(uri: String) {
        defaultImages[uri]?.let { default ->
            if (_images.value[uri] != default) _images.value = _images.value + (uri to default)
        }
        fetchLatest(uri, isDefault = true)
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
            val raw = runCatching { fetchImages(need) }.getOrDefault(emptyMap())
            val resolved = need.associateWith { resolveImageUrl(raw[it]) }
            resolved.forEach { (uri, url) -> if (url != null) defaultImages.putIfAbsent(uri, url) }
            _images.value = _images.value + resolved
        }
    }

    /**
     * Re-fetch art for [uri] even if it's already cached. Used when a stream's
     * ICY title changes: the uri stays the same, but a backend may now report
     * art for the new song. The cached value is kept while the call is in
     * flight, and is only replaced by a non-null, different image, so a failed
     * call or a backend with no per-song art never blanks the station image.
     */
    fun refresh(uri: String) = fetchLatest(uri, isDefault = false)

    /** [isDefault]: asked after the track was left, so the answer is its default art. */
    private fun fetchLatest(uri: String, isDefault: Boolean) {
        val request = ++refreshCounter
        latestRefresh[uri] = request
        scope.launch {
            val raw = runCatching { fetchImages(listOf(uri)) }.getOrNull() ?: return@launch
            // Applied to the uri it was asked for, and only if no newer request
            // for that uri was made meanwhile (an older answer is out of date).
            if (latestRefresh[uri] != request) return@launch
            val resolved = resolveImageUrl(raw[uri]) ?: return@launch
            if (isDefault) defaultImages[uri] = resolved
            if (_images.value[uri] != resolved) {
                _images.value = _images.value + (uri to resolved)
            }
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
