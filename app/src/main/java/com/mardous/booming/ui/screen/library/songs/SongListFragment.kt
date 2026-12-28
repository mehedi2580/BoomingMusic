/*
 * Copyright (c) 2024 Christians Martínez Alvarado
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.mardous.booming.ui.screen.library.songs

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.edit
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import com.mardous.booming.R
import com.mardous.booming.core.model.GridViewType
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.sort.SongSortMode
import com.mardous.booming.data.model.Song
import com.mardous.booming.extensions.dp
import com.mardous.booming.extensions.launchAndRepeatWithViewLifecycle
import com.mardous.booming.ui.ISongCallback
import com.mardous.booming.ui.adapters.song.SongAdapter
import com.mardous.booming.ui.component.base.AbsRecyclerViewCustomGridSizeFragment
import com.mardous.booming.ui.component.menu.onSongMenu
import com.mardous.booming.ui.component.menu.onSongsMenu
import com.mardous.booming.ui.screen.library.ReloadType
import com.mardous.booming.util.Preferences
import kotlinx.coroutines.flow.combine

/**
 * @author Christians M. A. (mardous)
 */
class SongListFragment : AbsRecyclerViewCustomGridSizeFragment<SongAdapter, GridLayoutManager>(), ISongCallback {

    override val titleRes: Int = R.string.songs_label
    override val isShuffleVisible: Boolean = true
    override val isShuffleButtonEnabled: Boolean
        get() = Preferences.showShuffleButton
    override val emptyMessageRes: Int
        get() = R.string.no_songs_label

    override val defaultGridSize: Int
        get() = if (isLandscape) resources.getInteger(R.integer.default_list_columns_land)
        else resources.getInteger(R.integer.default_list_columns)

