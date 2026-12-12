package com.danielsapps.suite1337.ui.explorer.viewers

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.viewers.HexByteInterpretation
import com.danielsapps.suite1337.core.explorer.viewers.HexPagedReader
import com.danielsapps.suite1337.core.explorer.viewers.HexRow
import com.danielsapps.suite1337.core.explorer.viewers.MagicSignatureInfo
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

data class HexViewerUiState(
    val hasFile: Boolean = false,
    val fileName: String = "",
    val displayPath: String = "",
    val fileLengthBytes: Long = 0L,
    val windowStartRow: Long = 0L,
    val windowRowCount: Int = 0,
    val visibleRows: Map<Long, HexRow> = emptyMap(),
    val magicInfo: MagicSignatureInfo? = null,
    val isLoading: Boolean = false,
    val selectedOffset: Long? = null,
    val selectedInterpretation: HexByteInterpretation? = null,
    val isSearchVisible: Boolean = false,
    val searchQuery: String = "",
    val searchIsHexMode: Boolean = false,
    val isSearching: Boolean = false,
    val searchProgressFraction: Float = 0f,
    val lastMatchOffset: Long? = null,
    val lastMatchLength: Int = 0,
    val scrollRequestRowIndex: Int? = null,
    val scrollRequestVersion: Int = 0,
    val readerVersion: Int = 0,
    val errorMessage: UiText? = null,
    val statusMessage: UiText? = null
)

