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

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.AnimatedVectorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewAnimationUtils
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.CallSuper
import androidx.annotation.LayoutRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.os.postDelayed
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.navigation.findNavController
import androidx.navigation.fragment.findNavController
import androidx.navigation.navOptions
import coil3.load
import coil3.request.crossfade
import coil3.request.transformations
import coil3.size.Precision
import coil3.size.Scale
import com.commit451.coiltransformations.BlurTransformation
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.button.MaterialButton
import com.mardous.booming.MainActivity
import com.mardous.booming.R
import com.mardous.booming.core.MediaEventBus
import com.mardous.booming.core.model.MediaEvent
import com.mardous.booming.core.model.PaletteColor
import com.mardous.booming.core.model.action.NowPlayingAction
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.model.player.PlayerColorSchemeMode
import com.mardous.booming.core.model.player.PlayerTintTarget
import com.mardous.booming.data.local.EditTarget
import com.mardous.booming.data.model.Genre
import com.mardous.booming.data.model.Song
import com.mardous.booming.extensions.currentFragment
import com.mardous.booming.extensions.launchAndRepeatWithViewLifecycle
import com.mardous.booming.extensions.media.albumArtistName
import com.mardous.booming.extensions.media.displayArtistName
import com.mardous.booming.extensions.media.isArtistNameUnknown
import com.mardous.booming.extensions.navigation.albumDetailArgs
import com.mardous.booming.extensions.navigation.artistDetailArgs
import com.mardous.booming.extensions.navigation.findActivityNavController
import com.mardous.booming.extensions.navigation.genreDetailArgs
import com.mardous.booming.extensions.resources.animateBackgroundColor
import com.mardous.booming.extensions.resources.animateTintColor
import com.mardous.booming.extensions.resources.inflateMenu
import com.mardous.booming.extensions.resources.setMarquee
import com.mardous.booming.extensions.utilities.buildInfoString
import com.mardous.booming.extensions.whichFragment
import com.mardous.booming.ui.component.menu.newPopupMenu
import com.mardous.booming.ui.component.menu.onSongMenu
import com.mardous.booming.ui.dialogs.WebSearchDialog
import com.mardous.booming.ui.dialogs.playlists.AddToPlaylistDialog
import com.mardous.booming.ui.dialogs.songs.DeleteSongsDialog
import com.mardous.booming.ui.screen.equalizer.EqualizerFragment
import com.mardous.booming.ui.screen.equalizer.EqualizerFragmentArgs
import com.mardous.booming.ui.screen.library.LibraryViewModel
import com.mardous.booming.ui.screen.lyrics.LyricsEditorFragmentArgs
import com.mardous.booming.ui.screen.lyrics.LyricsFragment
import com.mardous.booming.ui.screen.player.PlayerGesturesController
import com.mardous.booming.ui.screen.player.PlayerGesturesController.GestureType
import com.mardous.booming.ui.screen.player.PlayerViewModel
import com.mardous.booming.ui.screen.player.cover.CoverPagerFragment
import com.mardous.booming.ui.screen.tageditor.SongTagEditorActivity
import com.mardous.booming.util.NOW_PLAYING_EXTRA_INFO
import com.mardous.booming.util.Preferences
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel

/** Settle crossfade for a pending surface color whose tints finished. */
private const val PENDING_SURFACE_SETTLE_MS = 300L

/**
 * @author Christians M. A. (mardous)
 */
