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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.mardous.booming.R
import com.mardous.booming.core.model.PaletteColor
import com.mardous.booming.core.palette.PaletteProcessor
import com.mardous.booming.extensions.isNightMode
import com.mardous.booming.core.model.player.PlayerColorScheme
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
import com.mardous.booming.util.LOCKED_QUEUE
import com.mardous.booming.util.Preferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import my.nanihadesuka.compose.LazyColumnScrollbar
import my.nanihadesuka.compose.ScrollbarSettings
import org.koin.compose.viewmodel.koinActivityViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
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
    // Bumped when a precomputed color lands in the cache above
    // (a plain map write does not recompose), so a row showing
    // the pending default color repaints with the real color
    // right away.
    var highlightCacheVersion by remember { mutableStateOf(0) }
    val precomputingHighlightKeys = remember {
        mutableSetOf<List<Any>>()
    }
    // Palette extraction is CPU work; cap it so a settled queue
    // does not flood Dispatchers.Default.
    val precomputeSemaphore = remember { Semaphore(3) }
    val preferredMode = Preferences.getNowPlayingColorSchemeMode(
        Preferences.nowPlayingScreen
    )
    val highlightCacheKey = listOf<Any>(
        currentSong.id, preferredMode, indicatorBackground,
        currentSong.rawDateModified, context.isNightMode
    )
    val resolvedHighlightColor = if (indicatorActive) {
        resolveQueueHighlightColor(
            colorScheme, currentSong.id, preferredMode, indicatorBackground
        )
    } else {
        null
    }
    LaunchedEffect(highlightCacheKey, resolvedHighlightColor) {
        if (resolvedHighlightColor != null &&
            colorScheme.mode == preferredMode &&
            colorScheme.songId == currentSong.id
        ) {
            if (highlightColorCache.size >= 128 &&
                highlightCacheKey !in highlightColorCache
            ) {
                // Evict only the oldest non-current entry:
                // clear-all wiped every precomputed neighbour
                // color and brought the pending default back.
                highlightColorCache.keys.firstOrNull {
                    it.firstOrNull() != currentSong.id
                }?.let { highlightColorCache.remove(it) }
            }
            highlightColorCache[highlightCacheKey] = resolvedHighlightColor
        }
    }
    val highlightColor = resolvedHighlightColor
        ?: if (indicatorActive) {
            // Read the version so precompute completion recomposes.
            // Cache miss = pending: null paints the default
            // content color for title and EQ (see row below).
            highlightCacheVersion
            highlightColorCache[highlightCacheKey]
        } else {
            null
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

    // Queue own code: while dragging, rows show in the local
    // drag order, but position.current still points into the
    // published queue. Resolving the current row from that
    // index painted the highlight/EQ on whichever song sat at
    // the old position until drop. Resolve it by queue-entry
    // key instead (song id + timeline index, so duplicate
    // copies of the same song stay distinct), looked up in
    // the displayed order: the highlight then follows the
    // playing entry as it is dragged, or as another song is
    // dragged across it. Not dragging, displayed == published
    // and this is exactly position.current. -1 when there is
    // no current entry, or it is not in the displayed order
    // (queue replaced mid-drag): no row is highlighted rather
    // than highlighting the wrong song.
    val displayedQueue = reorderingQueue ?: playQueue
    val currentQueueKey = playQueue.getOrNull(position.current)?.key
    val displayedCurrentIndex = if (currentQueueKey == null) {
        -1
    } else {
        displayedQueue.indexOfFirst { it.key == currentQueueKey }
    }
    // Latest displayed current index for effects that must not
    // restart on every drag step (auto-locate below).
    val latestDisplayedCurrentIndex by rememberUpdatedState(displayedCurrentIndex)

    val listBottomPadding by animateDpAsState(
        targetValue = if (showLocateCurrentTrack) 96.dp else 16.dp,
        animationSpec = tween(200)
    )

    val listState = rememberLazyListState(position.current.coerceAtLeast(0))

    // Precompute the real highlight color for the visible queue
    // rows (plus a few neighbours, for next/auto-advance) before
    // any of them is tapped. Without this, a first-time song
    // paints the default color while its scheme generates
    // and then jumps to the real color.
    // Separate code in this screen on purpose, same as each list
    // adapter keeps its own: the shared controller that replaced
    // the Songs logic broke the Songs indicator while Search and
    // Queue kept working.
    val visibleQueueIndices by remember {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.map { it.index }
        }
    }
    LaunchedEffect(
        visibleQueueIndices, playQueue, preferredMode, indicatorBackground
    ) {
        // Other modes paint exact blue as their final color,
        // so there is nothing to precompute for them.
        if (preferredMode != PlayerColorScheme.Mode.MaterialYou &&
            preferredMode != PlayerColorScheme.Mode.MaterialYouEnhanced &&
            preferredMode != PlayerColorScheme.Mode.VibrantColor &&
            preferredMode != PlayerColorScheme.Mode.VibrantColorEnhanced
        ) {
            return@LaunchedEffect
        }
        // Debounced by the effect restarting on scroll: wait
        // until the list settles instead of extracting palettes
        // for every row that flies past.
        delay(150.milliseconds)
        if (visibleQueueIndices.isEmpty()) return@LaunchedEffect
        val from = (visibleQueueIndices.min() - 2).coerceAtLeast(0)
        val to = (visibleQueueIndices.max() + 3)
            .coerceAtMost(playQueue.size - 1)
        val seenIds = mutableSetOf<Long>()
        for (index in from..to) {
            val song = playQueue.getOrNull(index) ?: continue
            if (song.id == -1L || !seenIds.add(song.id)) continue
            val cacheKey = listOf<Any>(
                song.id, preferredMode, indicatorBackground,
                song.rawDateModified, context.isNightMode
            )
            if (cacheKey in highlightColorCache ||
                !precomputingHighlightKeys.add(cacheKey)
            ) {
                continue
            }
            coroutineScope.launch {
                try {
                    val color = precomputeSemaphore.withPermit {
                        computeQueueHighlightColor(
                            context, song, preferredMode, indicatorBackground
                        )
                    }
                    if (color != null) {
                        // No clear-all eviction from precompute:
                        // scrolling would thrash the cache.
                        // Evict only the oldest entry when full
                        // (never the current song's), so the
                        // current row's precomputed color is
                        // always stored and cannot flip back
                        // to the pending default color.
                        if (highlightColorCache.size >= 128 &&
                            cacheKey !in highlightColorCache
                        ) {
                            highlightColorCache.keys.firstOrNull {
                                it.firstOrNull() != latestCurrentSongId
                            }?.let { highlightColorCache.remove(it) }
                        }
                        highlightColorCache[cacheKey] = color
                        highlightCacheVersion++
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // Best-effort: the pending default color
                    // and the scheme color still apply.
                } finally {
                    precomputingHighlightKeys.remove(cacheKey)
                }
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
        // Displayed-order index: the list shows the local drag
        // order, so the published index can point at a
        // different row while a drag (or its publish) is
        // still in flight.
        val target = latestDisplayedCurrentIndex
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
        // Track the displayed current index too, so the locate
        // button follows the playing entry during a drag and
        // after a song change, not only on scroll.
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo to latestDisplayedCurrentIndex
        }.collect { (itemInfos, currentIndex) ->
            showLocateCurrentTrack = itemInfos.none { it.index == currentIndex }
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
                            // Identity, not published index: during a
                            // drag this row's displayed index moves
                            // with the entry, and displayedCurrentIndex
                            // is where the playing entry sits in that
                            // same displayed order, so highlight/EQ
                            // follow the song being dragged. Plain
                            // comparison, no remember: a remembered
                            // value keyed on position/index would not
                            // refresh when only the drag order changed.
                            val isCurrentSong = index == displayedCurrentIndex
                            val isActiveCurrentSong = isCurrentSong && indicatorActive
                            // Tap/menu actions run against the
                            // published queue, so translate this
                            // row back to its published index by
                            // entry key at click time (not during
                            // composition). -1 = entry no longer in
                            // the published queue; the action is
                            // skipped instead of hitting whichever
                            // song now sits at the displayed index.
                            val publishedIndexOfThisSong = {
                                playQueue.indexOfFirst { it.key == song.key }
                            }

                            val alpha by animateFloatAsState(
                                targetValue = if (isCurrentSong || index >= displayedCurrentIndex) 1f else .5f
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
                                targetValue = if (isPlaying && isActiveCurrentSong) 50.dp else 12.dp,
                                animationSpec = tween(400)
                            )
                            val nowPlayingDescription = when (indicatorState) {
                                PlayingIndicatorState.PLAYING ->
                                    stringResource(R.string.now_playing)
                                PlayingIndicatorState.BUFFERING -> "Buffering"
                                else -> "Paused"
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
                                    } else {
                                        val publishedIndex = publishedIndexOfThisSong()
                                        if (publishedIndex >= 0) {
                                            playerViewModel.playSongAt(publishedIndex)
                                        }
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
                                                highlightColor != null
                                            ) {
                                                Color(highlightColor)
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
                                            color = highlightColor?.let { Color(it) }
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
                                        // Enabled state in displayed
                                        // coordinates (what the user
                                        // sees); the actions below
                                        // translate back to the
                                        // published index by entry key.
                                        itemIndex = index,
                                        queueIndex = displayedCurrentIndex,
                                        onStopAfterThisTrackClick = {
                                            val publishedIndex = publishedIndexOfThisSong()
                                            if (publishedIndex >= 0) {
                                                playerViewModel.stopAt(publishedIndex)
                                            }
                                        },
                                        onPutAfterCurrentTrackClick = {
                                            val publishedIndex = publishedIndexOfThisSong()
                                            if (publishedIndex >= 0) {
                                                playerViewModel.moveToNextPosition(publishedIndex)
                                            }
                                        },
                                        onRemoveFromQueueClick = {
                                            val publishedIndex = publishedIndexOfThisSong()
                                            if (publishedIndex >= 0) {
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
                visible = showLocateCurrentTrack,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .padding(bottom = 16.dp)
                    .align(Alignment.BottomCenter)
            ) {
                Button(
                    onClick = {
                        // Displayed-order index, matching the
                        // rows actually on screen during a drag.
                        val target = displayedCurrentIndex
                        if (target in displayedQueue.indices) {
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
 * vibrant color. A cover that fails to load uses the error
 * palette, matching the scheme for a song without art. Kept
 * separate in this file, like each list adapter keeps its own.
 */
private suspend fun computeQueueHighlightColor(
    context: android.content.Context,
    song: Song,
    mode: PlayerColorScheme.Mode,
    background: Int
): Int? {
    val result = SingletonImageLoader.get(context).execute(
        ImageRequest.Builder(context)
            .data(song)
            .size(256)
            .build()
    )
    val palette = if (result is SuccessResult) {
        val bitmap = result.image.toBitmap()
        if (bitmap.isRecycled) return null
        PaletteProcessor.getPaletteColor(context, bitmap)
    } else {
        PaletteColor.errorColor(context)
    }
    // Generate the exact scheme the player would generate for
    // this palette and resolve through the same path, so the
    // precomputed color is identical to the scheme color that
    // replaces it (no subtle shift on scheme arrival).
    val scheme = PlayerColorScheme.autoColorScheme(context, palette, mode)
        .copy(songId = song.id)
    return resolveQueueHighlightColor(scheme, song.id, mode, background)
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
    if (scheme.mode != preferredMode || scheme.songId != songId) return null
    val usable = raw != 0 && android.graphics.Color.alpha(raw) != 0
    // Exact blue, matching the other blue paths; only real
    // scheme colors go through contrast adjustment.
    if (!usable) return QUEUE_FALLBACK_BLUE
    return adjustQueueHighlightContrast(raw, background)
}

private fun adjustQueueHighlightContrast(raw: Int, background: Int): Int {
    var adjusted = raw
    var steps = 0
    while (ColorUtils.calculateContrast(adjusted, background) < 3.0 && steps < 6) {
        adjusted = if (ColorUtils.calculateLuminance(background) > 0.5) {
            ColorUtils.blendARGB(adjusted, android.graphics.Color.BLACK, 0.25f)
        } else {
            ColorUtils.blendARGB(adjusted, android.graphics.Color.WHITE, 0.25f)
        }
        steps++
    }
    return adjusted
}
