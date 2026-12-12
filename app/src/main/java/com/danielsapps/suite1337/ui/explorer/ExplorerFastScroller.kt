package com.danielsapps.suite1337.ui.explorer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerSortField
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRowDisplayPrecomputer
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val EXPLORER_FAST_SCROLL_MIN_ITEMS = 60
private const val FAST_SCROLL_HIDE_IDLE_MS = 1_500L

/**
 * Unobtrusive draggable trailing-edge Fast-Scroll thumb displayed whenever an Explorer folder
 * has `>= 60` items. Auto-hides `1.5s` after scroll idle and shows a floating pill with the
 * active starting letter/date plus `index / total` so users can scrub 20,000+ files smoothly.
 */
@Composable
fun ExplorerFastScrollerOverlay(
    entries: List<ExplorerNode>,
    sortField: ExplorerSortField,
    leadingHeaderCount: Int,
    firstVisibleIndex: Int,
    isScrolling: Boolean,
    onScrubToLazyIndex: suspend (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (entries.size < EXPLORER_FAST_SCROLL_MIN_ITEMS) return

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val numberFmt = remember { NumberFormat.getIntegerInstance() }
    val thumbCd = stringResource(R.string.explorer_fast_scroll_thumb_cd)

    var isDragging by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isScrolling, isDragging) {
        if (isScrolling || isDragging) {
            visible = true
        } else if (visible) {
            delay(FAST_SCROLL_HIDE_IDLE_MS)
            visible = false
        }
    }

    val totalCount = entries.size
    val currentDataIdx = (firstVisibleIndex - leadingHeaderCount).coerceIn(0, (totalCount - 1).coerceAtLeast(0))
    val currentFraction = if (isDragging) {
        dragFraction
    } else if (totalCount <= 1) {
        0f
    } else {
        (currentDataIdx.toFloat() / (totalCount - 1).toFloat()).coerceIn(0f, 1f)
    }

    val activeNode = entries.getOrNull(
        if (isDragging) (dragFraction * (totalCount - 1)).roundToInt().coerceIn(0, totalCount - 1)
        else currentDataIdx
    )
    val sectionLabel = remember(activeNode, sortField) {
        val node = activeNode ?: return@remember ""
        when (sortField) {
            ExplorerSortField.DATE -> ExplorerRowDisplayPrecomputer.formatFastScrollDate(node.modifiedMs)
            ExplorerSortField.EXTENSION -> if (node.isDirectory) "" else node.extension.uppercase()
            ExplorerSortField.SIZE -> if (node.isDirectory) "" else ExplorerRowDisplayPrecomputer.formatCompactSize(node.sizeBytes)
            ExplorerSortField.NAME, ExplorerSortField.NATURAL_NUMERIC -> ExplorerRowDisplayPrecomputer.formatFastScrollLetter(node.name)
        }
    }
    val displayPos = (if (isDragging) (dragFraction * (totalCount - 1)).roundToInt() else currentDataIdx) + 1
    val posStr = remember(displayPos, numberFmt) { numberFmt.format(displayPos) }
    val totalStr = remember(totalCount, numberFmt) { numberFmt.format(totalCount) }
    val pillText = if (sectionLabel.isNotBlank()) {
        stringResource(R.string.explorer_fast_scroll_section_position, sectionLabel, posStr, totalStr)
    } else {
        stringResource(R.string.explorer_fast_scroll_position, posStr, totalStr)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val thumbHeightDp = 48.dp
        val verticalPadDp = 12.dp
        val trackHeightPx = (with(density) { (maxHeight - thumbHeightDp - verticalPadDp * 2).toPx() }).coerceAtLeast(1f)
        val thumbOffsetY = (with(density) { verticalPadDp.toPx() } + currentFraction * trackHeightPx).roundToInt()

        AnimatedVisibility(
            visible = visible || isDragging,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxHeight()
        ) {
            Box(modifier = Modifier.fillMaxHeight()) {
                // Floating section / position pill while dragging
                if (isDragging) {
                    Surface(
                        color = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        shape = RoundedCornerShape(16.dp),
                        tonalElevation = 6.dp,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = 56.dp)
                            .offset { IntOffset(0, thumbOffsetY) }
                            .sizeIn(minHeight = 36.dp, maxWidth = 220.dp)
                    ) {
                        Text(
                            text = pillText,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                // 48dp wide draggable touch rail with compact visible thumb pill
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .fillMaxHeight()
                        .width(48.dp)
                        .semantics { contentDescription = thumbCd }
                        .pointerInput(totalCount, leadingHeaderCount, trackHeightPx) {
                            detectVerticalDragGestures(
                                onDragStart = { startOffset ->
                                    isDragging = true
                                    val padPx = with(density) { verticalPadDp.toPx() }
                                    val frac = ((startOffset.y - padPx) / trackHeightPx).coerceIn(0f, 1f)
                                    dragFraction = frac
                                    val targetIdx = leadingHeaderCount + (frac * (totalCount - 1)).roundToInt()
                                    scope.launch { onScrubToLazyIndex(targetIdx) }
                                },
                                onVerticalDrag = { change, _ ->
                                    change.consume()
                                    val padPx = with(density) { verticalPadDp.toPx() }
                                    val frac = ((change.position.y - padPx) / trackHeightPx).coerceIn(0f, 1f)
                                    dragFraction = frac
                                    val targetIdx = leadingHeaderCount + (frac * (totalCount - 1)).roundToInt()
                                    scope.launch { onScrubToLazyIndex(targetIdx) }
                                },
                                onDragEnd = { isDragging = false },
                                onDragCancel = { isDragging = false }
                            )
                        }
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = 6.dp)
                            .offset { IntOffset(0, thumbOffsetY) }
                            .width(if (isDragging) 10.dp else 6.dp)
                            .height(thumbHeightDp)
                            .background(
                                color = if (isDragging) {
                                    RootExplorerSkyBlue
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                },
                                shape = RoundedCornerShape(999.dp)
                            )
                    )
                }
            }
        }
    }
}
