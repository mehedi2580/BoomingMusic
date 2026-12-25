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

package com.mardous.booming.ui.screen.library.home

import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.mardous.booming.core.model.LibraryMargin
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.palette.PaletteProcessor
import com.mardous.booming.data.model.Album
import com.mardous.booming.data.model.ContentType
import com.mardous.booming.data.model.Song
import com.mardous.booming.data.model.Suggestion
import com.mardous.booming.extensions.isNightMode
import com.mardous.booming.extensions.observeKeyAsState
import com.mardous.booming.extensions.systemContrast
import com.mardous.booming.ui.component.compose.BoomingMusicTopAppBar
import com.mardous.booming.ui.component.compose.EmptyView
import com.mardous.booming.ui.component.compose.menu.MenuDefaults
import com.mardous.booming.ui.component.compose.menu.MenuItem
import com.mardous.booming.ui.component.compose.menu.TopAppBarMenu
import com.mardous.booming.ui.component.compose.rememberTopAppBarScrollBehavior
import com.mardous.booming.ui.component.views.TopAppBarLayout
import com.mardous.booming.ui.screen.library.LibraryViewModel
import com.mardous.booming.ui.screen.player.PlayerViewModel
import com.mardous.booming.util.APPBAR_MODE
import com.mardous.booming.util.AppBarMode
import com.mardous.booming.util.IGNORE_MEDIA_STORE
import com.mardous.booming.util.NOW_PLAYING_SCREEN
import com.mardous.booming.util.Preferences
import com.mardous.booming.util.USE_FOLDER_ART
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koin.compose.viewmodel.koinActivityViewModel
import org.koin.compose.viewmodel.koinViewModel
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

sealed class HomeUiState {
    data object Loading : HomeUiState()
    data object Empty : HomeUiState()
    data class Success(val suggestions: List<Suggestion>) : HomeUiState()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onActionClick: (ContentType) -> Unit,
    onShuffleClick: () -> Unit,
    onSongItemClick: (List<Song>, Int) -> Unit,
    onItemClick: (Any) -> Unit,
    onPlayAlbumClick: (Album) -> Unit,
    onOpenSuggestion: (Suggestion) -> Unit,
    onSearchClick: () -> Unit,
    onSettingsClick: () -> Unit,
    scrollToTopTrigger: Boolean = false,
    onScrollToTopDone: () -> Unit = {},
    homeViewModel: HomeViewModel = koinViewModel(),
    libraryViewModel: LibraryViewModel = koinActivityViewModel(),
    playerViewModel: PlayerViewModel = koinActivityViewModel()
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    val uiState by homeViewModel.uiState.collectAsStateWithLifecycle()
    val miniPlayerMargin by libraryViewModel.getMiniPlayerMargin().observeAsState(LibraryMargin(0))

    val listState = rememberLazyListState()
    val bottomContentPadding by remember {
        derivedStateOf { with(density) { miniPlayerMargin.totalMargin.toDp() } + 16.dp }
    }

    val preferences = remember { PreferenceManager.getDefaultSharedPreferences(context) }
    val headerMode by preferences.observeKeyAsState(APPBAR_MODE, TopAppBarLayout.AppBarMode.SIMPLE) {
        if (preferences.getString(it, null) == AppBarMode.COMPACT) {
            TopAppBarLayout.AppBarMode.SIMPLE
        } else TopAppBarLayout.AppBarMode.COLLAPSING
    }

