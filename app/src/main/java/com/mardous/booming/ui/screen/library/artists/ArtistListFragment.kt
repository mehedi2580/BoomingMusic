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

package com.mardous.booming.ui.screen.library.artists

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
import com.mardous.booming.core.sort.ArtistSortMode
import com.mardous.booming.data.model.Artist
import com.mardous.booming.extensions.navigation.artistDetailArgs
import com.mardous.booming.extensions.navigation.asFragmentExtras
import com.mardous.booming.ui.IArtistCallback
import com.mardous.booming.ui.adapters.artist.ArtistAdapter
import com.mardous.booming.ui.component.base.AbsRecyclerViewCustomGridSizeFragment
import com.mardous.booming.ui.component.menu.onArtistMenu
import com.mardous.booming.ui.component.menu.onArtistsMenu
import com.mardous.booming.ui.screen.library.ReloadType
import com.mardous.booming.util.Preferences

class ArtistListFragment : AbsRecyclerViewCustomGridSizeFragment<ArtistAdapter, GridLayoutManager>(),
    IArtistCallback {

    override val titleRes: Int = R.string.artists_label
    override val isShuffleVisible: Boolean = false
    override val emptyMessageRes: Int
        get() = R.string.no_artists_label


    // Artists-only downward entrance animation. Every item that
    // enters from the bottom while scrolling down animates, every
    // time; scrolling back up never animates.
    private var artistsScrollingDown = false
    // Fast fling: skip entrance animations so many rows
    // animating at once cannot jank the scroll.
    private var artistsFastScrolling = false
    // Rows attach before onScrolled reports the current
    // scroll direction, so hold them until it is known.
    private val artistsPendingEntranceViews = mutableListOf<View>()

    private val artistsScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) {
                artistsScrollingDown = dy > 0
                val wasFastScrolling = artistsFastScrolling
                artistsFastScrolling =
                    dy > 20f * recyclerView.resources.displayMetrics.density
                if (artistsFastScrolling && !wasFastScrolling) {
                    for (i in 0 until recyclerView.childCount) {
                        resetArtistsItemAnimation(recyclerView.getChildAt(i))
                    }
                }
            }
            flushArtistsPendingEntrances()
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                for (view in artistsPendingEntranceViews.toList()) {
                    resetArtistsItemAnimation(view)
                }
                artistsPendingEntranceViews.clear()
                artistsScrollingDown = false
                artistsFastScrolling = false
            }
        }
    }

    private val artistsChildAttachListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val position = recyclerView.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) {
                    resetArtistsItemAnimation(view)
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
                    if (view !in artistsPendingEntranceViews) {
                        artistsPendingEntranceViews.add(view)
                    }
                    view.post {
                        if (artistsPendingEntranceViews.remove(view)) {
                            evaluateArtistsEntrance(view)
                        }
                    }
                } else {
                    evaluateArtistsEntrance(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                artistsPendingEntranceViews.remove(view)
                resetArtistsItemAnimation(view)
            }
        }

    private fun evaluateArtistsEntrance(view: View) {
        if (artistsScrollingDown && !artistsFastScrolling && Preferences.songListAnimation) {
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
            resetArtistsItemAnimation(view)
        }
    }

    private fun flushArtistsPendingEntrances() {
        if (artistsPendingEntranceViews.isEmpty()) return
        val pending = artistsPendingEntranceViews.toList()
        artistsPendingEntranceViews.clear()
        for (view in pending) {
            evaluateArtistsEntrance(view)
        }
    }

    private fun resetArtistsItemAnimation(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        recyclerView.addOnScrollListener(artistsScrollListener)
        recyclerView.addOnChildAttachStateChangeListener(artistsChildAttachListener)
        libraryViewModel.getArtists().observe(viewLifecycleOwner) { artists ->
            adapter?.dataSet = artists
        }
    }

    override fun onResume() {
        super.onResume()
        libraryViewModel.forceReload(ReloadType.Artists)
    }

    override fun createLayoutManager(): GridLayoutManager {
        return GridLayoutManager(activity, gridSize)
    }

    override fun createAdapter(): ArtistAdapter {
        val itemLayoutRes = itemLayoutRes
        notifyLayoutResChanged(itemLayoutRes)
        val dataSet: List<Artist> = if (adapter == null) ArrayList() else adapter!!.dataSet
        return ArtistAdapter(mainActivity, dataSet, itemLayoutRes, ArtistSortMode.AllArtists, this)
    }

    override fun artistClick(artist: Artist, sharedElements: Array<Pair<View, String>>?) {
        findNavController().navigate(
            R.id.nav_artist_detail,
            artistDetailArgs(artist),
            null,
            sharedElements.asFragmentExtras()
        )
    }

    override fun artistMenuItemClick(
        artist: Artist,
        menuItem: MenuItem,
        sharedElements: Array<Pair<View, String>>?
    ): Boolean {
        return artist.onArtistMenu(this, menuItem)
    }

    override fun artistsMenuItemClick(artists: List<Artist>, menuItem: MenuItem) {
        artists.onArtistsMenu(this, menuItem)
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateMenu(menu, inflater)
        ArtistSortMode.AllArtists.createMenu(menu)
        menu.add(0, R.id.action_album_artist, 0, R.string.show_album_artists).apply {
            isCheckable = true
            isChecked = Preferences.onlyAlbumArtists
        }
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_album_artist) {
            item.isChecked = !item.isChecked
            Preferences.onlyAlbumArtists = item.isChecked
            libraryViewModel.forceReload(ReloadType.Artists)
            return true
        }
        if (ArtistSortMode.AllArtists.sortItemSelected(item)) {
            libraryViewModel.forceReload(ReloadType.Artists)
            return true
        }
        return super.onMenuItemSelected(item)
    }

    override fun getSavedViewType(): GridViewType {
        return GridViewType.entries.firstOrNull {
            it.name == sharedPreferences.getString(VIEW_TYPE, null)
        } ?: GridViewType.Circle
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

    override fun onMediaContentChanged() {
        super.onMediaContentChanged()
        libraryViewModel.forceReload(ReloadType.Artists)
    }

    override fun onPause() {
        super.onPause()
        adapter?.actionMode?.finish()
    }

    override fun onDestroyView() {
        recyclerView.removeOnScrollListener(artistsScrollListener)
        recyclerView.removeOnChildAttachStateChangeListener(artistsChildAttachListener)
        artistsScrollingDown = false
        artistsFastScrolling = false
        for (view in artistsPendingEntranceViews) {
            resetArtistsItemAnimation(view)
        }
        artistsPendingEntranceViews.clear()
        super.onDestroyView()
    }

    companion object {
        private const val VIEW_TYPE = "artists_view_type"
        private const val GRID_SIZE = "artists_grid_size"
    }
}