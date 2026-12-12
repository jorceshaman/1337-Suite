package com.danielsapps.suite1337.ui.explorer.viewers.epub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.danielsapps.suite1337.core.documents.kindle.KindleUnpackerEngine
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBlock
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBook
import com.danielsapps.suite1337.core.documents.rich.RichDocumentChapter
import com.danielsapps.suite1337.core.documents.rich.RichHtmlAstParser
import com.danielsapps.suite1337.core.documents.rich.RichMarkdownAstParser
import com.danielsapps.suite1337.core.documents.rich.RichOfficeAndFb2Parsers
import com.danielsapps.suite1337.core.documents.rich.RichTextRun
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlin.math.max

/**
 * Extracted I/O and format-unpacking helper for [EpubReaderViewModel], supporting EPUB,
 * DRM-free Kindle (`.mobi`/`.azw`/`.azw3`/`.kf8`), `.fb2`/`.fb2.zip`, `.docx`, `.odt`,
 * `.md`/`.markdown`, `.html`/`.htm`/`.xhtml`, and plain `.txt` documents.
 */
internal object EpubReaderBookLoader {

    private const val MAX_EPUB_ENTRY_BYTES = 16L * 1024L * 1024L

    fun isDirectRichFormat(lowerName: String): Boolean =
        lowerName.endsWith(".mobi") ||
            lowerName.endsWith(".azw") ||
            lowerName.endsWith(".azw3") ||
            lowerName.endsWith(".kf8") ||
            lowerName.endsWith(".fb2") ||
            lowerName.endsWith(".fb2.zip") ||
            lowerName.endsWith(".docx") ||
            lowerName.endsWith(".odt") ||
            lowerName.endsWith(".html") ||
            lowerName.endsWith(".htm") ||
            lowerName.endsWith(".xhtml") ||
            lowerName.endsWith(".md") ||
            lowerName.endsWith(".markdown") ||
            lowerName.endsWith(".txt") ||
            lowerName.endsWith(".smil") ||
            lowerName.endsWith(".srt") ||
            lowerName.endsWith(".vtt") ||
            lowerName.endsWith(".lrc") ||
            lowerName.endsWith(".json")

    suspend fun openDirectRichBook(
        appContext: Context,
        mountRegistry: MountRegistry?,
        mountId: String?,
        path: String?,
        uri: Uri?,
        resolvedName: String,
        lowerName: String
    ): RichDocumentBook {
        val defaultTitle = resolvedName.substringBeforeLast('.')
        val isKindle = lowerName.endsWith(".mobi") || lowerName.endsWith(".azw") ||
            lowerName.endsWith(".azw3") || lowerName.endsWith(".kf8")
        if (isKindle && !mountId.isNullOrBlank() && !path.isNullOrBlank()) {
            val fs = mountRegistry?.getFileSystem(mountId)
            if (fs != null) {
                return KindleUnpackerEngine.unpackFromExplorer(fs, path, defaultTitle)
            }
        }
        val bytes = when {
            !mountId.isNullOrBlank() && !path.isNullOrBlank() -> {
                val fs = mountRegistry?.getFileSystem(mountId)
                    ?: throw IOException("Storage mount unavailable.")
                fs.openInputStream(path).use { it.readBytes() }
            }
            uri != null -> {
                appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IOException("Unable to open document stream.")
            }
            else -> throw IOException("No document source provided.")
        }
        return when {
            lowerName.endsWith(".smil") -> {
                val entries = com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayParser
                    .parse(bytes.toString(StandardCharsets.UTF_8))
                com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayParser
                    .toRichDocumentBook(defaultTitle, entries)
            }
            lowerName.endsWith(".srt") || lowerName.endsWith(".vtt") ||
                lowerName.endsWith(".lrc") || lowerName.endsWith(".json") -> {
                val ext = lowerName.substringAfterLast('.')
                val docId = when {
                    !mountId.isNullOrBlank() && !path.isNullOrBlank() -> "$mountId:$path"
                    uri != null -> uri.toString()
                    else -> resolvedName
                }
                com.danielsapps.suite1337.core.audiobook.readalong.PreTimedTranscriptReadAlongAdapter
                    .fromRawText(docId, defaultTitle, ext, bytes.toString(StandardCharsets.UTF_8))
                    .toProseBook()
            }
            isKindle -> KindleUnpackerEngine.unpackFromBytes(bytes, defaultTitle)
            lowerName.endsWith(".fb2.zip") -> RichOfficeAndFb2Parsers.parseFb2Zip(bytes.inputStream(), defaultTitle)
            lowerName.endsWith(".fb2") -> RichOfficeAndFb2Parsers.parseFb2(bytes, defaultTitle)
            lowerName.endsWith(".docx") -> RichOfficeAndFb2Parsers.parseDocx(bytes.inputStream(), defaultTitle)
            lowerName.endsWith(".odt") -> RichOfficeAndFb2Parsers.parseOdt(bytes.inputStream(), defaultTitle)
            lowerName.endsWith(".md") || lowerName.endsWith(".markdown") -> {
                val ch = RichMarkdownAstParser.parseMarkdownToChapter(
                    markdown = bytes.toString(StandardCharsets.UTF_8),
                    chapterId = "md_0",
                    defaultTitle = defaultTitle
                )
                RichDocumentBook(title = ch.title, chapters = listOf(ch), formatLabel = "MD")
            }
            lowerName.endsWith(".txt") -> {
                val text = bytes.toString(StandardCharsets.UTF_8)
                val paragraphs = text.split(Regex("""\r?\n\s*\r?\n"""))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { RichDocumentBlock.Paragraph(listOf(RichTextRun(it))) }
                val ch = RichDocumentChapter(id = "txt_0", title = defaultTitle, blocks = paragraphs)
                RichDocumentBook(title = defaultTitle, chapters = listOf(ch), formatLabel = "TXT")
            }
            else -> {
                val ch = RichHtmlAstParser.parseHtmlToChapter(
                    html = bytes.toString(StandardCharsets.UTF_8),
                    chapterId = "html_0",
                    defaultTitle = defaultTitle
                )
                RichDocumentBook(title = ch.title, chapters = listOf(ch), formatLabel = "HTML")
            }
        }
    }