    // Home title color, this screen's own code (separate from
    // the song lists / Search / Files / Queue / Mini Player on
    // purpose, so a change here cannot break their indicator
    // and vice versa). Same rule as the lists: Material You
    // (and Enhanced) uses the Material You primary color,
    // Vibrant (and Enhanced) uses the player title color,
    // every other mode uses blue. It paints the current
    // song's title in the Home song rows (Rediscover, and
    // For you in landscape) and the current album's name in
    // Listen now; paused keeps the color, like the lists.
    val currentSong by playerViewModel.currentSongFlow.collectAsStateWithLifecycle()
    val colorScheme by playerViewModel.colorSchemeFlow.collectAsStateWithLifecycle()
    // Re-read the preferred mode when the now-playing style
    // or its color mode changes in Settings, instead of
    // keeping the old mode's title color until the next song
    // change. Preferred mode comes from preferences, not the
    // published scheme: right after a mode switch the scheme
    // still carries the old mode and trusting it would flash
    // the old mode's color.
    val nowPlayingStyle = Preferences.nowPlayingScreen
    // Own listener that never reads the stored value:
    // observeKeyAsState would raw-getString these keys, which
    // Preferences deliberately guards against wrong-typed
    // values from hand-edited backups.
    var preferenceChangeVersion by remember { mutableStateOf(0) }
    DisposableEffect(preferences, nowPlayingStyle) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener {
                _, key ->
            if (key == NOW_PLAYING_SCREEN ||
                key == IGNORE_MEDIA_STORE ||
                key == USE_FOLDER_ART ||
                key == Preferences.getNowPlayingColorSchemeKey(nowPlayingStyle)
            ) {
                // Snapshot-state write: safe from whatever
                // thread committed the preference (backup
                // restore writes off the main thread); the
                // recomposition itself is scheduled on main.
                preferenceChangeVersion++
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    // Returning from Settings: re-read the mode/cover prefs
    // even if a change was somehow missed while paused, so
    // the title never keeps the old mode's color and the
    // precompute effects below re-run for the new mode.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                preferenceChangeVersion++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val preferredMode = remember(preferenceChangeVersion, nowPlayingStyle) {
        Preferences.getNowPlayingColorSchemeMode(nowPlayingStyle)
    }
    // Song-row titles sit on a surfaceContainerLow card
    // (HorizontalGridItem), so that is the background to
    // adjust against — the old surface value mismatched the
    // card actually behind the text. Album names sit on the
    // cover under a black gradient scrim: adjusting against
    // pure black left mid-tone colors unreadable on bright
    // covers, so adjust against the effective scrim color
    // over a worst-case white cover (see
    // HOME_ALBUM_SCRIM_BACKGROUND and the gradient in
    // HomeComponents, which is strengthened to match).
    val cardBackground =
        MaterialTheme.colorScheme.surfaceContainerLow.toArgb()
    val albumBackground = HOME_ALBUM_SCRIM_BACKGROUND
    // Retained across Home compositions (tab leave/return):
    // a composition-remembered cache was lost on every
    // return and all ~26-46 items precomputed again. The
    // holder is Home-file-local (Home's own code, not a
    // shared controller), bounded at
    // HOME_HIGHLIGHT_CACHE_MAX small entries keyed by
    // id/mode/background/cover version/cover prefs/contrast,
    // and holds no Context/View reference, so retaining it
    // for the process lifetime does not leak.
    val highlightColorCache = HomeHighlightCacheHolder.cache
    // Cover hash per cache key, Home's own copy, retained
    // with the cache: if the cover art changes while
    // Song.rawDateModified stays the same, the key does not
    // change either, so a cached color alone must not skip
    // validation forever. Only the current song + album
    // validate on Home entry / song change (revalidating
    // all ~26-46 items on every return is exactly what the
    // retained cache exists to avoid); other items validate
    // when they become current, or on first precompute.
    // Scheme-inserted colors have no hash and are never
    // marked validated.
    val coverHashes = HomeHighlightCacheHolder.coverHashes
    val validatedKeys = HomeHighlightCacheHolder.validatedKeys
    // Keys validated in this Home entry, and covers that
    // failed in it (no error color cached, no validated
    // mark; retry on the next entry / song change instead
    // of on every effect rerun).
    val sessionValidatedKeys = remember {
        mutableSetOf<HomeHighlightCacheKey>()
    }
    val precomputeFailedKeys = remember {
        mutableSetOf<HomeHighlightCacheKey>()
    }
    // First-track song the album key was last validated
    // against in this entry: suggestions may load after the
    // entry effects already validated the album key against
    // the playing track (fallback), and the album hash must
    // be the first track's cover.
    var lastAlbumCoverValidationSongId by remember {
        mutableStateOf(Long.MIN_VALUE)
    }
    // Bumped when a precomputed color lands in the cache above
    // (a plain map write does not recompose), so a title
    // showing the pending default color repaints with the
    // real color right away.
    var highlightCacheVersion by remember { mutableStateOf(0) }
    val precomputingHighlightKeys = remember {
        mutableSetOf<HomeHighlightCacheKey>()
    }
    // Running precompute jobs by key, so stale ones (mode /
    // background / cover-source changed, item no longer a
    // Home target) can be cancelled instead of sitting ahead
    // of the current items in the semaphore queue.
    val precomputeJobs = remember {
        mutableMapOf<HomeHighlightCacheKey, Job>()
    }
    // Palette extraction is CPU work; cap it so Home does not
    // flood Dispatchers.Default on open. Retained with the
    // cache so the cap also holds across leave/return.
    val precomputeSemaphore = HomeHighlightCacheHolder.semaphore
    val coroutineScope = rememberCoroutineScope()
    val isLandscape = LocalConfiguration.current.orientation ==
        Configuration.ORIENTATION_LANDSCAPE
    val isNightMode = context.isNightMode
    val suggestions = (uiState as? HomeUiState.Success)?.suggestions.orEmpty()
    // Cover-source preferences + system contrast feed the
    // palette/dynamic scheme a color is derived from, so
    // they are part of every cache key (preferenceChangeVersion
    // re-reads them after a Settings change).
    val ignoreMediaStore = remember(preferenceChangeVersion) {
        preferences.getBoolean(IGNORE_MEDIA_STORE, true)
    }
    val useFolderArt = remember(preferenceChangeVersion) {
        preferences.getBoolean(USE_FOLDER_ART, false)
    }
    val contrastBucket = remember(preferenceChangeVersion) {
        (context.systemContrast * 10).roundToInt()
    }
    fun highlightKey(
        id: Long,
        isAlbum: Boolean,
        background: Int,
        rawDateModified: Long
    ) = HomeHighlightCacheKey(
        id = id,
        isAlbum = isAlbum,
        // Family mode: Enhanced generates the base mode's
        // colors, so one shared entry makes an Enhanced
        // toggle paint instantly instead of blinking through
        // the pending default.
        mode = homeHighlightFamily(preferredMode),
        background = background,
        rawDateModified = rawDateModified,
        isNightMode = isNightMode,
        ignoreMediaStore = ignoreMediaStore,
        useFolderArt = useFolderArt,
        contrastBucket = contrastBucket
    )
    val songCacheKey = highlightKey(
        id = currentSong.id,
        isAlbum = false,
        background = cardBackground,
        rawDateModified = currentSong.rawDateModified
    )
    // Keyed by album, not song: any track of the album keeps
    // the album name colored, and the precomputed color comes
    // from the album's first track (the one the play button
    // starts), whose cover is the album cover. The cover
    // version is that first track's rawDateModified (looked
    // up in the Listen now albums, the only place the album
    // name is colored): without it a changed cover kept the
    // stale color until eviction. Later tracks still hit the
    // entry because the key carries the first track's date,
    // not the playing track's.
    // The album key's cover is the first track's cover, so
    // validation hashes that song's cover, not whichever
    // track happens to be playing.
    val albumCoverSong = remember(
        suggestions, currentSong.albumId, currentSong.id,
        currentSong.rawDateModified
    ) {
        suggestions.asSequence()
            .flatMap { it.items.asSequence() }
            .filterIsInstance<Album>()
            .firstOrNull { it.id == currentSong.albumId }
            ?.sortedSongs?.firstOrNull()
            ?: currentSong
    }
    val albumCoverDateModified = albumCoverSong.rawDateModified
    val albumCacheKey = highlightKey(
        id = currentSong.albumId,
        isAlbum = true,
        background = albumBackground,
        rawDateModified = albumCoverDateModified
    )
    val hasCurrentSong = currentSong.id != -1L
    // Ended vs paused/buffering, same rule as Mini Player:
    // natural queue end keeps playWhenReady=true, so ended
    // is STATE_ENDED + not actually playing, latched only
    // after it persists for the same song. The delay +
    // same-song recheck is the transition guard: tapping a
    // new song out of the ended state changes the song/state
    // inside the window and cancels the latch, so the new
    // title never flickers default -> color beyond the
    // normal pending rule. Buffering and IDLE with a current
    // song keep the color, like a pause.
    val playbackState by playerViewModel.playbackStateFlow
        .collectAsStateWithLifecycle()
    val playWhenReady by playerViewModel.playWhenReadyFlow
        .collectAsStateWithLifecycle()
    val isPlaying by playerViewModel.isPlayingFlow
        .collectAsStateWithLifecycle()
    var endedSongId by remember { mutableStateOf(Long.MIN_VALUE) }
    LaunchedEffect(currentSong.id, playbackState, playWhenReady, isPlaying) {
        if (playbackState == Player.STATE_ENDED && !isPlaying &&
            currentSong.id != -1L
        ) {
            if (endedSongId != currentSong.id) {
                delay(HOME_ENDED_LATCH_DELAY_MS.milliseconds)
                if (playerViewModel.currentSong.id == currentSong.id &&
                    playerViewModel.playbackState == Player.STATE_ENDED &&
                    !playerViewModel.isPlaying
                ) {
                    endedSongId = currentSong.id
                }
            }
        } else if (endedSongId != Long.MIN_VALUE) {
            endedSongId = Long.MIN_VALUE
        }
    }
    val isEndedCurrentSong = hasCurrentSong &&
        endedSongId == currentSong.id
    // Accessibility state for the colored titles (color alone
    // must not be the only signal). Reuses
    // R.string.now_playing; no paused/buffering strings exist
    // and strings.xml is out of scope here, so those two are
    // literals, matching the Queue screen.
    val currentSongStateDescription = when {
        !hasCurrentSong || isEndedCurrentSong -> null
        isPlaying -> stringResource(R.string.now_playing)
        playbackState == Player.STATE_BUFFERING && playWhenReady ->
            "Buffering"
        else -> "Paused"
    }
    // Latest current keys, for precompute jobs that finish
    // after the song/mode has already moved on.
    val latestSongCacheKey by rememberUpdatedState(songCacheKey)
    val latestAlbumCacheKey by rememberUpdatedState(albumCacheKey)
    val resolvedSongColor = if (hasCurrentSong) {
        resolveHomeHighlightColor(
            colorScheme, currentSong.id, preferredMode, cardBackground
        )
    } else {
        null
    }
    val resolvedAlbumColor = if (hasCurrentSong) {
        resolveHomeHighlightColor(
            colorScheme, currentSong.id, preferredMode, albumBackground
        )
    } else {
        null
    }
    // Latest resolved colors, for validation jobs deciding
    // whether landing needs a recompose (see below).
    val latestResolvedSongColor by rememberUpdatedState(resolvedSongColor)
    val latestResolvedAlbumColor by
        rememberUpdatedState(resolvedAlbumColor)
    LaunchedEffect(
        songCacheKey, albumCacheKey, resolvedSongColor, resolvedAlbumColor
    ) {
        if (homeHighlightFamily(colorScheme.mode) ==
            homeHighlightFamily(preferredMode) &&
            colorScheme.songId == currentSong.id
        ) {
            val protectedKeys = setOf(songCacheKey, albumCacheKey)
            // A hash-validated color wins over a later scheme
            // color: the scheme may have been generated from
            // the cover before it changed (same
            // rawDateModified), while validation hashed the
            // actual current cover. Scheme colors carry no
            // hash, so they are stored only when the key is
            // not validated, and never marked validated.
            // (The album scheme color comes from the playing
            // track's scheme; the album key's validated color
            // comes from the first track's cover.)
            if (songCacheKey !in validatedKeys) {
                resolvedSongColor?.let {
                    storeHomeHighlightColor(
                        highlightColorCache, coverHashes, validatedKeys,
                        sessionValidatedKeys, precomputeFailedKeys,
                        songCacheKey, it, protectedKeys
                    )
                }
            }
            if (albumCacheKey !in validatedKeys) {
                resolvedAlbumColor?.let {
                    storeHomeHighlightColor(
                        highlightColorCache, coverHashes, validatedKeys,
                        sessionValidatedKeys, precomputeFailedKeys,
                        albumCacheKey, it, protectedKeys
                    )
                }
            }
        }
    }
    // Null = pending: in Material You / Vibrant (and Enhanced)
    // modes, while the new song's scheme is still being
    // generated and no cached/precomputed color is ready, the
    // title keeps its default color instead of painting blue
    // and then jumping to the real color — the blue blink.
    // Blue is only the final color in the other modes
    // (resolve returns it directly), where it needs no
    // preload and cannot blink. Never the previous song's
    // color (the overlap). The real color replaces the
    // default as soon as the scheme for this song arrives.
    // A validated cache is preferred over a possibly stale
    // scheme color, which must not paint over it either.
    val songTitleColor = if (hasCurrentSong && !isEndedCurrentSong) {
        // Read the version so precompute completion recomposes.
        highlightCacheVersion
        if (songCacheKey in validatedKeys) {
            highlightColorCache[songCacheKey] ?: resolvedSongColor
        } else {
            resolvedSongColor
                ?: highlightColorCache[songCacheKey]
        }
    } else {
        null
    }
    val albumTitleColor = if (hasCurrentSong && !isEndedCurrentSong) {
        highlightCacheVersion
        if (albumCacheKey in validatedKeys) {
            highlightColorCache[albumCacheKey] ?: resolvedAlbumColor
        } else {
            resolvedAlbumColor
                ?: highlightColorCache[albumCacheKey]
        }
    } else {
        null
    }
    // One precompute/validation job: deduped by cache key,
    // capped by the semaphore, best-effort. Completion only
    // recomposes Home when the landed color is the one
    // currently on screen and actually changes what is
    // painted; other items read the cache when they become
    // current (the song flow recomposes then), so bumping
    // for every item would recompose all of Home dozens of
    // times during the first precompute batch.
    // Plain calls (Home section items) only compute items
    // with no cached color yet: cached items are NOT
    // revalidated on every Home return. entryValidation
    // (current song/album on entry) validates a cached
    // color once per entry; forceValidation (current song
    // changed) validates even if it already validated this
    // entry, and retries a failed cover.
    fun launchHomePrecompute(
        song: Song,
        cacheKey: HomeHighlightCacheKey,
        entryValidation: Boolean = false,
        forceValidation: Boolean = false
    ) {
        if (song.id == -1L) return
        if (forceValidation) {
            precomputeFailedKeys.remove(cacheKey)
            // Replace an in-flight section-item job: it started
            // before this song/album became current, so it may
            // predate the cover edit being caught. Its
            // completion is identity-checked below and cannot
            // cache/mark/repaint from the stale load.
            precomputeJobs.remove(cacheKey)?.cancel()
            precomputingHighlightKeys.remove(cacheKey)
        } else if (cacheKey in precomputeFailedKeys) {
            return
        }
        // Cap plain section-item work (entry/forced current
        // validation exempt): a pathological suggestion set
        // must not queue unbounded jobs behind the semaphore.
        if (!entryValidation && !forceValidation &&
            precomputeJobs.size >= HOME_PRECOMPUTE_MAX_JOBS
        ) {
            return
        }
        if (!entryValidation && !forceValidation &&
            cacheKey in highlightColorCache
        ) {
            return
        }
        if (entryValidation && !forceValidation &&
            cacheKey in sessionValidatedKeys
        ) {
            return
        }
        if (!precomputingHighlightKeys.add(cacheKey)) {
            return
        }
        // LAZY + assign-then-start: the body could otherwise
        // finish before the job is registered, and its
        // identity-checked finally would leave the dedupe
        // key behind forever.
        val job = coroutineScope.launch(
            start = kotlinx.coroutines.CoroutineStart.LAZY
        ) {
            try {
                val result = precomputeSemaphore.withPermit {
                    computeHomeHighlightColor(
                        context, song, cacheKey.mode, cacheKey.background
                    )
                }
                // Replaced/cancelled job: cancellation does not
                // throw until the next suspension point, so a
                // stale load finishing here must not cache,
                // mark validated/failed, or repaint.
                if (precomputeJobs[cacheKey] !==
                    kotlinx.coroutines.currentCoroutineContext()[Job]
                ) {
                    return@launch
                }
                if (result != null) {
                    val (color, coverHash) = result
                    val previousHash = coverHashes[cacheKey]
                    val previousColor = highlightColorCache[cacheKey]
                    if (previousHash == coverHash &&
                        previousColor != null
                    ) {
                        // Same cover: keep the cached color,
                        // mark validated, no recompose churn.
                        validatedKeys += cacheKey
                        sessionValidatedKeys += cacheKey
                    } else {
                        // First hash, or the cover changed
                        // under the same rawDateModified:
                        // the fresh color replaces the cache.
                        storeHomeHighlightColor(
                            highlightColorCache, coverHashes,
                            validatedKeys, sessionValidatedKeys,
                            precomputeFailedKeys,
                            cacheKey, color,
                            protectedKeys = setOf(
                                latestSongCacheKey, latestAlbumCacheKey
                            ),
                            coverHash = coverHash
                        )
                        coverHashes[cacheKey] = coverHash
                        validatedKeys += cacheKey
                        sessionValidatedKeys += cacheKey
                        // Repaint only when this is a color on
                        // screen and landing changes what is
                        // painted: the cache changed (or was
                        // pending), or a possibly stale scheme
                        // color is showing instead of the
                        // validated one.
                        val resolvedOnScreen = when (cacheKey) {
                            latestSongCacheKey ->
                                latestResolvedSongColor
                            latestAlbumCacheKey ->
                                latestResolvedAlbumColor
                            else -> null
                        }
                        if ((cacheKey == latestSongCacheKey ||
                                cacheKey == latestAlbumCacheKey) &&
                            (previousColor != color ||
                                (resolvedOnScreen != null &&
                                    resolvedOnScreen != color))
                        ) {
                            highlightCacheVersion++
                        }
                    }
                } else {
                    // Failed cover: no error color is cached
                    // and no validated mark is kept, so the
                    // next entry / song change retries. The
                    // hash stays: a later success with the
                    // same hash keeps the then-cached color.
                    validatedKeys.remove(cacheKey)
                    sessionValidatedKeys.remove(cacheKey)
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
                // Identity-checked: a stale job cancelled by a
                // newer batch must not remove the dedupe entry
                // of a job started after it for the same key.
                if (precomputeJobs[cacheKey] ===
                    kotlinx.coroutines.currentCoroutineContext()[Job]
                ) {
                    precomputeJobs.remove(cacheKey)
                    precomputingHighlightKeys.remove(cacheKey)
                }
            }
        }
        precomputeJobs[cacheKey] = job
        job.start()
    }
    // Cancel jobs that no longer match the current
    // mode/background/cover parameters or are no longer
    // Home targets (keepKeys = current song/album + the new
    // target set). Without this, a mode switch left the old
    // mode's ~26-46 jobs ahead of the new mode's in the
    // semaphore queue, prolonging the pending default, and
    // their results landed under keys nothing reads.
    fun cancelStaleHomePrecompute(
        keepKeys: Set<HomeHighlightCacheKey>? = null
    ) {
        val family = homeHighlightFamily(preferredMode)
        val staleKeys = precomputeJobs.keys.filter { key ->
            key.mode != family ||
                (key.background != cardBackground &&
                    key.background != albumBackground) ||
                key.isNightMode != isNightMode ||
                key.ignoreMediaStore != ignoreMediaStore ||
                key.useFolderArt != useFolderArt ||
                key.contrastBucket != contrastBucket ||
                (keepKeys != null && key !in keepKeys)
        }
        for (key in staleKeys) {
            precomputeJobs.remove(key)?.cancel()
            precomputingHighlightKeys.remove(key)
        }
    }
    // Mode switch, Home entry, or return from Settings
    // (preferenceChangeVersion also bumps on resume) with a
    // song already current: validate its Home colors in
    // the current mode, like Mini Player does, instead of
    // showing the pending default until the regenerated
    // scheme arrives, and instead of trusting a cached
    // color whose cover may have changed under the same
    // rawDateModified. Only the current song + album are
    // forced here; section items below are not revalidated
    // on return.
    // One effect for entry / song change / parameter change /
    // return from Settings (preferenceChangeVersion also
    // bumps on resume): songCacheKey/albumCacheKey already
    // carry mode, backgrounds, night, cover-source and
    // contrast, so a separate parameter effect only launched
    // a second forced validation that replaced the first.
    // Revalidate even if they already validated this entry as
    // section items: their covers may have changed under the
    // same rawDateModified. The album key hashes the first
    // track's cover. Other modes paint exact blue and need
    // no validation.
    LaunchedEffect(songCacheKey, albumCacheKey, preferenceChangeVersion) {
        // Whatever the new parameters are, jobs from before
        // the change are stale and must not queue ahead.
        cancelStaleHomePrecompute()
        if (!isHomeThemeMode(preferredMode) || !hasCurrentSong) {
            return@LaunchedEffect
        }
        launchHomePrecompute(
            currentSong, songCacheKey, forceValidation = true
        )
        if (currentSong.albumId != -1L) {
            // Record which first track this force validated
            // against, so the suggestions effect below does
            // not force-replace this job on entry; it only
            // forces when suggestions later reveal a different
            // first track under the same album key.
            lastAlbumCoverValidationSongId = albumCoverSong.id
            launchHomePrecompute(
                albumCoverSong, albumCacheKey, forceValidation = true
            )
        }
    }
    // Precompute the real title color for the Home items
    // that can show one (Listen now albums, Rediscover
    // songs, For you songs in landscape) before any of them
    // is tapped. Without this, a first-time song paints
    // the default color while its scheme generates and
    // then jumps to the real color. Separate code in this
    // screen on purpose, same
    // as each list adapter keeps its own.
    LaunchedEffect(
        suggestions, preferredMode, cardBackground, albumBackground,
        isLandscape, isNightMode, ignoreMediaStore, useFolderArt,
        contrastBucket
    ) {
        // Other modes paint exact blue as their final color,
        // so there is nothing to precompute for them. Stale
        // jobs from the previous parameters/items are
        // cancelled first either way (below, once the new
        // target set is known; parameter-stale ones right
        // now so they cannot queue ahead during the settle
        // delay).
        cancelStaleHomePrecompute()
        if (!isHomeThemeMode(preferredMode)) {
            return@LaunchedEffect
        }
        if (suggestions.isEmpty()) return@LaunchedEffect
        // Current song/album first, before the settle delay:
        // they are the colors actually on screen. Entry
        // validation (once per entry, session-deduped): the
        // album key may only become known once suggestions
        // load, after the effects above already ran with the
        // fallback key.
        if (hasCurrentSong) {
            launchHomePrecompute(
                currentSong, songCacheKey, entryValidation = true
            )
            if (currentSong.albumId != -1L) {
                // Force once per first-track change (see
                // lastAlbumCoverValidationSongId); in-flight
                // dedupe makes this free when the entry
                // effects above already launched it.
                val albumForce = albumCoverSong.id !=
                    lastAlbumCoverValidationSongId
                if (albumForce) {
                    lastAlbumCoverValidationSongId = albumCoverSong.id
                }
                launchHomePrecompute(
                    albumCoverSong, albumCacheKey,
                    entryValidation = true,
                    forceValidation = albumForce
                )
            }
        }
        // Let Home settle first instead of competing with the
        // first composition / cover loads.
        delay(150.milliseconds)
        val sectionTargets =
            mutableListOf<List<Pair<Song, HomeHighlightCacheKey>>>()
        for (suggestion in suggestions) {
            val section = mutableListOf<Pair<Song, HomeHighlightCacheKey>>()
            when (suggestion.type) {
                ContentType.TopAlbums,
                ContentType.RecentAlbums -> {
                    for (album in suggestion.items.filterIsInstance<Album>()) {
                        if (album.id == -1L) continue
                        // The play button starts the first
                        // sorted track, so its color is the one
                        // needed on tap.
                        val firstSong = album.sortedSongs.firstOrNull()
                            ?: continue
                        section.add(
                            firstSong to highlightKey(
                                id = album.id,
                                isAlbum = true,
                                background = albumBackground,
                                // Cover version: a changed
                                // cover must not keep the
                                // stale cached color.
                                rawDateModified =
                                firstSong.rawDateModified
                            )
                        )
                    }
                }

                ContentType.NotRecentlyPlayed -> {
                    for (song in suggestion.items.filterIsInstance<Song>()) {
                        section.add(
                            song to highlightKey(
                                id = song.id,
                                isAlbum = false,
                                background = cardBackground,
                                rawDateModified = song.rawDateModified
                            )
                        )
                    }
                }

                ContentType.TopTracks,
                ContentType.Favorites -> {
                    // Portrait For you tiles show no title, so
                    // only the landscape grid needs colors.
                    if (isLandscape) {
                        for (song in suggestion.items.filterIsInstance<Song>()) {
                            section.add(
                                song to highlightKey(
                                    id = song.id,
                                    isAlbum = false,
                                    background = cardBackground,
                                    rawDateModified =
                                    song.rawDateModified
                                )
                            )
                        }
                    }
                }

                else -> {}
            }
            sectionTargets.add(section)
        }
        // Interleave the sections so the first (visible) items
        // of each section precompute before the off-screen
        // tail of any one section: tapping a visible Rediscover
        // song right after opening Home must not queue behind
        // every Listen now album in the semaphore.
        val targets = mutableListOf<Pair<Song, HomeHighlightCacheKey>>()
        val maxSectionSize = sectionTargets.maxOfOrNull { it.size } ?: 0
        for (index in 0 until maxSectionSize) {
            for (section in sectionTargets) {
                section.getOrNull(index)?.let { targets.add(it) }
            }
        }
        val distinctTargets = targets.distinctBy { it.second }
        // Items that left Home (suggestions changed) lose
        // their jobs; current song/album are always kept.
        cancelStaleHomePrecompute(
            keepKeys = distinctTargets.map { it.second }.toSet() +
                setOf(songCacheKey, albumCacheKey)
        )
        for ((song, cacheKey) in distinctTargets) {
            launchHomePrecompute(song, cacheKey)
        }
    }

    val scrollingBehavior = rememberTopAppBarScrollBehavior(headerMode)

    LaunchedEffect(scrollToTopTrigger) {
        if (scrollToTopTrigger) {
            listState.animateScrollToItem(0)
            onScrollToTopDone()
        }
    }

    Scaffold(
        topBar = {
            BoomingMusicTopAppBar(
                title = {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(
                                style = SpanStyle(color = MaterialTheme.colorScheme.onSurface)
                            ) { append("Booming") }
                            append(" ")
                            withStyle(
                                style = SpanStyle(
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            ) { append("Music") }
                        }
                    )
                },
                actions = {
                    TopAppBarMenu(
                        items = listOf(
                            MenuItem.Button.Action(
                                icon = painterResource(R.drawable.ic_search_24dp),
                                text = stringResource(R.string.search_label),
                                onClick = onSearchClick
                            ),
                            MenuItem.Button.Action(
                                icon = painterResource(R.drawable.ic_settings_24dp),
                                text = stringResource(R.string.settings_title),
                                onClick = onSettingsClick
                            )
                        ),
                        colors = MenuDefaults.topAppBarMenuColors(
                            actionContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    )
                },
                headerMode = headerMode,
                scrollBehavior = scrollingBehavior,
                contentPadding = PaddingValues(end = 8.dp)
            )
        },
        // workaround: legacy View-based UI insets are conflicting with Compose's
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .only(WindowInsetsSides.Vertical + WindowInsetsSides.Right),
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollingBehavior.nestedScrollConnection)
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when(val currentState = uiState) {
                is HomeUiState.Loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                is HomeUiState.Empty -> {
                    EmptyView(
                        icon = painterResource(R.drawable.ic_library_music_24dp),
                        title = stringResource(R.string.home_empty_title),
                        subtitle = stringResource(R.string.home_empty_subtitle),
                        modifier = Modifier.align(Alignment.Center)
                    )
                }

                is HomeUiState.Success -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = bottomContentPadding)
                    ) {
                        item { HomeTopActions(onActionClick = onActionClick) }
                        items(currentState.suggestions) { suggestion ->
                            SuggestionSection(
                                suggestion = suggestion,
                                currentSongId = if (hasCurrentSong) {
                                    currentSong.id
                                } else {
                                    Long.MIN_VALUE
                                },
                                // An unindexed song has albumId
                                // -1; never let it match an
                                // album row.
                                currentAlbumId = if (hasCurrentSong &&
                                    currentSong.albumId != -1L
                                ) {
                                    currentSong.albumId
                                } else {
                                    Long.MIN_VALUE
                                },
                                songTitleColor = songTitleColor,
                                albumTitleColor = albumTitleColor,
                                currentSongStateDescription =
                                currentSongStateDescription,
                                onSongItemClick = onSongItemClick,
                                onItemClick = onItemClick,
                                onPlayAlbumClick = onPlayAlbumClick,
                                onShuffleClick = onShuffleClick,
                                onOpenClick = { onOpenSuggestion(suggestion) }
                            )
                        }
                    }
                }
            }
        }
    }
}
// Home title color helpers. Kept separate in this file, like
// each list adapter / Queue / Mini Player keeps its own: the
// shared controller that briefly replaced the Songs logic
// broke the Songs indicator while Search and Queue kept
// working.

