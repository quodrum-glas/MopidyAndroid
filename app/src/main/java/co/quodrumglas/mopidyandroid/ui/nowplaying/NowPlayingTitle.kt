package co.quodrumglas.mopidyandroid.ui.nowplaying

import co.quodrumglas.mopidyandroid.data.model.Track

/*
 * One rule for what every "now playing" surface shows, so they can't disagree.
 *
 * The Now Playing screen has three lines:
 *
 *              regular track      live stream
 *   line 1     track name         ICY title
 *   line 2     artists            station name
 *   line 3     album              stream location (uri)
 *
 * Any line can be blank; a stream without an ICY title simply has a blank first
 * line. The OS media card, the widget and the Browse bar have two lines: line 1,
 * then lines 2 and 3 joined by " - " (see [secondary]).
 *
 * [nothingPlaying] is true only when there is no current track; the callers show
 * "Nothing playing" then.
 */
data class NowPlayingLines(
    val first: String,
    val second: String,
    val third: String,
    val nothingPlaying: Boolean,
) {
    /** Lines 2 and 3 as one line, for two-line surfaces. Blank parts are skipped. */
    val secondary: String get() = listOf(second, third).filter { it.isNotBlank() }.joinToString(" - ")
}

/** Streams have no length; that is how the rest of the app tells them apart. */
val Track?.isStream: Boolean get() = this != null && length == null

/** The three lines for this track, given the live stream title if any. */
fun Track?.nowPlayingLines(streamTitle: String?): NowPlayingLines {
    if (this == null) return NowPlayingLines("", "", "", nothingPlaying = true)
    return if (isStream) {
        NowPlayingLines(
            first = streamTitle.orEmpty().trim(),
            second = name.orEmpty().trim(),
            third = uri.trim(),
            nothingPlaying = false,
        )
    } else {
        NowPlayingLines(
            first = name.orEmpty().trim(),
            second = artists.mapNotNull { it.name?.trim()?.ifBlank { null } }.joinToString(", "),
            third = album?.name.orEmpty().trim(),
            nothingPlaying = false,
        )
    }
}