abstract class AbsPlayerFragment(@LayoutRes layoutRes: Int) : Fragment(layoutRes),
    Toolbar.OnMenuItemClickListener,
    PlayerGesturesController.Listener,
    CoverPagerFragment.Callbacks {

    val playerViewModel: PlayerViewModel by activityViewModel()
    val libraryViewModel: LibraryViewModel by activityViewModel()

    protected val mediaEventBus: MediaEventBus by inject()

    private var gesturesController: PlayerGesturesController? = null
    private var coverFragment: CoverPagerFragment? = null

    protected abstract val colorSchemeMode: PlayerColorSchemeMode
    protected abstract val playerControlsFragment: AbsPlayerControlsFragment

    protected open val playerToolbar: Toolbar?
        get() = null

    protected open val blurView: ImageView?
        get() = null

    private var colorAnimatorSet: AnimatorSet? = null
    private var revealAnimator: Animator? = null
    private var revealView: View? = null
    // Clip flags of the reveal container and its ancestors, saved while a
    // reveal runs so they can be restored exactly afterwards.
    private var revealClipStates: List<Triple<ViewGroup, Boolean, Boolean>> = emptyList()
    // Song the last real (non-Unspecified) scheme belonged to, and whether
    // any real scheme has been applied since this view was created. The
    // first real scheme never reveals, and later schemes reveal only when
    // their song differs from this one.
    private var lastSchemeSongId: Long? = null
    private var lastSchemeQueueIndex: Int = -1
    private var lastRevealNonce: Long = 0L
    private var lastSurfaceColor: Int? = null
    // Last scheme actually applied, to skip duplicate emissions instead
    // of restarting the tint animations from scratch.
    private var lastAppliedScheme: PlayerColorScheme? = null
    private var hasAppliedRealScheme: Boolean = false
    // When the running reveal ends (uptime, the animator clock) and how long it
    // runs in total, so a duplicate scheme emission mid-reveal can
    // report how much of it has already elapsed and the system-bar
    // flips stay due at their original moments.
    private var revealEndsAtMs: Long = 0L
    private var revealDurationMs: Long = 0L
    // Newest surface color received while a reveal is running. The surface
    // is excluded from the tint animations during a reveal, so without
    // this the reveal would finish by setting its own (older) scheme's
    // color and the newer scheme's surface color would be lost until
    // another scheme arrives. Crossfaded to when the reveal finishes
    // naturally (instantly when the reveal is cancelled), over the
    // tint animation time still remaining at that point.
    private var pendingRevealSurfaceColor: Int? = null
    private var pendingSurfaceTintEndsAtMs: Long = 0L
    private var pendingSurfaceAnimatorScale: Float = 1f
    // Surface crossfade started at reveal finish, and the tint
    // animator set's effective (animator-scale-adjusted) timing.
    // Tracked so duplicate scheme emissions can report how much
    // surface animation is still running and the system-bar flips
    // stay synced even when no reveal is running.
    private var surfaceAnimator: Animator? = null
    private var surfaceAnimEndsAtMs: Long = 0L
    private var surfaceAnimDurationMs: Long = 0L
    private var tintEndsAtMs: Long = 0L
    private var tintDurationMs: Long = 0L
    // View-recreate catch-up: the first real scheme after recreation
    // can be a stale replay for the previous song, with the current
    // song's scheme only generated after. That catch-up scheme must
    // not reveal. Armed when the first scheme's tags clearly do not
    // match the current queue entry; cleared by the first scheme
    // that does match, or by a live transition meanwhile.
    private var firstSchemeCatchUpPending: Boolean = false
    private var catchUpTransitionCount: Long = -1L
    // Genuine-transition count (see PlayerViewModel) at the last applied
    // scheme, to tell a playlist edit that shifted the current song's
    // timeline index apart from next/previous between duplicate entries.
    private var lastAppliedTransitionCount: Long = -1L
    // Background catch-up suppression state, shared between the scheme
    // collector and the position collector: armed when the view returns
    // to STARTED, disarmed once the catch-up scheme is applied or the
    // user navigates live to a different queue entry. Both collectors
    // run on the main thread.
    private var backgroundSuppressArmed: Boolean = false
    private var backgroundRestartSongId: Long = -1L
    private var backgroundRestartIndex: Int = -1
    private var backgroundRestartNonce: Long = 0L
    private var backgroundRestartTransitionCount: Long = -1L
    private var backgroundChangedWhileAway: Boolean = false

    @CallSuper
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        onCreateChildFragments()
        onPrepareViewGestures(view)
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            mediaEventBus.eventFlow.filter { it == MediaEvent.FavoriteContentChanged }
                .collect {
                    updateIsFavorite(withAnim = true)
                }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            playerViewModel.currentSongFlow.collect {
                updateIsFavorite(withAnim = false)
            }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            // This block restarts every time the view comes back to
            // STARTED. The song may have changed (or repeated) while
            // the app was in the background, and applying that as a
            // fresh song change would run the circular reveal on
            // reopen. So the scheme that catches up to the state at
            // restart is applied without revealing. It is not always
            // the first emission: the replayed scheme can still be
            // the old song's, with the new one only generated after
            // resume (the cover pager was stopped too), so suppression
            // stays armed until a scheme matching the restart state
            // arrives. Later emissions are live again.
            //
            // The restart state is read from the queue/position state
            // flows, which the playback service keeps current even
            // while the UI is stopped; the current-song flow is only
            // subscribed while started and can still hold the song
            // from before the background stop. The entry is identified
            // by timeline index, so a shuffle toggle (visual position
            // change only) neither looks like a background change nor
            // disarms the suppression.
            // Snapshot the restart state in one synchronous pass on
            // the main thread (queue/position flows are updated by
            // the service on the main thread, and there is no
            // suspension between these reads), so the song, index,
            // nonce and transition count all describe the same
            // moment instead of straddling an update.
            val appliedSongId = lastSchemeSongId
            val appliedIndex = lastSchemeQueueIndex
            val appliedNonce = lastRevealNonce
            val appliedScheme = lastAppliedScheme
            val restartPosition = playerViewModel.position
            val restartQueue = playerViewModel.queue
            val restartIndex =
                restartPosition.getIndexForPosition(restartPosition.current)
            val restartSongId =
                restartQueue.getOrNull(restartPosition.current)?.id
                    ?: playerViewModel.currentSong.id
            // From the counter, not the scheme: a repeat restart
            // while an enhanced scheme was still generating bumps
            // the counter without publishing, and the catch-up
            // scheme will carry that nonce.
            val restartNonce = playerViewModel.revealNonce
            val restartTransitionCount = playerViewModel.genuineTransitionCount
            backgroundRestartIndex = restartIndex
            backgroundRestartSongId = restartSongId
            backgroundRestartNonce = restartNonce
            backgroundRestartTransitionCount = restartTransitionCount
            backgroundChangedWhileAway = hasAppliedRealScheme && (
                (appliedSongId != null && restartSongId != -1L &&
                    appliedSongId != restartSongId) ||
                    (appliedIndex != -1 && restartIndex != -1 &&
                        appliedIndex != restartIndex) ||
                    appliedNonce != restartNonce
                )
            backgroundSuppressArmed = hasAppliedRealScheme
            playerViewModel.colorSchemeFlow.collect { scheme ->
                // The catch-up scheme is tagged for exactly the
                // restart entry and carries at most the restart
                // nonce. An untagged scheme never matches (it could
                // be stale), and a nonce past the restart one is a
                // live repeat after reopen, which must reveal even
                // if the catch-up scheme was late or never came.
                val matchesRestartState =
                    scheme != PlayerColorScheme.Unspecified &&
                        restartSongId != -1L && restartIndex != -1 &&
                        scheme.songId == restartSongId &&
                        scheme.queueIndex == restartIndex &&
                        scheme.revealNonce <= restartNonce
                // The flow first replays the scheme from before the
                // background stop. When the song changed while away,
                // that replay is neither the catch-up scheme nor a
                // live navigation: it must not consume or disarm the
                // suppression, or the real catch-up scheme arriving
                // after it would reveal on reopen. It is still applied
                // with suppression so a reveal left running from
                // before the stop does not resume. The nonce must
                // match the applied scheme exactly: a same-song
                // scheme with the bumped restart nonce is the
                // repeat-while-away catch-up itself, and treating it
                // as a replay left suppression armed for a later,
                // unrelated reveal to be swallowed.
                val isAppliedReplay = backgroundChangedWhileAway &&
                    appliedScheme != null &&
                    scheme.songId == appliedSongId &&
                    scheme.queueIndex == appliedIndex &&
                    scheme.revealNonce == appliedNonce &&
                    isSameScheme(scheme, appliedScheme, ignoreTags = true)
                // A genuine transition since the snapshot means the
                // user (or auto-advance in front of them) moved live:
                // a scheme that is not the restart catch-up is live
                // and reveals, and suppression disarms. Without one,
                // a non-matching scheme can only be stale or still
                // catching up, so it is suppressed but does not
                // disarm. A matching scheme is suppressed either way
                // (a queue-replace sync on reconnect can count as a
                // transition without the user doing anything).
                val liveTransitionSinceRestart =
                    playerViewModel.genuineTransitionCount != restartTransitionCount
                val isLiveScheme = liveTransitionSinceRestart &&
                    !matchesRestartState && !isAppliedReplay
                val suppressReveal = backgroundSuppressArmed && !isLiveScheme &&
                    (isAppliedReplay || matchesRestartState ||
                        !backgroundChangedWhileAway || !liveTransitionSinceRestart)
                applyColorScheme(scheme, suppressReveal)?.start()
                if (backgroundSuppressArmed && !isAppliedReplay &&
                    (isLiveScheme || (suppressReveal && matchesRestartState))
                ) {
                    backgroundSuppressArmed = false
                }
            }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            // Disarm the background catch-up suppression as soon as the
            // user navigates live to a different queue entry, even if
            // that entry's scheme never publishes (rapid next/previous
            // drops stale scheme generations). Otherwise navigating
            // away and back to the restart song before its catch-up
            // scheme arrives would have that return suppressed as if
            // it were still the background catch-up. The position flow
            // is kept current by the service while stopped, so its
            // first emission after restart is the restart entry itself
            // and does not disarm; a shuffle toggle keeps the timeline
            // index and does not disarm either.
            playerViewModel.positionFlow.collect { position ->
                if (backgroundSuppressArmed) {
                    val index = position.getIndexForPosition(position.current)
                    if (index != -1 && index != backgroundRestartIndex) {
                        backgroundSuppressArmed = false
                    }
                }
            }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            combine(
                playerViewModel.currentSongFlow,
                playerViewModel.colorSchemeFlow
            ) { song, scheme -> Pair(song, scheme) }
                .filter { (song, scheme) -> song.id != -1L && scheme != PlayerColorScheme.Unspecified }
                .collect { (song, scheme) ->
                    applyBlur(song, scheme)
                }
        }
    }

    @CallSuper
    protected open fun onCreateChildFragments() {
        coverFragment = whichFragment(R.id.playerAlbumCoverFragment)
        coverFragment?.setCallbacks(this)
    }

    protected open fun onPrepareViewGestures(view: View) {
        gesturesController = PlayerGesturesController(
            context = view.context,
            acceptedGestures = setOf(
                GestureType.Fling(GestureType.Fling.DIRECTION_UP),
                GestureType.Fling(GestureType.Fling.DIRECTION_LEFT),
                GestureType.Fling(GestureType.Fling.DIRECTION_RIGHT)
            ),
            listener = this
        )
        view.setOnTouchListener(gesturesController)
    }

    internal fun inflateMenuInView(view: View?): PopupMenu? {
        if (view != null) {
            if (view is Toolbar) {
                view.inflateMenu(R.menu.menu_now_playing, this) {
                    onMenuInflated(it)
                }
            } else {
                val popupMenu = newPopupMenu(view, R.menu.menu_now_playing) {
                    onMenuInflated(it)
                }.also { popupMenu ->
                    popupMenu.setOnMenuItemClickListener { onMenuItemClick(it) }
                }
                view.setOnClickListener {
                    popupMenu.show()
                }
                return popupMenu
            }
        }
        return null
    }

    @CallSuper
    protected open fun onMenuInflated(menu: Menu) {}

    protected fun Menu.setShowAsAction(itemId: Int, mode: Int = MenuItem.SHOW_AS_ACTION_IF_ROOM) {
        findItem(itemId)?.setShowAsAction(mode)
    }

    override fun onMenuItemClick(menuItem: MenuItem): Boolean {
        val currentSong = playerViewModel.currentSong
        return when (menuItem.itemId) {
            R.id.action_playing_queue -> {
                onQuickActionEvent(NowPlayingAction.OpenPlayQueue)
                true
            }

            R.id.action_favorite -> {
                onQuickActionEvent(NowPlayingAction.ToggleFavoriteState)
                true
            }

            R.id.action_show_lyrics -> {
                onQuickActionEvent(NowPlayingAction.Lyrics)
                true
            }

            R.id.action_sound_settings -> {
                onQuickActionEvent(NowPlayingAction.SoundSettings)
                true
            }

            R.id.action_sleep_timer -> {
                onQuickActionEvent(NowPlayingAction.SleepTimer)
                true
            }

            R.id.action_tag_editor -> {
                onQuickActionEvent(NowPlayingAction.TagEditor)
                true
            }

            R.id.action_web_search -> {
                onQuickActionEvent(NowPlayingAction.WebSearch)
                true
            }

            R.id.action_go_to_album -> {
                onQuickActionEvent(NowPlayingAction.OpenAlbum)
                true
            }

            R.id.action_go_to_artist -> {
                onQuickActionEvent(NowPlayingAction.OpenArtist)
                true
            }

            R.id.action_go_to_genre -> {
                libraryViewModel.genreBySong(currentSong).observe(viewLifecycleOwner) { genre ->
                    goToGenre(requireActivity(), genre)
                }
                true
            }

            R.id.action_equalizer -> {
                if (currentFragment(R.id.fragment_container) is EqualizerFragment) {
                    (activity as? MainActivity)?.collapsePanel()
                } else {
                    goToDestination(
                        activity = requireActivity(),
                        destinationId = R.id.nav_equalizer,
                        args = EqualizerFragmentArgs.Builder()
                            .setFromPlayer(true)
                            .build()
                            .toBundle()
                    )
                }
                true
            }

            else -> currentSong.onSongMenu(this, menuItem)
        }
    }

    override fun gestureDetected(gestureType: GestureType): Boolean {
        return when (gestureType) {
            is GestureType.Tap -> onQuickActionEvent(Preferences.coverSingleTapAction)
            is GestureType.LongPress -> onQuickActionEvent(Preferences.coverLongPressAction)
            is GestureType.DoubleTap -> {
                when (gestureType.type) {
                    GestureType.DoubleTap.TYPE_LEFT_EDGE -> {
                        val action = Preferences.coverLeftDoubleTapAction
                            .takeIf { it != NowPlayingAction.Nothing }
                            ?: Preferences.coverDoubleTapAction

                        onQuickActionEvent(action)
                    }

                    GestureType.DoubleTap.TYPE_RIGHT_EDGE -> {
                        val action = Preferences.coverRightDoubleTapAction
                            .takeIf { it != NowPlayingAction.Nothing }
                            ?: Preferences.coverDoubleTapAction

                        onQuickActionEvent(action)
                    }

                    GestureType.DoubleTap.TYPE_CENTER -> {
                        onQuickActionEvent(Preferences.coverDoubleTapAction)
                    }

                    else -> false
                }
            }
            is GestureType.Fling -> {
                when (gestureType.direction) {
                    GestureType.Fling.DIRECTION_LEFT -> {
                        if (Preferences.isSwipeAnywhere) {
                            playerViewModel.seekToNext()
                            true
                        } else false
                    }

                    GestureType.Fling.DIRECTION_RIGHT -> {
                        if (Preferences.isSwipeAnywhere) {
                            playerViewModel.seekToPrevious()
                            true
                        } else false
                    }

                    GestureType.Fling.DIRECTION_UP -> {
                        if (Preferences.isSwipeUpQueue) {
                            findNavController().navigate(R.id.nav_queue)
                            true
                        } else false
                    }

                    else -> false
                }
            }
        }
    }

    override fun onColorChanged(color: PaletteColor, songId: Long, queueIndex: Int) {
        // A palette can arrive after this fragment detached; never
        // requireContext() from a callback.
        val context = context ?: return
        playerViewModel.generatePlayerScheme(
            context, colorSchemeMode, color, songId, queueIndex
        )
    }

    protected abstract fun getTintTargets(scheme: PlayerColorScheme): List<PlayerTintTarget>

    private fun applyColorScheme(
        scheme: PlayerColorScheme,
        suppressReveal: Boolean = false
    ): AnimatorSet? {
        // The initial Unspecified scheme is not a real scheme: it must
        // not count as the predecessor that makes the first real
        // scheme look like a song change, must not cancel a running
        // reveal, and must not tint everything transparent. Ignore
        // it entirely; the first real scheme paints from the layout
        // defaults.
        if (scheme == PlayerColorScheme.Unspecified) return null

        // Where playback actually is, from the service-kept queue /
        // position state. Used to spot a stale first scheme after
        // view recreation and to avoid consuming a genuine
        // transition count for a scheme belonging to an old entry.
        val currentPosition = playerViewModel.position
        val currentSongId = playerViewModel.queue
            .getOrNull(currentPosition.current)?.id ?: -1L
        val currentIndex =
            currentPosition.getIndexForPosition(currentPosition.current)
        val schemeIsTagged = scheme.songId != -1L || scheme.queueIndex != -1
        val schemeMismatchesCurrentEntry = schemeIsTagged && (
            (scheme.songId != -1L && currentSongId != -1L &&
                scheme.songId != currentSongId) ||
                (scheme.queueIndex != -1 && currentIndex != -1 &&
                    scheme.queueIndex != currentIndex)
            )
        val schemeMatchesCurrentEntry = schemeIsTagged &&
            !schemeMismatchesCurrentEntry &&
            (scheme.songId == currentSongId || scheme.queueIndex == currentIndex)

        // View-recreate catch-up (see firstSchemeCatchUpPending): a
        // stale first scheme arms suppression for the scheme that
        // catches up to the current entry, unless a live transition
        // happens meanwhile, in which case that scheme is live.
        if (!hasAppliedRealScheme && schemeMismatchesCurrentEntry &&
            currentSongId != -1L
        ) {
            firstSchemeCatchUpPending = true
            catchUpTransitionCount = playerViewModel.genuineTransitionCount
        }
        // Stale schemes arriving while catch-up is pending are
        // suppressed too (instant, no reveal between stale songs);
        // only the matching scheme clears the pending state.
        val suppressCatchUp = firstSchemeCatchUpPending &&
            (schemeMatchesCurrentEntry || schemeMismatchesCurrentEntry) &&
            playerViewModel.genuineTransitionCount == catchUpTransitionCount
        if (firstSchemeCatchUpPending && schemeMatchesCurrentEntry) {
            firstSchemeCatchUpPending = false
        }
        // First real scheme of a fresh view (cold start, style
        // switch, rotation) that already matches the current
        // entry: paint instantly. Crossfading from the new
        // layout's default colors flashed the wrong surface on
        // every style switch, and reporting a crossfade duration
        // for it flipped the bar icons late (FullCover reported
        // 0 and flipped them early). A stale first scheme still
        // goes through the catch-up suppression above.
        val instantFirstScheme = !hasAppliedRealScheme &&
            schemeMatchesCurrentEntry
        val effectiveSuppress = suppressReveal || suppressCatchUp ||
            instantFirstScheme

        // The scheme is tagged with the song it was generated for, because
        // it can arrive before or after the current-song state updates.
        // Reveal only on an actual song change: first load, theme/style
        // switches and palette regenerations for the same song never do.
        // Duplicate emission of the scheme already applied (same mode,
        // colors, song, index and nonce): keep the running tint /
        // reveal animations instead of restarting them, and just report
        // the surface animation time still remaining so the bar icons
        // stay synced. The transition count is deliberately not
        // refreshed here: a duplicate of the old entry's scheme
        // arriving after a genuine move to a duplicate entry would
        // otherwise make that move look like a playlist shift and
        // lose its reveal.
        if (hasAppliedRealScheme && isSameScheme(scheme, lastAppliedScheme)) {
            run {
                if (effectiveSuppress) {
                    // Replayed after a background stop: animations
                    // left running from before the stop must not
                    // resume and play out on reopen. Finishing them
                    // lands every color instantly.
                    cancelRevealAnimator()
                    colorAnimatorSet?.end()
                    colorAnimatorSet = null
                    tintEndsAtMs = 0L
                    tintDurationMs = 0L
                    surfaceAnimator?.end()
                    surfaceAnimator = null
                    surfaceAnimEndsAtMs = 0L
                    surfaceAnimDurationMs = 0L
                    (activity as? AbsSlidingMusicPanelActivity)
                        ?.onEnhancedSchemeApplied(scheme.surfaceColor, 0L)
                } else {
                    reportRunningSurfaceAnimation(scheme)
                }
            }
            return null
        }
        // Non-enhanced scheme with the same colors as the applied one,
        // only re-tagged for a new song (AppTheme colors do not depend
        // on the song): nothing to repaint, but the song tag must
        // still be updated, or a later switch to an enhanced mode for
        // this song would look like a song change and reveal.
        if (hasAppliedRealScheme && !scheme.mode.isEnhanced &&
            isSameScheme(scheme, lastAppliedScheme, ignoreTags = true)
        ) {
            lastAppliedScheme = scheme
            lastRevealNonce = scheme.revealNonce
            if (schemeMatchesCurrentEntry || !schemeIsTagged) {
                lastAppliedTransitionCount =
                    playerViewModel.genuineTransitionCount
            }
            if (scheme.songId != -1L) {
                lastSchemeSongId = scheme.songId
            }
            if (scheme.queueIndex != -1) {
                lastSchemeQueueIndex = scheme.queueIndex
            }
            return null
        }
        // An untagged scheme is never treated as the current song:
        // it cannot prove a song change (or a restart), so it never
        // reveals and never overwrites the known entry tags. The
        // current entry is only adopted as the baseline when no
        // baseline exists yet, so the next tagged scheme for the
        // same song does not reveal and a later song still does.
        val schemeSongId = scheme.songId.takeIf { it != -1L }
        // A song change is a different song, the same song at a different
        // timeline index (duplicate entries), or the same song restarted
        // by repeat-one (reveal nonce bumped). The index is structural,
        // so toggling shuffle (visual position change only) is not a
        // song change. A queue edit (reorder/add/remove) does shift the
        // current song's index without changing the song, though: that
        // index-only difference is not a song change either, unless a
        // genuine transition happened since the last applied scheme
        // (next/previous to a duplicate entry, then a reorder before
        // its scheme arrived — that reveal is real).
        val indexChanged = scheme.queueIndex != -1 &&
            lastSchemeQueueIndex != -1 &&
            lastSchemeQueueIndex != scheme.queueIndex
        val isPlaylistIndexShift = indexChanged &&
            schemeSongId != null && schemeSongId == lastSchemeSongId &&
            scheme.revealNonce == lastRevealNonce &&
            scheme.queueIndex == playerViewModel.playlistChangeIndex &&
            playerViewModel.playlistChangeTransitionCount ==
            lastAppliedTransitionCount
        val isSongChange = hasAppliedRealScheme && (
            (schemeSongId != null && lastSchemeSongId != null &&
                lastSchemeSongId != schemeSongId) ||
            (indexChanged && !isPlaylistIndexShift) ||
            (schemeIsTagged && scheme.revealNonce != lastRevealNonce)
        )
        // No reveal while the panel is collapsed/hidden or the view
        // is not shown: the circle would run invisibly (GPU waste)
        // and be mid-flight if the panel expands. The surface
        // crossfades via the tint animations instead, and the song
        // change is still consumed so expanding does not reveal.
        val panelState = (activity as? AbsSlidingMusicPanelActivity)?.panelState
        // Only a settled expanded (or half-expanded) panel reveals:
        // dragging/settling would run the circle unseen under the
        // sliding sheet, with the overshoot painting outside it.
        val revealEligible = view?.isShown == true &&
            (panelState == BottomSheetBehavior.STATE_EXPANDED ||
                panelState == BottomSheetBehavior.STATE_HALF_EXPANDED ||
                panelState == null)
        // effectiveSuppress is set for the scheme catching up after
        // a background stop or view recreation: the song change
        // happened while the player was away, so the new colors
        // apply instantly without a reveal or tint crossfade
        // playing out on reopen.
        val shouldReveal = scheme.mode.isEnhanced && isSongChange &&
            !effectiveSuppress && revealEligible
        val animatorScale = animatorDurationScale()
        val effectiveDurationMs =
            (scheme.mode.preferredAnimDuration * animatorScale).toLong()
        // A surface crossfade left over from a finished reveal is
        // superseded by this scheme.
        surfaceAnimator?.cancel()
        surfaceAnimator = null
        surfaceAnimEndsAtMs = 0L
        surfaceAnimDurationMs = 0L
        // Cancel the tint animations, but keep a running reveal alive when
        // this is just a same-song scheme emission: cancelling it would
        // finish the circle instantly and look like no animation at all.
        colorAnimatorSet?.cancel()
        colorAnimatorSet = null
        tintEndsAtMs = 0L
        tintDurationMs = 0L
        if (shouldReveal || effectiveSuppress || !scheme.mode.isEnhanced ||
            !revealEligible
        ) {
            cancelRevealAnimator()
        } else if (revealAnimator != null) {
            // Same-song scheme arriving mid-reveal (palette regeneration,
            // style switch): the surface is excluded from the tint
            // animations below, so remember its color for the reveal to
            // crossfade to instead of finishing with the older
            // scheme's color.
            pendingRevealSurfaceColor = scheme.surfaceColor
            pendingSurfaceTintEndsAtMs =
                android.os.SystemClock.uptimeMillis() + effectiveDurationMs
            pendingSurfaceAnimatorScale = animatorScale
        }
        val isFirstRealScheme = !hasAppliedRealScheme
        hasAppliedRealScheme = true
        lastAppliedScheme = scheme
        lastRevealNonce = scheme.revealNonce
        if (isFirstRealScheme || schemeMatchesCurrentEntry || !schemeIsTagged) {
            lastAppliedTransitionCount = playerViewModel.genuineTransitionCount
        }
        if (schemeSongId != null) {
            lastSchemeSongId = schemeSongId
        } else if (lastSchemeSongId == null && currentSongId != -1L) {
            lastSchemeSongId = currentSongId
        }
        if (scheme.queueIndex != -1) {
            lastSchemeQueueIndex = scheme.queueIndex
        } else if (lastSchemeQueueIndex == -1 && currentIndex != -1) {
            lastSchemeQueueIndex = currentIndex
        }
        val allTargets = getTintTargets(scheme)
        // Enhanced modes reveal the new surface color as a circle expanding
        // from the play button on a song change. The reveal layer sits
        // behind the player content, above the old surface color. While a
        // reveal is running, the surface stays out of the tint animations
        // so they don't fight the reveal's finishing color.
        val revealTarget = if (shouldReveal || revealAnimator != null) {
            allTargets.firstOrNull {
                it.isSurface && it.target is ViewGroup && it.target !is LinearLayout
            }
        } else {
            null
        }
        val surfaceCrossfades = revealTarget == null &&
            (allTargets.any { it.isSurface } ||
                (scheme.blurToken.isBlur && blurView != null))
        val tintAnimatorSet = AnimatorSet()
            .setDuration(scheme.mode.preferredAnimDuration)
            .apply {
                if (shouldReveal || revealAnimator != null) {
                    // Match the reveal's decelerate curve so the
                    // text/icon tints progress with the circle
                    // instead of on their own accelerate-decelerate
                    // curve. (Per-element arrival timing would need
                    // each target's distance from the play button;
                    // the shared curve is the cheap approximation.)
                    interpolator = DecelerateInterpolator(1.5f)
                }
                val tintTargets = allTargets
                    .filter { it !== revealTarget }
                    .mapTo(mutableListOf()) {
                    if (it.isSurface) {
                        it.target.animateBackgroundColor(it.newColor)
                    } else {
                        it.target.animateTintColor(
                            fromColor = it.oldColor,
                            toColor = it.newColor,
                            isForeground = it.isForeground,
                            isIconButton = it.isIcon
                        )
                    }
                }
                blurView?.let {
                    if (scheme.blurToken.isBlur) {
                        tintTargets.add(
                            it.animateTintColor(
                                fromColor = it.foregroundTintList?.defaultColor
                                    ?: Color.TRANSPARENT,
                                toColor = scheme.surfaceColor,
                                isForeground = true
                            )
                        )
                    }
                }
                playTogether(tintTargets)
            }
        colorAnimatorSet = tintAnimatorSet
        var reportDuration = 0L
        var reportElapsed = 0L
        if (shouldReveal && revealTarget != null &&
            startCircularReveal(revealTarget.target as ViewGroup, scheme)
        ) {
            // Report the animator-scale-adjusted duration: the
            // framework stretches the reveal by the system animator
            // duration scale, and the bar flips must stretch with it.
            reportDuration = effectiveDurationMs
            revealDurationMs = effectiveDurationMs
            revealEndsAtMs =
                android.os.SystemClock.uptimeMillis() + effectiveDurationMs
        } else if (revealAnimator != null) {
            // Same-song scheme while a reveal is still running: keep
            // the bar icons synced to that reveal instead of flipping
            // now. Report its full duration plus how much has already
            // elapsed, so the flips stay due at their original
            // moments rather than drifting later on every report.
            reportDuration = revealDurationMs
            reportElapsed = runningElapsedMs(revealDurationMs, revealEndsAtMs)
        } else if (!effectiveSuppress && surfaceCrossfades) {
            // No reveal, but the surface itself crossfades (style
            // switch, panel collapsed, no reveal target, and every
            // non-enhanced mode): report the crossfade duration so
            // the bar icons flip in sync with the surface behind
            // them instead of immediately, which left a
            // low-contrast window in non-enhanced modes. A reveal
            // that failed to start set the surface instantly and
            // correctly reports 0.
            reportDuration = effectiveDurationMs
        }
        val previousSurfaceColor = lastSurfaceColor
        lastSurfaceColor = scheme.surfaceColor
        // Mid-reveal same-song scheme: its surface is only pending
        // until the reveal finishes and crossfades to it, so the
        // bar appearance must keep syncing to the reveal's own
        // surface, not flip early to the pending color's
        // appearance over the still-old circle. The finish
        // crossfade reports the pending color when it starts.
        val reportSurfaceColor = if (revealAnimator != null &&
            pendingRevealSurfaceColor != null &&
            previousSurfaceColor != null && !shouldReveal
        ) {
            previousSurfaceColor
        } else {
            scheme.surfaceColor
        }
        (activity as? AbsSlidingMusicPanelActivity)
            ?.onEnhancedSchemeApplied(
                reportSurfaceColor, reportDuration, reportElapsed
            )
        if (effectiveSuppress) {
            // Catch-up colors land instantly: start and immediately
            // end the tint set so every target takes its final
            // color without a crossfade replaying on reopen.
            tintAnimatorSet.start()
            tintAnimatorSet.end()
            if (colorAnimatorSet === tintAnimatorSet) {
                colorAnimatorSet = null
            }
            return null
        }
        if (effectiveDurationMs > 0L) {
            tintDurationMs = effectiveDurationMs
            tintEndsAtMs =
                android.os.SystemClock.uptimeMillis() + effectiveDurationMs
        }
        return tintAnimatorSet
    }

    /**
     * System animator duration scale (developer options /
     * accessibility). The framework multiplies every animator
     * duration by it, so reported durations and end times must too.
     * 0 means animations finish instantly.
     */
    private fun animatorDurationScale(): Float {
        val context = view?.context ?: activity ?: return 1f
        return try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ).coerceAtLeast(0f)
        } catch (e: Exception) {
            1f
        }
    }

    /** How much of an animation ending at [endsAtMs] has elapsed. */
    private fun runningElapsedMs(durationMs: Long, endsAtMs: Long): Long {
        if (durationMs <= 0L || endsAtMs <= 0L) return 0L
        val remaining = (endsAtMs - android.os.SystemClock.uptimeMillis())
            .coerceAtLeast(0L)
        return (durationMs - remaining).coerceIn(0L, durationMs)
    }

    /**
     * Reports a duplicate enhanced scheme to the activity with the
     * running surface animation's full duration and elapsed part
     * (reveal first, then the post-reveal surface crossfade, then
     * the tint crossfade), so the bar icon flips stay synced to
     * the animation actually painting the surface.
     */
    private fun reportRunningSurfaceAnimation(scheme: PlayerColorScheme) {
        val now = android.os.SystemClock.uptimeMillis()
        val (duration, elapsed) = when {
            revealAnimator != null && revealEndsAtMs > now ->
                revealDurationMs to
                    runningElapsedMs(revealDurationMs, revealEndsAtMs)
            surfaceAnimator != null && surfaceAnimEndsAtMs > now ->
                surfaceAnimDurationMs to
                    runningElapsedMs(surfaceAnimDurationMs, surfaceAnimEndsAtMs)
            colorAnimatorSet != null && tintEndsAtMs > now ->
                tintDurationMs to runningElapsedMs(tintDurationMs, tintEndsAtMs)
            else -> 0L to 0L
        }
        (activity as? AbsSlidingMusicPanelActivity)
            ?.onEnhancedSchemeApplied(scheme.surfaceColor, duration, elapsed)
    }

    /**
     * Field-wise scheme equality (the token classes have no equals).
     * With [ignoreTags], the song/index/nonce tags are not
     * compared — only mode, colors and blur.
     */
    private fun isSameScheme(
        scheme: PlayerColorScheme,
        other: PlayerColorScheme?,
        ignoreTags: Boolean = false
    ): Boolean {
        if (other == null) return false
        return scheme.mode == other.mode &&
            scheme.surfaceColor == other.surfaceColor &&
            scheme.surfaceContainerColor == other.surfaceContainerColor &&
            scheme.primaryColor == other.primaryColor &&
            scheme.secondaryContainerColor == other.secondaryContainerColor &&
            scheme.onSurfaceColor == other.onSurfaceColor &&
            scheme.onSurfaceVariantColor == other.onSurfaceVariantColor &&
            (ignoreTags || (
                scheme.songId == other.songId &&
                    scheme.queueIndex == other.queueIndex &&
                    scheme.revealNonce == other.revealNonce
                )) &&
            scheme.blurToken.isBlur == other.blurToken.isBlur &&
            scheme.blurToken.blurRadius == other.blurToken.blurRadius
    }

    /** Returns true only if the circular reveal actually started. */
    private fun startCircularReveal(container: ViewGroup, scheme: PlayerColorScheme): Boolean {
        val root = view ?: return false
        // createCircularReveal on a detached view throws
        // IllegalStateException. A detached or unlaid-out container
        // just takes the new surface color instantly; the caller
        // reports duration 0 so the bar icons flip with it.
        if (container.width == 0 || container.height == 0 ||
            !container.isAttachedToWindow || !root.isAttachedToWindow
        ) {
            container.setBackgroundColor(scheme.surfaceColor)
            return false
        }
        val playButton = root.findViewById<View>(R.id.playPauseButton)
        // Material You surface colors are very muted, so a circle in the
        // plain surface color is almost invisible against the previous
        // song's surface. Start the circle in the more tinted surface
        // container color and settle into the exact surface color as it
        // expands, so the reveal is clearly visible but the final theme
        // color is unchanged.
        // Same when the surface color is unchanged or merely similar
        // (same song repeated/duplicated, or two Vibrant covers with
        // close background colors): a circle in a near-identical
        // color would be invisible against the previous surface.
        // Distinct Vibrant colors keep the verified plain-surface
        // start. If even the container color is close to the
        // previous surface, blend toward the on-surface color,
        // which by construction contrasts with the new surface.
        val previousSurface = lastSurfaceColor
            ?.takeIf { Color.alpha(it) != 0 }
        val surfaceTooSimilar = previousSurface != null &&
            ColorUtils.calculateContrast(scheme.surfaceColor, previousSurface) < 1.25
        val containerTooSimilar = previousSurface != null &&
            ColorUtils.calculateContrast(
                scheme.surfaceContainerColor, previousSurface
            ) < 1.2
        val revealStartColor = when {
            // Material You starts from the tinted container, but
            // when even that is close to the previous surface
            // (similar seeds) the circle was still faint; blend
            // toward the on-surface color like Vibrant does.
            containerTooSimilar ->
                ColorUtils.blendARGB(
                    scheme.surfaceColor, scheme.onSurfaceColor, 0.4f
                )
            scheme.mode == PlayerColorSchemeMode.MaterialYouEnhanced ->
                scheme.surfaceContainerColor
            !surfaceTooSimilar -> scheme.surfaceColor
            else -> scheme.surfaceContainerColor
        }
        // The player root uses the system-bar insets as padding. A normal
        // MATCH_PARENT child only fills the padded content area, so the
        // reveal stopped below the status bar and above the navigation
        // bar; those transparent-bar strips kept the old surface color
        // and then snapped to the new one when the reveal finished.
        // Give the overlay the container's full bounds instead: explicit
        // full size, shifted back over the padding, with clipping to the
        // padding disabled while it runs. The circle then expands under
        // both transparent system bars exactly as it does on the rest of
        // the player.
        //
        // Overshoot the bounds by a few dp on every side as well: on
        // device the exact-bounds overlay still left the topmost 1px
        // row of the status bar uncovered for the whole animation (it
        // only flipped when the container background was set at the
        // end), because the sheet/container top sits a hair below the
        // physical screen top. Extending past the container, with
        // ancestor clipping disabled while the reveal runs, covers
        // that strip too.
        val overshoot = (8 * container.resources.displayMetrics.density)
            .toInt().coerceAtLeast(8)
        val overlayWidth = container.width + overshoot * 2
        val overlayHeight = container.height + overshoot * 2
        val overlay = View(container.context).apply {
            setBackgroundColor(revealStartColor)
            // No explicit hardware layer: it would allocate a
            // full-screen bitmap for every reveal (and again on
            // rapid skips), while a solid color under a circular
            // clip is already drawn directly by the GPU pipeline.
            layoutParams = if (container is ConstraintLayout) {
                // Anchoring to the parent lands inside the inset
                // padding; negative margins pull the overlay back past
                // the physical top-left corner of the container. Anchor
                // with leftToLeft, not startToStart: in RTL locales
                // "start" is the right edge, which would shift the
                // overlay (and with it the reveal center) sideways,
                // while the center math below is in physical
                // left/top coordinates.
                ConstraintLayout.LayoutParams(overlayWidth, overlayHeight).apply {
                    leftToLeft = ConstraintLayout.LayoutParams.PARENT_ID
                    topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                    leftMargin = -container.paddingLeft - overshoot
                    topMargin = -container.paddingTop - overshoot
                }
            } else {
                ViewGroup.MarginLayoutParams(overlayWidth, overlayHeight).apply {
                    leftMargin = -container.paddingLeft - overshoot
                    topMargin = -container.paddingTop - overshoot
                }
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // The overshoot only paints if no ancestor clips it away, so
        // disable child/padding clipping from the container up to the
        // window root for the duration of the reveal.
        val clipStates = mutableListOf<Triple<ViewGroup, Boolean, Boolean>>()
        var ancestor: View? = container
        while (ancestor is ViewGroup) {
            clipStates.add(Triple(ancestor, ancestor.clipChildren, ancestor.clipToPadding))
            ancestor.clipChildren = false
            ancestor.clipToPadding = false
            ancestor = ancestor.parent as? View
        }
        revealClipStates = clipStates
        container.addView(overlay, 0)
        revealView = overlay

        // Reveal coordinates are in the overlay's own space, and the
        // overlay origin sits overshoot px above/left of the
        // container's origin. Round the half sizes instead of
        // truncating so the circle starts exactly at the play
        // button's center (majh borabor).
        // A missing, zero-size, hidden or transparent play button
        // has no meaningful center (its location can be stale), so
        // fall back to the container center. getLocationOnScreen
        // already accounts for translation; the half sizes are
        // scaled by the button's scale so a scaled button's visual
        // center is used, not its layout center.
        val containerLocation = IntArray(2).also { container.getLocationOnScreen(it) }
        val button = playButton?.takeIf {
            it.width > 0 && it.height > 0 && it.isShown &&
                it.alpha > 0f && it.isAttachedToWindow
        }
        val centerX: Int
        val centerY: Int
        if (button != null) {
            val buttonLocation = IntArray(2).also {
                button.getLocationOnScreen(it)
            }
            centerX = (Math.round(
                buttonLocation[0] - containerLocation[0] +
                    button.width * kotlin.math.abs(button.scaleX) / 2f
            ) + overshoot).coerceIn(0, overlayWidth)
            centerY = (Math.round(
                buttonLocation[1] - containerLocation[1] +
                    button.height * kotlin.math.abs(button.scaleY) / 2f
            ) + overshoot).coerceIn(0, overlayHeight)
        } else {
            centerX = overlayWidth / 2
            centerY = overlayHeight / 2
        }
        // Start from the center point itself, underneath the play button,
        // so the circle visibly grows out of the button's middle instead
        // of already starting at the button's edge.
        val startRadius = 0f
        val endRadius = maxOf(
            kotlin.math.hypot(centerX.toDouble(), centerY.toDouble()),
            kotlin.math.hypot(
                (overlayWidth - centerX).toDouble(),
                (overlayHeight - centerY).toDouble()
            ),
            kotlin.math.hypot((overlayWidth - centerX).toDouble(), centerY.toDouble()),
            kotlin.math.hypot(centerX.toDouble(), (overlayHeight - centerY).toDouble())
        ).toFloat()

        return try {
            val reveal = ViewAnimationUtils
                .createCircularReveal(overlay, centerX, centerY, startRadius, endRadius)
            // Frame-driven by the choreographer, so it stays smooth at the
            // display refresh rate (120 Hz included); the decelerate curve
            // keeps the expansion from looking mechanical.
            revealAnimator = AnimatorSet().apply {
                if (revealStartColor != scheme.surfaceColor) {
                    playTogether(
                        reveal,
                        ObjectAnimator.ofArgb(
                            overlay,
                            "backgroundColor",
                            revealStartColor,
                            scheme.surfaceColor
                        )
                    )
                } else {
                    play(reveal)
                }
                duration = scheme.mode.preferredAnimDuration
                interpolator = DecelerateInterpolator(1.5f)
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        finishCircularReveal(
                            container, scheme, overlay, animatePending = true
                        )
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        finishCircularReveal(
                            container, scheme, overlay, animatePending = false
                        )
                    }
                })
                start()
            }
            true
        } catch (e: IllegalStateException) {
            // The view detached between the check above and reveal
            // creation. Clean up the overlay/clip state and land on
            // the new surface color instantly instead of crashing.
            if (revealView === overlay) {
                container.removeView(overlay)
                revealClipStates.forEach { (group, clipChildren, clipToPadding) ->
                    group.clipChildren = clipChildren
                    group.clipToPadding = clipToPadding
                }
                revealClipStates = emptyList()
                revealView = null
                revealAnimator = null
            }
            container.setBackgroundColor(scheme.surfaceColor)
            false
        }
    }

    private fun finishCircularReveal(
        container: ViewGroup,
        scheme: PlayerColorScheme,
        overlay: View,
        animatePending: Boolean
    ) {
        // Idempotent: cancel also fires end, and a newer reveal may already
        // have replaced this overlay.
        if (revealView !== overlay) return
        val pendingColor = pendingRevealSurfaceColor
        val pendingTintEndsAtMs = pendingSurfaceTintEndsAtMs
        val pendingScale = pendingSurfaceAnimatorScale
        pendingRevealSurfaceColor = null
        pendingSurfaceTintEndsAtMs = 0L
        container.removeView(overlay)
        revealClipStates.forEach { (group, clipChildren, clipToPadding) ->
            group.clipChildren = clipChildren
            group.clipToPadding = clipToPadding
        }
        revealClipStates = emptyList()
        revealView = null
        revealAnimator = null
        revealEndsAtMs = 0L
        revealDurationMs = 0L
        if (pendingColor == null || pendingColor == scheme.surfaceColor ||
            !animatePending || pendingScale <= 0f
        ) {
            // Land on the newest surface color seen during the
            // reveal, not necessarily this reveal's own scheme
            // color. Instant when cancelled: a newer scheme/reveal
            // is taking over and needs the final color as its base.
            container.setBackgroundColor(pendingColor ?: scheme.surfaceColor)
            return
        }
        // A newer scheme arrived mid-reveal: its tints have been
        // crossfading while the surface was held by the reveal, so
        // snapping the surface to the pending color now would pop.
        // Crossfade from the reveal's settled color over the tint
        // time still remaining (at least a short settle if the
        // tints already finished), un-scaling the duration because
        // the framework applies the animator scale itself.
        container.setBackgroundColor(scheme.surfaceColor)
        val now = android.os.SystemClock.uptimeMillis()
        val remainingMs = (pendingTintEndsAtMs - now).coerceAtLeast(0L)
        // Cap the effective crossfade at the mode duration and
        // report that same capped value: previously the animator
        // was capped but the reported duration was not, so the
        // bar flip landed after the surface had settled.
        val crossfadeMs = (if (remainingMs > 0L) {
            remainingMs
        } else {
            PENDING_SURFACE_SETTLE_MS
        }).coerceAtMost(
            (scheme.mode.preferredAnimDuration * pendingScale).toLong()
                .coerceAtLeast(1L)
        )
        val animatorDurationMs = if (pendingScale > 0f) {
            (crossfadeMs / pendingScale).toLong()
        } else {
            crossfadeMs
        }.coerceIn(1L, scheme.mode.preferredAnimDuration)
        // The pending surface is only now actually painting:
        // report it with the crossfade duration so the bar icons
        // flip in sync with it (the mid-reveal report deliberately
        // kept the reveal's own surface).
        (activity as? AbsSlidingMusicPanelActivity)
            ?.onEnhancedSchemeApplied(pendingColor, crossfadeMs)
        val animator = ObjectAnimator.ofArgb(
            container, "backgroundColor", scheme.surfaceColor, pendingColor
        ).apply {
            duration = animatorDurationMs
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (surfaceAnimator === animation) {
                        surfaceAnimator = null
                        surfaceAnimEndsAtMs = 0L
                        surfaceAnimDurationMs = 0L
                    }
                }

                override fun onAnimationCancel(animation: Animator) {
                    if (surfaceAnimator === animation) {
                        surfaceAnimator = null
                        surfaceAnimEndsAtMs = 0L
                        surfaceAnimDurationMs = 0L
                    }
                }
            })
        }
        surfaceAnimator = animator
        surfaceAnimDurationMs = crossfadeMs
        surfaceAnimEndsAtMs = now + crossfadeMs
        animator.start()
    }

    private fun cancelRevealAnimator() {
        // Cancelling finishes the reveal instantly (see its listener), so the
        // surface is left with the previous scheme's color as the new base.
        revealAnimator?.cancel()
        revealAnimator = null
        revealView = null
        revealEndsAtMs = 0L
        revealDurationMs = 0L
        pendingRevealSurfaceColor = null
        pendingSurfaceTintEndsAtMs = 0L
    }

    private fun cancelColorAnimator() {
        colorAnimatorSet?.cancel()
        colorAnimatorSet = null
        tintEndsAtMs = 0L
        tintDurationMs = 0L
        surfaceAnimator?.cancel()
        surfaceAnimator = null
        surfaceAnimEndsAtMs = 0L
        surfaceAnimDurationMs = 0L
        cancelRevealAnimator()
    }

    private fun applyBlur(song: Song, scheme: PlayerColorScheme) {
        blurView?.let {
            if (scheme.blurToken.isBlur) {
                it.isVisible = true
                it.load(song) {
                    size(256)
                    precision(Precision.INEXACT)
                    scale(Scale.FILL)
                    memoryCacheKey("nowplaying:song:${song.id}")
                    crossfade(1000)
                    transformations(BlurTransformation(
                        context = it.context,
                        radius = scheme.blurToken.blurRadius.coerceIn(0f, 25f)
                    ))
                }
            } else {
                it.isGone = true
                it.setImageDrawable(null)
            }
        }
    }

    protected fun Menu.onLyricsVisibilityChang(lyricsVisible: Boolean) {
        val lyricsItem = findItem(R.id.action_show_lyrics)
        if (lyricsItem != null) {
            if (lyricsVisible) {
                lyricsItem.setIcon(getTintedDrawable(R.drawable.ic_lyrics_24dp))
                    .setTitle(R.string.action_hide_lyrics)
            } else {
                lyricsItem.setIcon(getTintedDrawable(R.drawable.ic_lyrics_outline_24dp))
                    .setTitle(R.string.action_show_lyrics)
            }
        }
    }

    override fun onLyricsVisibilityChange(animatorSet: AnimatorSet, lyricsVisible: Boolean) {
        playerToolbar?.menu?.onLyricsVisibilityChang(lyricsVisible)
    }

    override fun onDestroyView() {
        view?.setOnTouchListener(null)
        gesturesController?.release()
        gesturesController = null
        cancelColorAnimator()
        // A recreated view starts fresh: its first real scheme is a first
        // load again and must not reveal, even if the song changed while
        // the view was gone.
        hasAppliedRealScheme = false
        lastSchemeSongId = null
        lastSchemeQueueIndex = -1
        lastRevealNonce = 0L
        lastSurfaceColor = null
        lastAppliedScheme = null
        lastAppliedTransitionCount = -1L
        backgroundSuppressArmed = false
        backgroundRestartSongId = -1L
        backgroundRestartIndex = -1
        backgroundRestartNonce = 0L
        backgroundRestartTransitionCount = -1L
        backgroundChangedWhileAway = false
        revealEndsAtMs = 0L
        revealDurationMs = 0L
        pendingRevealSurfaceColor = null
        pendingSurfaceTintEndsAtMs = 0L
        surfaceAnimEndsAtMs = 0L
        surfaceAnimDurationMs = 0L
        tintEndsAtMs = 0L
        tintDurationMs = 0L
        firstSchemeCatchUpPending = false
        catchUpTransitionCount = -1L
        // Drop the cover callback so a palette arriving after this
        // view is gone cannot reach a detached fragment.
        coverFragment?.setCallbacks(null)
        coverFragment = null
        super.onDestroyView()
    }

    internal fun onQuickActionEvent(action: NowPlayingAction): Boolean {
        val currentSong = playerViewModel.currentSong
        return when (action) {
            NowPlayingAction.OpenAlbum -> {
                goToAlbum(requireActivity(), currentSong)
                true
            }

            NowPlayingAction.OpenArtist -> {
                goToArtist(requireActivity(), currentSong)
                true
            }

            NowPlayingAction.OpenPlayQueue -> {
                findNavController().navigate(R.id.nav_queue)
                true
            }

            NowPlayingAction.TogglePlayState -> {
                playerViewModel.togglePlayPause()
                true
            }

            NowPlayingAction.WebSearch -> {
                WebSearchDialog.create(currentSong).show(childFragmentManager, "WEB_SEARCH_DIALOG")
                true
            }

            NowPlayingAction.DeleteFromDevice -> {
                DeleteSongsDialog.create(currentSong).show(childFragmentManager, "DELETE_SONGS")
                true
            }

            NowPlayingAction.Lyrics -> {
                if (coverFragment?.isAllowedToLoadLyrics == true) {
                    coverFragment?.toggleLyrics()
                } else {
                    if (currentFragment(R.id.fragment_container) is LyricsFragment) {
                        (activity as? MainActivity)?.collapsePanel()
                    } else {
                        goToDestination(requireActivity(), R.id.nav_lyrics)
                    }
                }
                true
            }

            NowPlayingAction.LyricsEditor -> {
                goToDestination(
                    requireActivity(),
                    R.id.nav_lyrics_editor,
                    LyricsEditorFragmentArgs.Builder(currentSong)
                        .build()
                        .toBundle()
                )
                true
            }

            NowPlayingAction.AddToPlaylist -> {
                AddToPlaylistDialog.create(currentSong)
                    .show(childFragmentManager, "ADD_TO_PLAYLIST")
                true
            }

            NowPlayingAction.ToggleFavoriteState -> {
                toggleFavorite()
                true
            }

            NowPlayingAction.TagEditor -> {
                val tagEditorIntent = Intent(requireContext(), SongTagEditorActivity::class.java)
                tagEditorIntent.putExtra(AbsTagEditorActivity.EXTRA_TARGET, EditTarget.song(currentSong))
                startActivity(tagEditorIntent)
                true
            }

            NowPlayingAction.SleepTimer -> {
                findActivityNavController(R.id.fragment_container)
                    .navigate(R.id.nav_sleep_timer)
                true
            }

            NowPlayingAction.SoundSettings -> {
                findNavController().navigate(R.id.nav_sound_settings)
                true
            }

            NowPlayingAction.SeekBackward -> {
                playerViewModel.seekBack()
                true
            }

            NowPlayingAction.SeekForward -> {
                playerViewModel.seekForward()
                true
            }

            NowPlayingAction.Nothing -> false
        }
    }

    @CallSuper
    open fun onShow() {
        coverFragment?.showLyrics()
        playerControlsFragment.onShow()
    }

    @CallSuper
    open fun onHide() {
        coverFragment?.hideLyrics()
        playerControlsFragment.onHide()
    }

    protected fun getTintedDrawable(
        drawableRes: Int,
        color: Int = playerViewModel.colorScheme.onSurfaceColor
    ) = AppCompatResources.getDrawable(requireContext(), drawableRes).also {
        it?.setTint(color)
    }

    protected open fun onIsFavoriteChanged(isFavorite: Boolean, withAnimation: Boolean) {
        playerToolbar?.menu?.setIsFavorite(isFavorite, withAnimation)
    }

    private fun updateIsFavorite(song: Song = playerViewModel.currentSong, withAnim: Boolean = false) {
        libraryViewModel.isSongFavorite(song).observe(viewLifecycleOwner) { isFavorite ->
            onIsFavoriteChanged(isFavorite, withAnim)
        }
    }

    private fun toggleFavorite() {
        playerViewModel.toggleFavorite()
    }

    fun setMarquee(vararg textView: TextView?, marquee: Boolean) {
        val scrollingTextEnabled = Preferences.enableScrollingText
        textView.forEach { it?.setMarquee(marquee && scrollingTextEnabled) }
    }

    fun MaterialButton.setIsFavorite(isFavorite: Boolean, withAnimation: Boolean) {
        /*
        val iconRes = if (withAnimation) {
            if (isFavorite) R.drawable.avd_favorite else R.drawable.avd_unfavorite
        } else {
            if (isFavorite) R.drawable.ic_favorite_24dp else R.drawable.ic_favorite_outline_24dp
        }
         */
        // There's a bug in the Material Components library that affects the
        // icon animation on a MaterialButton, so for now, we'll change the
        // icon in a simple way.
        val iconRes = if (isFavorite) R.drawable.ic_favorite_24dp else R.drawable.ic_favorite_outline_24dp
        icon = ContextCompat.getDrawable(context, iconRes).also { drawable ->
            if (drawable is AnimatedVectorDrawable) {
                drawable.start()
            }
        }
    }

    protected fun Menu.setIsFavorite(isFavorite: Boolean, withAnimation: Boolean) {
        val iconRes = if (withAnimation) {
            if (isFavorite) R.drawable.avd_favorite else R.drawable.avd_unfavorite
        } else {
            if (isFavorite) R.drawable.ic_favorite_24dp else R.drawable.ic_favorite_outline_24dp
        }
        val titleRes = if (isFavorite) R.string.action_remove_from_favorites else R.string.action_add_to_favorites

        findItem(R.id.action_favorite)?.apply {
            setTitle(titleRes)
            icon = getTintedDrawable(iconRes).also {
                if (it is AnimatedVectorDrawable) {
                    it.start()
                }
            }
        }
    }

    fun setViewAction(view: View, action: NowPlayingAction) {
        view.setOnClickListener { onQuickActionEvent(action) }
    }

    fun getSongArtist(song: Song): CharSequence {
        val artistName = if (Preferences.preferAlbumArtistName) {
            song.albumArtistName().displayArtistName()
        } else {
            song.displayArtistName()
        }
        if (Preferences.displayAlbumTitle) {
            return buildInfoString(artistName, song.albumName)
        }
        return artistName
    }

    fun isExtraInfoEnabled(): Boolean =
        Preferences.displayExtraInfo && Preferences.getExtraInfoContent(
            NOW_PLAYING_EXTRA_INFO,
            Preferences.getDefaultNowPlayingInfo()
        ).any { it.isEnabled }

    fun getNextSongInfo(nextSong: Song): String {
        return if (nextSong != Song.emptySong) {
            if (!nextSong.isArtistNameUnknown()) {
                getString(R.string.next_song_x_by_artist_x, nextSong.title, nextSong.displayArtistName())
            } else {
                getString(R.string.next_song_x, nextSong.title)
            }
        } else {
            getString(R.string.list_end)
        }
    }
}

