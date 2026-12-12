package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.data.local.FolderCategoryOverrideEntity
import com.danielsapps.suite1337.data.local.FolderRulesDao
import com.danielsapps.suite1337.data.local.FolderVisibilityRuleEntity
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

interface FolderRulesStore {
    fun observeCategoryOverrides(): Flow<List<FolderCategoryOverrideEntity>>
    fun observeVisibilityRules(): Flow<List<FolderVisibilityRuleEntity>>
    suspend fun setBatchCategoryOverride(folderKeys: List<String>, categoryType: String?)
    suspend fun setBatchVisibilityRule(folderKeys: List<String>, scope: String, ruleMode: String?)
    suspend fun deleteAllVisibilityRulesForFolder(folderKey: String)
}

class RoomFolderRulesStore(
    private val dao: FolderRulesDao
) : FolderRulesStore {
    override fun observeCategoryOverrides(): Flow<List<FolderCategoryOverrideEntity>> =
        dao.observeCategoryOverrides()

    override fun observeVisibilityRules(): Flow<List<FolderVisibilityRuleEntity>> =
        dao.observeVisibilityRules()

    override suspend fun setBatchCategoryOverride(folderKeys: List<String>, categoryType: String?) {
        dao.setBatchCategoryOverride(folderKeys, categoryType)
    }

    override suspend fun setBatchVisibilityRule(folderKeys: List<String>, scope: String, ruleMode: String?) {
        dao.setBatchVisibilityRule(folderKeys, scope, ruleMode)
    }

    override suspend fun deleteAllVisibilityRulesForFolder(folderKey: String) {
        dao.deleteAllVisibilityRulesForFolder(folderKey)
    }
}

class InMemoryFolderRulesStore : FolderRulesStore {
    private val categories = MutableStateFlow<List<FolderCategoryOverrideEntity>>(emptyList())
    private val visibility = MutableStateFlow<List<FolderVisibilityRuleEntity>>(emptyList())

    override fun observeCategoryOverrides(): Flow<List<FolderCategoryOverrideEntity>> = categories
    override fun observeVisibilityRules(): Flow<List<FolderVisibilityRuleEntity>> = visibility

    override suspend fun setBatchCategoryOverride(folderKeys: List<String>, categoryType: String?) {
        val clean = folderKeys.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val now = System.currentTimeMillis()
        categories.value = categories.value.filterNot { it.folderKey in clean } +
            if (categoryType.isNullOrBlank()) {
                emptyList()
            } else {
                clean.map { FolderCategoryOverrideEntity(it, categoryType, now) }
            }
    }

    override suspend fun setBatchVisibilityRule(folderKeys: List<String>, scope: String, ruleMode: String?) {
        val clean = folderKeys.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val now = System.currentTimeMillis()
        visibility.value = visibility.value.filterNot { it.folderKey in clean && it.scope == scope } +
            if (ruleMode.isNullOrBlank()) {
                emptyList()
            } else {
                clean.map { FolderVisibilityRuleEntity(it, scope, ruleMode, now) }
            }
    }

    override suspend fun deleteAllVisibilityRulesForFolder(folderKey: String) {
        visibility.value = visibility.value.filterNot { it.folderKey == folderKey }
    }
}

