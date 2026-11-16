package co.quodrumglas.mopidyandroid.widget

/**
 * The six transport commands both widgets expose, plus a refresh. Used as
 * intent actions routed to the Lite widget's receiver or the Live service.
 * Namespaced to avoid colliding with system/broadcast actions.
 */
object WidgetAction {
    private const val PREFIX = "co.quodrumglas.mopidyandroid.widget.action."

    const val PREVIOUS = PREFIX + "PREVIOUS"
    const val PLAY_PAUSE = PREFIX + "PLAY_PAUSE"
    const val STOP = PREFIX + "STOP"
    const val NEXT = PREFIX + "NEXT"
    const val TOGGLE_RANDOM = PREFIX + "TOGGLE_RANDOM"
    const val CYCLE_REPEAT = PREFIX + "CYCLE_REPEAT"

    /** Re-read state from the server and re-render the widget. */
    const val REFRESH = PREFIX + "REFRESH"

    /** Dismiss the disconnected OS media card and stop the service. */
    const val CLOSE = PREFIX + "CLOSE"

    /** Reconnect to the active server from the disconnected OS media card. */
    const val RECONNECT = PREFIX + "RECONNECT"

    /** All the transport commands (excludes REFRESH), for validation. */
    val COMMANDS = setOf(
        PREVIOUS, PLAY_PAUSE, STOP, NEXT, TOGGLE_RANDOM, CYCLE_REPEAT,
    )
}
