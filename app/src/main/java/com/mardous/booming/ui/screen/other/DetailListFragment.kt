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

package com.mardous.booming.ui.screen.other

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import com.mardous.booming.R
import com.mardous.booming.data.mapper.lastAddedSearchFilter
import com.mardous.booming.data.mapper.searchFilter
import com.mardous.booming.data.model.Album
import com.mardous.booming.data.model.Artist
import com.mardous.booming.data.model.ContentType
import com.mardous.booming.data.model.Song
import com.mardous.booming.databinding.FragmentDetailListBinding
import com.mardous.booming.extensions.*
import com.mardous.booming.extensions.media.playlistInfo
import com.mardous.booming.extensions.navigation.albumDetailArgs
import com.mardous.booming.extensions.navigation.artistDetailArgs
import com.mardous.booming.extensions.navigation.asFragmentExtras
import com.mardous.booming.extensions.navigation.searchArgs
import com.mardous.booming.extensions.resources.createFastScroller
import com.mardous.booming.extensions.resources.hide
import com.mardous.booming.extensions.utilities.buildInfoString
import com.mardous.booming.core.model.shuffle.OpenShuffleMode
import com.mardous.booming.ui.IAlbumCallback
import com.mardous.booming.ui.IArtistCallback
import com.mardous.booming.ui.ISongCallback
import com.mardous.booming.ui.adapters.album.AlbumAdapter
import com.mardous.booming.ui.adapters.artist.ArtistAdapter
import com.mardous.booming.ui.adapters.song.SongAdapter
import com.mardous.booming.ui.component.base.AbsMainActivityFragment
import com.mardous.booming.ui.component.menu.onAlbumsMenu
import com.mardous.booming.ui.component.menu.onArtistsMenu
import com.mardous.booming.ui.component.menu.onSongMenu
import com.mardous.booming.ui.component.menu.onSongsMenu
import com.mardous.booming.util.Preferences

