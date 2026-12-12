package com.danielsapps.suite1337.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.PowerManager
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import com.danielsapps.suite1337.core.music.dsp.VisualizerEnvelopeGenerator
import com.danielsapps.suite1337.core.music.dsp.VisualizerFrame
import com.danielsapps.suite1337.core.music.lyrics.LrcParser
import com.danielsapps.suite1337.core.music.lyrics.LyricsDocument
import com.danielsapps.suite1337.core.player.ActivePlayerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File

enum class PlayerSkinTheme(@param:StringRes @get:StringRes val labelRes: Int) {
    DYNAMIC_COVER_MATERIAL_YOU(R.string.music_skin_dynamic_cover),
    CLASSIC_DARK_METALLIC(R.string.music_skin_classic_dark),
    AMOLED_PITCH_BLACK(R.string.music_skin_amoled_black),
    BLURRED_COVER_BACKDROP(R.string.music_skin_blurred_backdrop);

    companion object {
        fun fromName(raw: String?): PlayerSkinTheme =
            entries.firstOrNull { it.name == raw } ?: DYNAMIC_COVER_MATERIAL_YOU
    }
}

enum class NowPlayingHeroMode(@param:StringRes @get:StringRes val labelRes: Int) {
    ALBUM_ART(R.string.music_vis_mode_art),
    BAR_SPECTRUM(R.string.music_vis_mode_bars),
    WAVEFORM(R.string.music_vis_mode_waveform),
    LYRICS(R.string.music_vis_mode_lyrics)
}

data class PlayerSkinPalette(
    val containerColor: Color,
    val contentColor: Color,
    val accentColor: Color,
    val subtleSurface: Color
)

@Composable
fun rememberPlayerSkinPalette(
    skin: PlayerSkinTheme,
    coverUri: Uri?
): PlayerSkinPalette {
    val context = LocalContext.current
    val defaultBg = MaterialTheme.colorScheme.surfaceContainerLow
    val defaultOnBg = MaterialTheme.colorScheme.onSurface
    val defaultPrimary = MaterialTheme.colorScheme.primary
    val defaultSub = MaterialTheme.colorScheme.surfaceContainerHigh

    var dynamicAccent by remember(coverUri, skin) { mutableStateOf<Color?>(null) }

    LaunchedEffect(coverUri, skin) {
        if (skin != PlayerSkinTheme.DYNAMIC_COVER_MATERIAL_YOU || coverUri == null) {
            dynamicAccent = null
            return@LaunchedEffect
        }
        dynamicAccent = withContext(Dispatchers.IO) {
            extractAccentColorOffline(context, coverUri)
        }
    }

    return remember(skin, dynamicAccent, defaultBg, defaultOnBg, defaultPrimary, defaultSub) {
        when (skin) {
            PlayerSkinTheme.AMOLED_PITCH_BLACK -> PlayerSkinPalette(
                containerColor = Color.Black,
                contentColor = Color(0xFFF3F4F6),
                accentColor = defaultPrimary,
                subtleSurface = Color(0xFF101216)
            )
            PlayerSkinTheme.CLASSIC_DARK_METALLIC -> PlayerSkinPalette(
                containerColor = Color(0xFF181C22),
                contentColor = Color(0xFFE5EAF0),
                accentColor = Color(0xFF69B7FF),
                subtleSurface = Color(0xFF232933)
            )
            PlayerSkinTheme.BLURRED_COVER_BACKDROP -> PlayerSkinPalette(
                containerColor = Color(0xFF14151A),
                contentColor = Color(0xFFF5F7FA),
                accentColor = Color(0xFF90CAF9),
                subtleSurface = Color.White.copy(alpha = 0.12f)
            )
            PlayerSkinTheme.DYNAMIC_COVER_MATERIAL_YOU -> {
                val accent = dynamicAccent ?: defaultPrimary
                val tintedBg = if (dynamicAccent != null) {
                    Color(
                        red = accent.red * 0.16f + defaultBg.red * 0.84f,
                        green = accent.green * 0.16f + defaultBg.green * 0.84f,
                        blue = accent.blue * 0.16f + defaultBg.blue * 0.84f,
                        alpha = 1f
                    )
                } else {
                    defaultBg
                }
                val content = if (tintedBg.luminance() < 0.45f) Color(0xFFF3F4F6) else defaultOnBg
                PlayerSkinPalette(
                    containerColor = tintedBg,
                    contentColor = content,
                    accentColor = accent,
                    subtleSurface = if (tintedBg.luminance() < 0.45f) {
                        Color.White.copy(alpha = 0.10f)
                    } else {
                        defaultSub
                    }
                )
            }
        }
    }
}

