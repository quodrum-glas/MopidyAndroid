package co.quodrumglas.mopidyandroid.widget

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.RemoteViews
import co.quodrumglas.mopidyandroid.MainActivity
import co.quodrumglas.mopidyandroid.R

/**
 * Builds the [RemoteViews] for a playback widget from a [PlaybackSnapshot].
 * Shared by both widget providers (Live and Lite); the only per-widget
 * difference is which provider class the button PendingIntents are addressed
 * to, so each provider handles its own taps.
 */
object WidgetRenderer {

    fun build(
        context: Context,
        provider: Class<*>,
        snapshot: PlaybackSnapshot,
        coverBitmap: Bitmap?,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_playback)

        // --- Text ---
        // A missing title means nothing is playing; an empty one is a live stream
        // without an ICY title, which stays blank like on the Now Playing screen.
        val title = when {
            !snapshot.isConnected -> context.getString(R.string.widget_nothing_playing)
            snapshot.title == null -> context.getString(R.string.widget_nothing_playing)
            else -> snapshot.title
        }
        views.setTextViewText(R.id.widget_title, title)
        views.setTextViewText(R.id.widget_artist, snapshot.artist.orEmpty())

        // --- Cover ---
        if (coverBitmap != null) {
            views.setImageViewBitmap(R.id.widget_cover, coverBitmap)
        } else {
            views.setImageViewResource(R.id.widget_cover, R.drawable.ic_widget_placeholder)
        }

        // --- Play/pause icon reflects state ---
        views.setImageViewResource(
            R.id.widget_play_pause,
            if (snapshot.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
        )

        // --- Repeat icon reflects mode ---
        views.setImageViewResource(
            R.id.widget_repeat,
            if (snapshot.repeatMode == "one") R.drawable.ic_widget_repeat_one
            else R.drawable.ic_widget_repeat,
        )

        // --- Button actions ---
        views.setOnClickPendingIntent(
            R.id.widget_previous, command(context, provider, WidgetAction.PREVIOUS),
        )
        views.setOnClickPendingIntent(
            R.id.widget_play_pause, command(context, provider, WidgetAction.PLAY_PAUSE),
        )
        views.setOnClickPendingIntent(
            R.id.widget_stop, command(context, provider, WidgetAction.STOP),
        )
        views.setOnClickPendingIntent(
            R.id.widget_next, command(context, provider, WidgetAction.NEXT),
        )
        views.setOnClickPendingIntent(
            R.id.widget_random, command(context, provider, WidgetAction.TOGGLE_RANDOM),
        )
        views.setOnClickPendingIntent(
            R.id.widget_repeat, command(context, provider, WidgetAction.CYCLE_REPEAT),
        )

        // Tapping the cover/title opens the app.
        views.setOnClickPendingIntent(R.id.widget_cover, openApp(context))
        views.setOnClickPendingIntent(R.id.widget_title, openApp(context))

        return views
    }

    /** A PendingIntent broadcast to [provider] carrying a transport [action]. */
    private fun command(context: Context, provider: Class<*>, action: String): PendingIntent {
        val intent = Intent(context, provider).apply {
            this.action = action
            component = ComponentName(context, provider)
        }
        return PendingIntent.getBroadcast(
            context,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openApp(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
