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

package com.mardous.booming.ui.adapters

import android.content.SharedPreferences
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.mardous.booming.R
import com.mardous.booming.coil.DEFAULT_GENRE_IMAGE
import com.mardous.booming.coil.albumImage
import com.mardous.booming.coil.artistImage
import com.mardous.booming.coil.placeholderDrawableRes
import com.mardous.booming.coil.playlistImage
import com.mardous.booming.coil.songImage
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.data.local.room.PlaylistWithSongs
import com.mardous.booming.data.model.Album
import com.mardous.booming.data.model.Artist
import com.mardous.booming.data.model.Genre
import com.mardous.booming.data.model.Song
import com.mardous.booming.extensions.media.albumInfo
import com.mardous.booming.extensions.media.artistInfo
import com.mardous.booming.extensions.media.asNumberOfSongs
import com.mardous.booming.extensions.media.displayArtistName
import com.mardous.booming.extensions.media.displayName
import com.mardous.booming.extensions.media.songInfo
import com.mardous.booming.extensions.resources.surfaceColor
import com.mardous.booming.ui.ISearchCallback
import com.mardous.booming.ui.component.base.AbsMultiSelectAdapter
import com.mardous.booming.ui.component.menu.OnClickMenu
import com.mardous.booming.ui.component.views.PlayingEqBarsView
import com.mardous.booming.ui.screen.player.PlayerViewModel
import com.mardous.booming.util.NOW_PLAYING_SCREEN
import com.mardous.booming.util.Preferences
import java.util.Collections
import java.util.WeakHashMap
import kotlin.properties.Delegates
import kotlin.reflect.KProperty
import kotlinx.coroutines.Job
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.mardous.booming.core.model.PaletteColor
import com.mardous.booming.core.palette.PaletteProcessor
import com.mardous.booming.extensions.isNightMode
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koin.androidx.viewmodel.ext.android.getViewModel

