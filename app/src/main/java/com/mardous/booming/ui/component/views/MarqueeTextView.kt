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
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import com.google.android.material.textview.MaterialTextView
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * A marquee [MaterialTextView] that does not restart its scroll on
 * every relayout.
 *
 * Android's built-in marquee is stopped inside TextView's private
 * `makeNewLayout()` (which runs on any relayout) and restarted when
 * the view is framed again; `startMarquee()`/`stopMarquee()` are
 * private, so that restart cannot be intercepted by overriding.
 * In the mini player a relayout lands shortly after almost every
 * song change (cover image, progress indicator, button container),
 * so the new title started scrolling, then jumped back to the
 * beginning and scrolled again -- the visible "dhakka"/blink, with
 * the marquee ghost copy overlapping the tail.
 *
 * This view therefore drives the scroll itself: ellipsize is off,
 * the text is scrolled with [scrollTo] from a [Choreographer]
 * callback that advances the offset incrementally by frame time,
 * and a ghost copy is drawn one cycle after the text so the loop
 * is seamless. Relayouts and resizes never touch the offset or
 * the clock, so they cannot restart the scroll. [setMarqueeText]
 * always starts the new text fresh from the beginning,
 * synchronously, so no intermediate ellipsized frame is drawn and
 * the previous song's scroll offset is never carried over.
 *
 * In RTL the same custom scroll runs mirrored: the text rests
 * at its start (right) position and scrolls rightwards, with
 * the ghost copy one cycle to the left, so title/artist/info
 * stay in sync there too instead of falling back to the
 * platform marquee.
 */
class MarqueeTextView : MaterialTextView {

    // Delegate to MaterialTextView's own constructors so its
    // default style attribute is used; that attribute is not
    // exposed in the Material library's public R class.
    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    constructor(
        context: Context,
        attrs: AttributeSet?,
        defStyleAttr: Int
    ) : super(context, attrs, defStyleAttr)

    /** False until [init] has run; guards virtual calls from super. */
    private var initialized: Boolean = false

    /**
     * Horizontal gravity/alignment from the layout (centered in
     * the main player). Restored whenever the text fits or the
     * marquee is off; see [applyAlignmentForMarquee].
     */
    private val originalHorizontalGravity: Int =
        gravity and (Gravity.HORIZONTAL_GRAVITY_MASK or
            Gravity.RELATIVE_LAYOUT_DIRECTION)
    private val originalTextAlignment: Int = textAlignment

    /**
     * Whether the marquee may scroll. When false the text stays
     * still and ellipsizes at the end instead.
     */
    var marqueeEnabled: Boolean = true
        set(value) {
            if (field == value) {
                // Re-applying the same value (the player being
                // shown for the first time after app start, when
                // the text was set before the first layout) must
                // still recompute the metrics and redraw, or the
                // title/artist can stay invisible until the next
                // song changes the text.
                if (initialized) {
                    applyEllipsizeMode()
                    updateMetrics()
                    updateRunning()
                    invalidate()
                }
                return
            }
            field = value
            if (!initialized) return
            if (!value) {
                // Keep the current scroll position so turning
                // scrolling back on resumes from where the text
                // was instead of jumping back to the beginning.
                // Only the displayed offset returns to zero, which
                // the ellipsized static text needs.
                stopFrames()
                if (scrollX != 0 || scrollY != 0) scrollTo(0, 0)
            } else {
                // Turning scrolling back on starts moving right
                // away from the kept position instead of waiting
                // out the cycle hold.
                holdRemainingMs = 0f
            }
            applyEllipsizeMode()
            updateMetrics()
            if (value && needsMarquee) {
                scrollTo(offsetPx.roundToInt(), 0)
            }
            updateRunning()
            invalidate()
        }

    /** True while the frame callback is scheduled. */
    private var running: Boolean = false

    /** True when the text is wider than the view. */
    private var needsMarquee: Boolean = false

