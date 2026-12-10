package co.quodrumglas.mopidyandroid.data

import co.quodrumglas.mopidyandroid.data.model.PlaybackEvent
import co.quodrumglas.mopidyandroid.data.model.TlTrack
import co.quodrumglas.mopidyandroid.data.model.Track
import co.quodrumglas.mopidyandroid.data.settings.Server
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The fake get_images answers at once unless [FakeImages.hold] is set, so on
 * [Dispatchers.Unconfined] every launch inside the cache runs to completion
 * before the call returns: no test scheduler needed, and state can be asserted
 * right away. With [FakeImages.hold], answers wait until a test releases them,
 * in any order, to play out a slow server.
 */
class CoverArtCacheTest {

    private val streamUri = "tunein:station:s123"
    private val server = Server(host = "192.168.1.10", port = 6680)
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val epoch = MutableStateFlow(0)
    private val events = MutableSharedFlow<PlaybackEvent>()

    private val nextUri = "tidal:track:1"

    private fun started(uri: String, tlid: Int = 1) =
        PlaybackEvent.TrackStarted(TlTrack(tlid, Track(uri = uri)))

    private fun ended(uri: String, tlid: Int = 1) =
        PlaybackEvent.TrackEnded(TlTrack(tlid, Track(uri = uri)))

    /** Fake get_images whose answer can change between calls, counting calls. */
    private class FakeImages {
        var answer: Map<String, String?> = emptyMap()
        var fail = false
        var calls = 0
        /** When set, each call waits in [held] until the test completes it. */
        var hold = false
        val held = mutableListOf<CompletableDeferred<Map<String, String?>>>()

        suspend fun fetch(uris: List<String>): Map<String, String?> {
            calls++
            if (hold) return CompletableDeferred<Map<String, String?>>().also { held += it }.await()
            if (fail) error("socket closed")
            return uris.associateWith { answer[it] }
        }
    }

    /** Song art shown while the stream plays: its first fetch gave the logo. */
    private suspend fun playingWithSongArt(images: FakeImages): CoverArtCache {
        val cache = warmCache(images, "http://art/logo.jpg")
        events.emit(started(streamUri))
        images.answer = mapOf(streamUri to "http://art/song.jpg")
        events.emit(PlaybackEvent.StreamTitleChanged("Artist - Song"))
        assertEquals("http://art/song.jpg", cache.images.value[streamUri])
        return cache
    }

    private fun cache(images: FakeImages) = CoverArtCache(
        fetchImages = { images.fetch(it) },
        activeServer = MutableStateFlow(server),
        serverEpoch = epoch,
        playbackEvents = events,
        scope = scope,
    )