    suspend fun resolveEpubArchiveTarget(
        appContext: Context,
        mountRegistry: MountRegistry?,
        mountId: String?,
        path: String?,
        uri: Uri?,
        onStagedDirCreated: (File) -> Unit
    ): Triple<String, String, File?> {
        return if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
            val fs = mountRegistry?.getFileSystem(mountId)
            if (fs != null && fs.providerType != ExplorerProviderType.LOCAL_DIRECT) {
                val hash = "$mountId:$path".hashCode().toUInt().toString(16)
                val dir = File(File(appContext.cacheDir, "explorer_staging"), "epub_$hash").apply {
                    deleteRecursively()
                    mkdirs()
                }
                onStagedDirCreated(dir)
                val target = File(dir, "book_container.zip")
                fs.openInputStream(path).use { input ->
                    copyStreamCooperatively(input, target)
                }
                Triple(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, target.absolutePath, dir)
            } else {
                Triple(mountId, path, null)
            }
        } else if (uri != null) {
            if (uri.scheme.equals("file", true) && !uri.path.isNullOrBlank() && File(uri.path!!).isFile) {
                Triple(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, uri.path!!, null)
            } else {
                val hash = uri.toString().hashCode().toUInt().toString(16)
                val dir = File(File(appContext.cacheDir, "explorer_staging"), "epub_$hash").apply {
                    deleteRecursively()
                    mkdirs()
                }
                onStagedDirCreated(dir)
                val target = File(dir, "book_container.zip")
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to open EPUB file.")
                input.use { s ->
                    copyStreamCooperatively(s, target)
                }
                Triple(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, target.absolutePath, dir)
            }
        } else {
            throw IOException("No EPUB source provided.")
        }
    }

    suspend fun stageSourceUriForM4b(
        appContext: Context,
        mountRegistry: MountRegistry?,
        mountId: String?,
        path: String?,
        uri: Uri?,
        fileName: String
    ): Uri? {
        if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
            val fs = mountRegistry?.getFileSystem(mountId)
            if (fs != null && fs.providerType == ExplorerProviderType.LOCAL_DIRECT && File(path).isFile) {
                return Uri.fromFile(File(path))
            }
            if (fs != null) {
                val dir = File(appContext.cacheDir, "explorer_staging/m4b_src").apply { mkdirs() }
                val ext = fileName.substringAfterLast('.', "epub")
                val out = File(dir, "src_${"$mountId:$path".hashCode().toUInt().toString(16)}.$ext")
                fs.openInputStream(path).use { inp -> copyStreamCooperatively(inp, out) }
                return Uri.fromFile(out)
            }
        }
        if (uri != null) return uri
        if (!path.isNullOrBlank() && File(path).isFile) return Uri.fromFile(File(path))
        return null
    }

    suspend fun buildReadAlongAdapterForDirectFile(
        appContext: Context,
        mountRegistry: MountRegistry?,
        mountId: String?,
        path: String?,
        uri: Uri?,
        resolvedName: String,
        lowerName: String,
        parsedBook: RichDocumentBook,
        companionId: String
    ): com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongDocumentAdapter {
        val ext = com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongFormats.extractExtension(lowerName)
        if (ext == "smil" || com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongFormats.isTranscriptExtension(ext)) {
            val raw = runCatching {
                when {
                    !mountId.isNullOrBlank() && !path.isNullOrBlank() -> {
                        mountRegistry?.getFileSystem(mountId)?.openInputStream(path)?.use { it.readBytes().toString(StandardCharsets.UTF_8) }
                    }
                    uri != null -> appContext.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(StandardCharsets.UTF_8) }
                    else -> null
                }
            }.getOrNull().orEmpty()
            val title = parsedBook.title.ifBlank { resolvedName.substringBeforeLast('.') }
            if (ext == "smil") {
                val entries = com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayParser.parse(raw)
                return com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayReadAlongAdapter(companionId, title, entries)
            }
            return com.danielsapps.suite1337.core.audiobook.readalong.PreTimedTranscriptReadAlongAdapter
                .fromRawText(companionId, title, ext, raw)
        }
        return com.danielsapps.suite1337.core.audiobook.readalong.ReflowableBookReadAlongAdapter(
            companionId = companionId,
            book = parsedBook,
            formatExtension = ext
        )
    }

    fun extractEmbeddedSmilAdapter(
        pkg: EpubBookPackage,
        source: EpubEntrySource,
        companionId: String,
        title: String
    ): com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayReadAlongAdapter? {
        val overlayIds = pkg.manifestById.values.mapNotNull { it.mediaOverlayId }.toSet()
        val smilItems = pkg.manifestById.values.filter {
            it.id in overlayIds ||
                it.mediaType.equals("application/smil+xml", ignoreCase = true) ||
                it.resolvedPath.endsWith(".smil", ignoreCase = true)
        }
        if (smilItems.isEmpty()) return null
        val entries = smilItems.flatMap { item ->
            val xml = source.readBytes(item.resolvedPath)?.toString(StandardCharsets.UTF_8).orEmpty()
            com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayParser.parse(xml)
        }
        return if (entries.isEmpty()) null else {
            com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayReadAlongAdapter(
                companionId = companionId,
                displayTitle = title,
                entries = entries
            )
        }
    }

    fun decodeBoundedBitmap(bytes: ByteArray, maxEdgePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdgePx * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    suspend fun copyStreamCooperatively(input: InputStream, target: File) {
        val buffer = ByteArray(64 * 1024)
        FileOutputStream(target).use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            out.flush()
        }
    }

    class ArchiveBackedEpubSource(
        private val archiveManager: ArchiveManager,
        private val mountId: String,
        private val archivePath: String,
        private val archiveAliasName: String,
        private val stagedDir: File?
    ) : EpubEntrySource {
        private val pathLookup: Map<String, String> by lazy {
            runBlocking {
                val entries = archiveManager.listEntries(
                    mountId = mountId,
                    archivePath = archivePath,
                    archiveName = archiveAliasName
                )
                entries.filter { !it.isDirectory }.associate { it.entryPath.lowercase() to it.entryPath }
            }
        }

        override fun listPaths(): List<String> = pathLookup.values.toList()

        override fun readBytes(entryPath: String): ByteArray? {
            val actual = pathLookup[entryPath.trimStart('/').lowercase()] ?: return null
            return runBlocking {
                runCatching {
                    archiveManager.openEntryInputStream(
                        mountId = mountId,
                        archivePath = archivePath,
                        archiveName = archiveAliasName,
                        entryPath = actual
                    ).use { input ->
                        val buffer = ByteArray(16 * 1024)
                        val out = ByteArrayOutputStream()
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_EPUB_ENTRY_BYTES) {
                                throw IOException("EPUB entry exceeds 16 MiB limit")
                            }
                            out.write(buffer, 0, read)
                        }
                        out.toByteArray()
                    }
                }.getOrNull()
            }
        }

        override fun close() {
            runCatching { stagedDir?.deleteRecursively() }
        }
    }
}
