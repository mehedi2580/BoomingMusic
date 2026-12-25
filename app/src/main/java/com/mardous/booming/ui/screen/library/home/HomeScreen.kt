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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.PreferenceManager
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.mardous.booming.R
import com.mardous.booming.core.model.LibraryMargin
import com.mardous.booming.core.model.PaletteColor
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.palette.PaletteProcessor
import com.mardous.booming.data.model.Album
import com.mardous.booming.data.model.ContentType
import com.mardous.booming.data.model.Song
import com.mardous.booming.data.model.Suggestion
import com.mardous.booming.extensions.isNightMode
import com.mardous.booming.extensions.observeKeyAsState
import com.mardous.booming.extensions.resources.surfaceColor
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
import com.mardous.booming.util.NOW_PLAYING_SCREEN
import com.mardous.booming.util.Preferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koin.compose.viewmodel.koinActivityViewModel
import org.koin.compose.viewmodel.koinViewModel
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
                key == Preferences.getNowPlayingColorSchemeKey(nowPlayingStyle)
            ) {
                preferenceChangeVersion++
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    val preferredMode = remember(preferenceChangeVersion, nowPlayingStyle) {
        Preferences.getNowPlayingColorSchemeMode(nowPlayingStyle)
    }
    // Song-row titles sit on a card over the surface, so they
    // use the same background the lists/Mini Player adjust
    // against and get the identical color value. Album names
    // sit on the cover's black gradient, so they adjust
    // against black instead: the surface-adjusted color is
    // darkened in light mode and would be unreadable there.
    val cardBackground = context.surfaceColor()
    val albumBackground = Color.BLACK
    val highlightColorCache = remember {
        mutableMapOf<HomeHighlightCacheKey, Int>()
    }
    // Bumped when a precomputed color lands in the cache above
    // (a plain map write does not recompose), so a title
    // showing the pending default color repaints with the
    // real color right away.
    var highlightCacheVersion by remember { mutableStateOf(0) }
    val precomputingHighlightKeys = remember {
        mutableSetOf<HomeHighlightCacheKey>()
    }
    // Palette extraction is CPU work; cap it so Home does not
    // flood Dispatchers.Default on open.
    val precomputeSemaphore = remember { Semaphore(3) }
    val coroutineScope = rememberCoroutineScope()
    val isLandscape = LocalConfiguration.current.orientation ==
        Configuration.ORIENTATION_LANDSCAPE
    val isNightMode = context.isNightMode
    val songCacheKey = HomeHighlightCacheKey(
        id = currentSong.id,
        isAlbum = false,
        mode = preferredMode,
        background = cardBackground,
        rawDateModified = currentSong.rawDateModified,
        isNightMode = isNightMode
    )
    // Keyed by album, not song: any track of the album keeps
    // the album name colored, and the precomputed color comes
    // from the album's first track (the one the play button
    // starts), whose cover is the album cover. No
    // rawDateModified here, or later tracks would never hit
    // the precomputed entry.
    val albumCacheKey = HomeHighlightCacheKey(
        id = currentSong.albumId,
        isAlbum = true,
        mode = preferredMode,
        background = albumBackground,
        rawDateModified = 0L,
        isNightMode = isNightMode
    )
    val hasCurrentSong = currentSong.id != -1L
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
    LaunchedEffect(
        songCacheKey, albumCacheKey, resolvedSongColor, resolvedAlbumColor
    ) {
        if (colorScheme.mode == preferredMode &&
            colorScheme.songId == currentSong.id
        ) {
            val protectedKeys = setOf(songCacheKey, albumCacheKey)
            resolvedSongColor?.let {
                storeHomeHighlightColor(
                    highlightColorCache, songCacheKey, it, protectedKeys
                )
            }
            resolvedAlbumColor?.let {
                storeHomeHighlightColor(
                    highlightColorCache, albumCacheKey, it, protectedKeys
                )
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
    val songTitleColor = if (hasCurrentSong) {
        // Read the version so precompute completion recomposes.
        highlightCacheVersion
        resolvedSongColor
            ?: highlightColorCache[songCacheKey]
    } else {
        null
    }
    val albumTitleColor = if (hasCurrentSong) {
        highlightCacheVersion
        resolvedAlbumColor
            ?: highlightColorCache[albumCacheKey]
    } else {
        null
    }
    // One precompute job: deduped by cache key, capped by
    // the semaphore, best-effort. Completion only recomposes
    // Home when the landed color is the one currently on
    // screen; other items read the cache when they become
    // current (the song flow recomposes then), so bumping
    // for every item would recompose all of Home dozens of
    // times during the first precompute batch.
    fun launchHomePrecompute(song: Song, cacheKey: HomeHighlightCacheKey) {
        if (song.id == -1L ||
            cacheKey in highlightColorCache ||
            !precomputingHighlightKeys.add(cacheKey)
        ) {
            return
        }
        coroutineScope.launch {
            try {
                val color = precomputeSemaphore.withPermit {
                    computeHomeHighlightColor(
                        context, song, cacheKey.mode, cacheKey.background
                    )
                }
                if (color != null) {
                    storeHomeHighlightColor(
                        highlightColorCache, cacheKey, color,
                        protectedKeys = setOf(
                            latestSongCacheKey, latestAlbumCacheKey
                        )
                    )
                    if (cacheKey == latestSongCacheKey ||
                        cacheKey == latestAlbumCacheKey
                    ) {
                        highlightCacheVersion++
                    }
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
    // Mode switch (or first composition) with a song already
    // current: precompute its Home colors in the new mode,
    // like Mini Player does, instead of showing the
    // pending default until the regenerated scheme
    // arrives. Keyed by
    // mode/background only, not by song: per-song-change
    // precompute would run even while Home is not the
    // visible tab, and Home items are already precomputed
    // below.
    LaunchedEffect(preferredMode, cardBackground, isNightMode) {
        if (preferredMode != PlayerColorScheme.Mode.MaterialYou &&
            preferredMode != PlayerColorScheme.Mode.MaterialYouEnhanced &&
            preferredMode != PlayerColorScheme.Mode.VibrantColor &&
            preferredMode != PlayerColorScheme.Mode.VibrantColorEnhanced
        ) {
            return@LaunchedEffect
        }
        if (hasCurrentSong) {
            launchHomePrecompute(currentSong, songCacheKey)
            if (currentSong.albumId != -1L) {
                launchHomePrecompute(currentSong, albumCacheKey)
            }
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
    val suggestions = (uiState as? HomeUiState.Success)?.suggestions.orEmpty()
    LaunchedEffect(
        suggestions, preferredMode, cardBackground, isLandscape, isNightMode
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
        if (suggestions.isEmpty()) return@LaunchedEffect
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
                            firstSong to HomeHighlightCacheKey(
                                id = album.id,
                                isAlbum = true,
                                mode = preferredMode,
                                background = albumBackground,
                                rawDateModified = 0L,
                                isNightMode = isNightMode
                            )
                        )
                    }
                }

                ContentType.NotRecentlyPlayed -> {
                    for (song in suggestion.items.filterIsInstance<Song>()) {
                        section.add(
                            song to HomeHighlightCacheKey(
                                id = song.id,
                                isAlbum = false,
                                mode = preferredMode,
                                background = cardBackground,
                                rawDateModified = song.rawDateModified,
                                isNightMode = isNightMode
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
                                song to HomeHighlightCacheKey(
                                    id = song.id,
                                    isAlbum = false,
                                    mode = preferredMode,
                                    background = cardBackground,
                                    rawDateModified = song.rawDateModified,
                                    isNightMode = isNightMode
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
        for ((song, cacheKey) in targets.distinctBy { it.second }) {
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
private const val HOME_PRECOMPUTE_COVER_SIZE = 256

private data class HomeHighlightCacheKey(
    val id: Long,
    val isAlbum: Boolean,
    val mode: PlayerColorScheme.Mode,
    val background: Int,
    val rawDateModified: Long,
    val isNightMode: Boolean
)

private fun storeHomeHighlightColor(
    cache: MutableMap<HomeHighlightCacheKey, Int>,
    cacheKey: HomeHighlightCacheKey,
    color: Int,
    protectedKeys: Set<HomeHighlightCacheKey> = emptySet()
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
                evicted++
            }
        }
    }
    cache[cacheKey] = color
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
    if (scheme.mode != preferredMode || scheme.songId != songId) return null
    val usable = raw != 0 && Color.alpha(raw) != 0
    // Exact fallback blue, matching the other blue paths;
    // only real scheme colors go through contrast adjustment.
    if (!usable) return HOME_FALLBACK_BLUE
    return adjustHomeHighlightContrast(raw, background)
}

private fun adjustHomeHighlightContrast(raw: Int, background: Int): Int {
    var adjusted = raw
    var steps = 0
    while (ColorUtils.calculateContrast(adjusted, background) < 3.0 && steps < 6) {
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
 * so it is ready before the song/album is tapped. A cover
 * that fails to load uses the error palette, matching the
 * scheme the player generates for a song without art.
 */
private suspend fun computeHomeHighlightColor(
    context: android.content.Context,
    song: Song,
    mode: PlayerColorScheme.Mode,
    background: Int
): Int? {
    val result = SingletonImageLoader.get(context).execute(
        ImageRequest.Builder(context)
            .data(song)
            .size(HOME_PRECOMPUTE_COVER_SIZE)
            .build()
    )
    val palette = if (result is SuccessResult) {
        val bitmap = result.image.toBitmap()
        if (bitmap.isRecycled) return null
        PaletteProcessor.getPaletteColor(context, bitmap)
    } else {
        PaletteColor.errorColor(context)
    }
    // Generate the exact scheme the player would generate
    // for this palette and resolve through the same path, so
    // the precomputed color is identical to the scheme color
    // that replaces it (no subtle shift on scheme arrival).
    val scheme = PlayerColorScheme.autoColorScheme(context, palette, mode)
        .copy(songId = song.id)
    return resolveHomeHighlightColor(scheme, song.id, mode, background)
}
