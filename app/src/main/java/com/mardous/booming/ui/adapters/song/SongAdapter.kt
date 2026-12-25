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

package com.mardous.booming.ui.adapters.song

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.annotation.CallSuper
import androidx.annotation.LayoutRes
import androidx.annotation.MenuRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.isGone
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.mardous.booming.R
import com.mardous.booming.coil.DEFAULT_SONG_IMAGE
import com.mardous.booming.core.model.action.SongClickBehavior
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.model.sort.SortKey
import com.mardous.booming.core.sort.SongSortMode
import com.mardous.booming.data.model.Song
import com.mardous.booming.extensions.isActivated
import com.mardous.booming.extensions.loadPaletteImage
import com.mardous.booming.extensions.media.asSectionName
import com.mardous.booming.extensions.media.displayArtistName
import com.mardous.booming.extensions.media.songInfo
import com.mardous.booming.extensions.resources.hide
import com.mardous.booming.extensions.resources.surfaceColor
import com.mardous.booming.extensions.showToast
import com.mardous.booming.extensions.utilities.buildInfoString
import com.mardous.booming.ui.ISongCallback
import com.mardous.booming.ui.component.base.AbsMultiSelectAdapter
import com.mardous.booming.ui.component.base.MediaEntryViewHolder
import com.mardous.booming.ui.component.menu.OnClickMenu
import com.mardous.booming.ui.screen.player.PlayerViewModel
import androidx.preference.PreferenceManager
import com.mardous.booming.util.IGNORE_MEDIA_STORE
import com.mardous.booming.util.NOW_PLAYING_SCREEN
import com.mardous.booming.util.USE_FOLDER_ART
import com.mardous.booming.util.Preferences
import kotlinx.coroutines.Job
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.SuccessResult
import coil3.toBitmap
import com.mardous.booming.core.palette.PaletteProcessor
import com.mardous.booming.extensions.isNightMode
import com.mardous.booming.extensions.resolveColor
import com.mardous.booming.extensions.systemContrast
import androidx.media3.common.Player
import kotlinx.coroutines.flow.combine
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import java.util.WeakHashMap
import me.zhanghai.android.fastscroll.PopupTextProvider
import org.koin.androidx.viewmodel.ext.android.getViewModel

@SuppressLint("NotifyDataSetChanged")
@Suppress("LeakingThis")
open class SongAdapter(
    protected val activity: FragmentActivity,
    dataSet: List<Song>,
    @LayoutRes protected val itemLayoutRes: Int = R.layout.item_list,
    protected val sortMode: SongSortMode? = null,
    protected val callback: ISongCallback? = null,
) : AbsMultiSelectAdapter<SongAdapter.ViewHolder, Song>(activity, R.menu.menu_media_selection), PopupTextProvider {

    open var dataSet: List<Song> = dataSet
        set(value) {
            field = value
            notifyDataSetChanged()
            onDataSetReplaced()
        }

    // Currently playing song indicator state, driven by PlayerViewModel
    // while this adapter is attached to a RecyclerView.
    private var playingSongId: Long = -1L
    private var isPlayingNow: Boolean = false
    private var isBufferingNow: Boolean = false
    // Single resolved indicator row (duplicate copies stay
    // unhighlighted); -1 = none / ended.
    private var playingPosition: Int = -1
    private var lastQueueIds: List<Long> = emptyList()
    private var lastQueuePosition: Int = -1
    private var lastQueueIndex: Int = -1
    private val windowAttachListeners =
        WeakHashMap<RecyclerView, View.OnAttachStateChangeListener>()
    private var precomputeRunnable: Runnable? = null
    private var precomputeRecyclerView: RecyclerView? = null
    private val precomputeFailedKeys = mutableSetOf<HighlightCacheKey>()
    // Null = pending: in Material You / Vibrant (and Enhanced)
    // modes, while the new song's scheme is still being
    // generated and no cached/precomputed color is ready, the
    // row keeps the default title color (and default EQ bars)
    // instead of painting blue and then jumping to the real
    // color — the blue blink. Blue is only the final color in
    // the other modes, where it needs no preload and cannot
    // blink. The previous song's color must never be reused
    // (the earlier overlap). The real color replaces the
    // default as soon as the scheme/precompute for this song
    // arrives.
    private var highlightColor: Int? = null
    private var playingStateJob: Job? = null
    // Real highlight colors by song+mode+background, so
    // replaying a song paints its actual color immediately
    // instead of waiting for scheme generation again.
    private val highlightColorCache = mutableMapOf<HighlightCacheKey, Int>()
    // Fresh-cover hash for the cached color under the same key.
    // Song.rawDateModified can stay unchanged when only the cover
    // art is edited externally, so the key alone cannot prove the
    // cached color still matches the current cover.
    private val highlightCoverHashes = mutableMapOf<HighlightCacheKey, Long>()
    // Keys whose cached color was checked against a fresh cover
    // load in this attach generation. Cleared on stopIndicator
    // (window detach) and on mode/cover-source changes, so a
    // cached color never skips validation forever.
    private val validatedHighlightKeys = mutableSetOf<HighlightCacheKey>()
    // Keys that must revalidate even though a previously validated
    // color is still protecting the row from a possibly-stale
    // scheme color (song became current / association changed
    // while a validation load was in flight).
    private val pendingHighlightKeys = mutableSetOf<HighlightCacheKey>()
    // Scope of the playing-state collector, reused to precompute
    // highlight colors for visible rows (see below).
    private var indicatorScope: kotlinx.coroutines.CoroutineScope? = null
    private val precomputingKeys = mutableSetOf<HighlightCacheKey>()
    private val precomputeJobs = mutableMapOf<HighlightCacheKey, Job>()
    // Palette extraction is CPU work on Dispatchers.Default;
    // cap it so a settled list does not flood that pool and
    // compete with the player's own scheme generation.
    private val precomputeSemaphore = Semaphore(3)
    private var precomputeScheduled = false

    private data class HighlightCacheKey(
        val songId: Long,
        val mode: PlayerColorScheme.Mode,
        val background: Int,
        val rawDateModified: Long,
        val isNightMode: Boolean,
        val contrastBucket: Int,
        val ignoreMediaStore: Boolean,
        val useFolderArt: Boolean
    )

    private data class HighlightCoverResult(
        val color: Int?,
        val coverHash: Long?,
        val coverUnchanged: Boolean
    )
    private val attachedRecyclerViews: MutableSet<RecyclerView> =
        Collections.newSetFromMap(WeakHashMap())
    // Last collector emission, so a color-mode switch can
    // re-resolve immediately: the collector itself only
    // re-runs on song/isPlaying/scheme emissions, and a mode
    // change alone emits nothing until the scheme regenerates
    // (leaving the old mode's color, or blue, on the row).
    private var lastPlayingSong: Song? = null
    private var lastColorScheme: PlayerColorScheme? = null
    private var modeListenerRegistered = false
    private val modeChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == NOW_PLAYING_SCREEN ||
                key == IGNORE_MEDIA_STORE ||
                key == USE_FOLDER_ART ||
                key == Preferences.getNowPlayingColorSchemeKey(
                    Preferences.nowPlayingScreen
                )
            ) {
                // Preference listeners can fire on a background
                // thread (e.g. backup restore); the refresh
                // touches views, so always hop to main.
                activity.runOnUiThread {
                    // Cover source / mode may make a failed cover
                    // load succeed now, and colors validated under
                    // the old mode/source must not skip validation
                    // under the new one. Jobs started before the
                    // switch must not mark a key validated after it.
                    precomputeFailedKeys.clear()
                    validatedHighlightKeys.clear()
                    pendingHighlightKeys.clear()
                    precomputeJobs.values.forEach { it.cancel() }
                    precomputeJobs.clear()
                    precomputingKeys.clear()
                    refreshHighlightColorForModeChange()
                }
            }
        }

