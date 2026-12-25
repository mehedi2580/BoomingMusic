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
import android.graphics.Bitmap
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
import coil3.request.CachePolicy
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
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
    // Cover hash per cache key, Mini Player's own copy: if
    // the cover art changes while Song.rawDateModified stays
    // the same, the key does not change either, so a cached
    // color alone must not skip validation forever. Current
    // + neighbours validate once per view creation, and the
    // current song revalidates when it changes; a differing
    // hash recomputes the color from the fresh cover.
    // Scheme-inserted colors have no hash and are never
    // marked validated. Hash/validated persist with the
    // cache across view recreation; the session set below
    // is what makes each new view validate again.
    private val coverHashes = mutableMapOf<TitleColorCacheKey, Long>()
    private val validatedKeys = mutableSetOf<TitleColorCacheKey>()
    private val sessionValidatedKeys = mutableSetOf<TitleColorCacheKey>()
    // Covers that failed this view session: no error color
    // is cached and no validated mark is kept, and the
    // failure itself is remembered so repeat queue emissions
    // do not reload the same broken cover; the next view
    // creation / song change retries.
    private val precomputeFailedKeys = mutableSetOf<TitleColorCacheKey>()
    // Current song whose forced revalidation was already
    // triggered this view session (song collector and
    // neighbour precompute share it, so a song change
    // validates once, not twice).
    private var lastCurrentValidationSongId: Long = Long.MIN_VALUE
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
        // New view: current + neighbours validate again even
        // if their colors are cached/validated from before.
        sessionValidatedKeys.clear()
        precomputeFailedKeys.clear()
        lastCurrentValidationSongId = Long.MIN_VALUE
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
                    // Revalidate the current song when it
                    // changes (and on the first emission of
                    // this view): its cover may have changed
                    // under the same rawDateModified since it
                    // last validated as a neighbour.
                    if (currentSong.id != lastCurrentValidationSongId) {
                        lastCurrentValidationSongId = currentSong.id
                        precomputeTitleColor(
                            currentSong, forceValidation = true
                        )
                    }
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
        // Cancel explicitly (not just clear the map): a job
        // finishing between here and view destruction must
        // not cache/paint into the next view; its completion
        // is identity-checked against the cleared map too.
        // A job cancelled before its body dispatched never
        // runs its finally; clear the dedupe state so a
        // recreated view can precompute again.
        precomputeJobs.values.forEach { it.cancel() }
        precomputeJobs.clear()
        precomputingKeys.clear()
        Preferences.unregisterOnSharedPreferenceChangeListener(this)
        disposable?.dispose()
        super.onDestroyView()
        _binding = null
    }

    // Single insert path: enforce the cap by evicting the
    // oldest entries, never the current song's color and
    // never the entry being inserted. Eviction drops the
    // hash/validated marks too: a hash without its color
    // (or a validated mark without either) must not linger.
    private fun putTitleColor(
        cacheKey: TitleColorCacheKey,
        color: Int,
        coverHash: Long? = null
    ): Boolean {
        titleColorCache.remove(cacheKey)
        while (titleColorCache.size >= TITLE_COLOR_CACHE_MAX) {
            // Strict cap: prefer a non-current victim, but if
            // every entry belongs to the current song the
            // oldest variant still goes instead of growing
            // past the cap.
            val evictKey = titleColorCache.keys.firstOrNull {
                it.songId != playerViewModel.currentSong.id &&
                    it != cacheKey
            } ?: titleColorCache.keys.firstOrNull { it != cacheKey }
                ?: break
            titleColorCache.remove(evictKey)
            coverHashes.remove(evictKey)
            validatedKeys.remove(evictKey)
            sessionValidatedKeys.remove(evictKey)
            precomputeFailedKeys.remove(evictKey)
        }
        titleColorCache[cacheKey] = color
        if (coverHash != null) {
            coverHashes[cacheKey] = coverHash
            validatedKeys += cacheKey
            sessionValidatedKeys += cacheKey
        } else {
            // Scheme insertion breaks any earlier hash
            // association: a later validation must not keep
            // this color just because its fresh hash matches
            // the hash stored for a previous color.
            coverHashes.remove(cacheKey)
            validatedKeys.remove(cacheKey)
            sessionValidatedKeys.remove(cacheKey)
        }
        return true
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
            scheme.songId == song.id &&
            // A hash-validated color wins over a later scheme
            // color: the scheme may have been generated from
            // the cover before it changed (same
            // rawDateModified), while validation hashed the
            // actual current cover. Scheme colors carry no
            // hash, so they are stored only when the key is
            // not validated, and never marked validated.
            cacheKey !in validatedKeys
        ) {
            putTitleColor(cacheKey, resolvedColor)
        }
        // Null = pending theme color: keep the default title
        // color until the real color is ready. A validated
        // cache is preferred over a possibly stale scheme
        // color, which must not paint over it either.
        val color = if (cacheKey in validatedKeys) {
            titleColorCache[cacheKey] ?: resolvedColor
                ?: defaultTitleColor
        } else {
            resolvedColor ?: titleColorCache[cacheKey]
                ?: defaultTitleColor
        }
        if (color != null &&
            currentBinding.songTitle.currentTextColor != color
        ) {
            currentBinding.songTitle.setTextColor(color)
        }
        if (resolvedColor == null && cacheKey !in titleColorCache &&
            song.id == lastCurrentValidationSongId
        ) {
            // First-time song with no cached color yet: compute
            // it now (in parallel with scheme generation) so
            // the pending default ends as soon as either is
            // ready. Skipped when the song just changed: the
            // collector's forced validation right after this
            // call starts the one job, instead of this call
            // starting a job the force then replaces.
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
        // A current-song change forces revalidation even if
        // it validated as a neighbour earlier this session;
        // the song collector shares the same marker, so the
        // change validates once, not twice.
        val forceCurrent = queue[current].id !=
            lastCurrentValidationSongId
        if (forceCurrent) {
            lastCurrentValidationSongId = queue[current].id
        }
        precomputeTitleColor(
            queue[current], forceValidation = forceCurrent
        )
        val startedIds = mutableSetOf(queue[current].id)
        for (index in from..to) {
            val song = queue[index]
            if (startedIds.add(song.id)) {
                precomputeTitleColor(song)
            }
        }
    }

    private fun precomputeTitleColor(
        song: Song,
        forceValidation: Boolean = false
    ) {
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
        // A cached color alone does not skip: only a key
        // already hash-validated in this view session (or
        // failed / in flight) skips, so a cover changed
        // under the same rawDateModified is caught on view
        // creation. Forcing (current-song change) retries
        // even a failed or session-validated key.
        if (forceValidation) {
            precomputeFailedKeys.remove(cacheKey)
            // Replace an in-flight neighbour job: it started
            // before this song became current, so it may
            // predate the cover edit being caught. Its
            // completion is identity-checked below and cannot
            // cache/paint/mark from the stale load.
            precomputeJobs.remove(cacheKey)?.cancel()
            precomputingKeys.remove(cacheKey)
        } else if (cacheKey in sessionValidatedKeys ||
            cacheKey in precomputeFailedKeys
        ) {
            return
        }
        if (!precomputingKeys.add(cacheKey)) {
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
                val result = precomputeSemaphore.withPermit {
                    computeTitleColor(activityContext, song, mode, background)
                }
                // Replaced/cancelled job: cancellation does not
                // throw until the next suspension point, so a
                // stale load finishing here must not cache,
                // mark validated/failed, or repaint.
                if (precomputeJobs[cacheKey] !==
                    currentCoroutineContext()[Job]
                ) {
                    return@launch
                }
                if (result != null) {
                    val (color, coverHash) = result
                    val previousHash = coverHashes[cacheKey]
                    val hashChanged = previousHash != null &&
                        previousHash != coverHash
                    if (previousHash == coverHash &&
                        cacheKey in titleColorCache
                    ) {
                        // Same cover: keep the cached color,
                        // mark validated, no repaint churn.
                        validatedKeys += cacheKey
                        sessionValidatedKeys += cacheKey
                    } else if (putTitleColor(cacheKey, color, coverHash)) {
                        // First hash, or the cover changed
                        // under the same rawDateModified:
                        // the fresh color replaces the cache.
                        // putTitleColor evicts only the oldest
                        // entries when full (never the current
                        // song's), so a color repainted below
                        // is always stored: an unstored repaint
                        // would flip back on the next apply
                        // while the scheme is still pending.
                        coverHashes[cacheKey] = coverHash
                        validatedKeys += cacheKey
                        sessionValidatedKeys += cacheKey
                        // Repaint right away when this is the
                        // current song and the title still
                        // shows the pending default or a stale
                        // color, instead of waiting for the
                        // scheme. Mode and background are
                        // re-checked so a stale-mode color
                        // never paints after a switch.
                        val currentBinding = _binding
                        if (currentBinding != null &&
                            context != null &&
                            song.id == playerViewModel.currentSong.id &&
                            song.id != endedSongId &&
                            song.rawDateModified ==
                            playerViewModel.currentSong.rawDateModified &&
                            titleColorCacheKey(
                                playerViewModel.currentSong,
                                Preferences.getNowPlayingColorSchemeMode(
                                    Preferences.nowPlayingScreen
                                ),
                                titleBackground()
                            ) == cacheKey &&
                            currentBinding.songTitle.currentTextColor !=
                            color
                        ) {
                            currentBinding.songTitle.setTextColor(color)
                        }
                        if (hashChanged && currentBinding != null &&
                            context != null &&
                            song.id == playerViewModel.currentSong.id &&
                            song.rawDateModified ==
                            playerViewModel.currentSong.rawDateModified &&
                            song.albumId ==
                            playerViewModel.currentSong.albumId
                        ) {
                            // The cover itself changed under
                            // the same rawDateModified, so the
                            // collector's cover guard above did
                            // not reload it: force the reload
                            // (bypassing Coil read caches, whose
                            // view-size entry may still hold the
                            // old cover) so cover and title
                            // color match.
                            val currentSong = playerViewModel.currentSong
                            lastCoverSongId = currentSong.id
                            lastCoverDateModified =
                                currentSong.rawDateModified
                            lastCoverAlbumId = currentSong.albumId
                            disposable = currentBinding.image
                                .songImage(currentSong) {
                                    memoryCachePolicy(
                                        CachePolicy.WRITE_ONLY
                                    )
                                    diskCachePolicy(
                                        CachePolicy.WRITE_ONLY
                                    )
                                }
                        }
                    }
                } else {
                    // Failed cover: no error color is cached
                    // and no validated mark is kept, so the
                    // next view creation / song change
                    // retries. The hash stays: a later
                    // success with the same hash keeps the
                    // then-cached color.
                    validatedKeys.remove(cacheKey)
                    sessionValidatedKeys.remove(cacheKey)
                    if (precomputeFailedKeys.size > 256) {
                        precomputeFailedKeys.clear()
                    }
                    precomputeFailedKeys += cacheKey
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
     * is ready before the song is played. Returns the color
     * with a hash of the decoded cover, so a cover changed
     * under the same rawDateModified is detected. A cover
     * that fails to load returns null and is NOT cached:
     * the failure may be transient (or the cover source may change), and a
     * cached error-palette color would stick until eviction.
     * The player's own scheme (error palette included) still
     * paints the real color once the song is current.
     */
    private suspend fun computeTitleColor(
        context: android.content.Context,
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int
    ): Pair<Int, Long>? {
        val result = SingletonImageLoader.get(context).execute(
            ImageRequest.Builder(context)
                .data(song)
                // Bypass Coil read caches (write the fresh
                // result back): validation must hash the
                // actual current cover, not a cached copy
                // from before it changed under the same
                // rawDateModified.
                .memoryCachePolicy(CachePolicy.WRITE_ONLY)
                .diskCachePolicy(CachePolicy.WRITE_ONLY)
                .allowHardware(false)
                .size(PRECOMPUTE_COVER_SIZE)
                .build()
        )
        if (result !is SuccessResult) return null
        val bitmap = result.image.toBitmap()
        if (bitmap.isRecycled) return null
        val coverHash = miniCoverHash(bitmap) ?: return null
        val palette = PaletteProcessor.getPaletteColor(context, bitmap)
        // Generate the exact scheme the player would generate
        // for this palette and resolve through the same path, so
        // the precomputed color is identical to the scheme color
        // that replaces it (no subtle shift on scheme arrival).
        val scheme = PlayerColorScheme.autoColorScheme(context, palette, mode)
            .copy(songId = song.id)
        val color = resolveTitleColor(
            scheme, song.id, mode, background
        ) ?: return null
        return color to coverHash
    }

    /**
     * Stable FNV-1a hash of the decoded cover (dimensions +
     * sampled pixels), Mini Player's own copy. Null for a
     * recycled or unreadable bitmap: the caller then caches
     * nothing and retries on the next view creation / song
     * change.
     */
    private fun miniCoverHash(bitmap: Bitmap): Long? {
        if (bitmap.isRecycled) return null
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        // Hardware bitmaps cannot be read pixel by pixel.
        val source = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            bitmap
        }
        try {
            var hash = -3750763034362895579L
            fun mix(value: Int) {
                var remaining = value
                repeat(4) {
                    hash = hash xor (remaining and 0xFF).toLong()
                    hash *= 1099511628211L
                    remaining = remaining ushr 8
                }
            }
            mix(width)
            mix(height)
            val stepX = maxOf(1, width / 32)
            val stepY = maxOf(1, height / 32)
            var y = 0
            while (y < height) {
                var x = 0
                while (x < width) {
                    if (source.isRecycled) return null
                    mix(source.getPixel(x, y))
                    x += stepX
                }
                y += stepY
            }
            if (source.isRecycled) return null
            mix(source.getPixel(width - 1, height - 1))
            return hash
        } catch (t: Throwable) {
            return null
        } finally {
            if (source !== bitmap && !source.isRecycled) {
                source.recycle()
            }
        }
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
