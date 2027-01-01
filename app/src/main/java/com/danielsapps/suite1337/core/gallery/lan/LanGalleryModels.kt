package com.danielsapps.suite1337.core.gallery.lan

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy
import java.io.File
import java.security.MessageDigest
import java.util.Locale

const val LAN_BUCKET_PREFIX = "lan:"
const val LAN_ALBUM_SUBPATH_SEP = "::"
const val LAN_GALLERY_SNAPSHOT_FILE_NAME = "lan_gallery_albums_snapshot.json"

enum class GallerySection(@param:StringRes @get:StringRes val titleRes: Int) {
    MAIN(R.string.gallery_section_main),
    HIDDEN(R.string.gallery_section_hidden),
    LAN(R.string.gallery_section_lan)
}

enum class GallerySectionFilter {
    ALL,
    MAIN,
    HIDDEN,
    LAN
}

data class LanGalleryFolderMeta(
    val registrationFolderId: String,
    val rootUri: String,
    val mountId: String,
    val albumRemotePath: String,
    val serverId: String,
    val protocolLabel: String,
    val serverDisplayName: String,
    val includeSubfolders: Boolean,
    val tieToHiddenToggle: Boolean,
    val isOfflineCached: Boolean,
    val childSubfolderCount: Int = 0,
    val hasSyncError: Boolean = false,
    val totalSizeBytes: Long = 0L,
    val latestModifiedMs: Long = 0L
) {
    val serverBadgeText: String
        get() = formatLanServerBadge(protocolLabel, serverDisplayName)
}

fun formatLanServerBadge(protocolLabel: String, serverDisplayName: String): String {
    val proto = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(protocolLabel)
        .ifBlank { protocolLabel.trim().ifBlank { "LAN" } }
    val host = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(serverDisplayName)
    return if (host.isEmpty()) proto else "$proto • $host"
}

data class LanGalleryAlbumSummary(
    val bucketId: String,
    val registrationFolderId: String,
    val rootUri: String,
    val mountId: String,
    val albumRemotePath: String,
    val serverId: String,
    val protocolLabel: String,
    val serverDisplayName: String,
    val displayName: String,
    val itemCount: Int,
    val latestModifiedSec: Long,
    val coverRelativePath: String,
    val coverName: String,
    val coverIsVideo: Boolean,
    val coverSizeBytes: Long,
    val coverModifiedMs: Long,
    val includeSubfolders: Boolean,
    val tieToHiddenToggle: Boolean,
    val isOfflineCached: Boolean = false,
    val parentRelativePath: String = "",
    val mediaTagName: String = com.danielsapps.suite1337.core.gallery.FolderMediaTag.MIXED.name,
    val childSubfolderCount: Int = 0,
    val hasSyncError: Boolean = false,
    val totalSizeBytes: Long = 0L,
    val latestModifiedMs: Long = 0L
)

data class GallerySectionPartition(
    val mainFolders: List<GalleryFolder>,
    val hiddenFolders: List<GalleryFolder>,
    val lanFolders: List<GalleryFolder>,
    val visibleSections: List<GallerySection>,
    val effectiveFilter: GallerySectionFilter
) {
    val showSectionSelectorBar: Boolean
        get() = visibleSections.size >= 2

    fun foldersFor(section: GallerySection): List<GalleryFolder> = when (section) {
        GallerySection.MAIN -> mainFolders
        GallerySection.HIDDEN -> hiddenFolders
        GallerySection.LAN -> lanFolders
    }

    val filteredFolders: List<GalleryFolder>
        get() = when (effectiveFilter) {
            GallerySectionFilter.ALL -> buildList(mainFolders.size + hiddenFolders.size + lanFolders.size) {
                if (GallerySection.MAIN in visibleSections) addAll(mainFolders)
                if (GallerySection.HIDDEN in visibleSections) addAll(hiddenFolders)
                if (GallerySection.LAN in visibleSections) addAll(lanFolders)
            }
            GallerySectionFilter.MAIN -> mainFolders
            GallerySectionFilter.HIDDEN -> hiddenFolders
            GallerySectionFilter.LAN -> lanFolders
        }
}

object LanGalleryIds {
    fun deterministicFolderId(rootUri: String): String {
        val norm = rootUri.trim().trimEnd('/').lowercase(Locale.US)
        val digest = MessageDigest.getInstance("SHA-256").digest(norm.toByteArray(Charsets.UTF_8))
        return buildString(16) {
            for (i in 0 until 8) {
                val v = digest[i].toInt() and 0xFF
                append("0123456789abcdef"[v ushr 4])
                append("0123456789abcdef"[v and 0x0F])
            }
        }
    }

    fun albumBucketId(folderId: String, relativeSubPath: String): String {
        val clean = relativeSubPath.trim().trim('/').replace('\\', '/')
        return if (clean.isEmpty()) {
            "$LAN_BUCKET_PREFIX$folderId"
        } else {
            "$LAN_BUCKET_PREFIX$folderId$LAN_ALBUM_SUBPATH_SEP$clean"
        }
    }

