package co.quodrumglas.mopidyandroid.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Mopidy domain models, mirroring mopidy.models on the server side.
 *
 * These are intentionally partial: we declare only the fields this app needs
 * and let kotlinx-serialization ignore the rest (the client's Json is
 * configured with ignoreUnknownKeys = true). That keeps us resilient to
 * server/extension differences, you'll recognise this from backends that
 * tolerate extra fields rather than failing the whole parse.
 *
 * Mopidy serialises every model with a "__model__" discriminator field
 * (e.g. "Track", "Artist"); we don't need to read it, so it's just ignored.
 */

@Serializable
data class Artist(
    val uri: String? = null,
    val name: String? = null,
)

@Serializable
data class Album(
    val uri: String? = null,
    val name: String? = null,
    val artists: List<Artist> = emptyList(),
)

/**
 * Cover-art image returned by core.library.get_images. The [uri] may be
 * absolute (http://...) or relative to the server root (e.g. /images/foo.jpg),
 * in which case it must be resolved against the server's HTTP base URL.
 * [width]/[height] are optional; when present we use them to pick the largest.
 */
@Serializable
data class Image(
    val uri: String,
    val width: Int? = null,
    val height: Int? = null,
)

/** A single playable track in the library. */
@Serializable
data class Track(
    val uri: String,
    val name: String? = null,
    val artists: List<Artist> = emptyList(),
    val album: Album? = null,
    /** Track length in milliseconds, if the backend reports it. */
    val length: Long? = null,
    @SerialName("track_no") val trackNo: Int? = null,
    @SerialName("disc_no") val discNo: Int? = null,
    /** Bitrate in kbit/s, if known. */
    val bitrate: Int? = null,
    val genre: String? = null,
    /** Release date, formatted "YYYY" / "YYYY-MM" / "YYYY-MM-DD". */
    val date: String? = null,
    val comment: String? = null,
    @SerialName("musicbrainz_id") val musicbrainzId: String? = null,
)

/**
 * A "tracklist track": a [Track] plus the tracklist id (tlid) assigned by the
 * server when the track is added to the current queue. Playback and queue
 * operations reference tracks by tlid, not by uri.
 */
@Serializable
data class TlTrack(
    val tlid: Int,
    val track: Track,
)

/**
 * A reference (lightweight pointer) returned by browse/search/playlist calls.
 * Mopidy uses Ref instead of full models when it only needs name + uri + type,
 * e.g. directory listings. [type] is one of: "track", "directory", "album",
 * "artist", "playlist".
 */
@Serializable
data class Ref(
    val uri: String,
    val name: String? = null,
    val type: String? = null,
)

/**
 * One backend's slice of a core.library.search response. The server returns a
 * list of these (one per backend); callers merge the tracks/albums/artists.
 */
@Serializable
data class SearchResult(
    val uri: String? = null,
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
)

/** Mopidy playback states, matching the strings the server sends. */
@Serializable
enum class PlaybackState {
    @SerialName("playing") PLAYING,
    @SerialName("paused") PAUSED,
    @SerialName("stopped") STOPPED,
}
