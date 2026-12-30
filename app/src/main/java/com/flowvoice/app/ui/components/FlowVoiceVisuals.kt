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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Precision 5-bar acoustic brand emblem matching the adaptive launcher icon:
 * pure obsidian squircle with crisp alabaster bars and signature studio-red peak.
 */
@Composable
fun FlowVoiceLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp
) {
    val barHeights = floatArrayOf(0.30f, 0.62f, 0.90f, 0.56f, 0.34f)
    Box(
        modifier = modifier
            .size(size)
            .background(color = Color(0xFF0B0B0D), shape = RoundedCornerShape(size * 0.27f)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size * 0.62f)) {
            val w = this.size.width
            val h = this.size.height
            val count = barHeights.size
            val gap = w * 0.085f
            val barW = (w - gap * (count - 1)) / count
            val radius = CornerRadius(barW / 2f, barW / 2f)

            for (i in 0 until count) {
                val barH = h * barHeights[i]
                val left = i * (barW + gap)
                val top = (h - barH) / 2f
                val color = when (i) {
                    2 -> Color(0xFFFF3B30)
                    0, 4 -> Color(0xFFC7C7CC)
                    else -> Color.White
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(left, top),
                    size = Size(barW, barH),
                    cornerRadius = radius
                )
            }
        }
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
