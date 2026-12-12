package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.navigation.DrawerTopLevelEntry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryEntity
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.ui.activity.ActivityHubViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureVisibilityAuditRegressionTest {

    @Test
    fun `RemoteServiceId maps strict non-overlapping featureIds without phantom entries`() {
        assertEquals(setOf(AppFeature.IMMICH.id), RemoteServiceId.IMMICH.featureIds)
        assertEquals(setOf(AppFeature.NAVIDROME_MUSIC.id), RemoteServiceId.NAVIDROME.featureIds)
        assertEquals(setOf(AppFeature.JELLYFIN_VIDEO_TV.id), RemoteServiceId.JELLYFIN.featureIds)
        assertEquals(setOf(AppFeature.AUDIOBOOKSHELF.id), RemoteServiceId.AUDIOBOOKSHELF.featureIds)
        assertEquals(setOf(AppFeature.PODCASTS.id), RemoteServiceId.GPODDER.featureIds)
        assertEquals(setOf(AppFeature.LISTENING_STATS.id), RemoteServiceId.LISTENBRAINZ.featureIds)
        assertEquals(setOf(AppFeature.AI_VISION_LLM_STUDIO.id), RemoteServiceId.SELF_HOSTED_LLM.featureIds)
        assertEquals(setOf(AppFeature.AI_VISION_LLM_STUDIO.id), RemoteServiceId.OPENAI_COMPATIBLE.featureIds)
        assertEquals(setOf(AppFeature.AI_VISION_LLM_STUDIO.id), RemoteServiceId.GEMINI_CLOUD.featureIds)
        assertEquals(setOf(AppFeature.IMMICH_SMB_MEDIA.id), RemoteServiceId.SMB.featureIds)
        assertEquals(setOf(AppFeature.SFTP_STORAGE.id), RemoteServiceId.SFTP.featureIds)
        assertEquals(setOf(AppFeature.FTPS_STORAGE.id), RemoteServiceId.FTPS.featureIds)
        assertEquals(setOf(AppFeature.WEBDAV_STORAGE.id), RemoteServiceId.WEBDAV.featureIds)
        assertEquals(setOf(AppFeature.NEXTCLOUD_STORAGE.id), RemoteServiceId.NEXTCLOUD.featureIds)
        assertEquals(setOf(AppFeature.IOPAINT_STUDIO.id), RemoteServiceId.IOPAINT.featureIds)
        assertEquals(setOf(AppFeature.IOPAINT_SNAPOTTER.id), RemoteServiceId.SNAPOTTER.featureIds)
        assertEquals(setOf(AppFeature.AI_SUBTITLES_STEMS.id), RemoteServiceId.FASTER_WHISPER.featureIds)
        assertEquals(setOf(AppFeature.WORKFLOW_BUILDER.id), RemoteServiceId.COMFYUI.featureIds)
        assertEquals(setOf(AppFeature.WORKFLOW_BUILDER.id), RemoteServiceId.SD_WEBUI_FORGE.featureIds)
        assertEquals(setOf(AppFeature.PAPERLESS_NGX.id), RemoteServiceId.PAPERLESS_NGX.featureIds)
        assertEquals(setOf(AppFeature.OPDS_BOOKS_COMICS.id), RemoteServiceId.OPDS.featureIds)

        RemoteServiceId.entries.forEach { svc ->
            svc.featureIds.forEach { id ->
                assertTrue("Feature ID '$id' for $svc must exist in AppFeature", AppFeature.fromId(id) != null)
            }
        }
    }

    @Test
    fun `RemoteServiceConfig isActivelyConfigured enforces enabled, creds, endpoint, BYOK opt-in, and hiddenFeatureIds`() {
        val visibleSettings = AppSettings(showAllFeatures = true, allowByokCloudAi = true, hardBlockCloudAi = false)

        val validImmich = RemoteServiceConfig(
            serviceId = RemoteServiceId.IMMICH,
            isEnabled = true,
            tier1LocalUrl = "http://192.168.1.20:2283",
            apiKeyOrToken = "immich-secret"
        )
        assertTrue(validImmich.isActivelyConfigured(visibleSettings))
        assertFalse(validImmich.copy(isEnabled = false).isActivelyConfigured(visibleSettings))
        assertFalse(validImmich.copy(apiKeyOrToken = "").isActivelyConfigured(visibleSettings))
        assertFalse(validImmich.copy(tier1LocalUrl = "", tier2HostedUrl = "").isActivelyConfigured(visibleSettings))

        val hiddenImmichSettings = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.IMMICH.id)
        )
        assertFalse(validImmich.isActivelyConfigured(hiddenImmichSettings))

        val validGemini = RemoteServiceConfig(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            isEnabled = true,
            apiKeyOrToken = "AIzaTestKey1234"
        )
        assertTrue(validGemini.isActivelyConfigured(visibleSettings))
        assertFalse(validGemini.isActivelyConfigured(visibleSettings.copy(allowByokCloudAi = false)))
        assertFalse(validGemini.isActivelyConfigured(visibleSettings.copy(hardBlockCloudAi = true)))
        assertFalse(
            validGemini.isActivelyConfigured(
                visibleSettings.copy(
                    showAllFeatures = false,
                    hiddenFeatureIds = setOf(AppFeature.AI_VISION_LLM_STUDIO.id)
                )
            )
        )
    }

    @Test
    fun `DrawerDestinationRegistry hides unconfigured remote services and disabled features from entries, startup, and routes`() {
        val showAll = AppSettings(showAllFeatures = true)
        val noRemoteConfigured = emptySet<RemoteServiceId>()

        val visibleIdsNoRemotes = DrawerDestinationRegistry
            .resolveOrderedTopLevelEntries(
                settings = showAll,
                includeHidden = false,
                configuredRemoteServices = noRemoteConfigured
            )
            .flatMap { entry ->
                when (entry) {
                    is DrawerTopLevelEntry.Group -> entry.items.map { it.id }
                    is DrawerTopLevelEntry.Standalone -> listOf(entry.item.id)
                }
            }
            .toSet()

        assertFalse(DrawerDestinationRegistry.ITEM_IMMICH_BROWSER in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_NAVIDROME_MUSIC in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_JELLYFIN_VIDEO_TV in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_AUDIOBOOKSHELF in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_MUSIC_AUDIOBOOKSHELF_LINK in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_MUSIC_NAVIDROME_LINK in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_SMB_SHARE in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_GOOGLE_DRIVE in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_NEXTCLOUD_SERVER in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_NEXTCLOUD_NOTES in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_IOPAINT_STUDIO in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_SNAPOTTER_STUDIO in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_PAPERLESS_NGX in visibleIdsNoRemotes)
        assertFalse(DrawerDestinationRegistry.ITEM_OPDS_BOOKS_COMICS in visibleIdsNoRemotes)

        // Document viewers, Scanner, Paperless-ngx & OPDS route access obeys feature & config gating.
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("pdf_viewer?mountId=&path=&uri=&name=&mode=", showAll, noRemoteConfigured))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("document_scanner", showAll, noRemoteConfigured))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("comic_reader?mountId=&path=&uri=&name=", showAll, noRemoteConfigured))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("epub_reader?mountId=&path=&uri=&name=", showAll, noRemoteConfigured))
        val docHidden = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.PDF_DOCUMENT_SCANNER.id))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("pdf_viewer?mountId=&path=&uri=&name=&mode=", docHidden, noRemoteConfigured))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("document_scanner", docHidden, noRemoteConfigured))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("comic_reader?mountId=&path=&uri=&name=", docHidden, noRemoteConfigured))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("epub_reader?mountId=&path=&uri=&name=", docHidden, noRemoteConfigured))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("paperless_browser", showAll, noRemoteConfigured))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("opds_browser", showAll, noRemoteConfigured))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("paperless_browser", showAll, setOf(RemoteServiceId.PAPERLESS_NGX)))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("opds_browser", showAll, setOf(RemoteServiceId.OPDS)))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("books_docs_shelf", showAll, noRemoteConfigured))
        val booksShelfHidden = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.BOOKS_DOCS_SHELF.id))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("books_docs_shelf", booksShelfHidden, noRemoteConfigured))

        // Nextcloud & Nextcloud Notes visibility obeys both configured service and hiddenFeatureIds.
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "explorer?mountId=nextcloud_primary&path=",
                settings = showAll,
                configuredRemoteServices = noRemoteConfigured
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "text_code_editor?mountId=nextcloud_notes&path=&uri=&name=",
                settings = showAll,
                configuredRemoteServices = noRemoteConfigured
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "explorer?mountId=nextcloud_primary&path=",
                settings = showAll,
                configuredRemoteServices = setOf(RemoteServiceId.NEXTCLOUD)
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "text_code_editor?mountId=nextcloud_notes&path=&uri=&name=",
                settings = showAll,
                configuredRemoteServices = setOf(RemoteServiceId.NEXTCLOUD)
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "explorer?mountId=nextcloud_primary&path=",
                settings = AppSettings(
                    showAllFeatures = false,
                    hiddenFeatureIds = setOf(AppFeature.NEXTCLOUD_STORAGE.id)
                ),
                configuredRemoteServices = setOf(RemoteServiceId.NEXTCLOUD)
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "text_code_editor?mountId=nextcloud_notes&path=&uri=&name=",
                settings = AppSettings(
                    showAllFeatures = false,
                    hiddenFeatureIds = setOf(AppFeature.NEXTCLOUD_NOTES.id)
                ),
                configuredRemoteServices = setOf(RemoteServiceId.NEXTCLOUD)
            )
        )

        // When Immich is configured and visible, it appears in navigation and route accessibility.
        val withImmich = setOf(RemoteServiceId.IMMICH)
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "immich_browser",
                settings = showAll,
                configuredRemoteServices = withImmich
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "navidrome_music?tab=LIBRARY",
                settings = showAll,
                configuredRemoteServices = noRemoteConfigured
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "navidrome_music?tab=LIBRARY",
                settings = showAll,
                configuredRemoteServices = setOf(RemoteServiceId.NAVIDROME)
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "navidrome_music?tab=LIBRARY",
                settings = AppSettings(
                    showAllFeatures = false,
                    hiddenFeatureIds = setOf(AppFeature.NAVIDROME_MUSIC.id)
                ),
                configuredRemoteServices = setOf(RemoteServiceId.NAVIDROME)
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "jellyfin_video_tv?tab=HOME",
                settings = showAll,
                configuredRemoteServices = noRemoteConfigured
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "jellyfin_video_tv?tab=HOME",
                settings = showAll,
                configuredRemoteServices = setOf(RemoteServiceId.JELLYFIN)
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "jellyfin_video_tv?tab=HOME",
                settings = AppSettings(
                    showAllFeatures = false,
                    hiddenFeatureIds = setOf(AppFeature.JELLYFIN_VIDEO_TV.id)
                ),
                configuredRemoteServices = setOf(RemoteServiceId.JELLYFIN)
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "audiobookshelf?tab=IN_PROGRESS",
                settings = showAll,
                configuredRemoteServices = noRemoteConfigured
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "audiobookshelf?tab=IN_PROGRESS",
                settings = showAll,
                configuredRemoteServices = setOf(RemoteServiceId.AUDIOBOOKSHELF)
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "audiobookshelf?tab=IN_PROGRESS",
                settings = AppSettings(
                    showAllFeatures = false,
                    hiddenFeatureIds = setOf(AppFeature.AUDIOBOOKSHELF.id)
                ),
                configuredRemoteServices = setOf(RemoteServiceId.AUDIOBOOKSHELF)
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "podcasts?tab=SHOWS",
                settings = showAll,
                configuredRemoteServices = noRemoteConfigured
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "podcasts?tab=SHOWS",
                settings = AppSettings(
                    showAllFeatures = false,
                    hiddenFeatureIds = setOf(AppFeature.PODCASTS.id)
                ),
                configuredRemoteServices = noRemoteConfigured
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "listening_stats?range=DAYS_30",
                settings = showAll,
                configuredRemoteServices = noRemoteConfigured
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "listening_stats?range=DAYS_30",
                settings = AppSettings(
                    showAllFeatures = false,
                    hiddenFeatureIds = setOf(AppFeature.LISTENING_STATS.id)
                ),
                configuredRemoteServices = noRemoteConfigured
            )
        )

        // Hiding Immich in hiddenFeatureIds immediately removes it and blocks direct route access.
        val immichHidden = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.IMMICH.id),
            defaultStartDestination = DrawerDestinationRegistry.ITEM_IMMICH_BROWSER
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = "immich_browser",
                settings = immichHidden,
                configuredRemoteServices = withImmich
            )
        )
        val fallbackStart = DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = immichHidden,
            isPrivacyUnlocked = true,
            configuredRemoteServices = withImmich
        )
        assertFalse(fallbackStart.id == DrawerDestinationRegistry.ITEM_IMMICH_BROWSER)

        // Parameterized routes check their specific sub-feature.
        val hiddenSubFeatures = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(
                AppFeature.PHOTO_QUICK_COMPARE.id,
                AppFeature.MEDIA_REPAIR.id,
                AppFeature.LOCAL_AI_MODEL_MANAGER.id,
                AppFeature.LOCAL_AI_MAGIC_ERASER.id,
                AppFeature.MOVIE_AUDIO_LEVELER.id
            )
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("quick_compare", hiddenSubFeatures))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("media_repair?uri=content://x", hiddenSubFeatures))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("onnx_model_manager", hiddenSubFeatures))
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                "local_ai_studio?tool=magic_eraser",
                hiddenSubFeatures
            )
        )
        assertFalse(
            DrawerDestinationRegistry.isRouteAccessible(
                "media_studio?panel=AUDIO_LEVELER",
                hiddenSubFeatures
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isRouteAccessible(
                "local_ai_studio?tool=bg_remover",
                hiddenSubFeatures
            )
        )
    }

    @Test
    fun `ActivityHubViewModel canRerunEntry enforces feature visibility and active remote service config`() {
        val allVisible = AppSettings(showAllFeatures = true)
        val smbConfigured = mapOf(
            RemoteServiceId.SMB to RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                tier1LocalUrl = "smb://192.168.1.50/media",
                username = "josh",
                password = "pw"
            )
        )
        val unconfigured = mapOf(
            RemoteServiceId.SMB to RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = false
            )
        )

        val smbTransferEntry = ActivityHistoryEntity(
            id = "h1",
            category = ActivityCategory.REMOTE_TRANSFER.name,
            title = "SMB Upload",
            subtitle = "video.mp4",
            status = "SUCCEEDED",
            serviceId = RemoteServiceId.SMB.id,
            rerunType = ActivityRerunType.REMOTE_TRANSFER.name,
            rerunPayload = "smb_transfer_1"
        )
        assertTrue(ActivityHubViewModel.canRerunEntry(smbTransferEntry, allVisible, smbConfigured))
        assertFalse(ActivityHubViewModel.canRerunEntry(smbTransferEntry, allVisible, unconfigured))
        assertFalse(
            ActivityHubViewModel.canRerunEntry(
                smbTransferEntry,
                AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.IMMICH_SMB_MEDIA.id)),
                smbConfigured
            )
        )

        val mediaBatchEntry = ActivityHistoryEntity(
            id = "h2",
            category = ActivityCategory.MEDIA_EDIT.name,
            title = "Batch Trim",
            subtitle = "3 clips",
            status = "SUCCEEDED",
            rerunType = ActivityRerunType.MEDIA_BATCH.name,
            rerunPayload = "batch_json"
        )
        assertTrue(ActivityHubViewModel.canRerunEntry(mediaBatchEntry, allVisible, emptyMap()))
        assertFalse(
            ActivityHubViewModel.canRerunEntry(
                mediaBatchEntry,
                AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.MEDIA_STUDIO.id)),
                emptyMap()
            )
        )
    }

    @Test
    fun `ExportDestinationManager filterConfiguredAutoUploadTargets excludes unconfigured and hidden services`() {
        val configs = mapOf(
            RemoteServiceId.IMMICH to RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.40:2283",
                apiKeyOrToken = "immich-token"
            ),
            RemoteServiceId.GOOGLE_DRIVE to RemoteServiceConfig(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                isEnabled = true,
                apiKeyOrToken = "" // missing credentials
            )
        )

        val visibleTargets = ExportDestinationManager.filterConfiguredAutoUploadTargets(
            configs = configs,
            settings = AppSettings(showAllFeatures = true)
        )
        assertEquals(listOf(RemoteServiceId.IMMICH), visibleTargets)

        val hiddenImmichTargets = ExportDestinationManager.filterConfiguredAutoUploadTargets(
            configs = configs,
            settings = AppSettings(
                showAllFeatures = false,
                hiddenFeatureIds = setOf(AppFeature.IMMICH.id)
            )
        )
        assertTrue(hiddenImmichTargets.isEmpty())
    }

    @Test
    fun `Multi-Clip Merger and RAW LUT Studio obey hiddenFeatureIds and route guards`() {
        val allVisible = AppSettings(showAllFeatures = true)
        assertTrue(allVisible.isMultiClipMergerVisible)
        assertTrue(allVisible.isRawLutStudioVisible)
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("merge", allVisible))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=MERGE", allVisible))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("raw_lut_studio?uri=content://test", allVisible))

        val hidden = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.MERGE.id, AppFeature.RAW_LUT_STUDIO.id)
        )
        assertFalse(hidden.isMultiClipMergerVisible)
        assertFalse(hidden.isRawLutStudioVisible)
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("merge", hidden))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=MERGE", hidden))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("raw_lut_studio?uri=content://test", hidden))
    }

    @Test
    fun `AI Subtitles Stems and LocalSend LAN Drop obey hiddenFeatureIds and route guards`() {
        val allVisible = AppSettings(showAllFeatures = true)
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("ai_subtitles_stems?uri=&tab=SUBTITLES", allVisible))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("localsend_lan_drop", allVisible))

        val hidden = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(
                AppFeature.AI_SUBTITLES_STEMS.id,
                AppFeature.LOCALSEND_LAN_DROP.id
            )
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("ai_subtitles_stems?uri=&tab=SUBTITLES", hidden))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("localsend_lan_drop", hidden))
    }
}