/** Enhanced modes share their base mode's colors, so they share
     * one cache family: toggling MaterialYou<->Enhanced (or
     * Vibrant<->Enhanced) must hit the cache instead of blinking to
     * the default color while an identical color "regenerates". */
    private fun cacheMode(mode: PlayerColorScheme.Mode): PlayerColorScheme.Mode =
        when (mode) {
            PlayerColorScheme.Mode.MaterialYouEnhanced ->
                PlayerColorScheme.Mode.MaterialYou
            PlayerColorScheme.Mode.VibrantColorEnhanced ->
                PlayerColorScheme.Mode.VibrantColor
            else -> mode
        }

    /** Material You / Vibrant and their Enhanced variants are the
     * modes whose highlight color comes from the cover. Every
     * other mode paints exact blue and needs no validation. */
    private fun isThemeHighlightMode(mode: PlayerColorScheme.Mode): Boolean =
        mode == PlayerColorScheme.Mode.MaterialYou ||
            mode == PlayerColorScheme.Mode.MaterialYouEnhanced ||
            mode == PlayerColorScheme.Mode.VibrantColor ||
            mode == PlayerColorScheme.Mode.VibrantColorEnhanced

    /** Cached color only counts as validated when the fresh-cover
     * hash that produced it is still stored beside it. */
    private fun validatedHighlightColor(key: HighlightCacheKey): Int? =
        if (key in validatedHighlightKeys && key in highlightCoverHashes) {
            highlightColorCache[key]
        } else {
            null
        }

    private fun addPendingHighlightKey(key: HighlightCacheKey) {
        if (key in pendingHighlightKeys) return
        while (pendingHighlightKeys.size >= HIGHLIGHT_CACHE_MAX) {
            val oldest = pendingHighlightKeys.firstOrNull { it != key } ?: break
            pendingHighlightKeys.remove(oldest)
        }
        pendingHighlightKeys.add(key)
    }

    private fun addPrecomputeFailedKey(key: HighlightCacheKey) {
        if (precomputeFailedKeys.size >= HIGHLIGHT_CACHE_MAX) {
            precomputeFailedKeys.clear()
        }
        precomputeFailedKeys.add(key)
    }

    private fun highlightCacheKey(
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int
    ): HighlightCacheKey = HighlightCacheKey(
        song.id, cacheMode(mode), background,
        song.rawDateModified, activity.isNightMode,
        // System contrast changes the generated scheme colors;
        // without it in the key a contrast change served the stale
        // pre-change color from cache.
        (activity.systemContrast * 10).roundToInt(),
        // Cover source changes which art (hence palette) a song
        // resolves to; same keys the mini player caches by.
        PreferenceManager.getDefaultSharedPreferences(activity)
            .getBoolean(IGNORE_MEDIA_STORE, true),
        PreferenceManager.getDefaultSharedPreferences(activity)
            .getBoolean(USE_FOLDER_ART, false)
    )

    /** Insert with a strict cap. Evicts oldest first, protecting
     * the current song and the entry just inserted; only when
     * every cached entry belongs to the current song does the
     * oldest non-inserted current-song variant go, so the cap
     * itself is never exceeded. Re-inserting moves the entry to
     * the newest end. Eviction also drops the victim's cover
     * hash / validated mark. A non-null [coverHash] is a fresh
     * validated insertion; a scheme insertion (null hash) breaks
     * the hash association instead of inheriting it. */
    private fun putHighlightCache(
        key: HighlightCacheKey,
        color: Int,
        coverHash: Long? = null
    ) {
        highlightColorCache.remove(key)
        while (highlightColorCache.size >= HIGHLIGHT_CACHE_MAX) {
            val victim = highlightColorCache.keys.firstOrNull {
                it.songId != playingSongId && it != key
            } ?: highlightColorCache.keys.firstOrNull { it != key }
                ?: break
            highlightColorCache.remove(victim)
            highlightCoverHashes.remove(victim)
            validatedHighlightKeys.remove(victim)
        }
        highlightColorCache[key] = color
        if (coverHash != null) {
            highlightCoverHashes[key] = coverHash
            validatedHighlightKeys.add(key)
            pendingHighlightKeys.remove(key)
        } else {
            highlightCoverHashes.remove(key)
            validatedHighlightKeys.remove(key)
        }
    }

    /** The single row that shows the indicator. Duplicate copies of
     * the playing song used to all light up (match by id only). When
     * the queue is exactly this list's songs in order, the queue
     * position names the exact copy that was tapped; otherwise the
     * first copy. */
    private fun resolvePlayingPosition(songId: Long): Int {
        if (songId == -1L) return -1
        val songsInOrder = dataSet.mapIndexed { index, song -> index to song }
        if (songsInOrder.map { it.second.id } == lastQueueIds) {
            songsInOrder.getOrNull(lastQueuePosition)?.let { (position, song) ->
                if (song.id == songId) return position
            }
        }
        // Shuffle reorders the visual queue but not the
        // structural timeline index: if this list holds exactly
        // the queue's songs, the structural index still names
        // the copy that was tapped.
        // Size guard first: sorting both lists on every
        // emission is wasted work when this list cannot be
        // the queue (the common case while playing from
        // another screen).
        if (songsInOrder.size == lastQueueIds.size &&
            songsInOrder.map { it.second.id }.sorted() ==
            lastQueueIds.sorted()
        ) {
            songsInOrder.getOrNull(lastQueueIndex)?.let { (position, song) ->
                if (song.id == songId) return position
            }
        }
        return songsInOrder.firstOrNull { it.second.id == songId }?.first ?: -1
    }

    /** Re-resolve the indicator row after the data set changed
     * under a playing song (playlist load, search results, folder
     * change), so the highlight follows the song instead of staying
     * glued to the old index. */
    private fun onDataSetReplaced() {
        if (playingSongId == -1L) return
        val oldPosition = playingPosition
        playingPosition = resolvePlayingPosition(playingSongId)
        if (playingPosition != oldPosition) {
            updatePlayingRows(playingSongId, playingSongId, oldPosition, playingPosition)
        }
        scheduleHighlightPrecompute()
    }

    private fun checkedRowBackground(): Int =
        activity.resolveColor(com.google.android.material.R.attr.colorSecondaryContainer)

    /** Apply one atomic player-state emission. Ended (and not
     * playing / not intending to play) clears the indicator instead
     * of leaving the highlight on a finished song; IDLE with a
     * current song is a pause and keeps it. Buffering is told apart
     * from paused for TalkBack. */
    private fun applyPlayingState(
        queueIds: List<Long>,
        queuePosition: Int,
        queueIndex: Int,
        song: Song,
        isPlaying: Boolean,
        scheme: PlayerColorScheme,
        playbackState: Int,
        playWhenReady: Boolean,
        repaint: Boolean
    ) {
        lastQueueIds = queueIds
        lastQueuePosition = queuePosition
        lastQueueIndex = queueIndex
        lastPlayingSong = song
        lastColorScheme = scheme
        // Natural queue end keeps playWhenReady=true, so ended
        // is STATE_ENDED + not actually playing. The isPlaying
        // guard keeps a normal song change from hiding the
        // indicator.
        val ended = playbackState == Player.STATE_ENDED && !isPlaying
        val buffering = playbackState == Player.STATE_BUFFERING &&
            playWhenReady && !isPlaying
        val effectiveId = if (ended) -1L else song.id
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        val background = activity.surfaceColor()
        val cacheKey = highlightCacheKey(song, preferredMode, background)
        val resolvedColor = resolveHighlightColor(
            scheme, song.id, preferredMode, background
        )
        val themeMode = isThemeHighlightMode(preferredMode)
        // Becoming current (a new song, or play after pause)
        // always revalidates against the fresh cover, so an
        // external cover edit made while this screen was open is
        // caught on play even when rawDateModified did not move.
        // The pending mark forces the load without dropping the
        // previous validated color's protection below; a failed
        // key is cleared so a now-readable cover can retry.
        val becomesCurrent = effectiveId != -1L &&
            (effectiveId != playingSongId || (isPlaying && !isPlayingNow))
        if (becomesCurrent && themeMode) {
            addPendingHighlightKey(cacheKey)
            precomputeFailedKeys.remove(cacheKey)
        }
        // A validated color wins over a later possibly-stale
        // scheme color: the scheme neither overwrites the cache
        // nor paints over the row. Without validation the scheme
        // behaves exactly as before.
        val validatedColor = validatedHighlightColor(cacheKey)
        if (resolvedColor != null && validatedColor == null &&
            cacheMode(scheme.mode) == cacheMode(preferredMode) &&
            scheme.songId == song.id
        ) {
            putHighlightCache(cacheKey, resolvedColor)
        }
        // Pending scheme: validated/cached/precomputed real
        // color, or null (default title/EQ color) — never blue
        // interim in the theme modes, never the previous song's
        // color. Other modes resolve to blue directly above, as
        // final color.
        val newColor = validatedColor ?: resolvedColor
            ?: highlightColorCache[cacheKey]
        val newPosition = if (ended) -1 else resolvePlayingPosition(song.id)
        if (effectiveId == playingSongId && isPlaying == isPlayingNow &&
            buffering == isBufferingNow && newColor == highlightColor &&
            newPosition == playingPosition
        ) {
            return
        }
        val oldId = playingSongId
        val oldPosition = playingPosition
        playingSongId = effectiveId
        playingPosition = newPosition
        isPlayingNow = isPlaying
        isBufferingNow = buffering
        highlightColor = newColor
        if (repaint) {
            updatePlayingRows(oldId, playingSongId, oldPosition, playingPosition)
        }
        if (becomesCurrent && themeMode) {
            val scope = indicatorScope
            if (scope != null) {
                // Force replaces any validation that started
                // before this song became current; that load may
                // predate the cover edit being caught.
                precomputeHighlight(
                    scope, song, preferredMode, background,
                    forceValidation = true
                )
            } else {
                scheduleHighlightPrecompute()
            }
        }
    }

    /** Seed indicator state synchronously from the StateFlows'
     * current values so the very first bind already paints the
     * indicator instead of one frame without it. */
    private fun seedPlayingState(playerViewModel: PlayerViewModel) {
        val queueState = playerViewModel.queueStateFlow.value
        applyPlayingState(
            queueIds = queueState.queue.map { it.id },
            queuePosition = queueState.position.current,
            queueIndex = queueState.position
                .getIndexForPosition(queueState.position.current),
            song = queueState.queue.getOrNull(queueState.position.current)
                ?: Song.emptySong,
            isPlaying = playerViewModel.isPlaying,
            scheme = playerViewModel.colorScheme,
            playbackState = playerViewModel.playbackState,
            playWhenReady = playerViewModel.playWhenReady,
            repaint = false
        )
    }

    /** Start collector + mode listener + precompute. Called when a
     * RecyclerView is attached to the window; idempotent. */
    private fun startIndicator(recyclerView: RecyclerView) {
        if (!modeListenerRegistered) {
            Preferences.registerOnSharedPreferenceChangeListener(
                modeChangeListener
            )
            modeListenerRegistered = true
        }
        if (playingStateJob?.isActive == true) {
            // Refresh the precompute scope: the first view may be
            // gone while this RecyclerView is still alive.
            indicatorScope = indicatorScopeFor(recyclerView)
            // Mode may have changed while detached (listener was
            // unregistered): re-resolve before repainting.
            refreshHighlightColorForModeChange()
            updatePlayingRows(
                playingSongId, playingSongId, playingPosition, playingPosition
            )
            scheduleHighlightPrecompute()
            return
        }
        val scope = indicatorScopeFor(recyclerView)
        indicatorScope = scope
        val playerViewModel = activity.getViewModel<PlayerViewModel>()
        val oldId = playingSongId
        val oldPosition = playingPosition
        seedPlayingState(playerViewModel)
        playingStateJob = scope.launch {
            combine(
                playerViewModel.queueStateFlow,
                playerViewModel.isPlayingFlow,
                playerViewModel.colorSchemeFlow,
                playerViewModel.playbackStateFlow,
                playerViewModel.playWhenReadyFlow
            ) { queueState, isPlaying, scheme, playbackState, playWhenReady ->
                applyPlayingState(
                    queueIds = queueState.queue.map { it.id },
                    queuePosition = queueState.position.current,
                    queueIndex = queueState.position
                        .getIndexForPosition(queueState.position.current),
                    song = queueState.queue
                        .getOrNull(queueState.position.current)
                        ?: Song.emptySong,
                    isPlaying = isPlaying,
                    scheme = scheme,
                    playbackState = playbackState,
                    playWhenReady = playWhenReady,
                    repaint = true
                )
            }.collect { }
        }
        // Rows bound before a window detach may show the state
        // from before it; the collector's first emission
        // dedupes against the seed, so repaint explicitly.
        updatePlayingRows(oldId, playingSongId, oldPosition, playingPosition)
        scheduleHighlightPrecompute()
    }

    private fun indicatorScopeFor(
        recyclerView: RecyclerView
    ): kotlinx.coroutines.CoroutineScope {
        // Collect in the view's lifecycle when available so the
        // collector dies with the fragment view; a destroyed owner
        // (view recreated under the same RecyclerView) falls back
        // to the activity scope instead of a dead scope that would
        // silently never collect again.
        val owner = recyclerView.findViewTreeLifecycleOwner()
        return if (owner != null &&
            owner.lifecycle.currentState != Lifecycle.State.DESTROYED
        ) {
            owner.lifecycleScope
        } else {
            activity.lifecycleScope
        }
    }

    /** Stop collector + listener + precompute. Called when no
     * attached RecyclerView is on the window any more: several
     * screens never null the adapter, so adapter-detach alone
     * never fired and each visit leaked the old adapter, its
     * views and the mode listener. Window detach always fires. */
    private fun stopIndicator() {
        playingStateJob?.cancel()
        playingStateJob = null
        indicatorScope = null
        precomputeScheduled = false
        precomputeRunnable?.let { runnable ->
            precomputeRecyclerView?.removeCallbacks(runnable)
        }
        precomputeRunnable = null
        precomputeRecyclerView = null
        precomputeJobs.values.forEach { it.cancel() }
        precomputeJobs.clear()
        // A job cancelled before its body dispatched never runs
        // its finally; without this its dedupe key would block
        // precompute for that song forever on a reused adapter.
        precomputingKeys.clear()
        // New attach generation: cached colors must revalidate
        // against the fresh cover, and failed covers may retry.
        // Colors and hashes themselves stay for comparison.
        validatedHighlightKeys.clear()
        pendingHighlightKeys.clear()
        precomputeFailedKeys.clear()
        if (modeListenerRegistered) {
            Preferences.unregisterOnSharedPreferenceChangeListener(
                modeChangeListener
            )
            modeListenerRegistered = false
        }
    }

    private fun ensureWindowAttachListener(recyclerView: RecyclerView) {
        if (windowAttachListeners.containsKey(recyclerView)) return
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                // Tab switch / returning to the screen: restart
                // everything stopIndicator tore down.
                startIndicator(recyclerView)
            }

            override fun onViewDetachedFromWindow(view: View) {
                if (attachedRecyclerViews.none { it.isAttachedToWindow }) {
                    stopIndicator()
                }
            }
        }
        windowAttachListeners[recyclerView] = listener
        recyclerView.addOnAttachStateChangeListener(listener)
    }

