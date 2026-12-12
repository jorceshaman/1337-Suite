package com.danielsapps.suite1337.core.explorer.tools

import com.danielsapps.suite1337.core.automation.ExternalAutomationManager
import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCreateRequest
import com.danielsapps.suite1337.core.explorer.archive.ArchiveExtractRequest
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormat
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSourceRef
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.provider.SafDocumentIdCodec
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.security.SecretVault
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.ExplorerRenameBatchEntity
import com.danielsapps.suite1337.data.local.ExplorerRenameHistoryDao
import com.danielsapps.suite1337.data.local.ExplorerRenameItemEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.AesVersion
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest

class ExplorerToolsAndAutomationTest {

    @Test
    fun `BatchRenameStudioEngine handles regex, metadata tokens, collisions, cycle swap, and undo`() = runBlocking {
        val tempDir = Files.createTempDirectory("suite1337_rename_test_").toFile()
        try {
            val fs = LocalDirectFileSystem("local_ren", "Rename", tempDir)
            File(tempDir, "IMG_001.png").writeBytes(minimalPngHeader(1280, 720))
            File(tempDir, "IMG_002.png").writeBytes(minimalPngHeader(640, 480))
            File(tempDir, "keep.png").writeBytes(byteArrayOf(1, 2, 3))

            val nodes = fs.listDirectory(fs.rootPath, includeHidden = false)
                .filter { it.name.startsWith("IMG_") }
                .sortedBy { it.name }
            val siblings = setOf("IMG_001.png", "IMG_002.png", "keep.png")

            // PNG header dimension sniffing + SHA-256 prefix
            val prober = BatchRenameStudioEngine.MetadataProber()
            val metaMap = nodes.associate { node ->
                node.path to prober.probeIfNeeded(fs, node, setOf("exif", "sha256"))
            }
            val expectedHash8 = MessageDigest.getInstance("SHA-256")
                .digest(File(tempDir, "IMG_001.png").readBytes())
                .take(4).joinToString("") { "%02x".format(it) }
            assertEquals(1280, metaMap[nodes[0].path]?.width)
            assertEquals(720, metaMap[nodes[0].path]?.height)
            assertEquals(expectedHash8, metaMap[nodes[0].path]?.sha256Prefix8)

            // Regex capture + counter + metadata token + case transform
            val spec = BatchRenameSpec(
                template = "{original}_{width}x{height}_{sha256_8}_{001}",
                findPattern = "IMG_(\\d+)",
                replacePattern = "Shot_$1",
                useRegex = true,
                nameCaseTransform = RenameCaseTransform.LOWERCASE,
                counterStart = 5,
                counterStep = 2
            )
            val plan = BatchRenameStudioEngine.computePlan(nodes, spec, siblings, metaMap)
            assertTrue(plan.canApply)
            assertEquals("shot_001_1280x720_${expectedHash8}_005.png", plan.items[0].proposedName)
            assertTrue(plan.items[1].proposedName.endsWith("_007.png"))

            // Duplicate target collision detection
            val dupPlan = BatchRenameStudioEngine.computePlan(
                nodes,
                BatchRenameSpec(template = "same_name"),
                siblings
            )
            assertFalse(dupPlan.canApply)
            assertEquals(2, dupPlan.conflictCount)
            assertTrue(dupPlan.items.all { it.status == RenamePreviewStatus.DUPLICATE_TARGET })

            // Existing sibling collision detection
            val existPlan = BatchRenameStudioEngine.computePlan(
                listOf(nodes[0]),
                BatchRenameSpec(template = "keep"),
                siblings
            )
            assertFalse(existPlan.canApply)
            assertEquals(RenamePreviewStatus.EXISTS_IN_FOLDER, existPlan.items[0].status)

            // Cycle-safe swap (a.txt <-> b.txt) + 1-tap Undo
            File(tempDir, "a.txt").writeText("content-A")
            File(tempDir, "b.txt").writeText("content-B")
            val abNodes = fs.listDirectory(fs.rootPath, includeHidden = false)
                .filter { it.name == "a.txt" || it.name == "b.txt" }
                .sortedBy { it.name }
            val swapPlan = BatchRenameStudioEngine.computePlan(
                nodes = abNodes,
                spec = BatchRenameSpec(
                    template = "{original}",
                    findPattern = "^a$|^b$",
                    replacePattern = "",
                    useRegex = true
                )
            ).let {
                BatchRenamePlan(
                    items = listOf(
                        BatchRenamePreviewItem(abNodes[0], "b.txt", RenamePreviewStatus.OK),
                        BatchRenamePreviewItem(abNodes[1], "a.txt", RenamePreviewStatus.OK)
                    )
                )
            }
            assertTrue(swapPlan.canApply)

            val dao = InMemoryExplorerRenameHistoryDao()
            val applied = BatchRenameStudioEngine.executeBatchRename(fs, fs.rootPath, swapPlan, dao, "Swap A/B")
            assertEquals(2, applied.renamedCount)
            assertNotNull(applied.batchId)
            assertEquals("content-B", File(tempDir, "a.txt").readText())
            assertEquals("content-A", File(tempDir, "b.txt").readText())

            val undone = BatchRenameStudioEngine.undoBatch(fs, applied.batchId!!, dao)
            assertEquals(2, undone.renamedCount)
            assertEquals("content-A", File(tempDir, "a.txt").readText())
            assertEquals("content-B", File(tempDir, "b.txt").readText())
            assertTrue(dao.getBatchById(applied.batchId)!!.isUndone)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `MyersLineDiffEngine aligns edits, inline spans, ignoreWhitespace, and hunks`() {
        val left = "alpha\nbeta old\ngamma\ndelta\nomega"
        val right = "alpha\nbeta new\ngamma\ninserted\ndelta\nomega"
        val res = MyersLineDiffEngine.diffTexts(left, right, ignoreWhitespace = false)
        assertTrue(res.hasChanges)
        assertEquals(1, res.addedCount)
        assertEquals(0, res.deletedCount)
        assertEquals(1, res.modifiedCount)
        assertEquals(2, res.hunkRowIndices.size)

        val modRow = res.rows.first { it.kind == DiffRowKind.MODIFIED }
        assertTrue(modRow.leftHighlights.isNotEmpty())
        assertTrue(modRow.rightHighlights.isNotEmpty())
        assertTrue(res.rows.any { it.kind == DiffRowKind.ADDED && it.rightText == "inserted" })

        val wsDiff = MyersLineDiffEngine.diffTexts("  hello   world", "hello world", ignoreWhitespace = true)
        assertFalse(wsDiff.hasChanges)
    }

    @Test
    fun `SquarifiedTreemapLayout conserves area and rolls up tiny items into Other`() {
        val items = listOf(
            TreemapItem("1", "/1", "Big", 600L, false, TreemapCategory.VIDEO),
            TreemapItem("2", "/2", "Med", 390L, false, TreemapCategory.IMAGE),
            TreemapItem("3", "/3", "Tiny1", 4L, false, TreemapCategory.OTHER),
            TreemapItem("4", "/4", "Tiny2", 3L, false, TreemapCategory.OTHER),
            TreemapItem("5", "/5", "Tiny3", 3L, false, TreemapCategory.OTHER)
        )
        val rects = SquarifiedTreemapLayout.layout(
            items = items,
            boundsWidth = 1000f,
            boundsHeight = 500f,
            maxVisibleTiles = 36,
            minAreaFraction = 0.01
        )
        assertEquals(3, rects.size)
        assertTrue(rects.any { it.item.id == SquarifiedTreemapLayout.OTHER_SYNTHETIC_ID && it.item.sizeBytes == 10L })
        val totalRectArea = rects.sumOf { it.area.toDouble() }
        assertEquals(500_000.0, totalRectArea, 5.0)
    }

    @Test
    fun `ArchiveManager creates and extracts WinZip AE-2 ZIP and AES-256 7z and zeros passwords`() = runBlocking {
        val root = Files.createTempDirectory("suite1337_enc_archive_test_").toFile()
        try {
            val srcDir = File(root, "src").apply { mkdirs() }
            val outDir = File(root, "out").apply { mkdirs() }
            val extZipDir = File(root, "ext_zip").apply { mkdirs() }
            val ext7zDir = File(root, "ext_7z").apply { mkdirs() }
            val stageDir = File(root, "stage").apply { mkdirs() }

            val payload = "Top-secret archive payload 1337!".repeat(100).toByteArray(StandardCharsets.UTF_8)
            val srcFile = File(srcDir, "secret.txt").apply { writeBytes(payload) }

            val srcFs = LocalDirectFileSystem("src", "Src", srcDir)
            val outFs = LocalDirectFileSystem("out", "Out", outDir)
            val extZipFs = LocalDirectFileSystem("ez", "ExtZip", extZipDir)
            val ext7zFs = LocalDirectFileSystem("e7", "Ext7z", ext7zDir)
            val registry = MountRegistry.forTesting(
                listOf(
                    ExplorerMount("src", "Src", "T", ExplorerProviderType.LOCAL_DIRECT, srcFs.rootPath, "") to srcFs,
                    ExplorerMount("out", "Out", "T", ExplorerProviderType.LOCAL_DIRECT, outFs.rootPath, "") to outFs,
                    ExplorerMount("ez", "ExtZip", "T", ExplorerProviderType.LOCAL_DIRECT, extZipFs.rootPath, "") to extZipFs,
                    ExplorerMount("e7", "Ext7z", "T", ExplorerProviderType.LOCAL_DIRECT, ext7zFs.rootPath, "") to ext7zFs
                )
            )
            val manager = ArchiveManager(null, registry, explicitStagingRoot = stageDir)

            // WinZip AE-2 AES-256 ZIP
            val zipCreatePwd = "ZipAe2Secret#99".toCharArray()
            val zipResult = manager.createArchiveWithPassword(
                ArchiveCreateRequest(
                    sources = listOf(ArchiveSourceRef("src", srcFile.absolutePath, srcFile.name, false)),
                    targetMountId = "out",
                    targetParentPath = outDir.absolutePath,
                    archiveFileName = "vault.zip",
                    format = ArchiveFormat.ZIP
                ),
                zipCreatePwd
            )
            assertTrue("Caller zip create password must be zeroed", zipCreatePwd.all { it == '\u0000' })
            val zipFile = File(zipResult.primaryOutputPath)
            ZipFile(zipFile).use { zf ->
                val header = zf.fileHeaders.first { !it.isDirectory }
                assertTrue(header.isEncrypted)
                assertEquals(EncryptionMethod.AES, header.encryptionMethod)
                assertEquals(AesVersion.TWO, header.aesExtraDataRecord.aesVersion)
                assertEquals(AesKeyStrength.KEY_STRENGTH_256, header.aesExtraDataRecord.aesKeyStrength)
            }
            val zipExtractPwd = "ZipAe2Secret#99".toCharArray()
            manager.extractArchiveWithPassword(
                ArchiveExtractRequest(
                    archiveMountId = "out",
                    archivePath = zipFile.absolutePath,
                    archiveName = "vault.zip",
                    targetMountId = "ez",
                    targetParentPath = extZipDir.absolutePath,
                    extractIntoSubfolder = false
                ),
                zipExtractPwd
            )
            assertTrue("Caller zip extract password must be zeroed", zipExtractPwd.all { it == '\u0000' })
            assertArrayEquals(payload, File(extZipDir, "secret.txt").readBytes())

            // AES-256 7z
            val szCreatePwd = "SevenZAes256#77".toCharArray()
            val szResult = manager.createArchiveWithPassword(
                ArchiveCreateRequest(
                    sources = listOf(ArchiveSourceRef("src", srcFile.absolutePath, srcFile.name, false)),
                    targetMountId = "out",
                    targetParentPath = outDir.absolutePath,
                    archiveFileName = "vault.7z",
                    format = ArchiveFormat.SEVEN_Z
                ),
                szCreatePwd
            )
            assertTrue("Caller 7z create password must be zeroed", szCreatePwd.all { it == '\u0000' })
            val szExtractPwd = "SevenZAes256#77".toCharArray()
            manager.extractArchiveWithPassword(
                ArchiveExtractRequest(
                    archiveMountId = "out",
                    archivePath = szResult.primaryOutputPath,
                    archiveName = "vault.7z",
                    targetMountId = "e7",
                    targetParentPath = ext7zDir.absolutePath,
                    extractIntoSubfolder = false
                ),
                szExtractPwd
            )
            assertTrue("Caller 7z extract password must be zeroed", szExtractPwd.all { it == '\u0000' })
            assertArrayEquals(payload, File(ext7zDir, "secret.txt").readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `SafDocumentIdCodec blocks path traversal and enforces privacy, feature flags, and vault opt-in`() {
        val docId = SafDocumentIdCodec.encode("smb_primary", "/Movies/clip.mp4")
        val decoded = SafDocumentIdCodec.decode(docId)
        assertEquals("smb_primary", decoded.mountId)
        assertEquals("/Movies/clip.mp4", decoded.path)

        try {
            SafDocumentIdCodec.decode("smb_primary::/../../etc/passwd")
            fail("Expected SecurityException on path traversal")
        } catch (_: SecurityException) {
            // expected
        }

        val visible = AppSettings(showAllFeatures = true)
        val smbMount = ExplorerMount("smb_primary", "NAS", "LAN", ExplorerProviderType.SMB, "/", "")
        val vaultMount = ExplorerMount("cryptomator_v1", "Vault", "F8", ExplorerProviderType.CRYPTOMATOR, "/", "")
        val smbConfig = mapOf(
            RemoteServiceId.SMB to RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                tier1LocalUrl = "smb://192.168.1.10/share",
                username = "josh",
                password = "pw"
            )
        )

        assertTrue(SafDocumentIdCodec.isMountEligibleForSaf(smbMount, visible, true, smbConfig, emptySet()))
        assertFalse(SafDocumentIdCodec.isMountEligibleForSaf(smbMount, visible, false, smbConfig, emptySet()))
        assertFalse(
            SafDocumentIdCodec.isMountEligibleForSaf(
                smbMount,
                AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.IMMICH_SMB_MEDIA.id)),
                true,
                smbConfig,
                emptySet()
            )
        )
        assertFalse(SafDocumentIdCodec.isMountEligibleForSaf(vaultMount, visible, true, smbConfig, emptySet()))
        assertTrue(SafDocumentIdCodec.isMountEligibleForSaf(vaultMount, visible, true, smbConfig, setOf("cryptomator_v1")))
    }

    @Test
    fun `ExternalAutomationManager rejects disabled state and rotates constant-time secret tokens`() = runBlocking {
        val vault = InMemorySecretVault()
        val manager = ExternalAutomationManager(vault)

        val token1 = manager.getOrCreateToken()
        assertFalse(manager.verifyToken(isAutomationEnabled = false, incomingToken = token1))
        assertTrue(manager.verifyToken(isAutomationEnabled = true, incomingToken = token1))
        assertFalse(manager.verifyToken(isAutomationEnabled = true, incomingToken = "wrong-token"))

        val token2 = manager.rotateToken()
        assertNotEquals(token1, token2)
        assertFalse(manager.verifyToken(isAutomationEnabled = true, incomingToken = token1))
        assertTrue(manager.verifyToken(isAutomationEnabled = true, incomingToken = token2))
    }

    @Test
    fun `SuiteBackupJsonCodec v2 round-trips all new servers, OPML, LUTs, bookmarks, presets, and automation`() {
        val settings = AppSettings(
            cryptomatorBookmarksRaw = "v1\u001FMyVault\u001Flocal_primary\u001F/vaults/v1\u001Ftrue",
            renamePresetsRaw = "p1\u001FPhoto Date\u001F{exif_date}_{001}\u001F\u001F\u001Ffalse\u001Ffalse\u001FUNCHANGED\u001FLOWERCASE\u001F1\u001F1",
            externalAutomationEnabled = true,
            automationAllowSyncPair = true,
            automationAllowAiWorkflow = false,
            automationAllowLocalServer = true
        )
        val serverConfigs = listOf(
            RemoteServiceConfig(RemoteServiceId.NAVIDROME, isEnabled = true, tier1LocalUrl = "http://10.0.0.2:4533", apiKeyOrToken = "nav-key"),
            RemoteServiceConfig(RemoteServiceId.NEXTCLOUD, isEnabled = true, tier1LocalUrl = "http://10.0.0.3:8080", username = "u", password = "app-pw"),
            RemoteServiceConfig(RemoteServiceId.JELLYFIN, isEnabled = true, tier1LocalUrl = "http://10.0.0.4:8096", apiKeyOrToken = "jf-key", jellyfinUserId = "uid-42"),
            RemoteServiceConfig(RemoteServiceId.AUDIOBOOKSHELF, isEnabled = true, tier1LocalUrl = "http://10.0.0.5:13378", apiKeyOrToken = "abs-key", absDefaultLibraryId = "lib-9"),
            RemoteServiceConfig(RemoteServiceId.LISTENBRAINZ, isEnabled = true, tier1LocalUrl = "https://api.listenbrainz.org", apiKeyOrToken = "lb-key", listenBrainzBackend = "MALOJA"),
            RemoteServiceConfig(RemoteServiceId.COMFYUI, isEnabled = true, tier1LocalUrl = "http://10.0.0.6:8188"),
            RemoteServiceConfig(RemoteServiceId.SD_WEBUI_FORGE, isEnabled = true, tier1LocalUrl = "http://10.0.0.7:7860"),
            RemoteServiceConfig(RemoteServiceId.PAPERLESS_NGX, isEnabled = true, tier1LocalUrl = "http://10.0.0.8:8000", apiKeyOrToken = "paper-tok"),
            RemoteServiceConfig(RemoteServiceId.OPDS, isEnabled = true, tier1LocalUrl = "http://10.0.0.9:8083/opds")
        )
        val opml = """<opml version="2.0"><body><outline text="Tech" xmlUrl="https://example.com/feed.xml"/></body></opml>"""
        val luts = ImmichJson.arr(listOf(ImmichJson.obj("name" to "Warm.cube", "content" to "LUT_3D_SIZE 2")))

        val payload = SuiteBackupArchivePayload(
            exportedAtEpochMs = 1_760_000_000_000L,
            appSettings = settings,
            serverConfigs = serverConfigs,
            podcastOpmlXml = opml,
            customLuts = luts,
            automationSecretToken = "auto-secret-token"
        )
        val decoded = SuiteBackupJsonCodec.decodePayload(SuiteBackupJsonCodec.encodePayload(payload))!!
        assertEquals(2, decoded.schemaVersion)
        assertEquals(settings.cryptomatorBookmarksRaw, decoded.appSettings.cryptomatorBookmarksRaw)
        assertEquals(settings.renamePresetsRaw, decoded.appSettings.renamePresetsRaw)
        assertTrue(decoded.appSettings.externalAutomationEnabled)
        assertFalse(decoded.appSettings.automationAllowAiWorkflow)
        assertTrue(decoded.appSettings.automationAllowLocalServer)
        assertEquals(opml, decoded.podcastOpmlXml)
        assertEquals(1, decoded.customLuts.size)
        assertEquals("auto-secret-token", decoded.automationSecretToken)
        assertEquals(serverConfigs.size, decoded.serverConfigs?.size)
        assertEquals("uid-42", decoded.serverConfigs?.first { it.serviceId == RemoteServiceId.JELLYFIN }?.jellyfinUserId)
        assertEquals("lib-9", decoded.serverConfigs?.first { it.serviceId == RemoteServiceId.AUDIOBOOKSHELF }?.absDefaultLibraryId)
        assertEquals("MALOJA", decoded.serverConfigs?.first { it.serviceId == RemoteServiceId.LISTENBRAINZ }?.listenBrainzBackend)
    }

    private fun minimalPngHeader(width: Int, height: Int): ByteArray {
        val buf = ByteBuffer.allocate(33)
        buf.put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        buf.putInt(13) // IHDR length
        buf.put("IHDR".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(width)
        buf.putInt(height)
        buf.put(byteArrayOf(8, 2, 0, 0, 0)) // bit depth, color type, comp, filter, interlace
        buf.putInt(0) // placeholder CRC
        return buf.array()
    }

    private class InMemorySecretVault : SecretVault {
        private val map = LinkedHashMap<String, String>()
        override suspend fun getSecret(key: String): String? = map[key]
        override suspend fun putSecret(key: String, value: String) {
            map[key] = value
        }

        override suspend fun removeSecret(key: String) {
            map.remove(key)
        }
    }

    private class InMemoryExplorerRenameHistoryDao : ExplorerRenameHistoryDao {
        private val batchesFlow = MutableStateFlow<List<ExplorerRenameBatchEntity>>(emptyList())
        private val itemsByBatch = LinkedHashMap<String, MutableList<ExplorerRenameItemEntity>>()

        override suspend fun insertBatch(batch: ExplorerRenameBatchEntity) {
            batchesFlow.value = (batchesFlow.value.filterNot { it.batchId == batch.batchId } + batch)
                .sortedByDescending { it.createdAtMs }
        }

        override suspend fun insertItems(items: List<ExplorerRenameItemEntity>) {
            items.forEach { item ->
                itemsByBatch.getOrPut(item.batchId) { mutableListOf() }.add(item)
            }
        }

        override fun observeRecentBatches(limit: Int): Flow<List<ExplorerRenameBatchEntity>> =
            batchesFlow.map { it.take(limit) }

        override suspend fun getLatestUndoableBatchForFolder(
            mountId: String,
            parentPath: String
        ): ExplorerRenameBatchEntity? = batchesFlow.value.firstOrNull {
            !it.isUndone && it.mountId == mountId && it.parentPath == parentPath
        }

        override suspend fun getLatestUndoableBatch(): ExplorerRenameBatchEntity? =
            batchesFlow.value.firstOrNull { !it.isUndone }

        override suspend fun getBatchById(batchId: String): ExplorerRenameBatchEntity? =
            batchesFlow.value.firstOrNull { it.batchId == batchId }

        override suspend fun getItemsForBatch(batchId: String): List<ExplorerRenameItemEntity> =
            itemsByBatch[batchId].orEmpty().sortedBy { it.orderIndex }

        override suspend fun markBatchUndone(batchId: String) {
            batchesFlow.value = batchesFlow.value.map {
                if (it.batchId == batchId) it.copy(isUndone = true) else it
            }
        }

        override suspend fun pruneOldBatchItems(keepCount: Int) {
            val dropIds = batchesFlow.value.drop(keepCount).map { it.batchId }.toSet()
            dropIds.forEach { itemsByBatch.remove(it) }
        }

        override suspend fun pruneOldBatchesOnly(keepCount: Int) {
            batchesFlow.value = batchesFlow.value.take(keepCount)
        }
    }
}
