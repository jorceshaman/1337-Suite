package com.danielsapps.suite1337.ui.explorer.viewers.telephony

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.telephony.CallLogRecord
import com.danielsapps.suite1337.core.backup.telephony.SyncTechXmlStreamReader
import com.danielsapps.suite1337.core.backup.telephony.TelephonyArchivePackaging
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupRules
import com.danielsapps.suite1337.core.backup.telephony.TelephonyConversationExporter
import com.danielsapps.suite1337.core.backup.telephony.TelephonyConversationMessage
import com.danielsapps.suite1337.core.backup.telephony.TelephonyMmsMediaExtractor
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.ui.UiText
import java.io.File
import java.io.FileOutputStream
import java.util.Arrays
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TelephonyThreadSummary(
    val threadKey: String,
    val displayTitle: String,
    val address: String,
    val lastSnippet: String,
    val lastDateMs: Long,
    val messageCount: Int
)

data class TelephonyBackupViewerUiState(
    val fileName: String = "",
    val isCallsBackup: Boolean = false,
    val isLoading: Boolean = false,
    val needsPassword: Boolean = false,
    val errorText: String? = null,
    val snackbarMessage: UiText? = null,
    val threads: List<TelephonyThreadSummary> = emptyList(),
    val selectedThreadKey: String? = null,
    val activeMessages: List<TelephonyConversationMessage> = emptyList(),
    val calls: List<CallLogRecord> = emptyList(),
    val searchQuery: String = "",
    val stagedFile: File? = null
)

