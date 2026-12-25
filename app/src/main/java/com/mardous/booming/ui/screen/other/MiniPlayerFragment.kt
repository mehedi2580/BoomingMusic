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

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.text.style.ForegroundColorSpan
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.preference.PreferenceManager
import coil3.SingletonImageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.mardous.booming.R
import com.mardous.booming.coil.songImage
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.model.player.ProgressBarStyle
import com.mardous.booming.core.model.player.ProgressState
import com.mardous.booming.core.model.theme.NowPlayingButtonStyle
import com.mardous.booming.core.palette.PaletteProcessor
import com.mardous.booming.data.model.Song
import com.mardous.booming.databinding.FragmentMiniPlayerBinding
import com.mardous.booming.extensions.isNightMode
import com.mardous.booming.extensions.isTablet
import com.mardous.booming.extensions.launchAndRepeatWithViewLifecycle
import com.mardous.booming.extensions.media.displayArtistName
import com.mardous.booming.extensions.resolveColor
import com.mardous.booming.extensions.systemContrast
import com.mardous.booming.extensions.resources.*
import com.mardous.booming.ui.component.base.SkipButtonTouchHandler
import com.mardous.booming.ui.component.base.SkipButtonTouchHandler.Companion.DIRECTION_NEXT
import com.mardous.booming.ui.component.base.SkipButtonTouchHandler.Companion.DIRECTION_PREVIOUS
import com.mardous.booming.ui.screen.player.PlayerViewModel
import com.mardous.booming.util.IGNORE_MEDIA_STORE
import com.mardous.booming.util.NOW_PLAYING_SCREEN
import com.mardous.booming.util.PROGRESS_BAR_STYLE
import com.mardous.booming.util.Preferences
import com.mardous.booming.util.SQUIGGLY_SEEK_BAR
import com.mardous.booming.util.USE_FOLDER_ART
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import kotlin.math.abs
import kotlin.math.roundToInt

