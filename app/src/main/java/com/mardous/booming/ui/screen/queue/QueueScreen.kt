/*
 * Copyright (c) 2026 Christians Martínez Alvarado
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

package com.mardous.booming.ui.screen.queue

import android.annotation.SuppressLint
import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.preference.PreferenceManager
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.mardous.booming.R
import com.mardous.booming.core.palette.PaletteProcessor
import com.mardous.booming.extensions.isNightMode
import com.mardous.booming.extensions.systemContrast
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.model.theme.NowPlayingScreen
import com.mardous.booming.data.model.QueueSong
import com.mardous.booming.data.model.Song
import com.mardous.booming.extensions.media.displayArtistName
import com.mardous.booming.extensions.media.songCountStr
import com.mardous.booming.extensions.media.songInfo
import com.mardous.booming.extensions.media.songsDurationStr
import com.mardous.booming.extensions.observeKeyAsState
import com.mardous.booming.extensions.showToast
import com.mardous.booming.extensions.utilities.buildInfoString
import com.mardous.booming.playback.QUEUE_DEBOUNCE
import com.mardous.booming.ui.adapters.PlayingIndicatorState
import com.mardous.booming.ui.adapters.playingIndicatorState
import androidx.core.graphics.ColorUtils
import com.mardous.booming.ui.component.compose.AnimatedEqBars
import com.mardous.booming.ui.component.compose.BottomSheetDialogSurface
import com.mardous.booming.ui.component.compose.MediaImage
import com.mardous.booming.ui.component.compose.ObserveAsEvent
import com.mardous.booming.ui.component.compose.SmallHeader
import com.mardous.booming.ui.component.compose.menu.MenuDefaults
import com.mardous.booming.ui.component.compose.menu.MenuItem
import com.mardous.booming.ui.component.compose.menu.OverflowMenu
import com.mardous.booming.ui.screen.player.PlayerViewModel
import com.mardous.booming.util.IGNORE_MEDIA_STORE
import com.mardous.booming.util.LOCKED_QUEUE
import com.mardous.booming.util.MATERIAL_YOU
import com.mardous.booming.util.NOW_PLAYING_SCREEN
import com.mardous.booming.util.Preferences
import com.mardous.booming.util.USE_FOLDER_ART
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import my.nanihadesuka.compose.LazyColumnScrollbar
import my.nanihadesuka.compose.ScrollbarSettings
import org.koin.compose.viewmodel.koinActivityViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

@SuppressLint("LocalContextGetResourceValueCall")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    onAddToPlaylistClick: (List<Song>) -> Unit,
    onDeleteSongClick: (Song) -> Unit,
    onShareClick: (Song) -> Unit,
    onDetailsClick: (Song) -> Unit,
    playerViewModel: PlayerViewModel = koinActivityViewModel()
) {
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current

    val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    val coroutineScope = rememberCoroutineScope()

    val themeColors = MaterialTheme.colorScheme

    val isPlaying by playerViewModel.isPlayingFlow.collectAsStateWithLifecycle()
    val playWhenReady by playerViewModel.playWhenReadyFlow.collectAsStateWithLifecycle()
    val playbackState by playerViewModel.playbackStateFlow.collectAsStateWithLifecycle()
    val colorScheme by playerViewModel.colorSchemeFlow.collectAsStateWithLifecycle()
    val currentSong by playerViewModel.currentSongFlow.collectAsStateWithLifecycle()
    // Latest current song for precompute jobs that finish
    // after the song has already changed (cache eviction
    // below must never drop the new current song's color).
    val latestCurrentSongId by rememberUpdatedState(currentSong.id)

    // Queue indicator rules: only actually-playing animates;
    // paused/buffering/song-change settles to all-small bars;
    // ended removes the highlight entirely (idle with a
    // current song still shows it, as paused/buffering).
    val indicatorState = playingIndicatorState(playbackState, isPlaying, playWhenReady)
    val indicatorActive = indicatorState != PlayingIndicatorState.NONE
    val indicatorBackground = themeColors.primaryContainer.toArgb()
    // Null = pending: in Material You / Vibrant (and Enhanced)
    // modes, while the new song's scheme is still being
    // generated and no cached/precomputed color is ready, the
    // row keeps the default/content color (title and EQ)
    // instead of painting blue and then jumping to the real
    // color — the blue blink. Blue is only the final color
    // in the other modes (resolve returns it directly), where
    // it needs no preload and cannot blink. The real color
    // replaces the default as soon as the scheme for this
    // song arrives, and is cached by song+mode+background
    // for the next replay.
    val highlightColorCache = remember {
        mutableMapOf<List<Any>, Int>()
    }
    // Cover hash per cache key, Queue's own copy: if the
    // cover art changes while Song.rawDateModified stays the
    // same, the key above does not change either, so a cached
    // color alone must not skip validation forever. Visible
    // rows validate once per Queue entry (this composition),
    // and the current song revalidates when it changes; a
    // differing hash recomputes the color from the fresh
    // cover. Scheme-inserted colors have no hash and are
    // never marked validated.
    val coverHashes = remember {
        mutableMapOf<List<Any>, Long>()
    }
    val validatedKeys = remember {
        mutableSetOf<List<Any>>()
    }
    // In-flight precompute jobs by cache key, so stale work
    // (mode/background changed, scrolled out of range, queue
    // changed) can be cancelled instead of sitting ahead of
    // the rows the user is actually looking at in the
    // semaphore queue.
    val precomputeJobs = remember {
        mutableMapOf<List<Any>, Job>()
    }
    // Keys whose cover failed to load: the error-palette
    // color is not cached (it would stick after a transient
    // failure), but remember the failure itself so settled
    // scrolling does not reload the same broken cover on
    // every pass. The scheme color still resolves and
    // caches normally when the song is played.
    val precomputeFailedKeys = remember {
        mutableSetOf<List<Any>>()
    }
    // Palette extraction is CPU work; cap it so a settled queue
    // does not flood Dispatchers.Default.
    val precomputeSemaphore = remember { Semaphore(3) }
    // Observe the now-playing screen + color scheme prefs as
    // state: reading them once per composition meant a mode
    // change made elsewhere (split-screen settings, restore)
    // did not apply to an already-open queue until something
    // unrelated recomposed it.
    val nowPlayingScreenName by sharedPreferences.observeKeyAsState(
        NOW_PLAYING_SCREEN, Preferences.nowPlayingScreen.name
    )
    val observedNowPlayingScreen = remember(nowPlayingScreenName) {
        NowPlayingScreen.entries.firstOrNull { it.name == nowPlayingScreenName }
            ?: Preferences.nowPlayingScreen
    }
    val colorSchemeModeName by sharedPreferences.observeKeyAsState(
        Preferences.getNowPlayingColorSchemeKey(observedNowPlayingScreen), ""
    )
    val preferredMode = remember(observedNowPlayingScreen, colorSchemeModeName) {
        Preferences.getNowPlayingColorSchemeMode(observedNowPlayingScreen)
    }
    // Cache/resolve by color family: toggling Enhanced on or
    // off does not change the colors, so it must not miss the
    // cache and blink through the pending default.
    val preferredFamily = queueColorFamily(preferredMode)
    // Material You theme on/off changes the generated scheme
    // colors, so it belongs in the cache key (night mode
    // already was).
    val materialYouTheme by sharedPreferences.observeKeyAsState(
        MATERIAL_YOU, Preferences.isMaterialYouTheme
    )
    val nightMode = context.isNightMode
    // Cover-source preferences + system contrast feed the
    // palette/dynamic scheme a color is derived from, so
    // they belong in the key like in the lists/Mini/Home:
    // without them a validated color from the old cover
    // source (or old contrast) blocked the new scheme color
    // for the rest of this Queue entry.
    val ignoreMediaStore by sharedPreferences.observeKeyAsState(
        IGNORE_MEDIA_STORE, true
    )
    val useFolderArt by sharedPreferences.observeKeyAsState(
        USE_FOLDER_ART, false
    )
    val contrastBucket = (context.systemContrast * 10).roundToInt()
    val highlightCacheKey = listOf<Any>(
        currentSong.id, preferredFamily, indicatorBackground,
        currentSong.rawDateModified, nightMode, materialYouTheme,
        ignoreMediaStore, useFolderArt, contrastBucket
    )
    val latestHighlightCacheKey by rememberUpdatedState(highlightCacheKey)
    val resolvedHighlightColor = if (indicatorActive) {
        resolveQueueHighlightColor(
            colorScheme, currentSong.id, preferredMode, indicatorBackground
        )
    } else {
        null
    }
    // Single insert path: enforce the 128 cap by evicting the
    // oldest entries, never the current song's color and
    // never the entry being inserted (clear-all wiped every
    // precomputed neighbour color and brought the pending
    // default back).
    fun putHighlightColor(
        key: List<Any>,
        color: Int,
        coverHash: Long? = null
    ): Boolean {
        highlightColorCache.remove(key)
        while (highlightColorCache.size >= 128) {
            // Strict cap: prefer evicting a non-current entry,
            // but if every entry belongs to the current song
            // the oldest variant still goes instead of letting
            // the cache grow past the cap.
            val evictKey = highlightColorCache.keys.firstOrNull {
                it.firstOrNull() != latestCurrentSongId && it != key
            } ?: highlightColorCache.keys.firstOrNull { it != key }
                ?: break
            highlightColorCache.remove(evictKey)
            // Eviction drops the hash/validated mark too:
            // a hash without its color (or a validated
            // mark without either) must not linger.
            coverHashes.remove(evictKey)
            validatedKeys.remove(evictKey)
            precomputeFailedKeys.remove(evictKey)
        }
        highlightColorCache[key] = color
        if (coverHash != null) {
            coverHashes[key] = coverHash
            validatedKeys += key
        } else {
            // Scheme insertion breaks any earlier hash
            // association: a later validation must not keep
            // this color just because its fresh hash matches
            // the hash stored for a previous color.
            coverHashes.remove(key)
            validatedKeys.remove(key)
        }
        return true
    }
    LaunchedEffect(highlightCacheKey, resolvedHighlightColor) {
        if (resolvedHighlightColor != null &&
            queueColorFamily(colorScheme.mode) == preferredFamily &&
            colorScheme.songId == currentSong.id &&
            // A hash-validated color wins over a later scheme
            // color: the scheme may have been generated from
            // the cover before it changed (same
            // rawDateModified), while validation hashed the
            // actual current cover. Scheme colors carry no
            // hash, so they are stored only when the key is
            // not validated, and never marked validated.
            highlightCacheKey !in validatedKeys
        ) {
            putHighlightColor(highlightCacheKey, resolvedHighlightColor)
        }
    }
    // The highlight color paired with the song it belongs to.
    // Position (which row) and color (which song's scheme)
    // arrive from separate flows, so on a rapid skip the new
    // current row could paint the previous song's color for a
    // frame; the row only paints when the ids match, else it
    // shows the pending default. Only the current row reads
    // this state, so a precomputed color landing recomposes
    // that row alone instead of the whole screen (the old
    // cache-version bump recomposed every row). Synced during
    // composition like rememberUpdatedState so a cached color
    // paints in the same frame as the row becoming current;
    // read without observation so precompute writes do not
    // recompose this screen.
    val highlightColorState = remember {
        mutableStateOf<Pair<Long, Int?>?>(null)
    }
    val computedHighlight: Pair<Long, Int?>? = if (indicatorActive) {
        currentSong.id to if (highlightCacheKey in validatedKeys) {
            // Prefer the hash-validated cache over a possibly
            // stale scheme color (see the store guard above);
            // the scheme color must not paint over it either.
            highlightColorCache[highlightCacheKey]
                ?: resolvedHighlightColor
        } else {
            resolvedHighlightColor
                ?: highlightColorCache[highlightCacheKey]
        }
    } else {
        null
    }
    Snapshot.withoutReadObservation {
        if (highlightColorState.value != computedHighlight) {
            highlightColorState.value = computedHighlight
        }
    }
    // Atomic queue+position: collecting them separately recomposed
    // with the new queue at the old index after a reorder, moving
    // the current highlight to the wrong song for a frame.
    val queueState by playerViewModel.queueStateFlow.collectAsStateWithLifecycle()
    val position = queueState.position
    val playQueue = queueState.queue
    val repeatMode by playerViewModel.repeatModeFlow.collectAsStateWithLifecycle()
    val shuffleMode by playerViewModel.shuffleModeFlow.collectAsStateWithLifecycle()

    val queueLocked by sharedPreferences.observeKeyAsState(LOCKED_QUEUE, false)

    var shouldLocateCurrentTrackOnUpdate by remember { mutableStateOf(false) }
    var showLocateCurrentTrack by remember { mutableStateOf(false) }

    var reorderInfo by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var reorderingQueue by remember { mutableStateOf<List<QueueSong>?>(null) }

    val listBottomPadding by animateDpAsState(
        targetValue = if (showLocateCurrentTrack) 96.dp else 16.dp,
        animationSpec = tween(200)
    )

    val listState = rememberLazyListState(position.current.coerceAtLeast(0))

    // Rows show the locally dragged order while dragging, but
    // position.current still indexes the published queue, so
    // index-based highlight/EQ/alpha stayed on the old row
    // while the current song moved. Track the current song by
    // its queue key in the displayed list instead: highlight,
    // EQ, alpha and corners follow the song, and the drop
    // still publishes the move as before.
    val displayedQueue = reorderingQueue ?: playQueue
    val currentQueueKey = playQueue.getOrNull(position.current)?.key
    val currentIndexInDisplayed = if (reorderingQueue != null &&
        currentQueueKey != null
    ) {
        displayedQueue.indexOfFirst { it.key == currentQueueKey }
            .takeIf { it >= 0 } ?: position.current
    } else {
        position.current
    }
    val latestCurrentIndexInDisplayed by rememberUpdatedState(
        currentIndexInDisplayed
    )
    val latestCurrentTrackValid by rememberUpdatedState(
        playQueue.isNotEmpty() && position.current in playQueue.indices
    )

    // Precompute the real highlight color for the visible queue
    // rows (plus a few neighbours, for next/auto-advance) before
    // any of them is tapped. Without this, a first-time song
    // paints the default color while its scheme generates
    // and then jumps to the real color.
    // Separate code in this screen on purpose, same as each list
    // adapter keeps its own: the shared controller that replaced
    // the Songs logic broke the Songs indicator while Search and
    // Queue kept working.
    val latestDisplayedQueue by rememberUpdatedState(displayedQueue)
    // One precompute/validation job, Queue's own code. A
    // cached color alone does not skip it: only a key already
    // hash-validated in this Queue entry skips, unless forced
    // (the current song revalidates when it changes, even if
    // it validated as a neighbour earlier in this entry).
    // Failed covers are remembered for this entry so settled
    // scrolling does not reload them on every pass; forcing
    // (song change) retries.
    fun launchQueuePrecompute(
        song: Song,
        cacheKey: List<Any>,
        forceValidation: Boolean = false
    ) {
        if (song.id == -1L) return
        if (forceValidation) {
            precomputeFailedKeys.remove(cacheKey)
            // Replace an in-flight neighbour job: it started
            // before this song became current, so it may
            // predate the cover edit being caught. Its
            // completion is identity-checked below and cannot
            // cache/paint/mark from the stale load.
            precomputeJobs.remove(cacheKey)?.cancel()
        } else if (cacheKey in validatedKeys ||
            cacheKey in precomputeFailedKeys ||
            cacheKey in precomputeJobs
        ) {
            return
        }
        // Cap tracked work; the next settle / song change
        // schedules whatever is still missing. Forced
        // current-song validation is exempt so a full queue
        // of neighbour jobs cannot block it.
        if (!forceValidation && precomputeJobs.size >= 32) return
        val jobFamily = preferredFamily
        val jobBackground = indicatorBackground
        // LAZY + assign-then-start: the body could otherwise
        // finish before the job is registered, and its
        // identity-checked finally would leave a completed
        // job in the map blocking later validation.
        val job = coroutineScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = precomputeSemaphore.withPermit {
                    computeQueueHighlightColor(
                        context, song, jobFamily, jobBackground
                    )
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
                    if (previousHash == coverHash &&
                        cacheKey in highlightColorCache
                    ) {
                        // Same cover: keep the cached color,
                        // mark validated, no repaint churn.
                        validatedKeys += cacheKey
                    } else if (putHighlightColor(cacheKey, color, coverHash)) {
                        // First hash, or the cover changed
                        // under the same rawDateModified:
                        // the fresh color replaces the cache.
                        coverHashes[cacheKey] = coverHash
                        validatedKeys += cacheKey
                        // If this is the current song, paint
                        // now when the row still shows the
                        // pending default or a stale color;
                        // only that row reads the state, so
                        // this does not recompose the screen.
                        if (song.id == latestCurrentSongId &&
                            cacheKey == latestHighlightCacheKey
                        ) {
                            val current = Snapshot
                                .withoutReadObservation {
                                    highlightColorState.value
                                }
                            if (current?.first == song.id &&
                                current.second != color
                            ) {
                                highlightColorState.value =
                                    song.id to color
                            }
                        }
                    }
                } else {
                    // Failed cover: no error color is cached
                    // and no validated mark is kept, so the
                    // next entry / song change retries. The
                    // hash stays: a later success with the
                    // same hash keeps the then-cached color.
                    validatedKeys.remove(cacheKey)
                    if (precomputeFailedKeys.size > 256) {
                        precomputeFailedKeys.clear()
                    }
                    precomputeFailedKeys += cacheKey
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Best-effort: the pending default color
                // and the scheme color still apply.
            } finally {
                // Do not drop a newer job tracked under
                // the same key (this job is still
                // "active" while its finally runs, so
                // compare identity, not isActive).
                if (precomputeJobs[cacheKey] ===
                    coroutineContext[Job]
                ) {
                    precomputeJobs.remove(cacheKey)
                }
            }
        }
        precomputeJobs[cacheKey] = job
        job.start()
    }
    // Revalidate the current song on entry and whenever it
    // changes (highlightCacheKey carries id, family,
    // background and cover version): its cover may have
    // changed under the same rawDateModified since it last
    // validated as a neighbour. Other modes paint exact
    // blue and need no validation.
    LaunchedEffect(highlightCacheKey) {
        if (isQueueThemeFamily(preferredFamily)) {
            launchQueuePrecompute(
                currentSong, highlightCacheKey, forceValidation = true
            )
        }
    }
    // Driven from snapshotFlow, not composition: reading the
    // visible indices (or a cache version) while composing
    // recomposed the whole screen on every scroll settle and
    // every precompute landing. collectLatest debounces: a
    // new visible range cancels the pending schedule, so
    // palettes are only extracted once the list settles.
    // playQueue is a key so a queue change with unchanged
    // visible indices still schedules the new rows; position-
    // only emissions keep the same list instance and do not
    // restart the debounce.
    LaunchedEffect(
        listState, playQueue, preferredFamily,
        indicatorBackground, nightMode, materialYouTheme,
        ignoreMediaStore, useFolderArt, contrastBucket
    ) {
        // Other modes paint exact blue as their final color,
        // so there is nothing to precompute for them; cancel
        // anything still queued from a theme mode.
        if (!isQueueThemeFamily(preferredFamily)) {
            precomputeJobs.values.forEach { it.cancel() }
            precomputeJobs.clear()
            return@LaunchedEffect
        }
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.map { it.index }
        }.collectLatest { visibleQueueIndices ->
            delay(150.milliseconds)
            if (visibleQueueIndices.isEmpty()) return@collectLatest
            val queue = latestDisplayedQueue
            val from = (visibleQueueIndices.min() - 2).coerceAtLeast(0)
            val to = (visibleQueueIndices.max() + 3)
                .coerceAtMost(queue.size - 1)
            if (from > to) return@collectLatest
            val desiredKeys = mutableSetOf<List<Any>>()
            val toLaunch = mutableListOf<Pair<List<Any>, QueueSong>>()
            val seenIds = mutableSetOf<Long>()
            for (index in from..to) {
                val song = queue.getOrNull(index) ?: continue
                if (song.id == -1L || !seenIds.add(song.id)) continue
                val cacheKey = listOf<Any>(
                    song.id, preferredFamily, indicatorBackground,
                    song.rawDateModified, nightMode, materialYouTheme,
                    ignoreMediaStore, useFolderArt, contrastBucket
                )
                desiredKeys += cacheKey
                // A cached color alone does not skip: only a
                // key already hash-validated in this Queue
                // entry (or failed / in flight) skips, so a
                // cover changed under the same
                // rawDateModified is caught on entry.
                if (cacheKey in validatedKeys ||
                    cacheKey in precomputeFailedKeys ||
                    cacheKey in precomputeJobs
                ) {
                    continue
                }
                toLaunch += cacheKey to song
            }
            // Cancel stale jobs: scrolled out of range, queue
            // changed, or left over from another mode/
            // background. The current song's job for the
            // current mode/background is kept even when it is
            // scrolled out of view.
            val staleKeys = precomputeJobs.keys.filter { key ->
                key !in desiredKeys && key != latestHighlightCacheKey
            }
            staleKeys.forEach { key ->
                precomputeJobs.remove(key)?.cancel()
            }
            for ((cacheKey, song) in toLaunch) {
                launchQueuePrecompute(song, cacheKey)
            }
        }
    }
    val reorderableListState = rememberReorderableLazyListState(listState) { from, to ->
        hapticFeedback.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)

        val localQueue = reorderingQueue ?: return@rememberReorderableLazyListState
        if (from.index !in localQueue.indices ||
            to.index !in localQueue.indices
        ) {
            return@rememberReorderableLazyListState
        }
        reorderInfo = if (reorderInfo == null)
            Pair(from.index, to.index) else reorderInfo!!.first to to.index

        reorderingQueue = localQueue.toMutableList().apply {
            add(to.index, removeAt(from.index))
        }
    }

    ObserveAsEvent(playerViewModel.stopAfterPosition) { (title, canceled) ->
        if (title != null) {
            if (canceled) {
                context.showToast(context.getString(R.string.sleep_timer_stop_after_x_canceled, title))
            } else {
                context.showToast(context.getString(R.string.sleep_timer_stop_after_x, title))
            }
        }
    }

    fun toggleHapticFeedback(checked: Boolean) {
        if (checked) {
            hapticFeedback.performHapticFeedback(HapticFeedbackType.ToggleOn)
        } else {
            hapticFeedback.performHapticFeedback(HapticFeedbackType.ToggleOff)
        }
    }

    LaunchedEffect(playQueue) {
        // Only drop the locally dragged order once the published
        // queue actually matches it. Clearing on any emission after
        // a fixed delay snapped the list back to the old order when
        // an unrelated emission (or the debounce itself) landed
        // before the move was published.
        val local = reorderingQueue
        if (local != null &&
            local.map { it.key } == playQueue.map { it.key }
        ) {
            reorderingQueue = null
            reorderInfo = null
        } else if (local != null) {
            // Safety net: if the move never publishes (rejected as
            // stale), do not keep the local order forever.
            delay((QUEUE_DEBOUNCE * 4).milliseconds)
            if (reorderingQueue === local) {
                reorderingQueue = null
                reorderInfo = null
            }
        }
    }

    LaunchedEffect(position, playQueue) {
        delay(QUEUE_DEBOUNCE.milliseconds)
        val target = position.current
        if (target in playQueue.indices &&
            (shouldLocateCurrentTrackOnUpdate ||
                listState.firstVisibleItemIndex == position.previous)
        ) {
            // Far targets jump; animating across a large queue is
            // slow and janky. animateScrollToItem(-1) also crashed
            // when the queue emptied under an open queue screen.
            if (kotlin.math.abs(target - listState.firstVisibleItemIndex) > 20) {
                listState.scrollToItem(target)
            } else {
                listState.animateScrollToItem(target)
            }
            if (shouldLocateCurrentTrackOnUpdate) {
                shouldLocateCurrentTrackOnUpdate = false
            }
        }
    }

    LaunchedEffect(listState) {
        // Read the latest current index/validity through
        // updated state: capturing position here froze the
        // first composition's value, and an empty queue kept
        // showing a go-to-current-track button that did
        // nothing.
        snapshotFlow {
            Triple(
                listState.layoutInfo.visibleItemsInfo.map { it.index },
                latestCurrentIndexInDisplayed,
                latestCurrentTrackValid
            )
        }.collect { (visibleIndices, currentIndex, valid) ->
            showLocateCurrentTrack = valid &&
                visibleIndices.none { it == currentIndex }
        }
    }

    BottomSheetDialogSurface(
        title = {
            SmallHeader(
                title = currentSong.title,
                subtitle = currentSong.displayArtistName(),
                imageModel = currentSong,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(16.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                FilledTonalToggleButton(
                    checked = shuffleMode,
                    onCheckedChange = { checked ->
                        toggleHapticFeedback(checked)
                        shouldLocateCurrentTrackOnUpdate = true
                        playerViewModel.toggleShuffleMode()
                    },
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_shuffle_24dp),
                        contentDescription = stringResource(R.string.action_toggle_shuffle)
                    )
                }

                FilledTonalToggleButton(
                    checked = repeatMode != Player.REPEAT_MODE_OFF,
                    onCheckedChange = { checked ->
                        toggleHapticFeedback(checked)
                        playerViewModel.cycleRepeatMode()
                    },
                    shapes = ButtonGroupDefaults.connectedMiddleButtonShapes(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        painter = when (repeatMode) {
                            Player.REPEAT_MODE_ALL -> painterResource(R.drawable.ic_repeat_24dp)
                            Player.REPEAT_MODE_ONE -> painterResource(R.drawable.ic_repeat_one_24dp)
                            else -> painterResource(R.drawable.ic_repeat_24dp)
                        },
                        contentDescription = stringResource(R.string.action_cycle_repeat)
                    )
                }

                FilledTonalToggleButton(
                    checked = queueLocked,
                    onCheckedChange = { checked ->
                        toggleHapticFeedback(checked)
                        // TODO migrate to DataStore Preferences
                        sharedPreferences.edit {
                            putBoolean(LOCKED_QUEUE, checked)
                        }
                    },
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        painter = if (queueLocked) {
                            painterResource(R.drawable.ic_lock_24dp)
                        } else {
                            painterResource(R.drawable.ic_lock_open_24dp)
                        },
                        contentDescription = stringResource(R.string.action_toggle_queue_lock)
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(themeColors.surfaceContainerLowest.copy(alpha = .6f))
                    .padding(vertical = 12.dp)
                    .padding(start = 16.dp, end = 8.dp)
            ) {
                Icon(
                    painterResource(R.drawable.ic_queue_music_24dp),
                    tint = themeColors.secondary,
                    contentDescription = null
                )

                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.up_next),
                        style = MaterialTheme.typography.titleMedium,
                        color = themeColors.secondary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )

                    Text(
                        text = buildInfoString(
                            playQueue.songCountStr(context),
                            playQueue.songsDurationStr()
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = themeColors.onSurfaceVariant
                    )
                }

                OverflowMenu(
                    items = listOf(
                        MenuItem.Button.DropDown(
                            icon = painterResource(R.drawable.ic_playlist_add_24dp),
                            text = stringResource(R.string.action_add_to_playlist),
                            onClick = { onAddToPlaylistClick(playQueue) }
                        ),
                        MenuItem.Button.DropDown(
                            icon = painterResource(R.drawable.ic_clear_all_24dp),
                            text = stringResource(R.string.clear_queue),
                            dangerous = true,
                            onClick = { playerViewModel.clearQueue() }
                        ),
                    ),
                    colors = MenuDefaults.dropDownMenuColors(themeColors.surfaceContainerHigh)
                )
            }
        },
        headingContentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp)
    ) {
        Box {
            LazyColumnScrollbar(
                state = listState,
                settings = ScrollbarSettings(
                    hideDelayMillis = 3000,
                    thumbMaxLength = 0.1f,
                    thumbSelectedColor = themeColors.primary,
                    thumbUnselectedColor = themeColors.primary
                )
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(8.dp) + PaddingValues(bottom = listBottomPadding),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(
                        items = displayedQueue,
                        key = { _, item -> item.key }
                    ) { index, song ->
                        ReorderableItem(reorderableListState, key = song.key) {
                            val isCurrentSong =
                                index == currentIndexInDisplayed
                            val isActiveCurrentSong = isCurrentSong && indicatorActive
                            // While dragging, index is the local
                            // (displayed) index; actions must
                            // address the published queue, so
                            // map by queue key. After the drop
                            // publishes, the lists match again.
                            val publishedIndex = if (reorderingQueue != null) {
                                playQueue.indexOfFirst { it.key == song.key }
                            } else {
                                index
                            }
                            // Only the current row reads the
                            // highlight state, and only paints
                            // it when it belongs to this song
                            // (else pending default, never the
                            // previous song's color).
                            val rowHighlightColor = if (isActiveCurrentSong) {
                                highlightColorState.value
                                    ?.takeIf { it.first == song.id }
                                    ?.second
                            } else {
                                null
                            }

                            val alpha by animateFloatAsState(
                                targetValue = if (isCurrentSong || index >= currentIndexInDisplayed) 1f else .5f
                            )
                            val color by animateColorAsState(
                                targetValue = if (isActiveCurrentSong) {
                                    themeColors.primaryContainer
                                } else {
                                    themeColors.surfaceContainer
                                },
                                animationSpec = tween(400)
                            )
                            val contentColor by animateColorAsState(
                                targetValue = if (isActiveCurrentSong) {
                                    themeColors.onPrimaryContainer
                                } else {
                                    themeColors.onSurfaceVariant
                                },
                                animationSpec = tween(400)
                            )
                            val cornerRadius by animateDpAsState(
                                targetValue = if (indicatorState == PlayingIndicatorState.PLAYING && isActiveCurrentSong) 50.dp else 12.dp,
                                animationSpec = tween(400)
                            )
                            // No paused/buffering string
                            // resources exist yet (only
                            // now_playing); literals until
                            // strings are added. The EQ bars
                            // themselves are not a separate
                            // accessibility stop (see
                            // AnimatedEqBars); this row
                            // stateDescription carries the state.
                            val nowPlayingDescription = if (isActiveCurrentSong) {
                                when (indicatorState) {
                                    PlayingIndicatorState.PLAYING ->
                                        stringResource(R.string.now_playing)
                                    PlayingIndicatorState.BUFFERING -> "Buffering"
                                    else -> "Paused"
                                }
                            } else {
                                ""
                            }
                            Surface(
                                modifier = if (isActiveCurrentSong) {
                                    Modifier.semantics {
                                        stateDescription = nowPlayingDescription
                                    }
                                } else {
                                    Modifier
                                },
                                onClick = {
                                    if (isCurrentSong) {
                                        playerViewModel.togglePlayPause()
                                    } else if (publishedIndex in playQueue.indices) {
                                        playerViewModel.playSongAt(publishedIndex)
                                    }
                                },
                                shape = RoundedCornerShape(cornerRadius),
                                color = color.copy(alpha),
                                contentColor = contentColor.copy(alpha)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 8.dp)
                                ) {
                                    // Queue own code: the cover
                                    // always stays visible, playing
                                    // or not — no EQ over/replacing
                                    // it. The playing indicator is
                                    // the title color + the EQ bars
                                    // beside the drag handle below.
                                    MediaImage(
                                        model = song,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                    )

                                    Spacer(Modifier.width(16.dp))

                                    Column(
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = song.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (isActiveCurrentSong &&
                                                rowHighlightColor != null
                                            ) {
                                                Color(rowHighlightColor)
                                            } else {
                                                contentColor
                                            },
                                            overflow = TextOverflow.Ellipsis,
                                            maxLines = 1
                                        )

                                        Text(
                                            text = song.songInfo(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = contentColor.copy(alpha = 0.8f),
                                            overflow = TextOverflow.Ellipsis,
                                            maxLines = 1
                                        )
                                    }

                                    if (isActiveCurrentSong) {
                                        Spacer(Modifier.width(8.dp))
                                        AnimatedEqBars(
                                            color = rowHighlightColor?.let { Color(it) }
                                                ?: contentColor,
                                            // Queue own code: only
                                            // actually-playing
                                            // animates; paused,
                                            // buffering and the
                                            // song-change transition
                                            // settle to all-small
                                            // bars, then grow
                                            // smoothly on play.
                                            isPlaying = indicatorState ==
                                                PlayingIndicatorState.PLAYING,
                                            barCount = 4,
                                            barWidth = 3.dp,
                                            gap = 2.dp,
                                            modifier = Modifier.size(
                                                width = 18.dp, height = 16.dp
                                            )
                                        )
                                    }

                                    Spacer(Modifier.width(8.dp))

                                    if (!queueLocked) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_drag_handle_24dp),
                                            contentDescription = stringResource(R.string.reorder_action),
                                            modifier = Modifier.draggableHandle(
                                                onDragStarted = {
                                                    hapticFeedback.performHapticFeedback(
                                                        HapticFeedbackType.GestureThresholdActivate
                                                    )
                                                    reorderInfo = null
                                                    reorderingQueue = playQueue
                                                },
                                                onDragStopped = {
                                                    hapticFeedback.performHapticFeedback(
                                                        HapticFeedbackType.GestureEnd
                                                    )
                                                    reorderInfo?.let { (from, to) ->
                                                        playerViewModel.moveSong(from, to)
                                                    }
                                                }
                                            )
                                        )
                                    }

                                    Spacer(Modifier.width(8.dp))

                                    QueueItemMenu(
                                        itemIndex = publishedIndex,
                                        queueIndex = position.current,
                                        onStopAfterThisTrackClick = {
                                            if (publishedIndex in playQueue.indices) {
                                                playerViewModel.stopAt(publishedIndex)
                                            }
                                        },
                                        onPutAfterCurrentTrackClick = {
                                            if (publishedIndex in playQueue.indices) {
                                                playerViewModel.moveToNextPosition(publishedIndex)
                                            }
                                        },
                                        onRemoveFromQueueClick = {
                                            if (publishedIndex in playQueue.indices) {
                                                playerViewModel.removePosition(publishedIndex)
                                            }
                                        },
                                        onAddToPlaylistClick = {
                                            onAddToPlaylistClick(listOf(song))
                                        },
                                        onShareClick = {
                                            onShareClick(song)
                                        },
                                        onDeleteFromDeviceClick = {
                                            onDeleteSongClick(song)
                                        },
                                        onDetailsClick = {
                                            onDetailsClick(song)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = showLocateCurrentTrack && playQueue.isNotEmpty() &&
                    position.current in playQueue.indices,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .padding(bottom = 16.dp)
                    .align(Alignment.BottomCenter)
            ) {
                Button(
                    onClick = {
                        val target = position.current
                        if (target in playQueue.indices) {
                            coroutineScope.launch {
                                if (kotlin.math.abs(
                                        target - listState.firstVisibleItemIndex
                                    ) > 20
                                ) {
                                    listState.scrollToItem(target)
                                } else {
                                    listState.animateScrollToItem(target)
                                }
                            }
                        }
                    },
                    contentPadding = ButtonDefaults.MediumContentPadding
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_recenter_24dp),
                        contentDescription = null
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.go_to_current_track))
                }
            }
        }
    }
}

@Composable
private fun QueueItemMenu(
    itemIndex: Int,
    queueIndex: Int,
    onStopAfterThisTrackClick: () -> Unit,
    onPutAfterCurrentTrackClick: () -> Unit,
    onRemoveFromQueueClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onShareClick: () -> Unit,
    onDeleteFromDeviceClick: () -> Unit,
    onDetailsClick: () -> Unit
) {
    OverflowMenu(
        items = listOf(
            MenuItem.Button.DropDown(
                icon = painterResource(R.drawable.ic_stop_circle_24dp),
                text = stringResource(R.string.sleep_timer_stop_after_this_track),
                enabled = itemIndex >= queueIndex,
                onClick = onStopAfterThisTrackClick
            ),
            MenuItem.Button.DropDown(
                icon = painterResource(R.drawable.ic_queue_play_next_24dp),
                text = stringResource(R.string.put_after_current_track),
                enabled = itemIndex > (queueIndex + 1),
                onClick = onPutAfterCurrentTrackClick
            ),
            MenuItem.Button.DropDown(
                icon = painterResource(R.drawable.ic_remove_from_queue_24dp),
                text = stringResource(R.string.action_remove_from_playing_queue),
                onClick = onRemoveFromQueueClick
            ),
            MenuItem.Button.DropDown(
                icon = painterResource(R.drawable.ic_playlist_add_24dp),
                text = stringResource(R.string.action_add_to_playlist),
                onClick = onAddToPlaylistClick
            ),
            MenuItem.Button.DropDown(
                icon = painterResource(R.drawable.ic_share_24dp),
                text = stringResource(R.string.action_share),
                onClick = onShareClick
            ),
            MenuItem.Button.DropDown(
                icon = painterResource(R.drawable.ic_delete_24dp),
                text = stringResource(R.string.action_delete_from_device),
                onClick = onDeleteFromDeviceClick
            ),
            MenuItem.Button.DropDown(
                icon = painterResource(R.drawable.ic_info_24dp),
                text = stringResource(R.string.action_details),
                onClick = onDetailsClick
            )
        ),
        colors = MenuDefaults.dropDownMenuColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    )
}

/**
 * The same highlight color the generated scheme resolves to,
 * computed directly from the cover so it is ready before the
 * song is played: Vibrant uses the palette primary text color,
 * Material You uses the Monet primary seeded by the palette
 * vibrant color. Returns the color with a hash of the
 * decoded cover, so a cover changed under the same
 * rawDateModified is detected. A cover that fails to load
 * returns null (never cached). Kept separate in this file,
 * like each list adapter keeps its own.
 */
