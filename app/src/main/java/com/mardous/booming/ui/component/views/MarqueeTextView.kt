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

package com.mardous.booming.ui.component.views

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import com.google.android.material.textview.MaterialTextView
import kotlin.math.abs

/**
 * A marquee [MaterialTextView] that does not restart its scroll on
 * every relayout.
 *
 * Android's built-in marquee is stopped inside
 * [android.widget.TextView.makeNewLayout], which runs on any
 * relayout, and restarted when the view is framed again. In the
 * mini player a relayout lands shortly after almost every song
 * change (cover image, progress indicator, button container), so
 * the new title started scrolling, then jumped back to the
 * beginning and scrolled again -- the visible "dhakka"/blink,
 * with the marquee ghost copy overlapping the tail.
 *
 * This view remembers the text its marquee was started for and
 * ignores stop/start pairs caused by relayouts of that same text,
 * keeping the scroll position and ghost geometry. Real stops
 * (deselection, focus/window-focus loss, becoming invisible,
 * detach) are still honoured, and [setMarqueeText] always starts
 * the new text fresh from the beginning. A large width change
 * also restarts, so the ghost geometry stays correct after a
 * real resize.
 */
class MarqueeTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialTextViewStyle
) : MaterialTextView(context, attrs, defStyleAttr) {

    /** Text the running marquee was started for, if any. */
    private var startedText: String? = null

    /** View width when the marquee was started. */
    private var startedWidth: Int = 0

    /** True while a real stop (not a relayout) is being delivered. */
    private var explicitStop: Boolean = false

    /**
     * Sets [newText] and starts its marquee from the beginning,
     * synchronously, so no intermediate frame is drawn. Unchanged
     * text is left alone so a re-emission of the same song (e.g.
     * a shuffle toggle or queue submit) does not restart the
     * scroll.
     */
    fun setMarqueeText(newText: CharSequence) {
        if (text?.toString() == newText.toString()) {
            if (!isSelected) isSelected = true
            return
        }
        startedText = null
        startedWidth = 0
        // Deselecting stops the old marquee and resets its scroll
        // offset and ghost geometry; reselecting after the text
        // swap starts a fresh marquee for the new text. All of
        // this happens before the next frame is drawn.
        isSelected = false
        text = newText
        scrollTo(0, 0)
        isSelected = true
    }

    override fun startMarquee() {
        val currentText = text?.toString()
        if (startedText != null && startedText == currentText) {
            if (abs(width - startedWidth) <= widthTolerancePx()) {
                // Already scrolling this text; a relayout restart
                // would jump the title back to the beginning.
                return
            }
            // The view was resized materially: stop first so the
            // fresh start below recomputes the ghost geometry.
            explicitStop = true
            super.stopMarquee()
            explicitStop = false
            startedText = null
            startedWidth = 0
        }
        super.startMarquee()
        val availableWidth = width - compoundPaddingLeft - compoundPaddingRight
        val lineWidth = layout?.takeIf { it.lineCount > 0 }?.getLineWidth(0) ?: 0f
        if ((isSelected || isFocused) && isAggregatedVisible &&
            availableWidth > 0 && lineWidth > availableWidth
        ) {
            startedText = currentText
            startedWidth = width
        }
    }

    override fun stopMarquee() {
        if (!explicitStop && startedText != null && startedText == text?.toString()) {
            // Relayout stop (makeNewLayout): keep the scroll
            // position instead of resetting it to the beginning.
            return
        }
        super.stopMarquee()
        startedText = null
        startedWidth = 0
    }

    override fun setSelected(selected: Boolean) {
        explicitStop = !selected
        super.setSelected(selected)
        explicitStop = false
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        explicitStop = !focused
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        explicitStop = false
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        explicitStop = !hasWindowFocus
        super.onWindowFocusChanged(hasWindowFocus)
        explicitStop = false
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        explicitStop = !isVisible
        super.onVisibilityAggregated(isVisible)
        explicitStop = false
    }

    override fun onDetachedFromWindow() {
        // The marquee tick chain does not survive detach; stop
        // cleanly so re-attach starts it again instead of the
        // restart guard blocking a dead marquee.
        explicitStop = true
        stopMarquee()
        explicitStop = false
        super.onDetachedFromWindow()
    }

    private fun widthTolerancePx(): Int =
        (WIDTH_TOLERANCE_DP * resources.displayMetrics.density).toInt()

    private companion object {
        /**
         * Width changes up to this size keep the running marquee.
         * The ghost copy is drawn a third of the view width after
         * the text tail, so this much stale geometry still leaves
         * a clear gap and cannot overlap.
         */
        const val WIDTH_TOLERANCE_DP = 24f
    }
}
