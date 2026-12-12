package com.danielsapps.suite1337.ui.explorer.viewers.epub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBlock
import com.danielsapps.suite1337.core.documents.rich.RichFootnoteDef
import com.danielsapps.suite1337.core.documents.rich.RichListItem
import com.danielsapps.suite1337.core.documents.rich.RichMathFormatter
import com.danielsapps.suite1337.core.documents.rich.RichTableAlignment
import com.danielsapps.suite1337.core.documents.rich.RichTextRun
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

/**
 * Zero-WebView native Compose M3 renderer for unified [RichDocumentBlock] AST nodes:
 * styled inline spans, interactive links / `[[WikiLinks]]`, footnotes popover sheet,
 * scrollable multi-column tables, nested lists with interactive `[ ]`/`[x]` checkboxes,
 * LTR-pinned code & math blocks, callouts, and inline images.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RichDocumentBlockList(
    blocks: List<RichDocumentBlock>,
    footnotes: Map<String, RichFootnoteDef> = emptyMap(),
    inlineImages: Map<String, Bitmap> = emptyMap(),
    textColor: Color,
    accentColor: Color,
    codeBgColor: Color,
    fontFamily: FontFamily,
    fontSizeSp: Int,
    lineHeightMultiplier: Float,
    onLinkClick: (String) -> Unit = {},
    onWikiLinkClick: (String) -> Unit = {},
    onToggleTaskLine: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
    activeHighlightBlockIndex: Int? = null,
    activeHighlightSentence: String? = null
) {
    var activeFootnote by remember { mutableStateOf<RichFootnoteDef?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        blocks.forEachIndexed { idx, block ->
            val isHighlighted = activeHighlightBlockIndex != null && activeHighlightBlockIndex == idx
            Box(
                modifier = if (isHighlighted) {
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(accentColor.copy(alpha = 0.16f))
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                } else {
                    Modifier.fillMaxWidth()
                }
            ) {
                RichDocumentBlockItem(
                    block = block,
                    inlineImages = inlineImages,
                    textColor = textColor,
                    accentColor = accentColor,
                    codeBgColor = codeBgColor,
                    fontFamily = fontFamily,
                    fontSizeSp = fontSizeSp,
                    lineHeightMultiplier = lineHeightMultiplier,
                    onLinkClick = onLinkClick,
                    onWikiLinkClick = onWikiLinkClick,
                    onFootnoteClick = { fnId ->
                        footnotes[fnId]?.let { activeFootnote = it }
                            ?: footnotes[fnId.removePrefix("fn_")]?.let { activeFootnote = it }
                    },
                    onToggleTaskLine = onToggleTaskLine,
                    highlightSentence = if (isHighlighted) activeHighlightSentence else null
                )
            }
        }
    }

    activeFootnote?.let { fn ->
        RichDocumentFootnoteSheet(
            footnote = fn,
            inlineImages = inlineImages,
            fontFamily = fontFamily,
            fontSizeSp = fontSizeSp,
            lineHeightMultiplier = lineHeightMultiplier,
            onLinkClick = onLinkClick,
            onWikiLinkClick = onWikiLinkClick,
            onDismiss = { activeFootnote = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RichDocumentFootnoteSheet(
    footnote: RichFootnoteDef,
    inlineImages: Map<String, Bitmap>,
    fontFamily: FontFamily,
    fontSizeSp: Int,
    lineHeightMultiplier: Float,
    onLinkClick: (String) -> Unit,
    onWikiLinkClick: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Note ${footnote.label}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            HorizontalDivider()
            footnote.blocks.forEach { b ->
                RichDocumentBlockItem(
                    block = b,
                    inlineImages = inlineImages,
                    textColor = MaterialTheme.colorScheme.onSurface,
                    accentColor = MaterialTheme.colorScheme.primary,
                    codeBgColor = MaterialTheme.colorScheme.surfaceVariant,
                    fontFamily = fontFamily,
                    fontSizeSp = (fontSizeSp - 1).coerceAtLeast(13),
                    lineHeightMultiplier = lineHeightMultiplier,
                    onLinkClick = onLinkClick,
                    onWikiLinkClick = onWikiLinkClick,
                    onFootnoteClick = {},
                    onToggleTaskLine = null
                )
            }
            Spacer(Modifier.heightIn(min = 8.dp))
        }
    }
}

@Composable
fun RichDocumentBlockItem(
    block: RichDocumentBlock,
    inlineImages: Map<String, Bitmap>,
    textColor: Color,
    accentColor: Color,
    codeBgColor: Color,
    fontFamily: FontFamily,
    fontSizeSp: Int,
    lineHeightMultiplier: Float,
    onLinkClick: (String) -> Unit,
    onWikiLinkClick: (String) -> Unit,
    onFootnoteClick: (String) -> Unit,
    onToggleTaskLine: ((Int) -> Unit)?,
    highlightSentence: String? = null,
    highlightCharRange: IntRange? = null,
    onCharOffsetTap: ((Int) -> Unit)? = null,
    onCharOffsetLongPress: ((Int) -> Unit)? = null
) {
    when (block) {
        is RichDocumentBlock.Heading -> {
            val scale = when (block.level) {
                1 -> 1.48f
                2 -> 1.30f
                3 -> 1.18f
                else -> 1.08f
            }
            val sizeSp = (fontSizeSp * scale).sp
            RichInlineText(
                runs = block.runs,
                textColor = textColor,
                accentColor = accentColor,
                codeBgColor = codeBgColor,
                style = TextStyle(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = sizeSp,
                    lineHeight = (fontSizeSp * scale * 1.28f).sp,
                    color = textColor
                ),
                onLinkClick = onLinkClick,
                onWikiLinkClick = onWikiLinkClick,
                onFootnoteClick = onFootnoteClick,
                modifier = Modifier.padding(top = 6.dp),
                highlightSentence = highlightSentence,
                highlightCharRange = highlightCharRange,
                onCharOffsetTap = onCharOffsetTap,
                onCharOffsetLongPress = onCharOffsetLongPress
            )
        }

        is RichDocumentBlock.Paragraph -> {
            RichInlineText(
                runs = block.runs,
                textColor = textColor,
                accentColor = accentColor,
                codeBgColor = codeBgColor,
                style = TextStyle(
                    fontFamily = fontFamily,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * lineHeightMultiplier).sp,
                    color = textColor
                ),
                onLinkClick = onLinkClick,
                onWikiLinkClick = onWikiLinkClick,
                onFootnoteClick = onFootnoteClick,
                highlightSentence = highlightSentence,
                highlightCharRange = highlightCharRange,
                onCharOffsetTap = onCharOffsetTap,
                onCharOffsetLongPress = onCharOffsetLongPress
            )
        }

        is RichDocumentBlock.BlockQuote -> {
            Row(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .heightIn(min = 24.dp)
                        .background(accentColor.copy(alpha = 0.65f), RoundedCornerShape(2.dp))
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    block.blocks.forEach { inner ->
                        RichDocumentBlockItem(
                            block = inner,
                            inlineImages = inlineImages,
                            textColor = textColor.copy(alpha = 0.85f),
                            accentColor = accentColor,
                            codeBgColor = codeBgColor,
                            fontFamily = fontFamily,
                            fontSizeSp = fontSizeSp,
                            lineHeightMultiplier = lineHeightMultiplier,
                            onLinkClick = onLinkClick,
                            onWikiLinkClick = onWikiLinkClick,
                            onFootnoteClick = onFootnoteClick,
                            onToggleTaskLine = onToggleTaskLine
                        )
                    }
                }
            }
        }

        is RichDocumentBlock.CalloutBlock -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = accentColor.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = block.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = accentColor,
                        fontWeight = FontWeight.Bold
                    )
                    block.blocks.forEach { inner ->
                        RichDocumentBlockItem(
                            block = inner,
                            inlineImages = inlineImages,
                            textColor = textColor,
                            accentColor = accentColor,
                            codeBgColor = codeBgColor,
                            fontFamily = fontFamily,
                            fontSizeSp = fontSizeSp,
                            lineHeightMultiplier = lineHeightMultiplier,
                            onLinkClick = onLinkClick,
                            onWikiLinkClick = onWikiLinkClick,
                            onFootnoteClick = onFootnoteClick,
                            onToggleTaskLine = onToggleTaskLine
                        )
                    }
                }
            }
        }

        is RichDocumentBlock.CodeBlock -> {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = codeBgColor,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (block.language.isNotBlank()) {
                            Text(
                                text = block.language,
                                style = MaterialTheme.typography.labelSmall,
                                color = textColor.copy(alpha = 0.65f),
                                modifier = Modifier.padding(bottom = 4.dp)
                            )
                        }
                        Text(
                            text = block.code,
                            fontFamily = FontFamily.Monospace,
                            fontSize = (fontSizeSp - 2).coerceAtLeast(12).sp,
                            lineHeight = ((fontSizeSp - 2).coerceAtLeast(12) * 1.4f).sp,
                            color = textColor,
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        )
                    }
                }
            }
        }

        is RichDocumentBlock.MathBlock -> {
            val formatted = remember(block.expression, block.isMathMl) {
                RichMathFormatter.format(block.expression, block.isMathMl)
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = codeBgColor.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, textColor.copy(alpha = 0.16f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = formatted,
                        fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic,
                        fontSize = (fontSizeSp + 1).sp,
                        color = textColor,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                }
            }
        }

        is RichDocumentBlock.ListBlock -> {
            RenderListItems(
                items = block.items,
                ordered = block.ordered,
                startNumber = block.startNumber,
                depth = 0,
                textColor = textColor,
                accentColor = accentColor,
                codeBgColor = codeBgColor,
                fontFamily = fontFamily,
                fontSizeSp = fontSizeSp,
                lineHeightMultiplier = lineHeightMultiplier,
                onLinkClick = onLinkClick,
                onWikiLinkClick = onWikiLinkClick,
                onFootnoteClick = onFootnoteClick,
                onToggleTaskLine = onToggleTaskLine
            )
        }

        is RichDocumentBlock.TableBlock -> {
            val hScroll = rememberScrollState()
            val borderColor = textColor.copy(alpha = 0.25f)
            Column(modifier = Modifier.fillMaxWidth()) {
                if (!block.caption.isNullOrBlank()) {
                    Text(
                        text = block.caption,
                        style = MaterialTheme.typography.labelMedium,
                        color = textColor.copy(alpha = 0.8f),
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }
                Box(modifier = Modifier.fillMaxWidth().horizontalScroll(hScroll)) {
                    Column(modifier = Modifier.border(1.dp, borderColor, RoundedCornerShape(4.dp))) {
                        if (block.headers.isNotEmpty()) {
                            Row(modifier = Modifier.background(codeBgColor)) {
                                block.headers.forEachIndexed { cIdx, cell ->
                                    val align = block.alignments.getOrElse(cIdx) { cell.alignment }
                                    Box(
                                        modifier = Modifier
                                            .width((136 * cell.colSpan).dp)
                                            .border(0.5.dp, borderColor)
                                            .padding(8.dp)
                                    ) {
                                        RichInlineText(
                                            runs = cell.runs,
                                            textColor = textColor,
                                            accentColor = accentColor,
                                            codeBgColor = codeBgColor,
                                            style = TextStyle(
                                                fontFamily = fontFamily,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = (fontSizeSp - 1).coerceAtLeast(13).sp,
                                                textAlign = align.toComposeAlign(),
                                                color = textColor
                                            ),
                                            onLinkClick = onLinkClick,
                                            onWikiLinkClick = onWikiLinkClick,
                                            onFootnoteClick = onFootnoteClick
                                        )
                                    }
                                }
                            }
                        }
                        block.rows.forEach { rowCells ->
                            Row {
                                rowCells.forEachIndexed { cIdx, cell ->
                                    val align = block.alignments.getOrElse(cIdx) { cell.alignment }
                                    Box(
                                        modifier = Modifier
                                            .width((136 * cell.colSpan).dp)
                                            .border(0.5.dp, borderColor)
                                            .padding(8.dp)
                                    ) {
                                        RichInlineText(
                                            runs = cell.runs,
                                            textColor = textColor,
                                            accentColor = accentColor,
                                            codeBgColor = codeBgColor,
                                            style = TextStyle(
                                                fontFamily = fontFamily,
                                                fontSize = (fontSizeSp - 1).coerceAtLeast(13).sp,
                                                textAlign = align.toComposeAlign(),
                                                color = textColor
                                            ),
                                            onLinkClick = onLinkClick,
                                            onWikiLinkClick = onWikiLinkClick,
                                            onFootnoteClick = onFootnoteClick
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        is RichDocumentBlock.ImageBlock -> {
            val bitmap = inlineImages[block.imageRef]
                ?: block.inlineBytes?.let { bytes ->
                    remember(bytes) {
                        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    }
                }
            if (bitmap != null && !bitmap.isRecycled) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = block.altText.ifBlank { stringResource(R.string.epub_reader_inline_image_cd) },
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                    )
                    if (!block.caption.isNullOrBlank()) {
                        Text(
                            text = block.caption,
                            style = MaterialTheme.typography.labelSmall,
                            color = textColor.copy(alpha = 0.72f),
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            } else if (block.altText.isNotBlank()) {
                Text(
                    text = "[${block.altText}]",
                    style = MaterialTheme.typography.bodySmall,
                    color = textColor.copy(alpha = 0.65f)
                )
            }
        }

        RichDocumentBlock.ThematicBreak -> {
            HorizontalDivider(
                color = textColor.copy(alpha = 0.22f),
                modifier = Modifier.padding(vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun RenderListItems(
    items: List<RichListItem>,
    ordered: Boolean,
    startNumber: Int,
    depth: Int,
    textColor: Color,
    accentColor: Color,
    codeBgColor: Color,
    fontFamily: FontFamily,
    fontSizeSp: Int,
    lineHeightMultiplier: Float,
    onLinkClick: (String) -> Unit,
    onWikiLinkClick: (String) -> Unit,
    onFootnoteClick: (String) -> Unit,
    onToggleTaskLine: ((Int) -> Unit)?,
    highlightSentence: String? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (depth * 18).dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items.forEachIndexed { idx, item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (item.checked != null && item.sourceLineIndex != null && onToggleTaskLine != null) {
                            Modifier
                                .heightIn(min = 48.dp)
                                .clickable { onToggleTaskLine(item.sourceLineIndex) }
                        } else Modifier
                    ),
                verticalAlignment = Alignment.Top
            ) {
                if (item.checked != null) {
                    Checkbox(
                        checked = item.checked,
                        onCheckedChange = if (item.sourceLineIndex != null && onToggleTaskLine != null) {
                            { onToggleTaskLine(item.sourceLineIndex) }
                        } else null,
                        modifier = Modifier.size(48.dp)
                    )
                } else {
                    Text(
                        text = if (ordered) "${startNumber + idx}." else "•",
                        style = TextStyle(
                            fontFamily = fontFamily,
                            fontSize = fontSizeSp.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        ),
                        modifier = Modifier.padding(end = 8.dp, top = 2.dp)
                    )
                }
                RichInlineText(
                    runs = item.runs,
                    textColor = if (item.checked == true) textColor.copy(alpha = 0.58f) else textColor,
                    accentColor = accentColor,
                    codeBgColor = codeBgColor,
                    style = TextStyle(
                        fontFamily = fontFamily,
                        fontSize = fontSizeSp.sp,
                        lineHeight = (fontSizeSp * lineHeightMultiplier).sp,
                        textDecoration = if (item.checked == true) TextDecoration.LineThrough else TextDecoration.None,
                        color = if (item.checked == true) textColor.copy(alpha = 0.58f) else textColor
                    ),
                    onLinkClick = onLinkClick,
                    onWikiLinkClick = onWikiLinkClick,
                    onFootnoteClick = onFootnoteClick,
                    modifier = Modifier.weight(1f).padding(top = if (item.checked != null) 10.dp else 2.dp)
                )
            }
            if (item.children.isNotEmpty()) {
                RenderListItems(
                    items = item.children,
                    ordered = false,
                    startNumber = 1,
                    depth = (depth + 1).coerceAtMost(5),
                    textColor = textColor,
                    accentColor = accentColor,
                    codeBgColor = codeBgColor,
                    fontFamily = fontFamily,
                    fontSizeSp = fontSizeSp,
                    lineHeightMultiplier = lineHeightMultiplier,
                    onLinkClick = onLinkClick,
                    onWikiLinkClick = onWikiLinkClick,
                    onFootnoteClick = onFootnoteClick,
                    onToggleTaskLine = onToggleTaskLine
                )
            }
        }
    }
}

@Composable
private fun RichInlineText(
    runs: List<RichTextRun>,
    textColor: Color,
    accentColor: Color,
    codeBgColor: Color,
    style: TextStyle,
    onLinkClick: (String) -> Unit,
    onWikiLinkClick: (String) -> Unit,
    onFootnoteClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    highlightSentence: String? = null,
    highlightCharRange: IntRange? = null,
    onCharOffsetTap: ((Int) -> Unit)? = null,
    onCharOffsetLongPress: ((Int) -> Unit)? = null
) {
    val annotated = remember(runs, textColor, accentColor, codeBgColor, style.fontSize, highlightSentence, highlightCharRange) {
        val base = buildRichAnnotatedString(runs, textColor, accentColor, codeBgColor, style.fontSize)
        if (highlightCharRange != null && !highlightCharRange.isEmpty()) {
            val start = highlightCharRange.first.coerceIn(0, base.length)
            val end = (highlightCharRange.last + 1).coerceIn(start, base.length)
            if (end > start) {
                buildAnnotatedString {
                    append(base)
                    addStyle(
                        SpanStyle(background = accentColor.copy(alpha = 0.30f), fontWeight = FontWeight.Medium),
                        start,
                        end
                    )
                }
            } else base
        } else {
            val needle = highlightSentence?.trim().orEmpty()
            if (needle.isEmpty()) {
                base
            } else {
                val idx = base.text.indexOf(needle, ignoreCase = true)
                if (idx < 0) base else buildAnnotatedString {
                    append(base)
                    addStyle(
                        SpanStyle(background = accentColor.copy(alpha = 0.28f)),
                        idx,
                        (idx + needle.length).coerceAtMost(length)
                    )
                }
            }
        }
    }
    val hasAnnotations = remember(annotated) {
        annotated.getStringAnnotations(0, annotated.length).isNotEmpty()
    }
    if (hasAnnotations || onCharOffsetTap != null || onCharOffsetLongPress != null) {
        var layoutResult by remember(annotated) { mutableStateOf<TextLayoutResult?>(null) }
        Text(
            text = annotated,
            style = style,
            onTextLayout = { layoutResult = it },
            modifier = modifier.pointerInput(annotated, onCharOffsetTap, onCharOffsetLongPress) {
                detectTapGestures(
                    onTap = { pos ->
                        val offset = layoutResult?.getOffsetForPosition(pos) ?: return@detectTapGestures
                        annotated.getStringAnnotations("FOOTNOTE", offset, offset).firstOrNull()?.let {
                            onFootnoteClick(it.item); return@detectTapGestures
                        }
                        annotated.getStringAnnotations("WIKI", offset, offset).firstOrNull()?.let {
                            onWikiLinkClick(it.item); return@detectTapGestures
                        }
                        annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.let {
                            onLinkClick(it.item); return@detectTapGestures
                        }
                        onCharOffsetTap?.invoke(offset)
                    },
                    onLongPress = if (onCharOffsetLongPress != null) {
                        { pos ->
                            val offset = layoutResult?.getOffsetForPosition(pos) ?: return@detectTapGestures
                            onCharOffsetLongPress(offset)
                        }
                    } else null
                )
            }
        )
    } else {
        Text(text = annotated, style = style, modifier = modifier)
    }
}

private fun buildRichAnnotatedString(
    runs: List<RichTextRun>,
    textColor: Color,
    accentColor: Color,
    codeBgColor: Color,
    baseFontSize: TextUnit
): AnnotatedString = buildAnnotatedString {
    runs.forEach { run ->
        val start = length
        val display = if (run.inlineMath != null && run.text.isBlank()) {
            RichMathFormatter.format(run.inlineMath)
        } else {
            run.text
        }
        append(display)
        val end = length
        if (end > start) {
            val s = run.style
            val decos = mutableListOf<TextDecoration>()
            if (s.underline || run.href != null || run.wikiTarget != null || run.footnoteId != null) {
                decos += TextDecoration.Underline
            }
            if (s.strikethrough) decos += TextDecoration.LineThrough
            val color = when {
                run.footnoteId != null || run.wikiTarget != null || run.href != null -> accentColor
                else -> textColor
            }
            addStyle(
                SpanStyle(
                    fontWeight = if (s.bold) FontWeight.Bold else null,
                    fontStyle = if (s.italic || run.inlineMath != null) FontStyle.Italic else null,
                    fontFamily = if (s.code) FontFamily.Monospace else if (run.inlineMath != null) FontFamily.Serif else null,
                    background = if (s.code) codeBgColor else Color.Unspecified,
                    fontSize = when {
                        s.superscript || s.subscript -> (baseFontSize.value * 0.76f).sp
                        s.code -> (baseFontSize.value * 0.90f).sp
                        else -> TextUnit.Unspecified
                    },
                    baselineShift = when {
                        s.superscript -> BaselineShift.Superscript
                        s.subscript -> BaselineShift.Subscript
                        else -> null
                    },
                    textDecoration = if (decos.isNotEmpty()) TextDecoration.combine(decos) else null,
                    color = color
                ),
                start,
                end
            )
            run.footnoteId?.let { addStringAnnotation("FOOTNOTE", it, start, end) }
            run.wikiTarget?.let { addStringAnnotation("WIKI", it, start, end) }
            run.href?.let { addStringAnnotation("URL", it, start, end) }
        }
    }
}

private fun RichTableAlignment.toComposeAlign(): TextAlign = when (this) {
    RichTableAlignment.START -> TextAlign.Start
    RichTableAlignment.CENTER -> TextAlign.Center
    RichTableAlignment.END -> TextAlign.End
}
