package co.quodrumglas.mopidyandroid.data

import co.quodrumglas.mopidyandroid.data.settings.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The fake get_images never really suspends, so on [Dispatchers.Unconfined]
 * every launch inside the cache runs to completion before the call returns:
 * no test scheduler needed, and state can be asserted right away.
 */
class CoverArtCacheTest {

    private val streamUri = "tunein:station:s123"
    private val server = Server(host = "192.168.1.10", port = 6680)
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val epoch = MutableStateFlow(0)

    /** Fake get_images whose answer can change between calls, counting calls. */
    private class FakeImages {
        var answer: Map<String, String?> = emptyMap()
        var fail = false
        var calls = 0
        fun fetch(uris: List<String>): Map<String, String?> {
            calls++
            if (fail) error("socket closed")
            return uris.associateWith { answer[it] }
        }
    }

    private fun cache(images: FakeImages) = CoverArtCache(
        fetchImages = { images.fetch(it) },
        activeServer = MutableStateFlow(server),
        serverEpoch = epoch,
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
    fun serverChange_clearsCache() {
        val cache = warmCache(FakeImages(), "http://art/logo.jpg")

        epoch.value = 1

        assertEquals(emptyMap<String, String?>(), cache.images.value)
    }
}
