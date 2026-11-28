package co.quodrumglas.mopidyandroid.ui.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AllOut
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CommentBank
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FormatLineSpacing
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonPin
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.data.ConnectionState
import co.quodrumglas.mopidyandroid.data.model.PlaybackState
import co.quodrumglas.mopidyandroid.data.settings.ListDensity
import co.quodrumglas.mopidyandroid.ui.nowplaying.NowPlayingViewModel
import co.quodrumglas.mopidyandroid.ui.nowplaying.nowPlayingLines
import coil3.compose.AsyncImage

/**
 * The four views the browse screen can show, chosen via the bottom icon menu.
 */
enum class BrowseTab { SEARCH, LIBRARY, PLAYLISTS, SETTINGS }

/**
 * A field a search row can match, covering every field core.library.search
 * accepts, apart from the URI and MusicBrainz ID fields, which are left out.
 */
enum class SearchScope(
    val label: String,
    /** The Mopidy core.library.search query field this scope maps to. */
    val field: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    ALL("All", "any", Icons.Filled.AllOut),
    TRACK("Track", "track_name", Icons.Filled.Audiotrack),
    ARTIST("Artist", "artist", Icons.Filled.Person),
    ALBUM("Album", "album", Icons.Filled.Album),
    ALBUM_ARTIST("Album artist", "albumartist", Icons.Filled.PersonPin),
    COMPOSER("Composer", "composer", Icons.Filled.Edit),
    PERFORMER("Performer", "performer", Icons.Filled.PersonSearch),
    GENRE("Genre", "genre", Icons.Filled.Hearing),
    DATE("Date", "date", Icons.Filled.CalendarMonth),
    COMMENT("Comment", "comment", Icons.Filled.CommentBank),
    TRACK_NO("Track number", "track_no", Icons.Filled.Numbers),
    DISC_NO("Disc number", "disc_no", Icons.Filled.Numbers),
}

/** One row of the search form: a field and the text to match in it. */
data class SearchRow(val scope: SearchScope = SearchScope.ALL, val text: String = "")

/** Keeps the search rows across tab switches and process death. */
private val SearchRowsSaver = listSaver<List<SearchRow>, String>(
    save = { rows -> rows.flatMap { listOf(it.scope.name, it.text) } },
    restore = { flat ->
        flat.chunked(2).map { (scope, text) ->
            SearchRow(SearchScope.entries.firstOrNull { it.name == scope } ?: SearchScope.ALL, text)
        }.ifEmpty { listOf(SearchRow()) }
    },
)

/**
 * The Browse screen: reached by swiping DOWN from Now Playing. It renders full
 * screen behind Now Playing and is revealed as Now Playing slides away. Tap the
 * mini-player bar ([onReturn]) to return.
 *
 * Layout (top to bottom):
 *   Middle: the selected view (Search / Library / Playlists / Settings).
 *   Bottom menu: 4 icon selectors (Search | Library | Playlists | Settings).
 *   Mini-player bar: compact now-playing row, flush at the very bottom.
 */