private fun refreshHighlightColorForModeChange() {
        if (activity.isDestroyed) return
        // Schedule first: even if there is nothing to re-resolve
        // yet, visible rows should precompute in the new mode
        // instead of waiting for the next bind.
        scheduleHighlightPrecompute()
        val song = lastPlayingSong ?: return
        val scheme = lastColorScheme ?: return
        if (song.id != playingSongId) return
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        val background = activity.surfaceColor()
        val cacheKey = highlightCacheKey(song, preferredMode, background)
        // New mode not ready yet: cached/precomputed color for
        // that mode family, or null (pending default) — never the
        // old mode's color. Other modes resolve to exact blue
        // directly, as their final color.
        // Prefer the validated color over a possibly-stale
        // scheme color, same as applyPlayingState.
        val newColor = validatedHighlightColor(cacheKey)
            ?: resolveHighlightColor(
                scheme, song.id, preferredMode, background
            ) ?: highlightColorCache[cacheKey]
        if (newColor != highlightColor) {
            highlightColor = newColor
            updatePlayingRows(
                song.id, song.id, playingPosition, playingPosition
            )
        }
        scheduleHighlightPrecompute()
    }

override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecyclerViews.add(recyclerView)
        ensureWindowAttachListener(recyclerView)
        if (recyclerView.isAttachedToWindow) {
            startIndicator(recyclerView)
        } else if (playingStateJob?.isActive != true) {
            // First bind can happen before the window attach:
            // seed state now so it paints the indicator; the
            // collector itself starts on window attach.
            seedPlayingState(activity.getViewModel<PlayerViewModel>())
        }
    }