    fun parseRegistrationFolderId(bucketId: String?): String? {
        if (bucketId == null || !bucketId.startsWith(LAN_BUCKET_PREFIX)) return null
        val rest = bucketId.removePrefix(LAN_BUCKET_PREFIX)
        if (rest.isBlank()) return null
        return rest.substringBefore(LAN_ALBUM_SUBPATH_SEP).takeIf { it.isNotBlank() }
    }

    fun parseSubPath(bucketId: String?): String {
        if (bucketId == null || !bucketId.startsWith(LAN_BUCKET_PREFIX)) return ""
        val rest = bucketId.removePrefix(LAN_BUCKET_PREFIX)
        val sepIdx = rest.indexOf(LAN_ALBUM_SUBPATH_SEP)
        return if (sepIdx < 0) "" else rest.substring(sepIdx + LAN_ALBUM_SUBPATH_SEP.length).trim('/')
    }
}

object LanGalleryVisibilityEvaluator {
    fun isEffectiveHiddenUnlocked(
        showHiddenFolders: Boolean,
        isHiddenFoldersFeatureEnabled: Boolean = true,
        requirePrivacyAuth: Boolean = false,
        isPrivacyUnlocked: Boolean = true
    ): Boolean =
        showHiddenFolders &&
            isHiddenFoldersFeatureEnabled &&
            (!requirePrivacyAuth || isPrivacyUnlocked)

    fun isFolderVisible(
        tieToHiddenToggle: Boolean,
        policy: LanGalleryVisibilityPolicy,
        showUnlockedLanFolders: Boolean,
        effectiveHiddenUnlocked: Boolean,
        remoteFeatureEnabled: Boolean = true
    ): Boolean {
        if (!remoteFeatureEnabled) return false
        return when (policy) {
            LanGalleryVisibilityPolicy.HIDE_ALL_LAN_FOLDERS -> false
            LanGalleryVisibilityPolicy.TIE_ALL_TO_HIDDEN_TOGGLE -> effectiveHiddenUnlocked
            LanGalleryVisibilityPolicy.PER_FOLDER_SETTING ->
                if (tieToHiddenToggle) effectiveHiddenUnlocked else showUnlockedLanFolders
        }
    }

    fun isFolderGatedByHiddenToggle(
        tieToHiddenToggle: Boolean,
        policy: LanGalleryVisibilityPolicy
    ): Boolean =
        policy == LanGalleryVisibilityPolicy.TIE_ALL_TO_HIDDEN_TOGGLE ||
            (policy == LanGalleryVisibilityPolicy.PER_FOLDER_SETTING && tieToHiddenToggle)
}

object GallerySectionPartitioner {
    fun partition(
        localFolders: List<GalleryFolder>,
        visibleLanFolders: List<GalleryFolder>,
        effectiveHiddenUnlocked: Boolean,
        activeFilter: GallerySectionFilter,
        showMainWhenEmpty: Boolean = true
    ): GallerySectionPartition {
        val main = ArrayList<GalleryFolder>(localFolders.size)
        val hidden = ArrayList<GalleryFolder>()
        for (folder in localFolders) {
            if (folder.isLanFolder) continue
            val isHidden = folder.isHiddenFolder ||
                folder.hasNomedia ||
                folder.bucketId.startsWith("hidden:")
            if (isHidden) {
                if (effectiveHiddenUnlocked) {
                    hidden.add(folder)
                }
            } else {
                main.add(folder)
            }
        }
        val lan = visibleLanFolders.filter { it.isLanFolder }
        val visibleSections = buildList {
            if (main.isNotEmpty() || (showMainWhenEmpty && hidden.isEmpty() && lan.isEmpty())) {
                add(GallerySection.MAIN)
            }
            if (effectiveHiddenUnlocked && hidden.isNotEmpty()) {
                add(GallerySection.HIDDEN)
            }
            if (lan.isNotEmpty()) {
                add(GallerySection.LAN)
            }
        }
        val effectiveFilter = when (activeFilter) {
            GallerySectionFilter.ALL -> GallerySectionFilter.ALL
            GallerySectionFilter.MAIN ->
                if (GallerySection.MAIN in visibleSections) GallerySectionFilter.MAIN else GallerySectionFilter.ALL
            GallerySectionFilter.HIDDEN ->
                if (GallerySection.HIDDEN in visibleSections) GallerySectionFilter.HIDDEN else GallerySectionFilter.ALL
            GallerySectionFilter.LAN ->
                if (GallerySection.LAN in visibleSections) GallerySectionFilter.LAN else GallerySectionFilter.ALL
        }
        return GallerySectionPartition(
            mainFolders = main,
            hiddenFolders = hidden,
            lanFolders = lan,
            visibleSections = visibleSections,
            effectiveFilter = effectiveFilter
        )
    }
}

