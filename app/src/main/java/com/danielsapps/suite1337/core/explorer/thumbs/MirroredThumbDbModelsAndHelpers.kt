package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import org.json.JSONObject

data class MirroredThumbFolderSpec(
    val mountId: String,
    val providerType: ExplorerProviderType,
    val folderPath: String,
    val serverLabelOrHost: String = "",
    val shareOrVolumeLabel: String = ""
) {
    val isCryptomator: Boolean
        get() = providerType == ExplorerProviderType.CRYPTOMATOR ||
            mountId.startsWith("cryptomator:", ignoreCase = true)

    val folderKey: String
        get() = ThumbCanonicalKeys.folderKey(mountId, folderPath)
}

data class MappedThumbSourceFolder(
    val mountId: String,
    val providerTypeName: String,
    val folderPath: String,
    val displayPath: String
)

data class ThumbsDbInspectionInfo(
    val dbFilePath: String,
    val mirroredRelativePath: String,
    val mappedSource: MappedThumbSourceFolder?,
    val exists: Boolean,
    val entryCount: Int,
    val dbSizeBytes: Long,
    val deadBytes: Long,
    val formatVersion: String = "1337PK02 v2",
    val hashFileExists: Boolean = false,
    val fullHashCount: Int = 0,
    val sampleOnlyHashCount: Int = 0,
    val hashFileSizeBytes: Long = 0L,
)

data class ThumbsDbBranchSummary(
    val branchName: String,
    val directoryPath: String,
    val databaseCount: Int,
    val totalBytes: Long,
    val hashFileCount: Int = 0,
    val hashTotalBytes: Long = 0L,
)

data class ThumbsDbOverviewStats(
    val rootPath: String,
    val totalDatabases: Int,
    val totalBytes: Long,
    val branches: List<ThumbsDbBranchSummary>,
    val totalHashFiles: Int = 0,
    val totalHashBytes: Long = 0L,
    val totalFullHashes: Int = 0,
    val totalSampleOnlyHashes: Int = 0,
)

data class ThumbReconcileResult(
    val prunedEntries: Int = 0,
    val deletedEmptyDb: Boolean = false,
    val compactedDb: Boolean = false,
    val deletedChildSubtrees: Int = 0,
    val bytesReclaimed: Long = 0L,
    val skipped: Boolean = false,
    val prunedHashEntries: Int = 0,
    val deletedEmptyHashFile: Boolean = false,
)

internal object MirroredThumbDbHelpers {

    const val AUTO_COMPACT_MIN_DEAD_BYTES = 512L * 1024L // 512 KiB
    const val AUTO_COMPACT_HARD_DEAD_BYTES = 4L * 1024L * 1024L // 4 MiB

    fun shouldAutoCompact(deadBytes: Long, dbFileBytes: Long): Boolean {
        if (deadBytes <= 0L) return false
        if (deadBytes >= AUTO_COMPACT_HARD_DEAD_BYTES) return true
        return deadBytes >= AUTO_COMPACT_MIN_DEAD_BYTES && dbFileBytes > 0L && deadBytes * 5L >= dbFileBytes
    }

