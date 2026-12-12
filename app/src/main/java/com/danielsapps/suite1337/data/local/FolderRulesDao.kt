package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Manual override of a folder's [com.danielsapps.suite1337.core.gallery.FolderCategoryType]
 * (`PHOTOS_VIDEOS`, `MUSIC`, `AUDIOBOOKS`, `BOOKS_DOCS`, `MIXED`, `OTHER`).
 */
@Entity(tableName = "folder_category_overrides")
data class FolderCategoryOverrideEntity(
    @PrimaryKey val folderKey: String,
    val categoryType: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Scoped folder visibility rule (`GLOBAL_APP`, `GALLERY`, `MUSIC`, `AUDIOBOOKS`, `BOOKS_DOCS`,
 * `STUDIO_PICKER`, `SEARCH_PLACES`) with `INCLUDE` or `EXCLUDE` mode.
 */
@Entity(
    tableName = "folder_visibility_rules",
    primaryKeys = ["folderKey", "scope"],
    indices = [Index(value = ["scope"])]
)
data class FolderVisibilityRuleEntity(
    val folderKey: String,
    val scope: String,
    val ruleMode: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface FolderRulesDao {

    @Query("SELECT * FROM folder_category_overrides")
    fun observeCategoryOverrides(): Flow<List<FolderCategoryOverrideEntity>>

    @Query("SELECT * FROM folder_category_overrides")
    suspend fun getAllCategoryOverrides(): List<FolderCategoryOverrideEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategoryOverride(entity: FolderCategoryOverrideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategoryOverrides(entities: List<FolderCategoryOverrideEntity>)

    @Query("DELETE FROM folder_category_overrides WHERE folderKey = :folderKey")
    suspend fun deleteCategoryOverride(folderKey: String)

    @Query("DELETE FROM folder_category_overrides WHERE folderKey IN (:folderKeys)")
    suspend fun deleteCategoryOverridesInternal(folderKeys: List<String>)

    @Query("DELETE FROM folder_category_overrides")
    suspend fun deleteAllCategoryOverrides()

    @Query("SELECT * FROM folder_visibility_rules")
    fun observeVisibilityRules(): Flow<List<FolderVisibilityRuleEntity>>

    @Query("SELECT * FROM folder_visibility_rules")
    suspend fun getAllVisibilityRules(): List<FolderVisibilityRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVisibilityRule(entity: FolderVisibilityRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVisibilityRules(entities: List<FolderVisibilityRuleEntity>)

    @Query("DELETE FROM folder_visibility_rules WHERE folderKey = :folderKey AND scope = :scope")
    suspend fun deleteVisibilityRule(folderKey: String, scope: String)

    @Query("DELETE FROM folder_visibility_rules WHERE folderKey = :folderKey")
    suspend fun deleteAllVisibilityRulesForFolder(folderKey: String)

    @Query("DELETE FROM folder_visibility_rules WHERE folderKey IN (:folderKeys) AND scope = :scope")
    suspend fun deleteVisibilityRulesForScopeInternal(folderKeys: List<String>, scope: String)

    @Query("DELETE FROM folder_visibility_rules")
    suspend fun deleteAllVisibilityRules()

    @Transaction
    suspend fun replaceCategoryOverridesChunked(
        entities: List<FolderCategoryOverrideEntity>,
        merge: Boolean
    ) {
        if (!merge) deleteAllCategoryOverrides()
        RoomBatchChunker.forEachChunk(entities) { chunk ->
            upsertCategoryOverrides(chunk)
        }
    }

    @Transaction
    suspend fun replaceVisibilityRulesChunked(
        entities: List<FolderVisibilityRuleEntity>,
        merge: Boolean
    ) {
        if (!merge) deleteAllVisibilityRules()
        RoomBatchChunker.forEachChunk(entities) { chunk ->
            upsertVisibilityRules(chunk)
        }
    }

    @Transaction
    suspend fun setBatchCategoryOverride(
        folderKeys: List<String>,
        categoryType: String?,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        val clean = folderKeys.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return
        if (categoryType.isNullOrBlank()) {
            RoomBatchChunker.forEachChunk(clean) { deleteCategoryOverridesInternal(it) }
        } else {
            val rows = clean.map { FolderCategoryOverrideEntity(it, categoryType, updatedAtMs) }
            RoomBatchChunker.forEachChunk(rows) { upsertCategoryOverrides(it) }
        }
    }

    @Transaction
    suspend fun setBatchVisibilityRule(
        folderKeys: List<String>,
        scope: String,
        ruleMode: String?,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        val clean = folderKeys.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return
        if (ruleMode.isNullOrBlank()) {
            RoomBatchChunker.forEachChunk(clean) { deleteVisibilityRulesForScopeInternal(it, scope) }
        } else {
            val rows = clean.map { FolderVisibilityRuleEntity(it, scope, ruleMode, updatedAtMs) }
            RoomBatchChunker.forEachChunk(rows) { upsertVisibilityRules(it) }
        }
    }
}
