package com.danielsapps.suite1337.ui.books

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderCategoryType
import com.danielsapps.suite1337.core.gallery.FolderMediaClassifier
import com.danielsapps.suite1337.core.gallery.FolderRulesSnapshot
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRepository
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRuleMode
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.gallery.NomediaCrawler
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.documents.OpdsCatalogClient
import com.danielsapps.suite1337.core.remote.documents.OpdsCoverRequest
import com.danielsapps.suite1337.core.remote.documents.PaperlessNgxApiClient
import com.danielsapps.suite1337.core.remote.documents.PaperlessThumbnailRequest
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.PlaybackProgressDao
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class BooksDocsFormatFilter(@param:StringRes @get:StringRes val labelRes: Int) {
    ALL(R.string.books_shelf_filter_all),
    EBOOKS(R.string.books_shelf_filter_ebooks),
    PDFS(R.string.books_shelf_filter_pdfs),
    COMICS(R.string.books_shelf_filter_comics),
    OFFICE_TEXT(R.string.books_shelf_filter_office_text)
}

enum class BooksDocsSourceFilter(@param:StringRes @get:StringRes val labelRes: Int) {
    ALL(R.string.books_shelf_source_all),
    LOCAL(R.string.books_shelf_source_local),
    OPDS(R.string.books_shelf_source_opds),
    PAPERLESS(R.string.books_shelf_source_paperless)
}

enum class BooksDocsSortMode(@param:StringRes @get:StringRes val labelRes: Int) {
    RECENT(R.string.books_shelf_sort_recent),
    TITLE(R.string.books_shelf_sort_title),
    PROGRESS(R.string.books_shelf_sort_progress),
    FOLDER_TYPE(R.string.folder_rules_sort_by_type_label)
}