// Blue (#55B7FE), same as the song lists: final in other
// modes / unusable scheme, never the pending interim.
private const val HOME_FALLBACK_BLUE = 0xFF55B7FE.toInt()
private const val HOME_HIGHLIGHT_CACHE_MAX = 128
private const val HOME_PRECOMPUTE_MAX_JOBS = 64
// 512 (was 256): the player's palette comes from the
// full-size cover bitmap scaled to 64 inside
// PaletteProcessor; a larger precompute source lands closer
// to that palette, so the precomputed color shifts less
// when the scheme color replaces it.
private const val HOME_PRECOMPUTE_COVER_SIZE = 512
private const val HOME_ENDED_LATCH_DELAY_MS = 350L

// Effective background behind the Listen now album name:
// the black gradient scrim in HomeComponents reaches
// ~0.9 alpha at the bottom and ~0.68 where the name sits,
// so over a worst-case white cover the name's background
// is about this gray. Adjusting against pure black (the
// old value) left mid-tone colors unreadable on bright
// covers.
private val HOME_ALBUM_SCRIM_BACKGROUND: Int =
    ColorUtils.blendARGB(Color.WHITE, Color.BLACK, 0.68f)

// mode is the color FAMILY (MaterialYou / VibrantColor):
// Enhanced generates identical colors, so keying by the
// exact mode made toggling Enhanced miss every cached /
// precomputed color and blink through the pending default.
// Cover-source preferences and system contrast are part of
// the key for the same stale-entry reason.
private data class HomeHighlightCacheKey(
    val id: Long,
    val isAlbum: Boolean,
    val mode: PlayerColorScheme.Mode,
    val background: Int,
    val rawDateModified: Long,
    val isNightMode: Boolean,
    val ignoreMediaStore: Boolean,
    val useFolderArt: Boolean,
    val contrastBucket: Int
)