class HexViewerViewModel(
    private val appContext: Context,
    private val mountRegistry: MountRegistry
) : ViewModel() {

    private val _uiState = MutableStateFlow(HexViewerUiState())
    val uiState: StateFlow<HexViewerUiState> = _uiState.asStateFlow()

    private var reader: HexPagedReader? = null
    private var tempStagedFile: File? = null
    private var openJob: Job? = null
    private var searchJob: Job? = null
    private var selectJob: Job? = null
    private var jumpJob: Job? = null
    private var prefetchJob: Job? = null

    fun loadTarget(
        mountId: String?,
        path: String?,
        uri: Uri?,
        fileNameHint: String? = null
    ) {
        if (mountId.isNullOrBlank() && path.isNullOrBlank() && uri == null) return
        val resolvedName = fileNameHint?.takeIf { it.isNotBlank() }
            ?: path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: uri?.let(::resolveDisplayNameFromUri)
            ?: appContext.getString(R.string.hex_default_filename)

        openJob?.cancel()
        searchJob?.cancel()
        selectJob?.cancel()
        jumpJob?.cancel()
        prefetchJob?.cancel()
        openJob = viewModelScope.launch {
            _uiState.value = HexViewerUiState(
                hasFile = true,
                fileName = resolvedName,
                displayPath = path ?: uri?.toString().orEmpty(),
                isLoading = true
            )
            try {
                closeResourcesIo()
                val loaded = withContext(Dispatchers.IO) {
                    val raf = if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
                        val fs = mountRegistry.getFileSystem(mountId)
                            ?: throw IOException(appContext.getString(R.string.hex_err_mount_unavailable))
                        fs.openRandomAccess(path)
                    } else if (uri != null) {
                        openUriRandomAccess(uri)
                    } else {
                        throw IllegalArgumentException(appContext.getString(R.string.hex_err_no_target))
                    }
                    val paged = HexPagedReader(raf)
                    val magic = paged.inspectMagicHeader()
                    val initialInterp = if (paged.fileLength > 0L) paged.decodeValueAt(0L) else null
                    val initialRows = loadRowRangeLocked(paged, startRow = 0L, rowCount = INITIAL_PREFETCH_ROWS)
                    LoadOpenResult(paged, magic, initialInterp, initialRows)
                }
                val paged = loaded.paged
                reader = paged
                val totalRows = (paged.fileLength + HexPagedReader.BYTES_PER_ROW - 1) / HexPagedReader.BYTES_PER_ROW
                val windowCount = totalRows.coerceAtMost(MAX_WINDOW_ROWS).toInt()
                _uiState.update { state ->
                    state.copy(
                        hasFile = true,
                        isLoading = false,
                        fileLengthBytes = paged.fileLength,
                        windowStartRow = 0L,
                        windowRowCount = windowCount,
                        visibleRows = loaded.initialRows,
                        magicInfo = loaded.magic,
                        selectedOffset = if (paged.fileLength > 0L) 0L else null,
                        selectedInterpretation = loaded.initialInterp,
                        readerVersion = state.readerVersion + 1,
                        errorMessage = null
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    private data class LoadOpenResult(
        val paged: HexPagedReader,
        val magic: MagicSignatureInfo?,
        val initialInterp: HexByteInterpretation?,
        val initialRows: Map<Long, HexRow>
    )

    private fun loadRowRangeLocked(
        r: HexPagedReader,
        startRow: Long,
        rowCount: Int
    ): Map<Long, HexRow> {
        val totalRows = (r.fileLength + HexPagedReader.BYTES_PER_ROW - 1) / HexPagedReader.BYTES_PER_ROW
        val from = startRow.coerceAtLeast(0L)
        val toExclusive = (from + rowCount).coerceAtMost(totalRows)
        if (from >= toExclusive) return emptyMap()
        val result = LinkedHashMap<Long, HexRow>((toExclusive - from).toInt())
        var rowIdx = from
        while (rowIdx < toExclusive) {
            result[rowIdx] = r.readRow(rowIdx * HexPagedReader.BYTES_PER_ROW)
            rowIdx++
        }
        return result
    }

    fun prefetchWindowRows(firstVisibleWindowIndex: Int) {
        val r = reader ?: return
        val snapshot = _uiState.value
        if (snapshot.windowRowCount <= 0) return
        val centerGlobalRow = (snapshot.windowStartRow + firstVisibleWindowIndex).coerceAtLeast(0L)
        val startGlobalRow = (centerGlobalRow - PREFETCH_BEHIND_ROWS).coerceAtLeast(snapshot.windowStartRow)
        val missingAny = (0 until PREFETCH_WINDOW_SIZE).any { idx ->
            val targetRow = startGlobalRow + idx
            targetRow < snapshot.windowStartRow + snapshot.windowRowCount &&
                targetRow !in snapshot.visibleRows
        }
        if (!missingAny && snapshot.visibleRows.size <= MAX_CACHED_ROWS) return

        val expectedVersion = snapshot.readerVersion
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                loadRowRangeLocked(r, startGlobalRow, PREFETCH_WINDOW_SIZE)
            }
            _uiState.update { current ->
                if (current.readerVersion != expectedVersion) return@update current
                val keepMin = (centerGlobalRow - (MAX_CACHED_ROWS / 2)).coerceAtLeast(current.windowStartRow)
                val keepMax = keepMin + MAX_CACHED_ROWS
                val pruned = LinkedHashMap<Long, HexRow>(current.visibleRows.size + loaded.size)
                current.visibleRows.forEach { (k, v) ->
                    if (k in keepMin..keepMax) pruned[k] = v
                }
                pruned.putAll(loaded)
                current.copy(visibleRows = pruned)
            }
        }
    }

    fun selectByteOffset(offset: Long) {
        val r = reader ?: return
        if (offset < 0L || offset >= r.fileLength) return
        val expectedVersion = _uiState.value.readerVersion
        selectJob?.cancel()
        selectJob = viewModelScope.launch {
            val interp = withContext(Dispatchers.IO) { r.decodeValueAt(offset) }
            _uiState.update { current ->
                if (current.readerVersion != expectedVersion) current
                else current.copy(selectedOffset = offset, selectedInterpretation = interp)
            }
        }
    }

    fun jumpToOffsetInput(rawInput: String) {
        val r = reader ?: return
        val parsed = HexPagedReader.parseOffsetInput(rawInput, r.fileLength)
        if (parsed == null) {
            _uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.hex_err_invalid_offset))
            }
            return
        }
        jumpToByteOffset(parsed)
    }

    fun jumpToByteOffset(targetOffset: Long) {
        val r = reader ?: return
        if (r.fileLength <= 0L) return
        val clamped = targetOffset.coerceIn(0L, r.fileLength - 1)
        val totalRows = (r.fileLength + HexPagedReader.BYTES_PER_ROW - 1) / HexPagedReader.BYTES_PER_ROW
        val targetRow = clamped / HexPagedReader.BYTES_PER_ROW

        val currentStart = _uiState.value.windowStartRow
        val currentEnd = currentStart + _uiState.value.windowRowCount
        val (newStart, newCount) = if (targetRow in currentStart until currentEnd) {
            currentStart to _uiState.value.windowRowCount
        } else {
            val anchoredStart = (targetRow - (MAX_WINDOW_ROWS / 4)).coerceAtLeast(0L)
            val remainingRows = (totalRows - anchoredStart).coerceAtLeast(0L)
            anchoredStart to remainingRows.coerceAtMost(MAX_WINDOW_ROWS).toInt()
        }

        val expectedVersion = _uiState.value.readerVersion
        jumpJob?.cancel()
        jumpJob = viewModelScope.launch {
            val (interp, prefetched) = withContext(Dispatchers.IO) {
                val i = r.decodeValueAt(clamped)
                val fetchStart = (targetRow - PREFETCH_BEHIND_ROWS).coerceAtLeast(newStart)
                val rows = loadRowRangeLocked(r, fetchStart, PREFETCH_WINDOW_SIZE)
                i to rows
            }
            _uiState.update { current ->
                if (current.readerVersion != expectedVersion) return@update current
                val nextRows = if (newStart != current.windowStartRow) {
                    prefetched
                } else {
                    current.visibleRows + prefetched
                }
                current.copy(
                    windowStartRow = newStart,
                    windowRowCount = newCount,
                    visibleRows = nextRows,
                    selectedOffset = clamped,
                    selectedInterpretation = interp,
                    scrollRequestRowIndex = (targetRow - newStart).toInt().coerceIn(0, (newCount - 1).coerceAtLeast(0)),
                    scrollRequestVersion = current.scrollRequestVersion + 1
                )
            }
        }
    }

    fun toggleSearchBar() {
        _uiState.update { it.copy(isSearchVisible = !it.isSearchVisible) }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setSearchHexMode(hexMode: Boolean) {
        _uiState.update { it.copy(searchIsHexMode = hexMode) }
    }

    fun cancelSearch() {
        searchJob?.cancel()
        _uiState.update { it.copy(isSearching = false, searchProgressFraction = 0f) }
    }

    fun searchNext(forward: Boolean = true) {
        val r = reader ?: return
        val query = _uiState.value.searchQuery
        val pattern: ByteArray = if (_uiState.value.searchIsHexMode) {
            HexPagedReader.parseHexPattern(query) ?: run {
                _uiState.update {
                    it.copy(statusMessage = UiText.StringResource(R.string.hex_err_invalid_bytes))
                }
                return
            }
        } else {
            if (query.isEmpty()) return
            query.toByteArray(StandardCharsets.UTF_8)
        }

        val startAt = if (forward) {
            ((_uiState.value.selectedOffset ?: -1L) + 1L).coerceAtLeast(0L)
        } else {
            ((_uiState.value.selectedOffset ?: r.fileLength) - 1L).coerceAtLeast(0L)
        }

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true, searchProgressFraction = 0f) }
            try {
                val foundOffset = r.searchSequence(
                    pattern = pattern,
                    startOffset = startAt,
                    forward = forward,
                    onProgress = { done, total ->
                        val frac = if (total > 0L) (done.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
                        _uiState.update { it.copy(searchProgressFraction = frac) }
                    }
                )
                _uiState.update { it.copy(isSearching = false, searchProgressFraction = 0f) }
                if (foundOffset != null) {
                    _uiState.update {
                        it.copy(
                            lastMatchOffset = foundOffset,
                            lastMatchLength = pattern.size
                        )
                    }
                    jumpToByteOffset(foundOffset)
                } else {
                    _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.hex_err_not_found)) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        statusMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun openUriRandomAccess(uri: Uri): ExplorerRandomAccess {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val file = File(uri.path!!)
            val raf = RandomAccessFile(file, "r")
            return object : ExplorerRandomAccess {
                override val length: Long = runCatching { raf.length() }.getOrDefault(file.length())
                override fun seek(position: Long) = raf.seek(position)
                override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                    raf.read(buffer, offset, byteCount)

                override fun close() = raf.close()
            }
        }

        val directFd = runCatching { appContext.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (directFd != null) {
            val fis = FileInputStream(directFd.fileDescriptor)
            val channel = fis.channel
            val size = runCatching {
                directFd.statSize.takeIf { it >= 0L } ?: channel.size()
            }.getOrDefault(-1L)
            if (size >= 0L) {
                return object : ExplorerRandomAccess {
                    override val length: Long = size
                    override fun seek(position: Long) {
                        channel.position(position.coerceAtLeast(0L))
                    }

                    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
                        if (byteCount <= 0) return 0
                        return channel.read(ByteBuffer.wrap(buffer, offset, byteCount))
                    }

                    override fun close() {
                        runCatching { fis.close() }
                        runCatching { directFd.close() }
                    }
                }
            }
            runCatching { fis.close() }
            runCatching { directFd.close() }
        }

        val staging = File(appContext.cacheDir, "explorer_staging").apply { mkdirs() }
        val temp = File.createTempFile("hex_uri_", ".bin", staging)
        tempStagedFile = temp
        val inStream = appContext.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open binary URI: $uri")
        inStream.use { input ->
            FileOutputStream(temp).use { output ->
                input.copyTo(output, 64 * 1024)
            }
        }
        val raf = RandomAccessFile(temp, "r")
        return object : ExplorerRandomAccess {
            override val length: Long = temp.length()
            override fun seek(position: Long) = raf.seek(position)
            override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                raf.read(buffer, offset, byteCount)

            override fun close() = raf.close()
        }
    }

    private fun resolveDisplayNameFromUri(uri: Uri): String {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).name
        }
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: appContext.getString(R.string.hex_default_filename)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: appContext.getString(R.string.hex_default_filename)
    }

    private suspend fun closeResourcesIo() {
        val prevReader = reader
        val prevTemp = tempStagedFile
        reader = null
        tempStagedFile = null
        withContext(Dispatchers.IO + NonCancellable) {
            runCatching { prevReader?.close() }
            prevTemp?.let { runCatching { it.delete() } }
        }
    }

    override fun onCleared() {
        super.onCleared()
        openJob?.cancel()
        searchJob?.cancel()
        selectJob?.cancel()
        jumpJob?.cancel()
        prefetchJob?.cancel()
        val prevReader = reader
        val prevTemp = tempStagedFile
        reader = null
        tempStagedFile = null
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { prevReader?.close() }
            prevTemp?.let { runCatching { it.delete() } }
        }
    }

    companion object {
        private const val MAX_WINDOW_ROWS = 1_000_000L
        private const val INITIAL_PREFETCH_ROWS = 64
        private const val PREFETCH_BEHIND_ROWS = 24L
        private const val PREFETCH_WINDOW_SIZE = 128
        private const val MAX_CACHED_ROWS = 256L

        fun factory(
            context: Context,
            mountRegistry: MountRegistry
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return HexViewerViewModel(
                    appContext = context.applicationContext,
                    mountRegistry = mountRegistry
                ) as T
            }
        }
    }
}
