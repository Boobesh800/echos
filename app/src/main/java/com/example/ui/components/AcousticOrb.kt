package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.voice.AssistantPipelineState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AcousticOrb(
    pipelineState: AssistantPipelineState,
    amplitude: Float,
    modifier: Modifier = Modifier,
    size: Dp = 152.dp
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val error = MaterialTheme.colorScheme.error

    val activeColor = when (pipelineState) {
        is AssistantPipelineState.Listening -> primary
        is AssistantPipelineState.Thinking -> secondary
        is AssistantPipelineState.Speaking -> tertiary
        is AssistantPipelineState.Error -> error
        AssistantPipelineState.Idle -> primary.copy(alpha = 0.6f)
    }

    val infiniteTransition = rememberInfiniteTransition(label = "orb_pulse")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_phase"
    )
    val breathe by infiniteTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_breathe"
    )

    val smoothAmp by animateFloatAsState(
        targetValue = when (pipelineState) {
            is AssistantPipelineState.Listening -> amplitude.coerceIn(0.12f, 1f)
            is AssistantPipelineState.Speaking -> 0.55f
            is AssistantPipelineState.Thinking -> 0.35f
            else -> 0.05f
        },
        animationSpec = spring(stiffness = 280f),
        label = "smooth_amp"
    )

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val baseRadius = this.size.minDimension * 0.28f

            // Outer ambient glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        activeColor.copy(alpha = 0.28f + smoothAmp * 0.2f),
                        activeColor.copy(alpha = 0.06f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = this.size.minDimension * 0.5f
                ),
                center = center,
                radius = this.size.minDimension * 0.5f
            )

            // Concentric acoustic ripple rings
            for (ring in 1..3) {
                val ringScale = 1f + ring * (0.14f + smoothAmp * 0.16f) * breathe
                val ringRadius = baseRadius * ringScale
                drawCircle(
                    color = activeColor.copy(alpha = (0.45f - ring * 0.11f).coerceAtLeast(0.08f)),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = (3f - ring * 0.6f).dp.toPx())
                )
            }

            // Orbiting acoustic nodes when active
            if (pipelineState !is AssistantPipelineState.Idle) {
                val nodeCount = 12
                val orbitRadius = baseRadius * (1.22f + smoothAmp * 0.28f)
                for (i in 0 until nodeCount) {
                    val angle = phase + (i * (2f * PI / nodeCount)).toFloat()
                    val waveOffset = sin(angle * 3f + phase * 2f) * (smoothAmp * 10.dp.toPx())
                    val r = orbitRadius + waveOffset
                    val x = center.x + cos(angle) * r
                    val y = center.y + sin(angle) * r
                    drawCircle(
                        color = activeColor.copy(alpha = 0.75f),
                        radius = (2.5f + smoothAmp * 2.5f).dp.toPx(),
                        center = Offset(x, y)
                    )
                }
            }

            // Core orb disc
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        activeColor.copy(alpha = 0.9f),
                        activeColor.copy(alpha = 0.45f)
                    ),
                    center = center,
                    radius = baseRadius
                ),
                radius = baseRadius * (0.95f + smoothAmp * 0.1f),
                center = center
            )
        }

        val centerIcon = when (pipelineState) {
            is AssistantPipelineState.Listening -> Icons.Rounded.Mic
            is AssistantPipelineState.Thinking -> Icons.Rounded.Psychology
            is AssistantPipelineState.Speaking -> Icons.Rounded.VolumeUp
            is AssistantPipelineState.Error -> Icons.Rounded.GraphicEq
            AssistantPipelineState.Idle -> Icons.Rounded.Mic
        }
        Icon(
            imageVector = centerIcon,
            contentDescription = "Voice assistant status orb",
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(34.dp)
        )
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format("%.2f GB", gb)
        mb >= 1.0 -> String.format("%.1f MB", mb)
        else -> String.format("%.0f KB", kb)
    }
}
