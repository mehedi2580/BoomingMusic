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

package com.mardous.booming.ui.screen.library.albums

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.edit
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mardous.booming.R
import com.mardous.booming.core.model.GridViewType
import com.mardous.booming.core.sort.AlbumSortMode
import com.mardous.booming.data.model.Album
import com.mardous.booming.extensions.navigation.albumDetailArgs
import com.mardous.booming.extensions.navigation.asFragmentExtras
import com.mardous.booming.ui.IAlbumCallback
import com.mardous.booming.ui.adapters.album.AlbumAdapter
import com.mardous.booming.ui.component.base.AbsRecyclerViewCustomGridSizeFragment
import com.mardous.booming.ui.component.menu.onAlbumMenu
import com.mardous.booming.ui.component.menu.onAlbumsMenu
import com.mardous.booming.ui.screen.library.ReloadType
import com.mardous.booming.util.Preferences

class AlbumListFragment : AbsRecyclerViewCustomGridSizeFragment<AlbumAdapter, GridLayoutManager>(),
    IAlbumCallback {

    override val titleRes: Int = R.string.albums_label
    override val isShuffleVisible: Boolean = false
    override val emptyMessageRes: Int
        get() = R.string.no_albums_label


    // Albums-only downward entrance animation. Every item that
    // enters from the bottom while scrolling down animates, every
    // time; scrolling back up never animates.
    private var albumsScrollingDown = false
    // Fast fling: skip entrance animations so many rows
    // animating at once cannot jank the scroll.
    private var albumsFastScrolling = false
    // Rows attach before onScrolled reports the current
    // scroll direction, so hold them until it is known.
    private val albumsPendingEntranceViews = mutableListOf<View>()

    private val albumsScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) {
                albumsScrollingDown = dy > 0
                val wasFastScrolling = albumsFastScrolling
                albumsFastScrolling =
                    dy > 20f * recyclerView.resources.displayMetrics.density
                if (albumsFastScrolling && !wasFastScrolling) {
                    for (i in 0 until recyclerView.childCount) {
                        resetAlbumsItemAnimation(recyclerView.getChildAt(i))
                    }
                }
            }
            flushAlbumsPendingEntrances()
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                for (view in albumsPendingEntranceViews.toList()) {
                    resetAlbumsItemAnimation(view)
                }
                albumsPendingEntranceViews.clear()
                albumsScrollingDown = false
                albumsFastScrolling = false
            }
        }
    }

    private val albumsChildAttachListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val position = recyclerView.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) {
                    resetAlbumsItemAnimation(view)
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
                    if (view !in albumsPendingEntranceViews) {
                        albumsPendingEntranceViews.add(view)
                    }
                    view.post {
                        if (albumsPendingEntranceViews.remove(view)) {
                            evaluateAlbumsEntrance(view)
                        }
                    }
                } else {
                    evaluateAlbumsEntrance(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                albumsPendingEntranceViews.remove(view)
                resetAlbumsItemAnimation(view)
            }
        }

    private fun evaluateAlbumsEntrance(view: View) {
        if (albumsScrollingDown && !albumsFastScrolling && Preferences.songListAnimation) {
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
            resetAlbumsItemAnimation(view)
        }
    }

    private fun flushAlbumsPendingEntrances() {
        if (albumsPendingEntranceViews.isEmpty()) return
        val pending = albumsPendingEntranceViews.toList()
        albumsPendingEntranceViews.clear()
        for (view in pending) {
            evaluateAlbumsEntrance(view)
        }
    }

    private fun resetAlbumsItemAnimation(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        recyclerView.addOnScrollListener(albumsScrollListener)
        recyclerView.addOnChildAttachStateChangeListener(albumsChildAttachListener)
        libraryViewModel.getAlbums().observe(viewLifecycleOwner) { albums ->
            adapter?.dataSet = albums
        }
    }

    override fun onResume() {
        super.onResume()
        libraryViewModel.forceReload(ReloadType.Albums)
    }

    override fun onPause() {
        super.onPause()
        adapter?.actionMode?.finish()
    }

    override fun createLayoutManager(): GridLayoutManager {
        return GridLayoutManager(activity, gridSize)
    }

    override fun createAdapter(): AlbumAdapter {
        val itemLayoutRes = itemLayoutRes
        notifyLayoutResChanged(itemLayoutRes)
        val dataSet: List<Album> = adapter?.dataSet ?: ArrayList()
        return AlbumAdapter(
            activity = mainActivity,
            dataSet = dataSet,
            itemLayoutRes = itemLayoutRes,
            sortMode = AlbumSortMode.AllAlbums,
            callback = this
        )
    }

    override fun albumClick(album: Album, sharedElements: Array<Pair<View, String>>?) {
        findNavController().navigate(
            R.id.nav_album_detail,
            albumDetailArgs(album.id),
            null,
            sharedElements.asFragmentExtras()
        )
    }

    override fun albumMenuItemClick(
        album: Album,
        menuItem: MenuItem,
        sharedElements: Array<Pair<View, String>>?
    ): Boolean {
        return album.onAlbumMenu(this, menuItem)
    }

    override fun albumsMenuItemClick(albums: List<Album>, menuItem: MenuItem) {
        albums.onAlbumsMenu(this, menuItem)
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
        AlbumSortMode.AllAlbums.createMenu(menu)
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if (AlbumSortMode.AllAlbums.sortItemSelected(item)) {
            libraryViewModel.forceReload(ReloadType.Albums)
            return true
        }
        return super.onMenuItemSelected(item)
    }

    override fun onMediaContentChanged() {
        super.onMediaContentChanged()
        libraryViewModel.forceReload(ReloadType.Albums)
    }

    override fun onDestroyView() {
        recyclerView.removeOnScrollListener(albumsScrollListener)
        recyclerView.removeOnChildAttachStateChangeListener(albumsChildAttachListener)
        albumsScrollingDown = false
        albumsFastScrolling = false
        for (view in albumsPendingEntranceViews) {
            resetAlbumsItemAnimation(view)
        }
        albumsPendingEntranceViews.clear()
        super.onDestroyView()
    }

    companion object {
        private const val VIEW_TYPE = "albums_view_type"
        private const val GRID_SIZE = "albums_grid_size"
    }
}