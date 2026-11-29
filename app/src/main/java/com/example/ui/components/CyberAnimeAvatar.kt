package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import com.example.core.state.OrbState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Expressive 60fps Canvas-rendered Cyber/Anime AI Avatar that preserves NOVA AI's
 * obsidian & neon cyan/purple aesthetic while reacting dynamically to every voice state:
 * - Natural eye blinks, thinking gaze glance, attentive sparkle when listening
 * - Animated lip-sync mouth & cheek acoustic bars when speaking
 * - Swaying luminous cyber-hair silhouettes & holographic neural headset rings
 */
@Composable
internal fun CyberAnimeAvatarCanvas(
    orbState: OrbState,
    primaryGlow: Color,
    secondaryGlow: Color,
    timeSec: Float,
    smoothAudio: Float,
    ambientEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val hairBackPath = remember { Path() }
    val facePath = remember { Path() }
    val bangsPath = remember { Path() }
    val mouthPath = remember { Path() }

    Canvas(modifier = modifier.fillMaxSize()) {
        val minDim = size.minDimension
        val center = Offset(size.width / 2f, size.height / 2f)
        val hoverY = sin(timeSec * 2.1f) * minDim * 0.014f
        val headCenter = Offset(center.x, center.y + hoverY + minDim * 0.015f)
        val frameRadius = minDim * 0.43f

        // 1. Volumetric holographic aura
        if (ambientEnabled) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryGlow.copy(alpha = 0.30f),
                        secondaryGlow.copy(alpha = 0.14f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = minDim * 0.50f
                ),
                radius = minDim * 0.50f,
                center = center
            )
        }

        // 2. Rotating Jarvis-style holographic halo rings
        val rotDeg = (timeSec * if (orbState == OrbState.THINKING) 95f else 24f) % 360f
        rotate(degrees = rotDeg, pivot = center) {
            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(Color.Transparent, primaryGlow.copy(alpha = 0.85f), secondaryGlow, Color.Transparent),
                    center = center
                ),
                startAngle = 0f,
                sweepAngle = 210f,
                useCenter = false,
                topLeft = Offset(center.x - frameRadius * 1.07f, center.y - frameRadius * 1.07f),
                size = Size(frameRadius * 2.14f, frameRadius * 2.14f),
                style = Stroke(width = minDim * 0.013f, cap = StrokeCap.Round)
            )
        }
        rotate(degrees = -rotDeg * 0.7f, pivot = center) {
            for (tick in 0 until 12) {
                drawArc(
                    color = primaryGlow.copy(alpha = if (tick % 3 == 0) 0.55f else 0.22f),
                    startAngle = tick * 30f,
                    sweepAngle = 8f,
                    useCenter = false,
                    topLeft = Offset(center.x - frameRadius * 1.0f, center.y - frameRadius * 1.0f),
                    size = Size(frameRadius * 2.0f, frameRadius * 2.0f),
                    style = Stroke(width = minDim * 0.008f, cap = StrokeCap.Round)
                )
            }
        }

        // 3. Dark obsidian hologram medallion backing
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFF1A2342),
                    Color(0xFF0E1428),
                    Color(0xFF070A15)
                ),
                center = Offset(center.x, center.y - frameRadius * 0.2f),
                radius = frameRadius * 1.05f
            ),
            radius = frameRadius * 0.92f,
            center = center
        )

        // 4. Stylized Cyber-Anime Back Hair & Shoulders Silhouette (sways smoothly)
        val sway = sin(timeSec * 1.8f) * minDim * 0.015f
        val headR = minDim * 0.225f
        hairBackPath.reset()
        hairBackPath.moveTo(headCenter.x - headR * 1.28f, headCenter.y - headR * 0.22f)
        hairBackPath.quadraticTo(
            headCenter.x - headR * 1.38f + sway,
            headCenter.y + headR * 0.85f,
            headCenter.x - headR * 0.92f + sway * 1.4f,
            headCenter.y + headR * 1.42f
        )
        hairBackPath.quadraticTo(
            headCenter.x,
            headCenter.y + headR * 1.62f,
            headCenter.x + headR * 0.92f + sway * 1.4f,
            headCenter.y + headR * 1.42f
        )
        hairBackPath.quadraticTo(
            headCenter.x + headR * 1.38f + sway,
            headCenter.y + headR * 0.85f,
            headCenter.x + headR * 1.28f,
            headCenter.y - headR * 0.22f
        )
        hairBackPath.quadraticTo(
            headCenter.x,
            headCenter.y - headR * 1.55f,
            headCenter.x - headR * 1.28f,
            headCenter.y - headR * 0.22f
        )
        hairBackPath.close()

        drawPath(
            path = hairBackPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF222D54),
                    secondaryGlow.copy(alpha = 0.42f),
                    Color(0xFF10172D)
                )
            )
        )
        drawPath(
            path = hairBackPath,
            color = primaryGlow.copy(alpha = 0.45f),
            style = Stroke(width = minDim * 0.008f)
        )

        // 5. Cyber Headset Ear-Fins with audio-reactive equalizer glow
        val eqBoost = when (orbState) {
            OrbState.LISTENING -> 0.55f + smoothAudio * 0.45f
            OrbState.SPEAKING -> 0.65f + abs(sin(timeSec * 10f)) * 0.35f
            OrbState.THINKING -> 0.45f + abs(sin(timeSec * 5f)) * 0.30f
            else -> 0.25f
        }
        drawCyberEarFin(
            center = Offset(headCenter.x - headR * 1.12f, headCenter.y + headR * 0.02f),
            finW = headR * 0.30f,
            finH = headR * 0.72f,
            accent = primaryGlow,
            energy = eqBoost
        )
        drawCyberEarFin(
            center = Offset(headCenter.x + headR * 1.12f, headCenter.y + headR * 0.02f),
            finW = headR * 0.30f,
            finH = headR * 0.72f,
            accent = secondaryGlow,
            energy = eqBoost
        )

        // 6. Neck & Futuristic Collar Accent
        drawRoundRect(
            color = Color(0xFFDCDFF5),
            topLeft = Offset(headCenter.x - headR * 0.24f, headCenter.y + headR * 0.78f),
            size = Size(headR * 0.48f, headR * 0.44f),
            cornerRadius = CornerRadius(headR * 0.16f, headR * 0.16f)
        )
        drawArc(
            color = primaryGlow.copy(alpha = 0.85f),
            startAngle = 20f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(headCenter.x - headR * 0.72f, headCenter.y + headR * 0.92f),
            size = Size(headR * 1.44f, headR * 0.62f),
            style = Stroke(width = minDim * 0.012f, cap = StrokeCap.Round)
        )

        // 7. Anime Face Contour (porcelain cyber-lit skin tone)
        facePath.reset()
        facePath.moveTo(headCenter.x - headR * 0.88f, headCenter.y - headR * 0.24f)
        facePath.quadraticTo(
            headCenter.x - headR * 0.86f,
            headCenter.y + headR * 0.62f,
            headCenter.x,
            headCenter.y + headR * 0.96f
        )
        facePath.quadraticTo(
            headCenter.x + headR * 0.86f,
            headCenter.y + headR * 0.62f,
            headCenter.x + headR * 0.88f,
            headCenter.y - headR * 0.24f
        )
        facePath.quadraticTo(
            headCenter.x,
            headCenter.y - headR * 1.05f,
            headCenter.x - headR * 0.88f,
            headCenter.y - headR * 0.24f
        )
        facePath.close()

        drawPath(
            path = facePath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFFF6F7FF),
                    Color(0xFFE7ECFF),
                    Color(0xFFD6E0FA)
                )
            )
        )
        drawPath(
            path = facePath,
            color = primaryGlow.copy(alpha = 0.32f),
            style = Stroke(width = minDim * 0.006f)
        )

        // 8. Expressive Luminous Anime Eyes (natural blink + state-aware gaze & sparkle)
        val blinkCycle = timeSec % 4.2f
        val blinkFactor = when {
            orbState == OrbState.ERROR -> 0.35f
            blinkCycle in 3.92f..4.02f -> 1f - ((blinkCycle - 3.92f) / 0.10f)
            blinkCycle in 4.02f..4.12f -> (blinkCycle - 4.02f) / 0.10f
            else -> 1f
        }.coerceIn(0.08f, 1f)

        val gazeX = when (orbState) {
            OrbState.THINKING -> sin(timeSec * 2.2f) * headR * 0.08f
            OrbState.LISTENING -> 0f
            else -> sin(timeSec * 0.6f) * headR * 0.03f
        }
        val gazeY = when (orbState) {
            OrbState.THINKING -> -headR * 0.05f
            else -> 0f
        }

        val eyeY = headCenter.y + headR * 0.12f
        val eyeOffsetX = headR * 0.38f
        drawAnimeEye(
            center = Offset(headCenter.x - eyeOffsetX, eyeY),
            eyeW = headR * 0.34f,
            eyeH = headR * 0.30f * blinkFactor,
            gazeOffset = Offset(gazeX, gazeY),
            primaryGlow = primaryGlow,
            secondaryGlow = secondaryGlow,
            isListening = orbState == OrbState.LISTENING
        )
        drawAnimeEye(
            center = Offset(headCenter.x + eyeOffsetX, eyeY),
            eyeW = headR * 0.34f,
            eyeH = headR * 0.30f * blinkFactor,
            gazeOffset = Offset(gazeX, gazeY),
            primaryGlow = primaryGlow,
            secondaryGlow = secondaryGlow,
            isListening = orbState == OrbState.LISTENING
        )

        // Subtle cyber cheek holographic blush marks
        drawCircle(
            color = primaryGlow.copy(alpha = 0.24f),
            radius = headR * 0.11f,
            center = Offset(headCenter.x - headR * 0.54f, eyeY + headR * 0.26f)
        )
        drawCircle(
            color = primaryGlow.copy(alpha = 0.24f),
            radius = headR * 0.11f,
            center = Offset(headCenter.x + headR * 0.54f, eyeY + headR * 0.26f)
        )

        // 9. Reactive Lip-Sync / Expressive Mouth
        val mouthY = headCenter.y + headR * 0.58f
        mouthPath.reset()
        when (orbState) {
            OrbState.SPEAKING -> {
                val mouthOpen = headR * (0.08f + abs(sin(timeSec * 12.5f)) * 0.14f + smoothAudio * 0.08f)
                val mouthW = headR * 0.22f
                drawOval(
                    brush = Brush.verticalGradient(listOf(secondaryGlow.copy(alpha = 0.85f), primaryGlow)),
                    topLeft = Offset(headCenter.x - mouthW, mouthY - mouthOpen * 0.5f),
                    size = Size(mouthW * 2f, mouthOpen * 1.4f)
                )
            }
            OrbState.LISTENING -> {
                // Attentive slight "o" / smile
                val r = headR * (0.07f + smoothAudio * 0.05f)
                drawCircle(
                    color = secondaryGlow.copy(alpha = 0.72f),
                    radius = r,
                    center = Offset(headCenter.x, mouthY),
                    style = Stroke(width = minDim * 0.009f)
                )
            }
            OrbState.THINKING -> {
                // Thoughtful subtle flat-curved line
                mouthPath.moveTo(headCenter.x - headR * 0.14f, mouthY + headR * 0.02f)
                mouthPath.quadraticTo(headCenter.x, mouthY - headR * 0.02f, headCenter.x + headR * 0.16f, mouthY)
                drawPath(
                    path = mouthPath,
                    color = Color(0xFF475580),
                    style = Stroke(width = minDim * 0.011f, cap = StrokeCap.Round)
                )
            }
            else -> {
                // Warm futuristic smile
                mouthPath.moveTo(headCenter.x - headR * 0.18f, mouthY - headR * 0.02f)
                mouthPath.quadraticTo(headCenter.x, mouthY + headR * 0.13f, headCenter.x + headR * 0.18f, mouthY - headR * 0.02f)
                drawPath(
                    path = mouthPath,
                    color = Color(0xFF3E4C7A),
                    style = Stroke(width = minDim * 0.012f, cap = StrokeCap.Round)
                )
            }
        }

        // 10. Front Luminous Cyber-Anime Bangs & Crown Visor Accent
        bangsPath.reset()
        bangsPath.moveTo(headCenter.x - headR * 1.02f, headCenter.y - headR * 0.08f)
        bangsPath.quadraticTo(headCenter.x - headR * 0.92f, headCenter.y - headR * 1.18f, headCenter.x, headCenter.y - headR * 1.18f)
        bangsPath.quadraticTo(headCenter.x + headR * 0.92f, headCenter.y - headR * 1.18f, headCenter.x + headR * 1.02f, headCenter.y - headR * 0.08f)
        bangsPath.lineTo(headCenter.x + headR * 0.62f, headCenter.y - headR * 0.34f)
        bangsPath.lineTo(headCenter.x + headR * 0.34f, headCenter.y - headR * 0.12f)
        bangsPath.lineTo(headCenter.x + headR * 0.08f, headCenter.y - headR * 0.38f)
        bangsPath.lineTo(headCenter.x - headR * 0.18f, headCenter.y - headR * 0.10f)
        bangsPath.lineTo(headCenter.x - headR * 0.56f, headCenter.y - headR * 0.36f)
        bangsPath.close()

        drawPath(
            path = bangsPath,
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF192242), Color(0xFF283768), secondaryGlow.copy(alpha = 0.58f)),
                start = Offset(headCenter.x - headR, headCenter.y - headR),
                end = Offset(headCenter.x + headR, headCenter.y)
            )
        )
        drawPath(
            path = bangsPath,
            color = primaryGlow.copy(alpha = 0.65f),
            style = Stroke(width = minDim * 0.008f)
        )

        // Glowing forehead cyber-core crystal
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White, primaryGlow, Color.Transparent),
                center = Offset(headCenter.x, headCenter.y - headR * 0.68f),
                radius = headR * 0.16f
            ),
            radius = headR * 0.12f,
            center = Offset(headCenter.x, headCenter.y - headR * 0.68f)
        )

        // 11. Crisp outer holographic glass bezel
        drawCircle(
            brush = Brush.linearGradient(
                colors = listOf(primaryGlow.copy(alpha = 0.72f), secondaryGlow.copy(alpha = 0.55f), primaryGlow.copy(alpha = 0.35f)),
                start = Offset(center.x - frameRadius, center.y - frameRadius),
                end = Offset(center.x + frameRadius, center.y + frameRadius)
            ),
            radius = frameRadius * 0.92f,
            center = center,
            style = Stroke(width = minDim * 0.011f)
        )
    }
}

