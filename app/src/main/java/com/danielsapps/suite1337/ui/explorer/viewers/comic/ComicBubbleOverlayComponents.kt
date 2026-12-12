package com.danielsapps.suite1337.ui.explorer.viewers.comic

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.core.audiobook.readalong.HighlightTarget
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongActiveHighlight
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicBubbleClusterer
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicSpeechBubble

/**
 * Crisp pulsing polygon border overlay around the matched speech balloon quad inside
 * `ComicReaderScreen`. Strictly static when paused for `1 Hz` idle displays; gently pulses
 * only while audio playback is actively running and the strict confidence gate passes.
 */
@Composable
internal fun ComicBubbleHighlightOverlay(
    highlight: ReadAlongActiveHighlight?,
    bubbles: List<ComicSpeechBubble>,
    currentPageIndex: Int,
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    val quad = highlight?.target as? HighlightTarget.ComicBubbleQuad ?: return
    if (quad.pageIndex != currentPageIndex || quad.pointsNorm.size < 8) return
    val matchedBubble = bubbles.getOrNull(highlight.segmentIndex)
        ?: bubbles.firstOrNull { it.quad == quad }
    if (!ComicBubbleClusterer.passesStrictConfidenceGate(highlight, matchedBubble)) return

    val pulseAlpha = if (isPlaying) {
        val transition = rememberInfiniteTransition(label = "bubble_pulse")
        val animated by transition.animateFloat(
            initialValue = 0.65f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 750),
                repeatMode = RepeatMode.Reverse
            ),
            label = "bubble_alpha"
        )
        animated
    } else {
        0.92f
    }

    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier.fillMaxSize()) {
        val pts = quad.pointsNorm
        val path = Path().apply {
            moveTo(pts[0] * size.width, pts[1] * size.height)
            lineTo(pts[2] * size.width, pts[3] * size.height)
            lineTo(pts[4] * size.width, pts[5] * size.height)
            lineTo(pts[6] * size.width, pts[7] * size.height)
            close()
        }
        drawPath(path = path, color = accent.copy(alpha = 0.14f * pulseAlpha))
        drawPath(
            path = path,
            color = accent.copy(alpha = pulseAlpha),
            style = Stroke(width = 3.dp.toPx())
        )
        // Subtle crisp corner anchors for visual clarity on busy comic ink lines.
        val r = 3.dp.toPx()
        var i = 0
        while (i < 8) {
            drawCircle(
                color = accent.copy(alpha = pulseAlpha),
                radius = r,
                center = Offset(pts[i] * size.width, pts[i + 1] * size.height)
            )
            i += 2
        }
    }
}