override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        attachedRecyclerViews.remove(recyclerView)
        windowAttachListeners.remove(recyclerView)?.let { listener ->
            recyclerView.removeOnAttachStateChangeListener(listener)
        }
        if (attachedRecyclerViews.isEmpty()) {
            stopIndicator()
        }
        super.onDetachedFromRecyclerView(recyclerView)
    }

    /**
     * Update the visible rows that lose/gain the indicator directly
     * on their holders. notifyItemChanged on a visible row would
     * run the item animator's change crossfade, drawing the
     * old-colored title fading out over the new one — the other
     * half of the reported overlap. Matching rows that are not
     * visible still get a payload notify, which invalidates any
     * cached/prefetched holder so it cannot scroll back in with
     * the stale color and EQ.
     */
/**
     * Update the visible rows that lose/gain the indicator directly
     * on their holders. notifyItemChanged on a visible row would
     * run the item animator's change crossfade, drawing the
     * old-colored title fading out over the new one — the overlap.
     * Matching rows that are not visible still get a payload
     * notify, which invalidates any cached/prefetched holder so it
     * cannot scroll back in with the stale color and EQ. Only the
     * single resolved playing row lights up; duplicate copies of
     * the same song are repainted as non-current.
     */
    private fun updatePlayingRows(
        oldId: Long,
        newId: Long,
        oldPosition: Int,
        newPosition: Int
    ) {
        // Never notify/bind mid-layout: defer to after the layout
        // pass. State is re-read on bind, so a deferred update
        // still paints the latest color.
        val computing = attachedRecyclerViews.firstOrNull { it.isComputingLayout }
        if (computing != null) {
            computing.post {
                updatePlayingRows(oldId, newId, oldPosition, newPosition)
            }
            return
        }
        val visiblePositions = mutableSetOf<Int>()
        for (recyclerView in attachedRecyclerViews.toList()) {
            for (i in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(i)
                if (child.layoutParams !is RecyclerView.LayoutParams) continue
                val rvHolder = try {
                    recyclerView.getChildViewHolder(child)
                } catch (e: ClassCastException) {
                    // Non-holder overlay child (e.g. playlist drag
                    // overlay): not a song row, skip it.
                    continue
                }
                // Playlist detail wraps this adapter in the drag
                // wrapper: the RecyclerView holder is the wrapper's,
                // not ours, so direct-bind (and precompute) silently
                // skipped every row and updates fell back to payload
                // notifies, which the item animator crossfades — the
                // playlist overlap. Our holder is recovered from the
                // itemView tag set in onCreateViewHolder; the wrapper
                // holder still carries the real adapter position.
                val holder = (rvHolder as? ViewHolder)
                    ?: (child.tag as? ViewHolder) ?: continue
                if (rvHolder is ViewHolder && rvHolder.bindingAdapter !== this) continue
                val position = rvHolder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) continue
                visiblePositions.add(position)
                val song = dataSet.getOrNull(position) ?: continue
                if (position == oldPosition || position == newPosition ||
                    song.id == oldId || song.id == newId
                ) {
                    bindPlayingIndicator(
                        holder, song, isCheckedAt(position, song), position
                    )
                }
            }
        }
        for (index in 0 until dataSet.size) {
            if (index in visiblePositions) continue
            val song = dataSet.getOrNull(index)
            if (index == oldPosition || index == newPosition ||
                (song != null && (song.id == oldId || song.id == newId))
            ) {
                notifyItemChanged(index, PAYLOAD_PLAYING_STATE)
            }
        }
    }

    /**
     * Highlight color follows the player color mode: Material You
     * (and Enhanced) uses the Material You primary color, Vibrant
     * (and Enhanced) uses the player title color (palette primary
     * text color), every other mode uses blue. Adjusted so it stays
     * readable against the list background in light and dark themes.
     *
     * Null means "scheme for this song not ready yet": the caller
     * shows the cached color or the default color until it arrives,
     * then this resolves again with the matching scheme. Never
     * returns the previous song's color for a new song.
     */
