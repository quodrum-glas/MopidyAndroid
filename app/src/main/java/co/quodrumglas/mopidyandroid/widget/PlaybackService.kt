package co.quodrumglas.mopidyandroid.widget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.VolumeProviderCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import co.quodrumglas.mopidyandroid.MainActivity
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.R
import co.quodrumglas.mopidyandroid.data.ConnectionState
import co.quodrumglas.mopidyandroid.data.model.PlaybackEvent
import co.quodrumglas.mopidyandroid.ui.nowplaying.isStream
import co.quodrumglas.mopidyandroid.ui.nowplaying.nowPlayingLines
import co.quodrumglas.mopidyandroid.data.model.PlaybackState
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope

/**
 * Foreground service that powers the Live widget and the OS media controls.
 *
 * It reuses the app's single [co.quodrumglas.mopidyandroid.data.MopidyClient]
 * (via [MopidyApp]) - no second socket - connects to the active server,
 * observes playback events, and keeps three things in sync:
 *   1. [PlaybackSnapshotStore] (drives the Live widget),
 *   2. a [MediaSessionCompat] (surfaces in the shade / lock screen / QS and
 *      receives media-key presses),
 *   3. a MediaStyle notification (required to run in the foreground).
 *
 * We don't play audio locally (Mopidy does, on the server); this is a remote
 * control surface, so the session's actions map straight to repository calls.
 */
class PlaybackService : LifecycleService() {

    private val app: MopidyApp get() = application as MopidyApp
    private val repository get() = app.repository

    private lateinit var session: MediaSessionCompat
    private val imageLoader by lazy { ImageLoader(this) }

    /** The cover URL currently loaded into the notification, to avoid re-fetch. */
    private var loadedCoverUrl: String? = null
    private var coverBitmap: Bitmap? = null
    private var coverJob: Job? = null

    /**
     * URI of the track in the current snapshot. Lets us react to the shared
     * [co.quodrumglas.mopidyandroid.data.CoverArtCache] resolving this track's
     * art AFTER the snapshot was built (e.g. on a fresh connect while a song is
     * already playing: the first snapshot has no cached art yet, so we'd show
     * none until the next track change). When the cache fills in this uri, we
     * re-emit the snapshot with the resolved cover.
     */
    private var currentTrackUri: String? = null

    /**
     * Tells the OS media card that playback is *remote* (Mopidy on the server),
     * not the phone speaker. This flips the card's volume slider from the
     * phone's stream volume to our handler, which forwards to the server mixer.
     * Volume is a percentage [0, 100], so [VolumeProviderCompat.getMaxVolume]
     * is 100 and the current value mirrors the server. Server-pushed
     * `volume_changed` events keep [VolumeProviderCompat.setCurrentVolume] in
     * sync (see [observeState]).
     */
    private val volumeProvider = object : VolumeProviderCompat(
        VOLUME_CONTROL_ABSOLUTE,
        /* maxVolume = */ 100,
        /* currentVolume = */ 0,
    ) {
        override fun onSetVolumeTo(volume: Int) {
            // Optimistically reflect the user's choice; the server's
            // `volume_changed` event will confirm (or correct) it.
            setCurrentVolume(volume.coerceIn(0, 100))
            lifecycleScope.launch {
                runCatching { repository.setVolume(volume) }
            }
        }

        override fun onAdjustVolume(direction: Int) {
            val next = (currentVolume + (direction * VOLUME_STEP)).coerceIn(0, 100)
            setCurrentVolume(next)
            lifecycleScope.launch {
                runCatching { repository.setVolume(next) }
            }
        }
    }

    /**
     * Remote volume provider for servers with *no* mixer (e.g. a bit-perfect
     * stream to an external DAC, where volume lives downstream and must not be
     * touched here). Still marks playback as remote — the output is never the
     * phone — but uses [VolumeProviderCompat.VOLUME_CONTROL_FIXED] so the card
     * shows the volume as non-adjustable. Set/adjust are intentionally no-ops.
     */
    private val fixedVolumeProvider = object : VolumeProviderCompat(
        VOLUME_CONTROL_FIXED,
        /* maxVolume = */ 100,
        /* currentVolume = */ 100,
    ) {
        // No-ops: there is no mixer to drive, and the output isn't local.
        override fun onSetVolumeTo(volume: Int) = Unit
        override fun onAdjustVolume(direction: Int) = Unit
    }

