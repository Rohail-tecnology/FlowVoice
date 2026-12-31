package com.flowvoice.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Signature FlowVoice "Acoustic Aperture" emblem matching the adaptive launcher icon:
 * anodized graphite dial chamber, hairline top specular bevel, satin titanium/porcelain bars,
 * vermilion center needle, and apex live REC dot.
 */
@Composable
fun FlowVoiceLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp
) {
    val barHeights = floatArrayOf(0.28f, 0.56f, 0.70f, 0.50f, 0.30f)
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        val corner = CornerRadius(w * 0.27f, h * 0.27f)

        // Anodized graphite radial squircle base
        drawRoundRect(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF292D36), Color(0xFF121318), Color(0xFF060709)),
                center = Offset(cx, h * 0.28f),
                radius = w * 0.88f
            ),
            topLeft = Offset.Zero,
            size = this.size,
            cornerRadius = corner
        )

        // Subtle warm vermilion backlight bloom behind center needle
        drawRoundRect(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x32FF3B30), Color(0x0AFF3B30), Color.Transparent),
                center = Offset(cx, cy * 1.06f),
                radius = w * 0.42f
            ),
            topLeft = Offset.Zero,
            size = this.size,
            cornerRadius = corner
        )

        // Machined outer dial hairline & top specular edge
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0x4DFFFFFF), Color(0x14FFFFFF), Color(0x26FFFFFF))
            ),
            topLeft = Offset(w * 0.02f, h * 0.02f),
            size = Size(w * 0.96f, h * 0.96f),
            cornerRadius = CornerRadius(w * 0.255f, h * 0.255f),
            style = Stroke(width = w * 0.028f)
        )

        // Subtle inner calibration arc segments
        val arcSize = Size(w * 0.66f, h * 0.66f)
        val arcTopLeft = Offset((w - arcSize.width) / 2f, (h - arcSize.height) / 2f)
        drawArc(
            color = Color(0x48FFFFFF),
            startAngle = 212f,
            sweepAngle = 116f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = w * 0.018f, cap = StrokeCap.Round)
        )
        drawArc(
            color = Color(0x22FFFFFF),
            startAngle = 38f,
            sweepAngle = 104f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = w * 0.016f, cap = StrokeCap.Round)
        )

        // 5 optically balanced capsule bars + apex REC dot
        val innerW = w * 0.62f
        val innerH = h * 0.62f
        val startX = (w - innerW) / 2f
        val gap = innerW * 0.095f
        val barW = (innerW - gap * (barHeights.size - 1)) / barHeights.size
        val barRadius = CornerRadius(barW / 2f, barW / 2f)
        val waveCenterY = h * 0.54f

        for (i in barHeights.indices) {
            val barH = innerH * barHeights[i]
            val left = startX + i * (barW + gap)
            val top = waveCenterY - barH / 2f
            val brush = when (i) {
                2 -> Brush.verticalGradient(
                    colors = listOf(Color(0xFFFF6961), Color(0xFFFF3B30), Color(0xFFD9241B)),
                    startY = top,
                    endY = top + barH
                )
                0, 4 -> Brush.verticalGradient(
                    colors = listOf(Color(0xFFD5D9E2), Color(0xFF787E8C)),
                    startY = top,
                    endY = top + barH
                )
                else -> Brush.verticalGradient(
                    colors = listOf(Color.White, Color(0xFFBFC5D0)),
                    startY = top,
                    endY = top + barH
                )
            }
            drawRoundRect(
                brush = brush,
                topLeft = Offset(left, top),
                size = Size(barW, barH),
                cornerRadius = barRadius
            )
        }

        // Signature floating live REC dot at optical apex
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFFFF8A82), Color(0xFFFF3B30), Color(0xFFD12118)),
                center = Offset(cx - barW * 0.12f, h * 0.24f),
                radius = barW * 0.65f
            ),
            radius = barW * 0.44f,
            center = Offset(cx, h * 0.255f)
        )
    }
}

/**
 * Crisp precision studio equalizer driven by real smoothed RMS microphone loudness.
 * Zero infinite animation overhead when idle (battery-friendly!).
 */
@Composable
fun VoiceWaveform(
    isActive: Boolean,
    isProcessing: Boolean,
    amplitude: Float = 0f,
    modifier: Modifier = Modifier,
    barCount: Int = 11,
    activeColor: Color = MaterialTheme.colorScheme.tertiary,
    idleColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f)
) {
    val phase = if (isActive || isProcessing) {
        val transition = rememberInfiniteTransition(label = "studio_wave")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (isActive) 800 else 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "wave_phase"
        )
        animated
    } else {
        0f
    }

    val center = (barCount - 1) / 2f
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(barCount) { i ->
            val distance = abs(i - center) / center.coerceAtLeast(1f)
            val weight = 1f - distance * 0.58f
            val ripple = ((sin(phase + i * 0.72f) + 1f) / 2f)
            val targetHeight = when {
                isActive -> (10f + (0.14f + amplitude * 0.86f) * 44f * weight * (0.50f + ripple * 0.50f)).dp
                isProcessing -> (8f + ripple * 22f * weight).dp
                else -> (6f + weight * 16f).dp
            }
            val animatedHeight by animateDpAsState(
                targetValue = targetHeight,
                animationSpec = tween(durationMillis = 75),
                label = "eq_bar_$i"
            )
            val barColor = when {
                isActive -> activeColor
                isProcessing -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f + ripple * 0.4f)
                else -> idleColor
            }
            Box(
                modifier = Modifier
                    .size(width = 3.5.dp, height = animatedHeight)
                    .background(color = barColor, shape = RoundedCornerShape(999.dp))
            )
        }
    }
}
