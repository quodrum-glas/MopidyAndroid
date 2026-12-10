package co.quodrumglas.mopidyandroid.data.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Typed representation of the Mopidy server-pushed events this app cares about.
 *
 * Backend analogy: Mopidy broadcasts events over the same socket (like
 * server-sent events). Each event arrives as a JSON object with an "event"
 * field naming it, plus event-specific fields. We translate the raw JSON into
 * these typed events so the UI layer never has to parse JSON itself.
 *
 * Mopidy event reference (core listener): track_playback_started,
 * track_playback_paused, track_playback_resumed, track_playback_ended,
 * playback_state_changed, etc.
 */
sealed interface PlaybackEvent {
    /** A new track started playing. Carries the current tracklist track. */
    data class TrackStarted(val tlTrack: TlTrack?) : PlaybackEvent

    /** Playback paused. Carries the position (ms) at which it paused. */
    data class TrackPaused(val timePositionMs: Long) : PlaybackEvent

    /** Playback resumed. Carries the position (ms) it resumed from. */
    data class TrackResumed(val timePositionMs: Long) : PlaybackEvent

    /** Playback state changed (playing/paused/stopped). */
    data class StateChanged(val newState: PlaybackState) : PlaybackEvent

    /**
     * A track ended (finished, skipped or stopped). Carries the track that
     * ended; always sent before the next [TrackStarted].
     */
    data class TrackEnded(val tlTrack: TlTrack?) : PlaybackEvent

    /**
     * The tracklist (play queue) changed: tracks added/removed/moved/cleared.
     * Mopidy sends this with no payload, so the listener should re-read
     * core.tracklist.get_tl_tracks.
     */
    data object TracklistChanged : PlaybackEvent

    /**
     * A tracklist option (random/repeat/single/consume) changed. Mopidy sends
     * this with no payload, so the listener should re-read the option getters.
     */
    data object OptionsChanged : PlaybackEvent

    /** Playback jumped to a new position (via a seek). Carries the new position in ms. */
    data class Seeked(val timePositionMs: Long) : PlaybackEvent

    /** The mixer volume changed. Carries the new volume as a percentage [0, 100]. */
    data class VolumeChanged(val volume: Int) : PlaybackEvent

    /** The mixer mute state changed. */
    data class MuteChanged(val mute: Boolean) : PlaybackEvent

    /** The playing stream's embedded title changed (radio). Carries the title. */
    data class StreamTitleChanged(val title: String?) : PlaybackEvent

    /** An event we recognise but don't model in detail. */
    data class Other(val name: String) : PlaybackEvent
}

/**
 * Translate a raw event JSON object into a typed [PlaybackEvent], or null if
 * it isn't an event we care about or can't be parsed.
 *
 * @param json the lenient Json used by the client (ignoreUnknownKeys).
 */
fun JsonObject.toPlaybackEvent(json: Json): PlaybackEvent? {
    val name = this["event"]?.jsonPrimitive?.content ?: return null
    return when (name) {
        "track_playback_started" -> {
            val tl = this["tl_track"]?.let {
                runCatching { json.decodeFromJsonElement(TlTrack.serializer(), it) }.getOrNull()
            }
            PlaybackEvent.TrackStarted(tl)
        }
        "track_playback_paused" -> {
            val pos = this["time_position"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            PlaybackEvent.TrackPaused(pos)
        }
        "track_playback_resumed" -> {
            val pos = this["time_position"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            PlaybackEvent.TrackResumed(pos)
        }
        "playback_state_changed" -> {
            val newState = this["new_state"]?.jsonPrimitive?.content
            val state = when (newState) {
                "playing" -> PlaybackState.PLAYING
                "paused" -> PlaybackState.PAUSED
                "stopped" -> PlaybackState.STOPPED
                else -> return null
            }
            PlaybackEvent.StateChanged(state)
        }
        "track_playback_ended" -> {
            val tl = this["tl_track"]?.let {
                runCatching { json.decodeFromJsonElement(TlTrack.serializer(), it) }.getOrNull()
            }
            PlaybackEvent.TrackEnded(tl)
        }
        "tracklist_changed" -> PlaybackEvent.TracklistChanged
        "options_changed" -> PlaybackEvent.OptionsChanged
        "seeked" -> {
            val pos = this["time_position"]?.jsonPrimitive?.content?.toLongOrNull() ?: return null
            PlaybackEvent.Seeked(pos)
        }
        "volume_changed" -> {
            val volume = this["volume"]?.jsonPrimitive?.content?.toIntOrNull() ?: return null
            PlaybackEvent.VolumeChanged(volume)
        }
        "mute_changed" -> {
            val mute = this["mute"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: return null
            PlaybackEvent.MuteChanged(mute)
        }
        "stream_title_changed" -> {
            val title = this["title"]?.jsonPrimitive?.content
            PlaybackEvent.StreamTitleChanged(title)
        }
        else -> PlaybackEvent.Other(name)
    }
}