data class FolderRulesSnapshot(
    val categoryOverrides: Map<String, FolderCategoryType> = emptyMap(),
    val visibilityRules: Map<Pair<String, FolderVisibilityScope>, FolderVisibilityRuleMode> = emptyMap()
) {
    fun resolveEffectiveCategory(
        folderKey: String,
        autoCategory: FolderCategoryType,
        alternateKeys: Set<String> = emptySet()
    ): Pair<FolderCategoryType, Boolean> {
        val candidates = buildKeyCandidates(folderKey, alternateKeys)
        for (key in candidates) {
            categoryOverrides[key]?.let { return it to true }
        }
        return autoCategory to false
    }

    fun getRuleMode(
        folderKey: String,
        scope: FolderVisibilityScope,
        alternateKeys: Set<String> = emptySet()
    ): FolderVisibilityRuleMode? {
        val candidates = buildKeyCandidates(folderKey, alternateKeys)
        for (key in candidates) {
            visibilityRules[key to scope]?.let { return it }
        }
        return null
    }

    /**
     * Evaluates folder visibility for [scope]:
     * 1. `GLOBAL_APP` `EXCLUDE` hides the folder across EVERY screen.
     * 2. Per-screen `EXCLUDE` hides the folder only inside [scope].
     * 3. Per-screen `INCLUDE` keeps the folder visible inside [scope] even when [eligibleFoldersOnly] is true.
     * 4. When [eligibleFoldersOnly] is true, filters to categories eligible for [scope].
     */
    fun isFolderVisibleInScope(
        folderKey: String,
        scope: FolderVisibilityScope,
        autoCategory: FolderCategoryType,
        eligibleFoldersOnly: Boolean,
        alternateKeys: Set<String> = emptySet()
    ): Boolean {
        val globalRule = getRuleMode(folderKey, FolderVisibilityScope.GLOBAL_APP, alternateKeys)
        if (globalRule == FolderVisibilityRuleMode.EXCLUDE) return false

        if (scope != FolderVisibilityScope.GLOBAL_APP) {
            val scopedRule = getRuleMode(folderKey, scope, alternateKeys)
            if (scopedRule == FolderVisibilityRuleMode.EXCLUDE) return false
            if (scopedRule == FolderVisibilityRuleMode.INCLUDE) return true
        }

        if (eligibleFoldersOnly) {
            val (effectiveCategory, _) = resolveEffectiveCategory(folderKey, autoCategory, alternateKeys)
            return FolderVisibilityRepository.isCategoryEligibleForScope(effectiveCategory, scope)
        }
        return true
    }

    private fun buildKeyCandidates(primary: String, alternates: Set<String>): List<String> =
        buildList {
            val normPrimary = FolderVisibilityRepository.normalizeFolderKey(primary)
            if (normPrimary.isNotEmpty()) add(normPrimary)
            val rawPrimary = primary.trim()
            if (rawPrimary.isNotEmpty() && rawPrimary != normPrimary) add(rawPrimary)
            alternates.forEach { alt ->
                val normAlt = FolderVisibilityRepository.normalizeFolderKey(alt)
                if (normAlt.isNotEmpty() && normAlt !in this) add(normAlt)
                val rawAlt = alt.trim()
                if (rawAlt.isNotEmpty() && rawAlt !in this) add(rawAlt)
            }
        }
}

/**
 * Single repository coordinating manual [FolderCategoryType] overrides and scoped
 * [FolderVisibilityScope] rules across Gallery, Music, Audiobooks, Books & Docs, Studio Picker,
 * and Search/Places.
 */