fun goToArtist(activity: Activity, song: Song) {
    goToDestination(
        activity,
        R.id.nav_artist_detail,
        artistDetailArgs(song),
        removeTransition = true,
        singleTop = false
    )
}

fun goToAlbum(activity: Activity, song: Song) {
    goToDestination(
        activity,
        R.id.nav_album_detail,
        albumDetailArgs(song.albumId),
        removeTransition = true,
        singleTop = false
    )
}

fun goToGenre(activity: Activity, genre: Genre) {
    goToDestination(
        activity,
        R.id.nav_genre_detail,
        genreDetailArgs(genre),
        singleTop = false
    )
}

fun goToDestination(
    activity: Activity,
    destinationId: Int,
    args: Bundle? = null,
    removeTransition: Boolean = false,
    singleTop: Boolean = true
) {
    if (activity !is MainActivity) return
    activity.apply {
        if (removeTransition) {
            // Remove exit transition of current fragment, so
            // it doesn't exit with a weird transition
            currentFragment(R.id.fragment_container)?.exitTransition = null
        }

        //Hide Bottom Bar First, else Bottom Sheet doesn't collapse fully
        setBottomNavVisibility(false)
        if (getBottomSheetBehavior().state == BottomSheetBehavior.STATE_EXPANDED) {
            collapsePanel()
        }

        Handler(Looper.getMainLooper()).postDelayed(250) {
            val navOptions = when {
                singleTop -> navOptions { launchSingleTop = true }
                else -> null
            }
            findNavController(R.id.fragment_container)
                .navigate(destinationId, args, navOptions)
        }
    }
}