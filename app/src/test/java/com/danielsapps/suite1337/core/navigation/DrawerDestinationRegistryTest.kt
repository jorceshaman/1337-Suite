package com.danielsapps.suite1337.core.navigation

import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerDestinationRegistryTest {

    @Test
    fun `registry defines unique ids, active non-blank routes, and reserved future groups`() {
        val groupIds = DrawerDestinationRegistry.groups.map { it.id }
        assertEquals(groupIds.size, groupIds.toSet().size)
        DrawerDestinationRegistry.groups.forEach { group ->
            assertTrue("Group titleRes must be non-zero for ${group.id}", group.titleRes != 0)
        }

        val itemIds = DrawerDestinationRegistry.items.map { it.id }
        assertEquals(itemIds.size, itemIds.toSet().size)

        DrawerDestinationRegistry.items.forEach { item ->
            assertTrue("Route blank for ${item.id}", item.route.isNotBlank())
            assertTrue("Pattern blank for ${item.id}", item.navGraphRoutePattern.isNotBlank())
            assertTrue("Title res missing for ${item.id}", item.titleRes != 0)
            assertTrue("Subtitle res missing for ${item.id}", (item.subtitleRes ?: 0) != 0)
            if (item.parentGroupId != null) {
                val parent = DrawerDestinationRegistry.findGroupById(item.parentGroupId)
                assertNotNull("Unknown parent group ${item.parentGroupId}", parent)
                assertFalse("Active item must not attach to reserved group", parent!!.isReserved)
            }
            if (item.featureId != null) {
                val feature = AppFeature.fromId(item.featureId)
                assertNotNull("Feature ${item.featureId} must exist in AppFeature", feature)
                assertTrue("Drawer item ${item.id} must map to implemented feature", feature!!.isImplemented)
            }
        }

        val explorerGroup = DrawerDestinationRegistry.findGroupById(DrawerDestinationRegistry.GROUP_FILE_EXPLORER)
        val remoteGroup = DrawerDestinationRegistry.findGroupById(DrawerDestinationRegistry.GROUP_REMOTE_SERVERS)
        assertNotNull(explorerGroup)
        assertNotNull(remoteGroup)
        assertFalse(explorerGroup!!.isReserved)
        assertFalse(remoteGroup!!.isReserved)

        // Active groups render in resolved entries, including Remote Servers with Immich.
        val resolvedIds = DrawerDestinationRegistry
            .resolveOrderedTopLevelEntries(AppSettings(), includeHidden = true)
            .map { it.sectionId }
        assertTrue(DrawerDestinationRegistry.GROUP_FILE_EXPLORER in resolvedIds)
        assertTrue(DrawerDestinationRegistry.GROUP_REMOTE_SERVERS in resolvedIds)
        assertTrue(DrawerDestinationRegistry.GROUP_GALLERY in resolvedIds)
        assertTrue(DrawerDestinationRegistry.GROUP_MEDIA_STUDIO in resolvedIds)
        assertTrue(DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS in resolvedIds)
        assertTrue(DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI in resolvedIds)
        assertTrue(DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE in resolvedIds)
        assertFalse(DrawerDestinationRegistry.ITEM_ACTIVITY_QUOTAS in resolvedIds)
        assertTrue(DrawerDestinationRegistry.ITEM_SETTINGS in resolvedIds)

        val aiGroup = DrawerDestinationRegistry
            .resolveOrderedTopLevelEntries(AppSettings(), includeHidden = true)
            .first { it.sectionId == DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI } as DrawerTopLevelEntry.Group
        val ioPaintItem = aiGroup.items.firstOrNull { it.id == DrawerDestinationRegistry.ITEM_IOPAINT_STUDIO }
        assertNotNull(ioPaintItem)
        assertEquals(AppFeature.IOPAINT_STUDIO.id, ioPaintItem!!.featureId)

        val visionAiItem = aiGroup.items.firstOrNull { it.id == DrawerDestinationRegistry.ITEM_VISION_AI_STUDIO }
        assertNotNull(visionAiItem)
        assertEquals(AppFeature.AI_VISION_LLM_STUDIO.id, visionAiItem!!.featureId)

        val enhancerItem = aiGroup.items.firstOrNull { it.id == DrawerDestinationRegistry.ITEM_AI_IMAGE_ENHANCER }
        assertNotNull(enhancerItem)
        assertEquals(AppFeature.AI_IMAGE_ENHANCER.id, enhancerItem!!.featureId)
        assertEquals(
            DrawerDestinationRegistry.ITEM_AI_IMAGE_ENHANCER,
            DrawerDestinationRegistry.matchActiveItem("ai_enhancer_studio?uri={uri}")?.id
        )

        val snapOtterItem = aiGroup.items.firstOrNull { it.id == DrawerDestinationRegistry.ITEM_SNAPOTTER_STUDIO }
        assertNotNull(snapOtterItem)
        assertEquals(AppFeature.IOPAINT_SNAPOTTER.id, snapOtterItem!!.featureId)
        assertEquals(
            DrawerDestinationRegistry.ITEM_SNAPOTTER_STUDIO,
            DrawerDestinationRegistry.matchActiveItem("snapotter_studio?uri={uri}")?.id
        )

        val workflowItem = aiGroup.items.firstOrNull { it.id == DrawerDestinationRegistry.ITEM_WORKFLOW_BUILDER }
        assertNotNull(workflowItem)
        assertEquals(AppFeature.WORKFLOW_BUILDER.id, workflowItem!!.featureId)
        assertEquals(
            DrawerDestinationRegistry.ITEM_WORKFLOW_BUILDER,
            DrawerDestinationRegistry.matchActiveItem("workflow_builder?uri={uri}")?.id
        )

        val subtitlesStemsItem = aiGroup.items.firstOrNull { it.id == DrawerDestinationRegistry.ITEM_AI_SUBTITLES_STEMS }
        assertNotNull(subtitlesStemsItem)
        assertEquals(AppFeature.AI_SUBTITLES_STEMS.id, subtitlesStemsItem!!.featureId)
        assertEquals(
            DrawerDestinationRegistry.ITEM_AI_SUBTITLES_STEMS,
            DrawerDestinationRegistry.matchActiveItem("ai_subtitles_stems?uri={uri}&tab={tab}")?.id
        )

        val remoteEntries = DrawerDestinationRegistry
            .resolveOrderedTopLevelEntries(AppSettings(), includeHidden = false, configuredRemoteServices = emptySet())
            .first { it.sectionId == DrawerDestinationRegistry.GROUP_REMOTE_SERVERS } as DrawerTopLevelEntry.Group
        val localSendItem = remoteEntries.items.firstOrNull { it.id == DrawerDestinationRegistry.ITEM_LOCALSEND_LAN_DROP }
        assertNotNull("LocalSend LAN Drop must appear under Remote Servers without server credentials", localSendItem)
        assertEquals(AppFeature.LOCALSEND_LAN_DROP.id, localSendItem!!.featureId)
    }

    @Test
    fun `section and sub-item ordering honors saved preferences and merges unseen entries`() {
        val customSettings = AppSettings(
            drawerSectionOrder = listOf(
                DrawerDestinationRegistry.ITEM_SETTINGS,
                DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
                DrawerDestinationRegistry.GROUP_GALLERY
            ),
            drawerSubItemOrder = mapOf(
                DrawerDestinationRegistry.GROUP_GALLERY to listOf(
                    "recycle_bin",
                    "gallery_search"
                )
            )
        )

        val entries = DrawerDestinationRegistry.resolveOrderedTopLevelEntries(customSettings)
        assertEquals(DrawerDestinationRegistry.ITEM_SETTINGS, entries[0].sectionId)
        assertEquals(DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI, entries[1].sectionId)
        assertEquals(DrawerDestinationRegistry.GROUP_GALLERY, entries[2].sectionId)
        // Remaining default sections follow in canonical default order
        assertEquals(
            listOf(
                DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
                DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
                DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
                DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
                DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE
            ),
            entries.drop(3).map { it.sectionId }
        )

        val galleryGroup = entries[2] as DrawerTopLevelEntry.Group
        assertEquals("recycle_bin", galleryGroup.items[0].id)
        assertEquals("gallery_search", galleryGroup.items[1].id)
        assertTrue(galleryGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS })
    }

    @Test
    fun `moveOrderEntry clamps boundaries and preserves all canonical ids`() {
        val canonical = listOf("a", "b", "c")
        val movedUpFromTop = DrawerDestinationRegistry.moveOrderEntry(emptyList(), canonical, "a", -1)
        assertEquals(listOf("a", "b", "c"), movedUpFromTop)

        val movedDown = DrawerDestinationRegistry.moveOrderEntry(emptyList(), canonical, "a", 1)
        assertEquals(listOf("b", "a", "c"), movedDown)

        val movedDownAtBottom = DrawerDestinationRegistry.moveOrderEntry(movedDown, canonical, "c", 1)
        assertEquals(listOf("b", "a", "c"), movedDownAtBottom)

        val movedDirect = DrawerDestinationRegistry.moveOrderEntryToIndex(canonical, canonical, "c", 0)
        assertEquals(listOf("c", "a", "b"), movedDirect)
    }

    @Test
    fun `hiddenFeatureIds hides sub-items and empty parent groups while keeping core items visible`() {
        val audioGroup = DrawerDestinationRegistry
            .resolveOrderedTopLevelEntries(AppSettings(), includeHidden = true)
            .first { it.sectionId == DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS }
            as DrawerTopLevelEntry.Group
        val audioFeatureIds = audioGroup.items.mapNotNull { it.featureId }.toSet()

        val remoteGroupFeatureIds = listOf(
            AppFeature.IMMICH.id,
            AppFeature.NAVIDROME_MUSIC.id,
            AppFeature.JELLYFIN_VIDEO_TV.id,
            AppFeature.AUDIOBOOKSHELF.id,
            AppFeature.IMMICH_SMB_MEDIA.id,
            AppFeature.SFTP_STORAGE.id,
            AppFeature.FTPS_STORAGE.id,
            AppFeature.WEBDAV_STORAGE.id,
            AppFeature.NEXTCLOUD_STORAGE.id,
            AppFeature.NEXTCLOUD_NOTES.id,
            AppFeature.CLOUD_ACCOUNTS_HUB.id,
            AppFeature.GOOGLE_DRIVE_STORAGE.id,
            AppFeature.DROPBOX_STORAGE.id,
            AppFeature.ONEDRIVE_STORAGE.id,
            AppFeature.BOX_STORAGE.id,
            AppFeature.S3_STORAGE.id,
            AppFeature.FOLDER_SYNC.id,
            AppFeature.LOCALSEND_LAN_DROP.id,
            AppFeature.PAPERLESS_NGX.id,
            AppFeature.OPDS_BOOKS_COMICS.id,
            AppFeature.SSH_TERMINAL.id
        )
        val settings = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = audioFeatureIds + AppFeature.GALLERY_PLACES.id + AppFeature.FILE_EXPLORER.id + remoteGroupFeatureIds
        )

        val visibleEntries = DrawerDestinationRegistry.resolveOrderedTopLevelEntries(
            settings = settings,
            includeHidden = false
        )
        assertFalse(visibleEntries.any { it.sectionId == DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS })
        assertFalse(visibleEntries.any { it.sectionId == DrawerDestinationRegistry.GROUP_FILE_EXPLORER })
        assertFalse(visibleEntries.any { it.sectionId == DrawerDestinationRegistry.GROUP_REMOTE_SERVERS })

        val galleryGroup = visibleEntries.first {
            it.sectionId == DrawerDestinationRegistry.GROUP_GALLERY
        } as DrawerTopLevelEntry.Group
        assertFalse(galleryGroup.items.any { it.id == "gallery_places" })
        assertTrue(galleryGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS })
        assertTrue(visibleEntries.any { it.sectionId == DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE })
        assertFalse(visibleEntries.any { it.sectionId == DrawerDestinationRegistry.ITEM_ACTIVITY_QUOTAS })
        assertTrue(visibleEntries.any { it.sectionId == DrawerDestinationRegistry.ITEM_SETTINGS })

        val hiddenAiSettings = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.IOPAINT_SNAPOTTER.id, AppFeature.WORKFLOW_BUILDER.id)
        )
        val hiddenAiGroup = DrawerDestinationRegistry.resolveOrderedTopLevelEntries(
            settings = hiddenAiSettings,
            includeHidden = false
        ).first { it.sectionId == DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI } as DrawerTopLevelEntry.Group
        assertFalse(hiddenAiGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_SNAPOTTER_STUDIO })
        assertFalse(hiddenAiGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_WORKFLOW_BUILDER })

        // Hiding individual explorer viewers hides them while keeping GROUP_FILE_EXPLORER active
        val explorerHiddenViewers = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(
                AppFeature.TEXT_CODE_EDITOR.id,
                AppFeature.HEX_VIEWER.id,
                AppFeature.SQLITE_APK_INSPECTOR.id,
                AppFeature.LAN_FILE_SERVER.id,
                AppFeature.PDF_DOCUMENT_SCANNER.id,
                AppFeature.CRYPTOMATOR_VAULTS.id,
                AppFeature.STORAGE_TREEMAP.id,
                AppFeature.BOOKS_DOCS_SHELF.id,
                AppFeature.APP_MANAGER.id,
                AppFeature.PERMISSION_PILOT.id,
                AppFeature.SMART_OPEN_WITH.id,
                AppFeature.SYSTEM_MAID.id,
                AppFeature.SMS_CALL_BACKUP.id,
                AppFeature.KEEPASS_VAULT.id,
                AppFeature.WATCH_FOLDER_RULES.id
            )
        )
        val explorerVisible = DrawerDestinationRegistry.resolveOrderedTopLevelEntries(
            settings = explorerHiddenViewers,
            includeHidden = false
        ).first { it.sectionId == DrawerDestinationRegistry.GROUP_FILE_EXPLORER } as DrawerTopLevelEntry.Group
        assertEquals(listOf(DrawerDestinationRegistry.ITEM_FILE_EXPLORER), explorerVisible.items.map { it.id })

        val allExplorerItems = DrawerDestinationRegistry.resolveOrderedTopLevelEntries(
            settings = AppSettings(),
            includeHidden = true
        ).first { it.sectionId == DrawerDestinationRegistry.GROUP_FILE_EXPLORER } as DrawerTopLevelEntry.Group
        assertEquals(
            setOf(
                DrawerDestinationRegistry.ITEM_FILE_EXPLORER,
                "text_code_editor",
                "hex_viewer",
                "sqlite_apk_inspector",
                DrawerDestinationRegistry.ITEM_HOST_DEVICE_FILES,
                DrawerDestinationRegistry.ITEM_PDF_DOCUMENT_SCANNER,
                DrawerDestinationRegistry.ITEM_CRYPTOMATOR_VAULTS,
                DrawerDestinationRegistry.ITEM_STORAGE_TREEMAP,
                DrawerDestinationRegistry.ITEM_BOOKS_DOCS_SHELF,
                DrawerDestinationRegistry.ITEM_APP_MANAGER,
                DrawerDestinationRegistry.ITEM_PERMISSION_PILOT,
                DrawerDestinationRegistry.ITEM_SMART_OPEN_WITH,
                DrawerDestinationRegistry.ITEM_SYSTEM_MAID,
                DrawerDestinationRegistry.ITEM_SMS_CALL_BACKUP,
                DrawerDestinationRegistry.ITEM_KEEPASS_VAULT,
                DrawerDestinationRegistry.ITEM_WATCH_FOLDER_RULES
            ),
            allExplorerItems.items.map { it.id }.toSet()
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("cryptomator_vaults?mountId=&path=", explorerHiddenViewers))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("storage_treemap?mountId=&path=", explorerHiddenViewers))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("cryptomator_vaults?mountId=&path=", AppSettings()))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("storage_treemap?mountId=&path=", AppSettings()))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("text_code_compare?mountId=a&path=b&compareMountId=c&comparePath=d", AppSettings()))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("text_code_compare?mountId=a&path=b&compareMountId=c&comparePath=d", explorerHiddenViewers))
        assertEquals(
            DrawerDestinationRegistry.ITEM_CRYPTOMATOR_VAULTS,
            DrawerDestinationRegistry.matchActiveItem("cryptomator_vaults?mountId={mountId}&path={path}")?.id
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("app_manager?tab=", explorerHiddenViewers))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("app_manager?tab=", AppSettings()))
        assertEquals(
            DrawerDestinationRegistry.ITEM_APP_MANAGER,
            DrawerDestinationRegistry.matchActiveItem("app_manager?tab={tab}")?.id
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("permission_pilot?tab=&pkg=", explorerHiddenViewers))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("permission_pilot?tab=&pkg=", AppSettings()))
        assertEquals(
            DrawerDestinationRegistry.ITEM_PERMISSION_PILOT,
            DrawerDestinationRegistry.matchActiveItem("permission_pilot?tab={tab}&pkg={pkg}")?.id
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("smart_open_with?tab=", explorerHiddenViewers))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("smart_open_with?tab=", AppSettings()))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("keepass_vault?mountId=&path=&name=", explorerHiddenViewers))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("keepass_vault?mountId=&path=&name=", AppSettings()))
        assertEquals(
            DrawerDestinationRegistry.ITEM_KEEPASS_VAULT,
            DrawerDestinationRegistry.matchActiveItem("keepass_vault?mountId={mountId}&path={path}&name={name}")?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_SMART_OPEN_WITH,
            DrawerDestinationRegistry.matchActiveItem("smart_open_with?tab={tab}")?.id
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("system_maid?tab=", explorerHiddenViewers))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("system_maid?tab=", AppSettings()))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("storage_swiper?mountId=&path=&preset=", explorerHiddenViewers))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("storage_swiper?mountId=&path=&preset=", AppSettings()))
        assertEquals(
            DrawerDestinationRegistry.ITEM_SYSTEM_MAID,
            DrawerDestinationRegistry.matchActiveItem("system_maid?tab={tab}")?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_SYSTEM_MAID,
            DrawerDestinationRegistry.matchActiveItem("storage_swiper?mountId={mountId}&path={path}&preset={preset}")?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_STORAGE_TREEMAP,
            DrawerDestinationRegistry.matchActiveItem("storage_treemap?mountId={mountId}&path={path}")?.id
        )

        val aiHiddenIOPaint = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.IOPAINT_STUDIO.id)
        )
        val aiVisibleGroup = DrawerDestinationRegistry.resolveOrderedTopLevelEntries(
            settings = aiHiddenIOPaint,
            includeHidden = false
        ).first { it.sectionId == DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI } as DrawerTopLevelEntry.Group
        assertFalse(aiVisibleGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_IOPAINT_STUDIO })

        // Editor view (`includeHidden = true`) still exposes all sections and items for toggling back on
        val editableEntries = DrawerDestinationRegistry.resolveOrderedTopLevelEntries(
            settings = settings,
            includeHidden = true
        )
        assertTrue(editableEntries.any { it.sectionId == DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS })
    }

    @Test
    fun `resolveEffectiveStartItem falls back to gallery when disabled, missing, or privacy locked`() {
        val defaultStart = DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = AppSettings(),
            isPrivacyUnlocked = true
        )
        assertEquals(DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS, defaultStart.id)

        val aiStart = DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = AppSettings(defaultStartDestination = "ai_magic_eraser"),
            isPrivacyUnlocked = false
        )
        assertEquals("ai_magic_eraser", aiStart.id)
        assertEquals("local_ai_studio?tool={tool}&uri={uri}", aiStart.navGraphRoutePattern)
        assertEquals("magic_eraser", aiStart.localAiToolArg)

        // Disabled feature falls back to Gallery
        val hiddenStart = DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = AppSettings(
                showAllFeatures = false,
                hiddenFeatureIds = setOf(AppFeature.LOCAL_AI_MAGIC_ERASER.id),
                defaultStartDestination = "ai_magic_eraser"
            ),
            isPrivacyUnlocked = true
        )
        assertEquals(DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS, hiddenStart.id)

        // Privacy-locked Recycle Bin falls back to Gallery when locked, launches when unlocked
        val lockedRecycleStart = DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = AppSettings(
                requirePrivacyAuth = true,
                defaultStartDestination = "recycle_bin"
            ),
            isPrivacyUnlocked = false
        )
        assertEquals(DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS, lockedRecycleStart.id)

        val unlockedRecycleStart = DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = AppSettings(
                requirePrivacyAuth = true,
                defaultStartDestination = "recycle_bin"
            ),
            isPrivacyUnlocked = true
        )
        assertEquals("recycle_bin", unlockedRecycleStart.id)

        // Unknown route falls back to Gallery
        val unknownStart = DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = AppSettings(defaultStartDestination = "nonexistent_route"),
            isPrivacyUnlocked = true
        )
        assertEquals(DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS, unknownStart.id)
    }

    @Test
    fun `matchActiveItem resolves static and parameterized routes accurately`() {
        assertEquals("gallery_folders", DrawerDestinationRegistry.matchActiveItem("gallery")?.id)
        assertEquals(
            DrawerDestinationRegistry.ITEM_FILE_EXPLORER,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}")?.id
        )
        assertEquals(
            "text_code_editor",
            DrawerDestinationRegistry.matchActiveItem(
                "text_code_editor?mountId={mountId}&path={path}&uri={uri}&name={name}"
            )?.id
        )
        assertEquals(
            "hex_viewer",
            DrawerDestinationRegistry.matchActiveItem(
                "hex_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}"
            )?.id
        )
        assertEquals(
            "sqlite_apk_inspector",
            DrawerDestinationRegistry.matchActiveItem(
                "sqlite_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}"
            )?.id
        )
        assertEquals(DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE, DrawerDestinationRegistry.matchActiveItem("transfers_queue")?.id)
        assertEquals(DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE, DrawerDestinationRegistry.matchActiveItem("transfers_queue?tab={tab}")?.id)
        assertEquals(DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE, DrawerDestinationRegistry.matchActiveItem("batch_queue")?.id)
        assertEquals(DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE, DrawerDestinationRegistry.matchActiveItem("edit_history")?.id)
        assertEquals(
            DrawerDestinationRegistry.ITEM_HOST_DEVICE_FILES,
            DrawerDestinationRegistry.matchActiveItem("device_host_server")?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_IMMICH_BROWSER,
            DrawerDestinationRegistry.matchActiveItem("immich_browser")?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_NAVIDROME_MUSIC,
            DrawerDestinationRegistry.matchActiveItem("navidrome_music?tab={tab}")?.id
        )
        val remoteGroup = DrawerDestinationRegistry
            .resolveOrderedTopLevelEntries(AppSettings(), includeHidden = true)
            .first { it.sectionId == DrawerDestinationRegistry.GROUP_REMOTE_SERVERS } as DrawerTopLevelEntry.Group
        assertTrue(remoteGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_NAVIDROME_MUSIC })
        val musicGroup = DrawerDestinationRegistry
            .resolveOrderedTopLevelEntries(AppSettings(), includeHidden = true)
            .first { it.sectionId == DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS } as DrawerTopLevelEntry.Group
        assertTrue(musicGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_MUSIC_NAVIDROME_LINK })
        assertEquals(
            DrawerDestinationRegistry.ITEM_SMB_SHARE,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "smb_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_SFTP_SERVER,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "sftp_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_FTPS_SERVER,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "ftps_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_WEBDAV_SERVER,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "webdav_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_CLOUD_ACCOUNTS,
            DrawerDestinationRegistry.matchActiveItem("cloud_accounts")?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_GOOGLE_DRIVE,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "gdrive_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_DROPBOX,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "dropbox_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_ONEDRIVE,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "onedrive_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_BOX,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "box_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_S3_STORAGE,
            DrawerDestinationRegistry.matchActiveItem("explorer?mountId={mountId}&path={path}") { key ->
                if (key == "mountId") "s3_primary" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_FOLDER_SYNC,
            DrawerDestinationRegistry.matchActiveItem("folder_sync")?.id
        )
        assertEquals("settings", DrawerDestinationRegistry.matchActiveItem("settings")?.id)

        assertEquals(
            "ai_offline_ocr",
            DrawerDestinationRegistry.matchActiveItem("local_ai_studio?tool={tool}&uri={uri}") { key ->
                if (key == "tool") "offline_ocr" else null
            }?.id
        )
        assertEquals(
            DrawerDestinationRegistry.ITEM_IOPAINT_STUDIO,
            DrawerDestinationRegistry.matchActiveItem("iopaint_studio?uri={uri}")?.id
        )

        assertEquals(
            "movie_audio_leveler",
            DrawerDestinationRegistry.matchActiveItem(
                "media_studio?uri={uri}&panel={panel}&leveling={leveling}&voiceFocus={voiceFocus}&extractAudio={extractAudio}"
            ) { key ->
                if (key == "panel") "AUDIO_LEVELER" else null
            }?.id
        )

        assertEquals(
            "split_video",
            DrawerDestinationRegistry.matchActiveItem("trim_convert/{mode}") { key ->
                if (key == "mode") "SPLIT" else null
            }?.id
        )

        assertNull(DrawerDestinationRegistry.matchActiveItem("folder_detail/{bucketId}/{folderName}"))
    }

    @Test
    fun `navigation order serialization round-trips cleanly and deduplicates entries`() {
        val rawSection = AppSettingsPreferences.serializeOrderedList(
            listOf("settings", "gallery", "settings", "  ", "media_studio")
        )
        assertEquals(
            listOf("settings", "gallery", "media_studio"),
            AppSettingsPreferences.parseOrderedList(rawSection)
        )

        val rawSub = AppSettingsPreferences.serializeSubItemOrders(
            mapOf(
                "gallery" to listOf("recycle_bin", "gallery_folders", "recycle_bin"),
                "empty" to emptyList()
            )
        )
        assertEquals(
            mapOf("gallery" to listOf("recycle_bin", "gallery_folders")),
            AppSettingsPreferences.parseSubItemOrders(rawSub)
        )
    }

    @Test
    fun `NAV-1 hiding FILE_EXPLORER keeps standalone viewers and LAN server visible`() {
        val settings = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.FILE_EXPLORER.id)
        )

        val fileExplorerItem = DrawerDestinationRegistry.findItemByRouteOrId(DrawerDestinationRegistry.ITEM_FILE_EXPLORER)!!
        val textEditorItem = DrawerDestinationRegistry.findItemByRouteOrId("text_code_editor")!!
        val hexViewerItem = DrawerDestinationRegistry.findItemByRouteOrId("hex_viewer")!!
        val sqliteInspectorItem = DrawerDestinationRegistry.findItemByRouteOrId("sqlite_apk_inspector")!!
        val lanServerItem = DrawerDestinationRegistry.findItemByRouteOrId(DrawerDestinationRegistry.ITEM_HOST_DEVICE_FILES)!!

        assertFalse(DrawerDestinationRegistry.isItemVisible(fileExplorerItem, settings))
        assertTrue(DrawerDestinationRegistry.isItemVisible(textEditorItem, settings))
        assertTrue(DrawerDestinationRegistry.isItemVisible(hexViewerItem, settings))
        assertTrue(DrawerDestinationRegistry.isItemVisible(sqliteInspectorItem, settings))
        assertTrue(DrawerDestinationRegistry.isItemVisible(lanServerItem, settings))

        assertFalse(DrawerDestinationRegistry.isRouteAccessible("explorer?mountId=&path=", settings))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("text_code_editor?uri=content://x", settings))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("hex_viewer?uri=content://x", settings))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("sqlite_viewer?uri=content://x", settings))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("device_host_server", settings))
    }

    @Test
    fun `NAV-8 resolveRestoredHiddenFeatures does not retain pre-restore hidden IDs when backup has none`() {
        assertEquals(
            emptySet<String>(),
            AppSettingsPreferences.resolveRestoredHiddenFeatures(
                restoredHidden = emptySet(),
                restoredShowAllFeatures = false
            )
        )
        assertEquals(
            emptySet<String>(),
            AppSettingsPreferences.resolveRestoredHiddenFeatures(
                restoredHidden = setOf(AppFeature.FILE_EXPLORER.id),
                restoredShowAllFeatures = true
            )
        )
        assertEquals(
            setOf(AppFeature.HEX_VIEWER.id),
            AppSettingsPreferences.resolveRestoredHiddenFeatures(
                restoredHidden = setOf(AppFeature.HEX_VIEWER.id),
                restoredShowAllFeatures = false
            )
        )
    }
}