private fun homeHighlightFamily(
    mode: PlayerColorScheme.Mode
): PlayerColorScheme.Mode = when (mode) {
    PlayerColorScheme.Mode.MaterialYouEnhanced ->
        PlayerColorScheme.Mode.MaterialYou
    PlayerColorScheme.Mode.VibrantColorEnhanced ->
        PlayerColorScheme.Mode.VibrantColor
    else -> mode
}

private fun isHomeThemeMode(mode: PlayerColorScheme.Mode): Boolean =
    mode == PlayerColorScheme.Mode.MaterialYou ||
        mode == PlayerColorScheme.Mode.MaterialYouEnhanced ||
        mode == PlayerColorScheme.Mode.VibrantColor ||
        mode == PlayerColorScheme.Mode.VibrantColorEnhanced

/**
 * Home's own retained highlight cache. Bounded (see
 * storeHomeHighlightColor), keyed as above, no Context/View
 * references: retaining it across Home leave/return avoids
 * recomputing every Home item on each return without
 * leaking. Not shared with Mini/lists on purpose.
 */
private object HomeHighlightCacheHolder {
    val cache = mutableMapOf<HomeHighlightCacheKey, Int>()
    // Cover hashes + validated marks retained alongside the
    // cache (same bounds: eviction drops them with their
    // color), so a return to Home knows which cached colors
    // were hash-checked without revalidating every item.
    val coverHashes = mutableMapOf<HomeHighlightCacheKey, Long>()
    val validatedKeys = mutableSetOf<HomeHighlightCacheKey>()
    val semaphore = Semaphore(3)
}