class TelephonyBackupViewerViewModel(
    private val appContext: Context,
    private val mountRegistry: MountRegistry,
    private val archiveManager: ArchiveManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(TelephonyBackupViewerUiState())
    val uiState: StateFlow<TelephonyBackupViewerUiState> = _uiState.asStateFlow()

    private val messagesByThread = LinkedHashMap<String, MutableList<TelephonyConversationMessage>>()
    private val allCalls = mutableListOf<CallLogRecord>()
    private var cachedPassword: CharArray? = null
    private var tempStageDir: File = File(appContext.cacheDir, "tb_viewer_${UUID.randomUUID().toString().take(8)}")

    fun load(mountId: String?, path: String?, uri: Uri?, displayName: String?) {
        val name = displayName?.takeIf { it.isNotBlank() }
            ?: path?.substringAfterLast('/')
            ?: uri?.lastPathSegment?.substringAfterLast('/')
            ?: "backup.xml"
        val isCalls = TelephonyBackupRules.isCallLogBackupFileName(name)
        _uiState.update { it.copy(fileName = name, isCallsBackup = isCalls, isLoading = true, errorText = null, needsPassword = false) }
        viewModelScope.launch {
            val localFile = runCatching { stageInput(mountId, path, uri, name) }.getOrNull()
            if (localFile == null || !localFile.isFile) {
                _uiState.update { it.copy(isLoading = false, errorText = "Could not open $name") }
                return@launch
            }
            _uiState.update { it.copy(stagedFile = localFile) }
            parseFile(localFile, cachedPassword)
        }
    }

    fun unlockWithPassword(password: CharArray) {
        cachedPassword?.let { Arrays.fill(it, '\u0000') }
        cachedPassword = password.copyOf()
        Arrays.fill(password, '\u0000')
        val file = _uiState.value.stagedFile ?: return
        viewModelScope.launch { parseFile(file, cachedPassword) }
    }

    fun selectThread(threadKey: String?) {
        _uiState.update { cur ->
            val msgs = if (threadKey == null) emptyList() else messagesByThread[threadKey].orEmpty()
            cur.copy(selectedThreadKey = threadKey, activeMessages = filterMessages(msgs, cur.searchQuery))
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { cur ->
            if (cur.isCallsBackup) {
                val filteredCalls = if (query.isBlank()) allCalls.toList() else allCalls.filter {
                    it.number.contains(query, true) || it.contactName.contains(query, true)
                }
                cur.copy(searchQuery = query, calls = filteredCalls)
            } else if (cur.selectedThreadKey != null) {
                val msgs = messagesByThread[cur.selectedThreadKey].orEmpty()
                cur.copy(searchQuery = query, activeMessages = filterMessages(msgs, query))
            } else {
                cur.copy(searchQuery = query, threads = buildThreadSummaries(query))
            }
        }
    }

    fun extractAllMmsMedia() {
        val file = _uiState.value.stagedFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val outDir = File(
                File(TelephonyBackupRules.DEFAULT_LOCAL_FOLDER_PATH),
                "Extracted_${file.nameWithoutExtension}"
            )
            runCatching {
                TelephonyMmsMediaExtractor.extractAllMedia(
                    backupFile = file,
                    outputDir = outDir,
                    passphrase = cachedPassword,
                    archiveManager = archiveManager,
                    tempDir = tempStageDir
                )
            }.onSuccess { summary ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        snackbarMessage = UiText.StringResource(
                            R.string.telephony_viewer_extracted_result,
                            summary.extractedCount,
                            outDir.absolutePath
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorText = err.message) }
            }
        }
    }

    fun exportConversation(targetId: String) {
        val st = _uiState.value
        val file = st.stagedFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val ext = when (targetId) {
                FormatConversionRegistry.TELEPHONY_PDF -> "pdf"
                FormatConversionRegistry.TELEPHONY_HTML -> "html"
                FormatConversionRegistry.TELEPHONY_CSV -> "csv"
                else -> "json"
            }
            val outDir = File(TelephonyBackupRules.DEFAULT_LOCAL_FOLDER_PATH, "Exports").apply { mkdirs() }
            val stem = (st.selectedThreadKey?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: file.nameWithoutExtension).take(48)
            val outFile = File(outDir, "${stem}_${System.currentTimeMillis()}.$ext")
            runCatching {
                withContext(Dispatchers.IO) {
                    if (st.selectedThreadKey != null && !st.isCallsBackup) {
                        val msgs = messagesByThread[st.selectedThreadKey].orEmpty()
                        FileOutputStream(outFile).use { fos ->
                            when (targetId) {
                                FormatConversionRegistry.TELEPHONY_PDF ->
                                    TelephonyConversationExporter.exportMessagesToPdf(appContext, st.selectedThreadKey, msgs, fos)
                                FormatConversionRegistry.TELEPHONY_HTML ->
                                    TelephonyConversationExporter.exportMessagesToHtml(st.selectedThreadKey, msgs, fos)
                                FormatConversionRegistry.TELEPHONY_CSV ->
                                    TelephonyConversationExporter.exportMessagesToCsv(msgs, fos)
                                else -> TelephonyConversationExporter.exportMessagesToJson(msgs, fos)
                            }
                        }
                    } else {
                        TelephonyConversationExporter.convertStagedBackup(
                            context = appContext,
                            stagedFile = file,
                            targetId = targetId,
                            passphrase = cachedPassword,
                            archiveManager = archiveManager,
                            outFile = outFile
                        )
                    }
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        snackbarMessage = UiText.StringResource(R.string.telephony_viewer_exported_result, outFile.name)
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorText = err.message) }
            }
        }
    }

    fun openAttachment(
        messageDateMs: Long,
        attachmentName: String,
        onReady: (File, String) -> Unit
    ) {
        val file = _uiState.value.stagedFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val outDir = File(tempStageDir, "open_att").apply { mkdirs() }
                    var matchedFile: File? = null
                    var matchedMime = "application/octet-stream"
                    TelephonyArchivePackaging.openBackupXmlStream(file, cachedPassword, archiveManager, tempStageDir).use { handle ->
                        SyncTechXmlStreamReader.readSmses(
                            input = handle.inputStream,
                            partTempDir = outDir,
                            onMms = { mms ->
                                for ((idx, part) in mms.parts.withIndex()) {
                                    val src = part.binarySource as? com.danielsapps.suite1337.core.backup.telephony.MmsBinarySource.TempFile
                                    if (src == null) continue
                                    val candidateName = part.preferredFileName(idx + 1)
                                    if (matchedFile == null && mms.dateMs == messageDateMs && candidateName == attachmentName && src.file.isFile) {
                                        val named = File(outDir, candidateName)
                                        if (named.exists() && named != src.file) named.delete()
                                        src.file.renameTo(named)
                                        if (mms.dateMs > 0L) named.setLastModified(mms.dateMs)
                                        matchedFile = named
                                        matchedMime = part.contentType
                                    } else {
                                        runCatching { src.file.delete() }
                                    }
                                }
                            }
                        )
                    }
                    val found = matchedFile ?: throw IllegalStateException("Attachment not found: $attachmentName")
                    found to matchedMime
                }
            }
            result.onSuccess { (f, mime) ->
                _uiState.update { it.copy(isLoading = false) }
                onReady(f, mime)
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorText = err.message) }
            }
        }
    }

    fun clearSnackbar() = _uiState.update { it.copy(snackbarMessage = null) }

    private suspend fun parseFile(file: File, passphrase: CharArray?) = withContext(Dispatchers.IO) {
        messagesByThread.clear()
        allCalls.clear()
        _uiState.update { it.copy(isLoading = true, needsPassword = false, errorText = null) }
        try {
            TelephonyArchivePackaging.openBackupXmlStream(file, passphrase, archiveManager, tempStageDir).use { handle ->
                if (_uiState.value.isCallsBackup) {
                    SyncTechXmlStreamReader.readCalls(handle.inputStream) { call -> allCalls += call }
                    allCalls.sortByDescending { it.dateMs }
                    _uiState.update { it.copy(isLoading = false, calls = allCalls.toList()) }
                } else {
                    SyncTechXmlStreamReader.readSmses(
                        input = handle.inputStream,
                        partTempDir = null,
                        onSms = { sms ->
                            val key = TelephonyBackupRules.normalizeAddress(sms.address).ifBlank { sms.address.ifBlank { "unknown" } }
                            messagesByThread.getOrPut(key) { mutableListOf() } += TelephonyConversationMessage(
                                isMms = false,
                                isOutgoing = sms.type == 2 || sms.type == 4 || sms.type == 6,
                                address = sms.address,
                                contactName = sms.contactName,
                                dateMs = sms.dateMs,
                                body = sms.body
                            )
                        },
                        onMms = { mms ->
                            val effAddr = mms.effectiveAddress
                            val key = TelephonyBackupRules.normalizeAddress(effAddr).ifBlank { effAddr.ifBlank { "mms" } }
                            val atts = mms.parts.filter { !it.isSmil && !it.isPlainText }
                                .mapIndexed { i, p -> p.preferredFileName(i + 1) }
                            messagesByThread.getOrPut(key) { mutableListOf() } += TelephonyConversationMessage(
                                isMms = true,
                                isOutgoing = mms.msgBox == 2 || mms.msgBox == 4,
                                address = effAddr,
                                contactName = mms.contactName,
                                dateMs = mms.dateMs,
                                body = mms.displayBody,
                                attachments = atts,
                                trId = mms.trId
                            )
                        }
                    )
                    messagesByThread.values.forEach { list -> list.sortBy { it.dateMs } }
                    _uiState.update { it.copy(isLoading = false, threads = buildThreadSummaries(it.searchQuery)) }
                }
            }
        } catch (_: ArchivePasswordRequiredException) {
            _uiState.update { it.copy(isLoading = false, needsPassword = true) }
        } catch (t: Throwable) {
            _uiState.update { it.copy(isLoading = false, errorText = t.message ?: "Failed to parse backup.") }
        }
    }

    private fun buildThreadSummaries(query: String): List<TelephonyThreadSummary> =
        messagesByThread.entries.mapNotNull { (key, list) ->
            val last = list.lastOrNull() ?: return@mapNotNull null
            val title = list.firstOrNull { it.contactName != TelephonyBackupRules.UNKNOWN_CONTACT && it.contactName.isNotBlank() }?.contactName
                ?: last.address.ifBlank { key }
            if (query.isNotBlank() &&
                !title.contains(query, true) &&
                !last.address.contains(query, true) &&
                list.none { it.body.contains(query, true) }
            ) return@mapNotNull null
            TelephonyThreadSummary(
                threadKey = key,
                displayTitle = title,
                address = last.address,
                lastSnippet = last.body.ifBlank { last.attachments.joinToString(", ") },
                lastDateMs = last.dateMs,
                messageCount = list.size
            )
        }.sortedByDescending { it.lastDateMs }

    private fun filterMessages(msgs: List<TelephonyConversationMessage>, query: String): List<TelephonyConversationMessage> =
        if (query.isBlank()) msgs else msgs.filter {
            it.body.contains(query, true) || it.attachments.any { a -> a.contains(query, true) }
        }

    private suspend fun stageInput(mountId: String?, path: String?, uri: Uri?, name: String): File =
        withContext(Dispatchers.IO) {
            tempStageDir.mkdirs()
            if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
                val fs = mountRegistry.getFileSystem(mountId)
                if (fs != null) {
                    if (fs.providerType.isLocal && File(path).isFile) return@withContext File(path)
                    val dst = File(tempStageDir, name)
                    fs.openInputStream(path).use { inp ->
                        FileOutputStream(dst).use { out -> inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES) }
                    }
                    return@withContext dst
                }
            }
            if (!path.isNullOrBlank() && File(path).isFile) return@withContext File(path)
            if (uri != null) {
                if (uri.scheme == "file" && uri.path != null) return@withContext File(uri.path!!)
                val dst = File(tempStageDir, name)
                appContext.contentResolver.openInputStream(uri)?.use { inp ->
                    FileOutputStream(dst).use { out -> inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES) }
                }
                return@withContext dst
            }
            throw IllegalArgumentException("No backup source provided")
        }

    override fun onCleared() {
        super.onCleared()
        cachedPassword?.let { Arrays.fill(it, '\u0000') }
        runCatching { tempStageDir.deleteRecursively() }
    }

    companion object {
        fun factory(
            context: Context,
            mountRegistry: MountRegistry,
            archiveManager: ArchiveManager
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TelephonyBackupViewerViewModel(context.applicationContext, mountRegistry, archiveManager) as T
        }
    }
}
