package com.mardous.booming.ui.component.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.annotation.ColorInt
import kotlin.math.PI
import kotlin.math.sin

/**
 * Small animated equalizer bars shown on the currently playing song row.
 * Playing: bars animate. Paused: animation freezes in place (bars stay
 * visible). Hidden rows never animate: the animator only runs while the
 * view is attached, visible and [isAnimating] is true.
 */
class PlayingEqBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // Vibrant Azure Blue (#0077F5); bind overrides this with
        // the resolved highlight color before the row is drawn.
        color = 0xFF0077F5.toInt()
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    private var phase = 0f
    private var animator: ValueAnimator? = null

    var isAnimating: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            updateAnimator()
        }

    fun setBarsColor(@ColorInt color: Int) {
        if (paint.color != color) {
            paint.color = color
            invalidate()
        }
    }

    private fun updateAnimator() {
        if (isAnimating && isAttachedToWindow && visibility == VISIBLE) {
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, (2 * PI).toFloat()).apply {
                    duration = 900L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        phase = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        } else {
            // Freeze in place: keep the last phase so paused bars hold
            // their heights instead of snapping to a flat line.
            animator?.cancel()
            animator = null
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimator()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            animator?.cancel()
            animator = null
        } else {
            updateAnimator()
        }
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        updateAnimator()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val barCount = 4
        val gap = width * 0.09f
        val barWidth = (width - gap * (barCount - 1)) / barCount
        if (barWidth <= 0f || height <= 0) return
        val radius = barWidth / 2f
        for (i in 0 until barCount) {
            // Same frequency per bar (phase offset only) so the
            // 0..2pi loop repeats seamlessly without a snap.
            val wave = (sin(phase + i * 1.1f) + 1f) / 2f
            val fraction = 0.25f + 0.75f * wave * wave
            val barHeight = height * fraction
            val left = i * (barWidth + gap)
            val top = (height - barHeight) / 2f
            rect.set(left, top, left + barWidth, top + barHeight)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }
}