/**
     * Highlight color follows the player color mode: Material You
     * (and Enhanced) uses the Material You primary color, Vibrant
     * (and Enhanced) uses the player title color (palette primary
     * text color), every other mode uses blue. Adjusted so it stays
     * readable against the list background in light and dark themes.
     *
     * Null means "scheme for this song not ready yet": the caller
     * shows the cached color or the default color until it arrives.
     * Never returns the previous song's color for a new song. An
     * Enhanced scheme satisfies its base mode and vice versa (same
     * colors), so toggling Enhanced does not blink.
     */
    private fun resolveHighlightColor(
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
        if (cacheMode(scheme.mode) != cacheMode(preferredMode) ||
            scheme.songId != songId
        ) {
            return null
        }
        val usable = raw != 0 && android.graphics.Color.alpha(raw) != 0
        // Exact fallback blue, matching the other blue paths;
        // only real scheme colors go through contrast adjustment.
        if (!usable) return FALLBACK_BLUE
        return adjustHighlightContrast(raw, background)
    }

    private companion object {
        // Blue (#55B7FE): final color in other modes, and
        // fallback if a scheme color is unusable. Never the
        // pending interim in Material You/Vibrant/Enhanced.
        const val FALLBACK_BLUE = 0xFF55B7FE.toInt()
        const val PAYLOAD_PLAYING_STATE = "playing_state"
        const val HIGHLIGHT_CACHE_MAX = 128
        const val PRECOMPUTE_DELAY_MS = 150L
        const val PRECOMPUTE_COVER_SIZE = 256
        const val PRECOMPUTE_MAX_JOBS = 24
        const val COVER_HASH_SAMPLES_PER_AXIS = 33
        // Stable-ID encoding (see getItemId): 20 occurrence bits
        // leave 43 bits for the song ID in a non-negative Long.
        const val STABLE_ID_OCCURRENCE_BITS = 20
        const val STABLE_ID_MAX_OCCURRENCE = 1 shl STABLE_ID_OCCURRENCE_BITS
        const val STABLE_ID_MAX_SONG_ID = 1L shl (63 - STABLE_ID_OCCURRENCE_BITS)
    }

    protected open fun createViewHolder(view: View, viewType: Int): ViewHolder {
        return ViewHolder(view)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view: View = LayoutInflater.from(parent.context).inflate(itemLayoutRes, parent, false)
        val holder = createViewHolder(view, viewType)
        // Recovered by updatePlayingRows/precompute when the
        // playlist drag wrapper owns the RecyclerView holder.
        view.tag = holder
        return holder
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_PLAYING_STATE)) {
            // Playing-state-only update: title color + EQ, no image
            // reload or full rebind of the row.
            val song = dataSet.getOrNull(position)
            if (song != null) {
                bindPlayingIndicator(
                    holder, song, isCheckedAt(position, song), position
                )
                return
            }
        }
        if (payloads.contains(PAYLOAD_CHECKED_STATE)) {
            // Checked toggle: full bind of this holder only, no
            // item-animator crossfade ghost on the playing row.
            onBindViewHolder(holder, position)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    /**
     * Precompute the real highlight color for the visible rows
     * (plus a few neighbours, for next/auto-advance) before any
     * of them is clicked. Without this, a first-time song paints
     * the default color while its scheme generates and then
     * jumps to the real color. With the
     * color already cached, the click paints the real color
     * directly. This code is duplicated in each list adapter on
     * purpose (separate code per place): the shared controller
     * that replaced the Songs logic broke the Songs indicator
     * while Search/Queue kept working.
     */
private fun scheduleHighlightPrecompute() {
        val recyclerView = attachedRecyclerViews
            .firstOrNull { it.isAttachedToWindow }
            ?: attachedRecyclerViews.firstOrNull() ?: return
        // True debounce: remove the pending run and re-post, so a
        // fling keeps pushing it back and it fires once the list
        // settles. The old version only set a flag, so it fired
        // every 150 ms throughout the fling and queued palette
        // work for rows that had already flown past.
        precomputeRunnable?.let { runnable ->
            precomputeRecyclerView?.removeCallbacks(runnable)
        }
        val runnable = Runnable {
            precomputeScheduled = false
            precomputeRunnable = null
            precomputeRecyclerView = null
            precomputeVisibleHighlights()
        }
        precomputeRunnable = runnable
        precomputeRecyclerView = recyclerView
        precomputeScheduled = true
        recyclerView.postDelayed(runnable, PRECOMPUTE_DELAY_MS)
    }

private fun precomputeVisibleHighlights() {
        val scope = indicatorScope ?: return
        val mode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        // Other modes paint exact blue as their final color, so
        // there is nothing to precompute or validate for them.
        if (!isThemeHighlightMode(mode)) {
            return
        }
        val background = activity.surfaceColor()
        val visiblePositions = mutableListOf<Int>()
        for (recyclerView in attachedRecyclerViews.toList()) {
            for (i in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(i)
                if (child.layoutParams !is RecyclerView.LayoutParams) continue
                val rvHolder = try {
                    recyclerView.getChildViewHolder(child)
                } catch (e: ClassCastException) {
                    continue
                }
                // Playlist detail wraps this adapter in the drag
                // wrapper: the RecyclerView holder is the wrapper's,
                // not ours, so direct-bind (and precompute) silently
                // skipped every row and updates fell back to payload
                // notifies, which the item animator crossfades — the
                // playlist overlap. Our holder is recovered from the
                // itemView tag set in onCreateViewHolder; the wrapper
                // holder still carries the real adapter position.
                val holder = (rvHolder as? ViewHolder)
                    ?: (child.tag as? ViewHolder) ?: continue
                if (rvHolder is ViewHolder && rvHolder.bindingAdapter !== this) continue
                val position = rvHolder.bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    visiblePositions.add(position)
                }
            }
        }
        val targets = mutableListOf<Song>()
        val seenIds = mutableSetOf<Long>()
        // The current song is always a validation target, even
        // off-screen or with no visible rows yet, and goes first
        // so the job cap cannot starve it.
        lastPlayingSong?.takeIf {
            it.id != -1L && it.id == playingSongId
        }?.let { currentSong ->
            if (seenIds.add(currentSong.id)) targets.add(currentSong)
        }
        if (visiblePositions.isNotEmpty()) {
            val from = (visiblePositions.min() - 2).coerceAtLeast(0)
            val to = (visiblePositions.max() + 3)
                .coerceAtMost(dataSet.size - 1)
            for (index in from..to) {
                val song = dataSet.getOrNull(index) ?: continue
                if (seenIds.add(song.id)) targets.add(song)
            }
        }
        if (targets.isEmpty()) return
        val wantedKeys = targets
            .map { highlightCacheKey(it, mode, background) }
            .toMutableSet()
        targets.forEach { song ->
            precomputeHighlight(scope, song, mode, background)
        }
        // Cancel stale work for rows no longer near the viewport
        // (fast scroll queued far more than could ever be used);
        // the current song's job always survives. A stale-cancelled
        // pending revalidation is dropped with its job: an
        // unvalidated key revalidates when visible again, a
        // validated one when it next becomes current.
        val staleKeys = precomputeJobs.keys.filter { key ->
            key !in wantedKeys && key.songId != playingSongId
        }
        staleKeys.forEach { key ->
            precomputeJobs.remove(key)?.cancel()
            precomputingKeys.remove(key)
            pendingHighlightKeys.remove(key)
        }
    }

