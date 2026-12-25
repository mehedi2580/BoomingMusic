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

package com.mardous.booming.ui.component.base

import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import androidx.activity.OnBackPressedCallback
import androidx.annotation.MenuRes
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import com.mardous.booming.R
import java.util.Collections
import java.util.WeakHashMap

abstract class AbsMultiSelectAdapter<VH : RecyclerView.ViewHolder, I>(
    private val activity: FragmentActivity, @MenuRes protected var menuRes: Int
) : RecyclerView.Adapter<VH>(), ActionMode.Callback {

    var actionMode: ActionMode? = null
        private set
    val isInQuickSelectMode: Boolean
        get() = actionMode != null
    protected val PAYLOAD_CHECKED_STATE = "checked_state"
    private val checked: MutableList<I> = ArrayList()
    // Checked rows by position, alongside the identifier list
    // (which drives actions/CAB): identifier-only checking lit
    // up every duplicate copy of a song when one was checked.
    private val checkedPositions: MutableSet<Int> = mutableSetOf()
    private val attachedRecyclerViews: MutableSet<RecyclerView> =
        Collections.newSetFromMap(WeakHashMap())

    init {
        // Data replaced under an active selection: rebuild the
        // checked positions from the identifiers (successive
        // occurrences for duplicates) instead of leaving them
        // pointing at whatever rows moved into those indices.
        registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = rebuildCheckedPositions()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) =
                rebuildCheckedPositions()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) =
                rebuildCheckedPositions()
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) =
                rebuildCheckedPositions()
        })
    }

    private fun rebuildCheckedPositions() {
        if (checked.isEmpty()) {
            checkedPositions.clear()
            return
        }
        val rebuilt = mutableSetOf<Int>()
        for (identifier in checked) {
            for (i in 0 until itemCount) {
                if (i in rebuilt) continue
                val candidate = try {
                    getIdentifier(i)
                } catch (e: Exception) {
                    null
                }
                if (candidate == identifier) {
                    rebuilt.add(i)
                    break
                }
            }
        }
        checkedPositions.clear()
        checkedPositions.addAll(rebuilt)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecyclerViews.add(recyclerView)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        attachedRecyclerViews.remove(recyclerView)
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        val inflater = mode.menuInflater
        inflater?.inflate(menuRes, menu)
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
        return false
    }

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        if (item.itemId == R.id.action_multi_select_adapter_check_all) {
            checkAll()
        } else {
            onMultipleItemAction(item, ArrayList(checked))
            actionMode?.finish()
            clearChecked()
        }
        return true
    }

    override fun onDestroyActionMode(mode: ActionMode) {
        clearChecked()
        actionMode = null
        onBackPressedCallback.remove()
    }

    private fun checkAll() {
        if (actionMode != null) {
            checked.clear()
            checkedPositions.clear()
            for (i in 0 until itemCount) {
                val identifier = getIdentifier(i)
                if (identifier != null) {
                    checked.add(identifier)
                    checkedPositions.add(i)
                }
            }
            notifyDataSetChanged()
            updateCab()
        }
    }

    protected abstract fun getIdentifier(position: Int): I?

    protected open fun getName(item: I): String? {
        return item.toString()
    }

    protected fun isChecked(identifier: I): Boolean {
        return checked.contains(identifier)
    }

    /** Position-aware checked state: only the copy actually
     * checked shows as checked, not every duplicate. */
    protected fun isCheckedAt(position: Int, identifier: I): Boolean {
        return if (checkedPositions.isNotEmpty()) {
            position in checkedPositions
        } else {
            checked.contains(identifier)
        }
    }

    protected abstract fun onMultipleItemAction(menuItem: MenuItem, selection: List<I>)

    protected fun toggleChecked(position: Int): Boolean {
        val identifier = getIdentifier(position) ?: return false
        if (checkedPositions.remove(position)) {
            checked.remove(identifier)
        } else {
            checkedPositions.add(position)
            checked.add(identifier)
        }
        // Direct-bind the visible holder (or payload-notify):
        // a plain notifyItemChanged runs the change crossfade,
        // which ghosted the old title color over the playing
        // row when it was checked/unchecked.
        if (!directBind(position)) {
            notifyItemChanged(position, PAYLOAD_CHECKED_STATE)
        }
        updateCab()
        return true
    }

    private fun directBind(position: Int): Boolean {
        for (recyclerView in attachedRecyclerViews.toList()) {
            if (recyclerView.isComputingLayout) return false
            val holder = recyclerView
                .findViewHolderForAdapterPosition(position) ?: continue
            if (holder.bindingAdapter !== this) continue
            @Suppress("UNCHECKED_CAST")
            onBindViewHolder(holder as VH, position)
            return true
        }
        return false
    }

    private fun clearChecked() {
        checked.clear()
        checkedPositions.clear()
        notifyDataSetChanged()
    }

    private fun updateCab() {
        if (actionMode == null) {
            actionMode = activity.startActionMode(this)
            activity.onBackPressedDispatcher.addCallback(onBackPressedCallback)
        }
        val size = checked.size
        when {
            size <= 0 -> actionMode?.finish()
            size == 1 -> actionMode?.title = getName(checked.single())
            else -> actionMode?.title = activity.getString(R.string.x_selected, size)
        }
    }

    private val onBackPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (actionMode != null) {
                actionMode?.finish()
                remove()
            }
        }
    }
}