data class ShelfEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val extension: String,
    val formatFilter: BooksDocsFormatFilter,
    val source: BooksDocsSourceFilter,
    val folderKey: String,
    val folderName: String,
    val autoCategory: FolderCategoryType,
    val isHiddenFolder: Boolean = false,
    val localUri: Uri? = null,
    val remoteCoverModel: Any? = null,
    val opdsAcquisitionHref: String? = null,
    val paperlessDocumentId: Int? = null,
    val sizeBytes: Long = 0L,
    val modifiedAtMs: Long = 0L,
    val progressPosition: Long = 0L,
    val progressDuration: Long = 0L,
    val lastReadAtMs: Long = 0L
) {
    val progressFraction: Float
        get() = if (progressDuration > 0L) {
            (progressPosition.toFloat() / progressDuration.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    val isFinished: Boolean
        get() = progressDuration > 0L && progressPosition >= (progressDuration * 95L / 100L)
}

data class ShelfFolderSummary(
    val folderKey: String,
    val folderName: String,
    val categoryType: FolderCategoryType,
    val isManualCategory: Boolean,
    val itemCount: Int
)

data class BooksDocsShelfUiState(
    val isLoading: Boolean = false,
    val isOpeningRemote: Boolean = false,
    val searchQuery: String = "",
    val formatFilter: BooksDocsFormatFilter = BooksDocsFormatFilter.ALL,
    val sourceFilter: BooksDocsSourceFilter = BooksDocsSourceFilter.ALL,
    val sortMode: BooksDocsSortMode = BooksDocsSortMode.RECENT,
    val groupByFolders: Boolean = false,
    val eligibleFoldersOnly: Boolean = false,
    val showHiddenFolders: Boolean = false,
    val visibleEntries: List<ShelfEntry> = emptyList(),
    val folderSummaries: List<ShelfFolderSummary> = emptyList(),
    val rulesSnapshot: FolderRulesSnapshot = FolderRulesSnapshot(),
    val opdsConfigured: Boolean = false,
    val paperlessConfigured: Boolean = false,
    val errorMessage: UiText? = null
)

class BooksDocsShelfViewModel(
    private val appContext: Context,
    private val settingsPreferences: AppSettingsPreferences,
    private val folderVisibilityRepository: FolderVisibilityRepository,
    private val playbackProgressDao: PlaybackProgressDao,
    private val opdsCatalogClient: OpdsCatalogClient? = null,
    private val paperlessNgxApiClient: PaperlessNgxApiClient? = null,
    private val serverConfigRepository: ServerConfigRepository? = null
) : ViewModel() {

    private val isLoadingFlow = MutableStateFlow(false)
    private val isOpeningRemoteFlow = MutableStateFlow(false)
    private val searchQueryFlow = MutableStateFlow("")
    private val formatFilterFlow = MutableStateFlow(BooksDocsFormatFilter.ALL)
    private val sourceFilterFlow = MutableStateFlow(BooksDocsSourceFilter.ALL)
    private val sortModeFlow = MutableStateFlow(BooksDocsSortMode.RECENT)
    private val groupByFoldersFlow = MutableStateFlow(false)
    private val errorMessageFlow = MutableStateFlow<UiText?>(null)
    private val rawEntriesFlow = MutableStateFlow<List<ShelfEntry>>(emptyList())
    private val opdsConfiguredFlow = MutableStateFlow(false)
    private val paperlessConfiguredFlow = MutableStateFlow(false)

    val uiState: StateFlow<BooksDocsShelfUiState> = combine(
        combine(rawEntriesFlow, playbackProgressDao.observeAll(), folderVisibilityRepository.rulesSnapshotFlow) { raw, prog, rules ->
            Triple(raw, prog, rules)
        },
        combine(settingsPreferences.settingsFlow, searchQueryFlow, formatFilterFlow, sourceFilterFlow) { settings, q, fmt, src ->
            FilterParams(settings, q, fmt, src)
        },
        combine(sortModeFlow, groupByFoldersFlow, isLoadingFlow, isOpeningRemoteFlow, errorMessageFlow) { sort, group, loading, opening, err ->
            DisplayParams(sort, group, loading, opening, err)
        },
        combine(opdsConfiguredFlow, paperlessConfiguredFlow) { opds, pl -> opds to pl }
    ) { (rawEntries, progressRows, rules), filters, display, (opdsOk, paperlessOk) ->
        val progressByUri = progressRows.associateBy { it.mediaUri }
        val progressByName = progressRows.associateBy { it.title.lowercase(Locale.ROOT) }
        val eligibleOnly = FolderVisibilityScope.BOOKS_DOCS in filters.settings.eligibleFoldersOnlyScopes
        val showHidden = filters.settings.showHiddenFolders

        val enriched = rawEntries.mapNotNull { entry ->
            if (entry.isHiddenFolder && !showHidden) return@mapNotNull null
            val (effectiveCat, _) = rules.resolveEffectiveCategory(entry.folderKey, entry.autoCategory)
            val isVisible = if (entry.source == BooksDocsSourceFilter.LOCAL) {
                rules.isFolderVisibleInScope(
                    folderKey = entry.folderKey,
                    scope = FolderVisibilityScope.BOOKS_DOCS,
                    autoCategory = effectiveCat,
                    eligibleFoldersOnly = eligibleOnly
                )
            } else {
                true
            }
            if (!isVisible) return@mapNotNull null

            val prog: PlaybackProgressEntity? = entry.localUri?.toString()?.let { progressByUri[it] }
                ?: progressByUri[entry.id]
                ?: progressByName[entry.title.lowercase(Locale.ROOT)]

            entry.copy(
                autoCategory = effectiveCat,
                progressPosition = prog?.positionMs ?: 0L,
                progressDuration = prog?.durationMs ?: 0L,
                lastReadAtMs = prog?.updatedAtMs ?: 0L
            )
        }

        val q = filters.query.trim().lowercase(Locale.ROOT)
        val filtered = enriched.filter { entry ->
            val fmtMatch = filters.format == BooksDocsFormatFilter.ALL || entry.formatFilter == filters.format
            val srcMatch = filters.source == BooksDocsSourceFilter.ALL || entry.source == filters.source
            val qMatch = q.isEmpty() ||
                entry.title.lowercase(Locale.ROOT).contains(q) ||
                entry.subtitle.lowercase(Locale.ROOT).contains(q) ||
                entry.extension.lowercase(Locale.ROOT).contains(q) ||
                entry.folderName.lowercase(Locale.ROOT).contains(q)
            fmtMatch && srcMatch && qMatch
        }

        val sorted = when (display.sortMode) {
            BooksDocsSortMode.RECENT -> filtered.sortedByDescending { maxOf(it.lastReadAtMs, it.modifiedAtMs) }
            BooksDocsSortMode.TITLE -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
            BooksDocsSortMode.PROGRESS -> filtered.sortedByDescending { it.progressFraction }
            BooksDocsSortMode.FOLDER_TYPE -> filtered.sortedWith(
                compareBy<ShelfEntry> { it.autoCategory.ordinal }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.folderName }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
        }

        val folders = filtered
            .groupBy { it.folderKey }
            .map { (key, list) ->
                val sample = list.first()
                val (effectiveCat, isManual) = rules.resolveEffectiveCategory(key, sample.autoCategory)
                ShelfFolderSummary(
                    folderKey = key,
                    folderName = sample.folderName,
                    categoryType = effectiveCat,
                    isManualCategory = isManual,
                    itemCount = list.size
                )
            }
            .let { list ->
                if (display.sortMode == BooksDocsSortMode.FOLDER_TYPE) {
                    list.sortedWith(compareBy<ShelfFolderSummary> { it.categoryType.ordinal }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.folderName })
                } else {
                    list.sortedBy { it.folderName.lowercase(Locale.ROOT) }
                }
            }

        BooksDocsShelfUiState(
            isLoading = display.isLoading,
            isOpeningRemote = display.isOpeningRemote,
            searchQuery = filters.query,
            formatFilter = filters.format,
            sourceFilter = filters.source,
            sortMode = display.sortMode,
            groupByFolders = display.groupByFolders,
            eligibleFoldersOnly = eligibleOnly,
            showHiddenFolders = showHidden,
            visibleEntries = sorted,
            folderSummaries = folders,
            rulesSnapshot = rules,
            opdsConfigured = opdsOk,
            paperlessConfigured = paperlessOk,
            errorMessage = display.error
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BooksDocsShelfUiState(isLoading = true)
    )

    init {
        refresh()
    }

    fun setSearchQuery(query: String) { searchQueryFlow.value = query }
    fun setFormatFilter(filter: BooksDocsFormatFilter) { formatFilterFlow.value = filter }
    fun setSourceFilter(filter: BooksDocsSourceFilter) { sourceFilterFlow.value = filter }
    fun setSortMode(mode: BooksDocsSortMode) { sortModeFlow.value = mode }
    fun setGroupByFolders(enabled: Boolean) { groupByFoldersFlow.value = enabled }
    fun clearError() { errorMessageFlow.value = null }

    fun setEligibleFoldersOnly(enabled: Boolean) {
        viewModelScope.launch {
            settingsPreferences.setScopeEligibleFoldersOnly(FolderVisibilityScope.BOOKS_DOCS, enabled)
        }
    }

    fun setShowHiddenFolders(show: Boolean) {
        viewModelScope.launch {
            settingsPreferences.setShowHiddenFolders(show)
            refresh()
        }
    }

    fun applyFolderRules(
        folderKeys: List<String>,
        categoryOverride: FolderCategoryType?,
        visibilityChanges: Map<FolderVisibilityScope, FolderVisibilityRuleMode?>
    ) {
        viewModelScope.launch {
            folderVisibilityRepository.setBatchFolderCategoryOverride(folderKeys, categoryOverride)
            visibilityChanges.forEach { (scope, mode) ->
                folderVisibilityRepository.setBatchFolderVisibilityRule(folderKeys, scope, mode)
            }
        }
    }

    fun refresh() = viewModelScope.launch {
        isLoadingFlow.value = true
        errorMessageFlow.value = null
        try {
            val settings = settingsPreferences.awaitLoadedSettings()
            val configs = serverConfigRepository?.awaitLoadedConfigs().orEmpty()
            val opdsActive = configs[RemoteServiceId.OPDS]?.isActivelyConfigured(settings) == true
            val paperlessActive = configs[RemoteServiceId.PAPERLESS_NGX]?.isActivelyConfigured(settings) == true
            opdsConfiguredFlow.value = opdsActive
            paperlessConfiguredFlow.value = paperlessActive

            val collected = ArrayList<ShelfEntry>()
            collected += scanLocalBooksAndDocs(includeHidden = settings.showHiddenFolders)

            if (opdsActive && opdsCatalogClient != null) {
                runCatching { opdsCatalogClient.fetchRootFeed() }.getOrNull()?.entries?.forEach { item ->
                    val acq = item.acquisitionLinks.firstOrNull() ?: return@forEach
                    val ext = acq.format.extension.lowercase(Locale.ROOT)
                    collected += ShelfEntry(
                        id = "opds:${item.id.ifBlank { acq.href }}",
                        title = item.title.ifBlank { "OPDS Book" },
                        subtitle = item.author.ifBlank { "OPDS Catalog" },
                        extension = ext,
                        formatFilter = classifyFormat(ext),
                        source = BooksDocsSourceFilter.OPDS,
                        folderKey = "remote:opds",
                        folderName = "OPDS Catalog",
                        autoCategory = FolderCategoryType.BOOKS_DOCS,
                        remoteCoverModel = item.coverUrl?.takeIf { it.isNotBlank() }?.let {
                            OpdsCoverRequest(coverUrl = it)
                        },
                        opdsAcquisitionHref = acq.href
                    )
                }
            }

            if (paperlessActive && paperlessNgxApiClient != null) {
                runCatching { paperlessNgxApiClient.listDocuments(page = 1, pageSize = 25) }.getOrNull()?.results?.forEach { doc ->
                    val fileName = doc.originalFileName.ifBlank { "${doc.title}.pdf" }
                    val ext = fileName.substringAfterLast('.', "pdf").lowercase(Locale.ROOT)
                    collected += ShelfEntry(
                        id = "paperless:${doc.id}",
                        title = doc.title.ifBlank { fileName },
                        subtitle = doc.created.ifBlank { "Paperless-ngx" },
                        extension = ext,
                        formatFilter = classifyFormat(ext),
                        source = BooksDocsSourceFilter.PAPERLESS,
                        folderKey = "remote:paperless",
                        folderName = "Paperless-ngx",
                        autoCategory = FolderCategoryType.BOOKS_DOCS,
                        remoteCoverModel = PaperlessThumbnailRequest(documentId = doc.id),
                        paperlessDocumentId = doc.id
                    )
                }
            }

            rawEntriesFlow.value = collected
        } catch (t: Throwable) {
            errorMessageFlow.value = UserFriendlyErrorMapper.map(t)
        } finally {
            isLoadingFlow.value = false
        }
    }

    fun stageAndOpenEntry(
        entry: ShelfEntry,
        onOpenLocal: (uri: Uri, extension: String, title: String) -> Unit
    ) {
        val local = entry.localUri
        if (local != null) {
            onOpenLocal(local, entry.extension, entry.title)
            return
        }
        viewModelScope.launch {
            isOpeningRemoteFlow.value = true
            errorMessageFlow.value = null
            try {
                val cacheRoot = File(appContext.cacheDir, "books_shelf_cache").apply { mkdirs() }
                val safeStem = entry.title.replace(Regex("[^a-zA-Z0-9._ -]"), "_").take(48).ifBlank { "document" }
                val dest = File(cacheRoot, "${safeStem}_${entry.id.hashCode()}.${entry.extension.ifBlank { "pdf" }}")
                if (!dest.isFile || dest.length() <= 0L) {
                    when {
                        entry.opdsAcquisitionHref != null && opdsCatalogClient != null -> {
                            opdsCatalogClient.downloadAcquisitionToFile(entry.opdsAcquisitionHref, dest)
                        }
                        entry.paperlessDocumentId != null && paperlessNgxApiClient != null -> {
                            val staged = paperlessNgxApiClient.downloadDocumentToStaging(
                                documentId = entry.paperlessDocumentId,
                                suggestedFileName = "${safeStem}.${entry.extension.ifBlank { "pdf" }}"
                            )
                            staged.copyTo(dest, overwrite = true)
                        }
                        else -> throw IllegalStateException("No download source available for this item.")
                    }
                }
                onOpenLocal(Uri.fromFile(dest), entry.extension, entry.title)
            } catch (t: Throwable) {
                errorMessageFlow.value = UserFriendlyErrorMapper.map(t)
            } finally {
                isOpeningRemoteFlow.value = false
            }
        }
    }

    private suspend fun scanLocalBooksAndDocs(includeHidden: Boolean): List<ShelfEntry> =
        withContext(Dispatchers.IO) {
            val out = ArrayList<ShelfEntry>()
            val seenPaths = HashSet<String>()
            val collection = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.RELATIVE_PATH,
                MediaStore.Files.FileColumns.BUCKET_ID,
                MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_MODIFIED
            )
            runCatching {
                appContext.contentResolver.query(
                    collection,
                    projection,
                    null,
                    null,
                    "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val relCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
                    val bucketCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.BUCKET_ID)
                    val bucketNameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                    val modCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)

                    while (cursor.moveToNext() && out.size < 400) {
                        val name = cursor.getString(nameCol)?.takeIf { it.isNotBlank() } ?: continue
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (ext !in SUPPORTED_SHELF_EXTENSIONS) continue
                        val id = cursor.getLong(idCol)
                        val rel = if (relCol >= 0) cursor.getString(relCol).orEmpty() else ""
                        val bucketId = if (bucketCol >= 0) cursor.getString(bucketCol).orEmpty() else ""
                        val folderName = (if (bucketNameCol >= 0) cursor.getString(bucketNameCol) else null)
                            ?.takeIf { it.isNotBlank() }
                            ?: rel.trim('/').substringAfterLast('/').ifBlank { "Documents" }
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                        val modMs = (if (modCol >= 0) cursor.getLong(modCol) else 0L) * 1000L
                        val uri = Uri.withAppendedPath(collection, id.toString())
                        val folderKey = rel.trimEnd('/').takeIf { it.isNotEmpty() } ?: bucketId.ifBlank { folderName }
                        seenPaths.add("$rel$name".lowercase(Locale.ROOT))
                        out += ShelfEntry(
                            id = "local:$id",
                            title = name.substringBeforeLast('.').ifBlank { name },
                            subtitle = folderName,
                            extension = ext,
                            formatFilter = classifyFormat(ext),
                            source = BooksDocsSourceFilter.LOCAL,
                            folderKey = folderKey,
                            folderName = folderName,
                            autoCategory = FolderCategoryType.BOOKS_DOCS,
                            isHiddenFolder = false,
                            localUri = uri,
                            sizeBytes = size,
                            modifiedAtMs = modMs
                        )
                    }
                }
            }

            if (includeHidden) {
                runCatching {
                    val root = Environment.getExternalStorageDirectory()
                    NomediaCrawler.crawl(volumeRoots = listOf(root)) { dir ->
                        if (!dir.isNomediaHidden) return@crawl
                        val folderName = dir.directory.name.ifBlank { dir.relativePath }
                        val children = runCatching { dir.directory.listFiles() }.getOrNull().orEmpty()
                        children.forEach { f ->
                            if (!f.isFile || f.name.startsWith(".") || f.length() <= 0L) return@forEach
                            val ext = f.extension.lowercase(Locale.ROOT)
                            if (ext !in SUPPORTED_SHELF_EXTENSIONS) return@forEach
                            out += ShelfEntry(
                                id = "hidden:${f.absolutePath}",
                                title = f.nameWithoutExtension.ifBlank { f.name },
                                subtitle = folderName,
                                extension = ext,
                                formatFilter = classifyFormat(ext),
                                source = BooksDocsSourceFilter.LOCAL,
                                folderKey = dir.directory.absolutePath,
                                folderName = folderName,
                                autoCategory = FolderCategoryType.BOOKS_DOCS,
                                isHiddenFolder = true,
                                localUri = Uri.fromFile(f),
                                sizeBytes = f.length(),
                                modifiedAtMs = f.lastModified()
                            )
                        }
                    }
                }
            }
            out
        }

    private data class FilterParams(
        val settings: AppSettings,
        val query: String,
        val format: BooksDocsFormatFilter,
        val source: BooksDocsSourceFilter
    )

    private data class DisplayParams(
        val sortMode: BooksDocsSortMode,
        val groupByFolders: Boolean,
        val isLoading: Boolean,
        val isOpeningRemote: Boolean,
        val error: UiText?
    )

    companion object {
        val SUPPORTED_SHELF_EXTENSIONS: Set<String> = FolderMediaClassifier.BOOKS_DOCS_EXTENSIONS

        fun classifyFormat(ext: String): BooksDocsFormatFilter = when (ext.lowercase(Locale.ROOT)) {
            "epub", "mobi", "azw", "azw3", "kf8", "fb2" -> BooksDocsFormatFilter.EBOOKS
            "pdf" -> BooksDocsFormatFilter.PDFS
            "cbz", "cbr", "cb7", "cbt" -> BooksDocsFormatFilter.COMICS
            else -> BooksDocsFormatFilter.OFFICE_TEXT
        }

        fun factory(
            context: Context,
            settingsPreferences: AppSettingsPreferences,
            folderVisibilityRepository: FolderVisibilityRepository,
            playbackProgressDao: PlaybackProgressDao,
            opdsCatalogClient: OpdsCatalogClient? = null,
            paperlessNgxApiClient: PaperlessNgxApiClient? = null,
            serverConfigRepository: ServerConfigRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BooksDocsShelfViewModel(
                    appContext = context.applicationContext,
                    settingsPreferences = settingsPreferences,
                    folderVisibilityRepository = folderVisibilityRepository,
                    playbackProgressDao = playbackProgressDao,
                    opdsCatalogClient = opdsCatalogClient,
                    paperlessNgxApiClient = paperlessNgxApiClient,
                    serverConfigRepository = serverConfigRepository
                ) as T
            }
        }
    }
}
