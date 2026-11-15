package co.quodrumglas.mopidyandroid

import android.app.Application
import co.quodrumglas.mopidyandroid.data.CoverArtCache
import co.quodrumglas.mopidyandroid.data.MopidyClient
import co.quodrumglas.mopidyandroid.data.MopidyRepository
import co.quodrumglas.mopidyandroid.data.PlaybackActions
import co.quodrumglas.mopidyandroid.data.TrackDetailsCache
import co.quodrumglas.mopidyandroid.data.settings.ServerSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * Application-scoped singletons.
 *
 * Backend analogy: this is our tiny "dependency container". There must be
 * exactly ONE [MopidyClient] (one WebSocket) for the whole app, so it lives
 * here, tied to the process lifetime, and every screen's ViewModel reads it
 * from here. For a larger app we'd use a DI framework (Hilt); manual wiring is
 * perfectly fine at this size and keeps the single-socket rule obvious.
 */
class MopidyApp : Application() {

    /** The one and only WebSocket client, shared by all screens. */
    val mopidyClient: MopidyClient by lazy { MopidyClient() }

    /** Typed playback API over the shared client. */
    val repository: MopidyRepository by lazy { MopidyRepository(mopidyClient) }

    /** Persisted server connection settings. */
    val settingsRepository: ServerSettingsRepository by lazy {
        ServerSettingsRepository(this)
    }

    /** App-wide cover-art cache (batched fetch, shared across all screens). */
    val coverArtCache: CoverArtCache by lazy {
        CoverArtCache(repository, settingsRepository)
    }

    /** App-wide full-track-details cache (batched lookup, shared). */
    val trackDetailsCache: TrackDetailsCache by lazy {
        TrackDetailsCache(repository)
    }

    /** Shared track/queue/playlist actions. */
    val playbackActions: PlaybackActions by lazy {
        PlaybackActions(repository)
    }

    /** App-lifetime scope for wiring settings into singletons. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // Keep the client's per-call request timeout in sync with the user's
        // persisted setting (drop-detection stays on the keepalive ping).
        settingsRepository.requestTimeoutMs
            .onEach { mopidyClient.requestTimeoutMs = it }
            .launchIn(appScope)
    }
}