    fun computeMirroredRelativeDir(
        spec: MirroredThumbFolderSpec,
        canonicalServerSegmentResolver: ((mountId: String, providerType: ExplorerProviderType, rawServerLabelOrHost: String) -> String)? = null
    ): String? {
        if (spec.isCryptomator) return null
        val cleanFolder = ExplorerPathUtils.normalizePath(spec.folderPath).replace('\\', '/')
        val segments = when (spec.providerType) {
            ExplorerProviderType.LOCAL_DIRECT,
            ExplorerProviderType.SHIZUKU,
            ExplorerProviderType.ROOT -> {
                val primaryRoot = MirroredThumbDbStore.PRIMARY_INTERNAL_ROOT.trimEnd('/')
                if (cleanFolder.equals(primaryRoot, ignoreCase = true) ||
                    cleanFolder.startsWith("$primaryRoot/", ignoreCase = true)
                ) {
                    val rel = cleanFolder.removePrefix(primaryRoot).trim('/')
                    buildList {
                        add("Local")
                        add("Internal")
                        rel.split('/').filter { it.isNotBlank() }.forEach { add(sanitizeSegment(it)) }
                    }
                } else {
                    val vol = sanitizeSegment(spec.shareOrVolumeLabel.ifBlank { inferVolumeLabel(cleanFolder) })
                    val rel = cleanFolder.trim('/')
                    buildList {
                        add("Local")
                        add(vol)
                        rel.split('/').filter { it.isNotBlank() }.forEach { add(sanitizeSegment(it)) }
                    }
                }
            }
            ExplorerProviderType.SAF_TREE -> {
                val vol = sanitizeSegment(spec.shareOrVolumeLabel.ifBlank { spec.mountId })
                val rel = cleanFolder.trim('/')
                buildList {
                    add("Local")
                    add(vol)
                    rel.split('/').filter { it.isNotBlank() }.forEach { add(sanitizeSegment(it)) }
                }
            }
            ExplorerProviderType.SMB -> {
                val strippedLabel = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(spec.serverLabelOrHost)
                val strippedMount = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(spec.mountId)
                val server = canonicalServerSegmentResolver?.invoke(spec.mountId, spec.providerType, strippedLabel)
                    ?.takeIf { it.isNotBlank() }?.let(::sanitizeSegment)
                    ?: sanitizeSegment(strippedLabel.ifBlank { strippedMount })
                val effectiveShareHint = spec.shareOrVolumeLabel.takeUnless {
                    com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.isLikelyMountIdNotShare(it, spec.mountId)
                }.orEmpty()
                val parts = cleanFolder.trim('/').split('/').filter { it.isNotBlank() }
                val share = sanitizeSegment(
                    effectiveShareHint.ifBlank { parts.firstOrNull().orEmpty().ifBlank { "root" } }
                )
                val subParts = if (effectiveShareHint.isNotBlank() && parts.firstOrNull()
                        ?.equals(effectiveShareHint, ignoreCase = true) == true
                ) {
                    parts.drop(1)
                } else if (effectiveShareHint.isBlank() && parts.isNotEmpty()) {
                    parts.drop(1)
                } else {
                    parts
                }
                buildList {
                    add("SMB")
                    add(server)
                    add(share)
                    subParts.forEach { add(sanitizeSegment(it)) }
                }
            }
            ExplorerProviderType.ARCHIVE -> return null
            else -> {
                val proto = protocolBranchName(spec.providerType)
                val strippedLabel = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(spec.serverLabelOrHost)
                val strippedMount = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(spec.mountId)
                val server = canonicalServerSegmentResolver?.invoke(spec.mountId, spec.providerType, strippedLabel)
                    ?.takeIf { it.isNotBlank() }?.let(::sanitizeSegment)
                    ?: sanitizeSegment(strippedLabel.ifBlank { strippedMount })
                buildList {
                    add(proto)
                    add(server)
                    cleanFolder.trim('/').split('/').filter { it.isNotBlank() }.forEach { add(sanitizeSegment(it)) }
                }
            }
        }
        return segments.joinToString(File.separator)
    }

    fun compactWithOverridesLocked(
        dbFile: File,
        tmpFile: File,
        currentIndex: PackV2Index,
        overrides: Map<String, PackWriteItem>
    ) {
        val rebuilt = ArrayList<PackWriteItem>(currentIndex.entries.size + overrides.size)
        currentIndex.entries.values.forEach { entry ->
            if (entry.fileName in overrides) return@forEach
            val slice = readSlicePositional(dbFile, entry.blobOffset, entry.blobLength) ?: return@forEach
            rebuilt += PackWriteItem(
                fileName = entry.fileName,
                sourceSizeBytes = entry.sourceSizeBytes,
                sourceModifiedMs = entry.sourceModifiedMs,
                width = entry.width,
                height = entry.height,
                format = entry.format,
                encodedBytes = slice
            )
        }
        rebuilt.addAll(overrides.values)
        val bytes = FolderThumbPackCodec.encodeFullV2(rebuilt)
        writeFileAtomic(dbFile, tmpFile, bytes)
    }

    fun readIndexFromDisk(dbFile: File): PackV2Index? = runCatching {
        val totalLen = dbFile.length()
        if (totalLen < FolderThumbPackCodec.FOOTER_SIZE_V2) return@runCatching null
        FileChannel.open(dbFile.toPath(), StandardOpenOption.READ).use { ch ->
            val footerBuf = ByteBuffer.allocate(FolderThumbPackCodec.FOOTER_SIZE_V2)
            readChannelFully(ch, footerBuf, totalLen - FolderThumbPackCodec.FOOTER_SIZE_V2)
            val footer = FolderThumbPackCodec.parseFooter(footerBuf.array(), totalLen) ?: return@use null
            val indexBuf = ByteBuffer.allocate(footer.indexLength)
            readChannelFully(ch, indexBuf, footer.indexOffset)
            FolderThumbPackCodec.parseIndex(indexBuf.array(), footer, totalLen)
        }
    }.getOrNull()

