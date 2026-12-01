package com.example.ui.voice

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.example.core.state.OrbState
import com.example.ui.theme.NovaThemeDefaults
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Lifecycle-aware, lightweight acoustic frequency visualizer.
 * - Directly tracks real microphone [rmsLevel] during [OrbState.LISTENING].
 * - Pauses frame updates automatically whenever the screen is not visible ([isScreenVisible] == false)
 *   or when idle with ambient animation disabled.
 */
@Composable
fun NovaAudioVisualizer(
    orbState: OrbState,
    rmsLevel: Float,
    isScreenVisible: Boolean,
    ambientEnabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val novaColors = NovaThemeDefaults.colors
    val errorColor = MaterialTheme.colorScheme.error

    val normalizedRms = rmsLevel.coerceIn(0f, 1f)
    val smoothRms by animateFloatAsState(
        targetValue = if (orbState == OrbState.LISTENING) normalizedRms else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f),
        label = "visualizer_smooth_rms"
    )

    val shouldAnimatePhase = isScreenVisible && when (orbState) {
        OrbState.LISTENING -> smoothRms > 0.015f || ambientEnabled
        OrbState.THINKING, OrbState.SPEAKING, OrbState.EXECUTING -> true
        OrbState.CONFIRMING -> ambientEnabled
        OrbState.IDLE, OrbState.ERROR -> false
    }

    var phase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(shouldAnimatePhase, orbState) {
        if (!shouldAnimatePhase) return@LaunchedEffect
        var lastFrameNanos = 0L
        val speedRadPerSec = when (orbState) {
            OrbState.LISTENING -> 5.2f
            OrbState.SPEAKING -> 6.0f
            OrbState.EXECUTING -> 6.6f
            OrbState.THINKING -> 3.8f
            OrbState.CONFIRMING -> 2.4f
            else -> 1.8f
        }
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastFrameNanos != 0L) {
                    val dt = ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    phase = (phase + dt * speedRadPerSec) % (2f * PI.toFloat())
                }
                lastFrameNanos = frameNanos
            }
        }
    }

    val targetEnergy by animateFloatAsState(
        targetValue = when (orbState) {
            OrbState.IDLE -> 0.05f
            // Genuine RMS reactivity: rests softly when silent, expands with actual voice amplitude
            OrbState.LISTENING -> 0.10f + smoothRms * 0.90f
            OrbState.THINKING -> 0.34f
            OrbState.SPEAKING -> 0.74f
            OrbState.EXECUTING -> 0.62f
            OrbState.CONFIRMING -> 0.24f
            OrbState.ERROR -> 0.08f
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 280f),
        label = "visualizer_energy"
    )

    Canvas(modifier = modifier) {
        val barCount = 27
        val centerIndex = (barCount - 1) / 2f
        val slotWidth = size.width / barCount
        val barWidth = (slotWidth * 0.42f).coerceIn(2.5f, 6.5f)
        val centerY = size.height / 2f

        val gradientColors: List<Color> = when (orbState) {
            OrbState.ERROR -> listOf(
                errorColor.copy(alpha = 0.35f),
                errorColor.copy(alpha = 0.85f),
                errorColor.copy(alpha = 0.35f)
            )
            OrbState.EXECUTING -> listOf(
                novaColors.neonCyan.copy(alpha = 0.45f),
                novaColors.statusOnline,
                novaColors.neonCyan.copy(alpha = 0.45f)
            )
            OrbState.CONFIRMING -> listOf(
                novaColors.statusWarning.copy(alpha = 0.40f),
                novaColors.statusWarning,
                novaColors.statusWarning.copy(alpha = 0.40f)
            )
            OrbState.THINKING -> listOf(
                novaColors.electricPurple.copy(alpha = 0.35f),
                novaColors.electricLavender,
                novaColors.neonCyan.copy(alpha = 0.75f),
                novaColors.electricPurple.copy(alpha = 0.35f)
            )
            OrbState.SPEAKING -> listOf(
                novaColors.neonCyan.copy(alpha = 0.45f),
                novaColors.electricLavender,
                novaColors.neonCyan,
                novaColors.neonCyan.copy(alpha = 0.45f)
            )
            OrbState.LISTENING -> listOf(
                novaColors.neonCyan.copy(alpha = 0.40f),
                novaColors.statusOnline,
                novaColors.neonCyan,
                novaColors.neonCyan.copy(alpha = 0.40f)
            )
            OrbState.IDLE -> listOf(
                novaColors.neonCyan.copy(alpha = 0.24f),
                novaColors.electricPurple.copy(alpha = 0.32f),
                novaColors.neonCyan.copy(alpha = 0.24f)
            )
        }

        val brush = Brush.horizontalGradient(colors = gradientColors)

        for (i in 0 until barCount) {
            val distanceNorm = abs(i - centerIndex) / centerIndex
            val bellEnvelope = sin(((1f - distanceNorm) * PI / 2.0)).toFloat().coerceIn(0.08f, 1f)
            val harmonic = if (orbState == OrbState.IDLE || orbState == OrbState.ERROR) {
                0.35f
            } else {
                val primary = abs(sin((phase + distanceNorm * 4.4f).toDouble()).toFloat())
                val secondary = abs(sin((phase * 1.45f - distanceNorm * 2.8f).toDouble()).toFloat())
                0.32f + 0.68f * (primary * 0.65f + secondary * 0.35f)
            }

            val barHeight = (size.height * (0.12f + targetEnergy * bellEnvelope * harmonic * 0.88f))
                .coerceIn(barWidth, size.height)

            val left = i * slotWidth + (slotWidth - barWidth) / 2f
            drawRoundRect(
                brush = brush,
                topLeft = Offset(left, centerY - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}
