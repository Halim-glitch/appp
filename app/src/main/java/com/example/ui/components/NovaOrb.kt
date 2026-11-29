package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.preferences.VisualCoreMode
import com.example.core.state.OrbState
import com.example.ui.theme.NovaThemeDefaults
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Upgraded 60fps fluid visual intelligence core supporting:
 * - [VisualCoreMode.CLASSIC_ORB]: Enhanced Jarvis-style 3D luminous plasma sphere with continuous
 *   frame-integrated phase physics, depth-layered orbiting particles, gyroscopic HUD arcs, and
 *   audio-reactive dual harmonic waves.
 * - [VisualCoreMode.CYBER_AVATAR]: Expressive animated cyber/anime AI avatar reacting to voice states.
 */
@Composable
fun NovaOrb(
    orbState: OrbState,
    modifier: Modifier = Modifier,
    size: Dp = 232.dp,
    ambientEnabled: Boolean = true,
    audioLevel: Float = 0f,
    visualCoreMode: VisualCoreMode = VisualCoreMode.CLASSIC_ORB,
    onClick: (() -> Unit)? = null
) {
    val novaColors = NovaThemeDefaults.colors
    val colorScheme = MaterialTheme.colorScheme
    val orbDescription = stringResource(R.string.orb_cd)

    val shouldAnimateContinuously = ambientEnabled || orbState != OrbState.IDLE

    val smoothAudio by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 320f),
        label = "audio_level"
    )

    val targetEnergy by animateFloatAsState(
        targetValue = when (orbState) {
            OrbState.IDLE -> 0.45f
            OrbState.LISTENING -> 1.15f + smoothAudio * 0.85f
            OrbState.THINKING -> 1.65f
            OrbState.SPEAKING -> 1.45f
            OrbState.EXECUTING -> 1.75f
            OrbState.CONFIRMING -> 0.80f
            OrbState.ERROR -> 0.55f
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 180f),
        label = "energy_multiplier"
    )

    // Continuous 60fps frame-integrated clock eliminates phase jumps when switching states
    var timeSec by remember { mutableFloatStateOf(0f) }
    var integratedAngle by remember { mutableFloatStateOf(18f) }
    var wavePhase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(shouldAnimateContinuously) {
        if (!shouldAnimateContinuously) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastFrameNanos != 0L) {
                    val dt = ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    timeSec += dt
                    integratedAngle = (integratedAngle + dt * 28f * targetEnergy) % 360f
                    wavePhase = (wavePhase + dt * 3.6f * targetEnergy) % (2f * PI.toFloat())
                }
                lastFrameNanos = frameNanos
            }
        }
    }

    val primaryGlow by animateColorAsState(
        targetValue = when (orbState) {
            OrbState.IDLE -> novaColors.neonCyan
            OrbState.LISTENING -> novaColors.neonCyan
            OrbState.THINKING -> novaColors.electricPurple
            OrbState.SPEAKING -> novaColors.electricLavender
            OrbState.EXECUTING -> novaColors.statusOnline
            OrbState.CONFIRMING -> novaColors.statusWarning
            OrbState.ERROR -> colorScheme.error
        },
        animationSpec = tween(360),
        label = "primary_glow"
    )

    val secondaryGlow by animateColorAsState(
        targetValue = when (orbState) {
            OrbState.IDLE -> novaColors.electricPurple
            OrbState.LISTENING -> colorScheme.tertiary
            OrbState.THINKING -> novaColors.neonCyan
            OrbState.SPEAKING -> novaColors.neonCyan
            OrbState.EXECUTING -> novaColors.neonCyan
            OrbState.CONFIRMING -> novaColors.neonCyan
            OrbState.ERROR -> novaColors.statusWarning
        },
        animationSpec = tween(360),
        label = "secondary_glow"
    )

    val coreScale by animateFloatAsState(
        targetValue = when (orbState) {
            OrbState.IDLE -> 1.0f
            OrbState.LISTENING -> 1.05f + smoothAudio * 0.10f
            OrbState.THINKING -> 0.97f
            OrbState.SPEAKING -> 1.08f
            OrbState.EXECUTING -> 1.06f
            OrbState.CONFIRMING -> 1.02f
            OrbState.ERROR -> 0.95f
        },
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 240f),
        label = "core_scale"
    )

    val interactionModifier = if (onClick != null) {
        Modifier
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true, color = primaryGlow),
                role = Role.Button,
                onClick = onClick
            )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .size(size)
            .testTag("nova_ai_orb")
            .semantics { contentDescription = orbDescription }
            .then(interactionModifier),
        contentAlignment = Alignment.Center
    ) {
        if (visualCoreMode == VisualCoreMode.CYBER_AVATAR) {
            CyberAnimeAvatarCanvas(
                orbState = orbState,
                primaryGlow = primaryGlow,
                secondaryGlow = secondaryGlow,
                timeSec = timeSec,
                smoothAudio = smoothAudio,
                ambientEnabled = ambientEnabled,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            ClassicJarvisOrbCanvas(
                orbState = orbState,
                primaryGlow = primaryGlow,
                secondaryGlow = secondaryGlow,
                coreScale = coreScale,
                smoothAudio = smoothAudio,
                timeSec = timeSec,
                integratedAngle = integratedAngle,
                wavePhase = wavePhase,
                ambientEnabled = ambientEnabled,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun ClassicJarvisOrbCanvas(
    orbState: OrbState,
    primaryGlow: Color,
    secondaryGlow: Color,
    coreScale: Float,
    smoothAudio: Float,
    timeSec: Float,
    integratedAngle: Float,
    wavePhase: Float,
    ambientEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val primaryWavePath = remember { Path() }
    val secondaryWavePath = remember { Path() }

    Canvas(modifier = modifier) {
        val canvasMin = this.size.minDimension
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val breathe = (sin(timeSec * 2.2f) * 0.5f + 0.5f)
        val sonarProgress = (timeSec * 0.58f) % 1f
        val fastRotation = (integratedAngle * 2.4f) % 360f

        val baseRadius = canvasMin * 0.28f * coreScale
        val dynamicPulse = when (orbState) {
            OrbState.IDLE -> 1f + breathe * 0.042f
            OrbState.LISTENING -> 1f + sin(wavePhase.toDouble()).toFloat() * (0.045f + smoothAudio * 0.075f)
            OrbState.THINKING -> 1f + sin((timeSec * 4.5f).toDouble()).toFloat() * 0.038f
            OrbState.SPEAKING -> 1f + sin((wavePhase * 2f).toDouble()).toFloat() * (0.068f + smoothAudio * 0.04f)
            OrbState.EXECUTING -> 1f + sin((wavePhase * 2.6f).toDouble()).toFloat() * 0.055f
            OrbState.CONFIRMING -> 1f + breathe * 0.06f
            OrbState.ERROR -> 1f + breathe * 0.025f
        }
        val sphereRadius = baseRadius * dynamicPulse

        // 1. Wide atmospheric volumetric glow
        if (ambientEnabled) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryGlow.copy(alpha = if (orbState == OrbState.ERROR) 0.26f else 0.36f),
                        secondaryGlow.copy(alpha = 0.16f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = canvasMin * 0.50f
                ),
                radius = canvasMin * 0.50f,
                center = center
            )
        }

        // 2. Precision Jarvis HUD outer telemetry ticks (subtle in Idle, vivid in active states)
        val hudAlpha = if (orbState == OrbState.IDLE) 0.24f else 0.52f
        rotate(degrees = -integratedAngle * 0.45f, pivot = center) {
            val tickRadius = sphereRadius * 1.62f
            for (tick in 0 until 24) {
                val isMajor = tick % 6 == 0
                drawArc(
                    color = (if (isMajor) primaryGlow else secondaryGlow).copy(
                        alpha = if (isMajor) hudAlpha else hudAlpha * 0.48f
                    ),
                    startAngle = tick * 15f,
                    sweepAngle = if (isMajor) 6f else 2.2f,
                    useCenter = false,
                    topLeft = Offset(center.x - tickRadius, center.y - tickRadius),
                    size = Size(tickRadius * 2f, tickRadius * 2f),
                    style = Stroke(
                        width = canvasMin * (if (isMajor) 0.011f else 0.006f),
                        cap = StrokeCap.Round
                    )
                )
            }
        }

        // 3. Back-layer orbiting 3D micro-particles (depth parallax behind sphere)
        if (ambientEnabled && orbState != OrbState.ERROR) {
            drawDepthParticles(
                center = center,
                sphereRadius = sphereRadius,
                canvasMin = canvasMin,
                angleDeg = integratedAngle,
                primaryGlow = primaryGlow,
                secondaryGlow = secondaryGlow,
                drawFrontLayer = false
            )
        }

        // 4. State-specific reactive glowing rings & fluid harmonic waves
        when (orbState) {
            OrbState.IDLE -> {
                drawOrbitalHalo(
                    center = center,
                    radiusX = sphereRadius * 1.48f,
                    radiusY = sphereRadius * 1.20f,
                    rotationDeg = integratedAngle,
                    primary = primaryGlow.copy(alpha = 0.50f),
                    secondary = secondaryGlow.copy(alpha = 0.26f),
                    strokeWidth = canvasMin * 0.011f
                )
                drawOrbitalHalo(
                    center = center,
                    radiusX = sphereRadius * 1.28f,
                    radiusY = sphereRadius * 1.54f,
                    rotationDeg = -integratedAngle * 0.75f + 42f,
                    primary = secondaryGlow.copy(alpha = 0.38f),
                    secondary = primaryGlow.copy(alpha = 0.14f),
                    strokeWidth = canvasMin * 0.008f
                )
            }

            OrbState.LISTENING -> {
                for (i in 0..2) {
                    val ringPhase = (sonarProgress + i * 0.33f) % 1f
                    val ringRadius = sphereRadius * (1.06f + ringPhase * (0.72f + smoothAudio * 0.32f))
                    val ringAlpha = (1f - ringPhase) * (0.64f + smoothAudio * 0.26f)
                    drawCircle(
                        color = primaryGlow.copy(alpha = ringAlpha.coerceIn(0f, 1f)),
                        radius = ringRadius,
                        center = center,
                        style = Stroke(width = canvasMin * (0.015f * (1f - ringPhase * 0.48f)))
                    )
                }
                drawHarmonicPlasmaRing(
                    path = primaryWavePath,
                    center = center,
                    baseRadius = sphereRadius * (1.28f + smoothAudio * 0.12f),
                    wavePhase = wavePhase,
                    amplitude = 0.055f + smoothAudio * 0.09f,
                    lobes = 5f,
                    brush = Brush.sweepGradient(listOf(primaryGlow, secondaryGlow, primaryGlow), center),
                    strokeWidth = canvasMin * 0.015f
                )
            }

            OrbState.THINKING -> {
                rotate(degrees = fastRotation, pivot = center) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(Color.Transparent, primaryGlow, secondaryGlow, Color.Transparent),
                            center = center
                        ),
                        startAngle = 0f,
                        sweepAngle = 165f,
                        useCenter = false,
                        topLeft = Offset(center.x - sphereRadius * 1.50f, center.y - sphereRadius * 1.50f),
                        size = Size(sphereRadius * 3.00f, sphereRadius * 3.00f),
                        style = Stroke(width = canvasMin * 0.020f, cap = StrokeCap.Round)
                    )
                }
                rotate(degrees = -fastRotation * 1.35f + 90f, pivot = center) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(Color.Transparent, secondaryGlow, primaryGlow.copy(alpha = 0.78f), Color.Transparent),
                            center = center
                        ),
                        startAngle = 30f,
                        sweepAngle = 190f,
                        useCenter = false,
                        topLeft = Offset(center.x - sphereRadius * 1.24f, center.y - sphereRadius * 1.24f),
                        size = Size(sphereRadius * 2.48f, sphereRadius * 2.48f),
                        style = Stroke(width = canvasMin * 0.015f, cap = StrokeCap.Round)
                    )
                }
                drawOrbitalHalo(
                    center = center,
                    radiusX = sphereRadius * 1.40f,
                    radiusY = sphereRadius * 1.12f,
                    rotationDeg = fastRotation * 0.65f,
                    primary = primaryGlow.copy(alpha = 0.45f),
                    secondary = secondaryGlow.copy(alpha = 0.35f),
                    strokeWidth = canvasMin * 0.009f
                )
            }

            OrbState.SPEAKING -> {
                drawHarmonicPlasmaRing(
                    path = primaryWavePath,
                    center = center,
                    baseRadius = sphereRadius * 1.34f,
                    wavePhase = wavePhase * 1.6f,
                    amplitude = 0.095f + smoothAudio * 0.05f,
                    lobes = 6f,
                    brush = Brush.sweepGradient(listOf(primaryGlow, secondaryGlow, primaryGlow), center),
                    strokeWidth = canvasMin * 0.018f
                )
                drawHarmonicPlasmaRing(
                    path = secondaryWavePath,
                    center = center,
                    baseRadius = sphereRadius * 1.50f,
                    wavePhase = -wavePhase * 1.1f + 1.2f,
                    amplitude = 0.065f,
                    lobes = 4f,
                    brush = Brush.sweepGradient(
                        listOf(secondaryGlow.copy(alpha = 0.55f), primaryGlow.copy(alpha = 0.35f), secondaryGlow.copy(alpha = 0.55f)),
                        center
                    ),
                    strokeWidth = canvasMin * 0.010f
                )
            }

            OrbState.EXECUTING -> {
                rotate(degrees = fastRotation * 1.3f, pivot = center) {
                    for (i in 0..2) {
                        drawArc(
                            color = primaryGlow.copy(alpha = 0.88f),
                            startAngle = i * 120f,
                            sweepAngle = 76f,
                            useCenter = false,
                            topLeft = Offset(center.x - sphereRadius * 1.42f, center.y - sphereRadius * 1.42f),
                            size = Size(sphereRadius * 2.84f, sphereRadius * 2.84f),
                            style = Stroke(width = canvasMin * 0.018f, cap = StrokeCap.Round)
                        )
                    }
                }
                val pulseR = sphereRadius * (1.16f + sonarProgress * 0.58f)
                drawCircle(
                    color = secondaryGlow.copy(alpha = (1f - sonarProgress) * 0.65f),
                    radius = pulseR,
                    center = center,
                    style = Stroke(width = canvasMin * 0.012f)
                )
            }

            OrbState.CONFIRMING -> {
                val confirmR = sphereRadius * (1.32f + breathe * 0.12f)
                drawCircle(
                    brush = Brush.sweepGradient(listOf(primaryGlow, secondaryGlow, primaryGlow), center),
                    radius = confirmR,
                    center = center,
                    style = Stroke(width = canvasMin * 0.016f)
                )
                drawCircle(
                    color = primaryGlow.copy(alpha = 0.28f + breathe * 0.24f),
                    radius = sphereRadius * 1.54f,
                    center = center,
                    style = Stroke(width = canvasMin * 0.008f)
                )
            }

            OrbState.ERROR -> {
                val alertRadius = sphereRadius * (1.30f + breathe * 0.06f)
                for (segment in 0..3) {
                    drawArc(
                        color = primaryGlow.copy(alpha = 0.35f + breathe * 0.35f),
                        startAngle = segment * 90f + 15f,
                        sweepAngle = 60f,
                        useCenter = false,
                        topLeft = Offset(center.x - alertRadius, center.y - alertRadius),
                        size = Size(alertRadius * 2f, alertRadius * 2f),
                        style = Stroke(width = canvasMin * 0.014f, cap = StrokeCap.Round)
                    )
                }
            }
        }

        // 5. Core 3D obsidian & luminous plasma sphere
        val lightOrigin = Offset(
            center.x - sphereRadius * 0.35f,
            center.y - sphereRadius * 0.38f
        )
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to Color.White.copy(alpha = if (orbState == OrbState.ERROR) 0.78f else 0.94f),
                    0.22f to primaryGlow.copy(alpha = 0.94f),
                    0.56f to secondaryGlow.copy(alpha = 0.74f),
                    0.84f to Color(0xFF10172D),
                    1.00f to Color(0xFF060913)
                ),
                center = lightOrigin,
                radius = sphereRadius * 1.48f
            ),
            radius = sphereRadius,
            center = center
        )

        // Internal dual counter-rotating volumetric plasma swirl
        rotate(degrees = integratedAngle * 1.6f, pivot = center) {
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        Color.Transparent,
                        primaryGlow.copy(alpha = 0.62f),
                        Color.Transparent,
                        secondaryGlow.copy(alpha = 0.52f),
                        Color.Transparent
                    ),
                    center = center
                ),
                radius = sphereRadius * 0.72f,
                center = center,
                style = Stroke(width = sphereRadius * 0.16f)
            )
        }
        rotate(degrees = -integratedAngle * 2.1f, pivot = center) {
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = 0.32f),
                        Color.Transparent,
                        primaryGlow.copy(alpha = 0.38f),
                        Color.Transparent
                    ),
                    center = center
                ),
                radius = sphereRadius * 0.46f,
                center = center,
                style = Stroke(width = sphereRadius * 0.09f)
            )
        }

        // Subsurface bounce rim & Fresnel glass bezel
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(secondaryGlow.copy(alpha = 0.42f), Color.Transparent),
                center = Offset(center.x + sphereRadius * 0.44f, center.y + sphereRadius * 0.44f),
                radius = sphereRadius * 0.75f
            ),
            radius = sphereRadius,
            center = center
        )
        drawCircle(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.72f),
                    primaryGlow.copy(alpha = 0.48f),
                    secondaryGlow.copy(alpha = 0.58f)
                ),
                start = Offset(center.x - sphereRadius, center.y - sphereRadius),
                end = Offset(center.x + sphereRadius, center.y + sphereRadius)
            ),
            radius = sphereRadius,
            center = center,
            style = Stroke(width = canvasMin * 0.011f)
        )
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.52f), Color.Transparent),
                center = Offset(center.x - sphereRadius * 0.34f, center.y - sphereRadius * 0.38f),
                radius = sphereRadius * 0.42f
            ),
            topLeft = Offset(center.x - sphereRadius * 0.62f, center.y - sphereRadius * 0.66f),
            size = Size(sphereRadius * 0.66f, sphereRadius * 0.44f)
        )

        // 6. Front-layer orbiting 3D micro-particles (depth parallax in front of sphere)
        if (ambientEnabled && orbState != OrbState.ERROR) {
            drawDepthParticles(
                center = center,
                sphereRadius = sphereRadius,
                canvasMin = canvasMin,
                angleDeg = integratedAngle,
                primaryGlow = primaryGlow,
                secondaryGlow = secondaryGlow,
                drawFrontLayer = true
            )
        }
    }
}

