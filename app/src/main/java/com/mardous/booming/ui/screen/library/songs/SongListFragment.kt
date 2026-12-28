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

import android.animation.ValueAnimator
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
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
import com.mardous.booming.util.PLAYER_BLUR_RADIUS
import com.mardous.booming.util.Preferences
import com.mardous.booming.util.SHOW_TRACK_LOCATE_BUTTON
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
    // its own copy), under the same show rule as the Queue:
    // shown only while the playing song's row is off-screen,
    // so it can be found again with one tap. Separate code in
    // this screen, like the playing indicator each list keeps
    // for itself.
    private var trackLocateButton: SongsTrackLocateButton? = null
    private var trackLocateVisible = false
    // Latest icon color for the playing song. Applied only
    // while the button is (or is becoming) visible: when a
    // visible song is tapped the button hides, and painting
    // the new song's still-pending white over the exit is
    // the white flash seen on the phone. The stored color is
    // applied when the button next shows.
    private var trackLocateIconColor = Color.WHITE
    private var miniPlayerMarginPx = 0
    private var trackLocateDataObserver: RecyclerView.AdapterDataObserver? = null
    private var trackLocateObservedAdapter: SongAdapter? = null
    private var cachedCurrentIndex = -1
    private var cachedIndexDataSet: List<Song>? = null
    private var cachedIndexSongId = Long.MIN_VALUE
    private var cachedIndexSongData: String? = null
    private var cachedIndexDataSetSize = -1
    // Queue's list bottom padding, this screen's own copy:
    // 104dp while the button shows, 24dp while it hides
    // (Queue's 8dp content padding plus its 96/16dp). Changed
    // in one step, never tweened: animating list padding
    // re-lays-out the whole list on every frame and made the
    // show/hide stutter. Kept as a value so mini-player margin
    // or layout padding changes can re-apply it.
    private var trackLocateExtraPaddingPx = 0
    // True while a tracker-click scroll is in flight: the
    // extra bottom room is dropped before the scroll starts
    // (see scrollToCurrentSong), so the landing layout is
    // already final and nothing re-lays-out under the row
    // after it reaches the top. While this is set, the
    // still-visible button must not restore the room.
    private var trackLocatePaddingDroppedForLanding = false
    private var trackLocateButtonAnimator: ValueAnimator? = null
    private var trackLocateAnimationGeneration = 0
    // Animation state read by the one reusable animator's
    // update listener, so starting a show/hide allocates
    // nothing on the tap frame (a fresh ValueAnimator plus
    // two PathInterpolators per transition was part of the
    // one-frame freeze when a visible song was tapped).
    private var trackLocateAnimShow = false
    private var trackLocateAnimGeneration = 0
    private var trackLocateAnimStartY = 0f
    private var trackLocateAnimTargetY = 0f
    private var trackLocateAnimStartAlpha = 0f
    private var trackLocateAnimTargetAlpha = 0f
    private var trackLocateAnimStartScale = 1f
    private var trackLocateAnimTargetScale = 1f
    private val trackLocateEnterInterpolator =
        PathInterpolator(0f, 0f, 0.2f, 1f)
    private val trackLocateExitInterpolator =
        PathInterpolator(0.4f, 0f, 1f, 1f)
    private var trackLocateUpdatePosted = false
    // Delayed hide after a song change to a visible row:
    // the 170ms exit used to start on the tap frame itself,
    // on top of the playback/adapter/mini-player work, and
    // one frame froze. Waiting ~300ms lets that work settle
    // first; the button stays up with its color and backdrop
    // frozen meanwhile, then hides as before. Only a hide
    // caused by changing to a visible song waits — a
    // scroll-caused hide, the setting turning off, or
    // multi-select still hide immediately, and scrolling
    // the playing row off-screen again cancels the wait.
    private var trackLocateHideDelayed = false
    private var trackLocateHideDelaySongKey: String? = null
    private val trackLocateHideDelayRunnable = Runnable {
        trackLocateHideDelayed = false
        trackLocateHideDelaySongKey = null
        // Re-check from scratch: still a visible-song hide
        // animates now; anything else (scrolled away, setting
        // off, multi-select) already cancelled or handled.
        updateTrackLocateButton()
        if (trackLocateVisible) {
            // Still showing (the row went off-screen during
            // the wait): live backdrop and latest color again.
            trackLocateButton?.backdropFrozen = false
            trackLocateButton?.setIconColor(trackLocateIconColor)
        }
    }
    private var trackLocatePreferenceListener:
        SharedPreferences.OnSharedPreferenceChangeListener? = null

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
            // Hardware layer from the start, never toggled:
            // switching the layer type on at hide-start made
            // the first exit frame allocate and rasterize the
            // layer (blurred backdrop included) on top of the
            // song-change work, which froze one frame. Kept
            // while visible, the layer is already built when
            // the exit starts, so every animation frame is
            // compositor transform/alpha only.
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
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
        trackLocateExtraPaddingPx = 24.dp(resources)
        miniPlayerMarginPx =
            libraryViewModel.getMiniPlayerMargin().value?.totalMargin ?: 0
        trackLocateIconColor = songsTrackLocateIconColor(
            playerViewModel.currentSong, playerViewModel.colorScheme
        )
        button.setIconColor(trackLocateIconColor)
        applyTrackLocateBlur()
        // Queue reads the Blur intensity slider live; do the
        // same here (own listener, unregistered in
        // onDestroyView), and follow the show setting live too.
        val preferenceListener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                when (key) {
                    PLAYER_BLUR_RADIUS -> {
                        applyTrackLocateBlur()
                        button.invalidate()
                    }
                    SHOW_TRACK_LOCATE_BUTTON -> updateTrackLocateButton()
                }
            }
        trackLocatePreferenceListener = preferenceListener
        Preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        // Queue's button sits 16dp above the bottom of its
        // sheet. The shuffle FAB margin already carries the
        // mini-player + bottom-nav height plus the FAB spacing
        // (16dp, 24dp on large screens); swap that spacing for
        // Queue's exact 16dp so the gap above the mini player
        // matches Queue on every screen size, and follows the
        // mini player when it appears/disappears.
        libraryViewModel.getFabMargin().observe(viewLifecycleOwner) {
            val fabSpacing = resources.getDimensionPixelSize(
                R.dimen.fab_margin_top_left_right
            )
            button.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = it.totalMargin - fabSpacing + 16.dp(resources)
            }
            updateTrackLocateButton()
        }
        // Registered after the base class observer, so this runs
        // last and can add room for the button over the mini
        // player margin the base class just applied.
        libraryViewModel.getMiniPlayerMargin().observe(viewLifecycleOwner) {
            miniPlayerMarginPx = it.totalMargin
            applyTrackLocateBottomPadding()
            // A row sliding under/out from the mini player
            // changes the show rule without any scroll.
            updateTrackLocateButton()
        }
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // The blurred backdrop must follow the list
                // while the button is up. While it is hidden
                // or sliding out there is nothing to follow,
                // and invalidating would only re-record the
                // backdrop for no visible gain.
                if (trackLocateVisible && !trackLocateHideDelayed) {
                    button.invalidate()
                }
                updateTrackLocateButton()
            }

            override fun onScrollStateChanged(
                recyclerView: RecyclerView,
                newState: Int
            ) {
                // The tracker scroll settled (or was
                // interrupted) with the button still up: the
                // landing is over, so give the list its extra
                // bottom room back. On a normal landing the
                // button is already hidden here and the room
                // stays dropped.
                if (newState == RecyclerView.SCROLL_STATE_IDLE &&
                    trackLocatePaddingDroppedForLanding &&
                    trackLocateVisible
                ) {
                    trackLocatePaddingDroppedForLanding = false
                    trackLocateExtraPaddingPx = 104.dp(resources)
                    applyTrackLocateBottomPadding()
                }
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
                trackLocateIconColor =
                    songsTrackLocateIconColor(song, scheme)
                // Visibility first: tapping a visible song
                // starts the hide, and the new scheme is
                // still pending (white) at that moment.
                // Painting it before the hide check flashed
                // the icon white over the whole exit. While
                // hidden/exiting the color is only stored;
                // animateTrackLocateButton applies it when
                // the button next shows.
                updateTrackLocateButton(
                    delayHideForSongChange = true,
                    songChangeKey = "${song.id}|${song.data}"
                )
                if (trackLocateVisible && !trackLocateHideDelayed) {
                    button.setIconColor(trackLocateIconColor)
                }
            }
        }
        updateTrackLocateButton()
        // First layout may land after the checks above (returning
        // to a scrolled-away list): re-check once rows exist.
        recyclerView.post { updateTrackLocateButton() }
        // No layout-change listener: it fired on every list
        // relayout (including the tap frame's adapter rebind
        // and padding change) and re-ran the visibility scan
        // each time. Scroll, mini-player margin, adapter and
        // song/scheme emissions already cover every change
        // that can flip the show rule.
    }

    private fun postTrackLocateUpdate() {
        // Adapter notifications arrive in bursts on a song
        // change; coalesce them into one check per frame
        // instead of rescanning visibility for each one.
        if (trackLocateUpdatePosted) return
        trackLocateUpdatePosted = true
        recyclerView.post {
            trackLocateUpdatePosted = false
            updateTrackLocateButton()
        }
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

    private fun cancelTrackLocateHideDelay() {
        trackLocateButton?.removeCallbacks(trackLocateHideDelayRunnable)
        trackLocateHideDelayed = false
        trackLocateHideDelaySongKey = null
    }

    private fun updateTrackLocateButton(
        delayHideForSongChange: Boolean = false,
        songChangeKey: String? = null
    ) {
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
        val offScreen = layoutManager != null && index >= 0 &&
            isIndexOffScreen(layoutManager, index)
        val shouldShow = Preferences.showTrackLocateButton &&
            index >= 0 &&
            adapter?.isInQuickSelectMode != true &&
            offScreen
        // A hide only because the playing row is visible
        // (setting on, not selecting, song in the list):
        // the one case that waits after a song change.
        val hideForVisibleSong = !shouldShow &&
            Preferences.showTrackLocateButton &&
            index >= 0 &&
            adapter?.isInQuickSelectMode != true &&
            layoutManager != null && !offScreen
        if (shouldShow && trackLocateHideDelayed) {
            // Scrolled away again during the wait: stay up,
            // live backdrop and latest color resume below.
            cancelTrackLocateHideDelay()
            button.backdropFrozen = false
            button.setIconColor(trackLocateIconColor)
        }
        if (hideForVisibleSong && trackLocateVisible) {
            if (delayHideForSongChange) {
                if (!trackLocateHideDelayed) {
                    trackLocateHideDelayed = true
                    trackLocateHideDelaySongKey = songChangeKey
                    // Frozen for the whole wait + exit: no
                    // pending-white icon, no backdrop
                    // re-recording on the tap frames.
                    button.backdropFrozen = true
                    button.postDelayed(trackLocateHideDelayRunnable, 300)
                } else if (trackLocateHideDelaySongKey != songChangeKey) {
                    // Another visible song tapped during the
                    // wait: restart it so the new song-change
                    // work settles too. Scheme-only emissions
                    // for the same song keep the first timer.
                    trackLocateHideDelaySongKey = songChangeKey
                    button.removeCallbacks(trackLocateHideDelayRunnable)
                    button.postDelayed(trackLocateHideDelayRunnable, 300)
                }
                return
            }
            if (trackLocateHideDelayed) {
                // Scroll/other re-check while waiting: the
                // hide is still the song change's, keep
                // waiting instead of hiding early.
                return
            }
        }
        if (trackLocateHideDelayed) {
            // Setting off, multi-select, song gone, or the
            // wait just ended: hide immediately as before.
            cancelTrackLocateHideDelay()
        }
        if (shouldShow == trackLocateVisible) {
            // Layout changes (grid/view type) can wipe the
            // extra bottom padding; put it back — unless a
            // tracker-click scroll dropped it on purpose so
            // the landing row is not shifted afterwards. No
            // backdrop invalidate here: the scroll listener
            // already follows the list, and re-recording on
            // every layout/scheme emission fought the
            // animation.
            if (shouldShow && !trackLocatePaddingDroppedForLanding) {
                trackLocateExtraPaddingPx = 104.dp(resources)
            }
            applyTrackLocateBottomPadding()
            return
        }
        if (!shouldShow) {
            // Hide transition: the landing (or the tap that
            // hid the button) is done; the exit-end padding
            // drop is now a no-op because the room was
            // already dropped before the scroll.
            trackLocatePaddingDroppedForLanding = false
        }
        trackLocateVisible = shouldShow
        animateTrackLocateBottomPadding(shouldShow)
        animateTrackLocateButton(button, shouldShow)
    }

    /**
     * The Queue's show rule, this screen's copy: true only
     * while the row is off-screen — not among the visible
     * item positions. A partially visible row counts as
     * visible, exactly like the Queue's visibleItemsInfo
     * check; a row completely under the mini player does
     * not, since the user cannot see it there.
     */
    private fun isIndexOffScreen(
        layoutManager: GridLayoutManager,
        index: Int
    ): Boolean {
        val first = layoutManager.findFirstVisibleItemPosition()
        var last = layoutManager.findLastVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION ||
            last == RecyclerView.NO_POSITION
        ) {
            return false
        }
        val span = layoutManager.spanCount.coerceAtLeast(1)
        val visibleBottom = recyclerView.height - miniPlayerMarginPx
        while (last > first) {
            val lastView = layoutManager.findViewByPosition(last) ?: break
            if (lastView.top < visibleBottom) break
            // Whole last row is under the mini player: drop to
            // the end of the row above it, not one span back
            // from a mid-row position.
            last = (last / span) * span - 1
        }
        return index < first || index > last
    }

    /**
     * Queue's list bottom padding rule, this screen's copy:
     * the extra room under the last row is 104dp while the
     * button shows and 24dp while it hides, on top of this
     * list's own layout padding and mini-player margin.
     * Applied in one step on show; on hide the room stays
     * while the button slides out and is dropped when the
     * exit settles (animateTrackLocateButton), so no frame
     * of the animation pays a list relayout.
     */
    private fun animateTrackLocateBottomPadding(show: Boolean) {
        if (!show) return
        trackLocateExtraPaddingPx = 104.dp(resources)
        applyTrackLocateBottomPadding()
    }

    private fun applyTrackLocateBottomPadding() {
        val desired = recyclerView.paddingLeft + miniPlayerMarginPx +
            trackLocateExtraPaddingPx
        if (recyclerView.paddingBottom != desired) {
            recyclerView.updatePadding(bottom = desired)
        }
    }

    /**
     * The Queue button's enter/exit spec, this screen's
     * copy: a short 170ms fade with a 10dp rise and a
     * slight scale (0.92 to 1 in, 1 to 0.92 out),
     * LinearOutSlowIn in and FastOutLinearIn out.
     * Reversing mid-animation continues from the current
     * alpha, position and scale, like the Compose
     * transition.
     */
    private fun animateTrackLocateButton(
        button: SongsTrackLocateButton,
        show: Boolean
    ) {
        // Cancel before overwriting the animation state, so
        // a cancel callback cannot apply the new transition's
        // values at the old run's fraction.
        trackLocateButtonAnimator?.cancel()
        trackLocateAnimGeneration = ++trackLocateAnimationGeneration
        val offsetPx = 10.dp(resources).toFloat()
        trackLocateAnimShow = show
        trackLocateAnimTargetY = if (show) 0f else offsetPx
        trackLocateAnimTargetAlpha = if (show) 1f else 0f
        trackLocateAnimTargetScale = if (show) 1f else 0.92f
        if (show) {
            // Live backdrop again, and the latest stored icon
            // color (kept off the button while it was hidden
            // or exiting, so no pending-white flash).
            button.backdropFrozen = false
            button.setIconColor(trackLocateIconColor)
        } else {
            // Freeze the last recorded backdrop for the whole
            // exit instead of re-recording the list on every
            // animation frame.
            button.backdropFrozen = true
        }
        if (show && button.visibility != View.VISIBLE) {
            button.visibility = View.VISIBLE
            button.alpha = 0f
            button.translationY = offsetPx
            button.scaleX = 0.92f
            button.scaleY = 0.92f
        }
        // Queue's exiting button stays clickable; the click
        // handler itself refuses while the setting is off or
        // multi-select is active.
        button.isClickable = true
        trackLocateAnimStartY = button.translationY
        trackLocateAnimStartAlpha = button.alpha
        trackLocateAnimStartScale = button.scaleX
        // One reusable animator, created once: allocating a
        // ValueAnimator and interpolators on the tap frame,
        // together with the layer-type switch this used to
        // do, froze the first exit frame. The hardware layer
        // is set at creation and prebuilt while the button
        // is visible, so frames here are transform/alpha
        // only, with no capture, allocation or relayout.
        val animator = trackLocateButtonAnimator
            ?: ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 170
                addUpdateListener { anim ->
                    // A newer transition cancels and restarts
                    // this same animator, so stale frames from
                    // the interrupted run must not apply.
                    if (trackLocateAnimGeneration != trackLocateAnimationGeneration) {
                        return@addUpdateListener
                    }
                    val interpolator = if (trackLocateAnimShow) {
                        trackLocateEnterInterpolator
                    } else {
                        trackLocateExitInterpolator
                    }
                    val fraction = interpolator.getInterpolation(
                        anim.animatedFraction
                    )
                    button.translationY = trackLocateAnimStartY +
                        (trackLocateAnimTargetY -
                            trackLocateAnimStartY) * fraction
                    button.alpha = trackLocateAnimStartAlpha +
                        (trackLocateAnimTargetAlpha -
                            trackLocateAnimStartAlpha) * fraction
                    val scale = trackLocateAnimStartScale +
                        (trackLocateAnimTargetScale -
                            trackLocateAnimStartScale) * fraction
                    button.scaleX = scale
                    button.scaleY = scale
                    if (anim.animatedFraction >= 1f) {
                        button.translationY = trackLocateAnimTargetY
                        button.alpha = trackLocateAnimTargetAlpha
                        button.scaleX = trackLocateAnimTargetScale
                        button.scaleY = trackLocateAnimTargetScale
                        if (!trackLocateAnimShow &&
                            !trackLocateVisible
                        ) {
                            button.visibility = View.GONE
                            // Drop the extra list room one frame
                            // later, not in this final animation
                            // frame: the padding change re-lays
                            // out the list and used to hitch the
                            // last exit frame.
                            button.post {
                                if (!trackLocateVisible) {
                                    trackLocateExtraPaddingPx =
                                        24.dp(resources)
                                    applyTrackLocateBottomPadding()
                                }
                            }
                        }
                    }
                }
            }.also { trackLocateButtonAnimator = it }
        animator.start()
    }

    private fun scrollToCurrentSong() {
        if (!Preferences.showTrackLocateButton) return
        if (adapter?.isInQuickSelectMode == true) return
        val index = currentSongIndexInSongs()
        val layoutManager = layoutManager ?: return
        if (index < 0) return
        // Drop the button's extra bottom room now, before the
        // scroll starts. Dropping it after the landing (when
        // the exit settled) re-laid-out the list under the
        // row that had just reached the top and shifted it
        // down by about a row, leaving another song on top.
        // With the room already gone the scroll lands on the
        // final layout and the row stays put; the exit-end
        // drop then changes nothing.
        trackLocatePaddingDroppedForLanding = true
        trackLocateExtraPaddingPx = 24.dp(resources)
        applyTrackLocateBottomPadding()
        // Same scroll rule as the Queue: more than 20 rows away
        // jumps straight there, nearer glides smoothly.
        val firstVisible = layoutManager.findFirstVisibleItemPosition()
        if (firstVisible == RecyclerView.NO_POSITION ||
            kotlin.math.abs(index - firstVisible) >
            20 * layoutManager.spanCount.coerceAtLeast(1)
        ) {
            layoutManager.scrollToPositionWithOffset(index, 0)
        } else {
            // Top-align like Queue's animateScrollToItem;
            // smoothScrollToPosition would bottom-align a
            // target below the visible rows.
            val scroller = object : LinearSmoothScroller(requireContext()) {
                override fun getVerticalSnapPreference(): Int = SNAP_TO_START
            }
            scroller.targetPosition = index
            layoutManager.startSmoothScroll(scroller)
        }
        updateTrackLocateButton()
    }

    override fun onDestroyView() {
        cancelTrackLocateHideDelay()
        trackLocateAnimationGeneration++
        trackLocateButtonAnimator?.cancel()
        trackLocateButtonAnimator = null
        trackLocatePreferenceListener?.let {
            Preferences.unregisterOnSharedPreferenceChangeListener(it)
        }
        trackLocatePreferenceListener = null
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
        trackLocateIconColor = songsTrackLocateIconColor(
            playerViewModel.currentSong, playerViewModel.colorScheme
        )
        updateTrackLocateButton()
        if (trackLocateVisible && !trackLocateHideDelayed) {
            trackLocateButton?.setIconColor(trackLocateIconColor)
        }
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