package com.mardous.booming.ui.component.views

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.TypedArray
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.core.content.withStyledAttributes
import com.google.android.material.slider.Slider
import com.mardous.booming.R
import com.mardous.booming.core.model.player.ProgressBarStyle
import com.mardous.booming.extensions.resources.applyColor
import com.mardous.booming.extensions.resources.withAlpha
import com.mardous.booming.util.Preferences

/**
 * @author Christians M.A. (mardous)
 */
class MusicSlider @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var listener: Listener? = null
    private var internalView: View? = null
    val progressView get() = internalView

    private val seekBar get() = internalView as? SeekBar
    private val slider get() = internalView as? Slider

    private var thumbHeight = -1
    private var trackHeight = -1
    private var style: ProgressBarStyle = ProgressBarStyle.Default

    // Full (middle-of-track) gap for the Flat style: twice the layout's
    // thumbTrackGapSize, matching the gap the Slider used to cut around
    // its invisible thumb. The Flat track is drawn by drawFlatTrack()
    // instead of the Slider itself, see there for why.
    private var flatFullGapSize = 0

    // Active colour for the Flat style. The internal Slider's own track
    // tints are kept transparent (its end dot is redrawn under the
    // active segment by drawFlatTrack), so the colour cannot be read
    // back from it.
    private var flatColor: Int = Color.TRANSPARENT

    // The Flat end dot is drawn in flatColor itself (the song colour,
    // like a Material 3 LinearProgressIndicator's stop indicator), so
    // it follows colour changes and merges seamlessly under the active
    // segment at the end instead of keeping the theme tick colour.
    private val flatPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flatRect = RectF()

    // Style requested while the user is dragging; applied on release so the
    // internal view is never swapped out from under an active touch (which
    // would leave isTrackingTouch stuck on and freeze progress updates).
    private var pendingStyle: ProgressBarStyle? = null

    // Squiggly wave animation on/off, kept here so it survives the
    // internal SeekBar being dropped on detach / style switch.
    private var squigglyAnimate: Boolean = false

    // Last known state while detached, so re-attaching restores the position
    // instead of resetting to 0 even if no new progress update arrives.
    private var detachedState: ProgressViewState? = null

    // Label for the internal view, kept here so it survives the internal
    // view being swapped/dropped. Not set on this wrapper itself, which
    // would make the wrapper a second, duplicate accessibility node.
    private var sliderLabel: CharSequence? = null


    var isTrackingTouch: Boolean = false
        private set

    // Value of the last seek committed through onStopTrackingTouch, used
    // to de-duplicate the posted keyboard/accessibility commit below
    // against a touch commit for the same position.
    private var lastCommittedValue: Int? = null

    var currentColor: Int
        set(value) {
            if (style == ProgressBarStyle.Flat) {
                // Keep flatColor current even while detached, otherwise
                // the getter below would hand back the pre-detach colour
                // while a colour animation is still running.
                flatColor = value
            }
            if (internalView == null) {
                // Colour animation may keep running while detached; remember
                // the latest colour so it is restored on re-attach.
                detachedState = (detachedState ?: ProgressViewState.from(this))
                    .apply { currentColor = value }
                return
            }
            if (style == ProgressBarStyle.Flat) {
                // No applyFlatTransparency() here: the internal Slider's
                // tints were made transparent once at inflate/attach, and
                // this setter runs per frame during colour animations.
                invalidate()
            } else {
                seekBar?.applyColor(value)
                slider?.applyColor(value)
            }
        }
        get() = when {
            // While detached the remembered state is the newest colour;
            // the (removed) internal view's tints would be stale.
            internalView == null -> detachedState?.currentColor
                ?: if (style == ProgressBarStyle.Flat) flatColor else Color.TRANSPARENT
            // Flat's colour lives in flatColor (the Slider tints are
            // transparent); return it as-is, including a deliberately
            // transparent colour, instead of falling through to them.
            style == ProgressBarStyle.Flat -> flatColor
            else -> seekBar?.progressTintList?.defaultColor
                ?: slider?.trackActiveTintList?.defaultColor
                ?: Color.TRANSPARENT
        }

    var animateSquigglyProgress: Boolean
        get() = squigglyAnimate
        set(value) {
            squigglyAnimate = value
            (seekBar?.progressDrawable as? SquigglyProgress)?.animate =
                value && !isReduceMotionEnabled()
        }

    // Respect the system "remove animations" setting: no wavy motion
    // (and no grow/flatten transition, since the drawable then never
    // leaves the flat state) when the animator duration scale is 0.
    private fun isReduceMotionEnabled(): Boolean =
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f

    var valueFrom: Int
        set(valueFrom) {
            if (internalView == null) {
                detachedState = (detachedState ?: ProgressViewState.from(this))
                    .apply { min = valueFrom }
                return
            }
            seekBar?.min = valueFrom
            slider?.valueFrom = valueFrom.toFloat()
            updateSeekBarKeyIncrement()
            if (style == ProgressBarStyle.Flat) invalidate()
        }
        get() = seekBar?.min ?: slider?.valueFrom?.toInt() ?: detachedState?.min ?: 0

    var valueTo: Int
        set(valueTo) {
            if (internalView == null) {
                detachedState = (detachedState ?: ProgressViewState.from(this))
                    .apply { max = valueTo }
                return
            }
            seekBar?.max = valueTo
            slider?.valueTo = valueTo.toFloat().coerceAtLeast(1f)
            updateSeekBarKeyIncrement()
            if (style == ProgressBarStyle.Flat) invalidate()
        }
        get() = seekBar?.max ?: slider?.valueTo?.toInt() ?: detachedState?.max ?: 0

    var value: Int
        set(value) {
            if (internalView == null) {
                detachedState = (detachedState ?: ProgressViewState.from(this))
                    .apply { progress = value }
                return
            }
            seekBar?.progress = value
            slider?.let { slider ->
                slider.value = value.toFloat().coerceIn(slider.valueFrom, slider.valueTo)
            }
            if (style == ProgressBarStyle.Flat) invalidate()
        }
        get() = seekBar?.progress ?: slider?.value?.toInt() ?: detachedState?.progress ?: 0

    init {
        context.withStyledAttributes(attrs, R.styleable.MusicSlider) {
            thumbHeight = getDimensionPixelSize(R.styleable.MusicSlider_musicSliderThumbHeight, -1)
            trackHeight = getDimensionPixelSize(R.styleable.MusicSlider_musicSliderTrackHeight, -1)
            style = if (getBoolean(R.styleable.MusicSlider_squigglyStyle, false)) {
                ProgressBarStyle.Squiggly
            } else {
                Preferences.progressBarStyle
            }
            inflateSliderView(
                style = style,
                previousState = ProgressViewState.from(this)
            )
        }
    }

    // The SeekBar's default key increment is 1 unit, i.e. 1ms of song,
    // while the Material Slider steps by 1% of its range. Match the
    // Slider so keyboard/accessibility stepping moves the same amount
    // in Squiggly as in Default/Flat.
    private fun updateSeekBarKeyIncrement() {
        seekBar?.let {
            it.keyProgressIncrement = ((it.max - it.min) / 100).coerceAtLeast(1)
        }
    }

    override fun setEnabled(enabled: Boolean) {
        if (!enabled && isTrackingTouch) {
            // Disabling mid-drag stops touch delivery to the internal
            // view, so its onStopTrackingTouch would never fire and the
            // seek would be lost (and isTrackingTouch stuck on).
            onTrackingStopped()
        }
        super.setEnabled(enabled)
        // Propagate to the internal view (a freshly inflated one picks
        // the state up in inflateSliderView); Flat dims in drawFlatTrack
        // and Squiggly dims via its drawable state + thumb alpha.
        internalView?.isEnabled = enabled
        seekBar?.thumb?.alpha = if (enabled) 255 else DISABLED_ALPHA_INT
        if (style == ProgressBarStyle.Flat) invalidate()
    }

    override fun setContentDescription(contentDescription: CharSequence?) {
        sliderLabel = contentDescription
        // The internal Slider/SeekBar is the accessibility node TalkBack
        // lands on, so the label has to live there, not on this wrapper.
        internalView?.contentDescription = sliderLabel ?: contentDescription
            ?: context.getString(R.string.playback_progress)
        updateSeekBarKeyIncrement()
    }

    override fun getContentDescription(): CharSequence? =
        sliderLabel ?: super.getContentDescription()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (internalView == null) {
            val state = detachedState
            detachedState = null
            inflateSliderView(style, state)
        }
        if (style == ProgressBarStyle.Flat) {
            applyFlatTransparency()
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (style == ProgressBarStyle.Flat) invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (isTrackingTouch) {
            // Detaching mid-drag (panel collapse, fragment removal)
            // cancels the touch without onStopTrackingTouch, so commit
            // the dragged position now, while the internal view and its
            // value are still readable, instead of losing the seek.
            // Any pending style is applied as the re-attach style below
            // rather than by swapping views while detached.
            isTrackingTouch = false
            lastCommittedValue = value
            listener?.onStopTrackingTouch(this)
        }
        // A style change requested mid-drag will never get its
        // onStopTrackingTouch now; remember it as the style to
        // inflate on re-attach instead of leaving it pending to
        // fire unexpectedly after some later drag.
        val styleOnReattach = pendingStyle
        // Capture the state before swapping the style: currentColor is
        // read according to the current style, so swapping first would
        // read the pending style's colour source from the still-inflated
        // old view (e.g. Flat's transparent Slider tints when leaving
        // Flat, or a stale flatColor when entering it) and lose the
        // actual colour.
        detachedState = detachInternalView()
        if (styleOnReattach != null) {
            style = styleOnReattach
        }
    }

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun setProgressBarStyle(style: ProgressBarStyle) {
        if (style == this.style) {
            pendingStyle = null
            return
        }
        if (isTrackingTouch) {
            // Defer until the drag ends; swapping now would orphan the
            // touch and leave isTrackingTouch stuck on.
            pendingStyle = style
            return
        }
        pendingStyle = null
        val previousState = detachInternalView()
        detachedState = null
        inflateSliderView(style, previousState)
    }

    private fun detachInternalView(): ProgressViewState {
        if (internalView == null) {
            return detachedState ?: ProgressViewState.from(this)
        }
        val state = ProgressViewState.from(this)
        isTrackingTouch = false
        pendingStyle = null
        removeAllViews()
        slider?.clearOnChangeListeners()
        slider?.clearOnSliderTouchListeners()
        seekBar?.setOnSeekBarChangeListener(null)
        internalView = null
        return state
    }

    private fun inflateSliderView(style: ProgressBarStyle, previousState: ProgressViewState?) {
        this.style = style
        val layoutRes = when (style) {
            ProgressBarStyle.Squiggly -> R.layout.music_squiggly_slider
            ProgressBarStyle.Flat -> R.layout.music_flat_progress_slider
            ProgressBarStyle.Default -> R.layout.music_progress_slider
        }
        internalView = LayoutInflater.from(context).inflate(layoutRes, this, false)
        // No touch dot while sliding, in any style: the Slider draws a
        // halo/ripple circle around the thumb on touch (haloRadius 0dp in
        // the layout alone still showed it, as the circle comes from the
        // Slider's ripple background), and the squiggly SeekBar's style
        // background ripples the same way. Remove the background and make
        // the halo transparent with zero radius so nothing is drawn.
        slider?.let {
            it.haloRadius = 0
            it.haloTintList = TRANSPARENT_TINT
            it.background = null
        }
        seekBar?.background = null
        if (style != ProgressBarStyle.Squiggly) {
            // Default and flat both take the player layout's thumb/track sizes
            // so flat is as thick as default; flat keeps its gap + end dot.
            (internalView as? Slider)?.let {
                if (thumbHeight != -1) {
                    it.thumbHeight = thumbHeight
                }
                if (trackHeight != -1) {
                    it.trackHeight = trackHeight
                }
                if (style == ProgressBarStyle.Flat) {
                    // Fully rounded ends facing the gap, sized from the
                    // effective track height (layout override or theme
                    // default, exactly as Default gets it).
                    it.trackCornerSize = it.trackHeight / 2
                    it.trackInsideCornerSize = it.trackHeight / 2
                    flatFullGapSize = it.thumbTrackGapSize * 2
                    // Always recapture from the freshly inflated Slider
                    // (current theme) instead of keeping the first-ever
                    // colours; a restored previous colour below still
                    // overwrites flatColor when there is one.
                    flatColor = it.trackActiveTintList?.defaultColor
                        ?: Color.TRANSPARENT
                    applyFlatTransparency()
                }
            }
        } else {
            // Match the default bar exactly, like Flat does by inheriting:
            // read the effective track/thumb sizes Default would get in
            // this layout (layout override, else the Material theme
            // default) instead of hardcoding 24dp/36dp, which made
            // Squiggly thicker than Default in non-expressive layouts.
            val reference = Slider(context)
            val trackPx = (if (trackHeight != -1) trackHeight else reference.trackHeight)
                .toFloat()
            val thumbHeightPx = if (thumbHeight != -1) thumbHeight else reference.thumbHeight
            (seekBar?.progressDrawable as? SquigglyProgress)?.let { squiggly ->
                // Total wave height = stroke + 2 * amplitude, and the
                // drawable multiplies amplitude by 1.2 (waveSign), so
                // 0.40 + 2 * 1.2 * 0.25 = 1.00 * track height exactly.
                squiggly.strokeWidth = trackPx * 0.40f
                squiggly.lineAmplitude = trackPx * 0.25f
                squiggly.waveLength = trackPx * 1.4f
            }
            // Thumb at exactly Default's thumb size (width from theme,
            // height from layout override or theme).
            seekBar?.thumb = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = reference.thumbWidth / 2f
                setColor(Color.BLACK)
                setSize(reference.thumbWidth, thumbHeightPx)
            }
        }
        if (previousState != null) {
            this.valueFrom = previousState.min
            this.valueTo = previousState.max
            this.value = previousState.progress
            if (previousState.currentColor != Color.TRANSPARENT) {
                this.currentColor = previousState.currentColor
            }
            squigglyAnimate = previousState.squigglyAnimate
        }
        // Snap, don't transition: a freshly inflated SquigglyProgress
        // defaults to a full-height wave, so restoring a paused state
        // through the animate setter would play the 550ms flatten
        // animation on panel reopen / style switch. Play/pause changes
        // still go through animateSquigglyProgress and transition.
        (seekBar?.progressDrawable as? SquigglyProgress)
            ?.setAnimateImmediately(squigglyAnimate && !isReduceMotionEnabled())
        // The internal view is the focusable/accessibility node: give it
        // this wrapper's enabled state and label (a layout-provided
        // contentDescription wins over the default), so TalkBack
        // announces what the slider is, not just a percentage.
        internalView?.isEnabled = isEnabled
        internalView?.contentDescription = contentDescription
            ?: context.getString(R.string.playback_progress)
        seekBar?.thumb?.alpha = if (isEnabled) 255 else DISABLED_ALPHA_INT
        addView(internalView)
        setupInternalListener()
        if (previousState?.hadFocus == true && isEnabled) {
            // Removing the old internal view dropped input focus (style
            // switch, detach/re-attach); hand it to the replacement.
            internalView?.requestFocus()
        }
        if (previousState?.hadAccessibilityFocus == true) {
            internalView?.post {
                internalView?.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
                    null
                )
            }
        }
        if (style == ProgressBarStyle.Flat) invalidate()
    }

    /**
     * Keep the internal Slider invisible in Flat style: the track and its
     * end dot are drawn by [drawFlatTrack], the dot under the active
     * segment so the bar merges over it at the end.
     */
    private fun applyFlatTransparency() {
        slider?.let {
            it.thumbTintList = TRANSPARENT_TINT
            it.trackActiveTintList = TRANSPARENT_TINT
            it.trackInactiveTintList = TRANSPARENT_TINT
            // The end dot is redrawn under the active segment by
            // drawFlatTrack; hide the Slider's own so there is never a
            // double/ghost dot.
            it.tickActiveTintList = TRANSPARENT_TINT
            it.tickInactiveTintList = TRANSPARENT_TINT
        }
    }

    // flatColor at the given opacity, multiplying its own alpha instead
    // of replacing it, so a translucent/transparent song colour stays
    // translucent instead of the inactive track reappearing at 10%.
    private fun flatColorWithAlpha(alphaFraction: Float): Int =
        flatColor.withAlpha(alphaFraction * Color.alpha(flatColor) / 255f)

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (style == ProgressBarStyle.Flat) {
            drawFlatTrack(canvas)
        }
    }

    /**
     * Draw the Flat track exactly like a Material 3 LinearProgressIndicator,
     * which the Slider's own track cannot reproduce at this thickness:
     *
     * - The active segment is anchored to the start edge and grows from
     *   it: nothing at 0%, then a round head whose diameter grows with
     *   progress until it reaches the full track height (never a thin
     *   vertical pill, a full circle already sitting there at 0%, or the
     *   detached half-circle the Slider drew, whose thumb travel is
     *   inset by half the track height), and only then elongates into
     *   a bar.
     * - The gap between the segments is centred on the progress point and
     *   tapers to 0 over the first/last three track-heights of travel, so
     *   the bar starts flush and merges into the end instead of stopping
     *   one gap short of the dot.
     * - At 100% the active segment spans the full track width and merges
     *   over the end dot, with no inactive cap left peeking out; the
     *   inactive segment also fades out over the last track-height so
     *   its cap cannot show beside the active cap. The end dot is drawn
     *   before (under) the active segment, so it goes under the line
     *   and merges into it as the bar reaches the end, instead of
     *   staying visible on top of the finished bar.
     *
     * Bounds come from the Slider's own track geometry
     * (trackSidePadding/trackWidth/trackCornerSize), so the Flat track
     * occupies exactly the same extent as the Default track.
     */
    private fun drawFlatTrack(canvas: Canvas) {
        val slider = slider ?: return
        val trackHeight = slider.trackHeight.toFloat()
        if (trackHeight <= 0f || slider.trackWidth <= 0) return
        val range = slider.valueTo - slider.valueFrom
        if (range <= 0f) return
        val fraction = ((slider.value - slider.valueFrom) / range).coerceIn(0f, 1f)
        val corner = slider.trackCornerSize.toFloat()
        val left = slider.left + slider.trackSidePadding - corner
        val right = slider.left + slider.trackSidePadding + slider.trackWidth + corner
        val width = right - left
        if (width <= 0f) return
        val centerY = slider.top + slider.height / 2f
        val top = centerY - trackHeight / 2f
        val bottom = centerY + trackHeight / 2f
        val dotRadius = slider.trackStopIndicatorSize / 2f

        if (layoutDirection == LAYOUT_DIRECTION_RTL) {
            // Mirror the whole track so the active segment anchors to the
            // right (start) edge instead of the left.
            canvas.save()
            canvas.scale(-1f, 1f, (left + right) / 2f, 0f)
            drawFlatTrackLtr(
                canvas, fraction, left, right, top, bottom, trackHeight, corner, dotRadius
            )
            canvas.restore()
            return
        }
        drawFlatTrackLtr(
            canvas, fraction, left, right, top, bottom, trackHeight, corner, dotRadius
        )
    }

    private fun drawFlatTrackLtr(
        canvas: Canvas,
        fraction: Float,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        trackHeight: Float,
        corner: Float,
        dotRadius: Float
    ) {
        val width = right - left
        val progressX = left + fraction * width
        val taperDistance = trackHeight * 3f
        val distanceToEnd = minOf(progressX - left, right - progressX)
        val gap = flatFullGapSize *
            (distanceToEnd / taperDistance).coerceIn(0f, 1f)
        // No minimum active width: at 0% there is no head at all, and
        // the round head (drawn below) grows gradually as progress
        // moves forward, instead of a full circle already sitting at
        // the start. The inactive segment starts after the head plus
        // the gap, so the two never overlap and the gap opens up
        // gradually behind the growing head.
        val activeEnd = (progressX - gap / 2f).coerceIn(left, right)
        val inactiveStart = maxOf(progressX + gap / 2f, activeEnd + gap)

        // The internal Slider is transparent in this style, so its own
        // disabled dimming never shows; dim the drawn track instead.
        val stateAlpha = if (isEnabled) 1f else DISABLED_ALPHA
        // Inactive segment, fading out over the last track-height so no
        // dark cap remains beside/behind the active segment at the end.
        if (inactiveStart < right) {
            val fade = ((right - progressX) / trackHeight).coerceIn(0f, 1f)
            flatPaint.color = flatColorWithAlpha(0.1f * fade * stateAlpha)
            drawFlatSegment(canvas, inactiveStart, right, top, bottom, trackHeight)
        }
        // End dot, drawn after the inactive segment but before (under)
        // the active segment (centre one corner size in from the end
        // edge, exactly where the Slider drew it), so it is visible on
        // the inactive track, then goes under the line and merges into
        // it as the active bar reaches the end. It uses the song colour
        // itself, following colour changes like the active segment.
        if (dotRadius > 0f) {
            flatPaint.color = flatColorWithAlpha(stateAlpha)
            canvas.drawCircle(
                right - corner,
                (top + bottom) / 2f,
                dotRadius,
                flatPaint
            )
        }
        // Active segment, anchored to the start edge. While it is
        // narrower than the track height it is a round head whose
        // diameter equals its width, growing gradually from nothing at
        // 0% to a full circle; from there it elongates into a bar.
        // Drawn last, so at the end it covers/merges over the dot.
        if (activeEnd > left) {
            flatPaint.color = flatColorWithAlpha(stateAlpha)
            val activeWidth = activeEnd - left
            if (activeWidth < trackHeight) {
                canvas.drawCircle(
                    left + activeWidth / 2f,
                    (top + bottom) / 2f,
                    activeWidth / 2f,
                    flatPaint
                )
            } else {
                drawFlatSegment(canvas, left, activeEnd, top, bottom, trackHeight)
            }
        }
    }

    private fun drawFlatSegment(
        canvas: Canvas,
        start: Float,
        end: Float,
        top: Float,
        bottom: Float,
        trackHeight: Float
    ) {
        // Cap the radius at half the segment width: wider segments are
        // pills with fully rounded ends, never a half-circle with a
        // clipped side. (Narrower than the track height is drawn as a
        // growing round head by the caller, not here.)
        val radius = minOf(trackHeight / 2f, (end - start) / 2f)
        flatRect.set(start, top, end, bottom)
        canvas.drawRoundRect(flatRect, radius, radius, flatPaint)
    }

    private fun setupInternalListener() {
        seekBar?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(
                seekBar: SeekBar?,
                progress: Int,
                fromUser: Boolean
            ) {
                listener?.onProgressChanged(this@MusicSlider, progress, fromUser)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isTrackingTouch = true
                listener?.onStartTrackingTouch(this@MusicSlider)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                onTrackingStopped()
            }
        })
        slider?.addOnChangeListener { slider, value, fromUser ->
            if (style == ProgressBarStyle.Flat) invalidate()
            listener?.onProgressChanged(this, value.toInt(), fromUser)
            if (!fromUser && value.toInt() != lastCommittedValue) {
                // Playback moved on from the last committed seek, so a
                // later keyboard step landing on that same value is a
                // real seek again, not the duplicate guarded against
                // below.
                lastCommittedValue = null
            }
            if (fromUser && !isTrackingTouch) {
                // Keyboard and TalkBack scroll changes fire no
                // onStopTrackingTouch on the Material Slider (unlike
                // SeekBar), so the seek would never commit. Post the
                // commit: if this was actually the first change of a
                // touch, tracking will have started by the time it runs
                // (or the touch commit will already have covered this
                // exact value), and it is skipped.
                val changedValue = value.toInt()
                post {
                    if (!isTrackingTouch && lastCommittedValue != changedValue) {
                        lastCommittedValue = changedValue
                        listener?.onStopTrackingTouch(this)
                    }
                }
            }
        }
        slider?.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                isTrackingTouch = true
                listener?.onStartTrackingTouch(this@MusicSlider)
            }

            override fun onStopTrackingTouch(slider: Slider) {
                onTrackingStopped()
            }
        })
    }

    private fun onTrackingStopped() {
        isTrackingTouch = false
        lastCommittedValue = value
        // Seek first, while the dragged view/value are still current,
        // then apply any style change requested mid-drag.
        listener?.onStopTrackingTouch(this)
        if (style == ProgressBarStyle.Flat) invalidate()
        pendingStyle?.let { style ->
            pendingStyle = null
            setProgressBarStyle(style)
        }
    }

    interface Listener {
        fun onProgressChanged(slider: MusicSlider, progress: Int, fromUser: Boolean)
        fun onStartTrackingTouch(slider: MusicSlider)
        fun onStopTrackingTouch(slider: MusicSlider)
    }

    private class ProgressViewState(
        var max: Int,
        var min: Int,
        var progress: Int,
        var currentColor: Int = Color.TRANSPARENT,
        var squigglyAnimate: Boolean = false,
        var hadFocus: Boolean = false,
        var hadAccessibilityFocus: Boolean = false
    ) {
        companion object {
            fun from(slider: MusicSlider) = ProgressViewState(
                max = slider.valueTo,
                min = slider.valueFrom,
                progress = slider.value,
                currentColor = slider.currentColor,
                squigglyAnimate = slider.squigglyAnimate,
                hadFocus = slider.internalView?.hasFocus() == true,
                hadAccessibilityFocus =
                    slider.internalView?.isAccessibilityFocused == true
            )

            fun from(a: TypedArray) = ProgressViewState(
                max = a.getInt(R.styleable.MusicSlider_android_max, 100),
                min = a.getInt(R.styleable.MusicSlider_android_min, 0),
                progress = a.getInt(R.styleable.MusicSlider_android_progress, 0)
            )
        }
    }

    private companion object {
        // Shared instead of allocating a new list on every inflate/attach.
        val TRANSPARENT_TINT: ColorStateList =
            ColorStateList.valueOf(Color.TRANSPARENT)

        // Material disabled-state opacity, for the Flat track and the
        // Squiggly thumb (the Default Slider dims itself).
        const val DISABLED_ALPHA = 0.38f
        const val DISABLED_ALPHA_INT = 97 // 0.38 * 255
    }
}
