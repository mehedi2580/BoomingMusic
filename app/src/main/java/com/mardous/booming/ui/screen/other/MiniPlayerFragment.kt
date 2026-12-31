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
import android.content.res.ColorStateList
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
import coil3.SingletonImageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.mardous.booming.R
import com.mardous.booming.coil.songImage
import com.mardous.booming.core.MediaEventBus
import com.mardous.booming.core.model.PaletteColor
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.model.player.ProgressBarStyle
import com.mardous.booming.core.model.player.ProgressState
import com.mardous.booming.core.model.theme.NowPlayingButtonStyle
import com.mardous.booming.core.model.theme.NowPlayingScreen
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
import com.mardous.booming.util.MINI_PLAYER_SCROLLING_TEXT
import com.mardous.booming.util.NOW_PLAYING_SCREEN
import com.mardous.booming.util.PROGRESS_BAR_STYLE
import com.mardous.booming.util.Preferences
import com.mardous.booming.util.SQUIGGLY_SEEK_BAR
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import kotlin.math.abs

class MiniPlayerFragment : Fragment(R.layout.fragment_mini_player),
    View.OnClickListener, SkipButtonTouchHandler.Callback,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val playerViewModel: PlayerViewModel by activityViewModel()
    private val mediaEventBus: MediaEventBus by inject()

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
    // the cover's dominant colour, every other mode uses blue.
    private var defaultTitleColor: Int? = null
    // Mini control colors (this fragment's own code): in
    // Material You / Vibrant Color and their Enhanced
    // variants, previous/next/play-pause icons and the
    // circular progress ring follow the title colour rule:
    // Material You primary, Vibrant cover dominant colour. Every other mode restores the layout
    // defaults captured here, so Blur / Simple Color /
    // App Theme look exactly as before.
    // Each button's own layout tint, captured and
    // restored independently: they are not guaranteed
    // to share one tint.
    private var defaultPreviousTint: ColorStateList? = null
    private var defaultNextTint: ColorStateList? = null
    private var defaultPlayPauseTint: ColorStateList? = null
    private var defaultRingColor: Int? = null
    private var defaultRingTrackColor: Int? = null
    private var controlsPending = false

    private var titlePending = false

    // Last exact theme colors actually painted, with the
    // mode/background/style axes they were painted under.
    // A clicked song whose color is not cached yet (tapped
    // before its visible-row precompute finished) keeps
    // these on screen instead of flashing the pending
    // default white, until its exact color lands. Only
    // reused under the same axes, and cleared on empty
    // queue, other modes, and cover edits, so a stale-mode
    // or old-art color never freezes in place.
    private var lastPaintedTitleKey: TitleColorCacheKey? = null

    private var lastPaintedTitleColor: Int? = null

    private var lastPaintedControlKey: ControlColorCacheKey? = null

    private var lastPaintedControlColors: MiniControlColors? = null

    // Visible list batches, one per screen (Songs/Search/
    // Files/Queue/Home), each retained separately so one
    // screen publishing cannot erase another screen's
    // batch: returning to a screen and tapping before it
    // republishes still paints the exact color at once.
    // Precomputed in this fragment's own caches; kept so
    // queue-neighbour batches and cover-edit handling do
    // not cancel/evict any screen's visible songs.
    private var visibleSongsByScreen:
        Map<MediaEventBus.VisibleSongsScreen, List<Song>> =
        emptyMap()

    // Every screen's retained batch as one deduped list:
    // the wanted set for precompute cancellation and the
    // cover-edit eviction scan.
    private val visibleListSongs: List<Song>
        get() = visibleSongsByScreen.values.flatten()
            .distinctBy {
                Triple(it.id, it.data, it.volumeName)
            }
    // Main-player control colors, keyed like the title
    // cache plus the now-playing style, because the
    // per-element mapping depends on the style. Kept
    // separate because the per-element mapping differs
    // from the title pick. Both stay exact scheme colors.
    private var lastCoverSongId: Long = Long.MIN_VALUE
    private var lastCoverDateModified: Long = Long.MIN_VALUE
    private var lastCoverAlbumId: Long = Long.MIN_VALUE
    // Last cover-edit version this fragment handled; -1 until
    // the first emission, which only seeds the baseline from
    // the newest history entry (a freshly created fragment
    // loads current art anyway). The history is state, so
    // edits saved while the tag editor activity had this
    // fragment stopped are unioned on return, not just the
    // latest one.
    private var lastSeenCoverArtVersion = -1L
    // One cache entry per song: title, control and scheme
    // colors for every mode/style variant live inside that
    // song's entry, so the 128 LRU cap retains 128 songs
    // instead of 128 scattered variant entries.
    private val miniColorCache =
        mutableMapOf<MiniSongCacheKey, MiniSongColorEntry>()

    // Mini Player own persisted last-song colors: exact
    // title/control/scheme colors for the last played or
    // paused song, restored before first paint on reopen
    // so there is no white/default flash. The record is
    // only trusted for the same file identity, cover
    // version (dateModified + album), color mode, style,
    // background, night mode and system contrast; any
    // mismatch (or a cover edit) deletes it.
    private fun miniPersistedField(value: String): String =
        android.util.Base64.encodeToString(
            value.toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP
        )

    private fun miniPersistedUnfield(value: String): String =
        String(
            android.util.Base64.decode(
                value, android.util.Base64.NO_WRAP
            ),
            Charsets.UTF_8
        )

    private fun savePersistedMiniColors(
        song: Song,
        cacheKey: TitleColorCacheKey,
        style: NowPlayingScreen,
        titleColor: Int,
        controlColors: MiniControlColors,
        schemeColors: MiniSchemeColors,
        epoch: Long = Preferences.coverColorEpoch
    ) {
        if (song.id == -1L ||
            song.id != playerViewModel.currentSong.id ||
            song.data != playerViewModel.currentSong.data ||
            song.volumeName !=
            playerViewModel.currentSong.volumeName
        ) {
            return
        }
        val record = listOf(
            "4",
            song.id.toString(),
            miniPersistedField(song.data),
            miniPersistedField(song.volumeName.orEmpty()),
            song.albumId.toString(),
            song.rawDateModified.toString(),
            cacheKey.mode.name,
            style.name,
            cacheKey.background.toString(),
            cacheKey.isNightMode.toString(),
            cacheKey.systemContrast.toString(),
            titleColor.toString(),
            controlColors.skipColor.toString(),
            controlColors.playPauseColor.toString(),
            controlColors.ringColor.toString(),
            controlColors.ringTrackColor.toString(),
            schemeColors.primaryColor.toString(),
            schemeColors.onSurfaceColor.toString(),
            schemeColors.onSurfaceVariantColor.toString(),
            schemeColors.highlightColor.toString()
        ).joinToString("|")
        Preferences.putPersistedColorRecord(
            MINI_PERSISTED_COLOR_KEY, record, epoch
        )
    }

    private fun restorePersistedMiniColors(
        song: Song,
        cacheKey: TitleColorCacheKey,
        style: NowPlayingScreen
    ) {
        if (hasMiniTitleColor(cacheKey) &&
            hasMiniControlColor(
                ControlColorCacheKey(cacheKey, style)
            )
        ) {
            return
        }
        val record = Preferences.persistedColorRecord(
            MINI_PERSISTED_COLOR_KEY
        ) ?: return
        val parts = record.split("|")
        val valid = try {
            parts.size == 20 && parts[0] == "4" &&
                parts[1].toLong() == song.id &&
                miniPersistedUnfield(parts[2]) == song.data &&
                miniPersistedUnfield(parts[3]) ==
                song.volumeName.orEmpty() &&
                parts[4].toLong() == song.albumId &&
                parts[5].toLong() == song.rawDateModified &&
                parts[6] == cacheKey.mode.name &&
                parts[7] == style.name &&
                parts[8].toInt() == cacheKey.background &&
                parts[9].toBooleanStrict() ==
                cacheKey.isNightMode &&
                parts[10].toFloat() ==
                cacheKey.systemContrast
        } catch (t: Throwable) {
            false
        }
        if (!valid) {
            Preferences.removePersistedColorRecord(
                MINI_PERSISTED_COLOR_KEY
            )
            return
        }
        try {
            val titleColor = readableMiniColor(
                parts[11].toInt(), cacheKey.background, 4.5
            )
            val controlColors = MiniControlColors(
                readableMiniColor(
                    parts[12].toInt(), cacheKey.background, 3.0
                ),
                readableMiniColor(
                    parts[13].toInt(), cacheKey.background, 3.0
                ),
                readableMiniColor(
                    parts[14].toInt(), cacheKey.background, 3.0
                ),
                parts[15].toInt()
            )
            val schemeColors = MiniSchemeColors(
                parts[16].toInt(), parts[17].toInt(),
                parts[18].toInt(), parts[19].toInt()
            )
            val colors = listOf(
                titleColor, controlColors.skipColor,
                controlColors.playPauseColor,
                controlColors.ringColor,
                controlColors.ringTrackColor,
                schemeColors.primaryColor,
                schemeColors.onSurfaceColor,
                schemeColors.onSurfaceVariantColor,
                schemeColors.highlightColor
            )
            if (colors.any {
                    it == 0 || Color.alpha(it) == 0
                }
            ) {
                Preferences.removePersistedColorRecord(
                    MINI_PERSISTED_COLOR_KEY
                )
                return
            }
            storeMiniTitleColor(cacheKey, titleColor, song.id)
            storeControlColor(
                ControlColorCacheKey(cacheKey, style),
                controlColors, song.id
            )
            storeSchemeColors(cacheKey, schemeColors, song.id)
        } catch (t: Throwable) {
            Preferences.removePersistedColorRecord(
                MINI_PERSISTED_COLOR_KEY
            )
        }
    }

    private fun clearPersistedMiniColorsForCoverEdit(
        songIds: Set<Long>,
        albumIds: Set<Long>
    ) {
        val record = Preferences.persistedColorRecord(
            MINI_PERSISTED_COLOR_KEY
        ) ?: return
        val parts = record.split("|")
        val affected = try {
            parts.size == 20 &&
                (parts[1].toLong() in songIds ||
                    parts[4].toLong() in albumIds)
        } catch (t: Throwable) {
            true
        }
        if (affected) {
            Preferences.removePersistedColorRecord(
                MINI_PERSISTED_COLOR_KEY
            )
        }
    }

    // Mini Player own LRU cache access: a color that is
    // actually used, or newly stored, becomes most-recent;
    // eviction removes least-recently-used entries only,
    // never the just-stored entry, and always enforces the
    // 128 cap.
    private fun miniSongKey(
        cacheKey: TitleColorCacheKey
    ) = MiniSongCacheKey(
        cacheKey.songId, cacheKey.dataPath,
        cacheKey.volumeName, cacheKey.rawDateModified,
        cacheKey.albumId
    )

    private fun miniVariantKey(
        cacheKey: TitleColorCacheKey
    ) = MiniColorVariantKey(
        cacheKey.mode, cacheKey.background,
        cacheKey.isNightMode, cacheKey.systemContrast
    )

    private fun touchMiniSong(
        songKey: MiniSongCacheKey
    ): MiniSongColorEntry? {
        val entry = miniColorCache.remove(songKey)
            ?: return null
        miniColorCache[songKey] = entry
        return entry
    }

    private fun miniEntryForStore(
        cacheKey: TitleColorCacheKey,
        protectedSongId: Long
    ): MiniSongColorEntry {
        val songKey = miniSongKey(cacheKey)
        val entry = touchMiniSong(songKey)
            ?: MiniSongColorEntry().also {
                miniColorCache[songKey] = it
            }
        // Retained visible batches (one per screen) can
        // together exceed the 128 cap: every retained
        // song must stay instant, so retained entries are
        // never evicted and the cache may grow past 128
        // by exactly the retained overflow. Non-retained
        // entries still age out LRU under the cap.
        val retainedIdentities = visibleListSongs.map {
            listOf(
                it.id, it.data, it.volumeName,
                it.rawDateModified, it.albumId
            )
        }.toSet()
        fun isRetained(key: MiniSongCacheKey): Boolean =
            listOf(
                key.songId, key.dataPath, key.volumeName,
                key.rawDateModified, key.albumId
            ) in retainedIdentities
        while (miniColorCache.size > TITLE_COLOR_CACHE_MAX) {
            val eldest = miniColorCache.keys.firstOrNull {
                it != songKey && it.songId != protectedSongId &&
                    !isRetained(it)
            } ?: miniColorCache.keys.firstOrNull {
                it != songKey && !isRetained(it)
            } ?: break
            miniColorCache.remove(eldest)
        }
        return entry
    }

    private fun hasMiniTitleColor(
        cacheKey: TitleColorCacheKey
    ): Boolean {
        return miniColorCache[miniSongKey(cacheKey)]
            ?.titleColors
            ?.containsKey(miniVariantKey(cacheKey)) == true
    }

    private fun hasMiniControlColor(
        cacheKey: ControlColorCacheKey
    ): Boolean {
        return miniColorCache[
            miniSongKey(cacheKey.titleKey)
        ]?.controlColors?.containsKey(
            MiniControlVariantKey(
                miniVariantKey(cacheKey.titleKey), cacheKey.style
            )
        ) == true
    }

    private fun hasMiniSchemeColors(
        cacheKey: TitleColorCacheKey
    ): Boolean {
        return miniColorCache[miniSongKey(cacheKey)]
            ?.schemeColors
            ?.containsKey(miniVariantKey(cacheKey)) == true
    }

    private fun miniTitleColorFromCache(
        cacheKey: TitleColorCacheKey
    ): Int? {
        val entry = touchMiniSong(miniSongKey(cacheKey))
            ?: return null
        return entry.titleColors[miniVariantKey(cacheKey)]
    }

    private fun storeMiniTitleColor(
        cacheKey: TitleColorCacheKey,
        color: Int,
        protectedSongId: Long
    ) {
        miniEntryForStore(cacheKey, protectedSongId)
            .titleColors[miniVariantKey(cacheKey)] = color
    }
    // Dedupe key includes the style: a style change
    // during an in-flight precompute must start its own
    // job for the new style's control mapping instead
    // of being skipped as a duplicate.
    private val precomputingKeys = mutableSetOf<ControlColorCacheKey>()
    private val precomputeJobs =
        mutableMapOf<ControlColorCacheKey, Job>()
    // Palette extraction is CPU work; run visible songs in
    // parallel with a bounded cap so the last visible row
    // is not stuck behind the whole batch, without letting
    // precompute swamp the player's own scheme generation.
    // The clicked/current song bypasses this semaphore at
    // priority, so it always stays first.
    private val precomputeSemaphore = Semaphore(6)
    // Keys whose job is the clicked/current song running
    // at priority (see precomputeTitleColor): a second
    // priority request for the same key dedupes instead
    // of restarting it.
    private val priorityPrecomputeKeys =
        mutableSetOf<ControlColorCacheKey>()

    // Identity is id + data path + volume: MediaStore ids
    // are only unique per volume, so the same id on another
    // volume/path is a different file and must never hit
    // this entry. An empty path is an exact value here,
    // never a wildcard for a different file. The control
    // cache embeds this key, so both caches share the
    // identity.
    private data class TitleColorCacheKey(
        val songId: Long,
        val dataPath: String,
        val volumeName: String?,
        val albumId: Long,
        val mode: PlayerColorScheme.Mode,
        val background: Int,
        val rawDateModified: Long,
        val isNightMode: Boolean,
        // Scheme colors are generated with the system
        // contrast setting, so cached colors from another
        // contrast value must not be reused.
        val systemContrast: Float
    )

    private data class ControlColorCacheKey(
        val titleKey: TitleColorCacheKey,
        val style: NowPlayingScreen
    )

    private data class MiniSongCacheKey(
        val songId: Long,
        val dataPath: String,
        val volumeName: String?,
        val rawDateModified: Long,
        // Album identity: a cover edit rewrites the album
        // art, so cached album mates (even ones outside
        // the queue/visible batches) must be evictable,
        // and a song that moved albums must not reuse
        // colors extracted from the old album's art.
        val albumId: Long
    )

    private data class MiniColorVariantKey(
        val mode: PlayerColorScheme.Mode,
        val background: Int,
        val isNightMode: Boolean,
        val systemContrast: Float
    )

    private data class MiniControlVariantKey(
        val variant: MiniColorVariantKey,
        val style: NowPlayingScreen
    )

    private class MiniSongColorEntry {
        val titleColors =
            mutableMapOf<MiniColorVariantKey, Int>()
        val controlColors = mutableMapOf<
            MiniControlVariantKey, MiniControlColors
            >()
        val schemeColors = mutableMapOf<
            MiniColorVariantKey, MiniSchemeColors
            >()
    }

    // Per-element Mini control colors mirroring the main
    // player: skip (previous/next) buttons, play/pause
    // button, progress ring and its track can each carry a
    // different scheme color depending on style and mode.
    // The ring track is the scheme on-surface-variant, the
    // same subtle color the main player uses behind its
    // progress.
    private data class MiniControlColors(
        val skipColor: Int,
        val playPauseColor: Int,
        val ringColor: Int,
        val ringTrackColor: Int
    )

    // The scheme colors title/control resolution reads:
    // Material You title/emphasis is primary, Vibrant
    // title/emphasis and skip/play are on-surface, and
    // the ring track is on-surface-variant. Storing just
    // these keeps derivation exact -- same inputs, same
    // exact colors, same outputs as the live scheme.
    private data class MiniSchemeColors(
        val primaryColor: Int,
        val onSurfaceColor: Int,
        val onSurfaceVariantColor: Int,
        val highlightColor: Int = primaryColor
    )

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentMiniPlayerBinding.bind(view)
        binding.progressBar.installWavyAnimatorCleanup()
        // Captured before any title color is applied, so an empty
        // queue can restore the layout's own title color.
        defaultTitleColor = binding.songTitle.currentTextColor
        defaultPreviousTint = binding.actionPrevious.iconTint
        defaultNextTint = binding.actionNext.iconTint
        defaultPlayPauseTint = binding.actionPlayPause.iconTint
        defaultRingColor = binding.progressBar.indicatorColor.firstOrNull()
        defaultRingTrackColor = binding.progressBar.trackColor
        applyMiniScrollingText()
        controlsPending = false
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
                    applyControlColors(currentSong, scheme)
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
            // Visible list songs (Songs/Search/Files/Queue/
            // Home publish their visible batch): precompute
            // this fragment's own exact title/control colors
            // for them before any is tapped, the same system
            // the lists use for their title color. Without
            // this only queue neighbours were ready, so
            // tapping a visible song outside the old queue
            // painted pending white, then the music color.
            mediaEventBus.visibleSongsForMiniPlayer.collect { batches ->
                visibleSongsByScreen = batches
                precomputeVisibleListSongs()
            }
        }
        viewLifecycleOwner.launchAndRepeatWithViewLifecycle {
            // Tag edit changed the cover in place: the queue
            // song keeps its old dateModified, so the cover
            // reload check above and the title-color cache
            // (keyed by that date) would both keep the old
            // art/color. The tag editor evicts the image
            // caches before posting; drop only the affected
            // entries from this fragment's own caches, reload
            // the cover, and recompute the title color from
            // the new art (pending default until it is ready,
            // never the old song color). This fragment's own
            // copy, like the rest of its title-color code.
            mediaEventBus.coverArtChange.collect { history ->
                if (lastSeenCoverArtVersion == -1L) {
                    lastSeenCoverArtVersion =
                        history.lastOrNull()?.version ?: 0L
                    return@collect
                }
                // Union every edit missed while stopped; the
                // bounded history keeps more than the latest.
                val missed = history.filter {
                    it.version > lastSeenCoverArtVersion
                }
                if (missed.isEmpty()) {
                    return@collect
                }
                // View gone: leave lastSeen behind so the
                // restarted collector replays this union.
                val currentBinding = _binding ?: return@collect
                lastSeenCoverArtVersion = missed.maxOf { it.version }
                val songIds = missed.flatMap { it.songIds }.toSet()
                val albumIds = missed.flatMap { it.albumIds }.toSet()
                // Editing some other song/album must not
                // blink this title, but an edited neighbour
                // still has to drop its cached color (keyed
                // by the old dateModified, so it would paint
                // the old cover's color when skipped to) and
                // preload again from the new art. Album mates
                // in the queue share the rewritten album art,
                // so they are evicted too. Eviction is narrow
                // either way: unrelated cached colors and
                // precompute jobs survive a cover edit.
                val editedIds = songIds.toMutableSet()
                for (queued in playerViewModel.queue) {
                    if (queued.albumId in albumIds) {
                        editedIds.add(queued.id)
                    }
                }
                // Visible list songs share the rewritten
                // album art too: their precomputed Mini
                // colors must not paint the old cover.
                for (visible in visibleListSongs) {
                    if (visible.albumId in albumIds) {
                        editedIds.add(visible.id)
                    }
                }
                clearPersistedMiniColorsForCoverEdit(
                    songIds, albumIds
                )
                miniColorCache.keys.removeAll {
                    it.songId in editedIds ||
                        (it.albumId != -1L &&
                            it.albumId in albumIds)
                }
                cancelStalePrecomputeJobs {
                    it.titleKey.songId in editedIds ||
                        (it.titleKey.albumId != -1L &&
                            it.titleKey.albumId in albumIds)
                }
                val editedCurrent =
                    playerViewModel.currentSong.id in songIds ||
                        (playerViewModel.currentSong.albumId != -1L &&
                            playerViewModel.currentSong.albumId in albumIds)
                if (!editedCurrent) {
                    // Paints nothing: precompute only repaints
                    // a song that has become current.
                    precomputeCurrentAndNeighbours()
                    return@collect
                }
                lastCoverSongId = Long.MIN_VALUE
                lastCoverDateModified = Long.MIN_VALUE
                lastCoverAlbumId = Long.MIN_VALUE
                val currentSong = playerViewModel.currentSong
                if (currentSong.id != -1L) {
                    lastCoverSongId = currentSong.id
                    lastCoverDateModified = currentSong.rawDateModified
                    lastCoverAlbumId = currentSong.albumId
                    disposable =
                        currentBinding.image.songImage(currentSong)
                    val mode = Preferences.getNowPlayingColorSchemeMode(
                        Preferences.nowPlayingScreen
                    )
                    if (mode == PlayerColorScheme.Mode.MaterialYou ||
                        mode == PlayerColorScheme.Mode.MaterialYouEnhanced ||
                        mode == PlayerColorScheme.Mode.VibrantColor ||
                        mode == PlayerColorScheme.Mode.VibrantColorEnhanced
                    ) {
                        // Theme color must come from the new
                        // art, not the still-published old
                        // scheme: pending default, then the
                        // recompute (or the new scheme)
                        // paints the real color.
                        // Old-art colors must not freeze as
                        // the pending fallback either.
                        lastPaintedTitleKey = null
                        lastPaintedTitleColor = null
                        lastPaintedControlKey = null
                        lastPaintedControlColors = null
                        titlePending = true
                        defaultTitleColor?.let {
                            currentBinding.songTitle.setTextColor(it)
                        }
                        restoreDefaultControlColors()
                        controlsPending = true
                        precomputeCurrentAndNeighbours()
                    } else {
                        // Blue modes: exact blue is final,
                        // cover change does not affect it.
                        applyTitleColor(
                            currentSong, playerViewModel.colorScheme
                        )
                        applyControlColors(
                            currentSong, playerViewModel.colorScheme
                        )
                    }
                }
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
            applyMiniScrollingText()
            // The color mode may have changed in Settings while
            // paused; re-apply instead of keeping the old mode's
            // title color until the next song change, and
            // preload the neighbours in the (possibly new) mode
            // too: no queue emission follows a mode switch, so
            // without this the next skip after returning from
            // Settings would paint the pending default color
            // while its scheme generates. Dedupe inside makes
            // repeat resumes cheap.
            applyTitleColor(playerViewModel.currentSong, playerViewModel.colorScheme)
            applyControlColors(playerViewModel.currentSong, playerViewModel.colorScheme)
            precomputeCurrentAndNeighbours()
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
        if (key == PROGRESS_BAR_STYLE || key == SQUIGGLY_SEEK_BAR) {
            setUpProgressStyle()
        }
        if (key == MINI_PLAYER_SCROLLING_TEXT) {
            applyMiniScrollingText()
        }
        // Color mode (per now-playing style) or the style itself
        // changed: repaint the title for the new mode right away
        // instead of waiting for the regenerated scheme, and
        // preload the current song and its neighbours in the
        // new mode. Precomputing only the current song left
        // the neighbours with no color in the new mode, so the
        // first skip after a mode switch painted the pending
        // default color while that song's scheme generated.
        if (key == NOW_PLAYING_SCREEN ||
            key == Preferences.getNowPlayingColorSchemeKey(Preferences.nowPlayingScreen)
        ) {
            if (_binding != null) {
                val currentSong = playerViewModel.currentSong
                applyTitleColor(currentSong, playerViewModel.colorScheme)
                applyControlColors(currentSong, playerViewModel.colorScheme)
                precomputeCurrentAndNeighbours()
            }
        }
    }

    private fun applyMiniScrollingText() {
        val currentBinding = _binding ?: return
        val enabled = Preferences.miniPlayerScrollingText
        // Title and artist restart together: the shorter text
        // waits at the start until the longer one finishes.
        currentBinding.songTitle.syncMarqueeWith(currentBinding.songArtist)
        currentBinding.songArtist.syncMarqueeWith(currentBinding.songTitle)
        currentBinding.songTitle.marqueeEnabled = enabled
        currentBinding.songArtist.marqueeEnabled = enabled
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
        priorityPrecomputeKeys.clear()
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
        // still exists); titleBackgroundColor() below
        // would crash without an attached context.
        if (context == null) return
        if (song.id == -1L) {
            titlePending = false
            lastPaintedTitleKey = null
            lastPaintedTitleColor = null
            defaultTitleColor?.let { currentBinding.songTitle.setTextColor(it) }
            return
        }
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
        val background = titleBackgroundColor()
        val cacheKey = TitleColorCacheKey(
            song.id, song.data, song.volumeName, song.albumId,
            preferredMode, background,
            song.rawDateModified, requireContext().isNightMode,
            requireContext().systemContrast
        )
        restorePersistedMiniColors(
            song, cacheKey, Preferences.nowPlayingScreen
        )
        val resolvedColor = resolveTitleColor(
            scheme, song, preferredMode, background
        )
        if (resolvedColor != null) {
            storeMiniTitleColor(
                cacheKey, resolvedColor, song.id
            )
            storeSchemeColors(cacheKey, scheme, song.id)
        }
        val cachedColor = resolvedColor
            ?: miniTitleColorFromCache(cacheKey)
        if (cachedColor != null) {
            titlePending = false
            // Only theme-mode colors are a valid pending
            // freeze; blue/other modes clear it.
            if (preferredMode ==
                PlayerColorScheme.Mode.MaterialYou ||
                preferredMode ==
                PlayerColorScheme.Mode.MaterialYouEnhanced ||
                preferredMode ==
                PlayerColorScheme.Mode.VibrantColor ||
                preferredMode ==
                PlayerColorScheme.Mode.VibrantColorEnhanced
            ) {
                lastPaintedTitleKey = cacheKey
                lastPaintedTitleColor = cachedColor
            } else {
                lastPaintedTitleKey = null
                lastPaintedTitleColor = null
            }
            if (currentBinding.songTitle.currentTextColor !=
                cachedColor
            ) {
                currentBinding.songTitle.setTextColor(cachedColor)
            }
        } else {
            // Pending theme color, nothing cached yet (tapped
            // before the visible-row precompute landed):
            // keep the last exact color painted under the
            // same mode/background/night/contrast instead of
            // flashing pending white; the exact color
            // replaces it as soon as it is ready. No last
            // color (first song) keeps the default.
            titlePending = true
            val frozen = lastPaintedTitleColor?.takeIf {
                val lastKey = lastPaintedTitleKey
                lastKey != null &&
                    lastKey.mode == cacheKey.mode &&
                    lastKey.background == cacheKey.background &&
                    lastKey.isNightMode == cacheKey.isNightMode &&
                    lastKey.systemContrast ==
                    cacheKey.systemContrast
            }
            val color = frozen ?: defaultTitleColor
            if (color != null &&
                currentBinding.songTitle.currentTextColor != color
            ) {
                currentBinding.songTitle.setTextColor(color)
            }
        }
        if (resolvedColor == null && !hasMiniTitleColor(cacheKey)) {
            // First-time song with no cached color yet: compute
            // it now (in parallel with scheme generation) so
            // the pending default ends as soon as either is
            // ready.
            precomputeTitleColor(song, priority = true)
        }
    }

    /**
     * Paint previous/next/play-pause icons and the progress
     * ring in the colors the main player uses for
     * those elements in the current style, but only in
     * Material You / Vibrant Color and their Enhanced
     * variants. Pending (scheme not ready, nothing cached)
     * keeps the last exact colors painted under the same
     * mode/style/background instead of flashing the layout
     * defaults white; other modes always restore defaults.
     */
    private fun applyControlColors(song: Song, scheme: PlayerColorScheme) {
        val currentBinding = _binding ?: return
        if (context == null) return
        val style = Preferences.nowPlayingScreen
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            style
        )
        if (song.id == -1L ||
            (preferredMode != PlayerColorScheme.Mode.MaterialYou &&
                preferredMode != PlayerColorScheme.Mode.MaterialYouEnhanced &&
                preferredMode != PlayerColorScheme.Mode.VibrantColor &&
                preferredMode != PlayerColorScheme.Mode.VibrantColorEnhanced)
        ) {
            restoreDefaultControlColors()
            controlsPending = false
            lastPaintedControlKey = null
            lastPaintedControlColors = null
            return
        }
        val background = titleBackgroundColor()
        val cacheKey = ControlColorCacheKey(
            TitleColorCacheKey(
                song.id, song.data, song.volumeName, song.albumId,
                preferredMode, background,
                song.rawDateModified, requireContext().isNightMode,
                requireContext().systemContrast
            ),
            style
        )
        restorePersistedMiniColors(song, cacheKey.titleKey, style)
        val resolved = resolveControlColors(
            scheme, song, preferredMode, style, background
        )
        if (resolved != null) {
            storeControlColor(cacheKey, resolved, song.id)
            storeSchemeColors(cacheKey.titleKey, scheme, song.id)
        }
        val colors = resolved ?: controlColorsFromCache(cacheKey)
            ?: deriveControlColors(cacheKey, style, background)
        if (colors == null) {
            // Pending, nothing cached yet: freeze the last
            // exact control colors under the same axes
            // instead of flashing default white. No last
            // colors (first song) restores the defaults.
            val frozen = lastPaintedControlColors?.takeIf {
                val lastKey = lastPaintedControlKey
                lastKey != null &&
                    lastKey.style == cacheKey.style &&
                    lastKey.titleKey.mode ==
                    cacheKey.titleKey.mode &&
                    lastKey.titleKey.background ==
                    cacheKey.titleKey.background &&
                    lastKey.titleKey.isNightMode ==
                    cacheKey.titleKey.isNightMode &&
                    lastKey.titleKey.systemContrast ==
                    cacheKey.titleKey.systemContrast
            }
            if (frozen != null) {
                paintControlColors(frozen)
            } else {
                restoreDefaultControlColors()
            }
            controlsPending = true
            if (!hasMiniControlColor(cacheKey)) {
                precomputeTitleColor(song, priority = true)
            }
            return
        }
        controlsPending = false
        lastPaintedControlKey = cacheKey
        lastPaintedControlColors = colors
        paintControlColors(colors)
        val titleColor = miniTitleColorFromCache(cacheKey.titleKey)
        val schemeColors = schemeColorsFromCache(cacheKey.titleKey)
        if (titleColor != null && schemeColors != null) {
            savePersistedMiniColors(
                song, cacheKey.titleKey, style,
                titleColor, colors, schemeColors
            )
        }
    }

    /**
     * Exact per-element main-player colors for [style] and
     * [preferredMode], mirroring each style's
     * getTintTargets: Default/Plain/M3 skip buttons are
     * on-surface while play/pause and progress take the
     * emphasis color; Peek also keeps play/pause
     * on-surface; Expressive paints everything primary;
     * Gradient/FullCover (Vibrant only) paint everything
     * on-surface. Emphasis is Material You primary or
     * Vibrant on-surface, Enhanced following its base
     * scheme. Colors stay exact while readable.
     * Null means the scheme
     * for this song/mode is not ready yet.
     */
    private fun resolveControlColors(
        scheme: PlayerColorScheme,
        song: Song,
        preferredMode: PlayerColorScheme.Mode,
        style: NowPlayingScreen,
        background: Int
    ): MiniControlColors? {
        // File identity, not just id: the same MediaStore
        // id on another volume/path is a different file,
        // and its stale scheme must neither paint nor be
        // cached under this file's identity.
        if (scheme.mode != preferredMode ||
            scheme.songId != song.id ||
            scheme.songDataPath != song.data ||
            scheme.songVolumeName != song.volumeName
        ) {
            return null
        }
        return resolveControlColorsFromSource(
            MiniSchemeColors(
                scheme.primaryColor,
                scheme.onSurfaceColor,
                scheme.onSurfaceVariantColor,
                scheme.highlightColor
            ),
            preferredMode, style, background
        )
    }

    private fun resolveControlColorsFromSource(
        source: MiniSchemeColors,
        preferredMode: PlayerColorScheme.Mode,
        style: NowPlayingScreen,
        background: Int
    ): MiniControlColors? {
        // Vibrant: Mini controls follow the cover's vibrant
        // seed colour (scheme highlight), not the player
        // background colour or the foreground text colour
        // used on the main player surface. Other modes keep
        // their mapping.
        val emphasis = if (preferredMode.isVibrant) {
            source.highlightColor
        } else {
            source.primaryColor
        }
        val contentColor = if (preferredMode.isVibrant) {
            source.highlightColor
        } else {
            source.onSurfaceColor
        }
        val trackColor = if (preferredMode.isVibrant) {
            ColorUtils.setAlphaComponent(
                source.highlightColor, (0.6f * 255).toInt()
            )
        } else {
            source.onSurfaceVariantColor
        }
        val colors = when (style) {
            NowPlayingScreen.Default,
            NowPlayingScreen.Plain,
            NowPlayingScreen.M3 -> MiniControlColors(
                skipColor = contentColor,
                playPauseColor = emphasis,
                ringColor = emphasis,
                ringTrackColor = trackColor
            )
            NowPlayingScreen.Peek -> MiniControlColors(
                skipColor = contentColor,
                playPauseColor = contentColor,
                ringColor = emphasis,
                ringTrackColor = trackColor
            )
            NowPlayingScreen.Expressive -> MiniControlColors(
                skipColor = emphasis,
                playPauseColor = emphasis,
                ringColor = emphasis,
                ringTrackColor = trackColor
            )
            NowPlayingScreen.Gradient,
            NowPlayingScreen.FullCover -> MiniControlColors(
                skipColor = contentColor,
                playPauseColor = contentColor,
                ringColor = contentColor,
                ringTrackColor = trackColor
            )
        }
        val usable = listOf(
            colors.skipColor, colors.playPauseColor,
            colors.ringColor, colors.ringTrackColor
        ).all { color -> color != 0 && Color.alpha(color) != 0 }
        if (!usable) return null
        // Mini Player own code: exact scheme colors while
        // readable; large control icons only move lightness
        // below 3:1 (WCAG non-text), track stays faint.
        return colors.copy(
            skipColor = readableMiniColor(
                colors.skipColor, background, 3.0
            ),
            playPauseColor = readableMiniColor(
                colors.playPauseColor, background, 3.0
            ),
            ringColor = readableMiniColor(
                colors.ringColor, background, 3.0
            )
        )
    }

    private fun controlColorsFromCache(
        cacheKey: ControlColorCacheKey
    ): MiniControlColors? {
        val entry = touchMiniSong(
            miniSongKey(cacheKey.titleKey)
        ) ?: return null
        return entry.controlColors[
            MiniControlVariantKey(
                miniVariantKey(cacheKey.titleKey),
                cacheKey.style
            )
        ]
    }

    private fun storeControlColor(
        cacheKey: ControlColorCacheKey,
        colors: MiniControlColors,
        protectedSongId: Long
    ) {
        miniEntryForStore(cacheKey.titleKey, protectedSongId)
            .controlColors[
                MiniControlVariantKey(
                    miniVariantKey(cacheKey.titleKey),
                    cacheKey.style
                )
            ] = colors
    }

    private fun schemeColorsFromCache(
        cacheKey: TitleColorCacheKey
    ): MiniSchemeColors? {
        val entry = touchMiniSong(miniSongKey(cacheKey))
            ?: return null
        return entry.schemeColors[miniVariantKey(cacheKey)]
    }

    private fun storeSchemeColors(
        cacheKey: TitleColorCacheKey,
        scheme: PlayerColorScheme,
        protectedSongId: Long
    ) {
        storeSchemeColors(
            cacheKey,
            MiniSchemeColors(
                scheme.primaryColor,
                scheme.onSurfaceColor,
                scheme.onSurfaceVariantColor,
                scheme.highlightColor
            ),
            protectedSongId
        )
    }

    private fun storeSchemeColors(
        cacheKey: TitleColorCacheKey,
        colors: MiniSchemeColors,
        protectedSongId: Long
    ) {
        val usable = listOf(
            colors.primaryColor, colors.onSurfaceColor,
            colors.onSurfaceVariantColor, colors.highlightColor
        ).all { color -> color != 0 && Color.alpha(color) != 0 }
        if (!usable) return
        miniEntryForStore(cacheKey, protectedSongId)
            .schemeColors[miniVariantKey(cacheKey)] = colors
    }

    // Control colors from cached scheme source colors: no
    // cover load, no palette work, exact same mapping
    // as the live scheme path. Null when
    // the scheme source is not cached (evicted or never
    // computed), where palette precompute stays the
    // fallback.
    private fun deriveControlColors(
        cacheKey: ControlColorCacheKey,
        style: NowPlayingScreen,
        background: Int
    ): MiniControlColors? {
        val source = schemeColorsFromCache(cacheKey.titleKey)
            ?: return null
        val colors = resolveControlColorsFromSource(
            source, cacheKey.titleKey.mode, style, background
        ) ?: return null
        storeControlColor(
            cacheKey, colors, cacheKey.titleKey.songId
        )
        return colors
    }

    // Title color from cached scheme source colors, same
    // exact raw pick as resolveTitleColor.
    private fun deriveTitleColor(
        cacheKey: TitleColorCacheKey,
        background: Int
    ): Int? {
        val source = schemeColorsFromCache(cacheKey) ?: return null
        val raw = when (cacheKey.mode) {
            PlayerColorScheme.Mode.MaterialYou,
            PlayerColorScheme.Mode.MaterialYouEnhanced ->
                source.primaryColor
            PlayerColorScheme.Mode.VibrantColor,
            PlayerColorScheme.Mode.VibrantColorEnhanced ->
                source.highlightColor
            else -> return null
        }
        if (raw == 0 || Color.alpha(raw) == 0) return null
        return readableMiniColor(raw, background, 4.5)
    }

    private fun paintControlColors(colors: MiniControlColors) {
        val currentBinding = _binding ?: return
        val skipTint = controlTint(colors.skipColor)
        currentBinding.actionPrevious.iconTint = skipTint
        currentBinding.actionNext.iconTint = skipTint
        currentBinding.actionPlayPause.iconTint =
            controlTint(colors.playPauseColor)
        currentBinding.progressBar.setIndicatorColor(colors.ringColor)
        currentBinding.progressBar.trackColor = colors.ringTrackColor
    }

    /**
     * Enabled colour stays exact; disabled drops to the Material
     * standard 38% content alpha so a disabled Mini button no
     * longer shows its icon at full strength.
     */
    private fun controlTint(color: Int): ColorStateList {
        val disabled = ColorUtils.setAlphaComponent(
            color,
            (Color.alpha(color) * 0.38f).toInt()
        )
        return ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_enabled)
            ),
            intArrayOf(disabled, color)
        )
    }

    private fun restoreDefaultControlColors() {
        val currentBinding = _binding ?: return
        defaultPreviousTint?.let {
            currentBinding.actionPrevious.iconTint = it
        }
        defaultNextTint?.let {
            currentBinding.actionNext.iconTint = it
        }
        defaultPlayPauseTint?.let {
            currentBinding.actionPlayPause.iconTint = it
        }
        defaultRingColor?.let {
            currentBinding.progressBar.setIndicatorColor(it)
        }
        defaultRingTrackColor?.let {
            currentBinding.progressBar.trackColor = it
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
        song: Song,
        preferredMode: PlayerColorScheme.Mode,
        background: Int
    ): Int? {
        val raw = when (preferredMode) {
            PlayerColorScheme.Mode.MaterialYou,
            PlayerColorScheme.Mode.MaterialYouEnhanced -> scheme.primaryColor
            PlayerColorScheme.Mode.VibrantColor,
            PlayerColorScheme.Mode.VibrantColorEnhanced -> scheme.highlightColor
            else -> return FALLBACK_BLUE
        }
        if (scheme.mode != preferredMode ||
            scheme.songId != song.id ||
            scheme.songDataPath != song.data ||
            scheme.songVolumeName != song.volumeName
        ) return null
        val usable = raw != 0 && Color.alpha(raw) != 0
        // Exact fallback blue, matching the other blue paths;
        // real scheme colors stay exact.
        if (!usable) return FALLBACK_BLUE
        return readableMiniColor(raw, background, 4.5)
    }

    // Mini Player own code: exact scheme color while it
    // stays readable on this background. Below the given
    // contrast (4.5:1 title text, 3:1 large controls) only
    // lightness moves, hue and saturation stay, so the
    // song colour is still recognisable in
    // Dark/White/Pitch Black.
    private fun readableMiniColor(
        raw: Int,
        background: Int,
        minContrast: Double
    ): Int {
        val opaqueRaw =
            ColorUtils.setAlphaComponent(raw, 255)
        val opaqueBackground =
            ColorUtils.setAlphaComponent(background, 255)
        val lighten = ColorUtils.calculateContrast(
            Color.WHITE, opaqueBackground
        ) >= ColorUtils.calculateContrast(
            Color.BLACK, opaqueBackground
        )
        if (!lighten) {
            // White/light background: the scheme colour is
            // often far darker than readability needs, so
            // it looks muted brown/olive/grey and the cover
            // colour is hard to recognise. Boost saturation
            // and use the brightest lightness that still
            // keeps the given contrast (4.5:1 title, 3:1
            // large controls), hue stays. Near-grey colours
            // keep the exact treatment below.
            val strongHsl = FloatArray(3)
            ColorUtils.colorToHSL(opaqueRaw, strongHsl)
            if (strongHsl[1] >= 0.12f) {
                strongHsl[1] =
                    (strongHsl[1] * 1.6f + 0.15f).coerceAtMost(0.92f)
                var lightness = 0.75f
                while (lightness >= 0f) {
                    strongHsl[2] = lightness
                    val candidate = ColorUtils.HSLToColor(strongHsl)
                    if (ColorUtils.calculateContrast(
                            candidate, opaqueBackground
                        ) >= minContrast
                    ) {
                        return ColorUtils.setAlphaComponent(
                            candidate, Color.alpha(raw)
                        )
                    }
                    lightness -= 0.01f
                }
            }
        }
        if (ColorUtils.calculateContrast(
            opaqueRaw, opaqueBackground
        ) >= minContrast
        ) {
            return raw
        }
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(opaqueRaw, hsl)
        repeat(40) {
            hsl[2] = if (lighten) {
                (hsl[2] + 0.025f).coerceAtMost(0.92f)
            } else {
                (hsl[2] - 0.025f).coerceAtLeast(0f)
            }
            val candidate = ColorUtils.HSLToColor(hsl)
            if (ColorUtils.calculateContrast(
                    candidate, opaqueBackground
                ) >= minContrast
            ) {
                return ColorUtils.setAlphaComponent(
                    candidate, Color.alpha(raw)
                )
            }
        }
        return ColorUtils.setAlphaComponent(
            if (lighten) Color.WHITE else Color.BLACK,
            Color.alpha(raw)
        )
    }

    // Background kept in the cache key so colors are
    // not reused across surface/theme changes.
    private fun titleBackgroundColor(): Int = requireContext().resolveColor(
        com.google.android.material.R.attr.colorSurfaceContainerLow
    )



    // Preload the current song and its queue neighbours in
    // the current mode. Queue emissions already do this, but
    // a mode switch, a return from Settings, or a cover edit
    // produces no queue emission, so those paths call this
    // directly. With no valid queue position the current
    // song alone is still precomputed, so its title does
    // not stay at the pending default color. This
    // fragment's own copy, like the rest of its title-color
    // code.
    private fun precomputeCurrentAndNeighbours() {
        if (playerViewModel.position.current in
            playerViewModel.queue.indices
        ) {
            precomputeNeighbourTitleColors(
                playerViewModel.queue,
                playerViewModel.position.current
            )
        } else {
            precomputeTitleColor(playerViewModel.currentSong)
            precomputeVisibleListSongs()
        }
    }

    // Visible list batch in this fragment's own caches
    // (128 LRU cap in the store functions). Dedupe inside
    // precomputeTitleColor makes repeat batches cheap;
    // stale visible jobs are cancelled by the next
    // neighbour/visible batch's desired-set filter, and
    // anything already cached ages out by LRU.
    private fun precomputeVisibleListSongs() {
        // Cancel jobs superseded by this batch (scrolled
        // away) so stale palette work cannot queue ahead
        // of the songs now on screen. Current song and
        // queue neighbours stay wanted.
        val wantedIdentities = visibleListSongs.map {
            Triple(it.id, it.data, it.volumeName)
        }.toMutableSet()
        val queue = playerViewModel.queue
        val current = playerViewModel.position.current
        if (current in queue.indices) {
            val from = (current - 2).coerceAtLeast(0)
            val to = (current + 3).coerceAtMost(queue.size - 1)
            for (index in from..to) {
                val neighbour = queue[index]
                wantedIdentities.add(
                    Triple(
                        neighbour.id, neighbour.data,
                        neighbour.volumeName
                    )
                )
            }
        }
        val currentSong = playerViewModel.currentSong
        wantedIdentities.add(
            Triple(
                currentSong.id, currentSong.data,
                currentSong.volumeName
            )
        )
        cancelStalePrecomputeJobs {
            Triple(
                it.titleKey.songId, it.titleKey.dataPath,
                it.titleKey.volumeName
            ) !in wantedIdentities
        }
        val seenIdentities =
            mutableSetOf<Triple<Long, String, String?>>()
        val dedupedVisible = visibleListSongs.filter { song ->
            seenIdentities.add(
                Triple(song.id, song.data, song.volumeName)
            )
        }
        // Dispatch from both ends towards the middle
        // (first, last, second, second-last, ...): with
        // bounded parallel permits the last visible row
        // starts in the first wave instead of queueing
        // behind every row above it, so tapping it is
        // just as instant as tapping the first row.
        var start = 0
        var end = dedupedVisible.lastIndex
        while (start <= end) {
            precomputeTitleColor(dedupedVisible[start])
            if (end != start) {
                precomputeTitleColor(dedupedVisible[end])
            }
            start++
            end--
        }
    }

    private fun precomputeNeighbourTitleColors(queue: List<Song>, current: Int) {
        if (queue.isEmpty()) {
            // No neighbours left: drop queued jobs that are
            // not visible list songs instead of letting them
            // run for a cleared queue; visible songs still
            // precompute so their tap stays instant.
            val visibleIdentities = visibleListSongs.map {
                Triple(it.id, it.data, it.volumeName)
            }.toSet()
            cancelStalePrecomputeJobs {
                Triple(
                    it.titleKey.songId, it.titleKey.dataPath,
                    it.titleKey.volumeName
                ) !in visibleIdentities
            }
            precomputeVisibleListSongs()
            return
        }
        if (current !in queue.indices) return
        val from = (current - 2).coerceAtLeast(0)
        val to = (current + 3).coerceAtMost(queue.size - 1)
        // Neighbour identity includes path and volume, so
        // a same-id file on another volume is a separate
        // neighbour with its own precompute, not a dupe.
        val seenIdentities =
            mutableSetOf<Triple<Long, String, String?>>()
        for (index in from..to) {
            val neighbour = queue[index]
            seenIdentities.add(
                Triple(
                    neighbour.id, neighbour.data,
                    neighbour.volumeName
                )
            )
        }
        // Visible list songs are wanted too: a queue batch
        // must not cancel their precompute, or tapping one
        // falls back to pending again.
        for (visible in visibleListSongs) {
            seenIdentities.add(
                Triple(
                    visible.id, visible.data,
                    visible.volumeName
                )
            )
        }
        // Cancel precompute jobs for songs that are no longer
        // neighbours (rapid skipping): stale jobs queued in the
        // semaphore would delay the current song's color and
        // prolong the pending default. Removing the dedupe key
        // here lets the song recompute if it becomes a
        // neighbour again; the job's finally is identity-checked
        // so it cannot remove a newer job's entry.
        val obsoleteKeys = precomputeJobs.keys.filter {
            Triple(
                it.titleKey.songId, it.titleKey.dataPath,
                it.titleKey.volumeName
            ) !in seenIdentities
        }
        for (key in obsoleteKeys) {
            precomputeJobs.remove(key)?.cancel()
            precomputingKeys.remove(key)
        }
        // Current song first, so it wins the semaphore queue.
        precomputeTitleColor(queue[current])
        val startedIdentities = mutableSetOf(
            Triple(
                queue[current].id, queue[current].data,
                queue[current].volumeName
            )
        )
        for (index in from..to) {
            val song = queue[index]
            if (startedIdentities.add(
                    Triple(song.id, song.data, song.volumeName)
                )
            ) {
                precomputeTitleColor(song)
            }
        }
        for (song in visibleListSongs) {
            if (startedIdentities.add(
                    Triple(song.id, song.data, song.volumeName)
                )
            ) {
                precomputeTitleColor(song)
            }
        }
    }

    // Cancel precompute jobs that are no longer wanted.
    // Neighbour-set changes already cancel obsolete songs
    // above; this covers the mode/background/night axis,
    // which that filter does not: without it, old-mode
    // neighbour jobs stayed queued ahead of the new mode's
    // current-song color after a mode switch, and repeated
    // switches could stack one neighbour set per mode.
    // This fragment's own copy, like the rest of its
    // title-color code.
    private fun cancelStalePrecomputeJobs(
        isStale: (ControlColorCacheKey) -> Boolean
    ) {
        val staleKeys = precomputeJobs.keys.filter(isStale)
        for (key in staleKeys) {
            precomputeJobs.remove(key)?.cancel()
            precomputingKeys.remove(key)
            priorityPrecomputeKeys.remove(key)
        }
    }

    private fun precomputeTitleColor(song: Song, priority: Boolean = false) {
        val style = Preferences.nowPlayingScreen
        val mode = Preferences.getNowPlayingColorSchemeMode(
            style
        )
        // Stale cancellation comes before the empty-song /
        // no-view early return below: switching to a blue
        // mode (or a new theme mode/background) with an
        // empty queue still has to drop the old theme-mode
        // neighbour jobs, or they keep running for colors
        // that will never paint. Cancelling paints
        // nothing, so this is safe without a binding; the
        // background/night axis only needs a context, and
        // without one the mode axis still applies.
        // Other modes paint exact blue as their final color, so
        // there is nothing to precompute for them: drop any
        // theme-mode jobs still queued from before.
        if (mode != PlayerColorScheme.Mode.MaterialYou &&
            mode != PlayerColorScheme.Mode.MaterialYouEnhanced &&
            mode != PlayerColorScheme.Mode.VibrantColor &&
            mode != PlayerColorScheme.Mode.VibrantColorEnhanced
        ) {
            cancelStalePrecomputeJobs { true }
            return
        }
        if (context == null) {
            cancelStalePrecomputeJobs { it.titleKey.mode != mode }
            return
        }
        val background = titleBackgroundColor()
        val isNightMode = requireContext().isNightMode
        val systemContrast = requireContext().systemContrast
        cancelStalePrecomputeJobs { key ->
            key.titleKey.mode != mode ||
                key.titleKey.background != background ||
                key.titleKey.isNightMode != isNightMode ||
                key.titleKey.systemContrast != systemContrast ||
                key.style != style
        }
        if (song.id == -1L || _binding == null) return
        val cacheKey = TitleColorCacheKey(
            song.id, song.data, song.volumeName, song.albumId,
            mode, background,
            song.rawDateModified, isNightMode, systemContrast
        )
        val controlCacheKey = ControlColorCacheKey(cacheKey, style)
        if (hasMiniTitleColor(cacheKey) &&
            hasMiniControlColor(controlCacheKey)
        ) {
            return
        }
        // Scheme source already cached (title computed
        // before, or live scheme seen): derive whichever
        // of title/control is missing synchronously
        // instead of reloading the cover palette. Only a
        // scheme-cache miss falls through to palette work.
        if (hasMiniSchemeColors(cacheKey)) {
            val derivedTitle = if (hasMiniTitleColor(cacheKey)) {
                miniTitleColorFromCache(cacheKey)
            } else {
                deriveTitleColor(cacheKey, background)?.also {
                    storeMiniTitleColor(cacheKey, it, song.id)
                }
            }
            val derivedControls =
                controlColorsFromCache(controlCacheKey)
                    ?: deriveControlColors(
                        controlCacheKey, style, background
                    )
            if (derivedTitle != null && derivedControls != null) {
                val currentBinding = _binding
                if (currentBinding != null &&
                    song.id == playerViewModel.currentSong.id &&
                    song.data == playerViewModel.currentSong.data &&
                    song.volumeName ==
                    playerViewModel.currentSong.volumeName &&
                    song.rawDateModified ==
                    playerViewModel.currentSong.rawDateModified
                ) {
                    if (titlePending) {
                        titlePending = false
                        lastPaintedTitleKey = cacheKey
                        lastPaintedTitleColor = derivedTitle
                        currentBinding.songTitle.setTextColor(
                            derivedTitle
                        )
                    }
                    if (controlsPending) {
                        lastPaintedControlKey = controlCacheKey
                        lastPaintedControlColors = derivedControls
                        paintControlColors(derivedControls)
                        controlsPending = false
                    }
                    schemeColorsFromCache(cacheKey)?.let {
                        savePersistedMiniColors(
                            song, cacheKey, style,
                            derivedTitle, derivedControls, it
                        )
                    }
                }
                return
            }
        }
        if (controlCacheKey in precomputingKeys) {
            if (!priority ||
                controlCacheKey in priorityPrecomputeKeys
            ) {
                return
            }
            // Fast scroll + immediate tap: this song's job
            // is still queued behind the visible batch in
            // the semaphore, so its exact color would land
            // late and the previous color would show
            // briefly. Cancel the queued job and restart
            // it at priority below; also cancel the rest
            // of the batch so palette CPU goes to the
            // clicked song first. The batch restarts from
            // the priority job's finally, so visible songs
            // still become ready for the next tap.
            precomputeJobs.remove(controlCacheKey)?.cancel()
            precomputingKeys.remove(controlCacheKey)
            cancelStalePrecomputeJobs { it != controlCacheKey }
        }
        if (priority) {
            // Even with no queued job for this song, batch
            // jobs already running compete for palette
            // CPU: drop them, they restart afterwards.
            cancelStalePrecomputeJobs { it != controlCacheKey }
            priorityPrecomputeKeys.add(controlCacheKey)
        }
        if (!precomputingKeys.add(controlCacheKey)) {
            priorityPrecomputeKeys.remove(controlCacheKey)
            return
        }
        // Activity context, not application: scheme generation
        // reads the activity theme (Material You), and the
        // precomputed color must match the player's exactly.
        // The job is in the view lifecycle scope, so it does not
        // outlive the view.
        val activityContext = requireContext()
        val coverEpoch = Preferences.coverColorEpoch
        // LAZY + assign-then-start: with Main.immediate the body
        // could otherwise run (and finish) before the job is in
        // the map, and its identity-checked finally would leave
        // the dedupe key behind forever.
        val job = viewLifecycleOwner.lifecycleScope.launch(
            start = CoroutineStart.LAZY
        ) {
            try {
                // Bounded retry: after a cover edit the
                // title/controls sit at the pending default
                // until this precompute (or a new scheme)
                // repaints them, so a single transient
                // failure (palette load error, recycled
                // bitmap) must not leave them stuck there
                // until the next song change or resume.
                // At most PRECOMPUTE_MAX_ATTEMPTS tries with
                // a growing delay between them; the
                // semaphore is released during the delay so
                // neighbour jobs are not blocked, and
                // cancellation (stale neighbour/mode, view
                // destroyed) stops the retry at once.
                var colors: Triple<Int, MiniControlColors?, MiniSchemeColors>? = null
                var attempt = 0
                while (true) {
                    attempt++
                    try {
                        colors = if (priority) {
                            // Clicked/current song: do not
                            // queue behind the visible batch.
                            computeTitleAndControlColors(
                                activityContext, song, mode,
                                background, style
                            )
                        } else {
                            precomputeSemaphore.withPermit {
                                computeTitleAndControlColors(
                                    activityContext, song, mode,
                                    background, style
                                )
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        colors = null
                    }
                    if (colors?.second != null ||
                        attempt >= PRECOMPUTE_MAX_ATTEMPTS
                    ) {
                        break
                    }
                    if (!currentCoroutineContext().isActive) {
                        return@launch
                    }
                    delay(PRECOMPUTE_RETRY_DELAY_MS * attempt)
                }
                val color = colors?.first
                val controlColors = colors?.second
                val schemeColors = colors?.third
                // Cancelled while palette work was blocking
                // (stale neighbour/mode): do not cache or
                // repaint from a superseded job.
                if (!currentCoroutineContext().isActive ||
                    Preferences.wasCoverEditedSince(
                        coverEpoch, song.id, song.albumId,
                        song.volumeName
                    )
                ) {
                    return@launch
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
                    storeMiniTitleColor(
                        cacheKey, color,
                        playerViewModel.currentSong.id
                    )
                    if (controlColors != null) {
                        storeControlColor(
                            controlCacheKey, controlColors,
                            playerViewModel.currentSong.id
                        )
                    }
                    if (schemeColors != null) {
                        storeSchemeColors(
                            cacheKey, schemeColors,
                            playerViewModel.currentSong.id
                        )
                    }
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
                        song.data == playerViewModel.currentSong.data &&
                        song.volumeName ==
                        playerViewModel.currentSong.volumeName &&
                        song.rawDateModified ==
                        playerViewModel.currentSong.rawDateModified &&
                        Preferences.nowPlayingScreen == style &&
                        Preferences.getNowPlayingColorSchemeMode(
                            style
                        ) == mode &&
                        titleBackgroundColor() == background
                    ) {
                        if (titlePending) {
                            titlePending = false
                            lastPaintedTitleKey = cacheKey
                            lastPaintedTitleColor = color
                            currentBinding.songTitle.setTextColor(color)
                        }
                        if (controlsPending && controlColors != null) {
                            lastPaintedControlKey = controlCacheKey
                            lastPaintedControlColors = controlColors
                            paintControlColors(controlColors)
                            controlsPending = false
                        }
                        if (controlColors != null &&
                            schemeColors != null
                        ) {
                            savePersistedMiniColors(
                                song, cacheKey, style,
                                color, controlColors, schemeColors,
                                coverEpoch
                            )
                        }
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
                if (precomputeJobs[controlCacheKey] ===
                    currentCoroutineContext()[Job]
                ) {
                    precomputeJobs.remove(controlCacheKey)
                    precomputingKeys.remove(controlCacheKey)
                    if (priority) {
                        priorityPrecomputeKeys.remove(
                            controlCacheKey
                        )
                        // Batch jobs cancelled for this
                        // priority run restart now that the
                        // clicked song's color has landed.
                        if (_binding != null) {
                            precomputeNeighbourTitleColors(
                                playerViewModel.queue,
                                playerViewModel.position.current
                            )
                            precomputeVisibleListSongs()
                        }
                    }
                }
            }
        }
        precomputeJobs[controlCacheKey] = job
        job.start()
    }

    /**
     * The same title color [resolveTitleColor] derives from a
     * generated scheme, computed directly from the cover so it
     * is ready before the song is played. A cover that fails to
     * load uses the error palette, matching the scheme the
     * player generates for a song without art.
     */
    private suspend fun computeTitleAndControlColors(
        context: android.content.Context,
        song: Song,
        mode: PlayerColorScheme.Mode,
        background: Int,
        style: NowPlayingScreen
    ): Triple<Int, MiniControlColors?, MiniSchemeColors>? {
        val result = SingletonImageLoader.get(context).execute(
            ImageRequest.Builder(context)
                .data(song)
                .size(PRECOMPUTE_COVER_SIZE)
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
            .copy(
                songId = song.id,
                songDataPath = song.data,
                songVolumeName = song.volumeName
            )
        val titleColor = resolveTitleColor(
            scheme, song, mode, background
        ) ?: return null
        // Per-element main-player colors from the same
        // generated scheme and style mapping, exact like
        // the live path.
        val controlColors = resolveControlColors(
            scheme, song, mode, style, background
        )
        return Triple(
            titleColor, controlColors,
            MiniSchemeColors(
                scheme.primaryColor,
                scheme.onSurfaceColor,
                scheme.onSurfaceVariantColor,
                scheme.highlightColor
            )
        )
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
        const val PRECOMPUTE_COVER_SIZE = 256
        const val PRECOMPUTE_MAX_ATTEMPTS = 3
        const val PRECOMPUTE_RETRY_DELAY_MS = 600L
        const val MINI_PERSISTED_COLOR_KEY =
            "mini_player_last_song_colors"
    }
}
