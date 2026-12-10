package co.quodrumglas.mopidyandroid.ui.nowplaying

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.data.MopidyRepository
import co.quodrumglas.mopidyandroid.data.model.PlaybackEvent
import co.quodrumglas.mopidyandroid.data.model.PlaybackState
import co.quodrumglas.mopidyandroid.data.model.TlTrack
import co.quodrumglas.mopidyandroid.data.settings.Server
import co.quodrumglas.mopidyandroid.data.settings.ServerSettingsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Drives the Now Playing screen.
 *
 * Backend analogy: a request handler that also subscribes to a live feed. On
 * start it loads a snapshot (current track + state) with two RPCs, then keeps
 * [uiState] fresh by reacting to the server's pushed [PlaybackEvent]s. User
 * actions (play/pause/next/prev) fire commands and let the resulting server
 * events update the UI, so the UI always reflects the server's truth rather
 * than optimistically guessing.
 */
class NowPlayingViewModel(application: Application) : AndroidViewModel(application) {

    private val repository: MopidyRepository = (application as MopidyApp).repository
    private val settingsRepository: ServerSettingsRepository =
        (application as MopidyApp).settingsRepository

    private val _uiState = MutableStateFlow(NowPlayingUiState())
    val uiState: StateFlow<NowPlayingUiState> = _uiState.asStateFlow()

    /**
     * The coroutine that advances the playback position ~once per second while
     * playing. Mopidy doesn't stream the position, so we tick it locally and
     * only resync with the server on seeks and track changes.
     */
    private var positionTicker: Job? = null

    /**
     * The currently active server, kept so we can resolve relative cover-art
     * image URIs against its HTTP base URL.
     */
    private var activeServer: Server? = null

    init {
        observeActiveServer()
        observePlaybackEvents()
        observeReconnect()
        refresh()
    }

    /** Re-sync current track/state whenever the socket (re)connects after a drop. */
    private fun observeReconnect() {
        viewModelScope.launch {
            var wasConnected = false
            repository.connectionState.collect { state ->
                val connected =
                    state is co.quodrumglas.mopidyandroid.data.ConnectionState.Connected
                if (connected && !wasConnected) refresh()
                wasConnected = connected
            }
        }
    }

    /** Keep the header's server name in sync with whichever server is active. */
    private fun observeActiveServer() {
        viewModelScope.launch {
            settingsRepository.activeServer.collect { server ->
                activeServer = server
                _uiState.value = _uiState.value.copy(serverName = server?.displayName.orEmpty())
            }
        }
    }

    /** Listen to server pushes and fold them into the UI state. */
    private fun observePlaybackEvents() {
        viewModelScope.launch {
            repository.playbackEvents.collect { event ->
                when (event) {
                    is PlaybackEvent.TrackStarted -> {
                        _uiState.value = _uiState.value.copy(
                            tlTrack = event.tlTrack,
                            playbackState = PlaybackState.PLAYING,
                            positionMs = 0L,
                            durationMs = durationOf(event.tlTrack),
                            // New track: clear the old stream title until the
                            // server pushes a fresh one (or we re-fetch it).
                            streamTitle = null,
                        )
                        startPositionTicker()
                        loadCoverArt(event.tlTrack)
                        refreshSkipAvailability()
                        refreshStreamTitle()
                    }
                    is PlaybackEvent.StateChanged ->
                        onPlaybackStateChanged(event.newState)
                    is PlaybackEvent.TrackPaused -> {
                        // Keep the exact paused position (don't reset to 0).
                        stopPositionTicker()
                        _uiState.value = _uiState.value.copy(
                            playbackState = PlaybackState.PAUSED,
                            positionMs = event.timePositionMs,
                        )
                        resync()
                    }
                    is PlaybackEvent.TrackResumed -> {
                        // Resume from the server's position, then tick on.
                        _uiState.value = _uiState.value.copy(
                            playbackState = PlaybackState.PLAYING,
                            positionMs = event.timePositionMs,
                        )
                        startPositionTicker()
                    }
                    is PlaybackEvent.TrackEnded -> {
                        stopPositionTicker()
                        _uiState.value = _uiState.value.copy(
                            playbackState = PlaybackState.STOPPED,
                            positionMs = 0L,
                        )
                        refreshSkipAvailability()
                    }
                    PlaybackEvent.OptionsChanged -> {
                        refreshOptions()
                        refreshSkipAvailability()
                    }
                    // The queue changed: Now Playing doesn't list it, but what's
                    // skippable may have changed, so re-check Next/Previous.
                    PlaybackEvent.TracklistChanged -> refreshSkipAvailability()
                    is PlaybackEvent.Seeked -> {
                        _uiState.value = _uiState.value.copy(positionMs = event.timePositionMs)
                        // Restart the ticker so it counts up from the new position.
                        if (_uiState.value.playbackState == PlaybackState.PLAYING) {
                            startPositionTicker()
                        }
                    }
                    is PlaybackEvent.VolumeChanged ->
                        _uiState.value = _uiState.value.copy(volume = event.volume)
                    is PlaybackEvent.MuteChanged ->
                        _uiState.value = _uiState.value.copy(isMuted = event.mute)
                    is PlaybackEvent.StreamTitleChanged -> {
                        _uiState.value = _uiState.value.copy(streamTitle = event.title)
                        refreshStreamCoverArt()
                    }
                    is PlaybackEvent.Other -> { /* ignore */ }
                }
            }
        }
    }