class SearchAdapter(
    private val activity: FragmentActivity,
    dataSet: List<Any>,
    private val callback: ISearchCallback? = null
) : AbsMultiSelectAdapter<SearchAdapter.ViewHolder, Song>(activity, R.menu.menu_media_selection) {

    var dataSet by Delegates.observable(dataSet) { _: KProperty<*>, _: List<Any>, _: List<Any> ->
        notifyDataSetChanged()
    }

    // Currently playing song indicator, self-contained in this
    // adapter (same pattern as SongAdapter build #57, kept
    // separate on purpose: the shared controller that replaced
    // the Songs logic broke the Songs list indicator).
    private var playingSongId: Long = -1L
    private var isPlayingNow: Boolean = false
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
        val isNightMode: Boolean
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
                key == Preferences.getNowPlayingColorSchemeKey(
                    Preferences.nowPlayingScreen
                )
            ) {
                refreshHighlightColorForModeChange()
            }
        }
    // Leak cleanup, kept in this adapter's own code: some
    // screens (Search, folder/genre/year detail, detail list)
    // never null the adapter when their view goes away, so
    // onDetachedFromRecyclerView never runs for them and the
    // preference listener, collector and precompute jobs would
    // stay registered/running for every visit. Window detach
    // is the signal those screens do give: stop everything
    // when no attached RecyclerView is in a window any more,
    // and start again on re-attach (tab switch, back-stack
    // return), seeding the current state first so the row
    // does not paint the stale song/color for a frame.
    private val windowAttachListeners =
        WeakHashMap<RecyclerView, View.OnAttachStateChangeListener>()
    private var playingIndicatorStarted = false
    private val precomputeRunnable = Runnable {
        precomputeScheduled = false
        precomputeVisibleHighlights()
    }

    private fun refreshHighlightColorForModeChange() {
        // Schedule first: even if there is nothing to
        // re-resolve yet, visible rows should precompute in
        // the new mode instead of waiting for the next bind.
        scheduleHighlightPrecompute()
        val song = lastPlayingSong ?: return
        val scheme = lastColorScheme ?: return
        if (song.id != playingSongId) return
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        val background = activity.surfaceColor()
        val cacheKey = HighlightCacheKey(
            song.id, preferredMode, background,
            song.rawDateModified, activity.isNightMode
        )
        // New mode not ready yet: cached/precomputed color for
        // that mode, or null (pending default) — never the
        // old mode's color. Other modes resolve to exact blue
        // directly, as their final color.
        val newColor = resolveHighlightColor(
            scheme, song.id, preferredMode, background
        ) ?: highlightColorCache[cacheKey]
        if (newColor != highlightColor) {
            highlightColor = newColor
            updatePlayingRows(song.id, song.id)
        }
        scheduleHighlightPrecompute()
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecyclerViews.add(recyclerView)
        if (recyclerView !in windowAttachListeners) {
            // The listener captures only this adapter, never the
            // RecyclerView (it arrives as the callback view), so
            // the weak map key can still be collected.
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    val attached = view as? RecyclerView ?: return
                    if (attached in attachedRecyclerViews) {
                        startPlayingIndicator(attached, seedCurrentState = true)
                    }
                }

                override fun onViewDetachedFromWindow(view: View) {
                    val detached = view as? RecyclerView ?: return
                    // isAttachedToWindow is still true inside
                    // this callback, so exclude the detaching
                    // view explicitly.
                    if (attachedRecyclerViews.none {
                            it !== detached && it.isAttachedToWindow
                        }
                    ) {
                        stopPlayingIndicator()
                    } else {
                        // The scheduled precompute may be queued
                        // on the detaching view, where it would
                        // sit until re-attach and block scheduling
                        // for the view that is still showing.
                        cancelScheduledPrecompute()
                        scheduleHighlightPrecompute(exclude = detached)
                    }
                }
            }
            windowAttachListeners[recyclerView] = listener
            recyclerView.addOnAttachStateChangeListener(listener)
        }
        startPlayingIndicator(recyclerView)
    }

    private fun startPlayingIndicator(
        recyclerView: RecyclerView,
        seedCurrentState: Boolean = false
    ) {
        val lifecycleOwner = recyclerView.findViewTreeLifecycleOwner()
        if (lifecycleOwner?.lifecycle?.currentState == Lifecycle.State.DESTROYED) {
            return
        }
        if (!modeListenerRegistered) {
            Preferences.registerOnSharedPreferenceChangeListener(
                modeChangeListener
            )
            modeListenerRegistered = true
        }
        if (playingStateJob?.isActive == true) {
            // Refresh the precompute scope: the first view may be
            // gone while this RecyclerView is still alive.
            indicatorScope = lifecycleOwner?.lifecycleScope
                ?: activity.lifecycleScope
            // Mode may have changed while detached (listener
            // was unregistered): re-resolve before repainting.
            refreshHighlightColorForModeChange()
            updatePlayingRows(playingSongId, playingSongId)
            scheduleHighlightPrecompute()
            return
        }
        // Collect in the view's lifecycle when available so the
        // collector dies with the fragment view even where the
        // fragment never nulls the adapter; activity scope would
        // leak one collector per visit to those screens.
        val scope = lifecycleOwner?.lifecycleScope
            ?: activity.lifecycleScope
        indicatorScope = scope
        val playerViewModel = activity.getViewModel<PlayerViewModel>()
        if (seedCurrentState && playingIndicatorStarted) {
            // Restart after a window-detach stop: seed the
            // current state synchronously, before the
            // re-attached rows bind, so they do not paint the
            // stale song/color while the collector restarts.
            // An empty song seeds too: this only runs on a
            // restart, where the flow value is the retained
            // last state, so empty means the queue really was
            // cleared while detached and the stale indicator
            // must clear instead of painting for a frame.
            applyPlayingState(
                playerViewModel.currentSong,
                playerViewModel.isPlaying,
                playerViewModel.colorScheme
            )
        }
        playingIndicatorStarted = true
        playingStateJob = scope.launch {
            combine(
                playerViewModel.currentSongFlow,
                playerViewModel.isPlayingFlow,
                playerViewModel.colorSchemeFlow
            ) { song, isPlaying, scheme -> Triple(song, isPlaying, scheme) }
                .collect { (song, isPlaying, scheme) ->
                    applyPlayingState(song, isPlaying, scheme)
                }
        }
        // Restarting after a window-detach stop rebinds no
        // rows, so nothing else would schedule neighbour
        // precompute until the next scroll/bind.
        scheduleHighlightPrecompute()
    }

    private fun applyPlayingState(
        song: Song,
        isPlaying: Boolean,
        scheme: PlayerColorScheme
    ) {
        lastPlayingSong = song
        lastColorScheme = scheme
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        val background = activity.surfaceColor()
        val cacheKey = HighlightCacheKey(
            song.id, preferredMode, background,
            song.rawDateModified, activity.isNightMode
        )
        val resolvedColor = resolveHighlightColor(
            scheme, song.id, preferredMode, background
        )
        if (resolvedColor != null &&
            scheme.mode == preferredMode && scheme.songId == song.id
        ) {
            if (highlightColorCache.size >= HIGHLIGHT_CACHE_MAX &&
                cacheKey !in highlightColorCache
            ) {
                // Evict only the oldest non-current
                // entry: clear-all wiped every
                // precomputed neighbour color.
                highlightColorCache.keys.firstOrNull {
                    it.songId != song.id
                }?.let { highlightColorCache.remove(it) }
            }
            highlightColorCache[cacheKey] = resolvedColor
        }
        // Pending scheme: cached/precomputed real
        // color, or null (default title/EQ color)
        // if it is not ready yet — never blue
        // interim in the theme modes, and never
        // the previous song's color. Other modes
        // resolve to blue directly above, as
        // their final color.
        val newColor = resolvedColor
            ?: highlightColorCache[cacheKey]
        if (song.id == playingSongId && isPlaying == isPlayingNow &&
            newColor == highlightColor
        ) {
            return
        }
        val oldId = playingSongId
        playingSongId = song.id
        isPlayingNow = isPlaying
        highlightColor = newColor
        updatePlayingRows(oldId, playingSongId)
    }

    private fun cancelScheduledPrecompute() {
        attachedRecyclerViews.forEach {
            it.removeCallbacks(precomputeRunnable)
        }
        precomputeScheduled = false
    }

    private fun stopPlayingIndicator() {
        cancelScheduledPrecompute()
        playingStateJob?.cancel()
        playingStateJob = null
        indicatorScope = null
        precomputeJobs.values.forEach { it.cancel() }
        precomputeJobs.clear()
        // A job cancelled before its body dispatched never
        // runs its finally; without this its dedupe key
        // would block precompute for that song forever on
        // a reused adapter instance.
        precomputingKeys.clear()
        if (modeListenerRegistered) {
            Preferences.unregisterOnSharedPreferenceChangeListener(
                modeChangeListener
            )
            modeListenerRegistered = false
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        cancelScheduledPrecompute()
        windowAttachListeners.remove(recyclerView)?.let {
            recyclerView.removeOnAttachStateChangeListener(it)
        }
        attachedRecyclerViews.remove(recyclerView)
        if (attachedRecyclerViews.isEmpty()) {
            stopPlayingIndicator()
        } else {
            scheduleHighlightPrecompute()
        }
        super.onDetachedFromRecyclerView(recyclerView)
    }

    /**
     * Update visible song rows directly on their holders (a
     * notifyItemChanged would run the change crossfade and draw
     * the old-colored title over the new one). Matching rows
     * that are not visible get a payload notify so a cached
     * holder cannot scroll back in with stale color/EQ.
     */
    private fun updatePlayingRows(oldId: Long, newId: Long) {
        val computing = attachedRecyclerViews.firstOrNull { it.isComputingLayout }
        if (computing != null) {
            computing.post { updatePlayingRows(oldId, newId) }
            return
        }
        val visiblePositions = mutableSetOf<Int>()
        for (recyclerView in attachedRecyclerViews.toList()) {
            for (i in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(i)
                if (child.layoutParams !is RecyclerView.LayoutParams) continue
                val holder = try {
                    recyclerView.getChildViewHolder(child)
                } catch (e: ClassCastException) {
                    continue
                } as? ViewHolder ?: continue
                if (holder.bindingAdapter !== this) continue
                val position = holder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) continue
                visiblePositions.add(position)
                val song = dataSet.getOrNull(position) as? Song ?: continue
                if (song.id == oldId || song.id == newId) {
                    bindPlayingIndicator(holder, song, isChecked(song))
                }
            }
        }
        dataSet.forEachIndexed { index, item ->
            if (item is Song && (item.id == oldId || item.id == newId) &&
                index !in visiblePositions
            ) {
                notifyItemChanged(index, PAYLOAD_PLAYING_STATE)
            }
        }
    }

    /**
     * Highlight color follows the player color mode: Material
     * You (and Enhanced) uses the Material You primary color,
     * Vibrant (and Enhanced) uses the player title color, every
     * other mode uses blue. Null means this song's scheme is
     * not ready yet; never returns the previous song's color.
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
        if (scheme.mode != preferredMode || scheme.songId != songId) return null
        val usable = raw != 0 && android.graphics.Color.alpha(raw) != 0
        if (!usable) return FALLBACK_BLUE
        return adjustHighlightContrast(raw, background)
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
    private fun scheduleHighlightPrecompute(exclude: RecyclerView? = null) {
        if (precomputeScheduled) return
        // Only queue on a view that is in a window: a runnable
        // queued on a detached view only runs when it
        // re-attaches (if ever) and blocks scheduling for the
        // showing view meanwhile. Window attach schedules
        // again, so nothing is lost by skipping here.
        val recyclerView = attachedRecyclerViews.firstOrNull {
            it !== exclude && it.isAttachedToWindow
        } ?: return
        precomputeScheduled = true
        // Debounced: binds during a scroll keep arriving, so wait
        // until the list settles instead of extracting palettes
        // for every row that flies past.
        recyclerView.postDelayed(precomputeRunnable, PRECOMPUTE_DELAY_MS)
    }

    private fun precomputeVisibleHighlights() {
        // A scope whose lifecycle ended while this adapter
        // lives on another view would swallow the precompute
        // jobs (cancelled scope, body never runs, dedupe key
        // stuck): fall back to a showing view's scope.
        val scope = indicatorScope?.takeIf { it.isActive }
            ?: attachedRecyclerViews.firstOrNull { it.isAttachedToWindow }
                ?.findViewTreeLifecycleOwner()?.lifecycleScope
                ?.takeIf { it.isActive }
                ?.also { indicatorScope = it }
            ?: return
        val mode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        // Other modes paint exact blue as their final color, so
        // there is nothing to precompute for them.
        if (mode != PlayerColorScheme.Mode.MaterialYou &&
            mode != PlayerColorScheme.Mode.MaterialYouEnhanced &&
            mode != PlayerColorScheme.Mode.VibrantColor &&
            mode != PlayerColorScheme.Mode.VibrantColorEnhanced
        ) {
            return
        }
        val background = activity.surfaceColor()
        val visiblePositions = mutableListOf<Int>()
        for (recyclerView in attachedRecyclerViews.toList()) {
            for (i in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(i)
                if (child.layoutParams !is RecyclerView.LayoutParams) continue
                val holder = try {
                    recyclerView.getChildViewHolder(child)
                } catch (e: ClassCastException) {
                    continue
                } as? ViewHolder ?: continue
                if (holder.bindingAdapter !== this) continue
                val position = holder.bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    visiblePositions.add(position)
                }
            }
        }
        if (visiblePositions.isEmpty()) return
        val from = (visiblePositions.min() - 2).coerceAtLeast(0)
        val to = (visiblePositions.max() + 3).coerceAtMost(dataSet.size - 1)
        val seenIds = mutableSetOf<Long>()
        for (index in from..to) {
            val song = dataSet.getOrNull(index) as? Song ?: continue
            if (!seenIds.add(song.id)) continue
            precomputeHighlight(scope, song, mode, background)
        }
    }

    private fun precomputeHighlight(
        scope: kotlinx.coroutines.CoroutineScope,
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int
    ) {
        if (song.id == -1L) return
        val cacheKey = HighlightCacheKey(
            song.id, mode, background,
            song.rawDateModified, activity.isNightMode
        )
        if (cacheKey in highlightColorCache || !precomputingKeys.add(cacheKey)) {
            return
        }
        // LAZY + assign-then-start: the body could otherwise
        // finish (or throw) before the job is in the map, and
        // its identity-checked finally would leave the dedupe
        // key behind.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val color = precomputeSemaphore.withPermit {
                    computeHighlightColor(song, mode, background)
                }
                if (color != null) {
                    // No clear-all eviction from precompute: a
                    // scrolling list would thrash the cache and
                    // drop colors that are about to be used.
                    // Evict only the oldest entry when full
                    // (never the current song's), so a color
                    // repainted below is always stored: an
                    // unstored repaint would flip back to the
                    // default color on the next collector
                    // emission (e.g. play/pause) while the
                    // scheme is still pending.
                    if (highlightColorCache.size >= HIGHLIGHT_CACHE_MAX &&
                        cacheKey !in highlightColorCache
                    ) {
                        highlightColorCache.keys.firstOrNull {
                            it.songId != playingSongId
                        }?.let { highlightColorCache.remove(it) }
                    }
                    highlightColorCache[cacheKey] = color
                    // The song became current before its color was
                    // ready and the row is showing the default
                    // color (pending): repaint with the real
                    // color right away instead of waiting for
                    // the scheme.
                    if (song.id == playingSongId &&
                        highlightColor == null &&
                        Preferences.getNowPlayingColorSchemeMode(
                            Preferences.nowPlayingScreen
                        ) == mode
                    ) {
                        highlightColor = color
                        updatePlayingRows(song.id, song.id)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Precompute is best-effort: the pending
                // default color and the scheme color still
                // apply as before.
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
     * so it is ready before the song is played: Vibrant uses the
     * palette primary text color, Material You uses the Monet
     * primary seeded by the palette vibrant color. A cover that
     * fails to load uses the error palette, matching the scheme
     * the player generates for a song without art.
     */
    private suspend fun computeHighlightColor(
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int
    ): Int? {
        val result = SingletonImageLoader.get(activity).execute(
            ImageRequest.Builder(activity)
                .data(song)
                .size(PRECOMPUTE_COVER_SIZE)
                .build()
        )
        val palette = if (result is SuccessResult) {
            val bitmap = result.image.toBitmap()
            if (bitmap.isRecycled) return null
            PaletteProcessor.getPaletteColor(activity, bitmap)
        } else {
            PaletteColor.errorColor(activity)
        }
        // Generate the exact scheme the player would generate
        // for this palette and resolve through the same path, so
        // the precomputed color is identical to the scheme color
        // that replaces it (no subtle shift on scheme arrival).
        val scheme = PlayerColorScheme.autoColorScheme(activity, palette, mode)
            .copy(songId = song.id)
        return resolveHighlightColor(scheme, song.id, mode, background)
    }

    private fun adjustHighlightContrast(raw: Int, background: Int): Int {
        var adjusted = raw
        var steps = 0
        while (ColorUtils.calculateContrast(adjusted, background) < 3.0 && steps < 6) {
            adjusted = if (ColorUtils.calculateLuminance(background) > 0.5) {
                ColorUtils.blendARGB(adjusted, 0xFF000000.toInt(), 0.25f)
            } else {
                ColorUtils.blendARGB(adjusted, 0xFFFFFFFF.toInt(), 0.25f)
            }
            steps++
        }
        return adjusted
    }

    private fun bindPlayingIndicator(holder: ViewHolder, song: Song, isChecked: Boolean) {
        val isCurrentSong = song.id != -1L && song.id == playingSongId
        // Null highlightColor = pending theme color: title
        // and EQ keep the default color until it is ready.
        val color = if (isCurrentSong) highlightColor else null
        val titleColor = color ?: holder.defaultTitleColor
        titleColor?.let { holder.title?.setTextColor(it) }
        holder.playingEq?.apply {
            isVisible = isCurrentSong && !isChecked
            contentDescription = when {
                !isCurrentSong -> null
                isPlayingNow -> "Now playing"
                else -> "Paused"
            }
            if (isCurrentSong) {
                setBarsColor(
                    color ?: holder.defaultTitleColor
                        ?: holder.text?.currentTextColor ?: 0
                )
                // Search list own code: animate only while audio is
                // actually playing. Paused, buffering and the
                // song-change transition (isPlayingNow false
                // until the new song really starts) settle to
                // all-small bars instead of freezing mid-height;
                // playback starting grows them back smoothly.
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

    private fun clearPlayingIndicator(holder: ViewHolder) {
        holder.defaultTitleColor?.let { holder.title?.setTextColor(it) }
        holder.playingEq?.apply {
            isVisible = false
            // Recycled/non-song row: reset to all-small bars so
            // it can never scroll back frozen mid-height.
            showSmallBars()
            contentDescription = null
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_PLAYING_STATE)) {
            val song = dataSet.getOrNull(position) as? Song
            if (song != null) {
                bindPlayingIndicator(holder, song, isChecked(song))
                return
            }
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun getIdentifier(position: Int): Song? {
        val item = dataSet[position]
        return item as? Song
    }

    override fun getName(item: Song): String {
        return item.title
    }

    override fun onMultipleItemAction(menuItem: MenuItem, selection: List<Song>) {
        callback?.onMultipleItemAction(menuItem, selection)
    }

    override fun getItemViewType(position: Int): Int {
        if (dataSet[position] is Album) return ALBUM
        if (dataSet[position] is Artist) return ARTIST
        if (dataSet[position] is Song) return SONG
        if (dataSet[position] is PlaylistWithSongs) return PLAYLIST
        return if (dataSet[position] is Genre) GENRE else HEADER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        if (viewType == HEADER) {
            return ViewHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.sub_header, parent, false), viewType
            )
        }
        return ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_list, parent, false), viewType)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        when (getItemViewType(position)) {
            ALBUM -> {
                clearPlayingIndicator(holder)
                val album = dataSet[position] as Album
                holder.title?.text = album.name.displayArtistName()
                holder.text?.text = album.albumInfo()
                holder.image?.let {
                    it.transitionName = album.id.toString()
                    it.albumImage(album)
                }
            }

            ARTIST -> {
                clearPlayingIndicator(holder)
                val artist = dataSet[position] as Artist
                holder.title?.text = artist.displayName()
                holder.text?.text = artist.artistInfo(holder.itemView.context)
                holder.image?.let {
                    it.transitionName = if (artist.isAlbumArtist) artist.name else artist.id.toString()
                    it.artistImage(artist)
                }
            }

            SONG -> {
                val song = dataSet[position] as Song
                val isChecked = isChecked(song)
                holder.isActivated = isChecked
                holder.menu?.isGone = isChecked
                holder.title?.text = song.title
                holder.text?.text = song.songInfo()
                bindPlayingIndicator(holder, song, isChecked)
                holder.image?.songImage(song)
                scheduleHighlightPrecompute()
            }

            PLAYLIST -> {
                clearPlayingIndicator(holder)
                val playlist = dataSet[position] as PlaylistWithSongs
                holder.title?.text = playlist.playlistEntity.playlistName
                holder.text?.text = playlist.songCount.asNumberOfSongs(holder.itemView.context)
                holder.image?.playlistImage(playlist)
            }

            GENRE -> {
                clearPlayingIndicator(holder)
                val genre = dataSet[position] as Genre
                holder.title?.text = genre.name
                holder.text?.text = genre.songCount.asNumberOfSongs(holder.itemView.context)
                holder.image?.load(genre) {
                    placeholderDrawableRes(holder.image.context, DEFAULT_GENRE_IMAGE)
                }
            }

            else -> {
                clearPlayingIndicator(holder)
                holder.title?.text = dataSet[position].toString()
            }
        }
    }

    override fun getItemCount(): Int {
        return dataSet.size
    }

    inner class ViewHolder(itemView: View, private val itemViewType: Int) :
        RecyclerView.ViewHolder(itemView), View.OnClickListener, View.OnLongClickListener {
        
        val image: ImageView? = itemView.findViewById(R.id.image)
        val title: TextView? = itemView.findViewById(R.id.title)
        val text: TextView? = itemView.findViewById(R.id.text)
        val menu: View? = itemView.findViewById(R.id.menu)
        val playingEq: PlayingEqBarsView? = itemView.findViewById(R.id.playing_eq)
        /** Title color from the layout, captured before any bind
         * so the highlight can be removed cleanly on recycle. */
        val defaultTitleColor: Int? = title?.currentTextColor

        init {
            itemView.setOnClickListener(this)
            itemView.setOnLongClickListener(this)
            // Ensure long click is enabled
            itemView.isLongClickable = true
        }

        var isActivated: Boolean
            get() = itemView.isActivated
            set(activated) {
                itemView.isActivated = activated
            }

        private val sharedElements: Array<Pair<View, String>>
            get() = arrayOf(image!! to image.transitionName)

        override fun onClick(view: View) {
            val item = dataSet[bindingAdapterPosition]
            when (itemViewType) {
                ALBUM -> callback?.albumClick(item as Album, sharedElements)
                ARTIST -> callback?.artistClick(item as Artist, sharedElements)
                SONG -> {
                    val song = item as Song
                    if (isInQuickSelectMode) {
                        toggleChecked(bindingAdapterPosition)
                    } else {
                        callback?.songClick(song, dataSet)
                    }
                }
                GENRE -> callback?.genreClick(item as Genre)
                PLAYLIST -> callback?.playlistClick(item as PlaylistWithSongs)
            }
        }

        override fun onLongClick(view: View): Boolean {
            return when (itemViewType) {
                SONG -> toggleChecked(bindingAdapterPosition)
                else -> menu?.let {
                    it.callOnClick()
                    true
                } ?: false
            }
        }

        private val menuRes = when (itemViewType) {
            SONG -> R.menu.menu_item_song
            ALBUM -> R.menu.menu_item_album
            ARTIST -> R.menu.menu_item_artist
            PLAYLIST -> R.menu.menu_item_playlist
            else -> 0
        }

        init {
            menu?.apply {
                visibility = if (menuRes != 0) {
                    setOnClickListener(object : OnClickMenu() {
                        override val popupMenuRes: Int
                            get() = menuRes

                        override fun onPreparePopup(menu: Menu) {
                            menu.removeItem(R.id.action_play)
                        }

                        override fun onMenuItemClick(item: MenuItem): Boolean {
                            when (val data = dataSet[bindingAdapterPosition]) {
                                is Song -> return callback?.songMenuItemClick(data, item) ?: false
                                is Album -> return callback?.albumMenuItemClick(data, item, sharedElements) ?: false
                                is Artist -> return callback?.artistMenuItemClick(data, item, sharedElements) ?: false
                                is PlaylistWithSongs -> return callback?.playlistMenuItemClick(data, item) ?: false
                            }
                            return false
                        }
                    })
                    View.VISIBLE
                } else {
                    View.GONE
                }
            }
        }
    }

    companion object {
        // Blue (#55B7FE), same as the Songs list: final in
        // other modes / unusable scheme, never pending.
        private const val FALLBACK_BLUE = 0xFF55B7FE.toInt()
        private const val PAYLOAD_PLAYING_STATE = "playing_state"
        private const val HIGHLIGHT_CACHE_MAX = 128
        private const val PRECOMPUTE_DELAY_MS = 150L
        private const val PRECOMPUTE_COVER_SIZE = 256
        private const val HEADER = 0
        private const val ALBUM = 1
        private const val ARTIST = 2
        private const val SONG = 3
        private const val PLAYLIST = 4
        private const val GENRE = 5
    }
}