    /** A cache that already holds [image] for the stream, as after its first load. */
    private fun warmCache(images: FakeImages, image: String): CoverArtCache {
        images.answer = mapOf(streamUri to image)
        return cache(images).also { it.requestFor(listOf(streamUri)) }
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun requestFor_fetchesOnce_thenServesFromCache() {
        val images = FakeImages()
        val cache = warmCache(images, "http://art/logo.jpg")

        cache.requestFor(listOf(streamUri))

        assertEquals("http://art/logo.jpg", cache.images.value[streamUri])
        assertEquals(1, images.calls)
    }

    @Test
    fun refresh_bypassesCache_andReplacesWithNewImage() {
        val images = FakeImages()
        val cache = warmCache(images, "http://art/song1.jpg")

        images.answer = mapOf(streamUri to "http://art/song2.jpg")
        cache.refresh(streamUri)

        assertEquals("http://art/song2.jpg", cache.images.value[streamUri])
        assertEquals(2, images.calls)
    }

    @Test
    fun refresh_keepsExistingImage_whenServerReturnsNone() {
        val images = FakeImages()
        val cache = warmCache(images, "http://art/logo.jpg")

        images.answer = emptyMap()
        cache.refresh(streamUri)

        assertEquals("http://art/logo.jpg", cache.images.value[streamUri])
    }

    @Test
    fun refresh_keepsExistingImage_whenCallFails() {
        val images = FakeImages()
        val cache = warmCache(images, "http://art/logo.jpg")

        images.fail = true
        cache.refresh(streamUri)

        assertEquals("http://art/logo.jpg", cache.images.value[streamUri])
    }

    @Test
    fun refresh_sameImage_doesNotEmitNewMap() {
        val images = FakeImages()
        val cache = warmCache(images, "http://art/logo.jpg")
        val before = cache.images.value

        cache.refresh(streamUri)

        // Same instance: no emission, so the widget/notification aren't redrawn.
        assertSame(before, cache.images.value)
    }

    @Test
    fun refresh_resolvesRelativeUriAgainstActiveServer() {
        val images = FakeImages().apply { answer = mapOf(streamUri to "/local/song.jpg") }
        val cache = cache(images)

        cache.refresh(streamUri)

        assertEquals("http://192.168.1.10:6680/local/song.jpg", cache.images.value[streamUri])
    }

    @Test
    fun titleChange_refetchesThePlayingStream() = runBlocking {
        val cache = playingWithSongArt(FakeImages())

        assertEquals("http://art/song.jpg", cache.images.value[streamUri])
    }

    @Test
    fun ended_revertsToStationLogo_withoutWaitingForTheServer() = runBlocking {
        val images = FakeImages()
        val cache = playingWithSongArt(images)

        // The next track is confirmed at once and the server doesn't answer
        // (yet): the left stream is back on its logo anyway.
        images.hold = true
        events.emit(ended(streamUri))
        events.emit(started(nextUri, tlid = 2))

        assertEquals("http://art/logo.jpg", cache.images.value[streamUri])
    }

    @Test
    fun ended_usesTheTrackItNames() = runBlocking {
        val images = FakeImages()
        val cache = warmCache(images, "http://art/logo.jpg")
        images.answer = mapOf(streamUri to "http://art/song.jpg")
        cache.refresh(streamUri)
        images.hold = true

        // No started event seen for the stream (e.g. the app connected while it
        // played): the ended event alone says which track to reset.
        events.emit(ended(streamUri))

        assertEquals("http://art/logo.jpg", cache.images.value[streamUri])
    }

    @Test
    fun lateAnswer_isAppliedToTheTrackItWasAskedFor_notTheNextOne() = runBlocking {
        val images = FakeImages()
        val cache = playingWithSongArt(images)
        images.hold = true

        // The backend's reset comes while the stream is current; the switch is
        // so fast that its answer only arrives once the next track plays.
        events.emit(PlaybackEvent.StreamTitleChanged("Station"))
        events.emit(ended(streamUri))
        events.emit(started(nextUri, tlid = 2))
        images.held.forEach { it.complete(mapOf(streamUri to "http://art/logo.jpg")) }

        assertEquals("http://art/logo.jpg", cache.images.value[streamUri])
        assertEquals(null, cache.images.value[nextUri])
    }

    @Test
    fun staleSongArtAnswer_afterLeaving_isIgnored() = runBlocking {
        val images = FakeImages()
        val cache = playingWithSongArt(images)
        images.hold = true

        // A song-art request is still in flight when the stream is left.
        events.emit(PlaybackEvent.StreamTitleChanged("Artist - Next song"))
        events.emit(ended(streamUri))
        val (songRequest, leaveRequest) = images.held
        leaveRequest.complete(mapOf(streamUri to "http://art/logo.jpg"))
        songRequest.complete(mapOf(streamUri to "http://art/song2.jpg"))

        assertEquals("http://art/logo.jpg", cache.images.value[streamUri])
    }

    @Test
    fun switchWithoutEndedEvent_revertsTheLeftStream() = runBlocking {
        val images = FakeImages()
        val cache = playingWithSongArt(images)
        images.hold = true

        events.emit(started(nextUri, tlid = 2))

        assertEquals("http://art/logo.jpg", cache.images.value[streamUri])
    }

    @Test
    fun leavingTrack_refetchesOnlyOnce() = runBlocking {
        val images = FakeImages()
        warmCache(images, "http://art/logo.jpg")
        events.emit(started(streamUri))

        events.emit(ended(streamUri))
        events.emit(started(nextUri, tlid = 2))

        // 1 initial load + 1 re-fetch on leaving; the start of the next track
        // doesn't touch the stream again.
        assertEquals(2, images.calls)
    }

    @Test
    fun serverChange_clearsCache() {
        val cache = warmCache(FakeImages(), "http://art/logo.jpg")

        epoch.value = 1

        assertEquals(emptyMap<String, String?>(), cache.images.value)
    }
}
