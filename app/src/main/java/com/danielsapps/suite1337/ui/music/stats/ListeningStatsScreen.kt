package com.danielsapps.suite1337.ui.music.stats

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.stats.DailyStreakCell
import com.danielsapps.suite1337.core.music.stats.StatsRankEntry
import com.danielsapps.suite1337.core.music.stats.StatsTimeRange
import com.danielsapps.suite1337.ui.components.AppTopBar
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListeningStatsScreen(
    viewModel: ListeningStatsViewModel,
    onShareWrappedCard: (Uri) -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snap = state.snapshot

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.stats_screen_title),
                subtitle = stringResource(R.string.stats_screen_subtitle)
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatsTimeRange.entries.forEach { range ->
                        FilterChip(
                            selected = state.selectedRange == range,
                            onClick = { viewModel.selectRange(range) },
                            label = { Text(stringResource(ListeningStatsViewModel.rangeTitleRes(range))) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (state.isListenBrainzActive && (state.listenBrainzPendingCount > 0 || state.listenBrainzRateLimitSec > 0L)) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (state.listenBrainzPendingCount > 0) {
                                    Text(
                                        pluralStringResource(
                                            R.plurals.listenbrainz_pending_count,
                                            state.listenBrainzPendingCount,
                                            state.listenBrainzPendingCount
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                if (state.listenBrainzRateLimitSec > 0L) {
                                    Text(
                                        stringResource(
                                            R.string.listenbrainz_status_rate_limited,
                                            state.listenBrainzRateLimitSec
                                        ),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                            if (state.listenBrainzPendingCount > 0) {
                                OutlinedButton(
                                    onClick = viewModel::flushScrobblesNow,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Rounded.Sync, contentDescription = null)
                                    Text(
                                        stringResource(R.string.listenbrainz_flush_btn, state.listenBrainzPendingCount),
                                        modifier = Modifier.padding(start = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            state.statusMessage?.let { msg ->
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(msg.asString(context), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = viewModel::clearMessages, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.common_dismiss))
                            }
                        }
                    }
                }
            }

            if (!snap.hasData) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Icon(
                                Icons.Rounded.AutoGraph,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                stringResource(R.string.stats_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                stringResource(R.string.stats_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                return@LazyColumn
            }

            // Hero Wrapped Card
            item {
                val rangeTitle = stringResource(ListeningStatsViewModel.rangeTitleRes(snap.range))
                val personaTitle = stringResource(ListeningStatsViewModel.personaTitleRes(snap.persona))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            brush = Brush.linearGradient(
                                listOf(Color(0xFF1F1640), Color(0xFF322361), Color(0xFF0E4554))
                            ),
                            shape = RoundedCornerShape(20.dp)
                        )
                        .padding(18.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = stringResource(R.string.stats_wrapped_card_brand),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(0xFF9DF0E4)
                        )
                        Text(
                            text = stringResource(R.string.stats_wrapped_hero_title, rangeTitle),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = stringResource(R.string.stats_wrapped_persona_label, personaTitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFE0DCF5)
                        )
                        Button(
                            onClick = { viewModel.renderWrappedCardForShare(onShareWrappedCard) },
                            enabled = !state.isRenderingShareCard,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            if (state.isRenderingShareCard) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Share, contentDescription = null)
                            }
                            Text(
                                stringResource(R.string.stats_share_wrapped_btn),
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            }

            // Metric Tiles Grid
            item {
                val timeDisplay = if (snap.totalHours >= 1.0) {
                    stringResource(R.string.stats_metric_hours_val, snap.totalHours)
                } else {
                    stringResource(R.string.stats_metric_minutes_val, (snap.totalListenedMs / 60_000L).toInt())
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        StatsMetricCard(stringResource(R.string.stats_metric_hours), timeDisplay, Modifier.weight(1f))
                        StatsMetricCard(stringResource(R.string.stats_metric_plays), snap.totalPlays.toString(), Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        StatsMetricCard(
                            stringResource(R.string.stats_metric_skip_rate),
                            stringResource(R.string.stats_metric_percent_val, snap.skipRatePercent),
                            Modifier.weight(1f)
                        )
                        StatsMetricCard(
                            stringResource(R.string.stats_metric_discovery_rate),
                            stringResource(R.string.stats_metric_percent_val, snap.discoveryRatePercent),
                            Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        StatsMetricCard(
                            stringResource(R.string.stats_metric_current_streak),
                            pluralStringResource(R.plurals.stats_days_streak, snap.currentStreakDays, snap.currentStreakDays),
                            Modifier.weight(1f)
                        )
                        StatsMetricCard(
                            stringResource(R.string.stats_metric_longest_streak),
                            pluralStringResource(R.plurals.stats_days_streak, snap.longestStreakDays, snap.longestStreakDays),
                            Modifier.weight(1f)
                        )
                    }
                    StatsMetricCard(
                        stringResource(R.string.stats_metric_library_heard),
                        stringResource(R.string.stats_metric_percent_val, snap.libraryHeardPercent),
                        Modifier.fillMaxWidth()
                    )
                }
            }

            // Daily Streak Heatmap
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.stats_section_streak_heatmap),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        DailyStreakHeatmapCanvas(
                            cells = snap.dailyHeatmapCells,
                            baseColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            activeColor = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // 24-Hour Listening Clock Heatmap
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.stats_section_hour_heatmap),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        HourHistogramCanvas(
                            histogram = snap.hourHistogram,
                            barBgColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            barColor = MaterialTheme.colorScheme.tertiary
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.stats_hour_axis_start), style = MaterialTheme.typography.labelSmall)
                            Text(stringResource(R.string.stats_hour_axis_mid), style = MaterialTheme.typography.labelSmall)
                            Text(stringResource(R.string.stats_hour_axis_end), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            if (snap.topArtists.isNotEmpty()) {
                item {
                    StatsRankSectionCard(
                        title = stringResource(R.string.stats_section_top_artists),
                        entries = snap.topArtists
                    )
                }
            }
            if (snap.topAlbums.isNotEmpty()) {
                item {
                    StatsRankSectionCard(
                        title = stringResource(R.string.stats_section_top_albums),
                        entries = snap.topAlbums
                    )
                }
            }
            if (snap.topTracks.isNotEmpty()) {
                item {
                    StatsRankSectionCard(
                        title = stringResource(R.string.stats_section_top_tracks),
                        entries = snap.topTracks,
                        onPlayTrackUri = viewModel::playTrackByUri
                    )
                }
            }
            if (snap.topGenres.isNotEmpty()) {
                item {
                    StatsRankSectionCard(
                        title = stringResource(R.string.stats_section_top_genres),
                        entries = snap.topGenres
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsMetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun DailyStreakHeatmapCanvas(
    cells: List<DailyStreakCell>,
    baseColor: Color,
    activeColor: Color
) {
    val maxPlays = (cells.maxOfOrNull { it.playCount } ?: 1).coerceAtLeast(1)
    val cols = 12
    val rows = 7
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(124.dp)
    ) {
        val gap = 4.dp.toPx()
        val cellW = (size.width - gap * (cols - 1)) / cols
        val cellH = (size.height - gap * (rows - 1)) / rows
        val radius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        cells.takeLast(cols * rows).forEachIndexed { idx, cell ->
            val col = idx / rows
            val row = idx % rows
            val alpha = if (cell.playCount == 0) 1f else {
                0.28f + 0.72f * (cell.playCount.toFloat() / maxPlays.toFloat())
            }
            val color = if (cell.playCount == 0) baseColor else activeColor.copy(alpha = alpha)
            drawRoundRect(
                color = color,
                topLeft = Offset(col * (cellW + gap), row * (cellH + gap)),
                size = Size(cellW, cellH),
                cornerRadius = radius
            )
        }
    }
}

@Composable
private fun HourHistogramCanvas(
    histogram: IntArray,
    barBgColor: Color,
    barColor: Color
) {
    val maxVal = (histogram.maxOrNull() ?: 1).coerceAtLeast(1)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
    ) {
        val count = 24
        val gap = 3.dp.toPx()
        val barW = (size.width - gap * (count - 1)) / count
        val radius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        for (h in 0 until count) {
            val x = h * (barW + gap)
            drawRoundRect(
                color = barBgColor,
                topLeft = Offset(x, 0f),
                size = Size(barW, size.height),
                cornerRadius = radius
            )
            val v = histogram.getOrElse(h) { 0 }
            if (v > 0) {
                val frac = (v.toFloat() / maxVal.toFloat()).coerceIn(0.08f, 1f)
                val bh = size.height * frac
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(x, size.height - bh),
                    size = Size(barW, bh),
                    cornerRadius = radius
                )
            }
        }
    }
}

@Composable
private fun StatsRankSectionCard(
    title: String,
    entries: List<StatsRankEntry>,
    onPlayTrackUri: ((String) -> Unit)? = null
) {
    val maxPlays = (entries.maxOfOrNull { it.playCount } ?: 1).coerceAtLeast(1)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            entries.forEachIndexed { idx, entry ->
                val clickableUri = entry.trackUri?.takeIf { onPlayTrackUri != null }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (clickableUri != null) Modifier.clickable { onPlayTrackUri?.invoke(clickableUri) }
                            else Modifier
                        ),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            stringResource(R.string.stats_rank_label, idx + 1),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                entry.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val playsLabel = pluralStringResource(R.plurals.stats_plays_count, entry.playCount, entry.playCount)
                            val minsLabel = "${(entry.totalMs / 60_000L).coerceAtLeast(1L)}m"
                            val sub = if (entry.subtitle.isNotBlank()) {
                                "${entry.subtitle} • $playsLabel • $minsLabel"
                            } else {
                                stringResource(R.string.stats_rank_meta, playsLabel, minsLabel)
                            }
                            Text(
                                sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (clickableUri != null) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    LinearProgressIndicator(
                        progress = { (entry.playCount.toFloat() / maxPlays.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