private suspend fun computeQueueHighlightColor(
    context: android.content.Context,
    song: Song,
    mode: PlayerColorScheme.Mode,
    background: Int
): Pair<Int, Long>? {
    val result = SingletonImageLoader.get(context).execute(
        ImageRequest.Builder(context)
            .data(song)
            // Bypass Coil read caches (write the fresh result
            // back): validation must hash the actual current
            // cover, not a cached copy from before it changed
            // under the same rawDateModified.
            .memoryCachePolicy(CachePolicy.WRITE_ONLY)
            .diskCachePolicy(CachePolicy.WRITE_ONLY)
            .allowHardware(false)
            // The player extracts its palette from the
            // full-size cover; PaletteProcessor downscales
            // both to 64px internally, so a larger decode
            // here keeps the resampling (and thus the color)
            // closer to the scheme color that replaces it.
            .size(512)
            .build()
    )
    // A failed cover load returns null instead of the error
    // palette color: caching that would stick after a
    // transient failure and paint the wrong color on replay.
    // The pending default shows until the scheme arrives;
    // for a song genuinely without art the scheme itself
    // uses the error palette and that resolved color is
    // what gets cached.
    if (result !is SuccessResult) return null
    val bitmap = result.image.toBitmap()
    if (bitmap.isRecycled) return null
    val coverHash = queueCoverHash(bitmap) ?: return null
    val palette = PaletteProcessor.getPaletteColor(context, bitmap)
    // Generate the exact scheme the player would generate for
    // this palette and resolve through the same path, so the
    // precomputed color is identical to the scheme color that
    // replaces it (no subtle shift on scheme arrival).
    val scheme = PlayerColorScheme.autoColorScheme(context, palette, mode)
        .copy(songId = song.id)
    val color = resolveQueueHighlightColor(
        scheme, song.id, mode, background
    ) ?: return null
    return color to coverHash
}

