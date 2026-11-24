package co.quodrumglas.mopidyandroid.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import co.quodrumglas.mopidyandroid.data.model.Ref
import co.quodrumglas.mopidyandroid.data.model.Track

/**
 * One titled group of rows in a browse list. Most screens have a single
 * section; Search shows three (artists, albums, tracks). [iconFor] resolves the
 * leading glyph for a navigable (non-track) ref in this section, letting Search
 * force Person/Album icons while a plain directory list defaults to [navIconFor].
 */
data class BrowseSection(
    val header: String? = null,
    val refs: List<Ref> = emptyList(),
    val iconFor: (Ref) -> ImageVector = { navIconFor(it.type) },
)

/**
 * The full description of what a browse screen should show and do, built by each
 * tab's view model from its own UiState and rendered by the generic
 * BrowseScreen. The three tabs differ only in how they fill this in:
 *
 *  - navigation depth (Library is N-level, Search/Playlists are one level),
 *  - which sections the current level contains,
 *  - which actions are available (a null action hides its swipe button; only
 *    Playlists supplies [onRemoveTrack] / [onDeleteNav]).
 *
 * A row is rendered as a track row when its [Ref.type] is "track", otherwise as
 * a navigable NavRow.
 */
data class BrowseConfig(
    // --- current level content / status ---
    val sections: List<BrowseSection> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null,
    val emptyText: String = "Nothing here",
    // Resolved track details / cover art for the visible rows.
    val trackDetails: Map<String, Track> = emptyMap(),
    val coverArt: Map<String, String?> = emptyMap(),

    // --- header (shown when not at the root level) ---
    val title: String? = null,
    val canGoUp: Boolean = false,
    val onUp: () -> Unit = {},
    // When true the header is shown even at the root (with the back button
    // disabled) - Library's always-present folder header. Others show the
    // header only once drilled in.
    val alwaysShowHeader: Boolean = false,
    // Pull-to-refresh for the current level; null disables it.
    val onRefresh: (() -> Unit)? = null,
    // Append / replace the current level's tracks, when it has any.
    val onAppendAll: (() -> Unit)? = null,
    val onReplaceAll: (() -> Unit)? = null,
    // Extra buttons at the right end of the header (Playlists' source filter).
    val headerActions: @Composable () -> Unit = {},

    // --- row interactions ---
    val onEnter: (Ref) -> Unit = {},
    val onTapTrack: (Ref) -> Unit = {},
    val onPlayNow: (Ref) -> Unit = {},
    val onPlayNext: (Ref) -> Unit = {},
    val onAddToPlaylist: (Ref) -> Unit = {},
    val onShowInfo: (Ref) -> Unit = {},
    // Optional swipe actions on navigable rows (Playlists' playlist rows).
    // A null callback hides its button; with none set the row is a plain tap row.
    val onAddNavToQueue: ((Ref) -> Unit)? = null,
    val onReplaceQueueWithNav: ((Ref) -> Unit)? = null,
    val onDeleteNav: ((Ref) -> Unit)? = null,
    // Remove a track from its container; only Playlists supplies it.
    val onRemoveTrack: ((Ref) -> Unit)? = null,

    // Lazy resolve request for the currently visible track uris.
    val requestVisible: (List<String>) -> Unit = {},
)
