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

package com.mardous.booming.playback

import androidx.media3.common.Player
import com.mardous.booming.core.model.queue.QueuePosition
import com.mardous.booming.data.model.QueueSong
import com.mardous.booming.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlin.concurrent.atomics.ExperimentalAtomicApi

const val QUEUE_DEBOUNCE = 150L

/**
 * A reactive container for the playback queue's state.
 *
 * [QueueStateHolder] acts as a single source of truth for the current state of the playback queue,
 * including the list of songs, current position, and playback modes (shuffle/repeat).
 *
 * It exposes this state through [kotlinx.coroutines.flow.StateFlow]s, allowing UI components
 * and other services to react to changes in the queue without being directly tied to the
 * [androidx.media3.common.Player] or [PlaybackService].
 */
@OptIn(ExperimentalAtomicApi::class)
class QueueStateHolder {

    private val _shuffleMode = MutableStateFlow(false)
    val shuffleMode = _shuffleMode.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode = _repeatMode.asStateFlow()

    private val _queue = MutableStateFlow<List<QueueSong>>(emptyList())
    val queue = _queue.asStateFlow()

    private val _position = MutableStateFlow(QueuePosition.Undefined)
    val position = _position.asStateFlow()

    // Queue and position as one atomic value. Publishing them as two
    // StateFlows let collectors observe the new queue with the old
    // position (or vice versa) between the two writes: after a
    // same-size reorder/move the mini player and cover briefly showed
    // the song now sitting at the old index. current/next song and
    // the queue screen read this combined state instead; the separate
    // flows above stay for existing collectors and are written after.
    data class QueueState(
        val queue: List<QueueSong> = emptyList(),
        val position: QueuePosition = QueuePosition.Undefined
    )

    private val _state = MutableStateFlow(QueueState())
    val state = _state.asStateFlow()

    // distinctUntilChanged: every queue emission rebuilt equal
    // QueueSong instances, and re-emitting the same current song made
    // the mini player reload its cover (placeholder flash) on edits
    // that did not change the song. Song.equals covers the metadata
    // fields, so a real metadata edit still emits.
    val currentSong = _state.map { (queue, position) ->
        queue.getOrElse(position.current) { Song.emptySong }
    }.distinctUntilChanged()

    val nextSong = _state.map { (queue, position) ->
        queue.getOrElse(position.next) { Song.emptySong }
    }.distinctUntilChanged()

    /** The total number of items currently in the playback queue. */
    val queueSize: Int
        get() = queue.value.size

    /** Updates the current shuffle mode state. */
    fun submitShuffleMode(shuffleMode: Boolean) { _shuffleMode.value = shuffleMode }

    /** Updates the current repeat mode state. */
    fun submitRepeatMode(repeatMode: Int) { _repeatMode.value = repeatMode }

    /**
     * Updates the entire queue and its corresponding position mapping.
     *
     * @param queue The new list of songs.
     * @param position The initial [QueuePosition] mapping for this queue.
     */
    fun submitQueue(queue: List<QueueSong>, position: QueuePosition) {
        // An empty queue has no current position; never publish a
        // stale index alongside it (ghost current song/highlight).
        val safePosition = if (queue.isEmpty()) {
            QueuePosition.Undefined
        } else {
            position
        }
        _state.value = QueueState(queue, safePosition)
        _queue.value = queue
        _position.value = safePosition
    }

    /**
     * Updates the current position index in the queue.
     *
     * Use this when the player moves to a different item to update the visual "current" marker.
     *
     * @param index The structural timeline index of the item now playing.
     */
    fun setPlayerIndex(index: Int) {
        _state.update { it.copy(position = it.position.setCurrentIndex(index)) }
        _position.value = _state.value.position
    }
}
