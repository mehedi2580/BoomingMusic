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
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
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
import com.mardous.booming.util.Preferences
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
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
        }

    // Currently playing song indicator state, driven by PlayerViewModel
    // while this adapter is attached to a RecyclerView.
    private var playingSongId: Long = -1L
    private var isPlayingNow: Boolean = false
    // Never the default/white title color for the current song:
    // while the new song's scheme is still being generated the
    // row shows this song's cached color (if it played before)
    // or fallback blue right away. The previous song's color
    // must never be reused (the earlier overlap), and waiting
    // in the default color was the white flash on song change.
    // The real color replaces it as soon as the scheme for
    // this song arrives.
    private var highlightColor: Int? = null
    private var playingStateJob: Job? = null
    // Real highlight colors by song+mode+background, so
    // replaying a song paints its actual color immediately
    // instead of waiting for scheme generation again.
    private val highlightColorCache = mutableMapOf<HighlightCacheKey, Int>()

    private data class HighlightCacheKey(
        val songId: Long,
        val mode: PlayerColorScheme.Mode,
        val background: Int
    )
    private val attachedRecyclerViews: MutableSet<RecyclerView> =
        Collections.newSetFromMap(WeakHashMap())

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecyclerViews.add(recyclerView)
        if (playingStateJob?.isActive == true) {
            updatePlayingRows(playingSongId, playingSongId)
            return
        }
        // Collect in the view's lifecycle when available so the
        // collector dies with the fragment view even where the
        // fragment never nulls the adapter; activity scope would
        // leak one collector per visit to those screens.
        val scope = recyclerView.findViewTreeLifecycleOwner()?.lifecycleScope
            ?: activity.lifecycleScope
        val playerViewModel = activity.getViewModel<PlayerViewModel>()
        playingStateJob = scope.launch {
            combine(
                playerViewModel.currentSongFlow,
                playerViewModel.isPlayingFlow,
                playerViewModel.colorSchemeFlow
            ) { song, isPlaying, scheme -> Triple(song, isPlaying, scheme) }
                .collect { (song, isPlaying, scheme) ->
                    val preferredMode = Preferences.getNowPlayingColorSchemeMode(
                        Preferences.nowPlayingScreen
                    )
                    val background = activity.surfaceColor()
                    val cacheKey = HighlightCacheKey(song.id, preferredMode, background)
                    val resolvedColor = resolveHighlightColor(
                        scheme, song.id, preferredMode, background
                    )
                    if (resolvedColor != null &&
                        scheme.mode == preferredMode && scheme.songId == song.id
                    ) {
                        if (highlightColorCache.size >= HIGHLIGHT_CACHE_MAX &&
                            cacheKey !in highlightColorCache
                        ) {
                            highlightColorCache.clear()
                        }
                        highlightColorCache[cacheKey] = resolvedColor
                    }
                    // Pending scheme: cached real color or blue
                    // immediately, never the default/white color.
                    val newColor = resolvedColor
                        ?: highlightColorCache[cacheKey]
                        ?: FALLBACK_BLUE
                    if (song.id == playingSongId && isPlaying == isPlayingNow &&
                        newColor == highlightColor
                    ) {
                        return@collect
                    }
                    val oldId = playingSongId
                    playingSongId = song.id
                    isPlayingNow = isPlaying
                    highlightColor = newColor
                    updatePlayingRows(oldId, playingSongId)
                }
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        attachedRecyclerViews.remove(recyclerView)
        if (attachedRecyclerViews.isEmpty()) {
            playingStateJob?.cancel()
            playingStateJob = null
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
    private fun updatePlayingRows(oldId: Long, newId: Long) {
        // Never notify/bind mid-layout: defer to after the layout
        // pass. State is re-read on bind, so a deferred update
        // still paints the latest color.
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
                    // Non-holder overlay child (e.g. playlist drag
                    // wrapper): not a song row, skip it.
                    continue
                } as? ViewHolder ?: continue
                if (holder.bindingAdapter !== this) continue
                val position = holder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) continue
                visiblePositions.add(position)
                val song = dataSet.getOrNull(position) ?: continue
                if (song.id == oldId || song.id == newId) {
                    bindPlayingIndicator(holder, song, isChecked(song))
                }
            }
        }
        dataSet.forEachIndexed { index, item ->
            if ((item.id == oldId || item.id == newId) &&
                index !in visiblePositions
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
     */
    /**
     * Null means "scheme for this song not ready yet": the caller
     * shows the cached color or fallback blue until it arrives,
     * then this resolves again with the matching scheme. Never
     * returns the previous song's color for a new song.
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
        // Scheme generated for a previous song/mode (or not
        // generated yet): its colors belong to that song, not
        // this one.
        if (scheme.mode != preferredMode || scheme.songId != songId) return null
        val usable = raw != 0 && android.graphics.Color.alpha(raw) != 0
        // Exact fallback blue, matching the other blue paths;
        // only real scheme colors go through contrast adjustment.
        if (!usable) return FALLBACK_BLUE
        val background = activity.surfaceColor()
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

    private companion object {
        // Fallback blue (#55B7FE)
        const val FALLBACK_BLUE = 0xFF55B7FE.toInt()
        const val PAYLOAD_PLAYING_STATE = "playing_state"
        const val HIGHLIGHT_CACHE_MAX = 128
    }

    protected open fun createViewHolder(view: View, viewType: Int): ViewHolder {
        return ViewHolder(view)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view: View = LayoutInflater.from(parent.context).inflate(itemLayoutRes, parent, false)
        return createViewHolder(view, viewType)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_PLAYING_STATE)) {
            // Playing-state-only update: title color + EQ, no image
            // reload or full rebind of the row.
            val song = dataSet.getOrNull(position)
            if (song != null) {
                bindPlayingIndicator(holder, song, isChecked(song))
                return
            }
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindPlayingIndicator(holder: ViewHolder, song: Song, isChecked: Boolean) {
        val isCurrentSong = song.id != -1L && song.id == playingSongId
        // Current song is never painted in the default/white
        // color: highlightColor already holds the cached or
        // fallback-blue color while the scheme is pending, and
        // title + EQ recolor together when it arrives.
        val color = if (isCurrentSong) highlightColor ?: FALLBACK_BLUE else null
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
                setBarsColor(color ?: FALLBACK_BLUE)
                isAnimating = isPlayingNow
            } else {
                isAnimating = false
            }
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val song: Song = dataSet[position]
        val isChecked = isChecked(song)
        holder.isActivated = isChecked
        holder.menu?.isGone = isChecked
        holder.title?.text = getSongTitle(song)
        holder.text?.text = getSongText(song)
        bindPlayingIndicator(holder, song, isChecked)
        // Check if imageContainer exists, so we can have a smooth transition without
        // CardView clipping, if it doesn't exist in current layout set transition name to image instead.
        if (holder.imageContainer != null) {
            holder.imageContainer.transitionName = song.id.toString()
        } else {
            holder.image?.transitionName = song.id.toString()
        }
        holder.loadPaletteImage(song, DEFAULT_SONG_IMAGE)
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

    override fun getItemId(position: Int): Long {
        return dataSet[position].id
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