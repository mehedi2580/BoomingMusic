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

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.edit
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mardous.booming.R
import com.mardous.booming.core.model.GridViewType
import com.mardous.booming.core.sort.SongSortMode
import com.mardous.booming.data.model.Song
import com.mardous.booming.ui.ISongCallback
import com.mardous.booming.ui.adapters.song.SongAdapter
import com.mardous.booming.ui.component.base.AbsRecyclerViewCustomGridSizeFragment
import com.mardous.booming.ui.component.menu.onSongMenu
import com.mardous.booming.ui.component.menu.onSongsMenu
import com.mardous.booming.ui.screen.library.ReloadType
import com.mardous.booming.util.Preferences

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

    // Songs-only downward entrance animation. Every item that enters
    // from the bottom while scrolling down animates, every time;
    // scrolling back up never animates.
    private var scrollingDown = false
    // Fast fling: skip entrance animations so many rows
    // animating at once cannot jank the scroll.
    private var fastScrolling = false
    // Rows attach before onScrolled reports the current
    // scroll direction, so hold them until it is known.
    private val songsPendingEntranceViews = mutableListOf<View>()

    private val songsScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) {
                scrollingDown = dy > 0
                val wasFastScrolling = fastScrolling
                fastScrolling =
                    dy > 20f * recyclerView.resources.displayMetrics.density
                if (fastScrolling && !wasFastScrolling) {
                    for (i in 0 until recyclerView.childCount) {
                        resetItemAnimation(recyclerView.getChildAt(i))
                    }
                }
            }
            flushSongsPendingEntrances()
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                for (view in songsPendingEntranceViews.toList()) {
                    resetItemAnimation(view)
                }
                songsPendingEntranceViews.clear()
                scrollingDown = false
                fastScrolling = false
            }
        }
    }

    private val songsChildAttachListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val position = recyclerView.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) {
                    resetItemAnimation(view)
                    return
                }
                val scrollState =
                    (view.parent as? RecyclerView)?.scrollState
                if (scrollState == RecyclerView.SCROLL_STATE_DRAGGING ||
                        scrollState == RecyclerView.SCROLL_STATE_SETTLING) {
                    // Hide until onScrolled confirms the current
                    // direction; it runs before this row is drawn.
                    view.animate().cancel()
                    view.alpha = 0f
                    if (view !in songsPendingEntranceViews) {
                        songsPendingEntranceViews.add(view)
                    }
                    view.post {
                        if (songsPendingEntranceViews.remove(view)) {
                            evaluateSongsEntrance(view)
                        }
                    }
                } else {
                    evaluateSongsEntrance(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                songsPendingEntranceViews.remove(view)
                resetItemAnimation(view)
            }
        }

    private fun evaluateSongsEntrance(view: View) {
        if (scrollingDown && !fastScrolling && Preferences.songListAnimation) {
            view.animate().cancel()
            view.alpha = 0f
            view.translationY = 24f * view.resources.displayMetrics.density
            view.scaleX = 0.96f
            view.scaleY = 0.96f
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            resetItemAnimation(view)
        }
    }

    private fun flushSongsPendingEntrances() {
        if (songsPendingEntranceViews.isEmpty()) return
        val pending = songsPendingEntranceViews.toList()
        songsPendingEntranceViews.clear()
        for (view in pending) {
            evaluateSongsEntrance(view)
        }
    }

    private fun resetItemAnimation(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        recyclerView.addOnScrollListener(songsScrollListener)
        recyclerView.addOnChildAttachStateChangeListener(songsChildAttachListener)

        libraryViewModel.getSongs().observe(viewLifecycleOwner) { songs ->
            adapter?.dataSet = songs
        }
    }

    override fun onDestroyView() {
        recyclerView.removeOnScrollListener(songsScrollListener)
        recyclerView.removeOnChildAttachStateChangeListener(songsChildAttachListener)
        scrollingDown = false
        fastScrolling = false
        for (view in songsPendingEntranceViews) {
            resetItemAnimation(view)
        }
        songsPendingEntranceViews.clear()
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