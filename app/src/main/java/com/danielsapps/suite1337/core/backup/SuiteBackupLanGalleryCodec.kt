package com.danielsapps.suite1337.core.backup

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity

internal object SuiteBackupLanGalleryCodec {
    fun encode(items: List<IncludedNetworkGalleryFolderEntity>): ImmichJsonArray =
        ImmichJson.arr(
            items.map { f ->
                ImmichJson.obj(
                    "folderId" to f.folderId,
                    "rootUri" to f.rootUri,
                    "mountId" to f.mountId,
                    "remotePath" to f.remotePath,
                    "serverId" to f.serverId,
                    "protocolLabel" to f.protocolLabel,
                    "serverDisplayName" to f.serverDisplayName,
                    "customDisplayName" to f.customDisplayName,
                    "includeSubfolders" to f.includeSubfolders,
                    "tieToHiddenToggle" to f.tieToHiddenToggle,
                    "addedAtMs" to f.addedAtMs,
                    "lastSyncedAtMs" to f.lastSyncedAtMs,
                    "cachedItemCount" to f.cachedItemCount,
                    "cachedSubfolderCount" to f.cachedSubfolderCount,
                    "cachedCoverRelativePath" to f.cachedCoverRelativePath,
                    "cachedCoverIsVideo" to f.cachedCoverIsVideo,
                    "cachedCoverSizeBytes" to f.cachedCoverSizeBytes,
                    "cachedCoverModifiedMs" to f.cachedCoverModifiedMs,
                    "cachedAlbumsJson" to f.cachedAlbumsJson
                )
            }
        )

    fun decode(array: ImmichJsonArray?): List<IncludedNetworkGalleryFolderEntity> =
        array?.objects()?.mapNotNull { o ->
            val folderId = o.nonBlankString("folderId") ?: return@mapNotNull null
            val rootUri = o.nonBlankString("rootUri") ?: return@mapNotNull null
            val mountId = o.nonBlankString("mountId") ?: return@mapNotNull null
            IncludedNetworkGalleryFolderEntity(
                folderId = folderId,
                rootUri = rootUri,
                mountId = mountId,
                remotePath = o.string("remotePath").orEmpty().ifBlank { "/" },
                serverId = o.string("serverId").orEmpty(),
                protocolLabel = o.string("protocolLabel").orEmpty(),
                serverDisplayName = o.string("serverDisplayName").orEmpty(),
                customDisplayName = o.string("customDisplayName").orEmpty(),
                includeSubfolders = o.boolean("includeSubfolders") ?: true,
                tieToHiddenToggle = o.boolean("tieToHiddenToggle") ?: true,
                addedAtMs = o.long("addedAtMs") ?: 0L,
                lastSyncedAtMs = o.long("lastSyncedAtMs") ?: 0L,
                cachedItemCount = o.int("cachedItemCount") ?: 0,
                cachedSubfolderCount = o.int("cachedSubfolderCount") ?: 0,
                cachedCoverRelativePath = o.string("cachedCoverRelativePath").orEmpty(),
                cachedCoverIsVideo = o.boolean("cachedCoverIsVideo") ?: false,
                cachedCoverSizeBytes = o.long("cachedCoverSizeBytes") ?: 0L,
                cachedCoverModifiedMs = o.long("cachedCoverModifiedMs") ?: 0L,
                cachedAlbumsJson = o.string("cachedAlbumsJson").orEmpty(),
            )
        }.orEmpty()
}
