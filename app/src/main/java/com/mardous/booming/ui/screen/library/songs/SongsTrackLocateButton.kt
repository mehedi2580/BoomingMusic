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

package com.mardous.booming.ui.screen.library.songs

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.mardous.booming.R
import com.mardous.booming.extensions.dp
import com.mardous.booming.extensions.resolveColor

/**
 * Songs screen's own floating "scroll to the currently playing
 * song" button: a circular frosted-glass container with the
 * sharp target icon on top. Kept in this screen's code, like
 * the Queue keeps its own copy of the same button.
 *
 * On Android 12+ the circle shows a real backdrop blur: the
 * song list behind the button is recorded into a [RenderNode]
 * and drawn back through a blur [RenderEffect], clipped to the
 * circle. Only the background is blurred; the icon is a child
 * view drawn afterwards, so it stays sharp. Below Android 12
 * (or without hardware acceleration) the background falls back
 * to the semi-transparent dark glass drawable.
 */
class SongsTrackLocateButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val iconView = ImageView(context).apply {
        setImageResource(R.drawable.ic_track_locate)
        scaleType = ImageView.ScaleType.CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** The list whose content shows through the blurred circle. */
    var backdropSource: View? = null
        set(value) {
            field = value
            updateBackground()
            invalidate()
        }

