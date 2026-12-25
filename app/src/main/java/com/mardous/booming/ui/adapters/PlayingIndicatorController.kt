package com.mardous.booming.ui.adapters

import android.graphics.Color
import android.util.Log
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.recyclerview.widget.RecyclerView
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.extensions.resources.surfaceColor
import com.mardous.booming.playback.QueueStateHolder
import com.mardous.booming.ui.component.views.PlayingEqBarsView
import com.mardous.booming.ui.screen.player.PlayerViewModel
import com.mardous.booming.util.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.getViewModel
import java.util.Collections
import java.util.WeakHashMap

enum class PlayingIndicatorState {
    NONE, PLAYING, PAUSED, BUFFERING
}

data class PlayingIndicatorSnapshot(
    val songId: Long = -1L,
    val state: PlayingIndicatorState = PlayingIndicatorState.NONE,
    // Null while this song's scheme is still being generated: the
    // title keeps its default color meanwhile. The previous song's
    // color must never be reused for a new song.
    val color: Int? = null,
    val queuePosition: Int = -1,
    val queueTimelineIndex: Int = -1,
    val queueSongIds: List<Long> = emptyList()
) {
    val isActive: Boolean get() = state != PlayingIndicatorState.NONE && songId != -1L

}

fun playingIndicatorState(
    playbackState: Int,
    isPlaying: Boolean,
    playWhenReady: Boolean
): PlayingIndicatorState = when {
    // Actually rendering audio wins over a stale playbackState:
    // playbackStateFlow starts at STATE_IDLE and is only synced
    // on controller connect / play-state events, so checking
    // IDLE first hid the indicator entirely (no color, no EQ)
    // even while the mini player showed the song playing.
    isPlaying -> PlayingIndicatorState.PLAYING
    // Ended: the song is no longer active, so the row must not
    // keep looking paused forever. IDLE with a current song is
    // treated as paused below instead of hiding the indicator:
    // a cleared queue already yields no current song (NONE at
    // the call site), and IDLE is also the flow's initial value
    // before the first controller sync.
    playbackState == Player.STATE_ENDED -> PlayingIndicatorState.NONE
    // Intent to play but no audio yet: buffering. The bars keep
    // animating instead of freezing like a pause.
    playWhenReady -> PlayingIndicatorState.BUFFERING
    else -> PlayingIndicatorState.PAUSED
}

/**
 * Darken/lighten [color] until it is readable on [background].
 * The fallback blue #55B7FE is exact on dark backgrounds (high
 * contrast, untouched) and is darkened on light backgrounds,
 * where it was too pale to read.
 */
