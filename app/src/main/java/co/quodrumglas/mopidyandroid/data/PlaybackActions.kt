package co.quodrumglas.mopidyandroid.data

/**
 * Shared track/queue/playlist actions used by every screen, so the logic
 * (insert-after-current, clear+add+play, create-then-add, etc.) lives once
 * instead of being copied into each ViewModel. Mirrors mopidy-mobile's single
 * `actions` service.
 *
 * Each function performs the work and returns a short user-facing message;
 * callers run them inside their own coroutine scope and surface the message
 * (or the caught error) however they like.
 */
class PlaybackActions(private val repository: MopidyRepository) {

    private fun label(name: String?): String = name ?: "track"

    /** Append a single track to the end of the queue. */
    suspend fun addToQueue(uri: String, name: String?): String {
        repository.addUrisToQueue(listOf(uri))
        return "Added \"${label(name)}\" to queue"
    }

    /** Append several uris to the end of the queue. */
    suspend fun addAllToQueue(uris: List<String>): String {
        repository.addUrisToQueue(uris)
        return "Added ${uris.size} tracks to queue"
    }

    /** Insert after the current track and jump to it (play now). */
    suspend fun playNow(uri: String, name: String?): String {
        repository.insertUriAfterCurrent(uri, playNow = true)
        return "Playing \"${label(name)}\""
    }

    /** Insert after the current track, keep playing (play next). */
    suspend fun playNext(uri: String, name: String?): String {
        repository.insertUriAfterCurrent(uri, playNow = false)
        return "Playing \"${label(name)}\" next"
    }

    /** Replace the whole queue with [uris] and play. */
    suspend fun replaceQueue(uris: List<String>): String {
        repository.replaceQueueWith(uris)
        return "Playing ${uris.size} tracks"
    }

    /** Add a single track to an existing playlist. */
    suspend fun addToPlaylist(
        playlistUri: String,
        playlistName: String?,
        trackUri: String,
        trackName: String?,
    ): String {
        repository.addTrackToPlaylist(playlistUri, playlistName, trackUri, trackName)
        return "Added to \"${playlistName ?: "playlist"}\""
    }

    /** Create a new playlist, then add a track to it. */
    suspend fun createPlaylistAndAdd(
        name: String,
        trackUri: String,
        trackName: String?,
    ): String {
        val uri = repository.createPlaylist(name) ?: error("Couldn't create playlist")
        repository.addTrackToPlaylist(uri, name, trackUri, trackName)
        return "Added to \"$name\""
    }

    /** Remove a track from a stored playlist. */
    suspend fun removeFromPlaylist(
        playlistUri: String,
        playlistName: String?,
        trackUri: String,
    ): String {
        repository.removeTrackFromPlaylist(playlistUri, playlistName, trackUri)
        return "Removed from \"${playlistName ?: "playlist"}\""
    }

    /** Delete a whole stored playlist. */
    suspend fun deletePlaylist(uri: String, name: String?): String {
        val ok = repository.deletePlaylist(uri)
        return if (ok) "Deleted \"${name ?: "playlist"}\""
        else "Couldn't delete \"${name ?: "playlist"}\""
    }
}