class FolderVisibilityRepository(
    private val store: FolderRulesStore,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    val rulesSnapshotFlow: Flow<FolderRulesSnapshot> = combine(
        store.observeCategoryOverrides(),
        store.observeVisibilityRules()
    ) { catRows, visRows ->
        val catMap = buildMap<String, FolderCategoryType> {
            catRows.forEach { row ->
                val cat = FolderCategoryType.fromStored(row.categoryType) ?: return@forEach
                put(normalizeFolderKey(row.folderKey), cat)
                put(row.folderKey.trim(), cat)
            }
        }
        val visMap = buildMap<Pair<String, FolderVisibilityScope>, FolderVisibilityRuleMode> {
            visRows.forEach { row ->
                val visScope = FolderVisibilityScope.fromStored(row.scope) ?: return@forEach
                val mode = FolderVisibilityRuleMode.fromStored(row.ruleMode) ?: return@forEach
                put(normalizeFolderKey(row.folderKey) to visScope, mode)
                put(row.folderKey.trim() to visScope, mode)
            }
        }
        FolderRulesSnapshot(categoryOverrides = catMap, visibilityRules = visMap)
    }

    val rulesSnapshotState: StateFlow<FolderRulesSnapshot> = rulesSnapshotFlow.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = FolderRulesSnapshot()
    )

    fun observeCategoryOverrides(): Flow<Map<String, FolderCategoryType>> =
        rulesSnapshotFlow.map { it.categoryOverrides }

    suspend fun setFolderCategoryOverride(folderKey: String, categoryType: FolderCategoryType?) {
        setBatchFolderCategoryOverride(listOf(folderKey), categoryType)
    }

    suspend fun setBatchFolderCategoryOverride(
        folderKeys: List<String>,
        categoryType: FolderCategoryType?
    ) {
        val normalized = folderKeys.map(::normalizeFolderKey).filter { it.isNotEmpty() }.distinct()
        store.setBatchCategoryOverride(normalized, categoryType?.name)
    }

    suspend fun setFolderVisibilityRule(
        folderKey: String,
        scope: FolderVisibilityScope,
        ruleMode: FolderVisibilityRuleMode?
    ) {
        setBatchFolderVisibilityRule(listOf(folderKey), scope, ruleMode)
    }

    suspend fun setBatchFolderVisibilityRule(
        folderKeys: List<String>,
        scope: FolderVisibilityScope,
        ruleMode: FolderVisibilityRuleMode?
    ) {
        val normalized = folderKeys.map(::normalizeFolderKey).filter { it.isNotEmpty() }.distinct()
        store.setBatchVisibilityRule(normalized, scope.name, ruleMode?.name)
    }

    suspend fun clearRulesForFolder(folderKey: String) {
        val norm = normalizeFolderKey(folderKey)
        store.deleteAllVisibilityRulesForFolder(norm)
        store.setBatchCategoryOverride(listOf(norm), null)
    }

    fun resolveEffectiveCategory(
        folderKey: String,
        autoCategory: FolderCategoryType,
        alternateKeys: Set<String> = emptySet()
    ): Pair<FolderCategoryType, Boolean> =
        rulesSnapshotState.value.resolveEffectiveCategory(folderKey, autoCategory, alternateKeys)

    fun isFolderVisibleInScope(
        folderKey: String,
        scope: FolderVisibilityScope,
        autoCategory: FolderCategoryType,
        eligibleFoldersOnly: Boolean,
        alternateKeys: Set<String> = emptySet()
    ): Boolean = rulesSnapshotState.value.isFolderVisibleInScope(
        folderKey = folderKey,
        scope = scope,
        autoCategory = autoCategory,
        eligibleFoldersOnly = eligibleFoldersOnly,
        alternateKeys = alternateKeys
    )

    companion object {
        fun normalizeFolderKey(raw: String): String {
            val trimmed = raw.trim().replace('\\', '/')
            if (trimmed.isEmpty()) return ""
            return if (trimmed.contains('/')) {
                trimmed.trimEnd('/').lowercase(Locale.ROOT)
            } else {
                trimmed
            }
        }

        fun isCategoryEligibleForScope(
            category: FolderCategoryType,
            scope: FolderVisibilityScope
        ): Boolean = when (scope) {
            FolderVisibilityScope.GLOBAL_APP -> true
            FolderVisibilityScope.GALLERY,
            FolderVisibilityScope.SEARCH_PLACES ->
                category == FolderCategoryType.PHOTOS_VIDEOS || category == FolderCategoryType.MIXED
            FolderVisibilityScope.MUSIC ->
                category == FolderCategoryType.MUSIC || category == FolderCategoryType.MIXED
            FolderVisibilityScope.AUDIOBOOKS ->
                category == FolderCategoryType.AUDIOBOOKS || category == FolderCategoryType.MIXED
            FolderVisibilityScope.BOOKS_DOCS ->
                category == FolderCategoryType.BOOKS_DOCS || category == FolderCategoryType.MIXED
            FolderVisibilityScope.STUDIO_PICKER ->
                category == FolderCategoryType.PHOTOS_VIDEOS ||
                    category == FolderCategoryType.MUSIC ||
                    category == FolderCategoryType.AUDIOBOOKS ||
                    category == FolderCategoryType.MIXED
        }

        /**
         * Comparator supporting [GallerySortOption.FOLDER_TYPE] (pinned first, then effective
         * [FolderCategoryType] ordinal, then display name A–Z).
         */
        fun folderTypeComparator(): Comparator<GalleryFolder> =
            compareByDescending<GalleryFolder> { it.isPinned }
                .thenBy { it.categoryType.ordinal }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }

        fun applyCategoryAndVisibilityToFolders(
            folders: List<GalleryFolder>,
            snapshot: FolderRulesSnapshot,
            scope: FolderVisibilityScope,
            eligibleFoldersOnly: Boolean
        ): List<GalleryFolder> = folders.mapNotNull { folder ->
            if (folder.isVirtualFavorites) return@mapNotNull folder
            val altKeys = buildSet {
                if (folder.relativePath.isNotBlank()) add(folder.relativePath)
            }
            val (effectiveCat, isManual) = snapshot.resolveEffectiveCategory(
                folderKey = folder.bucketId,
                autoCategory = folder.categoryType,
                alternateKeys = altKeys
            )
            val visible = snapshot.isFolderVisibleInScope(
                folderKey = folder.bucketId,
                scope = scope,
                autoCategory = effectiveCat,
                eligibleFoldersOnly = eligibleFoldersOnly,
                alternateKeys = altKeys
            )
            if (!visible) {
                null
            } else {
                folder.copy(categoryType = effectiveCat, isManualCategory = isManual)
            }
        }
    }
}