private fun storeHomeHighlightColor(
    cache: MutableMap<HomeHighlightCacheKey, Int>,
    coverHashes: MutableMap<HomeHighlightCacheKey, Long>,
    validatedKeys: MutableSet<HomeHighlightCacheKey>,
    sessionValidatedKeys: MutableSet<HomeHighlightCacheKey>,
    precomputeFailedKeys: MutableSet<HomeHighlightCacheKey>,
    cacheKey: HomeHighlightCacheKey,
    color: Int,
    protectedKeys: Set<HomeHighlightCacheKey> = emptySet(),
    coverHash: Long? = null
) {
    if (cache.size >= HOME_HIGHLIGHT_CACHE_MAX && cacheKey !in cache) {
        // Evict the oldest entries instead of clearing all:
        // clear-all dropped precomputed Home colors and made
        // them recompute on the next effect run. The current
        // song/album entries are protected: evicting one
        // while its scheme is pending would flip its title
        // from the real color back to the pending default.
        var evicted = 0
        val iterator = cache.keys.iterator()
        while (iterator.hasNext() &&
            evicted < HOME_HIGHLIGHT_CACHE_MAX / 4
        ) {
            val oldest = iterator.next()
            if (oldest !in protectedKeys) {
                iterator.remove()
                // Eviction drops the hash/validated marks
                // too: a hash without its color (or a
                // validated mark without either) must not
                // linger in the retained holder.
                coverHashes.remove(oldest)
                validatedKeys.remove(oldest)
                sessionValidatedKeys.remove(oldest)
                precomputeFailedKeys.remove(oldest)
                evicted++
            }
        }
    }
    cache[cacheKey] = color
    if (coverHash != null) {
        coverHashes[cacheKey] = coverHash
        validatedKeys += cacheKey
        sessionValidatedKeys += cacheKey
    } else {
        // Scheme insertion breaks any earlier hash
        // association: a later validation must not keep this
        // color just because its fresh hash matches the hash
        // stored for a previous color (for the album key the
        // scheme color is the playing track's, while the
        // hash is the first track's cover).
        coverHashes.remove(cacheKey)
        validatedKeys.remove(cacheKey)
        sessionValidatedKeys.remove(cacheKey)
    }
}