private fun DrawScope.drawCyberEarFin(
    center: Offset,
    finW: Float,
    finH: Float,
    accent: Color,
    energy: Float
) {
    drawRoundRect(
        color = Color(0xFF151E38),
        topLeft = Offset(center.x - finW / 2f, center.y - finH / 2f),
        size = Size(finW, finH),
        cornerRadius = CornerRadius(finW * 0.45f, finW * 0.45f)
    )
    drawRoundRect(
        color = accent.copy(alpha = 0.55f + energy * 0.35f),
        topLeft = Offset(center.x - finW / 2f, center.y - finH / 2f),
        size = Size(finW, finH),
        cornerRadius = CornerRadius(finW * 0.45f, finW * 0.45f),
        style = Stroke(width = finW * 0.12f)
    )
    val barH = finH * (0.25f + energy * 0.55f)
    drawRoundRect(
        color = accent,
        topLeft = Offset(center.x - finW * 0.16f, center.y - barH / 2f),
        size = Size(finW * 0.32f, barH),
        cornerRadius = CornerRadius(finW * 0.16f, finW * 0.16f)
    )
}

private fun DrawScope.drawAnimeEye(
    center: Offset,
    eyeW: Float,
    eyeH: Float,
    gazeOffset: Offset,
    primaryGlow: Color,
    secondaryGlow: Color,
    isListening: Boolean
) {
    // Upper lash arc
    drawOval(
        color = Color(0xFF0E1324),
        topLeft = Offset(center.x - eyeW / 2f, center.y - eyeH / 2f),
        size = Size(eyeW, eyeH)
    )
    if (eyeH > eyeW * 0.18f) {
        val irisCenter = Offset(center.x + gazeOffset.x, center.y + gazeOffset.y)
        val irisR = (minOf(eyeW, eyeH) * 0.42f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White, primaryGlow, secondaryGlow),
                center = irisCenter,
                radius = irisR * 1.15f
            ),
            radius = irisR,
            center = irisCenter
        )
        drawCircle(
            color = Color(0xFF090D1A),
            radius = irisR * 0.44f,
            center = irisCenter
        )
        // Bright anime specular catchlights
        drawCircle(
            color = Color.White,
            radius = irisR * (if (isListening) 0.28f else 0.22f),
            center = Offset(irisCenter.x - irisR * 0.30f, irisCenter.y - irisR * 0.28f)
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.85f),
            radius = irisR * 0.12f,
            center = Offset(irisCenter.x + irisR * 0.26f, irisCenter.y + irisR * 0.22f)
        )
    }
}
