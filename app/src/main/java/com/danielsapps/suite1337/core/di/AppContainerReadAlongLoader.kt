package com.danielsapps.suite1337.core.di

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.audiobook.readalong.CompanionDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.PreTimedTranscriptReadAlongAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongDocumentAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongFormats
import com.danielsapps.suite1337.core.audiobook.readalong.ReflowableBookReadAlongAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayParser
import com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayReadAlongAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRawTextLine
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfReadAlongDocumentAdapter
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBook
import com.danielsapps.suite1337.core.documents.rich.RichHtmlAstParser
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.data.local.PdfContentHasher
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheStore
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubParserEngine
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderBookLoader
import java.io.File

/**
 * Extracted Read-Along document adapter loader keeping [AppContainerAiAndSyncWiring] well under 800 lines.
 */
internal object AppContainerReadAlongLoader {
    suspend fun load(
        appContext: Context,
        mountRegistry: MountRegistry,
        archiveManager: ArchiveManager,
        pdfOcrPageCacheStore: PdfOcrPageCacheStore,
        companion: CompanionDescriptor
    ): ReadAlongDocumentAdapter? {
        val ext = companion.formatExtension.lowercase().trimStart('.')
        val uriObj = runCatching {
            if (companion.uriOrPath.contains("://")) Uri.parse(companion.uriOrPath) else null
        }.getOrNull()
        val mountId = companion.mountId.takeIf { it.isNotBlank() }
        val path = companion.path.takeIf { it.isNotBlank() }
            ?: companion.uriOrPath.takeIf { it.startsWith("/") }

        suspend fun readUtf8(): String? {
            if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
                val fs = mountRegistry.getFileSystem(mountId) ?: return null
                return fs.openInputStream(path).use { it.bufferedReader(Charsets.UTF_8).readText() }
            }
            if (uriObj != null) {
                return appContext.contentResolver.openInputStream(uriObj)?.use {
                    it.bufferedReader(Charsets.UTF_8).readText()
                }
            }
            val file = File(companion.uriOrPath)
            return if (file.isFile) file.readText(Charsets.UTF_8) else null
        }

        if (ext == "smil") {
            val xml = readUtf8() ?: return null
            val entries = SmilMediaOverlayParser.parse(xml)
            return SmilMediaOverlayReadAlongAdapter(
                companionId = companion.companionId,
                displayTitle = companion.displayName.substringBeforeLast('.'),
                entries = entries
            )
        }
        if (ReadAlongFormats.isTranscriptExtension(ext)) {
            val raw = readUtf8() ?: return null
            return PreTimedTranscriptReadAlongAdapter.fromRawText(
                companionId = companion.companionId,
                displayTitle = companion.displayName.substringBeforeLast('.'),
                formatExtension = ext,
                rawText = raw
            )
        }
        if (ext == "pdf") {
            val pdfBytes = when {
                !mountId.isNullOrBlank() && !path.isNullOrBlank() ->
                    mountRegistry.getFileSystem(mountId)?.openInputStream(path)?.use { it.readBytes() }
                uriObj != null -> appContext.contentResolver.openInputStream(uriObj)?.use { it.readBytes() }
                else -> File(companion.uriOrPath).takeIf { it.isFile }?.readBytes()
            } ?: return null
            val docHash = PdfContentHasher.hashBytesFast(pdfBytes)
            val pageCount = runCatching {
                PdfBoxProEngine.withLoadedDocument(appContext, pdfBytes) { it.numberOfPages }
            }.getOrDefault(0)
            if (pageCount <= 0) return null
            val adapter = PdfReadAlongDocumentAdapter(
                companionId = companion.companionId,
                displayTitle = companion.displayName.substringBeforeLast('.').ifBlank { companion.displayName },
                docContentHash = docHash,
                pageCount = pageCount
            )
            for (pageIdx in 0 until pageCount) {
                val digital = runCatching {
                    PdfBoxProEngine.extractPageTextAndBoxes(appContext, pdfBytes, pageIdx)
                }.getOrDefault(emptyList())
                if (digital.isNotEmpty()) {
                    val lines = digital.mapNotNull { span ->
                        val r = span.boundsNorm.firstOrNull() ?: return@mapNotNull null
                        PdfRawTextLine(span.text, normRectF(r.left, r.top, r.right, r.bottom))
                    }
                    adapter.setPageLines(pageIdx, lines, isScannedOcr = false)
                } else {
                    val cached = pdfOcrPageCacheStore.getLinesForPage(docHash, pageIdx)
                    if (cached.isNotEmpty()) adapter.setPageLinesFromCache(pageIdx, cached)
                }
            }
            return adapter
        }
        if (ext in ReadAlongFormats.COMIC_EXTENSIONS) return null

        val lowerName = companion.displayName.lowercase().ifBlank { "book.$ext" }
        if (EpubReaderBookLoader.isDirectRichFormat(lowerName)) {
            val book = EpubReaderBookLoader.openDirectRichBook(
                appContext = appContext,
                mountRegistry = mountRegistry,
                mountId = mountId,
                path = path,
                uri = uriObj,
                resolvedName = companion.displayName.ifBlank { lowerName },
                lowerName = lowerName
            )
            return ReflowableBookReadAlongAdapter(companion.companionId, book, ext)
        }
        var stagedDir: File? = null
        val (resolvedMount, resolvedPath, dir) = EpubReaderBookLoader.resolveEpubArchiveTarget(
            appContext = appContext,
            mountRegistry = mountRegistry,
            mountId = mountId,
            path = path,
            uri = uriObj,
            onStagedDirCreated = { stagedDir = it }
        )
        val source = EpubReaderBookLoader.ArchiveBackedEpubSource(
            archiveManager = archiveManager,
            mountId = resolvedMount,
            archivePath = resolvedPath,
            archiveAliasName = companion.displayName.ifBlank { "book.epub" },
            stagedDir = dir ?: stagedDir
        )
        return source.use { src ->
            val pkg = EpubParserEngine.parsePackage(src)
            val smilItems = pkg.manifestById.values.filter {
                it.mediaType.equals("application/smil+xml", ignoreCase = true) ||
                    it.resolvedPath.endsWith(".smil", ignoreCase = true)
            }
            if (smilItems.isNotEmpty()) {
                val combined = smilItems.flatMap { item ->
                    val xml = src.readBytes(item.resolvedPath)?.toString(Charsets.UTF_8).orEmpty()
                    SmilMediaOverlayParser.parse(xml)
                }
                if (combined.isNotEmpty()) {
                    return@use SmilMediaOverlayReadAlongAdapter(
                        companionId = companion.companionId,
                        displayTitle = pkg.metadata.title.ifBlank { companion.displayName },
                        entries = combined
                    )
                }
            }
            val chapters = pkg.spine.mapIndexedNotNull { idx, sp ->
                val raw = src.readBytes(sp.resolvedPath)?.toString(Charsets.UTF_8) ?: return@mapIndexedNotNull null
                val tocTitle = pkg.toc.firstOrNull { it.spineIndex == idx }?.title.orEmpty()
                RichHtmlAstParser.parseHtmlToChapter(raw, sp.resolvedPath, tocTitle.ifBlank { "Chapter ${idx + 1}" })
            }
            val book = RichDocumentBook(
                title = pkg.metadata.title.ifBlank { companion.displayName.substringBeforeLast('.') },
                author = pkg.metadata.author,
                chapters = chapters,
                formatLabel = "EPUB"
            )
            ReflowableBookReadAlongAdapter(companion.companionId, book, "epub")
        }
    }
}