    /** Load the current track + playback state from the server. */
    fun refresh() = load(showSpinner = true)

    /**
     * Re-read track, state, position and stream title from the server without
     * the loading spinner. Used after pause/stop so what's shown is whatever
     * Mopidy reports then (e.g. a stopped stream has no ICY title), not what we
     * last had.
     */
    private fun resync() = load(showSpinner = false)

    private fun load(showSpinner: Boolean) {
        viewModelScope.launch {
            if (showSpinner) {
                _uiState.value = _uiState.value.copy(isLoading = true, errorText = null)
            }
            runCatching {
                // Pipeline these over the one socket: fire concurrently and
                // await together rather than three serial round-trips.
                coroutineScope {
                    val stateD = async { repository.getPlaybackState() }
                    val tlTrackD = async { repository.getCurrentTlTrack() }
                    val positionD = async { repository.getTimePosition() }
                    Triple(stateD.await(), tlTrackD.await(), positionD.await())
                }
            }.onSuccess { (state, tlTrack, position) ->
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    playbackState = state,
                    tlTrack = tlTrack,
                    positionMs = position,
                    durationMs = durationOf(tlTrack),
                )
                if (state == PlaybackState.PLAYING) startPositionTicker() else stopPositionTicker()
                loadCoverArt(tlTrack)
                refreshSkipAvailability()
                refreshStreamTitle()
            }.onFailure { t ->
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    errorText = if (showSpinner) t.message ?: "Failed to load playback state" else _uiState.value.errorText,
                )
            }
        }
        if (showSpinner) {
            refreshOptions()
            refreshMixer()
        }
    }

    /**
     * Recompute whether Next/Previous are available (the server knows, taking
     * repeat/random/consume into account) and fold into the UI state so the
     * transport buttons can grey out when there's nothing to skip to.
     */
    private fun refreshSkipAvailability() {
        viewModelScope.launch {
            // Fire both tlid queries concurrently over the socket.
            val (next, prev) = coroutineScope {
                val nextD = async { runCatching { repository.getNextTlid() }.getOrNull() }
                val prevD = async { runCatching { repository.getPreviousTlid() }.getOrNull() }
                nextD.await() to prevD.await()
            }
            _uiState.value = _uiState.value.copy(
                hasNext = next != null,
                hasPrevious = prev != null,
            )
        }
    }

    /** Re-read the live stream title (radio), folding it into the UI state. */
    private fun refreshStreamTitle() {
        viewModelScope.launch {
            val title = runCatching { repository.getStreamTitle() }.getOrNull()
            _uiState.value = _uiState.value.copy(streamTitle = title)
        }
    }

    /**
     * Re-read the tracklist options (random/repeat/single) and fold them into
     * the UI state. Called on start and whenever the server pushes
     * `options_changed`, since that event carries no payload.
     */
    private fun refreshOptions() {
        viewModelScope.launch {
            runCatching {
                // Pipeline the three option getters concurrently.
                coroutineScope {
                    val randomD = async { repository.getRandom() }
                    val repeatD = async { repository.getRepeat() }
                    val singleD = async { repository.getSingle() }
                    Triple(randomD.await(), repeatD.await(), singleD.await())
                }
            }.onSuccess { (random, repeat, single) ->
                _uiState.value = _uiState.value.copy(
                    random = random,
                    repeatMode = repeatModeOf(repeat, single),
                )
            }
        }
    }

    /**
     * Re-read the mixer state (volume + mute) and fold it into the UI state.
     * Called on start. Volume/mute are nullable on the server ("unknown" when
     * no real mixer is configured); we track whether volume is known so the UI
     * can disable the control rather than show a misleading 0.
     */
    private fun refreshMixer() {
        viewModelScope.launch {
            runCatching {
                // Pipeline volume + mute concurrently.
                coroutineScope {
                    val volumeD = async { repository.getVolume() }
                    val muteD = async { repository.getMute() }
                    volumeD.await() to muteD.await()
                }
            }.onSuccess { (volume, mute) ->
                _uiState.value = _uiState.value.copy(
                    volume = volume,
                    isMuted = mute ?: false,
                )
            }
        }
    }

    // --- User actions -----------------------------------------------------

    /**
     * React to a playback-state change: update the state and start or stop the
     * local position ticker accordingly.
     */
    private fun onPlaybackStateChanged(newState: PlaybackState) {
        _uiState.value = _uiState.value.copy(playbackState = newState)
        when (newState) {
            PlaybackState.PLAYING -> startPositionTicker()
            PlaybackState.PAUSED -> stopPositionTicker()
            PlaybackState.STOPPED -> {
                stopPositionTicker()
                _uiState.value = _uiState.value.copy(positionMs = 0L)
                // Show what Mopidy reports once stopped (stream title cleared,
                // current track kept) rather than the last values we had.
                resync()
            }
        }
    }

    /**
     * Start (or restart) the 1-second ticker that advances [positionMs]. We
     * cancel any existing ticker first so position never double-counts after
     * a seek or track change.
     */
    private fun startPositionTicker() {
        stopPositionTicker()
        positionTicker = viewModelScope.launch {
            while (isActive) {
                delay(1_000)
                val s = _uiState.value
                if (s.playbackState != PlaybackState.PLAYING) break
                val duration = s.durationMs
                val next = s.positionMs + 1_000
                // Don't tick past the end of a known-length track.
                _uiState.value = s.copy(
                    positionMs = if (duration > 0) next.coerceAtMost(duration) else next,
                )
            }
        }
    }

    /** Stop the position ticker, if running. */
    private fun stopPositionTicker() {
        positionTicker?.cancel()
        positionTicker = null
    }

    /** Duration of the given tracklist track in ms, or 0 if unknown. */
    private fun durationOf(tlTrack: TlTrack?): Long = tlTrack?.track?.length ?: 0L

    /**
     * Fetch cover art for the given track and fold the (resolved) image URL
     * into the UI state. Relative image URIs are resolved against the active
     * server's HTTP base URL. Clears the art when there's no track or no image.
     */
    private fun loadCoverArt(tlTrack: TlTrack?) {
        val trackUri = tlTrack?.track?.uri
        if (trackUri == null) {
            _uiState.value = _uiState.value.copy(coverArtUrl = null)
            return
        }
        viewModelScope.launch {
            val raw = runCatching { repository.getImages(trackUri) }.getOrNull()
            _uiState.value = _uiState.value.copy(coverArtUrl = resolveImageUrl(raw))
        }
    }

    /**
     * Re-ask the server for the current stream's art after its ICY title
     * changed. The uri is unchanged, so most backends return the same station
     * image, but one with per-song art may now return something new. Only a
     * non-null, different image replaces the current one, and only if the same
     * track is still playing, so a failed call never blanks the cover.
     */
    private fun refreshStreamCoverArt() {
        val track = _uiState.value.tlTrack?.track ?: return
        val trackUri = track.uri
        if (!track.isStream) return
        viewModelScope.launch {
            val raw = runCatching { repository.getImages(trackUri) }.getOrNull()
            val resolved = resolveImageUrl(raw) ?: return@launch
            val s = _uiState.value
            if (s.tlTrack?.track?.uri == trackUri && s.coverArtUrl != resolved) {
                _uiState.value = s.copy(coverArtUrl = resolved)
            }
        }
    }

    /**
     * Turn a (possibly relative) image URI from the server into an absolute
     * URL the image loader can fetch. Absolute http(s) URIs pass through;
     * relative ones are joined onto the active server's HTTP base URL.
     */
    private fun resolveImageUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        val base = activeServer?.toHttpBaseUrl() ?: return null
        return base.trimEnd('/') + "/" + raw.trimStart('/')
    }

    /** Toggle between play and pause based on the current state. */
    fun onPlayPause() {
        viewModelScope.launch {
            runCatching {
                when (_uiState.value.playbackState) {
                    PlaybackState.PLAYING -> repository.pause()
                    PlaybackState.PAUSED -> repository.resume()
                    PlaybackState.STOPPED -> repository.play()
                }
            }.onFailure { reportActionError(it) }
        }
    }

    fun onNext() {
        viewModelScope.launch {
            runCatching { repository.next() }.onFailure { reportActionError(it) }
        }
    }

    /** Stop playback. The server pushes a state change we fold into the UI. */
    fun onStop() {
        viewModelScope.launch {
            runCatching { repository.stop() }.onFailure { reportActionError(it) }
        }
    }

    /**
     * Seek to an absolute position (ms) in the current track. We optimistically
     * update the local position for responsiveness; the server's `seeked` event
     * will confirm (and correct) it shortly after.
     */
    fun onSeek(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _uiState.value = _uiState.value.copy(positionMs = clamped)
        viewModelScope.launch {
            runCatching { repository.seek(clamped) }.onFailure { reportActionError(it) }
        }
    }

    /** Toggle shuffle. The server pushes options_changed; we re-read then. */
    fun onToggleRandom() {
        viewModelScope.launch {
            runCatching { repository.setRandom(!_uiState.value.random) }
                .onFailure { reportActionError(it) }
        }
    }

    /**
     * Advance the repeat cycle: Off -> All -> One -> Off. Each mode maps to a
     * (repeat, single) boolean pair the server understands.
     */
    fun onCycleRepeat() {
        val next = when (_uiState.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        viewModelScope.launch {
            runCatching {
                repository.setRepeat(next.repeat)
                repository.setSingle(next.single)
            }.onFailure { reportActionError(it) }
        }
    }

    fun onPrevious() {
        viewModelScope.launch {
            runCatching { repository.previous() }.onFailure { reportActionError(it) }
        }
    }

    /**
     * Set the mixer volume to a percentage [0, 100]. We optimistically update
     * the local value for responsiveness; the server's `volume_changed` event
     * confirms it shortly after (same pattern as seeking).
     */
    fun onSetVolume(volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        _uiState.value = _uiState.value.copy(volume = clamped)
        viewModelScope.launch {
            runCatching { repository.setVolume(clamped) }.onFailure { reportActionError(it) }
        }
    }

    /** Toggle mute. The server pushes `mute_changed`, which confirms the state. */
    fun onToggleMute() {
        val next = !_uiState.value.isMuted
        _uiState.value = _uiState.value.copy(isMuted = next)
        viewModelScope.launch {
            runCatching { repository.setMute(next) }.onFailure { reportActionError(it) }
        }
    }

    private fun reportActionError(t: Throwable) {
        _uiState.value = _uiState.value.copy(errorText = t.message ?: "Command failed")
    }
}

