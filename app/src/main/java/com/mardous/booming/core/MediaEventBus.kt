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

package com.mardous.booming.core

import com.mardous.booming.core.model.MediaEvent
import com.mardous.booming.data.model.Song
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A shared event bus for multimedia-related events across the application.
 *
 * This bus allows different components (ViewModels, Fragments, etc.) to post and subscribe
 * to [MediaEvent]s without being directly coupled to each other.
 */
class MediaEventBus {
    private val _eventFlow = MutableSharedFlow<MediaEvent>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val eventFlow = _eventFlow.asSharedFlow()

    /**
     * Bounded history of in-place cover edits, as state rather
     * than a transient event: the tag editor is a separate
     * activity, so collectors are stopped while it saves and a
     * replay-0 event would be lost before they return. Keeping
     * the last [MAX_COVER_ART_HISTORY] edits (not just the
     * latest) lets a collector that was stopped across several
     * saves union every entry newer than the last
     * [CoverArtChange.version] it handled, instead of only
     * seeing the most recent edit and leaving earlier edited
     * covers stale. [CoverArtChange.songIds] /
     * [CoverArtChange.albumIds] identify the affected art so
     * unrelated edits do not blink the player. Collectors seed
     * their last-seen version from the newest entry on first
     * emission (a fresh collector loads current art anyway).
     */
    private val _coverArtChange =
        MutableStateFlow<List<CoverArtChange>>(emptyList())
    val coverArtChange = _coverArtChange.asStateFlow()

    /**
     * Songs currently visible (plus a few neighbours) in the
     * foreground list, published by each list's own visible-row
     * precompute batch. The Mini Player collects this and
     * precomputes its own exact title/control colors for those
     * songs in its own cache, so tapping a visible song paints
     * the real music color immediately instead of the pending
     * default while the scheme generates. State, not an event:
     * a recreated Mini Player replays the visible batches.
     * Each screen keeps its own batch: publishing from one
     * screen must not erase another screen's batch, or
     * returning to that screen and tapping before it
     * republishes would lose the instant color. The Mini
     * cache itself is LRU-capped, so scrolled-away songs
     * age out there.
     */
    private val _visibleSongsForMiniPlayer =
        MutableStateFlow<Map<VisibleSongsScreen, List<Song>>>(
            emptyMap()
        )
    val visibleSongsForMiniPlayer =
        _visibleSongsForMiniPlayer.asStateFlow()

    fun postVisibleSongsForMiniPlayer(
        screen: VisibleSongsScreen,
        songs: List<Song>
    ) {
        _visibleSongsForMiniPlayer.update { batches ->
            batches + (screen to songs)
        }
    }

    // A screen that goes away drops its batch, so stale
    // rows do not keep Mini precompute (and its retained
    // cache entries) alive for a list nobody can tap.
    // Returning republishes the visible batch.
    fun clearVisibleSongsForMiniPlayer(
        screen: VisibleSongsScreen
    ) {
        _visibleSongsForMiniPlayer.update { batches ->
            batches - screen
        }
    }

    enum class VisibleSongsScreen {
        Songs, Search, Files, Queue, Home
    }

    /**
     * Posts a new [MediaEvent] to the bus.
     *
     * @param event The event to broadcast.
     */
    fun postEvent(event: MediaEvent) {
        _eventFlow.tryEmit(event)
    }

    fun postCoverArtChanged(songIds: Set<Long>, albumIds: Set<Long>) {
        // Persisted-color invalidation already ran before
        // the cover write, volume-aware, in the tag editor;
        // repeating it here with ids alone could delete a
        // same-id record from another volume.
        _coverArtChange.update { history ->
            val change = CoverArtChange(
                version = (history.lastOrNull()?.version ?: 0L) + 1L,
                songIds = songIds,
                albumIds = albumIds
            )
            (history + change).takeLast(MAX_COVER_ART_HISTORY)
        }
        postEvent(MediaEvent.CoverArtChanged)
    }

    data class CoverArtChange(
        val version: Long = 0L,
        val songIds: Set<Long> = emptySet(),
        val albumIds: Set<Long> = emptySet()
    )

    companion object {
        const val MAX_COVER_ART_HISTORY = 32
    }
}
