package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.readalong.HighlightTarget
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSyncController
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongUiState
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normHeight
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normWidth
import com.danielsapps.suite1337.ui.components.StatusBadgeChip

/**
 * Observes reader lifecycle + screen on/off state for [ReadAlongSyncController] so background
 * OCR/alignment pauses immediately when the PDF viewer is hidden or the display turns off.
 */
@Composable
internal fun PdfReadAlongVisibilityEffect(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    readAlongSyncController: ReadAlongSyncController?
) {
    DisposableEffect(context, lifecycleOwner, readAlongSyncController) {
        if (readAlongSyncController == null) {
            return@DisposableEffect onDispose {}
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        var screenOn = pm?.isInteractive != false
        var isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        readAlongSyncController.setReaderVisibleAndInteractive(isResumed, screenOn)

        val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOn = false
                        readAlongSyncController.setReaderVisibleAndInteractive(false, false)
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOn = true
                        readAlongSyncController.setReaderVisibleAndInteractive(isResumed, true)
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
        val observer = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            readAlongSyncController.setReaderVisibleAndInteractive(isResumed, screenOn)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            readAlongSyncController.setReaderVisibleAndInteractive(false, screenOn)
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { context.unregisterReceiver(screenReceiver) }
        }
    }
}

/**
 * Renders crisp zoom-synchronized highlights inside the PDF page's `graphicsLayer` so active
 * [HighlightTarget.PdfPageBounds] rectangles scale and pan identically at `1.0x`–`8.0x`.
 * Keeps visuals static for `1 Hz` idle displays.
 */
@Composable
internal fun PdfReadAlongHighlightCanvas(
    target: HighlightTarget.PdfPageBounds?,
    currentPageIndex: Int,
    modifier: Modifier = Modifier
) {
    if (target == null || target.pageIndex != currentPageIndex || target.normalizedRects.isEmpty()) {
        return
    }
    val fillColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
    val strokeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
    Canvas(modifier = modifier.fillMaxSize()) {
        val strokeW = 1.5.dp.toPx()
        val radius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        for (r in target.normalizedRects) {
            val w = (r.normWidth() * size.width).coerceAtLeast(4f)
            val h = (r.normHeight() * size.height).coerceAtLeast(4f)
            val topLeft = Offset(r.left * size.width, r.top * size.height)
            drawRoundRect(
                color = fillColor,
                topLeft = topLeft,
                size = Size(w, h),
                cornerRadius = radius
            )
            drawRoundRect(
                color = strokeColor,
                topLeft = topLeft,
                size = Size(w, h),
                cornerRadius = radius,
                style = Stroke(width = strokeW)
            )
        }
    }
}

/**
 * Compact Read-Along status strip tailored for `PdfViewerScreen`, exposing:
 * - Current sync tier badge (`ReadAlongSyncTier`)
 * - Scanned OCR / rolling lookahead notice when indexing scanned pages
 * - 1-tap **"Re-center on Audio"** pill when manual zoom/pan/turn paused auto-page-turn
 * - Optional **"Pre-OCR & Sync"** button queuing Tab 2 full-PDF OCR indexing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PdfReadAlongStatusStrip(
    state: ReadAlongUiState,
    isPlaying: Boolean,
    isScannedPdf: Boolean,
    isIndexingWindow: Boolean,
    onRecenter: () -> Unit,
    onPreOcrEntirePdf: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        tonalElevation = 1.dp,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusBadgeChip(text = stringResource(state.syncTier.badgeLabelRes), maxLines = 1)
            if (isScannedPdf) {
                StatusBadgeChip(
                    text = stringResource(
                        if (isIndexingWindow) R.string.pdf_read_along_ocr_indexing_badge
                        else R.string.pdf_read_along_ocr_cached_badge
                    ),
                    maxLines = 1
                )
            }
            if (isPlaying && state.isAligningActiveChapter) {
                Text(
                    text = stringResource(R.string.read_along_aligning_active),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
            if (state.autoScrollPausedByUser) {
                FilledTonalButton(
                    onClick = onRecenter,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(
                        text = stringResource(R.string.read_along_recenter_btn),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isScannedPdf) {
                OutlinedButton(
                    onClick = onPreOcrEntirePdf,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.DocumentScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(
                        text = stringResource(R.string.pdf_read_along_pre_ocr_btn),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** Modal sheet host for Watermark/Bates, `.pptx`/Long Image, and In-Place Overlay Translation. */
@Composable
internal fun PdfCamScannerSheetsHost(
    viewModel: PdfViewerViewModel,
    state: PdfViewerUiState,
    availableAiTargets: List<com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget>,
    overlayPreviewBmp: android.graphics.Bitmap?,
    isTranslatingOverlay: Boolean,
    showWatermarkSheet: Boolean,
    showPptxLongSheet: Boolean,
    showOverlayTranslateSheet: Boolean,
    onDismissWatermark: () -> Unit,
    onDismissPptxLong: () -> Unit,
    onDismissOverlayTranslate: () -> Unit,
    onOpenExportedUri: (android.net.Uri) -> Unit
) {
    if (showWatermarkSheet) {
        PdfWatermarkAndBatesSheet(
            baseFileName = state.displayName,
            pageCount = state.pageCount,
            isBusy = state.isToolkitBusy,
            lastExportedUri = state.lastExportedUri,
            onApply = viewModel::applyWatermarkAndBates,
            onOpenExported = { onDismissWatermark(); onOpenExportedUri(it) },
            onDismiss = onDismissWatermark
        )
    }
    if (showPptxLongSheet) {
        PdfLongImageAndPptxSheet(
            baseFileName = state.displayName,
            pageCount = state.pageCount,
            initialScript = state.selectedOcrScript,
            isBusy = state.isToolkitBusy,
            lastExportedUri = state.lastExportedUri,
            onExportPptx = viewModel::exportEditablePptx,
            onExportDocx = viewModel::exportEditableDocx,
            onExportXlsx = viewModel::exportEditableXlsx,
            onExportLongImage = viewModel::exportLongImage,
            onOpenExported = { onDismissPptxLong(); onOpenExportedUri(it) },
            onDismiss = onDismissPptxLong
        )
    }
    if (showOverlayTranslateSheet) {
        PdfOverlayTranslationSheet(
            baseFileName = state.displayName,
            availableTargets = availableAiTargets,
            previewBitmap = overlayPreviewBmp,
            isTranslating = isTranslatingOverlay,
            isExporting = state.isToolkitBusy,
            onTranslatePage = viewModel::generateOverlayTranslatedPreview,
            onExportOverlay = viewModel::exportOverlayTranslation,
            onDismiss = {
                viewModel.clearOverlayPreview()
                onDismissOverlayTranslate()
            }
        )
    }
}
