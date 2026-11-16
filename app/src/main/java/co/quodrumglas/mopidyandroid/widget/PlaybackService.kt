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
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import co.quodrumglas.mopidyandroid.MainActivity
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.R
import co.quodrumglas.mopidyandroid.data.ConnectionState
import co.quodrumglas.mopidyandroid.data.model.PlaybackState
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
        // Widget transport actions arrive here too.
        intent?.action?.let { action ->
            if (action in WidgetAction.COMMANDS) {
                lifecycleScope.launch {
                    runCatching { WidgetCommandExecutor.execute(action, repository) }
                }
            }
        }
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
            .onEach { refreshSnapshot() }
            .launchIn(lifecycleScope)
        repository.connectionState
            .onEach { refreshSnapshot() }
            .launchIn(lifecycleScope)
        // Initial pull.
        lifecycleScope.launch { refreshSnapshot() }
    }

    private suspend fun refreshSnapshot() {
        val connected = repository.connectionState.value is ConnectionState.Connected
        if (!connected) {
            updateAll(PlaybackSnapshot(state = PlaybackSnapshot.STATE_DISCONNECTED))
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

        val snapshot = PlaybackSnapshot(
            state = when (state) {
                PlaybackState.PLAYING -> PlaybackSnapshot.STATE_PLAYING
                PlaybackState.PAUSED -> PlaybackSnapshot.STATE_PAUSED
                else -> PlaybackSnapshot.STATE_STOPPED
            },
            title = track?.name,
            artist = track?.artists?.mapNotNull { it.name }?.joinToString(", "),
            coverUrl = coverUrl,
            random = random,
            repeatMode = if (!repeat) "off" else if (single) "one" else "all",
            positionMs = position,
            durationMs = track?.length,
        )
        // Ask the shared cache to resolve art if we don't have it yet.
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
            action?.let { cmd(it) }
        }
    }

    private fun cmd(action: String) {
        lifecycleScope.launch {
            runCatching { WidgetCommandExecutor.execute(action, repository) }
        }
    }

    private fun updateSession(snapshot: PlaybackSnapshot) {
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
                    R.drawable.ic_widget_shuffle,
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
                        else -> R.drawable.ic_widget_repeat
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

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mopidy)
            .setContentTitle(snapshot.title ?: getString(R.string.widget_nothing_playing))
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
