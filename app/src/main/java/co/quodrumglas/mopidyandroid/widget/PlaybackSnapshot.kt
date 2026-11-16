package co.quodrumglas.mopidyandroid.widget

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A minimal, serialisable-ish view of "what's playing" that both home-screen
 * widgets (Live and Lite) and the media notification render from. Kept tiny on
 * purpose: only what a glanceable control surface needs.
 *
 * This is the single source of truth shared across the app process. The
 * Activity's NowPlaying flow, the PlaybackService, and the on-demand widget
 * refresh all write the latest state here; widget rendering reads it.
 */
data class PlaybackSnapshot(
    /** One of STOPPED / PAUSED / PLAYING / RECONNECTING / DISCONNECTED (see [Companion]). */
    val state: String = STATE_DISCONNECTED,
    val title: String? = null,
    val artist: String? = null,
    /** Resolved absolute cover-art URL (http/https), or null. */
    val coverUrl: String? = null,
    val hasNext: Boolean = true,
    val hasPrevious: Boolean = true,
    val random: Boolean = false,
    /** repeat/single collapsed to an icon state: "off" | "all" | "one". */
    val repeatMode: String = "off",
    /** Current playback position in ms (for the OS media-card seek bar). */
    val positionMs: Long = 0L,
    /** Track length in ms, or null for streams/unknown (non-seekable). */
    val durationMs: Long? = null,
) {
    val isPlaying: Boolean get() = state == STATE_PLAYING
    val isConnected: Boolean get() = state != STATE_DISCONNECTED && state != STATE_RECONNECTING
    val isReconnecting: Boolean get() = state == STATE_RECONNECTING

    companion object {
        const val STATE_DISCONNECTED = "disconnected"
        const val STATE_RECONNECTING = "reconnecting"
        const val STATE_STOPPED = "stopped"
        const val STATE_PAUSED = "paused"
        const val STATE_PLAYING = "playing"
    }
}

/**
 * Process-wide holder for the latest [PlaybackSnapshot]. A plain object (not a
 * DI singleton) so the widget provider - which runs in the same process but
 * without the Activity - can read the last-known state cheaply and
 * synchronously when it needs to render.
 */
object PlaybackSnapshotStore {
    private const val PREFS = "widget_snapshot"
    private const val KEY_STATE = "state"
    private const val KEY_TITLE = "title"
    private const val KEY_ARTIST = "artist"
    private const val KEY_COVER = "coverUrl"
    private const val KEY_HAS_NEXT = "hasNext"
    private const val KEY_HAS_PREV = "hasPrevious"
    private const val KEY_RANDOM = "random"
    private const val KEY_REPEAT = "repeatMode"

    private val _snapshot = MutableStateFlow(PlaybackSnapshot())
    val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var loaded = false

    /** Latest value for synchronous reads (widget rendering). */
    val current: PlaybackSnapshot get() = _snapshot.value

    /**
     * Read the last-known snapshot from disk once per process. Lets a cold
     * widget (fresh process, service not yet up) show the last track instead
     * of a blank "nothing playing" state. The persisted state is always marked
     * DISCONNECTED on load, since by definition nothing is connected yet.
     */
    @Synchronized
    fun loadFrom(context: Context) {
        if (loaded) return
        loaded = true
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains(KEY_TITLE)) return
        _snapshot.value = PlaybackSnapshot(
            // We don't know the live state yet; render last track as disconnected.
            state = PlaybackSnapshot.STATE_DISCONNECTED,
            title = p.getString(KEY_TITLE, null),
            artist = p.getString(KEY_ARTIST, null),
            coverUrl = p.getString(KEY_COVER, null),
            hasNext = p.getBoolean(KEY_HAS_NEXT, true),
            hasPrevious = p.getBoolean(KEY_HAS_PREV, true),
            random = p.getBoolean(KEY_RANDOM, false),
            repeatMode = p.getString(KEY_REPEAT, "off") ?: "off",
        )
    }

    private fun persist(context: Context?, s: PlaybackSnapshot) {
        val ctx = context ?: return
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            putString(KEY_STATE, s.state)
            putString(KEY_TITLE, s.title)
            putString(KEY_ARTIST, s.artist)
            putString(KEY_COVER, s.coverUrl)
            putBoolean(KEY_HAS_NEXT, s.hasNext)
            putBoolean(KEY_HAS_PREV, s.hasPrevious)
            putBoolean(KEY_RANDOM, s.random)
            putString(KEY_REPEAT, s.repeatMode)
            apply()
        }
    }

    fun update(snapshot: PlaybackSnapshot, context: Context? = null) {
        loaded = true
        _snapshot.value = snapshot
        persist(context, snapshot)
    }

    fun update(context: Context? = null, transform: (PlaybackSnapshot) -> PlaybackSnapshot) {
        loaded = true
        val next = transform(_snapshot.value)
        _snapshot.value = next
        persist(context, next)
    }
}
