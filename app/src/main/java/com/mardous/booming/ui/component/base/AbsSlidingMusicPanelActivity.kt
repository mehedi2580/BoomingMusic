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

package com.mardous.booming.ui.component.base

import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.animation.doOnEnd
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.get
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.size
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.commit
import androidx.media3.session.MediaController
import androidx.navigation.findNavController
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.PreferenceManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetBehavior.BottomSheetCallback
import com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_COLLAPSED
import com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
import com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_HIDDEN
import com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_SETTLING
import com.google.android.material.bottomsheet.BottomSheetBehavior.from
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import com.mardous.booming.MediaControllerOwner
import com.mardous.booming.R
import com.mardous.booming.core.model.CategoryInfo
import com.mardous.booming.core.model.LibraryMargin
import com.mardous.booming.core.model.action.QueueClearingBehavior
import com.mardous.booming.core.model.theme.NowPlayingScreen
import com.mardous.booming.core.storage.StorageAccessManager
import com.mardous.booming.core.storage.StoragePurpose
import com.mardous.booming.data.model.search.SearchQuery
import com.mardous.booming.databinding.SlidingMusicPanelLayoutBinding
import com.mardous.booming.extensions.applyWindowInsets
import com.mardous.booming.extensions.currentFragment
import com.mardous.booming.extensions.dip
import com.mardous.booming.extensions.getBottomInsets
import com.mardous.booming.extensions.hideSoftKeyboard
import com.mardous.booming.extensions.isLandscape
import com.mardous.booming.extensions.launchAndRepeatWithViewLifecycle
import com.mardous.booming.extensions.resources.darkenColor
import com.mardous.booming.extensions.resources.hide
import com.mardous.booming.extensions.resources.isColorLight
import com.mardous.booming.extensions.resources.peekHeightAnimate
import com.mardous.booming.extensions.resources.show
import com.mardous.booming.extensions.whichFragment
import com.mardous.booming.ui.IBackConsumer
import com.mardous.booming.ui.screen.library.LibraryViewModel
import com.mardous.booming.ui.screen.library.search.SearchFragment
import com.mardous.booming.ui.screen.lyrics.LyricsViewModel
import com.mardous.booming.ui.screen.onboard.OnboardActivity
import com.mardous.booming.ui.screen.onboard.OnboardParams
import com.mardous.booming.ui.screen.other.MiniPlayerFragment
import com.mardous.booming.ui.screen.player.PlayerViewModel
import com.mardous.booming.ui.screen.player.styles.defaultstyle.DefaultPlayerFragment
import com.mardous.booming.ui.screen.player.styles.expressivestyle.ExpressivePlayerFragment
import com.mardous.booming.ui.screen.player.styles.fullcoverstyle.FullCoverPlayerFragment
import com.mardous.booming.ui.screen.player.styles.gradientstyle.GradientPlayerFragment
import com.mardous.booming.ui.screen.player.styles.m3style.M3PlayerFragment
import com.mardous.booming.ui.screen.player.styles.peekplayerstyle.PeekPlayerFragment
import com.mardous.booming.ui.screen.player.styles.plainstyle.PlainPlayerFragment
import com.mardous.booming.util.ADAPTIVE_CONTROLS
import com.mardous.booming.util.ADD_EXTRA_CONTROLS
import com.mardous.booming.util.CAROUSEL_EFFECT
import com.mardous.booming.util.CIRCLE_PLAY_BUTTON
import com.mardous.booming.util.ENABLE_ROTATION_LOCK
import com.mardous.booming.util.FOLDER_ART_PROMPT_SHOWN
import com.mardous.booming.util.HOLD_TAB_TO_SEARCH
import com.mardous.booming.util.LIBRARY_CATEGORIES
import com.mardous.booming.util.NOW_PLAYING_IMAGE_CORNER_RADIUS
import com.mardous.booming.util.NOW_PLAYING_SCREEN
import com.mardous.booming.util.NOW_PLAYING_SMALL_IMAGE
import com.mardous.booming.util.ONBOARD_SHOWN
import com.mardous.booming.util.PLAYER_BLUR_RADIUS
import com.mardous.booming.util.Preferences
import com.mardous.booming.util.PROGRESS_BAR_STYLE
import com.mardous.booming.util.SWIPE_DOWN_TO_DISMISS
import com.mardous.booming.util.TAB_TITLES_MODE
import com.mardous.booming.util.USE_FOLDER_ART
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

/**
 * @author Christians M. A. (mardous)
 */
