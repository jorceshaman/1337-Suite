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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * Persistent manual or confirmed companion pairing between an audiobook timeline (`bookKey`)
 * and a companion e-book, `.smil` overlay, `.pdf`, or timed transcript sidecar.
 * Covered by `.1337backup` v2 export/restore.
 */
@Entity(
    tableName = "audiobook_companion_links",
    indices = [
        Index(value = ["companionUriOrPath"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class AudiobookCompanionLinkEntity(
    @PrimaryKey val bookKey: String,
    val audioFolderOrUri: String = "",
    val companionUriOrPath: String,
    val companionMountId: String = "",
    val companionPath: String = "",
    val companionDisplayName: String = "",
    val companionFormat: String = "",
    val isPreTimed: Boolean = false,
    val isManualOverride: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Verified or interpolated sentence-level Read-Along millisecond anchor mapping a companion
 * book segment to a book-wide global audio position. Inserted in chunks of `50` rows
 * (`50 * 14 = 700 < 900` SQLite bind parameters).
 */
@Entity(
    tableName = "read_along_anchors",
    primaryKeys = ["bookKey", "companionId", "chapterIndex", "segmentIndex"],
    indices = [
        Index(value = ["bookKey", "companionId", "startMs"]),
        Index(value = ["bookKey", "companionId", "chapterIndex"])
    ]
)
data class ReadAlongAnchorEntity(
    val bookKey: String,
    val companionId: String,
    val chapterIndex: Int,
    val segmentIndex: Int,
    val blockIndex: Int = 0,
    val startChar: Int = 0,
    val endChar: Int = 0,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val confidence: Float = 0f,
    val isInterpolated: Boolean = false,
    val isApproximateChapter: Boolean = false,
    val textPreview: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Chapter-level alignment checkpoint powering progressive chapter-first sync and resumable
 * full-book pre-sync across FGS `onTimeout()` restarts.
 */
@Entity(
    tableName = "read_along_chapter_checkpoints",
    primaryKeys = ["bookKey", "companionId", "chapterIndex"],
    indices = [
        Index(value = ["bookKey", "companionId"])
    ]
)
data class ReadAlongChapterCheckpointEntity(
    val bookKey: String,
    val companionId: String,
    val chapterIndex: Int,
    val chapterAudioStartMs: Long = 0L,
    val chapterAudioEndMs: Long = 0L,
    val anchorCount: Int = 0,
    val matchConfidence: Float = 0f,
    val isApproximate: Boolean = false,
    val engineId: String = "",
    val measuredWpm: Float = 155f,
    val completedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface ReadAlongDao {

    @Query("SELECT * FROM audiobook_companion_links ORDER BY updatedAtMs DESC")
    fun observeAllCompanionLinks(): Flow<List<AudiobookCompanionLinkEntity>>

    @Query("SELECT * FROM audiobook_companion_links ORDER BY updatedAtMs DESC")
    suspend fun getAllCompanionLinks(): List<AudiobookCompanionLinkEntity>

    @Query("SELECT * FROM audiobook_companion_links WHERE bookKey = :bookKey LIMIT 1")
    suspend fun getCompanionLink(bookKey: String): AudiobookCompanionLinkEntity?

    @Query("SELECT * FROM audiobook_companion_links WHERE bookKey = :bookKey LIMIT 1")
    fun observeCompanionLink(bookKey: String): Flow<AudiobookCompanionLinkEntity?>

    @Query("SELECT * FROM audiobook_companion_links WHERE companionUriOrPath = :companionUriOrPath ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun findLinkByCompanionUri(companionUriOrPath: String): AudiobookCompanionLinkEntity?

    @Query("SELECT * FROM audiobook_companion_links WHERE companionMountId = :mountId AND companionPath = :path ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun findLinkByMountAndPath(mountId: String, path: String): AudiobookCompanionLinkEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCompanionLink(link: AudiobookCompanionLinkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCompanionLinks(links: List<AudiobookCompanionLinkEntity>)

    @Query("DELETE FROM audiobook_companion_links WHERE bookKey = :bookKey")
    suspend fun deleteCompanionLink(bookKey: String)

    @Query("DELETE FROM audiobook_companion_links")
    suspend fun deleteAllCompanionLinks()

    @Transaction
    suspend fun replaceCompanionLinksChunked(links: List<AudiobookCompanionLinkEntity>, merge: Boolean) {
        if (!merge) deleteAllCompanionLinks()
        RoomBatchChunker.forEachChunk(links, chunkSize = 80) { chunk ->
            upsertCompanionLinks(chunk)
        }
    }

    @Query("SELECT * FROM read_along_anchors WHERE bookKey = :bookKey AND companionId = :companionId AND chapterIndex = :chapterIndex ORDER BY segmentIndex ASC")
    suspend fun getAnchorsForChapter(
        bookKey: String,
        companionId: String,
        chapterIndex: Int
    ): List<ReadAlongAnchorEntity>

    @Query("SELECT * FROM read_along_anchors WHERE bookKey = :bookKey AND companionId = :companionId ORDER BY startMs ASC, chapterIndex ASC, segmentIndex ASC")
    suspend fun getAnchorsForBook(
        bookKey: String,
        companionId: String
    ): List<ReadAlongAnchorEntity>

    @Query("DELETE FROM read_along_anchors WHERE bookKey = :bookKey AND companionId = :companionId AND chapterIndex = :chapterIndex")
    suspend fun deleteAnchorsForChapter(bookKey: String, companionId: String, chapterIndex: Int)

    @Query("DELETE FROM read_along_anchors WHERE bookKey = :bookKey AND companionId = :companionId")
    suspend fun deleteAnchorsForBook(bookKey: String, companionId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAnchors(anchors: List<ReadAlongAnchorEntity>)

    @Query("SELECT * FROM read_along_chapter_checkpoints WHERE bookKey = :bookKey AND companionId = :companionId ORDER BY chapterIndex ASC")
    suspend fun getCheckpointsForBook(
        bookKey: String,
        companionId: String
    ): List<ReadAlongChapterCheckpointEntity>

    @Query("SELECT * FROM read_along_chapter_checkpoints WHERE bookKey = :bookKey AND companionId = :companionId AND chapterIndex = :chapterIndex LIMIT 1")
    suspend fun getChapterCheckpoint(
        bookKey: String,
        companionId: String,
        chapterIndex: Int
    ): ReadAlongChapterCheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChapterCheckpoint(checkpoint: ReadAlongChapterCheckpointEntity)

    @Query("DELETE FROM read_along_chapter_checkpoints WHERE bookKey = :bookKey AND companionId = :companionId")
    suspend fun deleteCheckpointsForBook(bookKey: String, companionId: String)

    /**
     * Atomically replaces all anchors for one chapter using SQLite-safe batches of `50` rows
     * (`50 * 14 = 700 < 900` bind parameters) and records its checkpoint.
     */
    @Transaction
    suspend fun replaceChapterAnchorsChunked(
        bookKey: String,
        companionId: String,
        chapterIndex: Int,
        anchors: List<ReadAlongAnchorEntity>,
        checkpoint: ReadAlongChapterCheckpointEntity
    ) {
        deleteAnchorsForChapter(bookKey, companionId, chapterIndex)
        RoomBatchChunker.forEachChunk(anchors, chunkSize = ANCHOR_BATCH_SIZE) { chunk ->
            upsertAnchors(chunk)
        }
        upsertChapterCheckpoint(checkpoint)
    }

    companion object {
        const val ANCHOR_BATCH_SIZE = 50
    }
}

/**
 * Pure-JVM storage contract backing companion links, sentence anchors, and chapter checkpoints
 * so [com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSyncController] and unit tests
 * operate identically without Robolectric.
 */
interface ReadAlongPersistenceStore {
    fun observeCompanionLink(bookKey: String): Flow<AudiobookCompanionLinkEntity?>
    suspend fun getCompanionLink(bookKey: String): AudiobookCompanionLinkEntity?
    suspend fun getAllCompanionLinks(): List<AudiobookCompanionLinkEntity>
    suspend fun findLinkByCompanionUri(companionUriOrPath: String): AudiobookCompanionLinkEntity?
    suspend fun findLinkByMountAndPath(mountId: String, path: String): AudiobookCompanionLinkEntity?
    suspend fun upsertCompanionLink(link: AudiobookCompanionLinkEntity)
    suspend fun deleteCompanionLink(bookKey: String)

    suspend fun getAnchorsForChapter(bookKey: String, companionId: String, chapterIndex: Int): List<ReadAlongAnchorEntity>
    suspend fun getAnchorsForBook(bookKey: String, companionId: String): List<ReadAlongAnchorEntity>
    suspend fun replaceChapterAnchors(
        bookKey: String,
        companionId: String,
        chapterIndex: Int,
        anchors: List<ReadAlongAnchorEntity>,
        checkpoint: ReadAlongChapterCheckpointEntity
    )

    suspend fun getCheckpointsForBook(bookKey: String, companionId: String): List<ReadAlongChapterCheckpointEntity>
    suspend fun getChapterCheckpoint(bookKey: String, companionId: String, chapterIndex: Int): ReadAlongChapterCheckpointEntity?
    suspend fun clearBookAlignment(bookKey: String, companionId: String)
}

class RoomReadAlongPersistenceStore(
    private val dao: ReadAlongDao
) : ReadAlongPersistenceStore {
    override fun observeCompanionLink(bookKey: String): Flow<AudiobookCompanionLinkEntity?> =
        dao.observeCompanionLink(bookKey)

    override suspend fun getCompanionLink(bookKey: String): AudiobookCompanionLinkEntity? =
        dao.getCompanionLink(bookKey)

    override suspend fun getAllCompanionLinks(): List<AudiobookCompanionLinkEntity> =
        dao.getAllCompanionLinks()

    override suspend fun findLinkByCompanionUri(companionUriOrPath: String): AudiobookCompanionLinkEntity? =
        dao.findLinkByCompanionUri(companionUriOrPath)

    override suspend fun findLinkByMountAndPath(mountId: String, path: String): AudiobookCompanionLinkEntity? =
        dao.findLinkByMountAndPath(mountId, path)

    override suspend fun upsertCompanionLink(link: AudiobookCompanionLinkEntity) =
        dao.upsertCompanionLink(link)

    override suspend fun deleteCompanionLink(bookKey: String) =
        dao.deleteCompanionLink(bookKey)

    override suspend fun getAnchorsForChapter(
        bookKey: String,
        companionId: String,
        chapterIndex: Int
    ): List<ReadAlongAnchorEntity> = dao.getAnchorsForChapter(bookKey, companionId, chapterIndex)

    override suspend fun getAnchorsForBook(
        bookKey: String,
        companionId: String
    ): List<ReadAlongAnchorEntity> = dao.getAnchorsForBook(bookKey, companionId)

    override suspend fun replaceChapterAnchors(
        bookKey: String,
        companionId: String,
        chapterIndex: Int,
        anchors: List<ReadAlongAnchorEntity>,
        checkpoint: ReadAlongChapterCheckpointEntity
    ) = dao.replaceChapterAnchorsChunked(bookKey, companionId, chapterIndex, anchors, checkpoint)

    override suspend fun getCheckpointsForBook(
        bookKey: String,
        companionId: String
    ): List<ReadAlongChapterCheckpointEntity> = dao.getCheckpointsForBook(bookKey, companionId)

    override suspend fun getChapterCheckpoint(
        bookKey: String,
        companionId: String,
        chapterIndex: Int
    ): ReadAlongChapterCheckpointEntity? = dao.getChapterCheckpoint(bookKey, companionId, chapterIndex)

    override suspend fun clearBookAlignment(bookKey: String, companionId: String) {
        dao.deleteAnchorsForBook(bookKey, companionId)
        dao.deleteCheckpointsForBook(bookKey, companionId)
    }
}

class InMemoryReadAlongPersistenceStore : ReadAlongPersistenceStore {
    private val linksFlow = MutableStateFlow<Map<String, AudiobookCompanionLinkEntity>>(emptyMap())
    private val anchorsLock = Any()
    private val anchorsByKey = LinkedHashMap<Triple<String, String, Int>, List<ReadAlongAnchorEntity>>()
    private val checkpointsByKey = LinkedHashMap<Triple<String, String, Int>, ReadAlongChapterCheckpointEntity>()

    override fun observeCompanionLink(bookKey: String): Flow<AudiobookCompanionLinkEntity?> =
        linksFlow.map { it[bookKey] }

    override suspend fun getCompanionLink(bookKey: String): AudiobookCompanionLinkEntity? =
        linksFlow.value[bookKey]

    override suspend fun getAllCompanionLinks(): List<AudiobookCompanionLinkEntity> =
        linksFlow.value.values.sortedByDescending { it.updatedAtMs }

    override suspend fun findLinkByCompanionUri(companionUriOrPath: String): AudiobookCompanionLinkEntity? =
        linksFlow.value.values.filter { it.companionUriOrPath == companionUriOrPath }
            .maxByOrNull { it.updatedAtMs }

    override suspend fun findLinkByMountAndPath(mountId: String, path: String): AudiobookCompanionLinkEntity? =
        linksFlow.value.values.filter { it.companionMountId == mountId && it.companionPath == path }
            .maxByOrNull { it.updatedAtMs }

    override suspend fun upsertCompanionLink(link: AudiobookCompanionLinkEntity) {
        linksFlow.update { it + (link.bookKey to link) }
    }

    override suspend fun deleteCompanionLink(bookKey: String) {
        linksFlow.update { it - bookKey }
    }

    override suspend fun getAnchorsForChapter(
        bookKey: String,
        companionId: String,
        chapterIndex: Int
    ): List<ReadAlongAnchorEntity> = synchronized(anchorsLock) {
        anchorsByKey[Triple(bookKey, companionId, chapterIndex)].orEmpty()
    }

    override suspend fun getAnchorsForBook(
        bookKey: String,
        companionId: String
    ): List<ReadAlongAnchorEntity> = synchronized(anchorsLock) {
        anchorsByKey.entries
            .filter { it.key.first == bookKey && it.key.second == companionId }
            .flatMap { it.value }
            .sortedWith(compareBy<ReadAlongAnchorEntity> { it.startMs }.thenBy { it.chapterIndex }.thenBy { it.segmentIndex })
    }

    override suspend fun replaceChapterAnchors(
        bookKey: String,
        companionId: String,
        chapterIndex: Int,
        anchors: List<ReadAlongAnchorEntity>,
        checkpoint: ReadAlongChapterCheckpointEntity
    ) {
        synchronized(anchorsLock) {
            val key = Triple(bookKey, companionId, chapterIndex)
            anchorsByKey[key] = anchors.sortedBy { it.segmentIndex }
            checkpointsByKey[key] = checkpoint
        }
    }

    override suspend fun getCheckpointsForBook(
        bookKey: String,
        companionId: String
    ): List<ReadAlongChapterCheckpointEntity> = synchronized(anchorsLock) {
        checkpointsByKey.entries
            .filter { it.key.first == bookKey && it.key.second == companionId }
            .map { it.value }
            .sortedBy { it.chapterIndex }
    }

    override suspend fun getChapterCheckpoint(
        bookKey: String,
        companionId: String,
        chapterIndex: Int
    ): ReadAlongChapterCheckpointEntity? = synchronized(anchorsLock) {
        checkpointsByKey[Triple(bookKey, companionId, chapterIndex)]
    }

    override suspend fun clearBookAlignment(bookKey: String, companionId: String) {
        synchronized(anchorsLock) {
            anchorsByKey.keys.removeAll { it.first == bookKey && it.second == companionId }
            checkpointsByKey.keys.removeAll { it.first == bookKey && it.second == companionId }
        }
    }
}
