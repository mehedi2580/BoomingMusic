package com.mardous.booming.ui.component.compose

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.abs
import kotlin.math.sin

private const val EQ_TWO_PI = (2.0 * Math.PI).toFloat()

// Frozen phase used when animations are disabled system-wide:
// varied static bar heights still read as "playing" without
// any motion.
private const val EQ_REDUCED_MOTION_PHASE = 1.2f

@Composable
fun AnimatedEqBars(
    color: Color,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barCount: Int = 3,
    barWidth: Dp = 4.dp,
    gap: Dp = 3.dp,
    minHeightFraction: Float = 0.10f,
    maxHeightFraction: Float = 0.95f,
    basePeriodMillis: Int = 1800
) {
    val density = LocalDensity.current
    val barWidthPx = with(density) { barWidth.toPx() }
    val gapPx = with(density) { gap.toPx() }

    val context = LocalContext.current
    // Animator duration scale 0 = animations off (reduced
    // motion): never run the frame clock, snap the activity
    // settle instead of tweening it.
    val reducedMotion = remember(context) {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        } catch (t: Throwable) {
            false
        }
    }

    // Pause the clock while the screen is covered/backgrounded
    // (lifecycle below STARTED): the phase simply stops where
    // it is and resumes from there when visible again.
    val lifecycleOwner = LocalLifecycleOwner.current
    var isStarted by remember(lifecycleOwner) {
        mutableStateOf(
            lifecycleOwner.lifecycle.currentState
                .isAtLeast(Lifecycle.State.STARTED)
        )
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isStarted = lifecycleOwner.lifecycle.currentState
                .isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        isStarted = lifecycleOwner.lifecycle.currentState
            .isAtLeast(Lifecycle.State.STARTED)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // The phase clock only runs while actually playing and
    // visible. Paused/buffering settles to all-small bars via
    // the activity tween below and then nothing invalidates
    // the canvas: no infinite redraw while paused. The old
    // rememberInfiniteTransition redrew every frame forever,
    // playing or not, covered or not.
    val phase = remember { Animatable(0f) }
    val phaseDirection = remember { intArrayOf(1) }
    LaunchedEffect(isPlaying, isStarted, reducedMotion) {
        if (reducedMotion) {
            phase.snapTo(EQ_REDUCED_MOTION_PHASE)
            return@LaunchedEffect
        }
        if (!isPlaying || !isStarted) return@LaunchedEffect
        while (true) {
            val target = if (phaseDirection[0] > 0) EQ_TWO_PI else 0f
            val remaining = abs(target - phase.value) / EQ_TWO_PI
            if (remaining > 0.001f) {
                phase.animateTo(
                    targetValue = target,
                    animationSpec = tween(
                        durationMillis = (basePeriodMillis * remaining)
                            .toInt().coerceAtLeast(1),
                        easing = LinearEasing
                    )
                )
            }
            phaseDirection[0] = -phaseDirection[0]
        }
    }

    val activityState = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            tween(220, easing = FastOutSlowInEasing)
        },
        label = "activity"
    )

    Canvas(
        modifier = modifier.clearAndSetSemantics { }
    ) {
        // Read in the draw phase only: a running clock
        // invalidates drawing, never recomposition.
        val t = phase.value
        val activity = activityState.value
        val h = size.height
        val totalWidth = barCount * barWidthPx + (barCount - 1) * gapPx

        var x = (size.width - totalWidth) / 2f

        repeat(barCount) { i ->
            val phaseOffset = t * (1f + i * 0.35f) + i * 0.8f
            val wave = (sin(phaseOffset) + 1f) * 0.5f
            val shaped = wave * wave

            val frac = minHeightFraction + (maxHeightFraction - minHeightFraction) *
                    shaped * activity + minHeightFraction * (1f - activity)

            val barH = h * frac
            val y = (h - barH) / 2f

            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidthPx, barH),
                cornerRadius = CornerRadius(barWidthPx / 2f)
            )

            x += barWidthPx + gapPx
        }
    }
}
