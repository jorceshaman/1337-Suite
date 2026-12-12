package com.danielsapps.suite1337.core.share

import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class CrossSuiteHandoffsAndLazyStartupTest {

    @Test
    fun `incoming share router classifies all supported payload families cleanly`() {
        assertEquals(
            IncomingPayloadKind.ONNX_MODEL,
            IncomingShareRouter.classifyPayload("realesrgan-x4plus.onnx", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.CUSTOM_AI_WEIGHTS,
            IncomingShareRouter.classifyPayload("portrait_v2.safetensors", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.CUSTOM_AI_WEIGHTS,
            IncomingShareRouter.classifyPayload("checkpoint.pth", null, null).first
        )

        val sqliteHeader = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)
        assertEquals(
            IncomingPayloadKind.SQLITE_DB,
            IncomingShareRouter.classifyPayload("app_cache.db", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.SQLITE_DB,
            IncomingShareRouter.classifyPayload("opaque_dump.bin", null, sqliteHeader).first
        )

        assertEquals(
            IncomingPayloadKind.ANDROID_APK,
            IncomingShareRouter.classifyPayload("1337-suite-debug.apk", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.PDF_DOCUMENT,
            IncomingShareRouter.classifyPayload("scan.pdf", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.PDF_DOCUMENT,
            IncomingShareRouter.classifyPayload("opaque_doc.bin", null, "%PDF-1.7".toByteArray(StandardCharsets.US_ASCII)).first
        )
        assertEquals(
            IncomingPayloadKind.COMIC_BOOK,
            IncomingShareRouter.classifyPayload("issue1.cbz", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.COMIC_BOOK,
            IncomingShareRouter.classifyPayload("issue2.cbr", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.COMIC_BOOK,
            IncomingShareRouter.classifyPayload("issue3.cb7", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.COMIC_BOOK,
            IncomingShareRouter.classifyPayload("issue4.cbt", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.EPUB_BOOK,
            IncomingShareRouter.classifyPayload("novel.epub", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.ARCHIVE,
            IncomingShareRouter.classifyPayload("backup.tar.zst", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.SVG_OR_ANIMATED_IMAGE,
            IncomingShareRouter.classifyPayload("vector_logo.svg", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.TEXT_OR_CODE,
            IncomingShareRouter.classifyPayload("MainActivity.kt", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.AUDIO_OR_TRACKER_MIDI,
            IncomingShareRouter.classifyPayload("demo_module.xm", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.VIDEO,
            IncomingShareRouter.classifyPayload("clip.mkv", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.IMAGE,
            IncomingShareRouter.classifyPayload("photo.jpg", null, null).first
        )
        assertEquals(
            IncomingPayloadKind.BINARY_HEX,
            IncomingShareRouter.classifyPayload(
                "firmware.bin",
                "application/octet-stream",
                byteArrayOf(0x00, 0x01, 0x02, 0x7F, 0xFF.toByte())
            ).first
        )

        assertFalse(IncomingShareRouter.isActionableShareOrViewIntent(null))
    }

    @Test
    fun `drawer destination registry gates studio panel routes and shows Immich folder sync`() {
        val visibleAll = AppSettings()
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=TIMELINE", visibleAll))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=VIDEO", visibleAll))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=CROP_BLUR", visibleAll))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=GIF_FRAME", visibleAll))

        val trimmedHidden = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(
                AppFeature.TRIM.id,
                AppFeature.CONVERT_COMPRESS.id,
                AppFeature.CROP_ROTATE_ASPECT.id,
                AppFeature.GIF_WEBP.id
            )
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=TIMELINE", trimmedHidden))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=VIDEO", trimmedHidden))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=CROP_BLUR", trimmedHidden))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("media_studio?panel=GIF_FRAME", trimmedHidden))

        val folderSyncItem = DrawerDestinationRegistry.findItemByRouteOrId(
            DrawerDestinationRegistry.ITEM_FOLDER_SYNC
        )!!
        assertFalse(
            DrawerDestinationRegistry.isItemVisible(
                item = folderSyncItem,
                settings = visibleAll,
                configuredRemoteServices = emptySet()
            )
        )
        assertTrue(
            DrawerDestinationRegistry.isItemVisible(
                item = folderSyncItem,
                settings = visibleAll,
                configuredRemoteServices = setOf(RemoteServiceId.IMMICH)
            )
        )
    }

    @Test
    fun `hidden feature settings keep remote storage and sync observers strictly dormant on startup`() {
        val allRemoteHiddenIds = setOf(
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
            AppFeature.IMMICH.id,
            AppFeature.NAVIDROME_MUSIC.id,
            AppFeature.JELLYFIN_VIDEO_TV.id,
            AppFeature.AUDIOBOOKSHELF.id,
            AppFeature.FOLDER_SYNC.id,
            AppFeature.IOPAINT_STUDIO.id,
            AppFeature.IOPAINT_SNAPOTTER.id,
            AppFeature.AI_VISION_LLM_STUDIO.id,
            AppFeature.AI_IMAGE_ENHANCER.id,
            AppFeature.WORKFLOW_BUILDER.id,
            AppFeature.AI_SUBTITLES_STEMS.id,
            AppFeature.LOCALSEND_LAN_DROP.id,
            AppFeature.PAPERLESS_NGX.id,
            AppFeature.OPDS_BOOKS_COMICS.id
        )

        val dormantSettings = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = allRemoteHiddenIds,
            autoUploadExportsEnabled = false
        )
        assertFalse(dormantSettings.hasAnyVisibleRemoteStorageFeature())
        assertFalse(dormantSettings.hasAnyVisibleRemoteOrSyncFeature())

        val syncEnabledOnly = dormantSettings.copy(
            hiddenFeatureIds = allRemoteHiddenIds - AppFeature.FOLDER_SYNC.id
        )
        assertFalse(syncEnabledOnly.hasAnyVisibleRemoteStorageFeature())
        assertTrue(syncEnabledOnly.hasAnyVisibleRemoteOrSyncFeature())

        val s3Enabled = dormantSettings.copy(
            hiddenFeatureIds = allRemoteHiddenIds - AppFeature.S3_STORAGE.id
        )
        assertTrue(s3Enabled.hasAnyVisibleRemoteStorageFeature())
        assertTrue(s3Enabled.hasAnyVisibleRemoteOrSyncFeature())
    }
}