    fun readSlicePositional(dbFile: File, offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0) return null
        return runCatching {
            FileChannel.open(dbFile.toPath(), StandardOpenOption.READ).use { ch ->
                val buf = ByteBuffer.allocate(length)
                if (!readChannelFully(ch, buf, offset)) null else buf.array()
            }
        }.getOrNull()
    }

    fun readChannelFully(ch: FileChannel, buf: ByteBuffer, startOffset: Long): Boolean {
        var pos = startOffset
        while (buf.hasRemaining()) {
            val n = ch.read(buf, pos)
            if (n <= 0) return false
            pos += n
        }
        return true
    }

    fun writeFileAtomic(target: File, tmp: File, bytes: ByteArray) {
        tmp.writeBytes(bytes)
        runCatching {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {
            runCatching { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                .onFailure {
                    target.writeBytes(bytes)
                    runCatching { tmp.delete() }
                }
        }
    }

    fun resolveFallbackMappedSource(relPath: String): MappedThumbSourceFolder? {
        val parts = relPath.replace('\\', '/').split('/').filter { it.isNotBlank() }.dropLast(1)
        if (parts.isEmpty()) return null
        return when (parts[0]) {
            "Local" -> {
                if (parts.size >= 2 && parts[1] == "Internal") {
                    val sub = parts.drop(2).joinToString("/")
                    val root = MirroredThumbDbStore.PRIMARY_INTERNAL_ROOT
                    val p = if (sub.isEmpty()) root else "$root/$sub"
                    MappedThumbSourceFolder("local_primary", ExplorerProviderType.LOCAL_DIRECT.name, p, p)
                } else null
            }
            "SMB" -> {
                if (parts.size >= 3) {
                    val host = parts[1]
                    val share = parts[2]
                    val sub = parts.drop(3).joinToString("/")
                    val folderPath = if (sub.isEmpty()) "/$share" else "/$share/$sub"
                    MappedThumbSourceFolder("smb_primary", ExplorerProviderType.SMB.name, folderPath, "smb://$host$folderPath")
                } else null
            }
            else -> null
        }
    }

    fun readManifest(root: File): Map<String, MappedThumbSourceFolder> {
        val mf = File(root, MirroredThumbDbStore.MANIFEST_FILE_NAME)
        if (!mf.isFile) return emptyMap()
        val parsed = LinkedHashMap<String, MappedThumbSourceFolder>()
        runCatching {
            val json = JSONObject(mf.readText(StandardCharsets.UTF_8))
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = json.optJSONObject(k) ?: continue
                parsed[k] = MappedThumbSourceFolder(
                    mountId = o.optString("m"),
                    providerTypeName = o.optString("p"),
                    folderPath = o.optString("f"),
                    displayPath = o.optString("d")
                )
            }
        }
        return parsed
    }

    fun writeManifest(root: File, reverseMap: Map<String, MappedThumbSourceFolder>) {
        runCatching {
            val json = JSONObject()
            reverseMap.forEach { (k, v) ->
                json.put(
                    k,
                    JSONObject()
                        .put("m", v.mountId)
                        .put("p", v.providerTypeName)
                        .put("f", v.folderPath)
                        .put("d", v.displayPath)
                )
            }
            val mf = File(root, MirroredThumbDbStore.MANIFEST_FILE_NAME)
            val tmp = File(root, "${MirroredThumbDbStore.MANIFEST_FILE_NAME}.tmp")
            writeFileAtomic(mf, tmp, json.toString().toByteArray(StandardCharsets.UTF_8))
        }
    }

    fun pruneEmptyParentDirs(startDir: File?, root: File) {
        val rootCanon = root.canonicalPathSafe()
        var cur = startDir
        while (cur != null && !cur.canonicalPathSafe().equals(rootCanon, ignoreCase = true)) {
            val children = cur.listFiles()
            if (children != null && children.isEmpty()) {
                runCatching { cur.delete() }
                cur = cur.parentFile
            } else {
                break
            }
        }
    }

    fun ensureWritableDir(dir: File): Boolean = runCatching {
        if (!dir.exists()) dir.mkdirs()
        dir.isDirectory && dir.canWrite()
    }.getOrDefault(false)

    fun ensureNomediaFile(root: File) {
        runCatching {
            val nomedia = File(root, ".nomedia")
            if (!nomedia.exists()) nomedia.createNewFile()
        }
    }

    fun relativeFromRoot(root: File, target: File): String? {
        val r = root.canonicalPathSafe().replace('\\', '/').trimEnd('/')
        val t = target.canonicalPathSafe().replace('\\', '/')
        return if (t.startsWith("$r/", ignoreCase = true)) {
            t.substring(r.length + 1).replace('/', File.separatorChar)
        } else null
    }

    fun matchesRoot(normPath: String, rootNorm: String): Boolean =
        normPath == rootNorm || normPath.startsWith("$rootNorm/")

    fun File.canonicalPathSafe(): String = runCatching { canonicalPath }.getOrDefault(absolutePath)

    fun sanitizeSegment(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim('.', ' ')
        return cleaned.ifBlank { "root" }.take(96)
    }

    fun inferVolumeLabel(path: String): String {
        val segs = path.trim('/').split('/').filter { it.isNotBlank() }
        return if (segs.size >= 2 && segs[0].equals("storage", ignoreCase = true)) segs[1] else "External"
    }

    fun protocolBranchName(providerType: ExplorerProviderType): String = when (providerType) {
        ExplorerProviderType.SFTP -> "SFTP"
        ExplorerProviderType.FTPS -> "FTPS"
        ExplorerProviderType.WEBDAV -> "WebDAV"
        ExplorerProviderType.NEXTCLOUD -> "Nextcloud"
        ExplorerProviderType.GOOGLE_DRIVE -> "GoogleDrive"
        ExplorerProviderType.DROPBOX -> "Dropbox"
        ExplorerProviderType.ONEDRIVE -> "OneDrive"
        ExplorerProviderType.BOX -> "Box"
        ExplorerProviderType.S3 -> "S3"
        else -> providerType.name
    }
}