fun adjustPlayingColorForContrast(color: Int, background: Int): Int {
    var adjusted = color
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

fun playingFallbackBlue(background: Int): Int =
    adjustPlayingColorForContrast(PLAYING_FALLBACK_BLUE, background)

/**
 * Highlight color follows the player color mode: Material You
 * (and Enhanced) uses the Material You primary color, Vibrant
 * (and Enhanced) uses the player title color, every other mode
 * uses blue. Null means this song's scheme is not ready yet.
 */
fun resolvePlayingHighlightColor(
    scheme: PlayerColorScheme,
    songId: Long,
    background: Int
): Int? {
    // Preferred mode from preferences, not the published scheme:
    // right after a mode switch the scheme still carries the old
    // mode and trusting it flashed the old mode's color.
    val preferredMode = Preferences.getNowPlayingColorSchemeMode(
        Preferences.nowPlayingScreen
    )
    val raw = when (preferredMode) {
        PlayerColorScheme.Mode.MaterialYou,
        PlayerColorScheme.Mode.MaterialYouEnhanced -> scheme.primaryColor
        PlayerColorScheme.Mode.VibrantColor,
        PlayerColorScheme.Mode.VibrantColorEnhanced -> scheme.onSurfaceColor
        else -> return playingFallbackBlue(background)
    }
    if (scheme.mode != preferredMode || scheme.songId != songId) return null
    val usable = raw != 0 && Color.alpha(raw) != 0
    if (!usable) return playingFallbackBlue(background)
    return adjustPlayingColorForContrast(raw, background)
}

const val PLAYING_FALLBACK_BLUE = 0xFF55B7FE.toInt()

/**
 * Drives the currently-playing indicator (title color + EQ bars)
 * for a song list adapter while it is attached to a RecyclerView.
 * Shared by Songs, Search and Files lists so all of them behave
 * the same; the queue screen uses the same state/color helpers.
 */
class PlayingIndicatorController<VH : RecyclerView.ViewHolder>(
    private val activity: FragmentActivity,
    private val adapter: RecyclerView.Adapter<VH>,
    private val dataSetIds: () -> List<Long>,
    private val bindIndicator: (holder: VH, position: Int) -> Unit
) {
    var snapshot: PlayingIndicatorSnapshot = PlayingIndicatorSnapshot()
        private set

    private var stateJob: Job? = null
    private var fallbackJob: Job? = null
    private var fallbackSongId: Long = -1L
    private var fallbackAppliedSongId: Long = -1L
    private var scope: CoroutineScope? = null
    private val attachedRecyclerViews: MutableSet<RecyclerView> =
        Collections.newSetFromMap(WeakHashMap())

    // Occurrence cache for duplicate detection, keyed by the
    // identity of the id list the adapter hands us.
    private var cachedIds: List<Long>? = null
    private var cachedFirstOccurrence: Map<Long, Int> = emptyMap()
    private var cachedCounts: Map<Long, Int> = emptyMap()

    private fun snapshotFrom(
        queueState: QueueStateHolder.QueueState,
        isPlaying: Boolean,
        playWhenReady: Boolean,
        playbackState: Int,
        scheme: PlayerColorScheme
    ): PlayingIndicatorSnapshot {
        val song = queueState.queue.getOrNull(queueState.position.current)
        val songId = song?.id ?: -1L
        val state = if (song == null) {
            PlayingIndicatorState.NONE
        } else {
            playingIndicatorState(playbackState, isPlaying, playWhenReady)
        }
        var color = if (state == PlayingIndicatorState.NONE) {
            null
        } else {
            resolvePlayingHighlightColor(scheme, songId, activity.surfaceColor())
        }
        if (color == null && state != PlayingIndicatorState.NONE &&
            fallbackAppliedSongId == songId
        ) {
            color = playingFallbackBlue(activity.surfaceColor())
        }
        return PlayingIndicatorSnapshot(
            songId = songId,
            state = state,
            color = color,
            queuePosition = queueState.position.current,
            queueTimelineIndex = queueState.position.getIndexForPosition(
                queueState.position.current
            ),
            queueSongIds = queueState.queue.map { it.id }
        )
    }

    /** Re-apply the current snapshot, e.g. after a data reload. */
    fun refresh() {
        scheduleFallbackColor()
        updateRows(snapshot.songId, snapshot.songId)
    }

    fun onAttached(recyclerView: RecyclerView) {
        attachedRecyclerViews.add(recyclerView)
        val playerViewModel = activity.getViewModel<PlayerViewModel>()
        // Seed the snapshot synchronously from the flows' current
        // values, before any row binds. The indicator must not
        // depend on the collector below starting (or restarting
        // after a detach) in time: rows bound from a NONE snapshot
        // stayed unpainted when the first emission was missed.
        val oldId = snapshot.songId
        snapshot = snapshotFrom(
            playerViewModel.queueStateFlow.value,
            playerViewModel.isPlayingFlow.value,
            playerViewModel.playWhenReadyFlow.value,
            playerViewModel.playbackStateFlow.value,
            playerViewModel.colorSchemeFlow.value
        )
        Log.d(TAG, "attach seed song=${snapshot.songId} state=${snapshot.state}")
        scheduleFallbackColor()
        // Post: notifyItemChanged during setAdapter/onAttached is
        // fragile; rows binding after attach already read the
        // seeded snapshot, this only repaints already-bound rows.
        val seededId = snapshot.songId
        recyclerView.post { updateRows(oldId, seededId) }
        if (stateJob?.isActive == true) return
        // Activity scope, not the RecyclerView's view-tree owner:
        // onAttachedToRecyclerView runs before the fragment view
        // is attached to the window, where findViewTreeLifecycleOwner
        // can resolve to a not-yet-started or already-destroyed
        // view lifecycle; a job launched there never collects and
        // the indicator stays dead for the adapter's whole life.
        // Detach cancels the job, so the activity scope cannot leak
        // past the adapter's attachment.
        val lifecycleScope = activity.lifecycleScope
        scope = lifecycleScope
        stateJob = lifecycleScope.launch {
            combine(
                playerViewModel.queueStateFlow,
                playerViewModel.isPlayingFlow,
                playerViewModel.playWhenReadyFlow,
                playerViewModel.playbackStateFlow,
                playerViewModel.colorSchemeFlow
            ) { queueState, isPlaying, playWhenReady, playbackState, scheme ->
                snapshotFrom(queueState, isPlaying, playWhenReady, playbackState, scheme)
            }.collect { newSnapshot ->
                if (newSnapshot == snapshot) {
                    scheduleFallbackColor()
                    // Rows may have been (re)bound since this
                    // snapshot was applied (data set reload, view
                    // recreation) without the snapshot changing;
                    // re-apply it to the current row instead of
                    // assuming it is already painted.
                    updateRows(newSnapshot.songId, newSnapshot.songId)
                    return@collect
                }
                val oldId = snapshot.songId
                if (newSnapshot.songId != oldId) fallbackAppliedSongId = -1L
                snapshot = newSnapshot
                Log.d(
                    TAG,
                    "collect song=${newSnapshot.songId} state=${newSnapshot.state} " +
                        "color=${newSnapshot.color != null}"
                )
                if (newSnapshot.color != null &&
                    newSnapshot.color != playingFallbackBlue(activity.surfaceColor())
                ) {
                    fallbackAppliedSongId = -1L
                }
                scheduleFallbackColor()
                updateRows(oldId, newSnapshot.songId)
            }
        }
    }

    fun onDetached(recyclerView: RecyclerView) {
        attachedRecyclerViews.remove(recyclerView)
        if (attachedRecyclerViews.isEmpty()) {
            stateJob?.cancel()
            stateJob = null
            fallbackJob?.cancel()
            fallbackJob = null
            fallbackSongId = -1L
            // Keep the last snapshot instead of resetting to NONE:
            // a detach/reattach cycle (tab switch, adapter swap)
            // must not leave visible rows bound from an inactive
            // snapshot. onAttached re-seeds synchronously from the
            // live flows before rows bind, so a stale song cannot
            // survive a re-attach.
            Log.d(TAG, "detach song=${snapshot.songId} state=${snapshot.state}")
            scope = null
        }
    }

    /**
     * If the scheme never arrives (generation failed), fall back
     * to blue instead of leaving the title in the default color.
     */
    private fun scheduleFallbackColor() {
        val current = snapshot
        if (!current.isActive || current.color != null ||
            fallbackAppliedSongId == current.songId
        ) return
        if (fallbackJob?.isActive == true && fallbackSongId == current.songId) return
        fallbackJob?.cancel()
        fallbackSongId = current.songId
        val jobScope = scope ?: activity.lifecycleScope
        fallbackJob = jobScope.launch {
            delay(FALLBACK_COLOR_DELAY_MS)
            val latest = snapshot
            if (latest.isActive && latest.songId == current.songId &&
                latest.color == null
            ) {
                fallbackAppliedSongId = current.songId
                snapshot = latest.copy(
                    color = playingFallbackBlue(activity.surfaceColor())
                )
                updateRows(current.songId, current.songId)
            }
        }
    }

    private fun occurrenceInfo(ids: List<Long>): Pair<Map<Long, Int>, Map<Long, Int>> {
        if (cachedIds === ids) return cachedFirstOccurrence to cachedCounts
        val first = mutableMapOf<Long, Int>()
        val counts = mutableMapOf<Long, Int>()
        ids.forEachIndexed { index, id ->
            if (id !in first) first[id] = index
            counts[id] = (counts[id] ?: 0) + 1
        }
        cachedIds = ids
        cachedFirstOccurrence = first
        cachedCounts = counts
        return first to counts
    }

    fun isCurrent(position: Int, rowSongId: Long): Boolean {
        val current = snapshot
        if (!current.isActive || rowSongId != current.songId) return false
        val ids = dataSetIds()
        val (first, counts) = occurrenceInfo(ids)
        val firstOccurrence = first[current.songId] ?: return false
        val copies = counts[current.songId] ?: 0
        // Single copy: the row id already matched the current
        // song, so it is the current row. Requiring the position
        // to equal the cached first-occurrence index made the
        // indicator vanish whenever the adapter's cached id list
        // was stale relative to the rows actually bound.
        if (copies <= 1) return true
        if (ids.size == current.queueSongIds.size &&
            copies == current.queueSongIds.count { it == current.songId } &&
            current.queueTimelineIndex in ids.indices &&
            ids[current.queueTimelineIndex] == current.songId
        ) {
            return position == current.queueTimelineIndex
        }
        return position == firstOccurrence
    }

    /** Paint title color + EQ bars for one row. */
    fun bind(
        position: Int,
        rowSongId: Long,
        isChecked: Boolean,
        title: TextView?,
        playingEq: PlayingEqBarsView?,
        defaultTitleColor: Int?
    ) {
        val current = snapshot
        val isCurrentSong = isCurrent(position, rowSongId)
        val color = if (isCurrentSong) current.color else null
        val titleColor = color ?: defaultTitleColor
        titleColor?.let { title?.setTextColor(it) }
        playingEq?.apply {
            isVisible = isCurrentSong && !isChecked
            contentDescription = when {
                !isCurrentSong -> null
                current.state == PlayingIndicatorState.PLAYING -> "Now playing"
                current.state == PlayingIndicatorState.BUFFERING -> "Buffering"
                else -> "Paused"
            }
            if (isCurrentSong) {
                // Blue until the scheme color arrives, never the
                // default title color: white bars on the row were
                // easy to miss and looked like no indicator at all.
                setBarsColor(color ?: playingFallbackBlue(activity.surfaceColor()))
                isAnimating = current.state == PlayingIndicatorState.PLAYING ||
                    current.state == PlayingIndicatorState.BUFFERING
            } else {
                isAnimating = false
            }
        }
    }

    /** Clear the indicator from a row that is not a song row. */
    fun bindInactive(
        title: TextView?,
        playingEq: PlayingEqBarsView?,
        defaultTitleColor: Int?
    ) {
        defaultTitleColor?.let { title?.setTextColor(it) }
        playingEq?.apply {
            isVisible = false
            contentDescription = null
            isAnimating = false
        }
    }

    /**
     * Update visible matching rows directly on their holders:
     * notifyItemChanged would run the item animator's change
     * crossfade and draw the old-colored title over the new one.
     * Non-visible matching rows get a payload notify so cached
     * holders cannot scroll back in with a stale indicator.
     */
    private fun updateRows(oldId: Long, newId: Long) {
        val computing = attachedRecyclerViews.firstOrNull { it.isComputingLayout }
        if (computing != null) {
            computing.post { updateRows(oldId, newId) }
            return
        }
        val boundPositions = mutableSetOf<Int>()
        for (recyclerView in attachedRecyclerViews.toList()) {
            for (i in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(i)
                if (child.layoutParams !is RecyclerView.LayoutParams) continue
                val holder = try {
                    recyclerView.getChildViewHolder(child)
                } catch (e: ClassCastException) {
                    continue
                } ?: continue
                if (holder.bindingAdapter !== adapter) continue
                @Suppress("UNCHECKED_CAST")
                val typedHolder = holder as? VH ?: continue
                val position = holder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) continue
                val rowId = dataSetIds().getOrNull(position) ?: continue
                // -1 marks non-song rows (Search/File): never mass
                // notify them when the queue empties/refills.
                if (rowId != -1L && (rowId == oldId || rowId == newId)) {
                    bindIndicator(typedHolder, position)
                    boundPositions.add(position)
                }
            }
        }
        // Every matching row that was not directly bound above
        // (off-screen, cached, or skipped by a holder check) gets
        // a payload notify so it cannot keep a stale indicator.
        dataSetIds().forEachIndexed { index, id ->
            if (id != -1L && (id == oldId || id == newId) &&
                index !in boundPositions
            ) {
                adapter.notifyItemChanged(index, PAYLOAD_PLAYING_STATE)
            }
        }
    }

    companion object {
        const val PAYLOAD_PLAYING_STATE = "playing_state"
        private const val TAG = "PlayingIndicator"
        private const val FALLBACK_COLOR_DELAY_MS = 1500L
    }
}
