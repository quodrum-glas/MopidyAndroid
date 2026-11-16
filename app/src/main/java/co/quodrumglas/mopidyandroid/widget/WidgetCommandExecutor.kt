package co.quodrumglas.mopidyandroid.widget

import co.quodrumglas.mopidyandroid.data.MopidyRepository

/**
 * Maps a [WidgetAction] command to the matching repository playback call(s).
 * Shared by the Lite widget's on-demand receiver and the Live service, so both
 * widgets behave identically.
 *
 * Stateful toggles (play/pause, random, repeat) read the latest
 * [PlaybackSnapshotStore] value to decide the next state - the same semantics
 * the NowPlaying screen uses. The caller is responsible for ensuring the
 * repository is connected before invoking a command.
 */
object WidgetCommandExecutor {

    /** Execute [action]; returns true if it was a recognised transport command. */
    suspend fun execute(action: String, repository: MopidyRepository): Boolean {
        val snap = PlaybackSnapshotStore.current
        when (action) {
            WidgetAction.PREVIOUS -> repository.previous()
            WidgetAction.NEXT -> repository.next()
            WidgetAction.STOP -> repository.stop()
            WidgetAction.PLAY_PAUSE -> when (snap.state) {
                // A live stream has no meaningful pause (the buffer goes stale
                // and resume restarts anyway), so halt it instead. Streams are
                // the non-seekable tracks: durationMs == null.
                PlaybackSnapshot.STATE_PLAYING ->
                    if (snap.durationMs == null) repository.stop() else repository.pause()
                PlaybackSnapshot.STATE_PAUSED -> repository.resume()
                else -> repository.play()
            }
            WidgetAction.TOGGLE_RANDOM -> repository.setRandom(!snap.random)
            WidgetAction.CYCLE_REPEAT -> {
                // Off -> All -> One -> Off, matching the NowPlaying cycle.
                when (snap.repeatMode) {
                    "off" -> { repository.setRepeat(true); repository.setSingle(false) }
                    "all" -> { repository.setRepeat(true); repository.setSingle(true) }
                    else -> { repository.setRepeat(false); repository.setSingle(false) }
                }
            }
            else -> return false
        }
        return true
    }
}
