package com.flowvoice.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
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
    val bgColor = Color(0xFF1E4D3B)
    val waveColor = Color(0xFFFAF6F0)
    val dotColor = Color(0xFFE06D53)

    Box(
        modifier = modifier
            .size(size)
            .background(color = bgColor, shape = RoundedCornerShape(size * 0.28f)),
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
                color = waveColor,
                style = Stroke(
                    width = w * 0.11f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
            drawCircle(
                color = dotColor,
                radius = w * 0.075f,
                center = Offset(w * 0.94f, h * 0.52f)
            )
        }
    }
}

/**
 * Calm animated audio bars for the Voice Studio card — breathes gently when idle,
 * pulses energetically in terracotta when actively recording.
 */
@Composable
fun VoiceWaveform(
    isActive: Boolean,
    isProcessing: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = if (isActive) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
) {
    val transition = rememberInfiniteTransition(label = "voice_wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isActive) 900 else 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase"
    )

    val barCount = 9
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until barCount) {
            val wave = ((sin(phase + i * 0.7f) + 1f) / 2f)
            val heightDp = when {
                isActive -> (10f + wave * 28f).dp
                isProcessing -> (10f + wave * 14f).dp
                else -> (6f + (if (i == 4) 10f else if (i in 3..5) 7f else 3f)).dp
            }
            Box(
                modifier = Modifier
                    .size(width = 4.dp, height = heightDp)
                    .background(
                        color = barColor.copy(alpha = if (isActive) 0.95f else 0.35f + (if (i in 3..5) 0.25f else 0f)),
                        shape = RoundedCornerShape(999.dp)
                    )
            )
        }
    }
}
