package com.danielsapps.suite1337.core.drafts

import com.danielsapps.suite1337.core.ai.masking.MaskOperation
import com.danielsapps.suite1337.core.ai.masking.NormalizedPoint
import com.danielsapps.suite1337.core.ai.masking.RasterCombineMode
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StudioDraftManagerTest {

    private val roots = mutableListOf<File>()

    @After
    fun tearDown() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun newManager(clockMs: () -> Long = { 1_760_000_000_000L }): Pair<StudioDraftManager, File> {
        val dir = Files.createTempDirectory("drafts_test_").toFile().also { roots += it }
        return StudioDraftManager(draftsRootDir = dir, clockMs = clockMs) to dir
    }

    @Test
    fun `saveCheckpointNow and loadDraft round-trip parameters, masks, and quantized gzipped raster sidecars`() = runBlocking {
        val (manager, rootDir) = newManager()

        val history = UnifiedMaskHistoryState(
            operations = listOf(
                MaskOperation.Stroke(
                    points = listOf(NormalizedPoint(0.1f, 0.2f), NormalizedPoint(0.4f, 0.6f)),
                    radiusNormalized = 0.05f,
                    isEraser = false,
                ),
                MaskOperation.RasterMask(
                    width = 4,
                    height = 4,
                    alpha = FloatArray(16) { idx -> idx / 15f },
                    combineMode = RasterCombineMode.UNION,
                    sourceLabel = "MobileSAM",
                ),
            ),
        )
        val (maskSnap, sidecars) = StudioDraftMaskAdapters.toDraftMaskSnapshot(history, 400, 300)

        val envelope = StudioDraftEnvelope(
            domain = StudioDraftDomain.SNAPOTTER_STUDIO,
            draftId = "snap-1",
            sourceUri = "content://media/external/images/media/42",
            sourceDisplayName = "portrait.jpg",
            pipelineOrModeLabel = "Photo Restore",
            updatedAtEpochMs = 123456L,
            parameters = mapOf("param.denoise" to "0.6"),
            maskSnapshot = maskSnap,
            undoDepth = 2,
        )

        manager.saveCheckpointNow(envelope, sidecars)

        val sidecarDir = File(rootDir, "${StudioDraftDomain.SNAPOTTER_STUDIO.id}/sidecars")
        assertTrue(sidecarDir.listFiles()?.none { it.name.endsWith(".tmp") || it.name.endsWith(".bak") } == true)

        val loaded = manager.loadDraft(StudioDraftDomain.SNAPOTTER_STUDIO)
        assertNotNull(loaded)
        assertEquals("portrait.jpg", loaded!!.envelope.sourceDisplayName)
        assertEquals("0.6", loaded.envelope.parameters["param.denoise"])

        val restoredHistory = StudioDraftMaskAdapters.toUnifiedMaskHistoryState(
            loaded.envelope.maskSnapshot,
            loaded.rasterSidecars,
        )
        assertEquals(2, restoredHistory.operations.size)
        val restoredRaster = restoredHistory.operations[1] as MaskOperation.RasterMask
        assertEquals(4, restoredRaster.width)
        assertEquals(4, restoredRaster.height)
        assertEquals(1f, restoredRaster.alpha.last(), 0.01f)
        assertEquals(0f, restoredRaster.alpha.first(), 0.01f)

        // Saving a newer checkpoint without raster sidecar prunes old orphaned sidecars cleanly.
        manager.saveCheckpointNow(
            envelope.copy(maskSnapshot = null, updatedAtEpochMs = 999999L),
            emptyMap(),
        )
        assertTrue(sidecarDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `clearDraft cancels pending debounced checkpoint so discarded draft does not reappear`() = runBlocking {
        val (manager, _) = newManager()
        val debounceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val env = StudioDraftEnvelope(
                domain = StudioDraftDomain.IOPAINT_STUDIO,
                draftId = "io-1",
                sourceUri = "content://media/9",
                sourceDisplayName = "photo9.png",
                updatedAtEpochMs = 555L,
            )
            manager.scheduleAutoCheckpoint(debounceScope, env, delayMs = 200L)
            manager.clearDraft(StudioDraftDomain.IOPAINT_STUDIO)
            delay(300L)
            assertNull(manager.loadDraft(StudioDraftDomain.IOPAINT_STUDIO))
            assertNull(manager.observeDraftSummary(StudioDraftDomain.IOPAINT_STUDIO).first())
        } finally {
            debounceScope.cancel()
        }
    }

    @Test
    fun `corrupt draft payload is cleaned up safely and returns null instead of crashing`() = runBlocking {
        val (manager, rootDir) = newManager()
        val draftDir = File(rootDir, StudioDraftDomain.LAYER_PHOTO_STUDIO.id).apply { mkdirs() }
        File(draftDir, "draft.json").writeText("{not-valid-json!!")

        assertNull(manager.loadDraft(StudioDraftDomain.LAYER_PHOTO_STUDIO))
        assertEquals(false, File(draftDir, "draft.json").exists())
    }
}
