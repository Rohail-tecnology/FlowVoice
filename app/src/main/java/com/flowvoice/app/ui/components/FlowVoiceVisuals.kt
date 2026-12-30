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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Custom FlowVoice brand emblem — rounded forest-green badge with the flowing cream wave
 * and terracotta live-voice dot, matching the Android adaptive launcher icon.
 */
@Composable
fun FlowVoiceLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 40.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .background(color = Color(0xFF1E4D3B), shape = RoundedCornerShape(size * 0.28f)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size * 0.7f)) {
            val w = this.size.width
            val h = this.size.height
            val path = Path().apply {
                moveTo(w * 0.08f, h * 0.52f)
                cubicTo(w * 0.22f, h * 0.52f, w * 0.25f, h * 0.22f, w * 0.36f, h * 0.22f)
                cubicTo(w * 0.47f, h * 0.22f, w * 0.47f, h * 0.78f, w * 0.58f, h * 0.78f)
                cubicTo(w * 0.69f, h * 0.78f, w * 0.69f, h * 0.14f, w * 0.80f, h * 0.14f)
                cubicTo(w * 0.88f, h * 0.14f, w * 0.90f, h * 0.52f, w * 0.94f, h * 0.52f)
            }
            drawPath(
                path = path,
                color = Color(0xFFFAF6F0),
                style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawCircle(
                color = Color(0xFFE06D53),
                radius = w * 0.075f,
                center = Offset(w * 0.94f, h * 0.52f)
            )
        }
    }
}

/**
 * Audio-reactive waveform driven by real smoothed RMS microphone loudness ([amplitude] 0f..1f).
 */
@Composable
fun VoiceWaveform(
    isActive: Boolean,
    isProcessing: Boolean,
    amplitude: Float = 0f,
    modifier: Modifier = Modifier,
    barColor: Color = if (isActive) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
) {
    val transition = rememberInfiniteTransition(label = "voice_wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isActive) 850 else 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase"
    )

    val weights = listOf(0.45f, 0.68f, 0.86f, 0.96f, 1.0f, 0.96f, 0.86f, 0.68f, 0.45f)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        weights.forEachIndexed { i, weight ->
            val ripple = ((sin(phase + i * 0.85f) + 1f) / 2f)
            val targetHeight = when {
                isActive -> (8f + (0.15f + amplitude * 0.85f) * 32f * weight * (0.55f + ripple * 0.45f)).dp
                isProcessing -> (10f + ripple * 16f * weight).dp
                else -> (6f + weight * 10f).dp
            }
            val animatedHeight by animateDpAsState(
                targetValue = targetHeight,
                animationSpec = tween(durationMillis = 80),
                label = "bar_h_$i"
            )
            Box(
                modifier = Modifier
                    .size(width = 4.dp, height = animatedHeight)
                    .background(
                        color = barColor.copy(alpha = if (isActive) 0.95f else 0.35f + weight * 0.25f),
                        shape = RoundedCornerShape(999.dp)
                    )
            )
        }
    }
}