abstract class AbsSlidingMusicPanelActivity : AbsBaseActivity(),
    MediaController.Listener, SharedPreferences.OnSharedPreferenceChangeListener {

    protected lateinit var binding: SlidingMusicPanelLayoutBinding

    protected val mediaControllerOwner by lazy { MediaControllerOwner(this, this) }

    protected val libraryViewModel: LibraryViewModel by viewModel()
    protected val playerViewModel: PlayerViewModel by viewModel()
    protected val lyricsViewModel: LyricsViewModel by viewModel()

    private val sam: StorageAccessManager by inject()

    private lateinit var bottomSheetBehavior: BottomSheetBehavior<FrameLayout>
    private lateinit var nowPlayingScreen: NowPlayingScreen

    private var miniPlayerFragment: MiniPlayerFragment? = null
    private var windowInsets: WindowInsetsCompat? = null

    var isInOneTabMode: Boolean = false

    val navigationView: NavigationBarView
        get() = binding.navigationView
    val slidingPanel: FrameLayout
        get() = binding.sheetView

    private var playerFragment: AbsPlayerFragment? = null
    private var paletteColor: Int = 0
    private val systemBarHandler = Handler(Looper.getMainLooper())
    private var pendingLightStatusBar: Runnable? = null
    private var pendingLightNavigationBar: Runnable? = null
    // Target appearance and due time of a bar flip waiting for a reveal
    // to reach the bar. Kept across panel collapse/expand so expanding
    // mid-reveal reschedules the remaining wait instead of flipping
    // the icons immediately.
    private var pendingStatusBarLight: Boolean? = null
    private var pendingNavigationBarLight: Boolean? = null
    private var pendingStatusBarFlipAtMs: Long = 0L
    private var pendingNavigationBarFlipAtMs: Long = 0L
    // Re-enabling the status bar contrast scrim is delayed until the
    // bar icons have settled into their library appearance. Turning
    // it on in the same moment as the icon flip made the system draw
    // a light scrim strip behind both bars (the icons were still in
    // their player appearance over the dark library) that then faded
    // out over ~300ms — the blink seen when swiping the player down.
    private var pendingScrimRestore: Runnable? = null
    // Whether the slide-driven library appearance has been applied to
    // each bar, so onSlide only flips icons on threshold crossings.
    private var statusBarsShowingLibrary = false
    private var navigationBarsShowingLibrary = false

    var panelState: Int
        get() = bottomSheetBehavior.state
        set(value) { bottomSheetBehavior.state = value }
    private var panelStateBefore: Int? = null
    private var panelStateCurrent: Int? = null
    val isBottomNavVisible: Boolean
        get() = navigationView.isVisible && navigationView is BottomNavigationView

    val isBottomSheetHidden: Boolean
        get() = panelState == STATE_COLLAPSED && bottomSheetBehavior.peekHeight == 0

    /**
     * Set while a destination is holding the sheet down.
     * Queue changes must not slide the mini player back in until the next destination.
     */
    private var isHiddenByDestination = false

    private val onBackPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (handleBackPress()) {
                return
            }
            val navHostFragment = whichFragment<NavHostFragment>(R.id.fragment_container)
            val currentFragment = navHostFragment.currentFragment()
            if (currentFragment is IBackConsumer && currentFragment.handleBackPress()) {
                return
            }
            if (!navHostFragment.navController.navigateUp()) {
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchOnboardIfNecessary()
        binding = SlidingMusicPanelLayoutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.sheetView) { view, insets ->
            insets.also {
                windowInsets = it
                // The status bar height may only become known here;
                // re-check whether the sheet actually covers it.
                syncStatusBarWithPanelCoverage(view)
            }
        }

        chooseFragmentForTheme()
        setupNavigationView()
        setupSlidingUpPanel()
        setupBottomSheet()

        launchAndRepeatWithViewLifecycle {
            playerViewModel.colorSchemeFlow.collect { scheme ->
                paletteColor = scheme.surfaceColor
                // Enhanced schemes are reported by the player fragment via
                // onEnhancedSchemeApplied, which knows whether a circular
                // reveal actually started. Only then is the bar icon flip
                // delayed to sync with the circle; guessing from the
                // surface change here delayed flips on first load and
                // theme switches where no reveal runs.
                if (!scheme.mode.isEnhanced) {
                    onPaletteColorChanged()
                }
            }
        }

        launchAndRepeatWithViewLifecycle {
            playerViewModel.queueFlow.collect { queue ->
                if (!isHiddenByDestination) {
                    hideBottomSheet(queue.isEmpty())
                }
            }
        }

        launchAndRepeatWithViewLifecycle {
            playerViewModel.currentSongFlow.collect { currentSong ->
                lyricsViewModel.updateSong(currentSong)
            }
        }

        launchAndRepeatWithViewLifecycle {
            mediaControllerOwner.isConnected.collect { event ->
                val isConnected = event.getContentIfNotConsumed()
                if (isConnected == true) {
                    mediaControllerOwner.get()?.let { onConnected(it) }
                }
            }
        }

        mediaControllerOwner.attachTo(this)
        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)
    }

    protected open fun onConnected(controller: MediaController) {
        mediaControllerOwner.addPlayerListener(playerViewModel, lifecycle)
        playerViewModel.setMediaController(controller)
    }

    override fun onDisconnected(controller: MediaController) {
        playerViewModel.setMediaController(null)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        if (playerViewModel.queue.isEmpty() || savedInstanceState.getBoolean(BOTTOM_SHEET_HIDDEN)) {
            hideBottomSheet(true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(BOTTOM_SHEET_HIDDEN, isBottomSheetHidden)
    }

    override fun onResume() {
        super.onResume()
        Preferences.registerOnSharedPreferenceChangeListener(this)
        if (bottomSheetBehavior.state == STATE_EXPANDED) {
            setMiniPlayerAlphaProgress(1f)
        }
        // Keep the status bar scrim matched to the panel state even if
        // the state changed while the activity was in the background.
        // While settling, leave it to the slide/collapse handling so
        // the scrim cannot come back before the icons have flipped.
        when (bottomSheetBehavior.state) {
            STATE_EXPANDED -> syncStatusBarWithPanelCoverage()
            STATE_COLLAPSED, STATE_HIDDEN -> {
                // A pending delayed restore means the icons only just
                // flipped; let it fire instead of forcing the scrim
                // back on before they have settled.
                if (pendingScrimRestore == null) {
                    setSystemBarContrastEnforced(true)
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        Preferences.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onDestroy() {
        cancelPendingScrimRestore()
        cancelPendingSystemBarAppearance()
        super.onDestroy()
        clearNavigationViewGestures()
        bottomSheetBehavior.removeBottomSheetCallback(bottomSheetCallback)
        miniPlayerFragment = null
        playerFragment = null
    }

    private fun setupNavigationView() {
        navigationView.labelVisibilityMode = Preferences.bottomTitlesMode
        if (navigationView is NavigationRailView) {
            navigationView.applyWindowInsets(left = true, top = true)
        }
    }

    private fun setupBottomSheet() {
        bottomSheetBehavior = from(binding.sheetView)
        bottomSheetBehavior.addBottomSheetCallback(bottomSheetCallback)
        // Switching player styles changes the sheet height (Peek is
        // wrap-content, the others match the parent), which moves its
        // top edge across the status bar without any slide. Keep the
        // status icons matched to whichever surface is behind them.
        binding.sheetView.addOnLayoutChangeListener { view, _, top, _, _, _, oldTop, _, _ ->
            if (top != oldTop) {
                syncStatusBarWithPanelCoverage(view)
            }
        }
        bottomSheetBehavior.isHideable = Preferences.swipeDownToDismiss
        bottomSheetBehavior.significantVelocityThreshold = 300
        setMiniPlayerAlphaProgress(0F)
    }

    private fun setupSlidingUpPanel() {
        binding.sheetView.viewTreeObserver.addOnGlobalLayoutListener(object :
            ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                binding.sheetView.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (nowPlayingScreen == NowPlayingScreen.Peek) {
                    slidingPanel.updateLayoutParams<ViewGroup.LayoutParams> {
                        height = ViewGroup.LayoutParams.WRAP_CONTENT
                    }
                }
                when (panelState) {
                    STATE_EXPANDED -> onPanelExpanded()
                    STATE_COLLAPSED -> onPanelCollapsed()
                    else -> {
                        // playerFragment!!.onHide()
                    }
                }
            }
        })
    }

    /**
     * @param hideBottomSheet `true` hides the sheet. `null` lets the queue decide
     */
    fun setBottomNavVisibility(
        visible: Boolean,
        animate: Boolean = false,
        hideBottomSheet: Boolean? = null,
    ) {
        isHiddenByDestination = (hideBottomSheet == true)
        val hide = hideBottomSheet ?: playerViewModel.queue.isEmpty()
        if (isInOneTabMode) {
            hideBottomSheet(hide = hide, animate = animate, isBottomNavVisible = false)
            return
        }
        val isBottomNavView = (navigationView is BottomNavigationView)
        if (visible xor navigationView.isVisible) {
            val mAnimate = animate && isBottomNavView && panelState == STATE_COLLAPSED
            if (mAnimate) {
                if (visible) {
                    navigationView.bringToFront()
                    navigationView.show()
                } else {
                    navigationView.hide()
                }
            } else {
                navigationView.isVisible = visible
                if (visible && isBottomNavView && panelState != STATE_EXPANDED) {
                    navigationView.bringToFront()
                }
            }
        }
        hideBottomSheet(
            hide = hide,
            animate = animate,
            isBottomNavVisible = visible && navigationView is BottomNavigationView
        )
    }

    private fun hideBottomSheet(
        hide: Boolean,
        animate: Boolean = false,
        isBottomNavVisible: Boolean = navigationView.isVisible && navigationView is BottomNavigationView
    ) {
        val miniPlayerHeight = dip(R.dimen.mini_player_height)
        val bottomNavHeight = dip(R.dimen.bottom_nav_height)

        val bottomInsets = windowInsets.getBottomInsets(this)
        val heightOfBar =  bottomInsets + miniPlayerHeight
        val heightOfBarWithTabs = heightOfBar + bottomNavHeight
        if (hide) {
            bottomSheetBehavior.peekHeight = (-bottomInsets).coerceAtLeast(0)
            panelState = STATE_COLLAPSED
            libraryViewModel.setLibraryMargins(
                fabBottomMargin = LibraryMargin(
                    margin = if (isBottomNavVisible) bottomNavHeight else 0,
                    additionalSpace = dip(R.dimen.fab_margin_top_left_right),
                    bottomInsets = windowInsets.getBottomInsets(this)
                ),
                bottomSheetMargin = LibraryMargin(
                    margin = 0,
                    bottomInsets = windowInsets.getBottomInsets(this)
                )
            )
        } else {
            if (playerViewModel.queue.isNotEmpty()) {
                slidingPanel.elevation = 0f
                navigationView.elevation = 5f
                if (isBottomNavVisible) {
                    if (animate) {
                        bottomSheetBehavior.peekHeightAnimate(heightOfBarWithTabs)
                    } else {
                        bottomSheetBehavior.peekHeight = heightOfBarWithTabs
                    }
                    libraryViewModel.setLibraryMargins(
                        fabBottomMargin = LibraryMargin(
                            margin = miniPlayerHeight + bottomNavHeight,
                            additionalSpace = dip(R.dimen.fab_margin_top_left_right),
                            bottomInsets = windowInsets.getBottomInsets(this)
                        ),
                        bottomSheetMargin = LibraryMargin(
                            margin = miniPlayerHeight,
                            bottomInsets = windowInsets.getBottomInsets(this)
                        )
                    )
                } else {
                    if (animate) {
                        bottomSheetBehavior.peekHeightAnimate(heightOfBar).doOnEnd {
                            slidingPanel.bringToFront()
                        }
                    } else {
                        bottomSheetBehavior.peekHeight = heightOfBar
                        slidingPanel.bringToFront()
                    }
                    libraryViewModel.setLibraryMargins(
                        fabBottomMargin = LibraryMargin(
                            margin = miniPlayerHeight,
                            additionalSpace = dip(R.dimen.fab_margin_top_left_right),
                            bottomInsets = windowInsets.getBottomInsets(this)
                        ),
                        bottomSheetMargin = LibraryMargin(
                            margin = miniPlayerHeight,
                            bottomInsets = windowInsets.getBottomInsets(this)
                        )
                    )
                }
            }
        }
    }

    fun collapsePanel() {
        panelState = STATE_COLLAPSED
    }

    fun expandPanel() {
        panelState = STATE_EXPANDED
    }

    fun getBottomSheetBehavior() = bottomSheetBehavior

    protected open fun onPanelCollapsed() {
        setMiniPlayerAlphaProgress(0f)
        // Restore the contrast scrim outside the player; a pending
        // reveal flip is kept (not cancelled) in case the panel is
        // expanded again before it comes due.
        restoreSystemBars(cancelPendingFlip = false)
        playerFragment?.onHide()
        releaseExpandedPanelFocus()
    }

    /**
     * Swipe-down dismiss: the panel goes straight from expanded to
     * hidden without passing through collapsed, so the scrim and bar
     * icons must be restored here too, and any pending reveal flip
     * dropped — the queue is being cleared, so it must not flip the
     * icons back to the dismissed player's colors later.
     */
    private fun onPanelHidden() {
        setMiniPlayerAlphaProgress(0f)
        restoreSystemBars(cancelPendingFlip = true)
        playerFragment?.onHide()
        releaseExpandedPanelFocus()
    }

    private fun restoreSystemBars(cancelPendingFlip: Boolean) {
        if (cancelPendingFlip) {
            cancelPendingSystemBarAppearance()
        } else {
            cancelPendingSystemBarRunnables()
        }
        // Flip the icons to the library appearance first, and only
        // bring the contrast scrim back once that flip has settled.
        // Enabling the scrim in the same moment made the system draw
        // a light strip behind the bars (player-appearance icons over
        // the library) that faded out — the swipe-down blink. With
        // the icons already matching the library, the scrim is
        // invisible when it returns.
        statusBarsShowingLibrary = true
        navigationBarsShowingLibrary = true
        setLightStatusBar()
        setLightNavigationBar()
        scheduleScrimRestore()
    }

    /**
     * Brings the status contrast scrim back after the bar icons have
     * settled into their library appearance. Fires outside the player,
     * and also while the Peek sheet is expanded, since the library is
     * still behind the status bar there.
     */
    private fun scheduleScrimRestore() {
        cancelPendingScrimRestore()
        pendingScrimRestore = Runnable {
            pendingScrimRestore = null
            if (panelState != STATE_EXPANDED ||
                isStatusBarUncovered(binding.sheetView)
            ) {
                setSystemBarContrastEnforced(true)
            }
        }.also { systemBarHandler.postDelayed(it, SCRIM_RESTORE_DELAY_MS) }
    }

    private fun cancelPendingScrimRestore() {
        pendingScrimRestore?.let { systemBarHandler.removeCallbacks(it) }
        pendingScrimRestore = null
    }

    protected open fun onPanelExpanded() {
        setMiniPlayerAlphaProgress(1f)
        // Expanded does not always mean the player covers the status
        // bar: the Peek sheet is wrap-content and sits below it, so
        // its status icons (and scrim) stay in the library appearance
        // instead of flipping to the player appearance here and back
        // on the next drag down.
        syncStatusBarWithPanelCoverage()
        if (pendingStatusBarLight != null || pendingNavigationBarLight != null) {
            // A reveal is still running: keep the bar icons synced to
            // it instead of flipping them the moment the panel opens.
            schedulePendingSystemBarAppearance()
        } else {
            navigationBarsShowingLibrary = false
            onPaletteColorChanged()
        }
        playerFragment?.onShow()
        hideSoftKeyboard()
        takeFocusToExpandedPanel()
    }

    private fun takeFocusToExpandedPanel() {
        val player = binding.playerContainer
        player.isFocusable = true
        player.isFocusableInTouchMode = true
        player.requestFocus()
    }

    private fun releaseExpandedPanelFocus() {
        val player = binding.playerContainer
        if (player.hasFocus()) {
            currentFocus?.clearFocus()
        }
        player.isFocusable = false
        player.isFocusableInTouchMode = false
    }

    protected fun updateTabs() {
        clearNavigationViewGestures()
        navigationView.menu.clear()
        val currentTabs: List<CategoryInfo> = Preferences.libraryCategories
        for (tab in currentTabs) {
            if (tab.visible) {
                val menu = tab.category
                navigationView.menu.add(0, menu.id, 0, menu.titleRes)
                    .setIcon(menu.iconRes)
            }
        }
        setupNavigationViewGestures()
        if (navigationView.menu.size == 1) {
            isInOneTabMode = true
            navigationView.isVisible = false
        } else {
            isInOneTabMode = false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupNavigationViewGestures() {
        if (!Preferences.holdTabToSearch)
            return

        val selectedCategories = Preferences.libraryCategories.filter { it.visible }
        for (info in selectedCategories) {
            val filterMode = SearchQuery.FilterMode.entries.firstOrNull {
                it.name == info.category.name
            }

            val gestureDetector = GestureDetector(this, object : SimpleOnGestureListener() {
                override fun onLongPress(e: MotionEvent) {
                    findNavController(R.id.fragment_container)
                        .navigate(R.id.nav_search, Bundle().apply {
                            putSerializable(SearchFragment.MODE, filterMode)
                        })
                }
            })
            navigationView.setItemOnTouchListener(info.category.id) { _: View, event: MotionEvent ->
                gestureDetector.onTouchEvent(event)
            }
        }
    }

    private fun clearNavigationViewGestures() {
        for (index in 0 until navigationView.menu.size) {
            navigationView.setItemOnTouchListener(navigationView.menu[index].itemId, null)
        }
    }

    private fun setMiniPlayerAlphaProgress(progress: Float) {
        if (progress < 0) return
        val alpha = 1 - progress
        miniPlayerFragment?.view?.alpha = 1 - (progress / 0.2F)
        miniPlayerFragment?.view?.isGone = alpha == 0f
        if (!resources.isLandscape) {
            binding.navigationView.translationY = progress * 500
            binding.navigationView.alpha = alpha
        }
        binding.playerContainer.alpha = (progress - 0.2F) / 0.2F
    }

    private fun cancelPendingSystemBarRunnables() {
        pendingLightStatusBar?.let { systemBarHandler.removeCallbacks(it) }
        pendingLightNavigationBar?.let { systemBarHandler.removeCallbacks(it) }
        pendingLightStatusBar = null
        pendingLightNavigationBar = null
    }

    private fun cancelPendingSystemBarAppearance() {
        cancelPendingSystemBarRunnables()
        pendingStatusBarLight = null
        pendingNavigationBarLight = null
    }

    /** (Re)schedules the pending bar flips for their remaining wait. */
    private fun schedulePendingSystemBarAppearance() {
        cancelPendingSystemBarRunnables()
        val now = android.os.SystemClock.elapsedRealtime()
        pendingNavigationBarLight?.let { light ->
            val delay = (pendingNavigationBarFlipAtMs - now).coerceAtLeast(0L)
            pendingLightNavigationBar = Runnable {
                pendingLightNavigationBar = null
                if (panelState == STATE_EXPANDED) {
                    pendingNavigationBarLight = null
                    navigationBarsShowingLibrary = false
                    setLightNavigationBar(light)
                }
            }.also { systemBarHandler.postDelayed(it, delay) }
        }
        pendingStatusBarLight?.let { light ->
            val delay = (pendingStatusBarFlipAtMs - now).coerceAtLeast(0L)
            pendingLightStatusBar = Runnable {
                pendingLightStatusBar = null
                if (panelState == STATE_EXPANDED &&
                    !isStatusBarUncovered(binding.sheetView)
                ) {
                    pendingStatusBarLight = null
                    statusBarsShowingLibrary = false
                    setLightStatusBar(light)
                }
                // If the sheet no longer covers the status bar (style
                // switched to Peek mid-reveal), keep the pending flip:
                // the library appearance stays, and covering the bar
                // again reschedules it via the coverage sync.
            }.also { systemBarHandler.postDelayed(it, delay) }
        }
    }

    /**
     * Called by the player fragment for every real enhanced scheme.
     * [revealDuration] is non-zero only when a circular reveal actually
     * started (or is still running), so the system-bar icon flip is
     * delayed to sync with the circle only in that case; otherwise the
     * icons flip immediately. [revealElapsed] is how much of that
     * reveal has already run when a duplicate or same-song scheme is
     * reported mid-reveal, so the flip stays due at the same moment
     * of the original reveal instead of being pushed later on every
     * report. The surface color is passed explicitly because this can
     * run before the activity's own scheme collector.
     */
    internal fun onEnhancedSchemeApplied(
        surfaceColor: Int,
        revealDuration: Long,
        revealElapsed: Long = 0L
    ) {
        paletteColor = surfaceColor
        onPaletteColorChanged(
            systemBarAnimDuration = revealDuration,
            systemBarAnimElapsed = revealElapsed
        )
    }

    private fun onPaletteColorChanged(
        systemBarAnimDuration: Long = 0L,
        systemBarAnimElapsed: Long = 0L
    ) {
        // A newer scheme supersedes any appearance flip still waiting
        // for a previous reveal. Panel collapse/expand does not: the
        // pending flip is kept and rescheduled on expand.
        cancelPendingSystemBarAppearance()
        val (lightStatusBar, lightNavigationBar) = playerBarAppearance()
        if (systemBarAnimDuration > 0L) {
            // The reveal starts at the play button, close to the
            // navigation bar and far from the status bar, and its
            // decelerate curve covers most of the distance early.
            // Flip each bar's icons roughly when the expanding
            // circle reaches it: navigation bar almost immediately,
            // status bar around halfway through the animation. The
            // pending flip is stored even while the panel is
            // collapsed, so expanding mid-reveal still waits for it.
            // Due times are anchored to the reveal's own start, not
            // to this report: a mid-reveal report (duplicate scheme)
            // passes the elapsed part so the flips stay due at the
            // same moments instead of drifting later each time. A
            // flip whose moment already passed is due immediately.
            val revealStartedAtMs =
                android.os.SystemClock.elapsedRealtime() - systemBarAnimElapsed
            pendingNavigationBarLight = lightNavigationBar
            pendingNavigationBarFlipAtMs = revealStartedAtMs + systemBarAnimDuration / 10
            pendingStatusBarLight = lightStatusBar
            pendingStatusBarFlipAtMs = revealStartedAtMs + systemBarAnimDuration / 2
            schedulePendingSystemBarAppearance()
        } else if (panelState == STATE_EXPANDED) {
            // The Peek sheet does not reach the status bar, so a new
            // palette must not flip its icons to the player appearance
            // while the library is still behind them. The navigation
            // bar is covered by every style, Peek included.
            if (isStatusBarUncovered(binding.sheetView)) {
                syncStatusBarWithPanelCoverage()
            } else {
                statusBarsShowingLibrary = false
                setLightStatusBar(lightStatusBar)
                syncStatusBarWithPanelCoverage()
            }
            navigationBarsShowingLibrary = false
            setLightNavigationBar(lightNavigationBar)
        }
    }

    /** Light-bar appearance for the player surface, per player style. */
    private fun playerBarAppearance(): Pair<Boolean, Boolean> {
        val isColorLight = paletteColor.isColorLight
        return when (nowPlayingScreen) {
            NowPlayingScreen.Default,
            NowPlayingScreen.Plain,
            NowPlayingScreen.Peek,
            NowPlayingScreen.M3,
            NowPlayingScreen.Expressive -> isColorLight to isColorLight
            NowPlayingScreen.FullCover -> false to isColorLight
            NowPlayingScreen.Gradient -> {
                val navigationbarColor = paletteColor.darkenColor
                isColorLight to navigationbarColor.isColorLight
            }
        }
    }

    /**
     * Whether the sheet's top edge is below the status bar, leaving
     * the library behind it. True for the wrap-content Peek sheet
     * even when expanded; a Peek sheet tall enough to reach the top
     * (small landscape screens) still counts as covering it.
     */
    private fun isStatusBarUncovered(
        bottomSheet: View,
        slideOffset: Float? = null
    ): Boolean {
        val statusBarHeight =
            windowInsets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
        return if (statusBarHeight > 0) {
            bottomSheet.top > statusBarHeight
        } else if (nowPlayingScreen == NowPlayingScreen.Peek) {
            true
        } else if (slideOffset != null) {
            slideOffset < 0.95f
        } else {
            panelState != STATE_EXPANDED
        }
    }

    /**
     * Keeps the status icons (and, once expanded, the contrast scrim)
     * matched to the surface actually behind the status bar. Only
     * threshold crossings flip the icons, so the Peek sheet — which
     * never covers the bar — no longer flip-flops between the library
     * appearance on drag down and the player appearance on expand.
     */
    private fun syncStatusBarWithPanelCoverage(
        bottomSheet: View = binding.sheetView,
        slideOffset: Float? = null
    ) {
        if (!::bottomSheetBehavior.isInitialized ||
            !::nowPlayingScreen.isInitialized
        ) {
            return
        }
        if (isStatusBarUncovered(bottomSheet, slideOffset)) {
            val justFlipped = !statusBarsShowingLibrary
            if (justFlipped) {
                statusBarsShowingLibrary = true
                setLightStatusBar()
            }
            if (panelState == STATE_EXPANDED) {
                // Settled with the library behind the bar (Peek):
                // the readability scrim belongs on. If the icons
                // only just flipped (style switched to Peek while
                // expanded), delay it until they settle, exactly
                // like the collapse restore; if they already matched
                // the library, it can come back immediately — unless
                // a delayed restore is already pending, which is
                // left to fire on its own schedule.
                if (justFlipped) {
                    scheduleScrimRestore()
                } else if (pendingScrimRestore == null) {
                    setSystemBarContrastEnforced(true)
                }
            }
        } else {
            if (statusBarsShowingLibrary) {
                statusBarsShowingLibrary = false
                // The player is covering the bar again: a delayed
                // scrim restore from a just-finished collapse must
                // not fire, and if it already did, the scrim comes
                // back off so it cannot draw a strip over the
                // player surface.
                cancelPendingScrimRestore()
                setSystemBarContrastEnforced(false)
                if (pendingStatusBarLight != null) {
                    schedulePendingSystemBarAppearance()
                } else {
                    setLightStatusBar(playerBarAppearance().first)
                }
            } else if (panelState == STATE_EXPANDED) {
                cancelPendingScrimRestore()
                setSystemBarContrastEnforced(false)
            }
        }
    }

    /**
     * Flips each bar's icons as the sliding panel stops covering it,
     * instead of waiting for the collapsed state. Waiting meant the
     * status icons sat in their player appearance over the library
     * for the whole slide, and the scrim restore at collapse then
     * flashed a light strip behind the bars. The status bar is
     * uncovered once the sheet's top edge passes below it; the
     * navigation bar once the player has faded out (its alpha reaches
     * zero at a slide offset of 0.2, see setMiniPlayerAlphaProgress).
     * Sliding back up flips the icons back to the player appearance,
     * unless a reveal flip is pending — that stays in charge so the
     * icons keep syncing with the circle.
     */
    private fun updateSystemBarsForSlide(bottomSheet: View, slideOffset: Float) {
        syncStatusBarWithPanelCoverage(bottomSheet, slideOffset)

        val navigationUncovered = slideOffset <= NAVIGATION_BAR_SLIDE_THRESHOLD
        if (navigationUncovered && !navigationBarsShowingLibrary) {
            navigationBarsShowingLibrary = true
            setLightNavigationBar()
        } else if (!navigationUncovered && navigationBarsShowingLibrary) {
            navigationBarsShowingLibrary = false
            if (pendingNavigationBarLight != null) {
                schedulePendingSystemBarAppearance()
            } else {
                setLightNavigationBar(playerBarAppearance().second)
            }
        }
    }

    private fun handleBackPress(): Boolean {
        if (panelState == STATE_EXPANDED || (panelState == STATE_SETTLING && panelStateBefore != STATE_EXPANDED)) {
            collapsePanel()
            return true
        }
        return false
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences, key: String?) {
        when (key) {
            TAB_TITLES_MODE -> navigationView.labelVisibilityMode = Preferences.bottomTitlesMode
            HOLD_TAB_TO_SEARCH -> {
                if (preferences.getBoolean(key, true)) {
                    setupNavigationViewGestures()
                } else {
                    clearNavigationViewGestures()
                }
            }
            LIBRARY_CATEGORIES -> updateTabs()
            NOW_PLAYING_SCREEN -> {
                chooseFragmentForTheme()
                slidingPanel.updateLayoutParams<ViewGroup.LayoutParams> {
                    height = if (nowPlayingScreen != NowPlayingScreen.Peek) {
                        ViewGroup.LayoutParams.MATCH_PARENT
                    } else {
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    }
                }
                miniPlayerFragment?.setupButtonStyle()
            }

            ADAPTIVE_CONTROLS -> miniPlayerFragment?.setupButtonStyle()
            ADD_EXTRA_CONTROLS -> miniPlayerFragment?.setupExtraControls()
            PROGRESS_BAR_STYLE -> miniPlayerFragment?.setUpProgressStyle()

            CAROUSEL_EFFECT,
            NOW_PLAYING_SMALL_IMAGE,
            PLAYER_BLUR_RADIUS,
            CIRCLE_PLAY_BUTTON -> {
                chooseFragmentForTheme()
            }

            NOW_PLAYING_IMAGE_CORNER_RADIUS -> {
                miniPlayerFragment?.setupImageStyle()
                chooseFragmentForTheme()
            }

            SWIPE_DOWN_TO_DISMISS -> bottomSheetBehavior.isHideable =
                Preferences.swipeDownToDismiss

            ENABLE_ROTATION_LOCK -> {
                requestedOrientation = if (preferences.getBoolean(key, false)) {
                    ActivityInfo.SCREEN_ORIENTATION_LOCKED
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }

            USE_FOLDER_ART -> {
                if (preferences.getBoolean(key, false) && !sam.hasGrant(StoragePurpose.COVERS)) {
                    launchOnboardIfNecessary(needsMusicFolderAccess = true)
                }
            }
        }
    }

    private fun launchOnboardIfNecessary(
        needsMusicFolderAccess: Boolean = false
    ) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(this)
        val onboardShown = preferences.getBoolean(ONBOARD_SHOWN, false)
        val params = if (onboardShown) {
            // Check permissions state
            val hasPermissions = hasPermissions()

            // Check music folders access state
            val isUseFolderArt = preferences.getBoolean(USE_FOLDER_ART, false)
            val hasMusicFolderAccess = sam.hasGrant(StoragePurpose.COVERS)
            val isFolderAccessRequired = (isUseFolderArt && !hasMusicFolderAccess)

            // Check music folders request state
            val musicFolderPromptShown = preferences.getBoolean(FOLDER_ART_PROMPT_SHOWN, false)
            val mayShowFolderAccessRequest =
                !musicFolderPromptShown || needsMusicFolderAccess || !hasPermissions

            OnboardParams(
                requestPermissions = !hasPermissions,
                requestMusicFolders = mayShowFolderAccessRequest && isFolderAccessRequired,
                mustBeCompleted = !hasPermissions
            )
        } else {
            OnboardParams()
        }
        if (!onboardShown || params.requestPermissions || params.requestMusicFolders) {
            if (params.requestMusicFolders) {
                preferences.edit { putBoolean(FOLDER_ART_PROMPT_SHOWN, true) }
            }
            startActivity(
                Intent(this, OnboardActivity::class.java)
                    .putExtra(OnboardActivity.EXTRA_ONBOARD_PARAMS, params)
            )
        }
    }

    private fun chooseFragmentForTheme() {
        nowPlayingScreen = Preferences.nowPlayingScreen

        val fragment: AbsPlayerFragment = when (nowPlayingScreen) {
            NowPlayingScreen.FullCover -> FullCoverPlayerFragment()
            NowPlayingScreen.Gradient -> GradientPlayerFragment()
            NowPlayingScreen.Peek -> PeekPlayerFragment()
            NowPlayingScreen.Plain -> PlainPlayerFragment()
            NowPlayingScreen.M3 -> M3PlayerFragment()
            NowPlayingScreen.Expressive -> ExpressivePlayerFragment()
            else -> DefaultPlayerFragment()
        }

        supportFragmentManager.commit {
            replace(R.id.player_container, fragment)
        }
        supportFragmentManager.executePendingTransactions()
        playerFragment = whichFragment(R.id.player_container)
        miniPlayerFragment = whichFragment(R.id.mini_player_container)
        miniPlayerFragment?.view?.setOnClickListener { expandPanel() }
    }

    private val bottomSheetCallback = object : BottomSheetCallback() {
        @SuppressLint("SwitchIntDef")
        override fun onStateChanged(bottomSheet: View, newState: Int) {
            if (panelStateCurrent != null) {
                panelStateBefore = panelStateCurrent
            }
            panelStateCurrent = newState
            when (newState) {
                STATE_EXPANDED -> onPanelExpanded()
                STATE_COLLAPSED -> onPanelCollapsed()
                STATE_HIDDEN -> {
                    onPanelHidden()
                    playerViewModel.clearQueue(QueueClearingBehavior.RemoveAllSongs)
                }
            }
        }

        override fun onSlide(bottomSheet: View, slideOffset: Float) {
            setMiniPlayerAlphaProgress(slideOffset)
            updateSystemBarsForSlide(bottomSheet, slideOffset)
        }
    }

    companion object {
        private const val BOTTOM_SHEET_HIDDEN = "is_bottom_sheet_hidden"

        // Long enough for the bar icon flip to settle (the scrim
        // flash it prevents faded over ~300ms), short enough that
        // the readability scrim is back promptly outside the player.
        private const val SCRIM_RESTORE_DELAY_MS = 350L

        // Slide offset at which the player has faded out over the
        // navigation bar: its alpha reaches zero at 0.2 (fully opaque
        // at 0.4), so the icons flip exactly when the player surface
        // is gone, not while it is still ~25% opaque over the bar.
        private const val NAVIGATION_BAR_SLIDE_THRESHOLD = 0.2f
    }
}