/**
 * Stable FNV-1a hash of the decoded cover (dimensions +
 * sampled pixels), Queue's own copy. Null for a recycled
 * or unreadable bitmap: the caller then caches nothing
 * and retries on the next entry / song change.
 */
private fun queueCoverHash(bitmap: Bitmap): Long? {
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

// Queue title/EQ color helpers. Kept separate in this file,
// like each list adapter / Mini Player / Home keeps its own:
// the shared controller that briefly replaced the Songs logic
// broke the Songs indicator while Search and Queue kept
// working. The mode is a parameter, never re-read from
// preferences here: a precompute started in a theme mode must
// not resolve (and cache) blue under its theme-mode key if
// the user switches modes while it runs.

// Blue (#55B7FE), same as the song lists: exact final color
// in other modes / unusable scheme, never the pending
// interim in Material You/Vibrant/Enhanced.
private const val QUEUE_FALLBACK_BLUE = 0xFF55B7FE.toInt()

/**
 * Enhanced variants share their base mode's colors (the
 * reveal animation is the only difference), so cache keys
 * and scheme matching use the family: toggling Enhanced
 * must not miss the cache or reject the scheme and blink
 * through the pending default.
 */
private fun queueColorFamily(
    mode: PlayerColorScheme.Mode
): PlayerColorScheme.Mode = when (mode) {
    PlayerColorScheme.Mode.MaterialYou,
    PlayerColorScheme.Mode.MaterialYouEnhanced ->
        PlayerColorScheme.Mode.MaterialYou
    PlayerColorScheme.Mode.VibrantColor,
    PlayerColorScheme.Mode.VibrantColorEnhanced ->
        PlayerColorScheme.Mode.VibrantColor
    else -> mode
}

private fun isQueueThemeFamily(family: PlayerColorScheme.Mode): Boolean =
    family == PlayerColorScheme.Mode.MaterialYou ||
        family == PlayerColorScheme.Mode.VibrantColor

/**
 * Highlight color follows the player color mode: Material
 * You (and Enhanced) uses the Material You primary color,
 * Vibrant (and Enhanced) uses the player title color, every
 * other mode uses exact blue. Null means this song's scheme
 * is not ready yet: the caller shows the cached color or
 * the default content color until it arrives, never the
 * previous song's color.
 */
private fun resolveQueueHighlightColor(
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
        else -> return QUEUE_FALLBACK_BLUE
    }
    if (queueColorFamily(scheme.mode) != queueColorFamily(preferredMode) ||
        scheme.songId != songId
    ) return null
    val usable = raw != 0 && android.graphics.Color.alpha(raw) != 0
    // Exact blue, matching the other blue paths; only real
    // scheme colors go through contrast adjustment.
    if (!usable) return QUEUE_FALLBACK_BLUE
    return adjustQueueHighlightContrast(raw, background)
}

private fun adjustQueueHighlightContrast(raw: Int, background: Int): Int {
    var adjusted = raw
    var steps = 0
    // 4.5:1 against primaryContainer: the row background
    // animates surfaceContainer -> primaryContainer and
    // past rows are alpha-dimmed, so the old 3:1 target
    // read weak on the settled highlighted row. Exact blue
    // never reaches here (returned untouched above).
    while (ColorUtils.calculateContrast(adjusted, background) < 4.5 &&
        steps < 12
    ) {
        adjusted = if (ColorUtils.calculateLuminance(background) > 0.5) {
            ColorUtils.blendARGB(adjusted, android.graphics.Color.BLACK, 0.18f)
        } else {
            ColorUtils.blendARGB(adjusted, android.graphics.Color.WHITE, 0.18f)
        }
        steps++
    }
    return adjusted
}