class MiniPlayerFragment : Fragment(R.layout.fragment_mini_player),
    View.OnClickListener, SkipButtonTouchHandler.Callback,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val playerViewModel: PlayerViewModel by activityViewModel()

    private var _binding: FragmentMiniPlayerBinding? = null
    private val binding get() = _binding!!

    private lateinit var primaryColorSpan: ForegroundColorSpan
    private lateinit var secondaryColorSpan: ForegroundColorSpan

    private val buttonStyle: NowPlayingButtonStyle
        get() = if (Preferences.adaptiveControls) {
            Preferences.nowPlayingScreen.buttonStyle
        } else {
            NowPlayingButtonStyle.Normal
        }

    private var disposable: Disposable? = null

    // Mini player title color, this fragment's own code (separate
    // from the song lists / Search / Files / Queue on purpose, so
    // a change here cannot break their indicator and vice versa).
    // Same rule as the lists: Material You (and Enhanced) uses
    // the Material You primary color, Vibrant (and Enhanced) uses
    // the player title color, every other mode uses blue.
    private var defaultTitleColor: Int? = null
    private var lastCoverSongId: Long = Long.MIN_VALUE
    private var lastCoverDateModified: Long = Long.MIN_VALUE
    private var lastCoverAlbumId: Long = Long.MIN_VALUE
    // Real title colors by song+mode+background, so replaying a
    // song (or skipping to a precomputed neighbour) paints its
    // actual color immediately instead of waiting for scheme
    // generation again.
    private val titleColorCache = mutableMapOf<TitleColorCacheKey, Int>()
    private val precomputingKeys = mutableSetOf<TitleColorCacheKey>()
    private val precomputeJobs =
        mutableMapOf<TitleColorCacheKey, Job>()
    // Palette extraction is CPU work; cap it so neighbour
    // precompute does not compete with the player's own scheme
    // generation.
    private val precomputeSemaphore = Semaphore(3)

    // mode is the color FAMILY (MaterialYou / VibrantColor):
    // the Enhanced variants generate identical colors (base
    // scheme plus a reveal), so keying by the exact mode made
    // toggling Enhanced miss every cached/precomputed color
    // and blink through the pending default. Cover-source
    // preferences and the system contrast (which feeds the
    // dynamic scheme) are part of the key too: changing them
    // changes the cover/palette a color was derived from, and
    // a stale entry would otherwise stick until eviction.
    private data class TitleColorCacheKey(
        val songId: Long,
        val mode: PlayerColorScheme.Mode,
        val background: Int,
        val rawDateModified: Long,
        val isNightMode: Boolean,
        val ignoreMediaStore: Boolean,
        val useFolderArt: Boolean,
        val contrastBucket: Int
    )

    private fun titleColorFamily(
        mode: PlayerColorScheme.Mode
    ): PlayerColorScheme.Mode = when (mode) {
        PlayerColorScheme.Mode.MaterialYouEnhanced ->
            PlayerColorScheme.Mode.MaterialYou
        PlayerColorScheme.Mode.VibrantColorEnhanced ->
            PlayerColorScheme.Mode.VibrantColor
        else -> mode
    }

    private fun isThemeTitleMode(mode: PlayerColorScheme.Mode): Boolean =
        mode == PlayerColorScheme.Mode.MaterialYou ||
            mode == PlayerColorScheme.Mode.MaterialYouEnhanced ||
            mode == PlayerColorScheme.Mode.VibrantColor ||
            mode == PlayerColorScheme.Mode.VibrantColorEnhanced

    /**
     * The mini player sits on the bottom sheet, whose
     * container color is surfaceContainerLow, not the
     * library surface: contrast must be adjusted against
     * the color actually behind the title.
     */
    private fun titleBackground(): Int = requireContext().resolveColor(
        com.google.android.material.R.attr.colorSurfaceContainerLow
    )

    private fun titleColorCacheKey(
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int
    ): TitleColorCacheKey {
        val ctx = requireContext()
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        return TitleColorCacheKey(
            songId = song.id,
            mode = titleColorFamily(mode),
            background = background,
            rawDateModified = song.rawDateModified,
            isNightMode = ctx.isNightMode,
            ignoreMediaStore = prefs.getBoolean(IGNORE_MEDIA_STORE, true),
            useFolderArt = prefs.getBoolean(USE_FOLDER_ART, false),
            contrastBucket = (ctx.systemContrast * 10).roundToInt()
        )
    }

    // Song whose queue ended (STATE_ENDED, not playing) and
    // stayed ended: its title goes back to the default color
    // instead of looking paused forever. Latched only after
    // the ended state persists for the same song (see the
    // collector in onViewCreated), so a song change out of
    // the ended state never flickers through the default.
    private var endedSongId: Long = Long.MIN_VALUE

    private data class PlaybackSnapshot(
        val songId: Long,
        val playbackState: Int,
        val playWhenReady: Boolean,
        val isPlaying: Boolean
    )

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentMiniPlayerBinding.bind(view)
        binding.progressBar.installWavyAnimatorCleanup()
        // Captured before any title color is applied, so an empty
        // queue can restore the layout's own title color.
        defaultTitleColor = binding.songTitle.currentTextColor
        lastCoverSongId = Long.MIN_VALUE
        lastCoverDateModified = Long.MIN_VALUE
        lastCoverAlbumId = Long.MIN_VALUE
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            // Song and scheme in one collector: the new title and
            // its color are applied together, so the new title is
            // never drawn for a frame in the previous song's
            // color while the scheme for this song is still
            // being generated. Pending (no cached/precomputed
            // color yet) it keeps the default title color.
            combine(
                playerViewModel.currentSongFlow,
                playerViewModel.colorSchemeFlow
            ) { currentSong, scheme -> currentSong to scheme }
                .collect { (currentSong, scheme) ->
                    val currentBinding = _binding ?: return@collect
                    // Scheme-only emissions (reveal nonce, retag)
                    // must not reload the cover; a real song or
                    // cover change still does.
                    if (currentSong.id != lastCoverSongId ||
                        currentSong.rawDateModified != lastCoverDateModified ||
                        currentSong.albumId != lastCoverAlbumId
                    ) {
                        lastCoverSongId = currentSong.id
                        lastCoverDateModified = currentSong.rawDateModified
                        lastCoverAlbumId = currentSong.albumId
                        disposable = currentBinding.image.songImage(currentSong)
                    }
                    currentBinding.songTitle.setMarqueeText(currentSong.title)
                    currentBinding.songArtist.setMarqueeText(
                        currentSong.displayArtistName()
                    )
                    applyTitleColor(currentSong, scheme)
                }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            // Precompute title colors for the current song and its
            // queue neighbours, so next/previous/auto-advance
            // paints the real color directly. Without this a
            // first-time song would paint the default color
            // while its scheme generates and then jump to the
            // real color. Dedupe inside makes repeat queue
            // emissions cheap.
            playerViewModel.queueStateFlow.collect { queueState ->
                precomputeNeighbourTitleColors(
                    queueState.queue, queueState.position.current
                )
            }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            combine(
                playerViewModel.progressFlow,
                playerViewModel.durationFlow
            ) { progress, duration -> ProgressState(progress, duration) }
                .filter { progress -> progress.mayUpdateUI }
                .collectLatest {
                    // Clamp instead of overflowing Int on very long
                    // media; negative/unset duration collapses to 0.
                    val total = it.total.coerceIn(0L, Int.MAX_VALUE.toLong())
                    binding.progressBar.max = total.toInt()
                    binding.progressBar.setProgressCompat(
                        it.progress.coerceIn(0L, total).toInt(), true
                    )
                }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            playerViewModel.isPlayingFlow.collect { isPlaying ->
                updatePlayPause(isPlaying, buttonStyle)
            }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            // Ended vs paused/buffering. Natural queue end
            // keeps playWhenReady=true (ExoPlayer does not
            // clear it), so ended is STATE_ENDED + not
            // actually playing; playWhenReady is in the
            // combine so a play/pause intent change restarts
            // the latch window. The short delay + same-song
            // recheck is the transition guard: tapping a new
            // song (or replaying) out of the ended state
            // changes the song/state inside the window and
            // collectLatest cancels the latch, so the new
            // title never flickers default -> color beyond
            // the normal pending rule. Buffering (with or
            // without playWhenReady) and IDLE with a current
            // song are paused-like and keep the color.
            combine(
                playerViewModel.currentSongFlow,
                playerViewModel.playbackStateFlow,
                playerViewModel.playWhenReadyFlow,
                playerViewModel.isPlayingFlow
            ) { song, state, playWhenReady, isPlaying ->
                PlaybackSnapshot(song.id, state, playWhenReady, isPlaying)
            }.collectLatest { snapshot ->
                val songId = snapshot.songId
                val state = snapshot.playbackState
                val playWhenReady = snapshot.playWhenReady
                val isPlaying = snapshot.isPlaying
                updateTitleStateDescription(
                    songId, state, playWhenReady, isPlaying
                )
                if (state == Player.STATE_ENDED && !isPlaying &&
                    songId != -1L
                ) {
                    if (endedSongId != songId) {
                        delay(ENDED_LATCH_DELAY_MS)
                        // Still the same song, still ended:
                        // latch and repaint default. Any
                        // change above cancels this via
                        // collectLatest before it lands.
                        if (playerViewModel.currentSong.id == songId &&
                            playerViewModel.playbackState ==
                            Player.STATE_ENDED &&
                            !playerViewModel.isPlaying
                        ) {
                            endedSongId = songId
                            applyTitleColor(
                                playerViewModel.currentSong,
                                playerViewModel.colorScheme
                            )
                            updateTitleStateDescription(
                                songId, state, playWhenReady, isPlaying
                            )
                        }
                    }
                } else if (endedSongId != Long.MIN_VALUE) {
                    endedSongId = Long.MIN_VALUE
                    applyTitleColor(
                        playerViewModel.currentSong,
                        playerViewModel.colorScheme
                    )
                }
            }
        }
        primaryColorSpan = textColorPrimary().toForegroundColorSpan()
        secondaryColorSpan = textColorSecondary().toForegroundColorSpan()
        setupImageStyle()
        setUpButtons()
        setUpProgressStyle()
        Preferences.registerOnSharedPreferenceChangeListener(this)
        view.setOnTouchListener { _, event ->
            Preferences.miniPlayerSwipeToSkip && flingPlayBackController.onTouchEvent(event)
        }
    }

    override fun onResume() {
        super.onResume()
        // The progress style may have changed while this fragment was
        // paused (e.g. in Settings, where the preference-change listener
        // in the activity is not guaranteed to reach us); re-read it
        // instead of showing the stale wavy/flat state until the next
        // play/pause change.
        if (_binding != null) {
            setUpProgressStyle()
            // The color mode may have changed in Settings while
            // paused; re-apply instead of keeping the old mode's
            // title color until the next song change, and
            // precompute the neighbours in the (possibly new)
            // mode so the next skip does not land on the
            // pending default.
            applyTitleColor(playerViewModel.currentSong, playerViewModel.colorScheme)
            val queueState = playerViewModel.queueStateFlow.value
            precomputeNeighbourTitleColors(
                queueState.queue, queueState.position.current
            )
        }
    }

    fun setupImageStyle() {
        val cornerRadius = Preferences.getNowPlayingImageCornerRadius(requireContext())
        binding.image.setCornerRadius((cornerRadius / 2).toFloat())
    }

    private fun setUpButtons() {
        setupButtonStyle()
        setupExtraControls()
        binding.actionNext.setOnTouchListener(SkipButtonTouchHandler(DIRECTION_NEXT, this))
        binding.actionPrevious.setOnTouchListener(SkipButtonTouchHandler(DIRECTION_PREVIOUS, this))
        binding.actionPlayPause.setOnClickListener(this)
    }

    fun setUpProgressStyle() {
        val currentBinding = _binding ?: return
        val isWavy = playerViewModel.isPlaying &&
            Preferences.progressBarStyle == ProgressBarStyle.Squiggly
        currentBinding.progressBar.setAnimatedWave(isWavy)
        currentBinding.progressBar.setWavy(isWavy)
    }

    override fun onSharedPreferenceChanged(
        sharedPreferences: SharedPreferences,
        key: String?
    ) {
        // Preference writes can arrive on a background thread
        // (e.g. backup restore applying values off the main
        // thread); everything below touches views, so hop to
        // the main thread first.
        val currentBinding = _binding ?: return
        currentBinding.root.post {
            if (_binding == null) return@post
            if (key == PROGRESS_BAR_STYLE || key == SQUIGGLY_SEEK_BAR) {
                setUpProgressStyle()
            }
            // Color mode (per now-playing style), the style
            // itself, or a cover-source preference changed:
            // repaint the title for the new mode/cover right
            // away instead of waiting for the regenerated
            // scheme, and precompute the current song AND its
            // neighbours in the new mode so neither the
            // pending default nor a skip right after the
            // switch shows it longer than needed.
            if (key == NOW_PLAYING_SCREEN ||
                key == IGNORE_MEDIA_STORE ||
                key == USE_FOLDER_ART ||
                key == Preferences.getNowPlayingColorSchemeKey(
                    Preferences.nowPlayingScreen
                )
            ) {
                if (context != null) {
                    cancelStalePrecomputeJobs()
                    val currentSong = playerViewModel.currentSong
                    applyTitleColor(currentSong, playerViewModel.colorScheme)
                    val queueState = playerViewModel.queueStateFlow.value
                    precomputeNeighbourTitleColors(
                        queueState.queue, queueState.position.current
                    )
                    precomputeTitleColor(currentSong)
                }
            }
        }
    }

    /**
     * Cancel precompute jobs whose key no longer matches the
     * current mode family / background / cover-source /
     * contrast: after a Settings change they would otherwise
     * sit ahead of the new mode's jobs in the semaphore and
     * prolong the pending default, and their results would
     * land under keys nothing reads anymore.
     */
    private fun cancelStalePrecomputeJobs() {
        if (context == null) return
        val mode = titleColorFamily(
            Preferences.getNowPlayingColorSchemeMode(
                Preferences.nowPlayingScreen
            )
        )
        val background = titleBackground()
        val ctx = requireContext()
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val ignoreMediaStore = prefs.getBoolean(IGNORE_MEDIA_STORE, true)
        val useFolderArt = prefs.getBoolean(USE_FOLDER_ART, false)
        val contrastBucket = (ctx.systemContrast * 10).roundToInt()
        val staleKeys = precomputeJobs.keys.filter { key ->
            key.mode != mode ||
                key.background != background ||
                key.ignoreMediaStore != ignoreMediaStore ||
                key.useFolderArt != useFolderArt ||
                key.contrastBucket != contrastBucket ||
                key.isNightMode != ctx.isNightMode
        }
        for (key in staleKeys) {
            precomputeJobs.remove(key)?.cancel()
            precomputingKeys.remove(key)
        }
    }

    fun setupButtonStyle() {
        val buttonStyle = this.buttonStyle
        binding.actionNext.setIconResource(buttonStyle.skipNext)
        binding.actionPrevious.setIconResource(buttonStyle.skipPrevious)
        updatePlayPause(playerViewModel.isPlaying, buttonStyle)
    }

    fun setupExtraControls() {
        if (resources.isTablet) {
            binding.actionNext.show()
            binding.actionPrevious.show()
        } else {
            binding.actionNext.isVisible = Preferences.extraControls
            binding.actionPrevious.isVisible = Preferences.extraControls
        }
    }

    override fun onSkipButtonHold(direction: Int) {
        when (direction) {
            DIRECTION_NEXT -> playerViewModel.seekForward()
            DIRECTION_PREVIOUS -> playerViewModel.seekBack()
        }
    }

    override fun onSkipButtonTap(direction: Int) {
        when (direction) {
            DIRECTION_NEXT -> playerViewModel.seekToNext()
            DIRECTION_PREVIOUS -> playerViewModel.seekToPrevious()
        }
    }

    override fun onClick(view: View) {
        when (view) {
            binding.actionPlayPause -> playerViewModel.togglePlayPause()
        }
    }

    override fun onDestroyView() {
        // A precompute job cancelled before its body
        // dispatched never runs its finally; clear the dedupe
        // state so a recreated view can precompute again.
        precomputeJobs.clear()
        precomputingKeys.clear()
        Preferences.unregisterOnSharedPreferenceChangeListener(this)
        disposable?.dispose()
        super.onDestroyView()
        _binding = null
    }

    /**
     * Paint the mini player title in the same color the song
     * lists use for the current song. While this song's scheme
     * is still being generated the title shows its cached/
     * precomputed real color, or the default title color if
     * that is not ready yet (pending) — never blue interim in
     * the theme modes (the blue blink) and never the previous
     * song's color (the overlap). Blue is only the final
     * color in the other modes, where it needs no preload
     * and cannot blink. The real color replaces the default
     * as soon as the scheme arrives.
     */
    private fun applyTitleColor(song: Song, scheme: PlayerColorScheme) {
        val currentBinding = _binding ?: return
        // A preference change can arrive while detached (view
        // still exists); surfaceColor()/requireContext() below
        // would crash without an attached context.
        if (context == null) return
        if (song.id == -1L || song.id == endedSongId) {
            // Empty queue, or the queue ended on this song:
            // back to the layout's default title color, like
            // the lists clear their highlight. Paused and
            // buffering keep the color (endedSongId is only
            // latched for a persisted STATE_ENDED).
            defaultTitleColor?.let { currentBinding.songTitle.setTextColor(it) }
            return
        }
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        val background = titleBackground()
        val cacheKey = titleColorCacheKey(song, preferredMode, background)
        val resolvedColor = resolveTitleColor(
            scheme, song.id, preferredMode, background
        )
        if (resolvedColor != null &&
            titleColorFamily(scheme.mode) ==
            titleColorFamily(preferredMode) &&
            scheme.songId == song.id
        ) {
            if (titleColorCache.size >= TITLE_COLOR_CACHE_MAX &&
                cacheKey !in titleColorCache
            ) {
                // Evict the oldest entries instead of clearing
                // all: clear-all dropped precomputed neighbour
                // colors and made them recompute next emission.
                repeat(TITLE_COLOR_CACHE_MAX / 4) {
                    titleColorCache.keys.firstOrNull()?.let {
                        titleColorCache.remove(it)
                    }
                }
            }
            titleColorCache[cacheKey] = resolvedColor
        }
        // Null = pending theme color: keep the default title
        // color until the real color is ready.
        val color = resolvedColor
            ?: titleColorCache[cacheKey]
            ?: defaultTitleColor
        if (color != null &&
            currentBinding.songTitle.currentTextColor != color
        ) {
            currentBinding.songTitle.setTextColor(color)
        }
        if (resolvedColor == null && cacheKey !in titleColorCache) {
            // First-time song with no cached color yet: compute
            // it now (in parallel with scheme generation) so
            // the pending default ends as soon as either is
            // ready.
            precomputeTitleColor(song)
        }
    }

    /**
     * Null means "scheme for this song not ready yet": the
     * caller shows the cached color or the default color until it
     * arrives. Preferred mode comes from preferences, not the
     * published scheme: right after a mode switch the scheme
     * still carries the old mode and trusting it would flash
     * the old mode's color.
     */
    private fun resolveTitleColor(
        scheme: PlayerColorScheme,
        songId: Long,
        preferredMode: PlayerColorScheme.Mode,
        background: Int
    ): Int? {
        val raw = when (preferredMode) {
            PlayerColorScheme.Mode.MaterialYou,
            PlayerColorScheme.Mode.MaterialYouEnhanced -> scheme.primaryColor
            PlayerColorScheme.Mode.VibrantColor,
            PlayerColorScheme.Mode.VibrantColorEnhanced -> scheme.onSurfaceColor
            else -> return FALLBACK_BLUE
        }
        // Family match, not exact mode: Enhanced generates the
        // base mode's colors, so a scheme published just
        // before an Enhanced toggle is still the right color
        // and must not drop the title to the pending default.
        if (titleColorFamily(scheme.mode) !=
            titleColorFamily(preferredMode) ||
            scheme.songId != songId
        ) return null
        val usable = raw != 0 && Color.alpha(raw) != 0
        // Exact fallback blue, matching the other blue paths;
        // only real scheme colors go through contrast adjustment.
        if (!usable) return FALLBACK_BLUE
        return adjustTitleContrast(raw, background)
    }

    private fun adjustTitleContrast(raw: Int, background: Int): Int {
        // 4.5:1 (WCAG AA for normal text); the old 3.0 target
        // left mid-tone theme colors hard to read on the
        // sheet. Exact blue never passes through here.
        var adjusted = raw
        var steps = 0
        while (ColorUtils.calculateContrast(adjusted, background) < 4.5 && steps < 8) {
            adjusted = if (ColorUtils.calculateLuminance(background) > 0.5) {
                ColorUtils.blendARGB(adjusted, Color.BLACK, 0.25f)
            } else {
                ColorUtils.blendARGB(adjusted, Color.WHITE, 0.25f)
            }
            steps++
        }
        return adjusted
    }

    private fun precomputeNeighbourTitleColors(queue: List<Song>, current: Int) {
        if (queue.isEmpty() || current !in queue.indices) return
        val from = (current - 2).coerceAtLeast(0)
        val to = (current + 3).coerceAtMost(queue.size - 1)
        val seenIds = mutableSetOf<Long>()
        for (index in from..to) {
            seenIds.add(queue[index].id)
        }
        // Cancel precompute jobs for songs that are no longer
        // neighbours (rapid skipping): stale jobs queued in the
        // semaphore would delay the current song's color and
        // prolong the pending default. Removing the dedupe key
        // here lets the song recompute if it becomes a
        // neighbour again; the job's finally is identity-checked
        // so it cannot remove a newer job's entry.
        // Also obsolete: keys from before a mode/background/
        // cover-source change (same song, stale parameters).
        cancelStalePrecomputeJobs()
        val obsoleteKeys = precomputeJobs.keys.filter {
            it.songId !in seenIds
        }
        for (key in obsoleteKeys) {
            precomputeJobs.remove(key)?.cancel()
            precomputingKeys.remove(key)
        }
        // Current song first, so it wins the semaphore queue.
        precomputeTitleColor(queue[current])
        val startedIds = mutableSetOf(queue[current].id)
        for (index in from..to) {
            val song = queue[index]
            if (startedIds.add(song.id)) {
                precomputeTitleColor(song)
            }
        }
    }

    private fun precomputeTitleColor(song: Song) {
        if (song.id == -1L || _binding == null || context == null) return
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        // Other modes paint exact blue as their final color, so
        // there is nothing to precompute for them.
        if (!isThemeTitleMode(preferredMode)) {
            return
        }
        // Compute/cache under the family mode: Enhanced colors
        // are identical, and the shared entry is what makes an
        // Enhanced toggle paint instantly.
        val mode = titleColorFamily(preferredMode)
        val background = titleBackground()
        val cacheKey = titleColorCacheKey(song, mode, background)
        if (cacheKey in titleColorCache || !precomputingKeys.add(cacheKey)) {
            return
        }
        // Activity context, not application: scheme generation
        // reads the activity theme (Material You), and the
        // precomputed color must match the player's exactly.
        // The job is in the view lifecycle scope, so it does not
        // outlive the view.
        val activityContext = requireContext()
        // LAZY + assign-then-start: with Main.immediate the body
        // could otherwise run (and finish) before the job is in
        // the map, and its identity-checked finally would leave
        // the dedupe key behind forever.
        val job = viewLifecycleOwner.lifecycleScope.launch(
            start = CoroutineStart.LAZY
        ) {
            try {
                val color = precomputeSemaphore.withPermit {
                    computeTitleColor(activityContext, song, mode, background)
                }
                if (color != null) {
                    // No clear-all eviction from precompute: it
                    // would drop neighbour colors about to be
                    // used. Evict only the oldest entry when
                    // full (never the current song's), so a
                    // color repainted below is always stored:
                    // an unstored repaint would flip back to
                    // the default color on the next apply
                    // while the scheme is still pending.
                    if (titleColorCache.size >= TITLE_COLOR_CACHE_MAX &&
                        cacheKey !in titleColorCache
                    ) {
                        titleColorCache.keys.firstOrNull {
                            it.songId != playerViewModel.currentSong.id
                        }?.let { titleColorCache.remove(it) }
                    }
                    titleColorCache[cacheKey] = color
                    // The song became current before its color was
                    // ready and the title is showing the pending
                    // default color: repaint with the real
                    // color right away instead of waiting for
                    // the scheme. Mode and
                    // background are re-checked so a stale-mode
                    // color never paints after a switch.
                    val currentBinding = _binding
                    if (currentBinding != null &&
                        context != null &&
                        song.id == playerViewModel.currentSong.id &&
                        song.id != endedSongId &&
                        song.rawDateModified ==
                        playerViewModel.currentSong.rawDateModified &&
                        titleColorFamily(
                            Preferences.getNowPlayingColorSchemeMode(
                                Preferences.nowPlayingScreen
                            )
                        ) == mode &&
                        titleBackground() == background &&
                        currentBinding.songTitle.currentTextColor ==
                        defaultTitleColor
                    ) {
                        currentBinding.songTitle.setTextColor(color)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Precompute is best-effort: the pending
                // default color and the scheme color still
                // apply as before.
            } finally {
                // Identity-checked: an obsolete job cancelled by
                // a newer neighbour set must not remove the
                // dedupe entry of a job started after it.
                if (precomputeJobs[cacheKey] ===
                    currentCoroutineContext()[Job]
                ) {
                    precomputeJobs.remove(cacheKey)
                    precomputingKeys.remove(cacheKey)
                }
            }
        }
        precomputeJobs[cacheKey] = job
        job.start()
    }

    /**
     * The same title color [resolveTitleColor] derives from a
     * generated scheme, computed directly from the cover so it
     * is ready before the song is played. A cover that fails
     * to load returns null and is NOT cached: the failure may
     * be transient (or the cover source may change), and a
     * cached error-palette color would stick until eviction.
     * The player's own scheme (error palette included) still
     * paints the real color once the song is current.
     */
    private suspend fun computeTitleColor(
        context: android.content.Context,
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int
    ): Int? {
        val result = SingletonImageLoader.get(context).execute(
            ImageRequest.Builder(context)
                .data(song)
                .size(PRECOMPUTE_COVER_SIZE)
                .build()
        )
        if (result !is SuccessResult) return null
        val bitmap = result.image.toBitmap()
        if (bitmap.isRecycled) return null
        val palette = PaletteProcessor.getPaletteColor(context, bitmap)
        // Generate the exact scheme the player would generate
        // for this palette and resolve through the same path, so
        // the precomputed color is identical to the scheme color
        // that replaces it (no subtle shift on scheme arrival).
        val scheme = PlayerColorScheme.autoColorScheme(context, palette, mode)
            .copy(songId = song.id)
        return resolveTitleColor(scheme, song.id, mode, background)
    }

    /**
     * Accessibility state for the colored title: color alone
     * must not be the only signal. Reuses R.string.now_playing;
     * no paused/buffering strings exist and strings.xml is out
     * of scope here, so those two are literals, matching the
     * Queue screen's state descriptions. Ended/empty clears
     * the state. Only the state description is set, so the
     * marquee text/layout is untouched.
     */
    private fun updateTitleStateDescription(
        songId: Long,
        playbackState: Int,
        playWhenReady: Boolean,
        isPlaying: Boolean
    ) {
        val currentBinding = _binding ?: return
        if (context == null) return
        val description = when {
            songId == -1L || songId == endedSongId -> null
            isPlaying -> getString(R.string.now_playing)
            playbackState == Player.STATE_BUFFERING && playWhenReady ->
                "Buffering"
            else -> "Paused"
        }
        if (android.os.Build.VERSION.SDK_INT >=
            android.os.Build.VERSION_CODES.R
        ) {
            currentBinding.songTitle.stateDescription = description
        } else {
            // Pre-API-30 has no state description; fold the
            // state into the content description, keeping the
            // title text TalkBack would otherwise read.
            currentBinding.songTitle.contentDescription =
                if (description == null) {
                    null
                } else {
                    "${currentBinding.songTitle.text}, $description"
                }
        }
    }

    private fun updatePlayPause(isPlaying: Boolean, buttonStyle: NowPlayingButtonStyle) {
        val currentBinding = _binding ?: return
        if (isPlaying) {
            currentBinding.actionPlayPause.setIconResource(buttonStyle.pause)
        } else {
            currentBinding.actionPlayPause.setIconResource(buttonStyle.play)
        }
        setUpProgressStyle()
    }

    private var flingPlayBackController = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (abs(velocityX) > abs(velocityY)) {
                    if (velocityX < 0) {
                        playerViewModel.seekToNext()
                        return true
                    } else if (velocityX > 0) {
                        playerViewModel.seekToPrevious()
                        return true
                    }
                }
                return false
            }
        })

    private companion object {
        // Blue (#55B7FE), same as the song lists: final in
        // other modes / unusable scheme, never pending.
        const val FALLBACK_BLUE = 0xFF55B7FE.toInt()
        const val TITLE_COLOR_CACHE_MAX = 128
        // 512 (was 256): the player's palette comes from the
        // full-size cover bitmap scaled to 64 inside
        // PaletteProcessor; a larger precompute source lands
        // closer to that palette, so the precomputed color
        // shifts less when the scheme color replaces it.
        const val PRECOMPUTE_COVER_SIZE = 512
        const val ENDED_LATCH_DELAY_MS = 350L
    }
}