private fun precomputeHighlight(
        scope: kotlinx.coroutines.CoroutineScope,
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int,
        forceValidation: Boolean = false
    ) {
        if (song.id == -1L) return
        val cacheKey = highlightCacheKey(song, mode, background)
        val pendingValidation = cacheKey in pendingHighlightKeys
        // A cached color alone never skips validation: only a
        // color validated against the fresh cover in this attach
        // generation (and not pending revalidation) is skipped.
        if (!forceValidation && !pendingValidation &&
            validatedHighlightColor(cacheKey) != null
        ) {
            return
        }
        if (!forceValidation && !pendingValidation &&
            cacheKey in precomputeFailedKeys
        ) {
            return
        }
        val existingJob = precomputeJobs[cacheKey]
        if (existingJob != null) {
            if (!forceValidation) return
            // The in-flight load started before the trigger that
            // forced this validation, so it may predate the cover
            // edit; replace it. Its completion is identity-checked
            // below and cannot overwrite the fresh result.
            existingJob.cancel()
            precomputeJobs.remove(cacheKey)
            precomputingKeys.remove(cacheKey)
        }
        if (!precomputingKeys.add(cacheKey)) {
            if (!forceValidation) return
            // Dedupe entry without a registered job (cancelled
            // before dispatch): a forced validation must not be
            // blocked by it forever.
            precomputingKeys.remove(cacheKey)
            if (!precomputingKeys.add(cacheKey)) return
        }
        // Cap the queue: a long fling must not accumulate unbounded
        // palette jobs behind the semaphore. The current song is
        // exempt so its validation always runs.
        if (precomputeJobs.size >= PRECOMPUTE_MAX_JOBS &&
            song.id != playingSongId
        ) {
            precomputingKeys.remove(cacheKey)
            return
        }
        val expectedCoverHash = highlightCoverHashes[cacheKey]
        val expectedColor = highlightColorCache[cacheKey]
        // LAZY + assign-then-start: the body could otherwise
        // finish (or throw) before the job is in the map, and
        // its identity-checked finally would leave the dedupe
        // key behind.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = precomputeSemaphore.withPermit {
                    computeHighlightColor(
                        song, mode, background,
                        expectedCoverHash, expectedColor
                    )
                }
                // Replaced/cancelled job: a newer validation (or a
                // detach) owns this key now; never cache, mark
                // validated/failed, or repaint from the stale load.
                if (precomputeJobs[cacheKey] !==
                    currentCoroutineContext()[Job]
                ) {
                    return@launch
                }
                val coverHash = result.coverHash
                val color = result.color
                if (coverHash == null || color == null) {
                    // Cover failed to load/hash: do not cache an
                    // error-palette color and do not mark
                    // validated. Retry is bounded to the next
                    // attach generation, mode/cover-source change,
                    // or this song becoming current. The scheme
                    // path still colors the row when it plays.
                    pendingHighlightKeys.remove(cacheKey)
                    validatedHighlightKeys.remove(cacheKey)
                    addPrecomputeFailedKey(cacheKey)
                    return@launch
                }
                if (result.coverUnchanged &&
                    (highlightCoverHashes[cacheKey] != coverHash ||
                        highlightColorCache[cacheKey] != color)
                ) {
                    // The hash/color association changed while the
                    // load ran (scheme insert, eviction), so the
                    // skipped palette computation no longer proves
                    // the cached color matches this cover. Requeue
                    // once; the next load has no matching hash and
                    // recomputes from the fresh bitmap.
                    addPendingHighlightKey(cacheKey)
                    precomputeFailedKeys.remove(cacheKey)
                    scheduleHighlightPrecompute()
                    return@launch
                }
                pendingHighlightKeys.remove(cacheKey)
                precomputeFailedKeys.remove(cacheKey)
                putHighlightCache(cacheKey, color, coverHash)
                // Repaint the current row when the fresh color
                // replaces a pending default or a different
                // (stale/scheme) color. Same color = no churn.
                // The key probe keeps a job from an old
                // mode/background/environment from painting over
                // the current one.
                if (song.id == playingSongId &&
                    (highlightColor == null || highlightColor != color) &&
                    highlightCacheKey(
                        song,
                        Preferences.getNowPlayingColorSchemeMode(
                            Preferences.nowPlayingScreen
                        ),
                        activity.surfaceColor()
                    ) == cacheKey
                ) {
                    highlightColor = color
                    updatePlayingRows(
                        song.id, song.id, playingPosition, playingPosition
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Precompute is best-effort: the pending default
                // color and the scheme color still apply. A forced
                // revalidation that throws drops the old validated
                // protection and is bounded like a failed load.
                if (precomputeJobs[cacheKey] ===
                    currentCoroutineContext()[Job] &&
                    pendingHighlightKeys.remove(cacheKey)
                ) {
                    validatedHighlightKeys.remove(cacheKey)
                    addPrecomputeFailedKey(cacheKey)
                }
            } finally {
                // Identity-checked: a cancelled old job must
                // not drop a newer job's dedupe entry.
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
     * The same highlight color [resolveHighlightColor] derives
     * from a generated scheme, computed directly from the cover
     * so it is ready before the song is played. The load bypasses
     * Coil's memory/disk read caches (WRITE_ONLY still writes the
     * fresh result back), so the hash below is of the actual
     * current cover even when rawDateModified did not change.
     * When the fresh hash matches the stored one, the cached
     * color is kept and the palette work is skipped; otherwise
     * the color is recomputed from this same fresh bitmap. Null
     * color/hash when the cover cannot be loaded or hashed: an
     * error-palette color is never cached as the real color.
     */
    private suspend fun computeHighlightColor(
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int,
        expectedCoverHash: Long?,
        expectedColor: Int?
    ): HighlightCoverResult {
        val result = SingletonImageLoader.get(activity).execute(
            ImageRequest.Builder(activity)
                .data(song)
                .size(PRECOMPUTE_COVER_SIZE)
                .memoryCachePolicy(CachePolicy.WRITE_ONLY)
                .diskCachePolicy(CachePolicy.WRITE_ONLY)
                .allowHardware(false)
                .build()
        )
        if (result !is SuccessResult) {
            return HighlightCoverResult(null, null, false)
        }
        val bitmap = result.image.toBitmap()
        if (bitmap.isRecycled) {
            return HighlightCoverResult(null, null, false)
        }
        val coverHash = coverBitmapHash(bitmap)
            ?: return HighlightCoverResult(null, null, false)
        if (expectedCoverHash != null && expectedColor != null &&
            coverHash == expectedCoverHash
        ) {
            return HighlightCoverResult(expectedColor, coverHash, true)
        }
        val palette = PaletteProcessor.getPaletteColor(activity, bitmap)
        // Generate the exact scheme the player would generate
        // for this palette and resolve through the same path, so
        // the precomputed color is identical to the scheme color
        // that replaces it (no subtle shift on scheme arrival).
        val scheme = PlayerColorScheme.autoColorScheme(activity, palette, mode)
            .copy(songId = song.id)
        val color = resolveHighlightColor(scheme, song.id, mode, background)
            ?: return HighlightCoverResult(null, null, false)
        return HighlightCoverResult(color, coverHash, false)
    }

    /** Stable FNV-1a hash of the decoded cover: dimensions plus a
     * sampled pixel grid (edges included). Recycled bitmaps fail
     * cleanly; hardware bitmaps are copied to software first
     * because their pixels cannot be read directly. */
    private fun coverBitmapHash(bitmap: Bitmap): Long? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return null
        }
        var copiedBitmap: Bitmap? = null
        try {
            val effectiveBitmap =
                if (bitmap.config == Bitmap.Config.HARDWARE) {
                    bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        ?.also { copiedBitmap = it }
                        ?: return null
                } else {
                    bitmap
                }
            if (effectiveBitmap.isRecycled) return null
            var hash = -3750763034362895579L
            fun mix(value: Int) {
                for (shift in 0..24 step 8) {
                    hash = hash xor ((value ushr shift) and 0xFF).toLong()
                    hash *= 1099511628211L
                }
            }
            mix(effectiveBitmap.width)
            mix(effectiveBitmap.height)
            val sampleCountX = minOf(
                effectiveBitmap.width, COVER_HASH_SAMPLES_PER_AXIS
            )
            val sampleCountY = minOf(
                effectiveBitmap.height, COVER_HASH_SAMPLES_PER_AXIS
            )
            for (sampleY in 0 until sampleCountY) {
                val y = if (sampleCountY == 1) {
                    0
                } else {
                    sampleY * (effectiveBitmap.height - 1) /
                        (sampleCountY - 1)
                }
                for (sampleX in 0 until sampleCountX) {
                    val x = if (sampleCountX == 1) {
                        0
                    } else {
                        sampleX * (effectiveBitmap.width - 1) /
                            (sampleCountX - 1)
                    }
                    mix(effectiveBitmap.getPixel(x, y))
                }
            }
            return hash
        } catch (e: RuntimeException) {
            return null
        } finally {
            copiedBitmap?.recycle()
        }
    }