@Composable
fun BrowseScreen(
    onSettings: () -> Unit,
    onReturn: () -> Unit,
    modifier: Modifier = Modifier,
    // Vertical drag on the bottom bars (menu + player) to pull Now Playing back
    // up from Browse. deltaPx is the raw finger delta (negative = upward);
    // onRevealDragStopped carries the release velocity. No-ops by default.
    onRevealDrag: (Float) -> Unit = {},
    onRevealDragStopped: (Float) -> Unit = {},
    nowPlayingViewModel: NowPlayingViewModel = viewModel(),
) {
    var selectedTab by rememberSaveable { mutableStateOf(BrowseTab.LIBRARY) }
    var searchRows by rememberSaveable(stateSaver = SearchRowsSaver) {
        mutableStateOf(listOf(SearchRow()))
    }
    // Bumped when the already-active tab's icon is tapped, telling that tab's
    // content to reset to its root. Kept per-tab so switching tabs is untouched.
    var libraryReset by rememberSaveable { mutableStateOf(0) }
    var playlistsReset by rememberSaveable { mutableStateOf(0) }
    val nowPlaying by nowPlayingViewModel.uiState.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // --- Middle: the selected view ---
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            when (selectedTab) {
                BrowseTab.SEARCH -> SearchView(
                    rows = searchRows,
                    onRowsChange = { searchRows = it },
                    modifier = Modifier.fillMaxSize(),
                )
                BrowseTab.LIBRARY -> LibraryContent(
                    resetSignal = libraryReset,
                    modifier = Modifier.fillMaxSize(),
                )
                BrowseTab.PLAYLISTS -> PlaylistsContent(
                    resetSignal = playlistsReset,
                    modifier = Modifier.fillMaxSize(),
                )
                BrowseTab.SETTINGS -> SettingsView(
                    onServers = onSettings,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // --- Bottom bars (menu + player) double as a drag handle: a vertical
        // drag here pulls Now Playing back up from Browse, without touching the
        // scrolling list above. ---
        Column(
            modifier = Modifier.draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta -> onRevealDrag(delta) },
                onDragStopped = { velocity -> onRevealDragStopped(velocity) },
            ),
        ) {
            // --- Bottom 4-icon menu: Search | Library | Playlists | Settings ---
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val selColor = MaterialTheme.colorScheme.primary
                val unselColor = MaterialTheme.colorScheme.onSurfaceVariant
                fun tint(tab: BrowseTab) = if (selectedTab == tab) selColor else unselColor

                IconButton(onClick = {
                    // Re-tap the active Search tab: clear the form back to root.
                    if (selectedTab == BrowseTab.SEARCH) {
                        searchRows = listOf(SearchRow())
                    } else {
                        selectedTab = BrowseTab.SEARCH
                    }
                }) {
                    Icon(Icons.Filled.Search, "Search", tint = tint(BrowseTab.SEARCH))
                }
                IconButton(onClick = {
                    if (selectedTab == BrowseTab.LIBRARY) libraryReset++ else selectedTab = BrowseTab.LIBRARY
                }) {
                    Icon(Icons.Filled.LibraryMusic, "Library", tint = tint(BrowseTab.LIBRARY))
                }
                IconButton(onClick = {
                    if (selectedTab == BrowseTab.PLAYLISTS) playlistsReset++ else selectedTab = BrowseTab.PLAYLISTS
                }) {
                    Icon(
                        Icons.AutoMirrored.Filled.QueueMusic,
                        "Playlists",
                        tint = tint(BrowseTab.PLAYLISTS),
                    )
                }
                IconButton(onClick = { selectedTab = BrowseTab.SETTINGS }) {
                    Icon(Icons.Filled.Settings, "Settings", tint = tint(BrowseTab.SETTINGS))
                }
            }

            // --- Persistent now-playing bar, flush at the very bottom ---
            // Reuses the queue-row look (thumbnail + title/artist) but shows
            // play/pause and next as plain tappable icons. Tap the bar to return.
            NowPlayingBar(
                tlTrack = nowPlaying.tlTrack,
                streamTitle = nowPlaying.streamTitle,
                coverArtUrl = nowPlaying.coverArtUrl,
                isPlaying = nowPlaying.playbackState == PlaybackState.PLAYING,
                onPlayPause = nowPlayingViewModel::onPlayPause,
                onNext = nowPlayingViewModel::onNext,
                onTapBar = onReturn,
            )
        }
    }
}

/**
 * The Search view: one search pill per row at the top, each with its own field
 * dropdown. Rows are combined into one query (all must match). The first row
 * also holds the add-row and source-filter buttons. Results are below.
 */
