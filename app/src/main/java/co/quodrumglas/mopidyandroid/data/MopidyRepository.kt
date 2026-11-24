package co.quodrumglas.mopidyandroid.data

import co.quodrumglas.mopidyandroid.data.model.PlaybackEvent
import co.quodrumglas.mopidyandroid.data.model.PlaybackState
import co.quodrumglas.mopidyandroid.data.model.Image
import co.quodrumglas.mopidyandroid.data.model.Album
import co.quodrumglas.mopidyandroid.data.model.Artist
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.SearchResult
import co.quodrumglas.mopidyandroid.data.model.TlTrack
import co.quodrumglas.mopidyandroid.data.model.Track
import co.quodrumglas.mopidyandroid.data.model.toPlaybackEvent
import co.quodrumglas.mopidyandroid.data.rpc.jsonParams
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Higher-level API over a single [MopidyClient]. This is the layer the UI's
 * ViewModels talk to; they never touch raw JSON-RPC or JSON.
 *
 * Backend analogy: a service/client-SDK layer. It turns Mopidy's dotted method
 * names and loosely-typed JSON into strongly-typed suspend functions and a
 * typed event stream. The [client] is shared app-wide so there's exactly one
 * socket (see MopidyApp).
 */
class MopidyRepository(val client: MopidyClient) {

    /** Live socket status, surfaced straight from the client. */
    val connectionState: StateFlow<ConnectionState> get() = client.connectionState

    /** Changes when we connect to a different server; see [MopidyClient.serverEpoch]. */
    val serverEpoch: StateFlow<Int> get() = client.serverEpoch

    /**
     * True when the connection layer is already handling a drop (reconnecting
     * or not currently connected). Screens use this to SUPPRESS per-action
     * error toasts in that case - the global "Reconnecting\u2026" banner + auto
     * reconnect cover it, so we don't double up. A failure while Connected is
     * a real error and should still be shown.
     */
    fun isHandledByReconnect(): Boolean =
        client.connectionState.value !is ConnectionState.Connected

    /** Raw server events, for anyone who needs them unfiltered. */
    val rawEvents: SharedFlow<*> get() = client.events

    /**
     * Server-pushed playback events, already decoded into typed
     * [PlaybackEvent]s. Non-playback or unparseable events are dropped.
     */
    val playbackEvents: Flow<PlaybackEvent> =
        client.events.mapNotNull { it.toPlaybackEvent(client.jsonFormat) }

    // --- Playback queries -------------------------------------------------

    /** Current playback state (playing/paused/stopped). */
    suspend fun getPlaybackState(): PlaybackState {
        val result = client.call("core.playback.get_state")
        return client.decode(result)
    }

    /**
     * The track currently loaded in the player (the "now playing" track), or
     * null if nothing is loaded. Mopidy returns null when the tracklist is
     * empty or playback is stopped at the end.
     */
    suspend fun getCurrentTlTrack(): TlTrack? {
        val result = client.call("core.playback.get_current_tl_track")
        if (result is JsonNull) return null
        return runCatching { client.decode<TlTrack>(result) }.getOrNull()
    }

    /** Current playback position in milliseconds. */
    suspend fun getTimePosition(): Long {
        val result = client.call("core.playback.get_time_position")
        return runCatching { client.decode<Long>(result) }.getOrDefault(0L)
    }

    /**
     * The playing stream's embedded title (radio "now playing"), or null if
     * none. Distinct from the track name; shown on Now Playing for streams.
     */
    suspend fun getStreamTitle(): String? {
        val result = client.call("core.playback.get_stream_title")
        if (result is JsonNull) return null
        return runCatching { client.decode<String>(result) }.getOrNull()
    }

    /**
     * The id (tlid) of the currently playing track, or null if nothing is
     * loaded. Cheaper than getCurrentTlTrack when we only need to know which
     * queue row to highlight.
     */
    suspend fun getCurrentTlid(): Int? {
        val result = client.call("core.playback.get_current_tlid")
        if (result is JsonNull) return null
        return runCatching { client.decode<Int>(result) }.getOrNull()
    }