    /**
     * True when the text is wider than the view, whether or
     * not the marquee may scroll. Kept apart from
     * [needsMarquee], which is false while scrolling is off:
     * static ellipsized text that overflows must still be
     * start-aligned, or centered gravity lays the long line
     * out from the middle and its first letter falls before
     * the start padding line and is clipped there.
     */
    private var textOverflows: Boolean = false

    /** Scroll distance of one full loop: text width + ghost gap. */
    private var cycleDistancePx: Float = 0f

    /**
     * Scroll offset of the text's own resting position: its
     * beginning at the start line, in the main player and the
     * mini player alike. Scrolling
     * starts from this position and each cycle holds here, so
     * the text never jumps to a different position when
     * scrolling turns on or a cycle restarts. The offset runs
     * from here to here plus [cycleDistancePx].
     */
    private var baseOffsetPx: Float = 0f

    /** Current scroll offset, within the cycle from [baseOffsetPx]. */
    private var offsetPx: Float = 0f

    /**
     * True when the next metrics pass must place the text at
     * its resting position (new text), instead of keeping the
     * current phase of the cycle.
     */
    private var pendingReset: Boolean = true

    /**
     * Uptime deadline of the current hold at the start, 0 when
     * not holding. Kept as a deadline instead of a countdown
     * decremented per frame so a waiting text needs no frame
     * callbacks at all: it sleeps until the deadline (see
     * [scheduleNext]) instead of waking every frame just to
     * redraw the same resting position, which wasted battery
     * for the whole sync wait. Reading [holdRemainingMs] from
     * another view still gives the live remaining wait.
     */
    private var holdDeadlineUptimeMs: Long = 0L

    /** Remaining hold-at-the-start time before scrolling resumes. */
    private var holdRemainingMs: Float
        get() = if (holdDeadlineUptimeMs <= 0L) {
            0f
        } else {
            (holdDeadlineUptimeMs - SystemClock.uptimeMillis())
                .coerceAtLeast(0L).toFloat()
        }
        set(value) {
            holdDeadlineUptimeMs = if (value > 0f) {
                SystemClock.uptimeMillis() + value.toLong()
            } else {
                0L
            }
        }

    /** Timestamp of the previous frame, 0 when (re)starting. */
    private var lastFrameNanos: Long = 0L

    /** Cached animator duration scale; refreshed in [updateRunning]. */
    private var cachedAnimatorScale: Float = 1f

    /**
     * Last aggregated visibility reported by the framework.
     * Tracked here because View's getter for it is not public API.
     */
    private var aggregatedVisible: Boolean = false

    /**
     * Other marquee views (e.g. title and artist) whose scroll
     * cycles this view waits for: after finishing its own cycle
     * it holds at the start until the group restarts together,
     * instead of the shorter text looping on its own. See
     * [syncHoldMs] for how the hold is worked out.
     */
    private var syncGroup: List<WeakReference<MarqueeTextView>> = emptyList()

    /**
     * When this view's text last changed, used to tell a late
     * isolated change (the extra song info, which loads after
     * the title/artist) from a batch change (title and artist
     * set together on a song change). See [alignHoldToSyncGroup].
     */
    private var lastTextChangeUptimeMs: Long = 0L

