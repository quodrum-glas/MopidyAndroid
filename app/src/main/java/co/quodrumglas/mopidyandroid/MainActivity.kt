package co.quodrumglas.mopidyandroid

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import co.quodrumglas.mopidyandroid.data.ConnectionState
import co.quodrumglas.mopidyandroid.widget.PlaybackService
import co.quodrumglas.mopidyandroid.ui.browse.BrowseScreen
import co.quodrumglas.mopidyandroid.ui.nowplaying.NowPlayingScreen
import co.quodrumglas.mopidyandroid.ui.queue.QueueScreen
import co.quodrumglas.mopidyandroid.ui.servers.ServerListScreen
import co.quodrumglas.mopidyandroid.ui.theme.MopidyAndroidTheme

class MainActivity : ComponentActivity() {

    /**
     * Handler installed by the Now Playing screen to receive hardware
     * volume-key presses. The param is `isUp` (true for VOLUME_UP), and the
     * return value says whether the press was consumed (drove the server
     * volume). When null (no screen registered) or returning false (e.g. the
     * server has no mixer), we fall through to the phone's normal volume.
     *
     * Backend analogy: a request interceptor the active screen registers while
     * mounted and unregisters on teardown, so key events route to whoever can
     * actually handle them.
     */
    var onVolumeKey: ((isUp: Boolean) -> Boolean)? = null

