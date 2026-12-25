/*
 * Copyright (c) 2025 Christians Martínez Alvarado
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

import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.mardous.booming.R
import com.mardous.booming.coil.DEFAULT_SONG_IMAGE
import com.mardous.booming.coil.placeholderDrawableRes
import com.mardous.booming.core.model.action.SongClickBehavior
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.core.model.filesystem.FileSystemItem
import com.mardous.booming.core.model.filesystem.StorageDevice
import com.mardous.booming.core.model.sort.SortKey
import com.mardous.booming.core.sort.FileSortMode
import com.mardous.booming.data.model.Folder
import com.mardous.booming.data.model.Song
import com.mardous.booming.extensions.isActivated
import com.mardous.booming.extensions.media.asReadableTrackNumber
import com.mardous.booming.extensions.media.songInfo
import com.mardous.booming.extensions.plurals
import com.mardous.booming.extensions.resources.surfaceColor
import com.mardous.booming.extensions.resources.useAsIcon
import com.mardous.booming.extensions.utilities.buildInfoString
import com.mardous.booming.ui.IFileCallback
import com.mardous.booming.ui.component.base.AbsMultiSelectAdapter
import com.mardous.booming.ui.component.base.MediaEntryViewHolder
import com.mardous.booming.ui.component.menu.OnClickMenu
import com.mardous.booming.ui.screen.player.PlayerViewModel
import com.mardous.booming.util.Preferences
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.getViewModel

class FileAdapter(
    private val activity: FragmentActivity,
    files: List<FileSystemItem>,
    private val itemLayoutRes: Int,
    private var sortMode: FileSortMode,
    var songClickBehavior: SongClickBehavior,
    var playOptionAlwaysVisible: Boolean,
    private val callback: IFileCallback?,
) : AbsMultiSelectAdapter<FileAdapter.ViewHolder, FileSystemItem>(activity, R.menu.menu_media_selection) {

    var files: List<FileSystemItem> = files
        private set

    init {
        setHasStableIds(true)
    }

    // Currently playing song indicator, self-contained in this
    // adapter (same pattern as SongAdapter build #57, kept
    // separate on purpose: the shared controller that replaced
    // the Songs logic broke the Songs list indicator).
    private var playingSongId: Long = -1L
    private var isPlayingNow: Boolean = false
    // Null while the new song's color scheme is still being
    // generated: the row shows the default title color meanwhile.
    // The previous song's color must never be reused here.
    private var highlightColor: Int? = null
    private var playingStateJob: Job? = null
    private var fallbackColorJob: Job? = null
    private var fallbackSongId: Long = -1L
    private var fallbackAppliedSongId: Long = -1L
    private var playingScope: CoroutineScope? = null
    private val attachedRecyclerViews: MutableSet<RecyclerView> =
        Collections.newSetFromMap(WeakHashMap())

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecyclerViews.add(recyclerView)
        if (playingStateJob?.isActive == true) {
            scheduleFallbackColor(playingSongId)
            updatePlayingRows(playingSongId, playingSongId)
            return
        }
        val scope = recyclerView.findViewTreeLifecycleOwner()?.lifecycleScope
            ?: activity.lifecycleScope
        playingScope = scope
        val playerViewModel = activity.getViewModel<PlayerViewModel>()
        playingStateJob = scope.launch {
            combine(
                playerViewModel.currentSongFlow,
                playerViewModel.isPlayingFlow,
                playerViewModel.colorSchemeFlow
            ) { song, isPlaying, scheme -> Triple(song, isPlaying, scheme) }
                .collect { (song, isPlaying, scheme) ->
                    var newColor = resolveHighlightColor(scheme, song.id)
                    if (newColor == null && fallbackAppliedSongId == song.id) {
                        newColor = FALLBACK_BLUE
                    }
                    if (song.id == playingSongId && isPlaying == isPlayingNow &&
                        newColor == highlightColor
                    ) {
                        scheduleFallbackColor(song.id)
                        return@collect
                    }
                    val oldId = playingSongId
                    if (song.id != oldId) fallbackAppliedSongId = -1L
                    playingSongId = song.id
                    isPlayingNow = isPlaying
                    highlightColor = newColor
                    if (newColor != null && newColor != FALLBACK_BLUE) {
                        fallbackAppliedSongId = -1L
                    }
                    scheduleFallbackColor(song.id)
                    updatePlayingRows(oldId, playingSongId)
                }
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        attachedRecyclerViews.remove(recyclerView)
        if (attachedRecyclerViews.isEmpty()) {
            playingStateJob?.cancel()
            playingStateJob = null
            fallbackColorJob?.cancel()
            fallbackColorJob = null
            fallbackSongId = -1L
            playingScope = null
        }
        super.onDetachedFromRecyclerView(recyclerView)
    }

    /**
     * If the scheme never arrives for this song, fall back to
     * blue instead of leaving the title in the default color
     * forever. Armed once per song.
     */
    private fun scheduleFallbackColor(songId: Long) {
        if (highlightColor != null || songId == -1L ||
            fallbackAppliedSongId == songId
        ) return
        if (fallbackColorJob?.isActive == true && fallbackSongId == songId) return
        fallbackColorJob?.cancel()
        fallbackSongId = songId
        val scope = playingScope ?: activity.lifecycleScope
        fallbackColorJob = scope.launch {
            delay(FALLBACK_COLOR_DELAY_MS)
            if (playingSongId == songId && highlightColor == null) {
                highlightColor = FALLBACK_BLUE
                fallbackAppliedSongId = songId
                updatePlayingRows(songId, songId)
            }
        }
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
                val song = files.getOrNull(position) as? Song ?: continue
                if (song.id == oldId || song.id == newId) {
                    bindPlayingIndicator(holder, song, isChecked(song))
                }
            }
        }
        files.forEachIndexed { index, item ->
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
    private fun resolveHighlightColor(scheme: PlayerColorScheme, songId: Long): Int? {
        val preferredMode = Preferences.getNowPlayingColorSchemeMode(
            Preferences.nowPlayingScreen
        )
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

    private fun bindPlayingIndicator(holder: ViewHolder, song: Song, isChecked: Boolean) {
        val isCurrentSong = song.id != -1L && song.id == playingSongId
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
                setBarsColor(color ?: holder.defaultTitleColor ?: FALLBACK_BLUE)
                isAnimating = isPlayingNow
            } else {
                isAnimating = false
            }
        }
    }

    private fun clearPlayingIndicator(holder: ViewHolder) {
        holder.defaultTitleColor?.let { holder.title?.setTextColor(it) }
        holder.playingEq?.apply {
            isVisible = false
            isAnimating = false
            contentDescription = null
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_PLAYING_STATE)) {
            val song = files.getOrNull(position) as? Song
            if (song != null) {
                bindPlayingIndicator(holder, song, isChecked(song))
                return
            }
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val itemView = if (viewType == VIEW_TYPE_FOLDER || viewType == VIEW_TYPE_SONG) {
            LayoutInflater.from(parent.context).inflate(itemLayoutRes, parent, false)
        } else {
            LayoutInflater.from(parent.context).inflate(R.layout.item_list, parent, false)
        }
        return ViewHolder(itemView, viewType)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val file = files[position]
        val isChecked = isChecked(file)
        holder.isActivated = isChecked
        holder.menu?.isGone = isChecked || getItemViewType(position) == VIEW_TYPE_OTHER
        holder.title?.text = getFileTitle(file)
        holder.text?.text = getFileText(holder, file)
        if (file is Song) {
            bindPlayingIndicator(holder, file, isChecked)
        } else {
            clearPlayingIndicator(holder)
        }
        if (getItemViewType(position) == VIEW_TYPE_SONG) {
            holder.image?.load(file) {
                placeholderDrawableRes(holder.itemView.context, DEFAULT_SONG_IMAGE)
            }
        } else {
            holder.image?.setImageDrawable(getFileIcon(holder, file))
        }
    }

    private fun getFileTitle(file: FileSystemItem): CharSequence {
        return if (file is Song) {
            if (sortMode.selectedKey == SortKey.FileName) {
                file.fileName
            } else {
                file.title
            }
        } else {
            file.fileName
        }
    }

    private fun getFileText(holder: ViewHolder, file: FileSystemItem): CharSequence? {
        return when (file) {
            is Song -> when (sortMode.selectedKey) {
                SortKey.Track -> {
                    buildInfoString(
                        file.trackNumber
                            .asReadableTrackNumber()
                            .takeIf { it > 0 }?.toString() ?: "-",
                        file.songInfo()
                    )
                }

                else -> file.songInfo()
            }
            is Folder -> holder.itemView.context.plurals(R.plurals.x_items, file.musicFiles.size)
            else -> null
        }
    }

    private fun getFileIcon(holder: ViewHolder, file: FileSystemItem): Drawable? {
        val iconRes = when (file) {
            is StorageDevice -> file.iconRes
            else -> R.drawable.ic_folder_24dp
        }
        if (iconRes != 0) {
            return AppCompatResources.getDrawable(holder.itemView.context, iconRes)
        }
        return null
    }

    override fun getItemCount(): Int = files.size

    override fun getItemId(position: Int): Long = files[position].fileId

    override fun getItemViewType(position: Int): Int {
        return when(files[position]) {
            is Song -> VIEW_TYPE_SONG
            is Folder -> VIEW_TYPE_FOLDER
            else -> VIEW_TYPE_OTHER
        }
    }

    override fun getIdentifier(position: Int): FileSystemItem? {
        if (getItemViewType(position) == VIEW_TYPE_OTHER) {
            return null
        }
        return files[position]
    }

    override fun getName(item: FileSystemItem): String = item.fileName

    override fun onMultipleItemAction(menuItem: MenuItem, selection: List<FileSystemItem>) {
        callback?.filesMenuItemClick(selection, menuItem)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submitList(files: List<FileSystemItem>, sortMode: FileSortMode) {
        this.files = files
        this.sortMode = sortMode
        notifyDataSetChanged()
    }

    inner class ViewHolder(itemView: View, itemViewType: Int) : MediaEntryViewHolder(itemView) {
        private val currentFile: FileSystemItem
            get() = files[bindingAdapterPosition]

        private val filePopupMenuResource: Int
            get() = when (itemViewType) {
                VIEW_TYPE_SONG -> R.menu.menu_item_song
                VIEW_TYPE_FOLDER -> R.menu.menu_item_directory
                else -> 0
            }

        override fun onClick(view: View) {
            if (isInQuickSelectMode) {
                toggleChecked(bindingAdapterPosition)
            } else {
                callback?.fileClick(currentFile)
            }
        }

        override fun onLongClick(view: View): Boolean {
            toggleChecked(bindingAdapterPosition)
            return true
        }

        init {
            text?.isVisible = (itemViewType == VIEW_TYPE_SONG || itemViewType == VIEW_TYPE_FOLDER)
            if (itemViewType != VIEW_TYPE_SONG) {
                image?.useAsIcon()
            }
            if (itemViewType != VIEW_TYPE_OTHER) {
                menu?.setOnClickListener(object : OnClickMenu() {
                    override val popupMenuRes: Int
                        get() = filePopupMenuResource

                    override fun onPreparePopup(menu: Menu) {
                        menu.findItem(R.id.action_play)
                            ?.isVisible = !songClickBehavior.isAbleToPlay || playOptionAlwaysVisible
                    }

                    override fun onMenuItemClick(item: MenuItem): Boolean {
                        return callback?.fileMenuItemClick(currentFile, item) == true
                    }
                })
            }
        }
    }

    companion object {
        // Fallback blue (#55B7FE), same as the Songs list
        private const val FALLBACK_BLUE = 0xFF55B7FE.toInt()
        private const val PAYLOAD_PLAYING_STATE = "playing_state"
        private const val FALLBACK_COLOR_DELAY_MS = 1500L
        const val VIEW_TYPE_OTHER = 0
        const val VIEW_TYPE_FOLDER = 1
        const val VIEW_TYPE_SONG = 2
    }
}