    /** Links this view's scroll cycle to [others]; see [syncGroup]. */
    fun syncMarqueeWith(vararg others: MarqueeTextView) {
        syncGroup = others.filter { it !== this }.map { WeakReference(it) }
    }

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        doFrame(frameTimeNanos)
    }

    /**
     * Wakes the scroll when a hold ends. While holding, no
     * frame callbacks run and nothing is redrawn; this single
     * delayed callback replaces them.
     */
    private val holdWakeRunnable = Runnable {
        if (!running) return@Runnable
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    init {
        // The platform marquee must not run alongside the custom
        // scroll; single line + horizontal scrolling lets the
        // full text be drawn and revealed via scrollTo().
        setSingleLine(true)
        setHorizontallyScrolling(true)
        applyEllipsizeMode()
        holdRemainingMs = INITIAL_DELAY_MS
        initialized = true
    }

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
            updateMetrics()
            updateRunning()
            invalidate()
            return
        }
        // onTextChanged resets the offset/phase for the new text.
        text = newText
        if (!isSelected) isSelected = true
        updateMetrics()
        // While scrolling is off the static ellipsized text
        // must stay at offset 0; offsetPx still holds the
        // kept scroll position for when it turns back on.
        if (marqueeEnabled) scrollTo(offsetPx.roundToInt(), 0)
        updateRunning()
    }

    override fun onDraw(canvas: Canvas) {
        if (!needsMarquee || cycleDistancePx <= 0f) {
            super.onDraw(canvas)
            return
        }
        val currentText = text ?: return
        if (currentText.isEmpty()) return
        // Draw the scrolling text here instead of letting
        // TextView draw its layout: with centered gravity a
        // horizontally scrolling TextView lays its line out at
        // a huge width and centers that, and when the gravity
        // flip in applyAlignmentForMarquee lands during a
        // layout pass the relayout can be missed, leaving the
        // layout centered off-screen and the title/artist
        // invisible. Drawing directly cannot drift: the canvas
        // is already translated by the scroll offset, so the
        // text drawn at the start padding rests with its
        // beginning at the start line and scrolls from there
        // with no jump. The ghost copy one cycle
        // later makes the wrap back to the resting position
        // seamless. These views have no compound drawables,
        // so skipping super.onDraw loses nothing.
        //
        // Clip to the content area between the start and end
        // padding lines: without this the scrolling text runs
        // past both lines to the very edges of the view, so
        // the ghost copy re-enters from the far edge of the
        // screen instead of from the gap at the text's end
        // line, and the tail likewise leaves past the start
        // line. The canvas is translated by the scroll offset,
        // so the clip bounds shift with it to stay fixed on
        // the padding lines.
        paint.color = currentTextColor
        val saveCount = canvas.save()
        canvas.clipRect(
            scrollX + compoundPaddingLeft,
            0,
            scrollX + width - compoundPaddingRight,
            height
        )
        canvas.drawText(
            currentText.toString(),
            compoundPaddingLeft.toFloat(),
            baseline.toFloat(),
            paint
        )
        // The ghost sits one cycle in the scroll direction:
        // to the right in LTR, to the left in RTL, where the
        // text scrolls rightwards from its start position.
        val ghostOffsetPx = if (isRtl()) -cycleDistancePx else cycleDistancePx
        canvas.drawText(
            currentText.toString(),
            compoundPaddingLeft + ghostOffsetPx,
            baseline.toFloat(),
            paint
        )
        canvas.restoreToCount(saveCount)
    }

    override fun onTextChanged(
        text: CharSequence?,
        start: Int,
        lengthBefore: Int,
        lengthAfter: Int
    ) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (!initialized) return
        val changedAtMs = SystemClock.uptimeMillis()
        lastTextChangeUptimeMs = changedAtMs
        resetScroll()
        updateMetrics()
        updateRunning()
        // The new text's hold replaces any wakeup scheduled
        // for the previous text's wait.
        if (running) scheduleNext()
        // Align on the next frame, once any batch change (title
        // and artist set together) has landed, so a late text
        // such as the extra song info can join the group's
        // restart instead of scrolling out of sync.
        post { alignHoldToSyncGroup(changedAtMs) }
    }

    /**
     * A text that changes on its own, after its sync group has
     * already started (the extra song info loads ~500ms after
     * the title/artist), waits at its resting position until
     * the group's next restart and then scrolls together with
     * it, instead of starting its own cycle out of sync. The
     * other texts are not touched, so nothing jumps. A batch
     * change (another group member changed at the same time,
     * as title and artist do on a song change) keeps the
     * normal start hold for the whole group.
     */
    private fun alignHoldToSyncGroup(changedAtMs: Long) {
        if (!initialized || lastTextChangeUptimeMs != changedAtMs) return
        if (!marqueeEnabled) return
        updateMetrics()
        if (!needsMarquee || cycleDistancePx <= 0f) return
        var holdMs = -1f
        for (ref in syncGroup) {
            val other = ref.get() ?: continue
            if (kotlin.math.abs(other.lastTextChangeUptimeMs - changedAtMs) <=
                BATCH_CHANGE_WINDOW_MS
            ) {
                // Part of the same batch change; the group
                // already starts together with the normal hold.
                return
            }
            if (!other.marqueeEnabled || !other.needsMarquee ||
                other.cycleDistancePx <= 0f || !other.running
            ) {
                continue
            }
            holdMs = maxOf(holdMs, other.timeUntilNextScrollStartMs())
        }
        if (holdMs < 0f) return
        offsetPx = baseOffsetPx
        holdRemainingMs = holdMs
        scrollTo(offsetPx.roundToInt(), 0)
        updateRunning()
        // Sleep until the aligned restart instead of waking
        // every frame for the whole wait.
        if (running) scheduleNext()
        invalidate()
    }

    override fun setSelected(selected: Boolean) {
        super.setSelected(selected)
        if (!initialized) return
        // Losing selection only pauses the scroll; the text
        // keeps its position and resumes from there instead
        // of jumping back to the beginning.
        updateRunning()
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (initialized) updateRunning()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (initialized) {
            if (hasWindowFocus) updateMetrics()
            updateRunning()
            if (hasWindowFocus) invalidate()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        if (initialized) {
            // Becoming visible (entering the player) recomputes
            // the metrics, so a first layout that ran before the
            // text or width was ready cannot leave the text
            // invisible until the next song.
            if (isVisible) updateMetrics()
            updateRunning()
            if (isVisible) invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!initialized) return
        applyEllipsizeMode()
        updateMetrics()
        updateRunning()
        // One more pass after the first layout, in case the
        // text or width was not ready when this ran.
        post {
            if (isAttachedToWindow) {
                updateMetrics()
                updateRunning()
                invalidate()
            }
        }
    }

    override fun onDetachedFromWindow() {
        stopFrames()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!initialized) return
        // Deliberately no offset/clock reset here: a resize (the
        // usual song-change relayout) must not restart the scroll.
        updateMetrics()
        if (!needsMarquee) {
            if (marqueeEnabled) resetScroll()
            if (scrollX != 0 || scrollY != 0) scrollTo(0, 0)
        } else if (!running) {
            scrollTo(offsetPx.roundToInt(), 0)
        }
        updateRunning()
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        if (!initialized) return
        applyEllipsizeMode()
        resetScroll()
        updateMetrics()
        updateRunning()
    }

    private fun applyEllipsizeMode() {
        // Horizontal scrolling would defeat the end ellipsis
        // shown while the marquee is disabled.
        setHorizontallyScrolling(marqueeEnabled)
        // The custom scroll handles both directions, so the
        // platform marquee never runs alongside it.
        val target = if (!marqueeEnabled) TextUtils.TruncateAt.END else null
        if (ellipsize != target) ellipsize = target
    }

    private fun updateMetrics() {
        val availableWidth = width - compoundPaddingLeft - compoundPaddingRight
        val currentText = text?.toString().orEmpty()
        if (availableWidth <= 0 || currentText.isEmpty()) {
            needsMarquee = false
            textOverflows = false
            cycleDistancePx = 0f
            baseOffsetPx = 0f
            if (currentText.isEmpty()) {
                offsetPx = 0f
                pendingReset = false
                if (scrollX != 0 || scrollY != 0) scrollTo(0, 0)
            }
            applyAlignmentForMarquee()
            return
        }
        if (!marqueeEnabled) {
            // Static ellipsized text; keep the scroll position
            // untouched so turning scrolling back on resumes
            // from the same place. A pending reset (new text
            // set while off) is applied when it turns on.
            // Overflow is still measured so a long line is
            // start-aligned instead of centered and clipped
            // at the start padding line; short text keeps the
            // layout's centered alignment.
            needsMarquee = false
            textOverflows = paint.measureText(currentText) >
                availableWidth + 1f
            cycleDistancePx = 0f
            if (scrollX != 0 || scrollY != 0) scrollTo(0, 0)
            applyAlignmentForMarquee()
            invalidate()
            return
        }
        val textWidth = paint.measureText(currentText)
        val oldBaseOffsetPx = baseOffsetPx
        needsMarquee = textWidth > availableWidth + 1f
        textOverflows = needsMarquee
        cycleDistancePx = if (needsMarquee) {
            // Ghost gap of a third of the view width, like the
            // platform marquee, so the copies never overlap.
            textWidth + availableWidth / 3f
        } else {
            0f
        }
        baseOffsetPx = if (needsMarquee) {
            restingOffsetPx(textWidth, availableWidth.toFloat())
        } else {
            0f
        }
        offsetPx = when {
            pendingReset || !needsMarquee -> baseOffsetPx
            cycleDistancePx > 0f -> {
                // Keep the phase of the cycle when the resting
                // position moves (resize, toggle back on), so
                // the text stays where it was. The phase runs
                // forward from the resting position in LTR and
                // backward from it in RTL.
                val phasePx = if (isRtl()) {
                    oldBaseOffsetPx - offsetPx
                } else {
                    offsetPx - oldBaseOffsetPx
                }
                val keptPhasePx = ((phasePx % cycleDistancePx) +
                    cycleDistancePx) % cycleDistancePx
                if (isRtl()) {
                    baseOffsetPx - keptPhasePx
                } else {
                    baseOffsetPx + keptPhasePx
                }
            }
            else -> baseOffsetPx
        }
        pendingReset = false
        applyAlignmentForMarquee()
        // Show the kept/resting position right away, even
        // while running: during a hold no frame runs to apply
        // it, so leaving scrollX behind meant the text sat at
        // the old position for the whole hold and then jumped
        // to offsetPx in the first scrolling frame. Text that
        // fits is always shown at offset 0, even if a frame
        // was still running for the previous longer text.
        if (!needsMarquee) {
            if (scrollX != 0 || scrollY != 0) scrollTo(0, 0)
        } else if (scrollX != offsetPx.roundToInt() || scrollY != 0) {
            scrollTo(offsetPx.roundToInt(), 0)
        }
        invalidate()
    }

    /**
     * Offset of the text's resting position: its beginning at
     * the start line, like the platform marquee, so the start
     * of the title/artist is fully visible while holding and
     * scrolling moves on from exactly that position. Centered
     * text (the main player) rests at the start too once it is
     * too long to fit; only text that fits is centered, by its
     * layout gravity. Resting centered instead split the
     * overflow over both edges, so the beginning was cut off
     * and, because the drawn offset only caught up when
     * scrolling started, the text visibly jumped forward by
     * half the overflow at that moment -- the artist, with
     * more overflow, jumped further than the title.
     * End-aligned text still rests at the end.
     */
    private fun restingOffsetPx(textWidth: Float, availableWidth: Float): Float {
        val overflowPx = (textWidth - availableWidth).coerceAtLeast(0f)
        // Absolute gravity, so start-aligned text rests at the
        // left edge in LTR and at the right edge in RTL: the
        // offset is how far the text is shifted left from the
        // start padding, which is the full overflow when it
        // rests against the right edge.
        val horizontal = Gravity.getAbsoluteGravity(
            originalHorizontalGravity,
            layoutDirection
        ) and Gravity.HORIZONTAL_GRAVITY_MASK
        return when (horizontal) {
            Gravity.RIGHT -> overflowPx
            Gravity.CENTER_HORIZONTAL -> if (isRtl()) overflowPx else 0f
            else -> 0f
        }
    }

    private fun isRtl(): Boolean =
        layoutDirection == View.LAYOUT_DIRECTION_RTL

    /**
     * While scrolling, the line itself must be laid out from
     * the start edge: with centered gravity a horizontally
     * scrolling TextView lays its line out at a huge width and
     * centers that, which pushes long text completely
     * off-screen (the main player title/artist disappeared).
     * Long text therefore rests with its beginning at the
     * start line (see [restingOffsetPx]) and scrolls from
     * there. The same start alignment applies while
     * scrolling is off: a long static line under centered
     * gravity starts before the start padding line, so its
     * first letter is clipped there even though the end
     * ellipsis lands inside the padding. Only text that
     * fits keeps the layout's original alignment, so short
     * title/artist text stays centered.
     */
    private fun applyAlignmentForMarquee() {
        if (!initialized) return
        val horizontal = if (textOverflows) {
            Gravity.START
        } else {
            originalHorizontalGravity
        }
        val targetGravity = (gravity and
            (Gravity.HORIZONTAL_GRAVITY_MASK or
                Gravity.RELATIVE_LAYOUT_DIRECTION).inv()) or horizontal
        if (gravity != targetGravity) gravity = targetGravity
        val targetAlignment = if (textOverflows) {
            View.TEXT_ALIGNMENT_VIEW_START
        } else {
            originalTextAlignment
        }
        if (textAlignment != targetAlignment) {
            textAlignment = targetAlignment
        }
    }

    private fun resetScroll() {
        // The resting position depends on the text and view
        // width, so the actual offset is applied by the next
        // updateMetrics() pass.
        pendingReset = true
        holdRemainingMs = INITIAL_DELAY_MS
        lastFrameNanos = 0L
    }

    private fun updateRunning() {
        cachedAnimatorScale = animatorDurationScale()
        val shouldRun = initialized && marqueeEnabled && needsMarquee &&
            isAttachedToWindow && aggregatedVisible && hasWindowFocus() &&
            (isSelected || isFocused) && cachedAnimatorScale != 0f
        if (shouldRun && !running) {
            running = true
            lastFrameNanos = 0L
            scheduleNext()
        } else if (!shouldRun) {
            stopFrames()
        }
    }

    /**
     * Schedules the next scroll step: a frame callback while
     * scrolling, or a single delayed wakeup while holding at
     * the start. A waiting text therefore runs no frame
     * callbacks and redraws nothing until its hold ends,
     * however long the sync wait is. Also used to re-time the
     * wakeup when the hold changes while already running
     * (new text, late song info aligning to the group), so a
     * wakeup scheduled for the old hold cannot fire late.
     */
    private fun scheduleNext() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        removeCallbacks(holdWakeRunnable)
        if (!running) return
        val holdMs = holdRemainingMs
        if (holdMs > 0f) {
            postDelayed(holdWakeRunnable, holdMs.toLong().coerceAtLeast(1L))
        } else {
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun stopFrames() {
        if (!running) return
        running = false
        lastFrameNanos = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        removeCallbacks(holdWakeRunnable)
    }

    private fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        if (!needsMarquee || cycleDistancePx <= 0f) {
            stopFrames()
            return
        }
        if (lastFrameNanos != 0L) {
            // Clamp long gaps (backgrounding, jank) so the title
            // never jumps forward by more than a frame or two.
            var dtMs = ((frameTimeNanos - lastFrameNanos) / 1_000_000f)
                .coerceIn(0f, MAX_FRAME_DT_MS)
            val speedPxPerMs = scrollSpeedPxPerSecond() / 1000f
            while (dtMs > 0f) {
                if (holdRemainingMs > 0f) {
                    val consumed = minOf(holdRemainingMs, dtMs)
                    holdRemainingMs -= consumed
                    dtMs -= consumed
                } else {
                    val remainingPx = remainingCyclePx()
                    val advancePx = speedPxPerMs * dtMs
                    if (advancePx < remainingPx) {
                        // LTR scrolls left (offset grows), RTL
                        // scrolls right (offset shrinks).
                        offsetPx += if (isRtl()) -advancePx else advancePx
                        dtMs = 0f
                    } else {
                        // Wrap: the ghost copy is now exactly at
                        // the resting position, so returning the
                        // offset there is invisible; hold, then
                        // scroll again from the same position.
                        dtMs -= remainingPx / speedPxPerMs
                        offsetPx = baseOffsetPx
                        holdRemainingMs = syncHoldMs()
                    }
                }
            }
            // Redraw only when the drawn position actually
            // moves; a frame that only counted down a hold (or
            // advanced less than a pixel) must not redraw the
            // same resting text.
            val drawnOffsetPx = offsetPx.roundToInt()
            if (drawnOffsetPx != scrollX) {
                scrollTo(drawnOffsetPx, 0)
                invalidate()
            }
        }
        lastFrameNanos = frameTimeNanos
        if (running) scheduleNext()
    }

    /**
     * Hold after this view's cycle ends so it starts scrolling
     * again together with its sync group.
     *
     * The hold is based on where each other view actually is
     * right now, not only on the cycle lengths: a view that
     * started late (text changed, or it stopped and resumed)
     * would otherwise keep its phase offset forever, because
     * length-only waits preserve whatever gap already exists.
     * Aligning to the latest upcoming restart in the group
     * makes the group converge again within one cycle.
     */
    private fun syncHoldMs(): Float {
        var holdMs = INITIAL_DELAY_MS
        for (ref in syncGroup) {
            val other = ref.get() ?: continue
            if (!other.marqueeEnabled || !other.needsMarquee ||
                other.cycleDistancePx <= 0f || !other.running
            ) {
                continue
            }
            holdMs = maxOf(holdMs, other.timeUntilNextScrollStartMs())
        }
        return holdMs
    }

    /**
     * Time until this view next starts scrolling: the rest of
     * its hold when holding at the start, or the rest of its
     * scroll plus the usual start hold when still scrolling.
     * A hold already in progress may include a sync wait, so
     * it is the actual restart time.
     */
    private fun timeUntilNextScrollStartMs(): Float {
        if (holdRemainingMs > 0f) return holdRemainingMs
        val speedPxPerMs = scrollSpeedPxPerSecond() / 1000f
        if (speedPxPerMs <= 0f) return INITIAL_DELAY_MS
        return remainingCyclePx() / speedPxPerMs + INITIAL_DELAY_MS
    }

    /** Scroll distance left in this cycle, in either direction. */
    private fun remainingCyclePx(): Float {
        val remainingPx = if (isRtl()) {
            offsetPx - (baseOffsetPx - cycleDistancePx)
        } else {
            baseOffsetPx + cycleDistancePx - offsetPx
        }
        return remainingPx.coerceAtLeast(0f)
    }

    private fun scrollSpeedPxPerSecond(): Float {
        val base = SPEED_DP_PER_SECOND * resources.displayMetrics.density
        return if (cachedAnimatorScale > 0f) base / cachedAnimatorScale else base
    }

    private fun animatorDurationScale(): Float = try {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
    } catch (e: Exception) {
        1f
    }

    private companion object {
        /** Hold at the start of each cycle, like the platform. */
        const val INITIAL_DELAY_MS = 1200f

        /** Platform marquee speed is ~30dp per second. */
        const val SPEED_DP_PER_SECOND = 30f

        const val MAX_FRAME_DT_MS = 50f

        /**
         * Text changes this close together count as one batch
         * (title and artist on a song change); a later isolated
         * change (extra song info) aligns to the sync group.
         */
        const val BATCH_CHANGE_WINDOW_MS = 150L
    }
}
