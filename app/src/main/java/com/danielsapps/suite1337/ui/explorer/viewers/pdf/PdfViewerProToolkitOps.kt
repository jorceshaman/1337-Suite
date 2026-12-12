package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.pdf.PdfDocumentSession
import com.danielsapps.suite1337.core.documents.pdf.PdfEncryptionCipher
import com.danielsapps.suite1337.core.documents.pdf.PdfNormRect
import com.danielsapps.suite1337.core.documents.pdf.PdfOutlineNode
import com.danielsapps.suite1337.core.documents.pdf.PdfPageEditSpec
import com.danielsapps.suite1337.core.documents.pdf.PdfPageRangeParser
import com.danielsapps.suite1337.core.documents.pdf.PdfPageSizePreset
import com.danielsapps.suite1337.core.documents.pdf.PdfPageToolkitEngine
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.pdf.security.PdfRedactionArea
import com.danielsapps.suite1337.core.pdf.security.PdfRedactionRequest
import com.danielsapps.suite1337.core.pdf.security.PdfSignaturePlacement
import com.danielsapps.suite1337.core.pdf.security.PdfTrueRedactionEngine
import com.danielsapps.suite1337.core.pdf.security.PdfVectorSignatureAndUnlockEngine
import com.danielsapps.suite1337.core.pdf.security.SavedPdfSignatureStamp
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Extracted Page Toolkit and RAM-only Pro PDFBox operations for [PdfViewerViewModel], keeping
 * both files comfortably under the 800-line target.
 */