private fun DrawScope.drawDepthParticles(
    center: Offset,
    sphereRadius: Float,
    canvasMin: Float,
    angleDeg: Float,
    primaryGlow: Color,
    secondaryGlow: Color,
    drawFrontLayer: Boolean
) {
    val particleCount = 12
    for (index in 0 until particleCount) {
        val dir = if (index % 2 == 0) 1f else -0.82f
        val speedScale = 0.8f + (index % 3) * 0.28f
        val rad = Math.toRadians(((index * 30f) + angleDeg * dir * speedScale).toDouble())
        val depthSin = sin(rad).toFloat()
        val isFront = depthSin >= 0f
        if (isFront != drawFrontLayer) continue

        val tiltRad = Math.toRadians((index * 23.0) % 180.0)
        val orbitDist = sphereRadius * (1.36f + (index % 4) * 0.11f)
        val localX = (cos(rad) * orbitDist).toFloat()
        val localY = (depthSin * orbitDist * 0.55f).toFloat()
        val cosT = cos(tiltRad).toFloat()
        val sinT = sin(tiltRad).toFloat()
        val px = center.x + localX * cosT - localY * sinT
        val py = center.y + localX * sinT + localY * cosT

        val depthScale = 0.72f + ((depthSin + 1f) * 0.28f)
        val alpha = (0.36f + ((depthSin + 1f) * 0.28f)).coerceIn(0.25f, 0.92f)
        val color = if (index % 2 == 0) primaryGlow else secondaryGlow
        drawCircle(
            color = color.copy(alpha = alpha),
            radius = canvasMin * (0.0085f + (index % 2) * 0.0045f) * depthScale,
            center = Offset(px, py)
        )
    }
}

