package com.danielsapps.suite1337.core.remote.transfer

import com.danielsapps.suite1337.core.ai.local.OnnxModelDownloadManager
import com.danielsapps.suite1337.core.remote.network.NetworkTopologySnapshot
import com.danielsapps.suite1337.core.remote.network.NetworkTransportKind
import com.danielsapps.suite1337.core.remote.sync.SyncPathFilterEngine
import com.danielsapps.suite1337.data.local.InMemoryResumableTransferDao
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnifiedTransferRegistryAndDelayReasonsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `aggregates mechanisms, 2-slot AI queue, Tier 2 cap, and folder sync artifact filtering`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dao = InMemoryResumableTransferDao()
            val ledger = ResumableTransferLedger(dao)
            val registry = UnifiedTransferRegistry(ledger = ledger, scope = scope, ownsScope = false)
            registry.start()

            // 1. File Browser (SMB) partial download saved on disk.
            val dlDir = tempFolder.newFolder("downloads")
            val smbPart = File(dlDir, ResumableTransferLedger.hiddenPartFileName("show.mkv")).apply {
                writeBytes(ByteArray(1024))
            }
            val smbItem = ledger.getOrCreateTransfer(
                explicitTransferId = "smb:1",
                direction = TransferRecordDirection.DOWNLOAD,
                mechanism = TransferMechanism.FILE_BROWSER,
                protocolLabel = "SMB3",
                serverId = "smb",
                title = "show.mkv",
                sourceUri = "smb://KESTREL04/Media/show.mkv",
                destParentUri = dlDir.absolutePath,
                destDisplayName = "show.mkv",
                partUriOrToken = smbPart.absolutePath,
                totalBytes = 2048L
            )
            ledger.flushCheckpointOnStopOrDisconnect(
                smbItem.transferId, 1024L, 2048L, smbPart.absolutePath,
                newState = ResumableTransferState.DELAYED,
                delayReason = TransferDelayReason.WAITING_FOR_WIFI
            )

            // 2. AI Model 2-slot FIFO queue (enqueue 3 -> 2 active, 3rd queued #1 behind 2/2 AI Model slots).
            val modelsDir = tempFolder.newFolder("ai_models")
            val onnxMgr = OnnxModelDownloadManager(modelsDir, registry, maxConcurrentSlots = 2)
            assertEquals(0, onnxMgr.enqueueOrStart("m1", "Model 1", "http://192.168.47.182/m1.onnx", 1000L, null))
            assertEquals(0, onnxMgr.enqueueOrStart("m2", "Model 2", "http://192.168.47.182/m2.onnx", 1000L, null))
            assertEquals(1, onnxMgr.enqueueOrStart("m3", "Model 3", "http://192.168.47.182/m3.onnx", 1000L, null))
            val m3Queued = ledger.getById("${OnnxModelDownloadManager.ID_PREFIX}m3")!!
            assertEquals(ResumableTransferState.QUEUED, m3Queued.stateEnum)
            assertEquals(TransferDelayReason.QUEUED_BEHIND_ACTIVE_SLOTS, m3Queued.delayReasonEnum)
            assertEquals(1, m3Queued.queuePosition)
            assertEquals(2, m3Queued.activeSlotsUsed)
            assertEquals(2, m3Queued.activeSlotsMax)
            assertEquals("AI Model slots", m3Queued.slotPoolLabel)

            onnxMgr.markCompleted("m1", 1000L)
            assertEquals(ResumableTransferState.ACTIVE, ledger.getById("${OnnxModelDownloadManager.ID_PREFIX}m3")!!.stateEnum)

            // 3. Music (Navidrome) auth lockout guard.
            val navItem = ledger.getOrCreateTransfer(
                explicitTransferId = "music:1",
                direction = TransferRecordDirection.DOWNLOAD,
                mechanism = TransferMechanism.MUSIC,
                protocolLabel = "Navidrome",
                serverId = "navidrome",
                title = "track.flac",
                sourceUri = "http://192.168.47.182:4533/rest/stream?u=mediauser",
                destParentUri = dlDir.absolutePath,
                destDisplayName = "track.flac",
                totalBytes = 1000L
            )
            ledger.markFailed(navItem.transferId, "Error 40: Wrong username or password", TransferDelayReason.AUTH_OR_LOCKOUT_GUARD)

            // 4. Media Server >95 MB upload deferred under Tier 2 proxy cap (cellular, no LAN/VPN).
            val tier2Reason = UnifiedTransferRegistry.classifyDelayReason(
                direction = TransferRecordDirection.UPLOAD,
                totalBytes = 120L * 1024 * 1024,
                allowMobileData = true,
                allowMeteredOverride = false,
                topology = NetworkTopologySnapshot(
                    hasAnyNetwork = true,
                    transports = setOf(NetworkTransportKind.CELLULAR),
                    isUnmetered = false
                )
            )
            assertEquals(TransferDelayReason.TIER_2_PROXY_SIZE_CAP, tier2Reason)

            // 5. Folder Sync staging exclusion.
            assertTrue(SyncPathFilterEngine.isInternalSyncArtifact(".photo.jpg.1337part", "DCIM/.photo.jpg.1337part"))
            assertTrue(ResumableTransferLedger.isStagingPartFileName(".model.onnx.part"))
            assertFalse(SyncPathFilterEngine.isInternalSyncArtifact("photo.jpg", "DCIM/photo.jpg"))

            val dashboard = withTimeout(5_000L) {
                registry.dashboardState.first { snap ->
                    snap.items.any { it.transferId == smbItem.transferId } &&
                        snap.items.any { it.mechanism == TransferMechanism.MUSIC } &&
                        snap.items.any { it.mechanism == TransferMechanism.AI_MODEL }
                }
            }
            val smbUi = dashboard.items.first { it.transferId == smbItem.transferId }
            assertTrue(smbUi.isPartialSavedOnDisk)
            assertEquals(50.0, smbUi.progressPercentTenths, 0.1)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `delay transitions cover wifi override, network auto-resume, auth block, and partial deletion`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
            val registry = UnifiedTransferRegistry(ledger = ledger, scope = scope, ownsScope = false)
            registry.start()

            val dlDir = tempFolder.newFolder("transitions")
            val partFile = File(dlDir, ResumableTransferLedger.hiddenPartFileName("doc.pdf")).apply {
                writeBytes(ByteArray(512))
            }
            val resumedIds = mutableListOf<String>()
            registry.registerMechanismHandlers(
                TransferMechanism.FILE_BROWSER,
                TransferActionCallbacks(onResume = { id -> resumedIds += id })
            )
            registry.registerMechanismHandlers(
                TransferMechanism.MUSIC,
                TransferActionCallbacks(onResume = { id -> resumedIds += id })
            )
            registry.registerMechanismHandlers(
                TransferMechanism.MEDIA_SERVER,
                TransferActionCallbacks(onResume = { id -> resumedIds += id })
            )

            // WAITING_FOR_WIFI -> 1-tap allowMobileData -> QUEUED + allowMeteredOverride = true
            val wifiItem = ledger.getOrCreateTransfer(
                explicitTransferId = "wifi-1",
                direction = TransferRecordDirection.DOWNLOAD,
                mechanism = TransferMechanism.FILE_BROWSER,
                protocolLabel = "SMB3",
                title = "doc.pdf",
                sourceUri = "smb://KESTREL04/Docs/doc.pdf",
                destParentUri = dlDir.absolutePath,
                destDisplayName = "doc.pdf",
                partUriOrToken = partFile.absolutePath,
                totalBytes = 1024L
            )
            ledger.updateDelay(wifiItem.transferId, ResumableTransferState.DELAYED, TransferDelayReason.WAITING_FOR_WIFI)
            registry.allowMobileDataForTransfer(wifiItem.transferId)
            val afterOverride = ledger.getById(wifiItem.transferId)!!
            assertTrue(afterOverride.allowMeteredOverride)
            assertEquals(ResumableTransferState.QUEUED, afterOverride.stateEnum)
            assertNull(afterOverride.delayReasonEnum)
            assertTrue("wifi-1" in resumedIds)

            // SERVER_UNREACHABLE & TIER_2_PROXY_SIZE_CAP auto-resume on LAN/VPN reconnect; AUTH_OR_LOCKOUT_GUARD does NOT.
            val unreach = ledger.getOrCreateTransfer("unreach-1", direction = TransferRecordDirection.DOWNLOAD, mechanism = TransferMechanism.FILE_BROWSER, protocolLabel = "SFTP", title = "a.bin", sourceUri = "sftp://192.168.47.182/a.bin", destParentUri = dlDir.absolutePath, destDisplayName = "a.bin", totalBytes = 100L)
            val tier2 = ledger.getOrCreateTransfer("tier2-1", direction = TransferRecordDirection.UPLOAD, mechanism = TransferMechanism.MEDIA_SERVER, protocolLabel = "Immich", title = "big.mp4", sourceUri = "/tmp/big.mp4", destParentUri = "/immich", destDisplayName = "big.mp4", totalBytes = 150L * 1024 * 1024)
            val auth = ledger.getOrCreateTransfer("auth-1", direction = TransferRecordDirection.DOWNLOAD, mechanism = TransferMechanism.MUSIC, protocolLabel = "Navidrome", serverId = "navidrome", title = "s.flac", sourceUri = "http://192.168.47.182:4533/s", destParentUri = dlDir.absolutePath, destDisplayName = "s.flac", totalBytes = 500L)
            ledger.updateDelay(unreach.transferId, ResumableTransferState.DELAYED, TransferDelayReason.SERVER_UNREACHABLE)
            ledger.updateDelay(tier2.transferId, ResumableTransferState.DELAYED, TransferDelayReason.TIER_2_PROXY_SIZE_CAP)
            ledger.updateDelay(auth.transferId, ResumableTransferState.DELAYED, TransferDelayReason.AUTH_OR_LOCKOUT_GUARD)

            resumedIds.clear()
            val woke = registry.onNetworkTopologyChanged(
                NetworkTopologySnapshot(
                    hasAnyNetwork = true,
                    transports = setOf(NetworkTransportKind.WIFI),
                    isUnmetered = true
                )
            )
            assertEquals(2, woke)
            assertTrue("unreach-1" in resumedIds)
            assertTrue("tier2-1" in resumedIds)
            assertFalse("auth-1" in resumedIds)
            assertEquals(TransferDelayReason.AUTH_OR_LOCKOUT_GUARD, ledger.getById("auth-1")!!.delayReasonEnum)

            // Saving updated server credentials unblocks AUTH_OR_LOCKOUT_GUARD.
            assertEquals(1, registry.onServerCredentialsSaved("navidrome"))
            assertTrue("auth-1" in resumedIds)
            assertEquals(ResumableTransferState.QUEUED, ledger.getById("auth-1")!!.stateEnum)

            // Cancel & Delete Partial deletes file on disk + removes ledger row.
            assertTrue(partFile.exists())
            registry.cancelAndDeletePartial(wifiItem.transferId)
            assertFalse(partFile.exists())
            assertNull(ledger.getById(wifiItem.transferId))
        } finally {
            scope.cancel()
        }
    }
}