internal class PdfViewerProToolkitOps(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val session: PdfDocumentSession,
    private val uiState: MutableStateFlow<PdfViewerUiState>,
    private val exportDestinationManager: ExportDestinationManager,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val activeUriProvider: () -> Uri?,
    private val sessionPasswordProvider: () -> CharArray?
) {

    suspend fun readCurrentPdfBytesInRam(): ByteArray = withContext(Dispatchers.IO) {
        val local = session.documentFile
        if (local != null && local.isFile) {
            return@withContext local.readBytes()
        }
        val uri = activeUriProvider() ?: throw IOException("No PDF source is currently loaded.")
        appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("Unable to read PDF source stream.")
    }

    suspend fun exportBytes(
        bytes: ByteArray,
        extension: String,
        mimeType: String,
        outputBaseName: String,
        tool: String
    ): Uri {
        val safeBase = outputBaseName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "document" }
        val dir = File(appContext.cacheDir, "explorer_staging/pdf_pro").apply { mkdirs() }
        val tmp = File(dir, "${safeBase}_${System.currentTimeMillis()}.$extension")
        return try {
            FileOutputStream(tmp).use {
                it.write(bytes)
                it.flush()
            }
            exportDestinationManager.exportFile(
                sourceFile = tmp,
                extension = extension,
                mimeType = mimeType,
                filenameContext = ExportFilenameContext(originalName = safeBase, tool = tool),
                useDirectDisplayName = "$safeBase.$extension"
            )
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun loadToolkitThumbnails() {
        if (!session.isOpen) return
        val count = session.pageCount.coerceAtMost(48)
        scope.launch {
            val map = LinkedHashMap<Int, Bitmap>()
            for (idx in 0 until count) {
                runCatching { map[idx] = session.renderPage(idx, maxEdgePx = 220) }
            }
            uiState.update { it.copy(toolkitThumbnails = map) }
        }
    }

    fun rotateToolkitPage(position: Int) {
        uiState.update { state ->
            val list = state.toolkitEdits.toMutableList()
            val cur = list.getOrNull(position) ?: return@update state
            list[position] = cur.copy(extraRotationDegrees = (cur.extraRotationDegrees + 90) % 360)
            state.copy(toolkitEdits = list)
        }
    }

    fun moveToolkitPage(position: Int, delta: Int) {
        uiState.update { state ->
            val target = position + delta
            if (position !in state.toolkitEdits.indices || target !in state.toolkitEdits.indices) return@update state
            val list = state.toolkitEdits.toMutableList()
            val item = list.removeAt(position)
            list.add(target, item)
            state.copy(toolkitEdits = list)
        }
    }

    fun deleteToolkitPage(position: Int) {
        uiState.update { state ->
            if (state.toolkitEdits.size <= 1 || position !in state.toolkitEdits.indices) {
                return@update state.copy(statusMessage = UiText.StringResource(R.string.pdf_toolkit_err_no_pages))
            }
            val list = state.toolkitEdits.toMutableList().apply { removeAt(position) }
            state.copy(toolkitEdits = list)
        }
    }

    fun resetToolkitEdits() {
        uiState.update { state -> state.copy(toolkitEdits = List(state.pageCount) { PdfPageEditSpec(it) }) }
    }

    fun saveToolkitEdits(outputBaseName: String) {
        if (!session.isOpen) return
        val edits = uiState.value.toolkitEdits
        if (edits.isEmpty()) {
            uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.pdf_toolkit_err_no_pages)) }
            return
        }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val base = outputBaseName.ifBlank { session.displayName.substringBeforeLast('.') + "_edited" }
                val uri = PdfPageToolkitEngine.rebuildEditedPages(
                    context = appContext,
                    session = session,
                    orderedEdits = edits,
                    exportDestinationManager = exportDestinationManager,
                    outputBaseName = base
                )
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_toolkit_status_saved, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun splitPages(rangeRaw: String, outputBaseName: String) {
        if (!session.isOpen) return
        val indices = PdfPageRangeParser.parseOneBasedRanges(rangeRaw, session.pageCount)
        if (indices.isEmpty()) {
            uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.pdf_toolkit_split_invalid, session.pageCount))
            }
            return
        }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val base = outputBaseName.ifBlank { session.displayName.substringBeforeLast('.') + "_split" }
                val uri = PdfPageToolkitEngine.splitOrExtractPages(
                    context = appContext,
                    session = session,
                    pageIndices = indices,
                    exportDestinationManager = exportDestinationManager,
                    outputBaseName = base
                )
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_toolkit_status_saved, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun exportPagesToImages(allPages: Boolean, dpi: Int, format: ImageOutputFormat) {
        if (!session.isOpen) return
        val targets = if (allPages) (0 until session.pageCount).toList() else listOf(uiState.value.currentPageIndex)
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val uris = PdfPageToolkitEngine.pdfToImages(
                    context = appContext,
                    session = session,
                    pageIndices = targets,
                    dpi = dpi,
                    format = format,
                    exportDestinationManager = exportDestinationManager,
                    baseName = session.displayName
                )
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uris.firstOrNull(),
                        statusMessage = UiText.PluralResource(R.plurals.pdf_toolkit_status_imgs_saved, uris.size, uris.size)
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun mergeQueuedPdfs(outputBaseName: String) {
        val currentFile = session.documentFile
        val sources = buildList<Pair<File?, Uri?>> {
            if (currentFile != null && session.isOpen) add(currentFile to null)
            uiState.value.mergeQueueUris.forEach { add(null to it) }
        }
        if (sources.size < 2) {
            uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.pdf_toolkit_merge_need_two)) }
            return
        }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val base = outputBaseName.ifBlank { "merged_document" }
                val uri = PdfPageToolkitEngine.mergePdfs(
                    context = appContext,
                    sourceFilesOrUris = sources,
                    exportDestinationManager = exportDestinationManager,
                    outputBaseName = base
                )
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        mergeQueueUris = emptyList(),
                        statusMessage = UiText.StringResource(R.string.pdf_toolkit_status_saved, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun convertImagesToPdf(preset: PdfPageSizePreset, embedOcr: Boolean, outputBaseName: String) {
        val uris = uiState.value.imagesToPdfUris
        if (uris.isEmpty()) return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val base = outputBaseName.ifBlank { "images_bundle" }
                val exportedUri = PdfPageToolkitEngine.imagesToPdf(
                    context = appContext,
                    imageUris = uris,
                    pageSizePreset = preset,
                    embedOcrTextLayer = embedOcr,
                    localAiImageEngine = localAiImageEngine,
                    exportDestinationManager = exportDestinationManager,
                    outputBaseName = base
                )
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        imagesToPdfUris = emptyList(),
                        lastExportedUri = exportedUri,
                        statusMessage = UiText.StringResource(R.string.pdf_toolkit_status_saved, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun loadAcroFormFields() {
        if (!session.isOpen) return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                withContext(Dispatchers.Default) {
                    PdfBoxProEngine.readAcroFormFields(appContext, bytes, sessionPasswordProvider())
                }
            }.onSuccess { fields ->
                uiState.update { it.copy(isToolkitBusy = false, acroFormFields = fields) }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun saveFilledAcroForm(
        textValues: Map<String, String>,
        checkValues: Map<String, Boolean>,
        flatten: Boolean = false,
        outputBaseName: String
    ) {
        if (!session.isOpen) return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        PdfBoxProEngine.fillAcroFormFields(
                            context = appContext,
                            sourceBytes = bytes,
                            password = sessionPasswordProvider(),
                            textUpdates = textValues,
                            checkboxUpdates = checkValues,
                            flatten = flatten,
                            outputStream = out
                        )
                    }.toByteArray()
                }
                val base = outputBaseName.ifBlank { "filled_form" }
                val uri = exportBytes(outBytes, "pdf", "application/pdf", base, tool = "pdf_form")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun saveUpdatedOutline(nodes: List<PdfOutlineNode>, outputBaseName: String) {
        if (!session.isOpen) return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        PdfBoxProEngine.writeOutline(appContext, bytes, sessionPasswordProvider(), nodes, out)
                    }.toByteArray()
                }
                val base = outputBaseName.ifBlank { "outlined_document" }
                val uri = exportBytes(outBytes, "pdf", "application/pdf", base, tool = "pdf_outline")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        outline = nodes,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun saveEncryptedPdf(
        userPassword: CharArray,
        ownerPassword: CharArray?,
        cipher: PdfEncryptionCipher,
        outputBaseName: String
    ) {
        if (!session.isOpen) {
            userPassword.fill('\u0000')
            ownerPassword?.fill('\u0000')
            return
        }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            try {
                val bytes = readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        PdfBoxProEngine.encryptPdf(
                            context = appContext,
                            sourceBytes = bytes,
                            sourcePassword = sessionPasswordProvider(),
                            newUserPassword = userPassword,
                            newOwnerPassword = ownerPassword ?: userPassword,
                            cipher = cipher,
                            outputStream = out
                        )
                    }.toByteArray()
                }
                val base = outputBaseName.ifBlank { "protected_document" }
                val uri = exportBytes(outBytes, "pdf", "application/pdf", base, tool = "pdf_encrypt")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pdf")
                    )
                }
            } catch (err: Throwable) {
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            } finally {
                userPassword.fill('\u0000')
                ownerPassword?.fill('\u0000')
            }
        }
    }

    fun saveUnlockedPdf(currentPassword: CharArray, outputBaseName: String) {
        if (!session.isOpen) {
            currentPassword.fill('\u0000')
            return
        }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            try {
                val bytes = readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        com.danielsapps.suite1337.core.pdf.security.PdfVectorSignatureAndUnlockEngine.unlockAndDecryptPdf(
                            context = appContext,
                            sourceBytes = bytes,
                            password = currentPassword,
                            outputStream = out
                        )
                    }.toByteArray()
                }
                val base = outputBaseName.ifBlank { "unlocked_document" }
                val uri = exportBytes(outBytes, "pdf", "application/pdf", base, tool = "pdf_unlock")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pdf")
                    )
                }
            } catch (err: Throwable) {
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            } finally {
                currentPassword.fill('\u0000')
            }
        }
    }

    fun extractEmbeddedImages() {
        if (!session.isOpen) return
        val stem = session.displayName.substringBeforeLast('.').ifBlank { "pdf" }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true, extractedImageCount = null) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                val imgs = withContext(Dispatchers.Default) {
                    PdfBoxProEngine.extractEmbeddedImages(appContext, bytes, sessionPasswordProvider())
                }
                var firstUri: Uri? = null
                imgs.forEach { info ->
                    if (info.bytes.isEmpty()) return@forEach
                    val ext = info.format.lowercase().let { if (it == "jpeg") "jpg" else it }
                    val mime = when (ext) {
                        "jpg" -> "image/jpeg"
                        "jp2" -> "image/jp2"
                        else -> "image/png"
                    }
                    val u = exportBytes(
                        bytes = info.bytes,
                        extension = ext,
                        mimeType = mime,
                        outputBaseName = "${stem}_p${info.pageIndex + 1}_img${info.imageIndex + 1}",
                        tool = "pdf_extract_img"
                    )
                    if (firstUri == null) firstUri = u
                }
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        extractedImageCount = imgs.size,
                        lastExportedUri = firstUri ?: it.lastExportedUri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_images_status, imgs.size)
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun verifyPdfSignatures() {
        if (!session.isOpen) return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                withContext(Dispatchers.Default) {
                    PdfBoxProEngine.verifySignatures(appContext, bytes, sessionPasswordProvider())
                }
            }.onSuccess { list ->
                uiState.update { it.copy(isToolkitBusy = false, signatureVerifications = list) }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun signPdfWithPkcs12(
        pkcs12Uri: Uri,
        keystorePassword: CharArray,
        reason: String,
        location: String,
        outputBaseName: String
    ) {
        if (!session.isOpen) {
            keystorePassword.fill('\u0000')
            return
        }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            val tempP12 = File(appContext.cacheDir, "explorer_staging/pdf_pro/sign_${System.currentTimeMillis()}.p12")
            try {
                tempP12.parentFile?.mkdirs()
                withContext(Dispatchers.IO) {
                    appContext.contentResolver.openInputStream(pkcs12Uri)?.use { inp ->
                        FileOutputStream(tempP12).use { out -> inp.copyTo(out) }
                    } ?: throw IOException("Unable to open selected PKCS#12 keystore.")
                }
                val bytes = readCurrentPdfBytesInRam()
                val signedBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        PdfBoxProEngine.signPdfWithPkcs12(
                            context = appContext,
                            sourceBytes = bytes,
                            sourcePassword = sessionPasswordProvider(),
                            pkcs12File = tempP12,
                            pkcs12Password = keystorePassword,
                            reason = reason.ifBlank { "Digitally signed in 1337 Suite" },
                            location = location,
                            outputStream = out
                        )
                    }.toByteArray()
                }
                val base = outputBaseName.ifBlank { "signed_document" }
                val uri = exportBytes(signedBytes, "pdf", "application/pdf", base, tool = "pdf_sign")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pdf")
                    )
                }
            } catch (err: Throwable) {
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            } finally {
                keystorePassword.fill('\u0000')
                runCatching { tempP12.delete() }
            }
        }
    }

    fun exportPdfA2b(title: String, author: String, outputBaseName: String) {
        if (!session.isOpen) return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        PdfBoxProEngine.exportPdfA2b(
                            context = appContext,
                            sourceBytes = bytes,
                            password = sessionPasswordProvider(),
                            title = title,
                            author = author,
                            outputStream = out
                        )
                    }.toByteArray()
                }
                val base = outputBaseName.ifBlank { "archival_pdfa2b" }
                val uri = exportBytes(outBytes, "pdf", "application/pdf", base, tool = "pdfa2b")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun placeWetInkSignature(
        item: SavedPdfSignatureStamp,
        pageIndex: Int,
        boundsNorm: PdfNormRect,
        flatten: Boolean,
        outputBaseName: String
    ) {
        if (!session.isOpen) return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        PdfVectorSignatureAndUnlockEngine.placeVectorSignaturesAndStampsOnPdf(
                            context = appContext,
                            sourceBytes = bytes,
                            password = sessionPasswordProvider(),
                            placements = listOf(PdfSignaturePlacement(pageIndex, boundsNorm, item)),
                            flattenAcroForms = flatten,
                            outputStream = out
                        )
                    }.toByteArray()
                }
                val base = outputBaseName.ifBlank { "signed_document" }
                val uri = exportBytes(outBytes, "pdf", "application/pdf", base, tool = "pdf_wet_ink")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun previewRedactionMatches(terms: List<String>, regexes: List<String>) {
        if (!session.isOpen) return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                withContext(Dispatchers.Default) {
                    PdfTrueRedactionEngine.countMatches(appContext, bytes, sessionPasswordProvider(), terms, regexes)
                }
            }.onSuccess { count ->
                uiState.update { it.copy(isToolkitBusy = false, redactionMatchCount = count) }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun applyTrueRedaction(terms: List<String>, regexes: List<String>, scrubMeta: Boolean, outputBaseName: String) {
        if (!session.isOpen) return
        val areas: List<PdfRedactionArea> = uiState.value.redactionAreas
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = readCurrentPdfBytesInRam()
                val outStream = ByteArrayOutputStream()
                val report = withContext(Dispatchers.Default) {
                    PdfTrueRedactionEngine.redactPdf(
                        context = appContext,
                        sourceBytes = bytes,
                        password = sessionPasswordProvider(),
                        request = PdfRedactionRequest(
                            areas = areas,
                            literalTerms = terms,
                            regexPatterns = regexes,
                            scrubMetadataAndXmp = scrubMeta
                        ),
                        outputStream = outStream
                    )
                }
                val base = outputBaseName.ifBlank { "redacted_document" }
                val uri = exportBytes(outStream.toByteArray(), "pdf", "application/pdf", base, tool = "pdf_redact")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        redactionAreas = emptyList(),
                        redactionMatchCount = null,
                        isRedactionBoxMode = false,
                        statusMessage = UiText.StringResource(
                            R.string.pdf_redact_done_snack,
                            report.redactedAreaCount,
                            report.textOperatorStrippedCount,
                            report.rasterImagesScrubbedCount
                        )
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }
}