@Composable
private fun SearchView(
    rows: List<SearchRow>,
    onRowsChange: (List<SearchRow>) -> Unit,
    modifier: Modifier = Modifier,
    searchViewModel: SearchViewModel = viewModel(),
) {
    var schemeMenuOpen by remember { mutableStateOf(false) }
    val availableSchemes by searchViewModel.availableSchemes.collectAsStateWithLifecycle()
    val selectedSchemes by searchViewModel.selectedSchemes.collectAsStateWithLifecycle()
    // null means every backend; the menu shows that as all boxes ticked.
    val checkedSchemes = selectedSchemes ?: availableSchemes.toSet()
    LaunchedEffect(Unit) { searchViewModel.loadSchemes() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Callbacks below can be remembered across compositions, so they read the
    // rows through this holder instead of capturing a possibly stale list.
    val currentRows by rememberUpdatedState(rows)
    val submit: () -> Unit = {
        val now = currentRows
        if (now.any { it.text.isNotBlank() }) {
            searchViewModel.search(now.map { it.scope.field to it.text })
            keyboard?.hide()
        }
    }
    Column(modifier = modifier) {
        rows.forEachIndexed { index, row ->
            key(index) {
                SearchRowPill(
                    row = row,
                    isFirst = index == 0,
                    isLast = index == rows.lastIndex,
                    onRowChange = { changed ->
                        onRowsChange(currentRows.mapIndexed { i, r -> if (i == index) changed else r })
                    },
                    onSubmit = submit,
                    trailing = {
                        if (index == 0) {
                            IconButton(onClick = { onRowsChange(currentRows + SearchRow()) }) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = "Add search row",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box {
                                IconButton(onClick = {
                                    searchViewModel.loadSchemes()
                                    schemeMenuOpen = true
                                }) {
                                    Icon(
                                        imageVector = Icons.Filled.FilterList,
                                        contentDescription = "Search sources",
                                        tint = if (selectedSchemes != null) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                DropdownMenu(
                                    expanded = schemeMenuOpen,
                                    onDismissRequest = { schemeMenuOpen = false },
                                ) {
                                    if (availableSchemes.isEmpty()) {
                                        DropdownMenuItem(
                                            text = { Text("No sources available") },
                                            onClick = { schemeMenuOpen = false },
                                            enabled = false,
                                        )
                                    }
                                    availableSchemes.forEach { scheme ->
                                        val checked = scheme in checkedSchemes
                                        DropdownMenuItem(
                                            leadingIcon = {
                                                Checkbox(checked = checked, onCheckedChange = null)
                                            },
                                            text = { Text(scheme) },
                                            onClick = {
                                                val next =
                                                    if (checked) checkedSchemes - scheme else checkedSchemes + scheme
                                                // Unticking everything would search nothing; keep at least one.
                                                if (next.isNotEmpty()) searchViewModel.setSelectedSchemes(next)
                                            },
                                        )
                                    }
                                }
                            }
                        } else {
                            IconButton(onClick = {
                                onRowsChange(currentRows.filterIndexed { i, _ -> i != index })
                            }) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Remove search row",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                )
            }
        }
        // Results area.
        SearchResultsContent(
            viewModel = searchViewModel,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * One rounded search pill: the field dropdown on the left, the text input, and
 * [trailing] buttons on the right. Rows sit 4.dp apart; the first and last keep
 * 12.dp towards the screen edge and the results.
 */
@Composable
private fun SearchRowPill(
    row: SearchRow,
    isFirst: Boolean,
    isLast: Boolean,
    onRowChange: (SearchRow) -> Unit,
    onSubmit: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    var scopeMenuOpen by remember { mutableStateOf(false) }
    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = if (isFirst) 12.dp else 0.dp,
                bottom = if (isLast) 12.dp else 4.dp,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                IconButton(onClick = { scopeMenuOpen = true }) {
                    Icon(
                        imageVector = row.scope.icon,
                        contentDescription = "Search scope: ${row.scope.label}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = scopeMenuOpen,
                    onDismissRequest = { scopeMenuOpen = false },
                ) {
                    SearchScope.entries.forEach { s ->
                        val tint =
                            if (s == row.scope) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(s.icon, contentDescription = null, tint = tint)
                            },
                            text = { Text(s.label, color = tint) },
                            onClick = {
                                onRowChange(row.copy(scope = s))
                                scopeMenuOpen = false
                            },
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (row.text.isEmpty()) {
                    Text(
                        text = if (row.scope == SearchScope.ALL) "Search" else row.scope.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = row.text,
                    onValueChange = { onRowChange(row.copy(text = it)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    // Any IME action submits: some keyboards send Done, Go or
                    // Enter instead of Search.
                    keyboardActions = KeyboardActions(onAny = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            trailing()
        }
    }
}

/**
 * The Settings view: a simple menu. Servers opens the server list; Request
 * timeout picks how long a single request waits (for slow servers / heavy
 * data), matching mopidy-mobile.
 */
@Composable
private fun SettingsView(
    onServers: () -> Unit,
    modifier: Modifier = Modifier,
    settingsViewModel: SettingsViewModel = viewModel(),
) {
    val timeoutMs by settingsViewModel.requestTimeoutMs.collectAsStateWithLifecycle()
    var timeoutMenuOpen by remember { mutableStateOf(false) }
    val density by settingsViewModel.listDensity.collectAsStateWithLifecycle()
    var densityMenuOpen by remember { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as MopidyApp
    val connectionState by app.mopidyClient.connectionState.collectAsStateWithLifecycle()
    val isConnected = connectionState is ConnectionState.Connected

    Column(modifier = modifier) {
        // When connected, a first row shows the status + a Disconnect action.
        if (isConnected) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudDone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(16.dp))
                Text(
                    text = "Connected",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Filled.LinkOff,
                    contentDescription = "Disconnect",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.clickable { app.mopidyClient.disconnect() },
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onServers)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Dns,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = "Servers",
                style = MaterialTheme.typography.bodyLarge,
            )
        }

        // Request timeout row with a dropdown of the standard options.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { timeoutMenuOpen = true }
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Timer,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = "Request timeout",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            // Value on the right; the dropdown anchors here so it opens next
            // to the value rather than at the row's left edge.
            Box {
                Text(
                    text = "${timeoutMs / 1000}s",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DropdownMenu(
                    expanded = timeoutMenuOpen,
                    onDismissRequest = { timeoutMenuOpen = false },
                ) {
                    SettingsViewModel.TIMEOUT_OPTIONS_MS.forEach { option ->
                        val selected = option == timeoutMs
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "${option / 1000} seconds",
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            },
                            onClick = {
                                settingsViewModel.setRequestTimeoutMs(option)
                                timeoutMenuOpen = false
                            },
                        )
                    }
                }
            }
        }

        // List density row with a dropdown of XS..XXL.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { densityMenuOpen = true }
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.FormatLineSpacing,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = "List density",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Box {
                Text(
                    text = density.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DropdownMenu(
                    expanded = densityMenuOpen,
                    onDismissRequest = { densityMenuOpen = false },
                ) {
                    ListDensity.entries.forEach { option ->
                        val selected = option == density
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = option.label,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            },
                            onClick = {
                                settingsViewModel.setListDensity(option)
                                densityMenuOpen = false
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * A compact now-playing bar in the queue-row visual style: a small cover-art
 * thumbnail at the start, then title + artist, with play/pause and next as
 * plain tappable icons on the right (in place of the duration a queue row
 * shows). Driven by the shared [NowPlayingViewModel] so it stays in sync with
 * the full Now Playing screen.
 */
@Composable
private fun NowPlayingBar(
    tlTrack: co.quodrumglas.mopidyandroid.data.model.TlTrack?,
    streamTitle: String?,
    coverArtUrl: String?,
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onTapBar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = tlTrack?.track
    // Two lines from the shared rule: line 1, then lines 2 and 3 joined.
    val lines = track.nowPlayingLines(streamTitle)
    val title = if (lines.nothingPlaying) {
        stringResource(co.quodrumglas.mopidyandroid.R.string.widget_nothing_playing)
    } else {
        lines.first
    }
    val artist = lines.secondary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onTapBar)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Leading cover-art thumbnail ("picon"), like a queue row.
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (coverArtUrl != null) {
                AsyncImage(
                    model = coverArtUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (artist.isNotBlank()) {
                Text(
                    text = artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Play/pause and next as plain icons (not buttons) on the trailing end.
        IconButton(onClick = onPlayPause) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
            )
        }
        IconButton(onClick = onNext) {
            Icon(
                imageVector = Icons.Filled.SkipNext,
                contentDescription = "Next",
            )
        }
    }
}
