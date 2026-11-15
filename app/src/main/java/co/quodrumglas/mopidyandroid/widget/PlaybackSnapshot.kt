package co.quodrumglas.mopidyandroid.widget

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
    /** One of STOPPED / PAUSED / PLAYING / DISCONNECTED (see [Companion]). */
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
) {
    val isPlaying: Boolean get() = state == STATE_PLAYING
    val isConnected: Boolean get() = state != STATE_DISCONNECTED

    companion object {
        const val STATE_DISCONNECTED = "disconnected"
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
    private val _snapshot = MutableStateFlow(PlaybackSnapshot())
    val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

    /** Latest value for synchronous reads (widget rendering). */
    val current: PlaybackSnapshot get() = _snapshot.value

    fun update(snapshot: PlaybackSnapshot) {
        _snapshot.value = snapshot
    }

    fun update(transform: (PlaybackSnapshot) -> PlaybackSnapshot) {
        _snapshot.value = transform(_snapshot.value)
    }
}