object LanGalleryAlbumsJsonCodec {
    fun encode(albums: List<LanGalleryAlbumSummary>): String =
        ImmichJson.stringify(
            ImmichJson.arr(
                albums.map { a ->
                    ImmichJson.obj(
                        "bucketId" to a.bucketId,
                        "registrationFolderId" to a.registrationFolderId,
                        "rootUri" to a.rootUri,
                        "mountId" to a.mountId,
                        "albumRemotePath" to a.albumRemotePath,
                        "serverId" to a.serverId,
                        "protocolLabel" to a.protocolLabel,
                        "serverDisplayName" to a.serverDisplayName,
                        "displayName" to a.displayName,
                        "itemCount" to a.itemCount,
                        "latestModifiedSec" to a.latestModifiedSec,
                        "coverRelativePath" to a.coverRelativePath,
                        "coverName" to a.coverName,
                        "coverIsVideo" to a.coverIsVideo,
                        "coverSizeBytes" to a.coverSizeBytes,
                        "coverModifiedMs" to a.coverModifiedMs,
                        "includeSubfolders" to a.includeSubfolders,
                        "tieToHiddenToggle" to a.tieToHiddenToggle,
                        "parentRelativePath" to a.parentRelativePath,
                        "mediaTagName" to a.mediaTagName,
                        "childSubfolderCount" to a.childSubfolderCount,
                        "totalSizeBytes" to a.totalSizeBytes,
                        "latestModifiedMs" to a.latestModifiedMs
                    )
                }
            )
        )

    fun decode(rawJson: String): List<LanGalleryAlbumSummary> {
        if (rawJson.isBlank()) return emptyList()
        val parsed = ImmichJson.parseArrayOrNull(rawJson) ?: return emptyList()
        return parsed.objects().mapNotNull { o ->
            val bucketId = o.nonBlankString("bucketId") ?: return@mapNotNull null
            val regId = o.nonBlankString("registrationFolderId") ?: return@mapNotNull null
            val mountId = o.nonBlankString("mountId") ?: return@mapNotNull null
            LanGalleryAlbumSummary(
                bucketId = bucketId,
                registrationFolderId = regId,
                rootUri = o.string("rootUri").orEmpty(),
                mountId = mountId,
                albumRemotePath = o.string("albumRemotePath").orEmpty().ifBlank { "/" },
                serverId = o.string("serverId").orEmpty(),
                protocolLabel = o.string("protocolLabel").orEmpty(),
                serverDisplayName = o.string("serverDisplayName").orEmpty(),
                displayName = o.string("displayName").orEmpty(),
                itemCount = (o.int("itemCount") ?: 0).coerceAtLeast(0),
                latestModifiedSec = (o.long("latestModifiedSec") ?: 0L).coerceAtLeast(0L),
                coverRelativePath = o.string("coverRelativePath").orEmpty(),
                coverName = o.string("coverName").orEmpty(),
                coverIsVideo = o.boolean("coverIsVideo") ?: false,
                coverSizeBytes = (o.long("coverSizeBytes") ?: 0L).coerceAtLeast(0L),
                coverModifiedMs = (o.long("coverModifiedMs") ?: 0L).coerceAtLeast(0L),
                includeSubfolders = o.boolean("includeSubfolders") ?: true,
                tieToHiddenToggle = o.boolean("tieToHiddenToggle") ?: true,
                parentRelativePath = o.string("parentRelativePath").orEmpty(),
                mediaTagName = o.string("mediaTagName").orEmpty()
                    .ifBlank { com.danielsapps.suite1337.core.gallery.FolderMediaTag.MIXED.name },
                childSubfolderCount = (o.int("childSubfolderCount") ?: 0).coerceAtLeast(0),
                totalSizeBytes = (o.long("totalSizeBytes") ?: 0L).coerceAtLeast(0L),
                latestModifiedMs = (o.long("latestModifiedMs") ?: 0L).coerceAtLeast(0L)
            )
        }
    }
}

/**
 * Cold-start disk snapshot (`filesDir/lan_gallery_albums_snapshot.json`) strictly omitting
 * `tieToHiddenToggle == true` albums so locked cold starts leave zero trace on disk or in RAM.
 */
class LanGallerySnapshotCache(private val file: File) {
    @Synchronized
    fun readUnlockedSnapshot(): List<LanGalleryAlbumSummary> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyList()
        return LanGalleryAlbumsJsonCodec.decode(raw)
            .filterNot { it.tieToHiddenToggle }
    }

    @Synchronized
    fun writeUnlockedSnapshot(albums: List<LanGalleryAlbumSummary>) {
        val unlockedOnly = albums.filterNot { it.tieToHiddenToggle }
        runCatching {
            file.parentFile?.mkdirs()
            if (unlockedOnly.isEmpty()) {
                if (file.exists()) file.delete()
                return
            }
            val json = LanGalleryAlbumsJsonCodec.encode(unlockedOnly)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(json, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