/**
 * Highlight color follows the player color mode: Material
 * You (and Enhanced) uses the Material You primary color,
 * Vibrant (and Enhanced) uses the player title color, every
 * other mode uses blue. Null means this song's scheme is
 * not ready yet: the caller shows the cached color or
 * the default color until it arrives, never the previous song's
 * color.
 */
private fun resolveHomeHighlightColor(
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
        else -> return HOME_FALLBACK_BLUE
    }
    // Family match, not exact mode: a scheme published just
    // before an Enhanced toggle carries the same colors and
    // must not drop the title to the pending default.
    if (homeHighlightFamily(scheme.mode) !=
        homeHighlightFamily(preferredMode) ||
        scheme.songId != songId
    ) return null
    val usable = raw != 0 && Color.alpha(raw) != 0
    // Exact fallback blue, matching the other blue paths;
    // only real scheme colors go through contrast adjustment.
    if (!usable) return HOME_FALLBACK_BLUE
    return adjustHomeHighlightContrast(raw, background)
}

private fun adjustHomeHighlightContrast(raw: Int, background: Int): Int {
    // 4.5:1 (WCAG AA for normal text); the old 3.0 target
    // left mid-tone theme colors hard to read. Exact blue
    // never passes through here.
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

/**
 * The same title color [resolveHomeHighlightColor] derives
 * from a generated scheme, computed directly from the cover
 * so it is ready before the song/album is tapped. Returns
 * the color with a hash of the decoded cover, so a cover
 * changed under the same rawDateModified is detected. A
 * cover that fails to load returns null and is NOT cached:
 * the failure may be transient (or the cover source may
 * change), and a cached error-palette color would stick
 * until eviction. The player's own scheme (error palette
 * included) still paints the real color once current.
 */
private suspend fun computeHomeHighlightColor(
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
            .size(HOME_PRECOMPUTE_COVER_SIZE)
            .build()
    )
    if (result !is SuccessResult) return null
    val bitmap = result.image.toBitmap()
    if (bitmap.isRecycled) return null
    val coverHash = homeCoverHash(bitmap) ?: return null
    val palette = PaletteProcessor.getPaletteColor(context, bitmap)
    // Generate the exact scheme the player would generate
    // for this palette and resolve through the same path, so
    // the precomputed color is identical to the scheme color
    // that replaces it (no subtle shift on scheme arrival).
    val scheme = PlayerColorScheme.autoColorScheme(context, palette, mode)
        .copy(songId = song.id)
    val color = resolveHomeHighlightColor(
        scheme, song.id, mode, background
    ) ?: return null
    return color to coverHash
}

/**
 * Stable FNV-1a hash of the decoded cover (dimensions +
 * sampled pixels), Home's own copy. Null for a recycled
 * or unreadable bitmap: the caller then caches nothing
 * and retries on the next entry / song change.
 */
private fun homeCoverHash(bitmap: Bitmap): Long? {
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