    /**
     * Which remote provider the session is currently routed to, so
     * [applyVolumeRouting] only re-routes on an actual change (re-routing on
     * every event is wasteful and can flicker the card). Null means not yet
     * routed.
     */
    private var routedProvider: VolumeProviderCompat? = null

    /**
     * Route the card's volume control based on the server mixer. Playback is
     * *always* remote here — the phone is never the output:
     *  - mixer present ([volume] non-null): route to the absolute
     *    [volumeProvider] so the card shows a working server-volume slider.
     *  - no mixer ([volume] null): route to the fixed [fixedVolumeProvider] so
     *    the card shows remote-but-non-adjustable volume (correct for a
     *    bit-perfect → DAC path, where volume lives downstream).
     * We never call setPlaybackToLocal: this app is a remote control surface.
     */
    private fun applyVolumeRouting(volume: Int?) {
        val target = if (volume != null) {
            volumeProvider.currentVolume = volume.coerceIn(0, 100)
            volumeProvider
        } else {
            fixedVolumeProvider
        }
        if (routedProvider !== target) {
            session.setPlaybackToRemote(target)
            routedProvider = target
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        session = MediaSessionCompat(this, "MopidyPlayback").apply {
            setCallback(sessionCallback)
            isActive = true
        }
        // Go foreground immediately with a placeholder so we satisfy the
        // start-foreground deadline, then refine as state arrives.
        startForeground(NOTIFICATION_ID, buildNotification(PlaybackSnapshotStore.current))

        connectIfNeeded()
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Media-button intents routed through the session.
        MediaButtonReceiver.handleIntent(session, intent)
        // Widget transport actions (and Close / Reconnect) arrive here too.
        intent?.action?.let { handleAction(it) }
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    override fun onDestroy() {
        coverJob?.cancel()
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    // --- Connection + state observation -----------------------------------

    private fun connectIfNeeded() {
        lifecycleScope.launch {
            val server = app.settingsRepository.activeServer
            server.onEach { s ->
                if (s != null &&
                    repository.connectionState.value !is ConnectionState.Connected
                ) {
                    app.mopidyClient.connect(s.toWebSocketUrl())
                }
            }.launchIn(this)
        }
    }

    private fun observeState() {
        // Any server event -> re-read the full snapshot. Coarse but correct;
        // the server is the source of truth and the calls are cheap on a LAN.
        repository.playbackEvents
            .onEach { event ->
                refreshSnapshot()
                // A new ICY title on the same stream uri: ask the server for art
                // again (bypassing the cache) in case the backend has per-song
                // art. The images collector below patches it in if it changed.
                if (event is PlaybackEvent.StreamTitleChanged) {
                    currentTrackUri?.let { app.coverArtCache.refresh(it) }
                }
            }
            .launchIn(lifecycleScope)
        repository.connectionState
            .onEach { refreshSnapshot() }
            .launchIn(lifecycleScope)
        // Volume routing: tell the card whether to show a server-volume slider
        // (mixer present) or fall back to the phone's stream (no mixer). A
        // server-pushed `volume_changed` carries the new value directly; on
        // (re)connect we pull once to decide the initial routing. getVolume()
        // returns null when the server has no mixer.
        repository.playbackEvents
            .onEach { event ->
                if (event is PlaybackEvent.VolumeChanged) {
                    applyVolumeRouting(event.volume)
                }
            }
            .launchIn(lifecycleScope)
        repository.connectionState
            .onEach { state ->
                if (state is ConnectionState.Connected) {
                    val volume = runCatching { repository.getVolume() }.getOrNull()
                    applyVolumeRouting(volume)
                }
            }
            .launchIn(lifecycleScope)
        // Cover art resolves asynchronously (a batched get_images call). On a
        // fresh connect while a song is already playing, the first snapshot is
        // built before the art is cached, so it has no cover. When the cache
        // fills in the current track's art, patch it into the live snapshot
        // instead of waiting for the next track-change event.
        app.coverArtCache.images
            .onEach { images ->
                val uri = currentTrackUri ?: return@onEach
                val resolved = images[uri] ?: return@onEach
                val current = PlaybackSnapshotStore.current
                if (current.coverUrl != resolved) {
                    updateAll(current.copy(coverUrl = resolved))
                }
            }
            .launchIn(lifecycleScope)
        // Initial pull.
        lifecycleScope.launch { refreshSnapshot() }
    }

    private suspend fun refreshSnapshot() {
        val connState = repository.connectionState.value
        if (connState !is ConnectionState.Connected) {
            // While the client is auto-reconnecting after a drop (or still
            // establishing the first connection), show a distinct
            // "Reconnecting" state rather than the idle "Nothing playing" —
            // the latter is reserved for a live connection that's simply
            // stopped. MainActivity tears the service down on a terminal
            // Disconnected/Error, so any non-connected state the service sees
            // here is a transient reconnect/connect in progress.
            val transient = connState is ConnectionState.Reconnecting ||
                connState is ConnectionState.Connecting
            // No live track while disconnected/reconnecting; forget the uri so
            // a late cache emission can't patch art onto this transient state.
            currentTrackUri = null
            updateAll(
                PlaybackSnapshot(
                    state = if (transient) {
                        PlaybackSnapshot.STATE_RECONNECTING
                    } else {
                        PlaybackSnapshot.STATE_DISCONNECTED
                    },
                ),
            )
            return
        }
        val state = runCatching { repository.getPlaybackState() }.getOrNull()
        val tlTrack = runCatching { repository.getCurrentTlTrack() }.getOrNull()
        val track = tlTrack?.track
        val random = runCatching { repository.getRandom() }.getOrDefault(false)
        val repeat = runCatching { repository.getRepeat() }.getOrDefault(false)
        val single = runCatching { repository.getSingle() }.getOrDefault(false)
        val position = runCatching { repository.getTimePosition() }.getOrDefault(0L)
        val coverUrl = track?.uri?.let { app.coverArtCache.images.value[it] }

        // A stream (no track length) carries its "now playing" text in the ICY
        // stream title, not the track's name/artists. StreamTitleChanged events
        // re-run this refresh, so the title stays current. The card has two
        // lines: line 1 of the Now Playing screen, then lines 2 and 3 joined by
        // " - " (see NowPlayingTitle.kt), so every surface agrees.
        val isStream = track.isStream
        val streamTitle = if (isStream) {
            runCatching { repository.getStreamTitle() }.getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val lines = track.nowPlayingLines(streamTitle)

        val snapshot = PlaybackSnapshot(
            state = when (state) {
                PlaybackState.PLAYING -> PlaybackSnapshot.STATE_PLAYING
                PlaybackState.PAUSED -> PlaybackSnapshot.STATE_PAUSED
                else -> PlaybackSnapshot.STATE_STOPPED
            },
            // Null only when there is no track (read as "nothing playing"); a
            // stream without ICY sends an empty title.
            title = if (lines.nothingPlaying) null else lines.first,
            artist = lines.secondary,
            coverUrl = coverUrl,
            random = random,
            repeatMode = if (!repeat) "off" else if (single) "one" else "all",
            positionMs = position,
            durationMs = track?.length,
        )
        // Ask the shared cache to resolve art if we don't have it yet. Remember
        // the uri so the images collector can patch the cover in once it lands.
        currentTrackUri = track?.uri
        track?.uri?.let { app.coverArtCache.requestFor(listOf(it)) }
        updateAll(snapshot)
    }

    private fun updateAll(snapshot: PlaybackSnapshot) {
        PlaybackSnapshotStore.update(snapshot, this)
        loadCover(snapshot.coverUrl) {
            updateSession(snapshot)
            notify(snapshot)
        }
    }

    // --- Cover art --------------------------------------------------------

    private fun loadCover(url: String?, then: () -> Unit) {
        if (url == loadedCoverUrl) { then(); return }
        if (url.isNullOrBlank()) {
            loadedCoverUrl = null
            coverBitmap = null
            then()
            return
        }
        coverJob?.cancel()
        coverJob = lifecycleScope.launch {
            val bmp = runCatching {
                val result = imageLoader.execute(
                    ImageRequest.Builder(this@PlaybackService)
                        .data(url)
                        .allowHardware(false)
                        .build(),
                )
                result.image?.toBitmap()
            }.getOrNull()
            loadedCoverUrl = url
            coverBitmap = bmp
            then()
        }
    }

    // --- MediaSession -----------------------------------------------------

    private val sessionCallback = object : MediaSessionCompat.Callback() {
        override fun onPlay() = cmd(WidgetAction.PLAY_PAUSE)
        override fun onPause() = cmd(WidgetAction.PLAY_PAUSE)
        override fun onSkipToNext() = cmd(WidgetAction.NEXT)
        override fun onSkipToPrevious() = cmd(WidgetAction.PREVIOUS)
        override fun onStop() = cmd(WidgetAction.STOP)

        // Dragging the OS media-card seek bar lands here. Mopidy seeks on the
        // server, then we refresh so the bar re-syncs to the real position.
        override fun onSeekTo(pos: Long) {
            lifecycleScope.launch {
                runCatching { repository.seek(pos) }
                refreshSnapshot()
            }
        }

        // Shuffle / repeat-cycle are surfaced as MediaSession custom actions,
        // since the system media UI (Android 13+) only renders the standard
        // transport controls from the PlaybackState actions, plus any custom
        // actions we add. The custom-action id IS the WidgetAction string.
        override fun onCustomAction(action: String?, extras: android.os.Bundle?) {
            action?.let { handleAction(it) }
        }
    }

    /**
     * Route an incoming action from either an intent ([onStartCommand]) or a
     * MediaSession custom action ([sessionCallback]). Close tears the service
     * down; Reconnect re-dials the active server; transport commands go to the
     * repository.
     */
    private fun handleAction(action: String) {
        when {
            action == WidgetAction.CLOSE -> {
                app.mopidyClient.disconnect()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            action == WidgetAction.RECONNECT -> {
                lifecycleScope.launch {
                    val server = app.settingsRepository.activeServer.first()
                    if (server != null) {
                        app.mopidyClient.connect(server.toWebSocketUrl())
                    }
                }
            }
            action in WidgetAction.COMMANDS -> {
                lifecycleScope.launch {
                    runCatching { WidgetCommandExecutor.execute(action, repository) }
                }
            }
        }
    }

    private fun cmd(action: String) {
        lifecycleScope.launch {
            runCatching { WidgetCommandExecutor.execute(action, repository) }
        }
    }

    private fun updateSession(snapshot: PlaybackSnapshot) {
        // Terminal disconnect: clear metadata and publish an inert state with no
        // actions, so the system card draws no transport/seek - only our
        // Close / Reconnect notification actions remain.
        if (snapshot.state == PlaybackSnapshot.STATE_DISCONNECTED) {
            session.setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(
                        MediaMetadataCompat.METADATA_KEY_TITLE,
                        getString(R.string.widget_disconnected),
                    )
                    .build(),
            )
            session.setPlaybackState(
                PlaybackStateCompat.Builder()
                    // No transport actions (so the system draws no play/next/
                    // seek), but expose Close + Reconnect as custom actions so
                    // the OS media card renders them. Use STATE_PAUSED (not
                    // STATE_NONE) so the card stays visible and shows the
                    // custom-action row.
                    .setState(PlaybackStateCompat.STATE_PAUSED, 0L, 0f)
                    .addCustomAction(
                        PlaybackStateCompat.CustomAction.Builder(
                            WidgetAction.RECONNECT,
                            "Reconnect",
                            R.drawable.ic_widget_reconnect,
                        ).build(),
                    )
                    .addCustomAction(
                        PlaybackStateCompat.CustomAction.Builder(
                            WidgetAction.CLOSE,
                            "Close",
                            R.drawable.ic_widget_close,
                        ).build(),
                    )
                    .build(),
            )
            return
        }
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, snapshot.title.orEmpty())
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, snapshot.artist.orEmpty())
            .apply { coverBitmap?.let { putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) } }
            // Duration drives the seek bar's length. Streams have no length, so
            // we omit it and the bar renders non-seekable.
            .apply {
                snapshot.durationMs?.let { this.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, it) }
            }
            .build()
        session.setMetadata(metadata)

        val playing = snapshot.isPlaying
        val seekable = snapshot.durationMs != null
        val stateInt = when (snapshot.state) {
            PlaybackSnapshot.STATE_PLAYING -> PlaybackStateCompat.STATE_PLAYING
            PlaybackSnapshot.STATE_PAUSED -> PlaybackStateCompat.STATE_PAUSED
            else -> PlaybackStateCompat.STATE_STOPPED
        }
        var actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        // Seek and Stop are mutually exclusive by content type: a known-length
        // track is seekable (show the seek bar, pause is the halt), while a
        // stream has no length (show Stop instead — the meaningful halt for a
        // live stream, where seeking is meaningless).
        actions = if (seekable) {
            actions or PlaybackStateCompat.ACTION_SEEK_TO
        } else {
            actions or PlaybackStateCompat.ACTION_STOP
        }
        val playbackState = PlaybackStateCompat.Builder()
            .setActions(actions)
            // Custom actions render alongside the system transport controls on
            // Android 13+ (the only place shuffle / repeat-cycle can appear on
            // the OS media card). Icons reflect current state.
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    WidgetAction.TOGGLE_RANDOM,
                    if (snapshot.random) "Shuffle on" else "Shuffle",
                    // Dim the icon when shuffle is off so the control reads as
                    // inactive (the OS tints custom-action icons, so the dimmed
                    // variant bakes a reduced alpha into the vector).
                    if (snapshot.random) {
                        R.drawable.ic_widget_shuffle
                    } else {
                        R.drawable.ic_widget_shuffle_off
                    },
                ).build(),
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    WidgetAction.CYCLE_REPEAT,
                    when (snapshot.repeatMode) {
                        "one" -> "Repeat one"
                        "all" -> "Repeat all"
                        else -> "Repeat off"
                    },
                    when (snapshot.repeatMode) {
                        "one" -> R.drawable.ic_widget_repeat_one
                        "all" -> R.drawable.ic_widget_repeat
                        // Dimmed when repeat is off (see shuffle note above).
                        else -> R.drawable.ic_widget_repeat_off
                    },
                ).build(),
            )
            // Position + speed let the system interpolate the seek bar between
            // our event-driven updates: speed 1f while playing animates the bar
            // forward from the last-set position; 0f freezes it when paused.
            .setState(stateInt, snapshot.positionMs, if (playing) 1f else 0f)
            .build()
        session.setPlaybackState(playbackState)
    }

    // --- Notification -----------------------------------------------------

    private fun notify(snapshot: PlaybackSnapshot) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(snapshot))
    }

    private fun buildNotification(snapshot: PlaybackSnapshot): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val fallbackTitle = if (snapshot.isReconnecting) {
            getString(R.string.widget_reconnecting)
        } else {
            getString(R.string.widget_nothing_playing)
        }

        // Terminal disconnect (the client gave up reconnecting): replace the
        // transport controls with a Close / Reconnect pair so the card stays
        // useful instead of reading a false "nothing playing".
        if (snapshot.state == PlaybackSnapshot.STATE_DISCONNECTED) {
            return NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_mopidy)
                .setContentTitle(getString(R.string.widget_disconnected))
                .setContentText(null)
                .setContentIntent(contentIntent)
                .setOnlyAlertOnce(true)
                .setOngoing(false)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(mediaAction(R.drawable.ic_widget_close, "Close", WidgetAction.CLOSE))
                .addAction(
                    mediaAction(
                        R.drawable.ic_widget_reconnect,
                        "Reconnect",
                        WidgetAction.RECONNECT,
                    ),
                )
                .setStyle(
                    MediaStyle()
                        .setMediaSession(session.sessionToken)
                        .setShowActionsInCompactView(0, 1),
                )
                .build()
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mopidy)
            .setContentTitle(snapshot.title ?: fallbackTitle)
            .setContentText(snapshot.artist.orEmpty())
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(snapshot.isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        coverBitmap?.let { builder.setLargeIcon(it) }

        // Custom action row (matches the Tidal layout): prev / next / shuffle /
        // repeat-cycle. The big play/pause button + seek bar are rendered by the
        // system from the MediaSession, so we don't add a play/pause action here.
        builder.addAction(mediaAction(R.drawable.ic_widget_previous, "Previous", WidgetAction.PREVIOUS))
        builder.addAction(mediaAction(R.drawable.ic_widget_next, "Next", WidgetAction.NEXT))
        builder.addAction(mediaAction(R.drawable.ic_widget_shuffle, "Shuffle", WidgetAction.TOGGLE_RANDOM))
        builder.addAction(
            mediaAction(
                when (snapshot.repeatMode) {
                    "one" -> R.drawable.ic_widget_repeat_one
                    else -> R.drawable.ic_widget_repeat
                },
                "Repeat",
                WidgetAction.CYCLE_REPEAT,
            ),
        )

        builder.setStyle(
            MediaStyle()
                .setMediaSession(session.sessionToken)
                .setShowActionsInCompactView(0, 1),
        )
        return builder.build()
    }

    private fun mediaAction(icon: Int, title: String, action: String): NotificationCompat.Action {
        val intent = Intent(this, PlaybackService::class.java).apply { this.action = action }
        val pi = PendingIntent.getService(
            this, action.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action(icon, title, pi)
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Playback",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { setShowBadge(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "mopidy_playback"
        private const val NOTIFICATION_ID = 1001

        /** Percentage step applied per volume-key / adjust tick on the card. */
        private const val VOLUME_STEP = 5

        fun start(context: Context) {
            val intent = Intent(context, PlaybackService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** Start (or deliver a command to) the service via an explicit intent. */
        fun startWithIntent(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PlaybackService::class.java))
        }
    }
}