class DetailListFragment : AbsMainActivityFragment(R.layout.fragment_detail_list), ISongCallback, IArtistCallback,
    IAlbumCallback {

    private val args by navArgs<DetailListFragmentArgs>()

    private var _binding: FragmentDetailListBinding? = null
    private val binding get() = _binding!!

    private lateinit var contentType: ContentType

    private var songList: List<Song> = arrayListOf()

    // History-only downward entrance animation. Every item that
    // enters from the bottom while scrolling down animates, every
    // time; scrolling back up never animates.
    private var historyScrollingDown = false
    // Fast fling: skip entrance animations so many rows
    // animating at once cannot jank the scroll.
    private var historyFastScrolling = false
    // Rows attach before onScrolled reports the current
    // scroll direction, so hold them until it is known.
    private val historyPendingEntranceViews = mutableListOf<View>()

    private val historyScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) {
                historyScrollingDown = dy > 0
                val wasFastScrolling = historyFastScrolling
                historyFastScrolling =
                    dy > 20f * recyclerView.resources.displayMetrics.density
                if (historyFastScrolling && !wasFastScrolling) {
                    for (i in 0 until recyclerView.childCount) {
                        resetHistoryItemAnimation(recyclerView.getChildAt(i))
                    }
                }
            }
            flushHistoryPendingEntrances()
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                for (view in historyPendingEntranceViews.toList()) {
                    resetHistoryItemAnimation(view)
                }
                historyPendingEntranceViews.clear()
                historyScrollingDown = false
                historyFastScrolling = false
            }
        }
    }

    private val historyChildAttachListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val position = binding.recyclerView.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) {
                    resetHistoryItemAnimation(view)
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
                    if (view !in historyPendingEntranceViews) {
                        historyPendingEntranceViews.add(view)
                    }
                    view.post {
                        if (historyPendingEntranceViews.remove(view)) {
                            evaluateHistoryEntrance(view)
                        }
                    }
                } else {
                    evaluateHistoryEntrance(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                historyPendingEntranceViews.remove(view)
                resetHistoryItemAnimation(view)
            }
        }

    private fun evaluateHistoryEntrance(view: View) {
        if (historyScrollingDown && !historyFastScrolling && Preferences.songListAnimation) {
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
            resetHistoryItemAnimation(view)
        }
    }

    private fun flushHistoryPendingEntrances() {
        if (historyPendingEntranceViews.isEmpty()) return
        val pending = historyPendingEntranceViews.toList()
        historyPendingEntranceViews.clear()
        for (view in pending) {
            evaluateHistoryEntrance(view)
        }
    }

    private fun resetHistoryItemAnimation(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    // Rediscover-only downward entrance animation. Every item that
    // enters from the bottom while scrolling down animates, every
    // time; scrolling back up never animates.
    private var rediscoverScrollingDown = false
    // Fast fling: skip entrance animations so many rows
    // animating at once cannot jank the scroll.
    private var rediscoverFastScrolling = false
    // Rows attach before onScrolled reports the current
    // scroll direction, so hold them until it is known.
    private val rediscoverPendingEntranceViews = mutableListOf<View>()

    private val rediscoverScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) {
                rediscoverScrollingDown = dy > 0
                val wasFastScrolling = rediscoverFastScrolling
                rediscoverFastScrolling =
                    dy > 20f * recyclerView.resources.displayMetrics.density
                if (rediscoverFastScrolling && !wasFastScrolling) {
                    for (i in 0 until recyclerView.childCount) {
                        resetRediscoverItemAnimation(recyclerView.getChildAt(i))
                    }
                }
            }
            flushRediscoverPendingEntrances()
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                for (view in rediscoverPendingEntranceViews.toList()) {
                    resetRediscoverItemAnimation(view)
                }
                rediscoverPendingEntranceViews.clear()
                rediscoverScrollingDown = false
                rediscoverFastScrolling = false
            }
        }
    }

    private val rediscoverChildAttachListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val position = binding.recyclerView.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) {
                    resetRediscoverItemAnimation(view)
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
                    if (view !in rediscoverPendingEntranceViews) {
                        rediscoverPendingEntranceViews.add(view)
                    }
                    view.post {
                        if (rediscoverPendingEntranceViews.remove(view)) {
                            evaluateRediscoverEntrance(view)
                        }
                    }
                } else {
                    evaluateRediscoverEntrance(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                rediscoverPendingEntranceViews.remove(view)
                resetRediscoverItemAnimation(view)
            }
        }

    private fun evaluateRediscoverEntrance(view: View) {
        if (rediscoverScrollingDown && !rediscoverFastScrolling && Preferences.songListAnimation) {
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
            resetRediscoverItemAnimation(view)
        }
    }

    private fun flushRediscoverPendingEntrances() {
        if (rediscoverPendingEntranceViews.isEmpty()) return
        val pending = rediscoverPendingEntranceViews.toList()
        rediscoverPendingEntranceViews.clear()
        for (view in pending) {
            evaluateRediscoverEntrance(view)
        }
    }

    private fun resetRediscoverItemAnimation(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }


    // Favorites-only downward entrance animation. Every item that
    // enters from the bottom while scrolling down animates, every
    // time; scrolling back up never animates.
    private var favoritesScrollingDown = false
    // Fast fling: skip entrance animations so many rows
    // animating at once cannot jank the scroll.
    private var favoritesFastScrolling = false
    // Rows attach before onScrolled reports the current
    // scroll direction, so hold them until it is known.
    private val favoritesPendingEntranceViews = mutableListOf<View>()

    private val favoritesScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) {
                favoritesScrollingDown = dy > 0
                val wasFastScrolling = favoritesFastScrolling
                favoritesFastScrolling =
                    dy > 20f * recyclerView.resources.displayMetrics.density
                if (favoritesFastScrolling && !wasFastScrolling) {
                    for (i in 0 until recyclerView.childCount) {
                        resetFavoritesItemAnimation(recyclerView.getChildAt(i))
                    }
                }
            }
            flushFavoritesPendingEntrances()
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                for (view in favoritesPendingEntranceViews.toList()) {
                    resetFavoritesItemAnimation(view)
                }
                favoritesPendingEntranceViews.clear()
                favoritesScrollingDown = false
                favoritesFastScrolling = false
            }
        }
    }

    private val favoritesChildAttachListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val position = binding.recyclerView.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) {
                    resetFavoritesItemAnimation(view)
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
                    if (view !in favoritesPendingEntranceViews) {
                        favoritesPendingEntranceViews.add(view)
                    }
                    view.post {
                        if (favoritesPendingEntranceViews.remove(view)) {
                            evaluateFavoritesEntrance(view)
                        }
                    }
                } else {
                    evaluateFavoritesEntrance(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                favoritesPendingEntranceViews.remove(view)
                resetFavoritesItemAnimation(view)
            }
        }

    private fun evaluateFavoritesEntrance(view: View) {
        if (favoritesScrollingDown && !favoritesFastScrolling && Preferences.songListAnimation) {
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
            resetFavoritesItemAnimation(view)
        }
    }

    private fun flushFavoritesPendingEntrances() {
        if (favoritesPendingEntranceViews.isEmpty()) return
        val pending = favoritesPendingEntranceViews.toList()
        favoritesPendingEntranceViews.clear()
        for (view in pending) {
            evaluateFavoritesEntrance(view)
        }
    }

    private fun resetFavoritesItemAnimation(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }


    // Top Tracks-only downward entrance animation. Every item that
    // enters from the bottom while scrolling down animates, every
    // time; scrolling back up never animates.
    private var topTracksScrollingDown = false
    // Fast fling: skip entrance animations so many rows
    // animating at once cannot jank the scroll.
    private var topTracksFastScrolling = false
    // Rows attach before onScrolled reports the current
    // scroll direction, so hold them until it is known.
    private val topTracksPendingEntranceViews = mutableListOf<View>()

    private val topTracksScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) {
                topTracksScrollingDown = dy > 0
                val wasFastScrolling = topTracksFastScrolling
                topTracksFastScrolling =
                    dy > 20f * recyclerView.resources.displayMetrics.density
                if (topTracksFastScrolling && !wasFastScrolling) {
                    for (i in 0 until recyclerView.childCount) {
                        resetTopTracksItemAnimation(recyclerView.getChildAt(i))
                    }
                }
            }
            flushTopTracksPendingEntrances()
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                for (view in topTracksPendingEntranceViews.toList()) {
                    resetTopTracksItemAnimation(view)
                }
                topTracksPendingEntranceViews.clear()
                topTracksScrollingDown = false
                topTracksFastScrolling = false
            }
        }
    }

    private val topTracksChildAttachListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val position = binding.recyclerView.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) {
                    resetTopTracksItemAnimation(view)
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
                    if (view !in topTracksPendingEntranceViews) {
                        topTracksPendingEntranceViews.add(view)
                    }
                    view.post {
                        if (topTracksPendingEntranceViews.remove(view)) {
                            evaluateTopTracksEntrance(view)
                        }
                    }
                } else {
                    evaluateTopTracksEntrance(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                topTracksPendingEntranceViews.remove(view)
                resetTopTracksItemAnimation(view)
            }
        }

    private fun evaluateTopTracksEntrance(view: View) {
        if (topTracksScrollingDown && !topTracksFastScrolling && Preferences.songListAnimation) {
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
            resetTopTracksItemAnimation(view)
        }
    }

    private fun flushTopTracksPendingEntrances() {
        if (topTracksPendingEntranceViews.isEmpty()) return
        val pending = topTracksPendingEntranceViews.toList()
        topTracksPendingEntranceViews.clear()
        for (view in pending) {
            evaluateTopTracksEntrance(view)
        }
    }

    private fun resetTopTracksItemAnimation(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        contentType = args.type
        _binding = FragmentDetailListBinding.bind(view)
        materialSharedAxis(view)
        view.applyHorizontalWindowInsets()

        mainActivity.setSupportActionBar(binding.toolbar)
        binding.progressIndicator.hide()

        if (contentType == ContentType.History) {
            binding.recyclerView.addOnScrollListener(historyScrollListener)
            binding.recyclerView.addOnChildAttachStateChangeListener(historyChildAttachListener)
        }
        if (contentType == ContentType.NotRecentlyPlayed) {
            binding.recyclerView.addOnScrollListener(rediscoverScrollListener)
            binding.recyclerView.addOnChildAttachStateChangeListener(rediscoverChildAttachListener)
        }

        if (contentType == ContentType.Favorites) {
            binding.recyclerView.addOnScrollListener(favoritesScrollListener)
            binding.recyclerView.addOnChildAttachStateChangeListener(favoritesChildAttachListener)
        }
        if (contentType == ContentType.TopTracks) {
            binding.recyclerView.addOnScrollListener(topTracksScrollListener)
            binding.recyclerView.addOnChildAttachStateChangeListener(topTracksChildAttachListener)
        }
        setupButtons()
        loadContent()
        binding.toolbar.setTitle(contentType.titleRes)
        binding.title.setText(contentType.titleRes)

        libraryViewModel.getMiniPlayerMargin().observe(viewLifecycleOwner) {
            binding.recyclerView.updatePadding(bottom = it.getWithSpace())
        }
    }

    private fun setupButtons() {
        if (contentType == ContentType.Favorites || contentType == ContentType.History ||
            contentType == ContentType.TopTracks || contentType == ContentType.RecentSongs ||
            contentType == ContentType.NotRecentlyPlayed
        ) {
            binding.shuffleAction.setOnClickListener {
                playerViewModel.openAndShuffleQueue(songList)
            }
        } else {
            binding.shuffleAction.hide()
        }
        binding.playAction.setOnClickListener {
            playerViewModel.openQueue(songList, shuffleMode = OpenShuffleMode.Off)
        }
    }

    private fun songs(songs: List<Song>, emptyMessageRes: Int = 0) {
        this.songList = songs
        binding.subtitle.text = when (contentType) {
            ContentType.RecentSongs -> buildInfoString(
                Preferences.getLastAddedCutoff(requireContext()).description,
                songs.playlistInfo(requireContext())
            )

            ContentType.History -> buildInfoString(
                Preferences.getHistoryCutoff(requireContext()).description,
                songs.playlistInfo(requireContext())
            )

            ContentType.TopTracks,
            ContentType.Favorites,
            ContentType.NotRecentlyPlayed -> songs.playlistInfo(requireContext())

            else -> null
        }
        if (songs.isEmpty() && emptyMessageRes == 0) {
            findNavController().navigateUp()
        } else {
            binding.empty.isVisible = songs.isEmpty()
        }
    }

    private fun loadContent() {
        when (contentType) {
            ContentType.TopArtists -> loadArtists(ContentType.TopArtists)
            ContentType.RecentArtists -> loadArtists(ContentType.RecentArtists)
            ContentType.TopAlbums -> loadAlbums(ContentType.TopAlbums)
            ContentType.RecentAlbums -> loadAlbums(ContentType.RecentAlbums)
            ContentType.TopTracks -> topPlayed()
            ContentType.History -> loadHistory()
            ContentType.RecentSongs -> lastAddedSongs()
            ContentType.Favorites -> loadFavoriteSongs()
            ContentType.NotRecentlyPlayed -> loadNotRecentlyPlayed()
        }
    }

    private fun lastAddedSongs() {
        val songAdapter = songAdapter()
        binding.recyclerView.apply {
            adapter = songAdapter
            layoutManager = linearLayoutManager()
            createFastScroller(disablePopup = true)
        }
        libraryViewModel.lastAddedSongs().observe(viewLifecycleOwner) { songs ->
            songAdapter.dataSet = songs
            songs(songs, R.string.playlist_empty_text)
        }
    }

    private fun topPlayed() {
        val songAdapter = songAdapter()
        binding.recyclerView.apply {
            adapter = songAdapter
            layoutManager = linearLayoutManager()
            createFastScroller(disablePopup = true)
        }
        launchAndRepeatWithViewLifecycle {
            libraryViewModel.playCountSongsFlow().collect { songs ->
                songAdapter.dataSet = songs
                songs(songs, R.string.playlist_empty_text)
            }
        }
    }

    private fun loadHistory() {
        val songAdapter = songAdapter()
        binding.recyclerView.apply {
            adapter = songAdapter
            layoutManager = linearLayoutManager()
            createFastScroller(disablePopup = true)
        }
        launchAndRepeatWithViewLifecycle {
            libraryViewModel.historySongsFlow().collect { songs ->
                songAdapter.dataSet = songs
                songs(songs, R.string.playlist_empty_text)
            }
        }
    }

    private fun loadNotRecentlyPlayed() {
        val songAdapter = songAdapter()
        binding.recyclerView.apply {
            adapter = songAdapter
            layoutManager = linearLayoutManager()
            createFastScroller(disablePopup = true)
        }
        libraryViewModel.notRecentlyPlayedSongs().observe(viewLifecycleOwner) { songs ->
            songAdapter.dataSet = songs
            songs(songs)
        }
    }

    private fun loadFavoriteSongs() {
        val songAdapter = songAdapter()
        binding.recyclerView.apply {
            adapter = songAdapter
            layoutManager = linearLayoutManager()
            createFastScroller(disablePopup = true)
        }
        launchAndRepeatWithViewLifecycle {
            libraryViewModel.favoriteSongsFlow().collect { songs ->
                songAdapter.dataSet = songs
                songs(songs)
            }
        }
    }

    private fun loadArtists(type: ContentType) {
        val artistAdapter = artistAdapter()
        val padding = dip(R.dimen.grid_item_margin)
        binding.recyclerView.apply {
            adapter = artistAdapter
            layoutManager = gridLayoutManager()
            updatePadding(left = padding, right = padding)
        }
        libraryViewModel.artists(type).observe(viewLifecycleOwner) { artists ->
            artistAdapter.dataSet = artists
            songs(artists.flatMap { it.songs })
            // Subtitle won't set automatically for albums and artists
            binding.subtitle.text = plurals(R.plurals.x_artists, artists.size)
        }
    }

    private fun loadAlbums(type: ContentType) {
        val albumAdapter = albumAdapter()
        val padding = dip(R.dimen.grid_item_margin)
        binding.recyclerView.apply {
            adapter = albumAdapter
            layoutManager = gridLayoutManager()
            updatePadding(left = padding, right = padding)
        }
        libraryViewModel.albums(type).observe(viewLifecycleOwner) { albums ->
            albumAdapter.dataSet = albums
            songs(albums.flatMap { it.songs })
            // Subtitle won't set automatically for albums and artists
            binding.subtitle.text = plurals(R.plurals.x_albums, albums.size)
        }
    }

    private fun songAdapter(songs: List<Song> = listOf()): SongAdapter =
        SongAdapter(requireActivity(), songs, R.layout.item_list, callback = this)

    private fun artistAdapter(artists: List<Artist> = listOf()): ArtistAdapter =
        ArtistAdapter(requireActivity(), artists, R.layout.item_grid_circle_single_row, callback = this)

    private fun albumAdapter(albums: List<Album> = listOf()): AlbumAdapter =
        AlbumAdapter(requireActivity(), albums, R.layout.item_grid, callback = this)

    private fun linearLayoutManager(): LinearLayoutManager =
        LinearLayoutManager(requireContext(), LinearLayoutManager.VERTICAL, false)

    private fun gridLayoutManager(): GridLayoutManager =
        GridLayoutManager(requireContext(), defaultGridColumns(), GridLayoutManager.VERTICAL, false)

    override fun onMediaContentChanged() {
        super.onMediaContentChanged()
        if (!contentType.isObservableContent) {
            loadContent()
        }
    }

    override fun onDestroyView() {
        binding.recyclerView.removeOnScrollListener(topTracksScrollListener)
        binding.recyclerView.removeOnChildAttachStateChangeListener(topTracksChildAttachListener)
        topTracksScrollingDown = false
        topTracksFastScrolling = false
        for (view in topTracksPendingEntranceViews) {
            resetTopTracksItemAnimation(view)
        }
        topTracksPendingEntranceViews.clear()
        binding.recyclerView.removeOnScrollListener(favoritesScrollListener)
        binding.recyclerView.removeOnChildAttachStateChangeListener(favoritesChildAttachListener)
        favoritesScrollingDown = false
        favoritesFastScrolling = false
        for (view in favoritesPendingEntranceViews) {
            resetFavoritesItemAnimation(view)
        }
        favoritesPendingEntranceViews.clear()
        binding.recyclerView.removeOnScrollListener(historyScrollListener)
        binding.recyclerView.removeOnChildAttachStateChangeListener(historyChildAttachListener)
        historyScrollingDown = false
        historyFastScrolling = false
        for (view in historyPendingEntranceViews) {
            resetHistoryItemAnimation(view)
        }
        historyPendingEntranceViews.clear()
        binding.recyclerView.removeOnScrollListener(rediscoverScrollListener)
        binding.recyclerView.removeOnChildAttachStateChangeListener(rediscoverChildAttachListener)
        rediscoverScrollingDown = false
        rediscoverFastScrolling = false
        for (view in rediscoverPendingEntranceViews) {
            resetRediscoverItemAnimation(view)
        }
        rediscoverPendingEntranceViews.clear()
        super.onDestroyView()
        _binding = null
    }

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
        menuInflater.inflate(R.menu.menu_list_detail, menu)
        if (!contentType.isSearchableContent) {
            menu.removeItem(R.id.action_search)
        }
        menu.findItem(R.id.action_clear_history).isVisible = contentType.isHistoryContent
    }

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
        return when (menuItem.itemId) {
            android.R.id.home -> {
                findNavController().navigateUp()
                true
            }

            R.id.action_search -> {
                if (contentType.isFavoriteContent) {
                    libraryViewModel.favoritePlaylist().observe(viewLifecycleOwner) {
                        findNavController().navigate(
                            R.id.nav_search,
                            searchArgs(it.searchFilter(requireContext()))
                        )
                    }
                } else if (contentType.isRecentContent) {
                    findNavController().navigate(
                        R.id.nav_search,
                        searchArgs(lastAddedSearchFilter(requireContext()))
                    )
                }
                true
            }

            R.id.action_clear_history -> {
                libraryViewModel.clearHistory()
                val translationY = -(libraryViewModel.getMiniPlayerMargin().value?.getWithSpace() ?: 0)
                val snackBar = Snackbar.make(binding.root, getString(R.string.history_cleared), Snackbar.LENGTH_LONG)
                val snackBarView = snackBar.view
                snackBarView.translationY = translationY.toFloat()
                snackBar.show()
                true
            }

            else -> songList.onSongsMenu(this, menuItem)
        }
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
        album: Album, menuItem: MenuItem, sharedElements: Array<Pair<View, String>>?
    ): Boolean = false

    override fun albumsMenuItemClick(albums: List<Album>, menuItem: MenuItem) {
        albums.onAlbumsMenu(this, menuItem)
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
        artist: Artist, menuItem: MenuItem, sharedElements: Array<Pair<View, String>>?
    ): Boolean = false

    override fun artistsMenuItemClick(artists: List<Artist>, menuItem: MenuItem) {
        artists.onArtistsMenu(this, menuItem)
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
}