    /**
     * Launcher for the local-network runtime permission. Android 17
     * (targetSdk 37+) blocks LAN access by default; the Mopidy server is on
     * the LAN, so we request it on launch. The result isn't acted on here -
     * the existing connect/reconnect flow surfaces a failure if denied.
     */
    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op */ }

    /**
     * Launcher for the Android 13+ POST_NOTIFICATIONS runtime permission. The
     * OS media card is a MediaStyle notification, so without this grant the
     * card is invisible on API 33+. The result isn't acted on: the
     * MediaSession (and thus the service) still runs, the notification is just
     * suppressed until the user grants it.
     */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        maybeRequestLocalNetworkPermission()
        maybeRequestNotificationPermission()
        enableEdgeToEdge()
        setContent {
            MopidyAndroidTheme {
                // Minimal navigation: a single boolean toggled when a server
                // connection succeeds. The app starts on the server list; once
                // connected we show Now Playing. rememberSaveable keeps the
                // choice across config changes (e.g. rotation). A nav library
                // is overkill for two screens; we'll add one when it grows.
                var showNowPlaying by rememberSaveable { mutableStateOf(false) }
                // Whether the server list is shown as a dismissible overlay on
                // top of the connected UI (opened from Browse > Settings >
                // Servers). Distinct from showNowPlaying so it has a back path.
                var showServers by rememberSaveable { mutableStateOf(false) }

                // Central navigation rule tied to the shared socket:
                //   Connected      -> show the connected UI (Now Playing).
                //   anything else  -> fall back to the server list.
                // Making "Connected -> Now Playing" automatic means a warm
                // return or a successful auto-reconnect on launch lands on Now
                // Playing without bouncing through the server list. The server
                // list's own onConnected still works but is now redundant.
                val connectionState by (application as MopidyApp)
                    .mopidyClient.connectionState
                    .collectAsStateWithLifecycle()
                LaunchedEffect(connectionState) {
                    when (connectionState) {
                        is ConnectionState.Connected -> {
                            showNowPlaying = true
                            // Bring up the OS media card (MediaSession +
                            // MediaStyle notification), decoupled from any
                            // widget: while the app has a live connection, the
                            // foreground service owns the controls.
                            PlaybackService.start(this@MainActivity)
                        }
                        // While auto-reconnecting after a drop, keep showing the
                        // connected UI (it'll resync on reconnect) instead of
                        // bouncing to the server list. Leave the service running
                        // so the card persists across the drop. The client no
                        // longer emits a transient Error before reconnecting, so
                        // a blip never reaches the terminal branch below.
                        is ConnectionState.Reconnecting,
                        is ConnectionState.Connecting,
                        -> Unit
                        // Terminal: fall back to the server list. On a clean
                        // Disconnected (user left/stopped) tear the media card
                        // down. On Error (the client gave up reconnecting) keep
                        // the service running so it can show the disconnected
                        // card with Close / Reconnect - the user dismisses it
                        // via that card's Close action, not from here.
                        is ConnectionState.Disconnected -> {
                            showNowPlaying = false
                            showServers = false
                            PlaybackService.stop(this@MainActivity)
                        }
                        is ConnectionState.Error -> {
                            showNowPlaying = false
                            showServers = false
                        }
                    }
                }

                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    if (showNowPlaying) {
                        // Connected UI as nested pagers, all sharing the same
                        // "swipe between pages" feel:
                        //   Horizontal: Queue (0) <-> Now Playing (1)
                        //   Vertical (only on the Now Playing page):
                        //     Browse (0, above) <-> Now Playing (1)
                        // So from Now Playing: swipe right -> Queue, swipe down
                        // -> Browse. Queue itself has no vertical pager, so you
                        // can't open Browse from it.
                        val horizontalPager = rememberPagerState(
                            initialPage = 1,
                            pageCount = { 2 },
                        )
                        val horizontalScope = rememberCoroutineScope()

                        // Browse vertical-reveal state, hoisted here so the
                        // horizontal pager can disable its own swipe while
                        // Browse is open (otherwise a horizontal swipe on
                        // Browse would still page to Queue underneath).
                        // reveal: 0 = Now Playing shown, 1 = Browse revealed.
                        val reveal = remember { Animatable(0f) }
                        val revealScope = rememberCoroutineScope()
                        var containerHeightPx by remember { mutableFloatStateOf(1f) }
                        fun settleReveal(open: Boolean) {
                            revealScope.launch { reveal.animateTo(if (open) 1f else 0f) }
                        }
                        val browseOpen = reveal.value > 0.01f

                        // System back on the server overlay closes it first.
                        BackHandler(enabled = showServers) { showServers = false }
                        // System back on the Queue page returns to Now Playing
                        // (only when the server overlay isn't up).
                        BackHandler(
                            enabled = !showServers && horizontalPager.currentPage == 0,
                        ) {
                            horizontalScope.launch {
                                horizontalPager.animateScrollToPage(1)
                            }
                        }
                        HorizontalPager(
                            state = horizontalPager,
                            // Disable left/right paging while Browse is open so
                            // horizontal gestures there drive the row reveals,
                            // not Queue<->Now Playing navigation.
                            userScrollEnabled = !browseOpen,
                            modifier = Modifier.padding(innerPadding),
                        ) { page ->
                            when (page) {
                                0 -> QueueScreen(
                                    onBack = {
                                        horizontalScope.launch {
                                            horizontalPager.animateScrollToPage(1)
                                        }
                                    },
                                )
                                else -> {
                                    // Vertical reveal (not a pager, so we can
                                    // close by TAP rather than swipe-up). The
                                    // reveal state is hoisted above the pager
                                    // (so paging can be disabled while open).
                                    // Browse is drawn full-screen behind; Now
                                    // Playing is on top and slides DOWN by
                                    // reveal*height to expose it.

                                    // System back closes the revealed Browse
                                    // (back to Now Playing), unless the server
                                    // overlay is up (it handles back first).
                                    BackHandler(
                                        enabled = !showServers && reveal.value > 0.01f,
                                    ) {
                                        settleReveal(open = false)
                                    }

                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .onSizeChanged {
                                                containerHeightPx =
                                                    it.height.toFloat().coerceAtLeast(1f)
                                            },
                                    ) {
                                        // Browse sits behind, pinned (revealed).
                                        BrowseScreen(
                                            onSettings = { showServers = true },
                                            onReturn = { settleReveal(open = false) },
                                            // Dragging the bottom bars vertically
                                            // drives the same reveal: an upward
                                            // drag (negative delta) lowers reveal,
                                            // pulling Now Playing back up.
                                            onRevealDrag = { delta ->
                                                revealScope.launch {
                                                    val next = (
                                                        reveal.value +
                                                            (delta * 1.8f) / containerHeightPx
                                                        ).coerceIn(0f, 1f)
                                                    reveal.snapTo(next)
                                                }
                                            },
                                            onRevealDragStopped = { velocity ->
                                                // Close (pull Now Playing up) on a
                                                // modest upward drag or an upward
                                                // fling; else stay on Browse.
                                                val flingUp = velocity < -800f
                                                settleReveal(
                                                    open = reveal.value >= 0.75f && !flingUp,
                                                )
                                            },
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .zIndex(0f),
                                        )

                                        // Now Playing on top, slides down to
                                        // reveal Browse. A vertical drag opens;
                                        // we snap open/closed on release at the
                                        // halfway point.
                                        NowPlayingScreen(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .zIndex(1f)
                                                .graphicsLayer {
                                                    translationY =
                                                        reveal.value * containerHeightPx
                                                }
                                                .draggable(
                                                    orientation = Orientation.Vertical,
                                                    state = rememberDraggableState { delta ->
                                                        revealScope.launch {
                                                            // Amplify finger travel so a partial
                                                            // swipe already reveals a lot (less
                                                            // "sticky" than needing a full-screen
                                                            // drag).
                                                            val next = (
                                                                reveal.value +
                                                                    (delta * 1.8f) / containerHeightPx
                                                                ).coerceIn(0f, 1f)
                                                            reveal.snapTo(next)
                                                        }
                                                    },
                                                    onDragStopped = { velocity ->
                                                        // Open on a modest drag (25%) OR a
                                                        // downward fling, so a quick swipe
                                                        // commits even if it didn't travel far.
                                                        val fling = velocity > 800f
                                                        settleReveal(
                                                            open = reveal.value >= 0.25f || fling,
                                                        )
                                                    },
                                                ),
                                        )
                                    }
                                }
                            }
                        }

                        // Server list as a dismissible full-screen overlay
                        // (Browse > Settings > Servers). It has a back arrow so
                        // you can return to the connected UI without
                        // disconnecting. Connecting to a (different) server
                        // also closes it.
                        if (showServers) {
                            // Its own Scaffold handles insets; don't pass
                            // innerPadding or the status-bar inset is doubled.
                            ServerListScreen(
                                onConnected = { showServers = false },
                                onBack = { showServers = false },
                            )
                        }

                        // Transient "Reconnecting\u2026" banner shown over the
                        // connected UI while the socket auto-reconnects after a
                        // drop (we deliberately stay on this UI, not the server
                        // list). A full-screen Box lets us pin it to the top
                        // without reflowing the pager underneath.
                        if (connectionState is ConnectionState.Reconnecting) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding),
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(
                                            horizontal = 16.dp,
                                            vertical = 8.dp,
                                        ),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                        Text(
                                            text = "Reconnecting\u2026",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // ServerListScreen hosts its own Scaffold (top bar +
                        // FAB), so it handles its own insets; don't double-pad.
                        ServerListScreen(
                            onConnected = { showNowPlaying = true },
                            onExit = { this@MainActivity.finish() },
                        )
                    }
                }
            }
        }
    }

    // Intercept the hardware volume keys. We only act if a screen (Now Playing)
    // registered a handler AND that handler consumed the press; otherwise we
    // defer to super, which performs the phone's normal volume change. We key
    // off onKeyDown (repeats fire here too, so holding the key ramps).
    /**
     * On Android 17 (API 37+), LAN access is gated behind the
     * ACCESS_LOCAL_NETWORK runtime permission. Request it once on launch if
     * not already granted. On older OS this permission doesn't exist and LAN
     * access is implicit, so we skip it. Referenced by string since the
     * Manifest constant may be absent from the compile SDK.
     */
    private fun maybeRequestLocalNetworkPermission() {
        if (Build.VERSION.SDK_INT < 37) return
        val perm = "android.permission.ACCESS_LOCAL_NETWORK"
        val granted = ContextCompat.checkSelfPermission(this, perm) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) localNetworkPermissionLauncher.launch(perm)
    }

    /**
     * Request POST_NOTIFICATIONS (Android 13+) so the OS media card's
     * MediaStyle notification is visible. Harmless/no-op on older OS where the
     * permission doesn't exist. Requested once on launch; denial only hides the
     * notification, the MediaSession still works.
     */
    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val isUp = keyCode == KeyEvent.KEYCODE_VOLUME_UP
        val isDown = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (isUp || isDown) {
            if (onVolumeKey?.invoke(isUp) == true) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // Swallow the matching key-up so the system doesn't show its own volume UI
    // or toggle ringer state when we consumed the key-down. If no handler is
    // registered we defer to super as usual.
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val isVolumeKey = keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (isVolumeKey && onVolumeKey != null) return true
        return super.onKeyUp(keyCode, event)
    }
}
