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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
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

    // Songs-only downward entrance animation state. Items animate once,
    // only when scrolling down brings a not-yet-seen position in from
    // the bottom; scrolling back up never re-animates.
    private var lastAnimatedPosition = -1
    private var lastSongIds: List<Long>? = null
    private var scrollingDown = false
    private var scrollToTopButton: FloatingActionButton? = null
    private var scrollToTopShown = false

    private val songsScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) {
                scrollingDown = dy > 0
                hideScrollToTopButton()
            }
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                scrollingDown = false
                if (recyclerView.canScrollVertically(-1)) {
                    showScrollToTopButton()
                } else {
                    hideScrollToTopButton()
                }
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
                if (scrollingDown && position > lastAnimatedPosition) {
                    lastAnimatedPosition = position
                    if (Preferences.songListAnimation) {
                        view.animate().cancel()
                        view.alpha = 0f
                        view.translationY = 60f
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
                } else {
                    resetItemAnimation(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                resetItemAnimation(view)
            }
        }

    private fun resetItemAnimation(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    private fun showScrollToTopButton() {
        val button = scrollToTopButton ?: return
        if (scrollToTopShown) return
        scrollToTopShown = true
        button.animate().cancel()
        button.isVisible = true
        button.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun hideScrollToTopButton() {
        val button = scrollToTopButton ?: return
        if (!scrollToTopShown) return
        scrollToTopShown = false
        button.animate().cancel()
        button.animate()
            .alpha(0f)
            .scaleX(0.75f)
            .scaleY(0.75f)
            .setDuration(180)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (!scrollToTopShown) button.isVisible = false
            }
            .start()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        recyclerView.addOnScrollListener(songsScrollListener)
        recyclerView.addOnChildAttachStateChangeListener(songsChildAttachListener)

        // Scroll-to-top button, bottom centre above the Mini Player /
        // navigation bar (same bottom margin as the shuffle FAB).
        val button = FloatingActionButton(requireContext()).apply {
            setImageResource(R.drawable.ic_keyboard_arrow_up_24dp)
            contentDescription = getString(R.string.scroll_to_top_label)
            alpha = 0f
            scaleX = 0.75f
            scaleY = 0.75f
            isVisible = false
            setOnClickListener {
                hideScrollToTopButton()
                recyclerView.smoothScrollToPosition(0)
            }
        }
        scrollToTopButton = button
        (container as? CoordinatorLayout)?.addView(
            button,
            CoordinatorLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL }
        )
        libraryViewModel.getFabMargin().observe(viewLifecycleOwner) { margin ->
            button.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = margin.totalMargin
            }
        }

        libraryViewModel.getSongs().observe(viewLifecycleOwner) { songs ->
            val ids = songs.map { it.id }
            if (ids != lastSongIds) {
                // List fully replaced: entrance animation may run again.
                lastSongIds = ids
                lastAnimatedPosition = -1
            }
            adapter?.dataSet = songs
        }
    }

    override fun onDestroyView() {
        recyclerView.removeOnScrollListener(songsScrollListener)
        recyclerView.removeOnChildAttachStateChangeListener(songsChildAttachListener)
        scrollToTopButton?.animate()?.cancel()
        scrollToTopButton = null
        scrollToTopShown = false
        scrollingDown = false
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