    // Songs screen's own track locate button (the Queue keeps
    // its own copy): shown only while the playing song has
    // scrolled a bit past the visible rows, so it can be found
    // again with one tap. Separate code in this screen, like
    // the playing indicator each list keeps for itself.
    private var trackLocateButton: SongsTrackLocateButton? = null
    private var trackLocateVisible = false
    private var miniPlayerMarginPx = 0
    private var trackLocateDataObserver: RecyclerView.AdapterDataObserver? = null
    private var trackLocateObservedAdapter: SongAdapter? = null
    private var cachedCurrentIndex = -1
    private var cachedIndexDataSet: List<Song>? = null
    private var cachedIndexSongId = Long.MIN_VALUE
    private var cachedIndexSongData: String? = null
    private var cachedIndexDataSetSize = -1

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        libraryViewModel.getSongs().observe(viewLifecycleOwner) { songs ->
            adapter?.dataSet = songs
            updateTrackLocateButton()
        }
        setUpTrackLocateButton(view)
    }

    private fun setUpTrackLocateButton(view: View) {
        val container = view as? CoordinatorLayout ?: return
        val button = SongsTrackLocateButton(requireContext()).apply {
            backdropSource = recyclerView
            visibility = View.GONE
            setOnClickListener { scrollToCurrentSong() }
        }
        container.addView(
            button,
            CoordinatorLayout.LayoutParams(
                48.dp(resources), 48.dp(resources)
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
        )
        trackLocateButton = button
        applyTrackLocateBlur()

        // Same bottom margin as the shuffle FAB, so the button
        // floats just above the mini player (and follows it when
        // it appears/disappears) without overlapping the FAB at
        // the bottom end.
        libraryViewModel.getFabMargin().observe(viewLifecycleOwner) {
            button.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = it.totalMargin
            }
        }
        // Registered after the base class observer, so this runs
        // last and can add room for the button over the mini
        // player margin the base class just applied.
        libraryViewModel.getMiniPlayerMargin().observe(viewLifecycleOwner) {
            miniPlayerMarginPx = it.totalMargin
            applyTrackLocateBottomPadding()
        }
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // The blurred backdrop must follow the list.
                button.invalidate()
                updateTrackLocateButton()
            }
        })
        // Multi-select toggles notify item changes; re-check so
        // the button hides while selecting and returns after.
        val observer = object : RecyclerView.AdapterDataObserver() {
            // Posted: multi-select notifies before its action
            // mode starts/stops, so checking synchronously here
            // would read the old state.
            override fun onChanged() = postTrackLocateUpdate()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) =
                postTrackLocateUpdate()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) =
                postTrackLocateUpdate()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) =
                postTrackLocateUpdate()
        }
        trackLocateDataObserver = observer
        trackLocateObservedAdapter = adapter
        adapter?.registerAdapterDataObserver(observer)

        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            combine(
                playerViewModel.currentSongFlow,
                playerViewModel.colorSchemeFlow
            ) { song, scheme -> song to scheme }.collect { (song, scheme) ->
                button.setIconColor(songsTrackLocateIconColor(song, scheme))
                updateTrackLocateButton()
            }
        }
        updateTrackLocateButton()
        // First layout may land after the checks above (returning
        // to a scrolled-away list): re-check once rows exist.
        recyclerView.post { updateTrackLocateButton() }
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateTrackLocateButton()
        }
    }

    private fun postTrackLocateUpdate() {
        recyclerView.post { updateTrackLocateButton() }
    }

    /**
     * Icon color, this screen's own copy: Material You and
     * Vibrant Color (and their Enhanced variants) use the exact
     * playing-song color the main player uses (Material You
     * primary / Vibrant title color); every other mode is
     * white. While the new song's scheme is still pending the
     * icon is white, never the previous song's color.
     */
    private fun songsTrackLocateIconColor(
        song: Song,
        scheme: PlayerColorScheme
    ): Int {
        val mode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        val raw = when (mode) {
            PlayerColorScheme.Mode.MaterialYou,
            PlayerColorScheme.Mode.MaterialYouEnhanced -> scheme.primaryColor
            PlayerColorScheme.Mode.VibrantColor,
            PlayerColorScheme.Mode.VibrantColorEnhanced -> scheme.onSurfaceColor
            else -> return Color.WHITE
        }
        val schemeMatchesSong = scheme.mode == mode &&
            scheme.songId == song.id &&
            (scheme.songDataPath.isEmpty() || song.data.isEmpty() ||
                scheme.songDataPath == song.data)
        return if (schemeMatchesSong && Color.alpha(raw) != 0) {
            raw
        } else {
            Color.WHITE
        }
    }

    /** Blur follows the existing Now Playing Blur intensity. */
    private fun applyTrackLocateBlur() {
        // Slider 5..25 maps to ~3..16dp of backdrop blur, so the
        // default (25) matches the frosted look and lower values
        // stay visibly weaker instead of turning opaque.
        trackLocateButton?.blurRadiusPx =
            Preferences.playerBlurRadius * 0.64f * resources.displayMetrics.density
    }

    private fun currentSongIndexInSongs(): Int {
        val current = playerViewModel.currentSong
        if (current.id == -1L) return -1
        val songs = adapter?.dataSet ?: return -1
        // Cached: this runs on every scroll event, and scanning
        // a whole library per event janks flings. The cache key
        // is the dataset instance + current song identity; a
        // reload or song change misses and rescans once.
        if (cachedIndexDataSet === songs &&
            cachedIndexDataSetSize == songs.size &&
            cachedIndexSongId == current.id &&
            cachedIndexSongData == current.data
        ) {
            return cachedCurrentIndex
        }
        // Id + path identity, like the playing indicator: the
        // same MediaStore id on another volume is another file.
        val index = songs.indexOfFirst { song ->
            song.id == current.id &&
                (current.data.isEmpty() || song.data.isEmpty() ||
                    song.data == current.data)
        }
        cachedIndexDataSet = songs
        cachedIndexDataSetSize = songs.size
        cachedIndexSongId = current.id
        cachedIndexSongData = current.data
        cachedCurrentIndex = index
        return index
    }

    private fun updateTrackLocateButton() {
        val button = trackLocateButton ?: return
        // The adapter can be recreated (view type change); move
        // the multi-select observer to the new instance.
        if (trackLocateObservedAdapter !== adapter) {
            trackLocateDataObserver?.let { observer ->
                trackLocateObservedAdapter?.unregisterAdapterDataObserver(observer)
                adapter?.registerAdapterDataObserver(observer)
            }
            trackLocateObservedAdapter = adapter
        }
        val index = currentSongIndexInSongs()
        val layoutManager = layoutManager
        val shouldShow = Preferences.showTrackLocateButton &&
            index >= 0 &&
            adapter?.isInQuickSelectMode != true &&
            layoutManager != null &&
            isIndexBeyondVisibleRows(layoutManager, index)
        if (shouldShow == trackLocateVisible) {
            // Layout changes (grid/view type) can wipe the
            // extra bottom padding; put it back.
            applyTrackLocateBottomPadding()
            if (shouldShow) button.invalidate()
            return
        }
        trackLocateVisible = shouldShow
        applyTrackLocateBottomPadding()
        button.animate().cancel()
        if (shouldShow) {
            button.visibility = View.VISIBLE
            button.isClickable = true
            button.alpha = 0f
            button.translationY = 16.dp(resources).toFloat()
            button.animate().alpha(1f).translationY(0f).setDuration(200)
                .withEndAction {
                    if (trackLocateVisible) {
                        button.alpha = 1f
                        button.translationY = 0f
                    }
                }
                .start()
        } else {
            button.isClickable = false
            button.animate().alpha(0f)
                .translationY(16.dp(resources).toFloat())
                .setDuration(200)
                .withEndAction {
                    if (!trackLocateVisible) button.visibility = View.GONE
                }
                .start()
        }
    }

    /**
     * True only once the row is a bit past the screen: the
     * partially visible row at either edge (and the row right
     * next to it in grid view) does not count, so the button
     * does not pop in while the song is still half on screen.
     */
    private fun isIndexBeyondVisibleRows(
        layoutManager: GridLayoutManager,
        index: Int
    ): Boolean {
        var first = layoutManager.findFirstCompletelyVisibleItemPosition()
        var last = layoutManager.findLastCompletelyVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION || last == RecyclerView.NO_POSITION) {
            first = layoutManager.findFirstVisibleItemPosition()
            last = layoutManager.findLastVisibleItemPosition()
        }
        if (first == RecyclerView.NO_POSITION || last == RecyclerView.NO_POSITION) {
            return false
        }
        val span = layoutManager.spanCount.coerceAtLeast(1)
        // Rows completely visible to the RecyclerView can still
        // sit under the mini player; they do not count as seen.
        val visibleBottom = recyclerView.height - miniPlayerMarginPx
        while (last > first) {
            val lastView = layoutManager.findViewByPosition(last) ?: break
            if (lastView.bottom <= visibleBottom) break
            last -= span
        }
        val row = index / span
        return row < first / span - 1 || row > last / span + 1
    }

    private fun applyTrackLocateBottomPadding() {
        // Extra room while the button floats over the list, so
        // the last row can scroll clear of it.
        val extra = if (trackLocateVisible) 72.dp(resources) else 0
        val desired = recyclerView.paddingLeft + miniPlayerMarginPx + extra
        if (recyclerView.paddingBottom != desired) {
            recyclerView.updatePadding(bottom = desired)
        }
    }

    private fun scrollToCurrentSong() {
        if (adapter?.isInQuickSelectMode == true) return
        val index = currentSongIndexInSongs()
        val layoutManager = layoutManager ?: return
        if (index < 0) return
        val firstVisible = layoutManager.findFirstVisibleItemPosition()
        // Center the row: offset by half the list minus half a
        // row (measured from a visible row when there is one).
        val rowHeight = layoutManager.findViewByPosition(firstVisible)?.height
            ?: 72.dp(resources)
        val centerOffset = (recyclerView.height - miniPlayerMarginPx - rowHeight) / 2
        if (firstVisible == RecyclerView.NO_POSITION ||
            kotlin.math.abs(index - firstVisible) >
            20 * layoutManager.spanCount.coerceAtLeast(1)
        ) {
            // Far away: jump, like the Queue. Smooth scrolling
            // across a whole library is slow and janky.
            layoutManager.scrollToPositionWithOffset(index, centerOffset)
        } else {
            val scroller = object : LinearSmoothScroller(requireContext()) {
                override fun calculateDtToFit(
                    viewStart: Int,
                    viewEnd: Int,
                    boxStart: Int,
                    boxEnd: Int,
                    snapPreference: Int
                ): Int {
                    return (boxStart + (boxEnd - boxStart) / 2) -
                        (viewStart + (viewEnd - viewStart) / 2)
                }
            }
            scroller.targetPosition = index
            layoutManager.startSmoothScroll(scroller)
        }
        updateTrackLocateButton()
    }

    override fun onDestroyView() {
        trackLocateDataObserver?.let { observer ->
            trackLocateObservedAdapter?.unregisterAdapterDataObserver(observer)
        }
        trackLocateDataObserver = null
        trackLocateObservedAdapter = null
        trackLocateButton = null
        trackLocateVisible = false
        super.onDestroyView()
    }

    override fun onShuffleClicked() {
        super.onShuffleClicked()
        adapter?.dataSet?.let { songs ->
            playerViewModel.openAndShuffleQueue(songs)
        }
    }

    override fun onResume() {
        super.onResume()
        libraryViewModel.forceReload(ReloadType.Songs)
        // Setting / Blur intensity may have changed in Settings.
        applyTrackLocateBlur()
        trackLocateButton?.setIconColor(
            songsTrackLocateIconColor(
                playerViewModel.currentSong, playerViewModel.colorScheme
            )
        )
        updateTrackLocateButton()
    }

    override fun onPause() {
        super.onPause()
        adapter?.actionMode?.finish()
    }

    override fun createLayoutManager(): GridLayoutManager {
        return GridLayoutManager(activity, gridSize)
    }

    override fun createAdapter(): SongAdapter {
        notifyLayoutResChanged(itemLayoutRes)
        val dataSet = adapter?.dataSet ?: ArrayList()
        return SongAdapter(
            activity = mainActivity,
            dataSet = dataSet,
            itemLayoutRes = itemLayoutRes,
            sortMode = SongSortMode.AllSongs,
            callback = this
        )
    }

    override fun songMenuItemClick(
        song: Song,
        menuItem: MenuItem,
        sharedElements: Array<Pair<View, String>>?
    ): Boolean {
        return song.onSongMenu(this, menuItem)
    }

    override fun songsMenuItemClick(songs: List<Song>, menuItem: MenuItem) {
        songs.onSongsMenu(this, menuItem)
    }

    override fun getSavedViewType(): GridViewType {
        return GridViewType.entries.firstOrNull {
            it.name == sharedPreferences.getString(VIEW_TYPE, null)
        } ?: GridViewType.Normal
    }

    override fun saveViewType(viewType: GridViewType) {
        sharedPreferences.edit { putString(VIEW_TYPE, viewType.name) }
    }

    override fun getSavedGridSize(): Int {
        return sharedPreferences.getInt(GRID_SIZE, defaultGridSize)
    }

    override fun saveGridSize(newGridSize: Int) {
        sharedPreferences.edit { putInt(GRID_SIZE, newGridSize) }
    }

    override fun onGridSizeChanged(isLand: Boolean, gridColumns: Int) {
        layoutManager?.spanCount = gridColumns
        adapter?.notifyDataSetChanged()
        postTrackLocateUpdate()
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateMenu(menu, inflater)
        SongSortMode.AllSongs.createMenu(menu)
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if (SongSortMode.AllSongs.sortItemSelected(item)) {
            libraryViewModel.forceReload(ReloadType.Songs)
            return true
        }
        return super.onMenuItemSelected(item)
    }

    override fun onMediaContentChanged() {
        super.onMediaContentChanged()
        libraryViewModel.forceReload(ReloadType.Songs)
    }

    companion object {
        private const val VIEW_TYPE = "songs_view_type"
        private const val GRID_SIZE = "songs_grid_size"
    }
}