    /** Backdrop blur radius in pixels; 0 disables the blur. */
    var blurRadiusPx: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                updateBackground()
                invalidate()
            }
        }

    /**
     * While the button is sliding out, keep drawing the last
     * recorded backdrop instead of re-recording the whole list
     * on every animation frame. Re-recording during the exit
     * (on top of the song change that triggered it) is what
     * made the hide stutter; Queue's exiting button likewise
     * keeps its last backdrop. Cleared when the button shows
     * again, so the blur follows the list while it is up.
     */
    var backdropFrozen: Boolean = false

    // The song list and its rows are transparent, so the
    // recorded backdrop must start from the theme's opaque
    // surface color (as Queue's sheet background does);
    // otherwise the blurred layer stays see-through and the
    // sharp list shows through it. Resolved once: a theme
    // change recreates the activity. The `or Color.BLACK`
    // forces full opacity while keeping the resolved RGB.
    private val backdropBackgroundColor: Int = context.resolveColor(
        com.google.android.material.R.attr.colorSurface, Color.BLACK
    ) or Color.BLACK
    private val circlePath = Path()
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        alpha = 77 // 30% dark glass tint over the blur, as Queue
    }
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        alpha = 102 // 40% dark glass without blur, as Queue
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f.dp(resources).toFloat()
        color = Color.WHITE
        alpha = 56 // #38FFFFFF, same as the fallback drawable
    }
    // RenderNode is API 29+; only touched behind the
    // Android 12+ blur guard below.
    @SuppressLint("NewApi")
    private var backdropNode: RenderNode? = null
    @SuppressLint("NewApi")
    private var cachedBlurEffect: RenderEffect? = null
    private var cachedBlurRadius = -1f
    private val sourceLocation = IntArray(2)
    private val buttonLocation = IntArray(2)

    init {
        contentDescription = context.getString(R.string.go_to_current_track)
        isClickable = true
        isFocusable = true
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        // Bounded ripple clipped to the circle by clipToOutline
        // above, matching Queue's clickable indication.
        val rippleAttrs = context.obtainStyledAttributes(
            intArrayOf(android.R.attr.selectableItemBackground)
        )
        foreground = rippleAttrs.getDrawable(0)
        rippleAttrs.recycle()
        addView(
            iconView,
            LayoutParams(24.dp(resources), 24.dp(resources)).apply {
                gravity = android.view.Gravity.CENTER
            }
        )
        updateBackground()
    }

    private var appliedIconColor: Int? = null

    fun setIconColor(color: Int) {
        // Same color again (scheme emissions repeat it):
        // skip the filter + invalidate so nothing redraws.
        if (appliedIconColor == color) return
        appliedIconColor = color
        // SrcIn, like Compose Icon tint in Queue (the default
        // ImageView mode is SrcAtop, which tints edge pixels
        // slightly differently).
        iconView.setColorFilter(color, PorterDuff.Mode.SRC_IN)
    }

    private val blurSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            blurRadiusPx > 0f && backdropSource != null

    private fun updateBackground() {
        // With real blur the circle is painted in onDraw; the
        // glass drawable is only the pre-Android-12 fallback.
        background = if (blurSupported) {
            null
        } else {
            ContextCompat.getDrawable(context, R.drawable.bg_track_locate_glass)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        circlePath.reset()
        circlePath.addCircle(
            w / 2f, h / 2f, minOf(w, h) / 2f, Path.Direction.CW
        )
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
    }

    override fun onDraw(canvas: Canvas) {
        val blurred = blurSupported && canvas.isHardwareAccelerated &&
            drawBlurredBackdrop(canvas)
        if (!blurred && background == null) {
            // No blur (software canvas, or the list is not
            // laid out yet): Queue's 40% dark glass fallback
            // circle + border under the icon.
            canvas.drawPath(circlePath, fallbackPaint)
            val radius = minOf(width, height) / 2f - borderPaint.strokeWidth / 2f
            canvas.drawCircle(width / 2f, height / 2f, radius, borderPaint)
        }
        super.onDraw(canvas)
    }

    @SuppressLint("NewApi")
    private fun drawBlurredBackdrop(canvas: Canvas): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val source = backdropSource ?: return false
        if (source.width == 0 || source.height == 0 ||
            width == 0 || height == 0
        ) return false
        val node = backdropNode ?: RenderNode("songsTrackLocateBackdrop").also {
            backdropNode = it
        }
        // Record only a button-sized node, with a blur margin on
        // every side so the blur can sample real content past the
        // circle's edge instead of fading. Translating the source
        // into the node (instead of recording the full list and
        // clipping a slice out of it) is what makes the blurred
        // content actually reach the screen.
        val margin = blurRadiusPx * 3f
        val nodeWidth = kotlin.math.ceil(width + margin * 2f).toInt()
        val nodeHeight = kotlin.math.ceil(height + margin * 2f).toInt()
        // Frozen exit: reuse the last recording as long as it
        // still matches the size this radius needs. The node
        // was recorded at the button's resting position, and
        // the exit translation carries it with the button.
        val reuseRecording = backdropFrozen && node.hasDisplayList() &&
            node.width == nodeWidth && node.height == nodeHeight
        if (!reuseRecording) {
            // Where this button sits over the list, so the
            // recorded list lines up with what is actually
            // behind the circle. Only needed when recording;
            // the frozen exit reuses the last recording and
            // pays no per-frame lookup at all.
            source.getLocationOnScreen(sourceLocation)
            getLocationOnScreen(buttonLocation)
            val offsetX = (buttonLocation[0] - sourceLocation[0]).toFloat()
            val offsetY = (buttonLocation[1] - sourceLocation[1]).toFloat()
            node.setPosition(0, 0, nodeWidth, nodeHeight)
            val recording = node.beginRecording()
            try {
                // Opaque surface first, so the blurred circle
                // hides the sharp list behind it like Queue's
                // does.
                recording.drawColor(backdropBackgroundColor)
                recording.translate(-(offsetX - margin), -(offsetY - margin))
                source.draw(recording)
            } finally {
                node.endRecording()
            }
        }
        if (cachedBlurEffect == null || cachedBlurRadius != blurRadiusPx) {
            cachedBlurRadius = blurRadiusPx
            cachedBlurEffect = RenderEffect.createBlurEffect(
                blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP
            )
        }
        node.setRenderEffect(cachedBlurEffect)

        val save = canvas.save()
        canvas.clipPath(circlePath)
        canvas.translate(-margin, -margin)
        canvas.drawRenderNode(node)
        canvas.restoreToCount(save)

        // Dark glass tint + border over the blur, under the icon.
        canvas.drawPath(circlePath, tintPaint)
        val radius = minOf(width, height) / 2f - borderPaint.strokeWidth / 2f
        canvas.drawCircle(width / 2f, height / 2f, radius, borderPaint)
        return true
    }

    @SuppressLint("NewApi")
    override fun onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            backdropNode?.discardDisplayList()
        }
        backdropNode = null
        backdropFrozen = false
        super.onDetachedFromWindow()
    }
}