private fun adjustHighlightContrast(raw: Int, background: Int): Int {
        // Exact blue is final and never adjusted.
        if (raw == FALLBACK_BLUE) return raw
        var adjusted = raw
        var steps = 0
        // 4.5:1 (text contrast), not the old 3:1 which left
        // titles washed out on some backgrounds.
        while (ColorUtils.calculateContrast(adjusted, background) < 4.5 &&
            steps < 8
        ) {
            adjusted = if (ColorUtils.calculateLuminance(background) > 0.5) {
                ColorUtils.blendARGB(adjusted, 0xFF000000.toInt(), 0.25f)
            } else {
                ColorUtils.blendARGB(adjusted, 0xFFFFFFFF.toInt(), 0.25f)
            }
            steps++
        }
        return adjusted
    }

private fun bindPlayingIndicator(
        holder: ViewHolder,
        song: Song,
        isChecked: Boolean,
        position: Int
    ) {
        val isCurrentSong = song.id != -1L && song.id == playingSongId &&
            position == playingPosition
        // While the theme color is pending (highlightColor null)
        // the current song keeps the default title/EQ color;
        // title + EQ recolor together when the real color
        // arrives. Blue here is only the final color of the
        // other modes.
        val rawColor = if (isCurrentSong) highlightColor else null
        // The row background the title actually sits on: palette
        // card color when known, the dark scrim of the image
        // layout, the checked-row container, else the surface
        // the color was already adjusted against.
        val rowBackground = when {
            holder.paletteColorContainer != null ->
                holder.paletteBackgroundColor
            itemLayoutRes == R.layout.item_image_gradient -> 0xFF000000.toInt()
            isChecked -> checkedRowBackground()
            else -> null
        }
        val color = if (rawColor != null && rowBackground != null) {
            adjustHighlightContrast(rawColor, rowBackground)
        } else {
            rawColor
        }
        // Non-current palette rows keep their palette title
        // color; restoring the layout default there was the
        // ColoredCard highlight being overwritten/reset wrongly.
        val defaultColor = holder.palettePrimaryTextColor
            ?: holder.defaultTitleColor
        val titleColor = color ?: defaultColor
        titleColor?.let { holder.title?.setTextColor(it) }
        // State on the row itself for TalkBack; the EQ view is
        // not a separate accessibility stop.
        ViewCompat.setStateDescription(
            holder.itemView,
            when {
                !isCurrentSong -> null
                isPlayingNow -> activity.getString(R.string.now_playing)
                isBufferingNow -> "Buffering"
                else -> "Paused"
            }
        )
        holder.playingEq?.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // GONE, not INVISIBLE: only the current unchecked
            // row reserves the EQ slot, so every other title
            // gets the full width. The accepted tradeoff is a
            // layout shift only on the row gaining/losing EQ.
            visibility = if (isCurrentSong && !isChecked) {
                View.VISIBLE
            } else {
                View.GONE
            }
            contentDescription = null
            if (isCurrentSong) {
                setBarsColor(
                    color ?: defaultColor
                        ?: holder.text?.currentTextColor ?: 0
                )
                // Animate only while audio is actually playing.
                // Paused, buffering and the song-change
                // transition settle to all-small bars instead of
                // freezing mid-height.
                if (isPlayingNow) {
                    isAnimating = true
                } else {
                    showSmallBars()
                }
            } else {
                showSmallBars()
            }
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val song: Song = dataSet[position]
        val isChecked = isCheckedAt(position, song)
        holder.isActivated = isChecked
        holder.menu?.isGone = isChecked
        holder.title?.text = getSongTitle(song)
        holder.text?.text = getSongText(song)
        holder.boundItemId = song.id
        // Palette colors belong to the previous song on a
        // recycled holder until the new cover loads.
        holder.palettePrimaryTextColor = null
        holder.paletteBackgroundColor = null
        bindPlayingIndicator(holder, song, isChecked, position)
        // Check if imageContainer exists, so we can have a smooth transition without
        // CardView clipping, if it doesn't exist in current layout set transition name to image instead.
        if (holder.imageContainer != null) {
            holder.imageContainer.transitionName = song.id.toString()
        } else {
            holder.image?.transitionName = song.id.toString()
        }
        // Palette load is async and overwrites the title color:
        // re-apply the indicator after it lands so the playing
        // highlight (ColoredCard) is never painted over.
        holder.loadPaletteImage(song, DEFAULT_SONG_IMAGE) {
            if (holder.boundItemId == song.id) {
                bindPlayingIndicator(
                    holder, song, isCheckedAt(position, song), position
                )
            }
        }
        scheduleHighlightPrecompute()
    }

    private fun getSongTitle(song: Song): String {
        return when (sortMode?.selectedKey) {
            SortKey.FileName -> song.fileName
            else -> song.title
        }
    }

    protected open fun getSongText(song: Song): String? {
        return when (sortMode?.selectedKey) {
            SortKey.Year -> if (song.year > 0) {
                buildInfoString(song.displayArtistName(), song.year.toString())
            } else {
                song.displayArtistName()
            }

            SortKey.Album -> buildInfoString(song.displayArtistName(), song.albumName)

            else -> song.songInfo()
        }
    }

    override fun getItemCount(): Int {
        return dataSet.size
    }

    /**
     * Stable ID unique per occurrence: duplicate copies of the
     * same song (a playlist can hold a song twice) must not share
     * an ID, or RecyclerView crashes on the duplicate stable ID.
     *
     * Encoding: song ID shifted left by
     * [STABLE_ID_OCCURRENCE_BITS], OR-ed with the occurrence index
     * among earlier copies of the same song. That is injective
     * (no cross-song collision, unlike a multiply/hash mix) for
     * song IDs in [0, 2^43) with fewer than 2^20 copies of one
     * song — MediaStore IDs are small positive row IDs, far
     * inside that range. The ID is stable across reorders and
     * data-set replacement as long as the relative order of the
     * duplicate copies themselves does not change; dragging one
     * copy past another swaps their occurrence indices, which is
     * harmless because the copies are the same song and the
     * indicator / multi-select state is position-based, not
     * stable-ID-based.
     *
     * Outside the encodable range (negative placeholder ID, a
     * theoretical ID >= 2^43, or >= 2^20 copies) a position-based
     * ID in the reserved negative range keeps IDs unique and
     * avoids the crash, at the cost of stability across moves
     * for those rows only. Out-of-bounds positions return
     * [RecyclerView.NO_ID] instead of throwing.
     */
    override fun getItemId(position: Int): Long {
        val song = dataSet.getOrNull(position) ?: return RecyclerView.NO_ID
        var occurrence = 0
        for (index in 0 until position) {
            if (dataSet[index].id == song.id) occurrence++
        }
        return if (song.id in 0 until STABLE_ID_MAX_SONG_ID &&
            occurrence < STABLE_ID_MAX_OCCURRENCE
        ) {
            (song.id shl STABLE_ID_OCCURRENCE_BITS) or occurrence.toLong()
        } else {
            Long.MIN_VALUE + position
        }
    }

    override fun getIdentifier(position: Int): Song? {
        return dataSet[position]
    }

    override fun getName(item: Song): String? {
        return item.title
    }

    override fun onMultipleItemAction(menuItem: MenuItem, selection: List<Song>) {
        callback?.songsMenuItemClick(selection, menuItem)
    }

    override fun getPopupText(view: View, position: Int): CharSequence {
        val song = dataSet.getOrNull(position) ?: return ""
        return when (sortMode?.selectedKey) {
            SortKey.Album -> song.albumName.asSectionName(sortMode)
            SortKey.Artist -> song.displayArtistName().asSectionName(sortMode)
            SortKey.Name -> song.title.asSectionName(sortMode)
            SortKey.Year -> ""
            SortKey.FileName -> song.fileName.asSectionName(sortMode)
            else -> song.title.asSectionName(sortMode)
        }
    }

    open inner class ViewHolder(view: View) : MediaEntryViewHolder(view) {
        protected open val song: Song
            get() = dataSet[bindingAdapterPosition]

        @get:MenuRes
        protected open val songMenuRes: Int
            get() = R.menu.menu_item_song

        protected val sharedElements: Array<Pair<View, String>>?
            get() = if (image != null && image.isVisible) arrayOf(image to image.transitionName) else null

        protected val songClickBehavior: SongClickBehavior
            get() = Preferences.songClickAction

        @CallSuper
        protected open fun onPrepareSongMenu(menu: Menu) {
            menu.findItem(R.id.action_play)
                ?.isVisible = !songClickBehavior.isAbleToPlay || Preferences.playOptionAlwaysVisible
        }

        protected open fun onSongMenuItemClick(item: MenuItem): Boolean {
            if (item.itemId == R.id.action_play) {
                val playerViewModel = activity.getViewModel<PlayerViewModel>()
                val playOptionBehavior = Preferences.playOptionClickBehavior
                playerViewModel.openSongs(bindingAdapterPosition, dataSet, playOptionBehavior)
                return true
            }
            return callback?.songMenuItemClick(song, item, sharedElements) ?: false
        }

        override fun onClick(view: View) {
            if (isInQuickSelectMode) {
                toggleChecked(bindingAdapterPosition)
            } else {
                val songClickBehavior = Preferences.songClickAction
                val playerViewModel = activity.getViewModel<PlayerViewModel>()
                playerViewModel.openSongs(bindingAdapterPosition, dataSet, songClickBehavior)
                if (!songClickBehavior.isAbleToPlay) {
                    activity.showToast(R.string.added_title_to_playing_queue)
                }
            }
        }

        override fun onLongClick(view: View): Boolean {
            return toggleChecked(bindingAdapterPosition)
        }

        init {
            play?.hide()
            menu?.setOnClickListener(object : OnClickMenu() {
                override val popupMenuRes: Int
                    get() = songMenuRes

                override fun onPreparePopup(menu: Menu) {
                    onPrepareSongMenu(menu)
                }

                override fun onMenuItemClick(item: MenuItem): Boolean {
                    return onSongMenuItemClick(item)
                }
            })
        }
    }

    init {
        setHasStableIds(true)
    }

}