private fun extractAccentColorOffline(context: Context, uri: Uri): Color? = runCatching {
    val bytes = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
        val f = File(uri.path!!)
        if (f.isFile && f.length() in 1..10_000_000) f.readBytes() else return@runCatching null
    } else {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > 64 && bounds.outHeight / sample > 64) sample *= 2
    val bmp = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample }
    ) ?: return@runCatching null
    try {
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0L
        val stepX = (bmp.width / 8).coerceAtLeast(1)
        val stepY = (bmp.height / 8).coerceAtLeast(1)
        var x = 0
        while (x < bmp.width) {
            var y = 0
            while (y < bmp.height) {
                val px = bmp.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                if (maxC - minC > 24) {
                    rSum += r
                    gSum += g
                    bSum += b
                    count++
                }
                y += stepY
            }
            x += stepX
        }
        if (count == 0L) null else Color(
            red = (rSum / count).toInt(),
            green = (gSum / count).toInt(),
            blue = (bSum / count).toInt()
        )
    } finally {
        bmp.recycle()
    }
}.getOrNull()

/**
 * Zero-permission 60fps Bar Spectrum / Waveform visualizer with strict screen-off, background,
 * and hidden-view detachment plus automatic LibVLC/MIDI envelope fallback.
 */
@Composable
fun ZeroPermissionVisualizerHero(
    mode: NowPlayingHeroMode,
    isPlaying: Boolean,
    positionMs: Long,
    activeEngine: ActivePlayerEngine,
    coverUri: Uri?,
    localImageLoader: ImageLoader,
    fftSpectrumTap: LazyFftSpectrumTap?,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isScreenOn by remember {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        mutableStateOf(pm?.isInteractive != false)
    }
    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    val needsVisualizer = mode == NowPlayingHeroMode.BAR_SPECTRUM || mode == NowPlayingHeroMode.WAVEFORM
    val useRealPcmTap = needsVisualizer && activeEngine == ActivePlayerEngine.EXO_PLAYER
    val activeTap = useRealPcmTap && isPlaying && isResumed && isScreenOn

    DisposableEffect(context, lifecycleOwner, fftSpectrumTap, activeTap) {
        val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isScreenOn = false
                        fftSpectrumTap?.setEnabled(false)
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        isScreenOn = true
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            ContextCompat.registerReceiver(context, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        val observer = LifecycleEventObserver { _, event ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                fftSpectrumTap?.setEnabled(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        fftSpectrumTap?.setEnabled(activeTap)

        onDispose {
            fftSpectrumTap?.setEnabled(false)
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { context.unregisterReceiver(screenReceiver) }
        }
    }

    val pcmFrame by (fftSpectrumTap?.visualizerFrame ?: remember {
        MutableStateFlow(VisualizerFrame())
    }).collectAsStateWithLifecycle()

    // Smooth 60fps envelope fallback strictly for LibVLC / MIDI when visible and playing.
    var fallbackSeq by remember { mutableLongStateOf(0L) }
    var fallbackFrame by remember { mutableStateOf(VisualizerFrame(isEnvelopeFallback = true)) }
    val runFallback = needsVisualizer && !useRealPcmTap && isPlaying && isResumed && isScreenOn
    LaunchedEffect(runFallback, positionMs / 500L) {
        if (!runFallback) return@LaunchedEffect
        var curMs = positionMs
        while (true) {
            fallbackSeq++
            fallbackFrame = VisualizerEnvelopeGenerator.nextFrame(curMs, fallbackSeq)
            curMs += 16L
            delay(16L)
        }
    }

    val frame = if (useRealPcmTap) pcmFrame else fallbackFrame
    val barGradient = remember(accentColor) {
        Brush.verticalGradient(
            colors = listOf(accentColor, accentColor.copy(alpha = 0.40f))
        )
    }
    val wavePath = remember { Path() }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.Black.copy(alpha = 0.25f),
        modifier = modifier
            .fillMaxWidth()
            .height(190.dp)
    ) {
        when (mode) {
            NowPlayingHeroMode.ALBUM_ART -> {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    if (coverUri != null) {
                        AsyncImage(
                            model = WideFormatImageLoader.coilModelFor(coverUri),
                            imageLoader = localImageLoader,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(8.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Album,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(88.dp)
                        )
                    }
                }
            }

            NowPlayingHeroMode.BAR_SPECTRUM -> {
                Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val bars = frame.bars.size.coerceAtLeast(1)
                        val gap = 4f
                        val barW = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(2f)
                        for (i in 0 until bars) {
                            val x = i * (barW + gap)
                            val frac = if (isPlaying) frame.bars[i].coerceIn(0.04f, 1f) else 0.04f
                            val h = size.height * frac
                            drawRoundRect(
                                brush = barGradient,
                                topLeft = Offset(x, size.height - h),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                            if (isPlaying) {
                                val pk = frame.peaks.getOrElse(i) { frac }.coerceIn(frac, 1f)
                                val py = (size.height * (1f - pk)).coerceIn(0f, size.height - 3f)
                                drawRect(
                                    color = Color.White.copy(alpha = 0.85f),
                                    topLeft = Offset(x, py),
                                    size = Size(barW, 3f)
                                )
                            }
                        }
                    }
                    Surface(
                        color = Color.Black.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.align(Alignment.TopEnd)
                    ) {
                        Text(
                            text = stringResource(
                                if (useRealPcmTap) R.string.music_vis_live_pcm_badge
                                else R.string.music_vis_envelope_fallback
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    if (!isPlaying) {
                        Text(
                            text = stringResource(R.string.music_vis_paused_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }
            }

            NowPlayingHeroMode.WAVEFORM -> {
                Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val pts = frame.waveform
                        val midY = size.height * 0.5f
                        drawLine(
                            color = Color.White.copy(alpha = 0.16f),
                            start = Offset(0f, midY),
                            end = Offset(size.width, midY),
                            strokeWidth = 2f
                        )
                        if (pts.isNotEmpty()) {
                            wavePath.rewind()
                            val stepX = size.width / (pts.size - 1).coerceAtLeast(1)
                            for (i in pts.indices) {
                                val amp = if (isPlaying) pts[i].coerceIn(-1f, 1f) else 0f
                                val x = i * stepX
                                val y = midY - amp * (size.height * 0.44f)
                                if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                            }
                            drawPath(
                                path = wavePath,
                                color = accentColor,
                                style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                    }
                    Surface(
                        color = Color.Black.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.align(Alignment.TopEnd)
                    ) {
                        Text(
                            text = stringResource(
                                if (useRealPcmTap) R.string.music_vis_live_pcm_badge
                                else R.string.music_vis_envelope_fallback
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            NowPlayingHeroMode.LYRICS -> Unit
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncedLyricsPanel(
    lyrics: LyricsDocument?,
    positionMs: Long,
    userOffsetMs: Int,
    canFetchLrclib: Boolean,
    isFetchingLrclib: Boolean,
    accentColor: Color,
    contentColor: Color,
    onSeekTo: (Long) -> Unit,
    onAdjustOffsetMs: (Int) -> Unit,
    onFetchLrclib: () -> Unit,
    onGenerateSyncedLrc: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    var isProseMode by remember(lyrics?.source) {
        mutableStateOf(
            lyrics?.source == com.danielsapps.suite1337.core.music.lyrics.LyricsSource.SIDECAR_TRANSCRIPT ||
                lyrics?.source == com.danielsapps.suite1337.core.music.lyrics.LyricsSource.PODCAST_TRANSCRIPT
        )
    }
    val activeIdx = remember(lyrics, positionMs, userOffsetMs) {
        if (lyrics != null && lyrics.isSynced) {
            LrcParser.findActiveLineIndex(
                lines = lyrics.lines,
                positionMs = positionMs,
                embeddedOffsetMs = lyrics.embeddedOffsetMs,
                userOffsetMs = userOffsetMs
            )
        } else {
            -1
        }
    }
    val proseParagraphs = remember(lyrics) {
        val lines = lyrics?.lines.orEmpty()
        if (lines.isEmpty()) emptyList() else groupLyricsIntoProseParagraphs(lines)
    }
    val activeParagraphIdx = remember(proseParagraphs, activeIdx) {
        if (activeIdx < 0) -1 else proseParagraphs.indexOfFirst { p -> p.cues.any { it.lineIndex == activeIdx } }
    }

    LaunchedEffect(activeIdx, activeParagraphIdx, isProseMode) {
        if (isProseMode && activeParagraphIdx >= 0) {
            runCatching { listState.animateScrollToItem(activeParagraphIdx) }
        } else if (!isProseMode && activeIdx >= 0) {
            runCatching { listState.animateScrollToItem((activeIdx - 1).coerceAtLeast(0)) }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.music_lyrics_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = contentColor
            )
            lyrics?.let { doc ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = accentColor.copy(alpha = 0.22f)
                ) {
                    Text(
                        text = stringResource(
                            if (doc.isSynced) doc.source.labelRes else R.string.music_lyrics_unsynced_badge
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }

        if (lyrics == null || lyrics.isEmpty) {
            Text(
                text = stringResource(R.string.music_lyrics_empty),
                style = MaterialTheme.typography.bodySmall,
                color = contentColor.copy(alpha = 0.78f)
            )
        } else {
            if (lyrics.isSynced) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = !isProseMode,
                        onClick = { isProseMode = false },
                        label = { Text(stringResource(R.string.read_along_view_lines)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = isProseMode,
                        onClick = { isProseMode = true },
                        label = { Text(stringResource(R.string.read_along_view_prose)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                Text(
                    text = stringResource(R.string.music_lyrics_tap_to_seek_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = 0.68f)
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.music_lyrics_offset_label, userOffsetMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = contentColor,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    listOf(-250, -50).forEach { delta ->
                        FilterChip(
                            selected = false,
                            onClick = { onAdjustOffsetMs(userOffsetMs + delta) },
                            label = { Text(stringResource(R.string.music_lyrics_offset_step, delta)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    FilterChip(
                        selected = userOffsetMs == 0,
                        onClick = { onAdjustOffsetMs(0) },
                        label = { Text(stringResource(R.string.music_lyrics_offset_reset)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    listOf(50, 250).forEach { delta ->
                        FilterChip(
                            selected = false,
                            onClick = { onAdjustOffsetMs(userOffsetMs + delta) },
                            label = { Text(stringResource(R.string.music_lyrics_offset_step, delta)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isProseMode && lyrics.isSynced) {
                    itemsIndexed(proseParagraphs, key = { idx, _ -> "prose_$idx" }) { _, para ->
                        val annotated = remember(para, activeIdx, accentColor, contentColor) {
                            buildAnnotatedString {
                                para.cues.forEachIndexed { cIdx, cue ->
                                    if (cIdx > 0) append(' ')
                                    val start = length
                                    append(cue.text)
                                    val end = length
                                    val isCurrent = cue.lineIndex == activeIdx
                                    if (isCurrent) {
                                        addStyle(
                                            SpanStyle(
                                                background = accentColor.copy(alpha = 0.30f),
                                                fontWeight = FontWeight.SemiBold,
                                                color = contentColor
                                            ),
                                            start,
                                            end
                                        )
                                    }
                                    addStringAnnotation("CUE_TS", cue.timestampMs.toString(), start, end)
                                }
                            }
                        }
                        var textLayout by remember(annotated) { mutableStateOf<TextLayoutResult?>(null) }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyMedium,
                            color = contentColor.copy(alpha = 0.86f),
                            textAlign = TextAlign.Start,
                            onTextLayout = { textLayout = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .pointerInput(annotated) {
                                    detectTapGestures { pos ->
                                        val offset = textLayout?.getOffsetForPosition(pos) ?: return@detectTapGestures
                                        annotated.getStringAnnotations("CUE_TS", offset, offset)
                                            .firstOrNull()?.item?.toLongOrNull()?.let { ts -> onSeekTo(ts) }
                                    }
                                }
                        )
                    }
                } else {
                    itemsIndexed(lyrics.lines, key = { idx, line -> "${idx}_${line.timestampMs}" }) { idx, line ->
                        val isCurrent = lyrics.isSynced && idx == activeIdx
                        val display = line.text.ifBlank { "♪" }
                        Surface(
                            color = if (isCurrent) accentColor.copy(alpha = 0.24f) else Color.Transparent,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = if (lyrics.isSynced) 48.dp else 0.dp)
                                .clickable(enabled = lyrics.isSynced) { onSeekTo(line.timestampMs) }
                        ) {
                            Text(
                                text = display,
                                style = if (isCurrent) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCurrent) contentColor else contentColor.copy(alpha = 0.65f),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }

        if (onGenerateSyncedLrc != null) {
            OutlinedButton(
                onClick = onGenerateSyncedLrc,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = null)
                Text(
                    text = stringResource(R.string.ai_speech_action_generate_lrc),
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }
        if (canFetchLrclib) {
            OutlinedButton(
                onClick = onFetchLrclib,
                enabled = !isFetchingLrclib,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                if (isFetchingLrclib) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.music_lyrics_fetching),
                        modifier = Modifier.padding(start = 8.dp)
                    )
                } else {
                    Icon(Icons.Rounded.CloudDownload, contentDescription = null)
                    Text(
                        text = stringResource(R.string.music_lyrics_fetch_lrclib),
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        }
    }
}

private data class ProseCueSpan(
    val lineIndex: Int,
    val timestampMs: Long,
    val text: String
)

private data class ProseParagraphGroup(
    val cues: List<ProseCueSpan>
)

private fun groupLyricsIntoProseParagraphs(lines: List<com.danielsapps.suite1337.core.music.lyrics.LyricLine>): List<ProseParagraphGroup> {
    val result = ArrayList<ProseParagraphGroup>()
    var current = ArrayList<ProseCueSpan>()
    var prevTs = lines.firstOrNull()?.timestampMs ?: 0L
    lines.forEachIndexed { idx, line ->
        val clean = line.text.replace('\r', ' ').replace('\n', ' ').trim()
        if (clean.isEmpty()) return@forEachIndexed
        val gap = (line.timestampMs - prevTs).coerceAtLeast(0L)
        if (current.isNotEmpty() && (current.size >= 5 || gap >= 3_500L)) {
            result += ProseParagraphGroup(current)
            current = ArrayList()
        }
        current += ProseCueSpan(idx, line.timestampMs, clean)
        prevTs = line.timestampMs
    }
    if (current.isNotEmpty()) result += ProseParagraphGroup(current)
    return result
}