private fun DrawScope.drawHarmonicPlasmaRing(
    path: Path,
    center: Offset,
    baseRadius: Float,
    wavePhase: Float,
    amplitude: Float,
    lobes: Float,
    brush: Brush,
    strokeWidth: Float
) {
    path.reset()
    val steps = 84
    for (i in 0..steps) {
        val theta = (i.toFloat() / steps) * (2f * PI.toFloat())
        val harmonic = sin((theta * lobes + wavePhase).toDouble()).toFloat() * amplitude +
            cos((theta * (lobes - 2f) - wavePhase * 0.7f).toDouble()).toFloat() * (amplitude * 0.58f)
        val r = baseRadius * (1f + harmonic)
        val x = center.x + r * cos(theta.toDouble()).toFloat()
        val y = center.y + r * sin(theta.toDouble()).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(path = path, brush = brush, style = Stroke(width = strokeWidth))
}

private fun DrawScope.drawOrbitalHalo(
    center: Offset,
    radiusX: Float,
    radiusY: Float,
    rotationDeg: Float,
    primary: Color,
    secondary: Color,
    strokeWidth: Float
) {
    rotate(degrees = rotationDeg, pivot = center) {
        drawOval(
            brush = Brush.sweepGradient(
                colors = listOf(primary, Color.Transparent, secondary, primary),
                center = center
            ),
            topLeft = Offset(center.x - radiusX, center.y - radiusY),
            size = Size(radiusX * 2f, radiusY * 2f),
            style = Stroke(width = strokeWidth)
        )
    }
}