/** Immutable snapshot the Now Playing screen renders. */
data class NowPlayingUiState(
    val isLoading: Boolean = false,
    val serverName: String = "",
    val playbackState: PlaybackState = PlaybackState.STOPPED,
    val tlTrack: TlTrack? = null,
    /** Live stream title (radio), shown under the track when present. */
    val streamTitle: String? = null,
    val random: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    /** Whether a Next track exists to skip to (disables the Next button if not). */
    val hasNext: Boolean = true,
    /** Whether a Previous track exists (disables the Previous button if not). */
    val hasPrevious: Boolean = true,
    val coverArtUrl: String? = null,
    /** Mixer volume as a percentage [0, 100], or null if unknown (no mixer). */
    val volume: Int? = null,
    val isMuted: Boolean = false,
    val errorText: String? = null,
)

/**
 * The three-way repeat setting the UI cycles through, each mapped to Mopidy's
 * (repeat, single) boolean pair.
 */
enum class RepeatMode(val repeat: Boolean, val single: Boolean) {
    OFF(repeat = false, single = false),
    ALL(repeat = true, single = false),
    ONE(repeat = true, single = true),
}

/** Reverse mapping: a (repeat, single) pair back into a [RepeatMode]. */
private fun repeatModeOf(repeat: Boolean, single: Boolean): RepeatMode = when {
    repeat && single -> RepeatMode.ONE
    repeat -> RepeatMode.ALL
    else -> RepeatMode.OFF
}