    /**
     * The tlid of the track that would play on "next", or null if there's
     * nothing to skip to (end of queue, no repeat). Used to enable/disable the
     * Next button.
     */
    suspend fun getNextTlid(): Int? {
        val result = client.call("core.tracklist.get_next_tlid")
        if (result is JsonNull) return null
        return runCatching { client.decode<Int>(result) }.getOrNull()
    }

    /**
     * The tlid of the track that would play on "previous", or null if there's
     * nothing to go back to. Used to enable/disable the Previous button.
     */
    suspend fun getPreviousTlid(): Int? {
        val result = client.call("core.tracklist.get_previous_tlid")
        if (result is JsonNull) return null
        return runCatching { client.decode<Int>(result) }.getOrNull()
    }

    /**
     * Seek to a position (in milliseconds) within the current track. The
     * server responds with a boolean and pushes a `seeked` event carrying the
     * actual new position.
     */
    suspend fun seek(timePositionMs: Long) {
        client.call("core.playback.seek", jsonParams("time_position" to timePositionMs))
    }

    // --- Library ----------------------------------------------------------

    /**
     * Fetch cover art for a track uri via core.library.get_images and return
     * the best (largest) image uri, or null if none is available.
     *
     * The response is a map keyed by the requested uri:
     *   { "<trackUri>": [ {uri, width, height}, ... ] }
     * The returned uri may be relative to the server root; callers resolve it
     * against the active server's HTTP base URL.
     */
    suspend fun getImages(trackUri: String): String? {
        // params = { "uris": [ "<trackUri>" ] } ; uris is an array, so we build
        // it by hand (jsonParams only handles scalar values).
        val params = buildJsonObject {
            put("uris", buildJsonArray { add(trackUri) })
        }
        val result = client.call("core.library.get_images", params)
        val byUri = runCatching {
            client.decode<Map<String, List<Image>>>(result)
        }.getOrNull() ?: return null

        val images = byUri[trackUri].orEmpty()
        // Prefer the largest by area; fall back to the first if sizes are absent.
        val best = images.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }
            ?: images.firstOrNull()
        return best?.uri
    }

    /**
     * Batched cover-art fetch: one core.library.get_images call for many
     * [uris], returning uri -> best (largest) image uri (or null if none).
     * This is how lists stay fast - a screenful of rows resolves art in a
     * single round-trip instead of one call per row.
     */
    suspend fun getImagesFor(uris: List<String>): Map<String, String?> {
        if (uris.isEmpty()) return emptyMap()
        val params = buildJsonObject {
            put("uris", buildJsonArray { uris.forEach { add(it) } })
        }
        val result = client.call("core.library.get_images", params)
        val byUri = runCatching {
            client.decode<Map<String, List<Image>>>(result)
        }.getOrNull() ?: return emptyMap()
        return uris.associateWith { uri ->
            val images = byUri[uri].orEmpty()
            val best = images.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }
                ?: images.firstOrNull()
            best?.uri
        }
    }

    /**
     * Resolve [uris] into full [Track] objects via core.library.lookup. The
     * server returns a map of uri -> list of tracks; we flatten and return them
     * in the same order as [uris] (a uri can expand to several tracks, e.g. an
     * album uri, though for playlist items it's normally one each). Used to
     * enrich lightweight playlist Refs (uri+name only) with artist/album/length.
     */
    suspend fun lookupTracks(uris: List<String>): List<Track> {
        if (uris.isEmpty()) return emptyList()
        val params = buildJsonObject {
            put("uris", buildJsonArray { uris.forEach { add(it) } })
        }
        val result = client.call("core.library.lookup", params)
        val byUri = runCatching {
            client.decode<Map<String, List<Track>>>(result)
        }.getOrNull() ?: return emptyList()
        // Preserve the playlist's order.
        return uris.flatMap { byUri[it].orEmpty() }
    }

    /**
     * Browse the library at [uri] (null = the root of all sources) via
     * core.library.browse. Returns a list of [Ref]s whose `type` is one of
     * directory / track / album / artist / playlist: directories are navigable
     * (browse their uri), tracks are leaves. Empty on error.
     */
    suspend fun browseLibrary(uri: String?): List<Ref> {
        val params = buildJsonObject {
            if (uri == null) put("uri", JsonNull) else put("uri", uri)
        }
        val result = client.call("core.library.browse", params)
        return runCatching { client.decode<List<Ref>>(result) }.getOrDefault(emptyList())
    }

    /**
     * Ask the server to refresh its library at [uri] (null = everything) via
     * core.library.refresh, so a following browse sees fresh data. Backends that
     * keep an index (e.g. local files) rescan; many do nothing. Failures are
     * ignored on purpose: the caller reloads either way.
     */
    suspend fun refreshLibrary(uri: String?) {
        val params = buildJsonObject {
            if (uri == null) put("uri", JsonNull) else put("uri", uri)
        }
        try {
            client.call("core.library.refresh", params)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Unsupported or failed on the server: not fatal.
        }
    }

    /**
     * The URI schemes of the backends installed on the server, via
     * core.get_uri_schemes (e.g. "local", "spotify", "file"). Empty on error.
     */
    suspend fun getUriSchemes(): List<String> {
        val result = client.call("core.get_uri_schemes")
        return runCatching { client.decode<List<String>>(result) }.getOrDefault(emptyList())
    }

    /**
     * Search the library via core.library.search. [query] maps each Mopidy
     * query field ("any", "artist", "album", "track_name", ...) to the texts
     * to match; Mopidy requires every field and value to match. [schemes], when non-empty, limits the search to those backends:
     * core.library.search takes URI roots, so each scheme is sent as "scheme:".
     * The server returns a SearchResult per backend; we merge their
     * tracks/albums/artists into one [SearchResults]. Empty on error.
     */
    suspend fun searchLibrary(
        query: Map<String, List<String>>,
        schemes: Set<String> = emptySet(),
    ): SearchResults {
        val params = buildJsonObject {
            put("query", buildJsonObject {
                query.forEach { (field, values) ->
                    put(field, buildJsonArray { values.forEach { add(it) } })
                }
            })
            if (schemes.isNotEmpty()) {
                put("uris", buildJsonArray { schemes.sorted().forEach { add("$it:") } })
            }
        }
        val result = client.call("core.library.search", params)
        val perBackend = runCatching {
            client.decode<List<SearchResult>>(result)
        }.getOrDefault(emptyList())
        return SearchResults(
            tracks = perBackend.flatMap { it.tracks },
            albums = perBackend.flatMap { it.albums },
            artists = perBackend.flatMap { it.artists },
        )
    }

    // --- Playback commands ------------------------------------------------

    /** Start (or resume) playback. */
    suspend fun play() {
        client.call("core.playback.play")
    }

    /**
     * Jump straight to the queue entry identified by [tlid] and start playing
     * it. The track must already be in the tracklist (it is, since we pass a
     * tlid from the live queue). The server pushes `track_playback_started`,
     * which the queue screen uses to move its highlight.
     */
    suspend fun playTlid(tlid: Int) {
        client.call("core.playback.play", jsonParams("tlid" to tlid))
    }

    /** Pause playback. */
    suspend fun pause() {
        client.call("core.playback.pause")
    }

    /** Resume playback from pause. */
    suspend fun resume() {
        client.call("core.playback.resume")
    }

    /** Stop playback. */
    suspend fun stop() {
        client.call("core.playback.stop")
    }

    /** Skip to the next track. */
    suspend fun next() {
        client.call("core.playback.next")
    }

    /** Skip to the previous track. */
    suspend fun previous() {
        client.call("core.playback.previous")
    }

    // --- Tracklist (play queue) -------------------------------------------

    /**
     * The current play queue as an ordered list of [TlTrack] (each a Track
     * plus its tlid). Empty when nothing is queued. Changes to the queue are
     * announced by the `tracklist_changed` event, so callers re-read this then.
     */
    suspend fun getTlTracks(): List<TlTrack> {
        val result = client.call("core.tracklist.get_tl_tracks")
        return runCatching { client.decode<List<TlTrack>>(result) }.getOrDefault(emptyList())
    }

    /**
     * Remove the queue entry with the given [tlid]. Mopidy's remove takes a
     * criteria map of field -> list-of-values (the same shape as filter), so
     * we match on a single tlid:
     *   { "criteria": { "tlid": [ <tlid> ] } }
     * The server removes the matching entry and pushes `tracklist_changed`,
     * which the queue screen listens for to reload.
     */
    suspend fun removeTrack(tlid: Int) {
        val params = buildJsonObject {
            put("criteria", buildJsonObject {
                put("tlid", buildJsonArray { add(tlid) })
            })
        }
        client.call("core.tracklist.remove", params)
    }

    /**
     * Move the single queue entry at [fromIndex] to [toIndex]
     * (core.tracklist.move moves the slice [start:end) to to_position). The
     * server pushes `tracklist_changed`, which the queue screen reloads to
     * reconcile with the optimistic local reorder.
     */
    suspend fun moveTrack(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex) return
        val params = buildJsonObject {
            put("start", fromIndex)
            put("end", fromIndex + 1)
            put("to_position", toIndex)
        }
        client.call("core.tracklist.move", params)
    }

    /**
     * Empty the play queue entirely (core.tracklist.clear). The server pushes
     * `tracklist_changed`, so the queue screen reloads to an empty list.
     */
    suspend fun clearTracklist() {
        client.call("core.tracklist.clear")
    }

    // --- Playlists (save the queue) ---------------------------------------

    /**
     * Create a new, empty stored playlist named [name] and return its
     * server-assigned uri (needed to then save tracks into it). Returns null
     * if the backend refused (e.g. no writable playlist backend).
     *
     * Mopidy picks a backend by uri_scheme; we omit it and let the server use
     * its default writable backend (typically M3U).
     */
    suspend fun createPlaylist(name: String): String? {
        val result = client.call("core.playlists.create", jsonParams("name" to name))
        val obj = result as? JsonObject ?: return null
        return (obj["uri"] as? JsonPrimitive)?.content
    }

    /**
     * Delete the playlist identified by [uri]. Mopidy's core.playlists.delete
     * returns true/false (false if the backend is read-only or the uri is
     * unknown); we surface that so callers can report failure.
     */
    suspend fun deletePlaylist(uri: String): Boolean {
        val result = client.call("core.playlists.delete", jsonParams("uri" to uri))
        return (result as? JsonPrimitive)?.booleanOrNull ?: true
    }

    /**
     * Save [tracks] into the playlist identified by [playlistUri] under
     * [name]. We hand Mopidy a full Playlist object; every nested model needs
     * its "__model__" discriminator or the server won't deserialize it, so we
     * build the JSON by hand. Only uri + name are sent per track - that's all
     * the server needs to re-resolve each track on load.
     */
    suspend fun savePlaylist(
        playlistUri: String,
        name: String,
        tracks: List<TlTrack>,
    ) {
        val playlistJson = buildJsonObject {
            put("__model__", "Playlist")
            put("uri", playlistUri)
            put("name", name)
            put("tracks", buildJsonArray {
                tracks.forEach { tl ->
                    add(buildJsonObject {
                        put("__model__", "Track")
                        put("uri", tl.track.uri)
                        tl.track.name?.let { put("name", it) }
                    })
                }
            })
        }
        client.call("core.playlists.save", buildJsonObject { put("playlist", playlistJson) })
    }

    /**
     * Save a playlist built from (uri -> name) track refs. Shared by the
     * add/remove-track editors below. Sends the full Playlist object with the
     * required "__model__" discriminators.
     */
    private suspend fun saveRefPlaylist(
        playlistUri: String,
        name: String?,
        tracks: List<Ref>,
    ) {
        val playlistJson = buildJsonObject {
            put("__model__", "Playlist")
            put("uri", playlistUri)
            if (name != null) put("name", name)
            put("tracks", buildJsonArray {
                tracks.forEach { ref ->
                    add(buildJsonObject {
                        put("__model__", "Track")
                        put("uri", ref.uri)
                        ref.name?.let { put("name", it) }
                    })
                }
            })
        }
        client.call("core.playlists.save", buildJsonObject { put("playlist", playlistJson) })
    }

    /**
     * Append [trackUri] (named [trackName]) to the stored playlist at
     * [playlistUri] (named [playlistName]). Reads the current items, appends,
     * and saves. No-op-safe if the track is already present (it's appended
     * again only if absent). Triggers `playlist_changed`.
     */
    suspend fun addTrackToPlaylist(
        playlistUri: String,
        playlistName: String?,
        trackUri: String,
        trackName: String?,
    ) {
        val current = getPlaylistItems(playlistUri)
        if (current.any { it.uri == trackUri }) return
        val updated = current + Ref(uri = trackUri, name = trackName, type = "track")
        saveRefPlaylist(playlistUri, playlistName, updated)
    }

    /**
     * Remove [trackUri] from the stored playlist at [playlistUri]. Reads the
     * current items, drops the matching uri, and saves. Triggers
     * `playlist_changed`.
     */
    suspend fun removeTrackFromPlaylist(
        playlistUri: String,
        playlistName: String?,
        trackUri: String,
    ) {
        val current = getPlaylistItems(playlistUri)
        val updated = current.filterNot { it.uri == trackUri }
        if (updated.size == current.size) return
        saveRefPlaylist(playlistUri, playlistName, updated)
    }

    /**
     * List the stored playlists as lightweight [Ref]s (uri + name + type).
     * This is the cheap listing call; a playlist's tracks are fetched lazily
     * via [getPlaylistItems] when one is opened.
     */
    suspend fun getPlaylists(): List<Ref> {
        val result = client.call("core.playlists.as_list")
        return runCatching { client.decode<List<Ref>>(result) }.getOrDefault(emptyList())
    }

    /**
     * The URI schemes of the backends that provide playlists, via
     * core.playlists.get_uri_schemes (Mopidy 2.0+). Empty when the server does
     * not support the call or it fails.
     */
    suspend fun getPlaylistUriSchemes(): List<String> {
        val result = try {
            client.call("core.playlists.get_uri_schemes")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyList()
        }
        return runCatching { client.decode<List<String>>(result) }.getOrDefault(emptyList())
    }

    /**
     * The tracks inside the playlist at [uri], as [Ref]s (uri + name). Returns
     * empty if the playlist is unknown or has no items.
     */
    suspend fun getPlaylistItems(uri: String): List<Ref> {
        val result = client.call("core.playlists.get_items", jsonParams("uri" to uri))
        if (result is JsonNull) return emptyList()
        return runCatching { client.decode<List<Ref>>(result) }.getOrDefault(emptyList())
    }

    /**
     * Append the given track [uris] to the end of the current queue
     * (core.tracklist.add with a uris list). Triggers `tracklist_changed`.
     */
    suspend fun addUrisToQueue(uris: List<String>) {
        if (uris.isEmpty()) return
        val params = buildJsonObject {
            put("uris", buildJsonArray { uris.forEach { add(it) } })
        }
        client.call("core.tracklist.add", params)
    }

    /**
     * Replace the whole queue with the given track [uris] and start playing:
     * clear, add, then play. Each step triggers its own event; the queue/now
     * playing screens reconcile from those.
     */
    suspend fun replaceQueueWith(uris: List<String>) {
        clearTracklist()
        addUrisToQueue(uris)
        if (uris.isNotEmpty()) client.call("core.playback.play")
    }

    /**
     * Insert a single track [uri] right after the currently playing track and,
     * if [playNow] is true, jump to and play it.
     *
     * Steps: read the current track's index (core.tracklist.index, null when
     * nothing is playing -> append at the end), add the uri at that position+1,
     * and read back the new entry's tlid from the add result so we can play it.
     * Triggers `tracklist_changed`; "play now" also triggers
     * `track_playback_started`.
     */
    suspend fun insertUriAfterCurrent(uri: String, playNow: Boolean) {
        // Current index: index() with no args returns the current track's
        // position, or null if nothing is current.
        val indexResult = client.call("core.tracklist.index")
        val currentIndex = if (indexResult is JsonNull) null else
            runCatching { client.decode<Int>(indexResult) }.getOrNull()
        val position = currentIndex?.let { it + 1 }

        val params = buildJsonObject {
            put("uris", buildJsonArray { add(uri) })
            // Omit at_position entirely when there's no current track, so the
            // server appends to the end.
            if (position != null) put("at_position", position)
        }
        val addResult = client.call("core.tracklist.add", params)
        if (!playNow) return

        // add returns the created TlTrack(s); play the first by its tlid.
        val newTlid = runCatching {
            client.decode<List<TlTrack>>(addResult).firstOrNull()?.tlid
        }.getOrNull() ?: return
        client.call("core.playback.play", jsonParams("tlid" to newTlid))
    }

    // --- Tracklist options ------------------------------------------------
    //
    // Mopidy models "repeat" as TWO booleans: repeat + single. The UI's
    // three-way repeat cycle maps onto them like this:
    //   Off        -> repeat=false, single=false
    //   Repeat all -> repeat=true,  single=false
    //   Repeat one -> repeat=true,  single=true
    // "random" (shuffle) is a single independent boolean.
    //
    // Setting any of these makes the server push an `options_changed` event
    // (with no payload), so callers should re-read the getters afterwards.

    /** Whether shuffle is on. */
    suspend fun getRandom(): Boolean = readBool("core.tracklist.get_random")

    /** Turn shuffle on/off. */
    suspend fun setRandom(value: Boolean) {
        client.call("core.tracklist.set_random", jsonParams("value" to value))
    }

    /** Whether the tracklist repeats (part of the repeat/single pair). */
    suspend fun getRepeat(): Boolean = readBool("core.tracklist.get_repeat")

    /** Set the repeat flag (part of the repeat/single pair). */
    suspend fun setRepeat(value: Boolean) {
        client.call("core.tracklist.set_repeat", jsonParams("value" to value))
    }

    /** Whether playback stops after a single track (part of repeat/single). */
    suspend fun getSingle(): Boolean = readBool("core.tracklist.get_single")

    /** Set the single flag (part of the repeat/single pair). */
    suspend fun setSingle(value: Boolean) {
        client.call("core.tracklist.set_single", jsonParams("value" to value))
    }

    /** Decode a boolean result, defaulting to false if the server misbehaves. */
    private suspend fun readBool(method: String): Boolean {
        val result = client.call(method)
        return runCatching { client.decode<Boolean>(result) }.getOrDefault(false)
    }

    // --- Mixer (volume / mute) --------------------------------------------
    //
    // Mopidy's mixer getters can return null ("unknown") when there's no real
    // mixer configured, so volume/mute are nullable here. Volume is a linear
    // integer percentage in [0, 100]. Setting either makes the server push a
    // `volume_changed` / `mute_changed` event, so callers update optimistically
    // and let the event confirm.

    /** Current volume as a percentage [0, 100], or null if unknown. */
    suspend fun getVolume(): Int? {
        val result = client.call("core.mixer.get_volume")
        if (result is JsonNull) return null
        return runCatching { client.decode<Int>(result) }.getOrNull()
    }

    /** Set the volume to a percentage in [0, 100]. */
    suspend fun setVolume(volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        client.call("core.mixer.set_volume", jsonParams("volume" to clamped))
    }

    /** Current mute state, or null if unknown. */
    suspend fun getMute(): Boolean? {
        val result = client.call("core.mixer.get_mute")
        if (result is JsonNull) return null
        return runCatching { client.decode<Boolean>(result) }.getOrNull()
    }

    /** Mute (true) or unmute (false). */
    suspend fun setMute(mute: Boolean) {
        client.call("core.mixer.set_mute", jsonParams("mute" to mute))
    }
}

/** Merged library-search results across all backends. */
data class SearchResults(
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
)
