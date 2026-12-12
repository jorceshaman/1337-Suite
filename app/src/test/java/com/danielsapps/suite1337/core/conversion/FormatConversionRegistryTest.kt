package com.danielsapps.suite1337.core.conversion

import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.navigation.DrawerTopLevelEntry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatConversionRegistryTest {

    private val allVisible = AppSettings(showAllFeatures = true)

    private fun ref(name: String, mime: String = "application/octet-stream", isDir: Boolean = false) =
        ConversionSourceRef(
            mountId = "local_primary",
            path = "/storage/emulated/0/$name",
            uriString = "file:///storage/emulated/0/$name",
            displayName = name,
            mimeType = mime,
            sizeBytes = 1024L,
            isDirectory = isDir
        )

    @Test
    fun `single file target resolution covers every requested domain`() {
        fun ids(name: String, mime: String = "application/octet-stream", isDir: Boolean = false) =
            FormatConversionRegistry.resolveTargets(listOf(ref(name, mime, isDir)), allVisible).map { it.id }.toSet()

        assertTrue(FormatConversionRegistry.IMG_WEBP in ids("photo.heic", "image/heic"))
        assertTrue(FormatConversionRegistry.IMG_PDF in ids("scan.tiff", "image/tiff"))
        assertTrue(FormatConversionRegistry.ICON_ICO in ids("logo.png", "image/png"))
        assertTrue(FormatConversionRegistry.IMG_JPG in ids("raw.cr3"))
        assertTrue(FormatConversionRegistry.SVG_VECTOR_PDF in ids("vector.svg", "image/svg+xml"))
        assertTrue(FormatConversionRegistry.IMG_WEBP in ids("app.ico", "image/x-icon"))
        assertTrue(FormatConversionRegistry.ICON_ICNS in ids("app.ico", "image/x-icon"))
        assertFalse(FormatConversionRegistry.ICON_ICO in ids("app.ico", "image/x-icon"))

        val videoIds = ids("clip.mkv", "video/x-matroska")
        assertTrue(FormatConversionRegistry.VID_GIF in videoIds)
        assertTrue(FormatConversionRegistry.VID_WEBP in videoIds)
        assertTrue(FormatConversionRegistry.VID_MP4_REMUX in videoIds)
        assertTrue(FormatConversionRegistry.VID_MP3 in videoIds)
        assertTrue(FormatConversionRegistry.VID_OPUS in videoIds)

        val audioIds = ids("voice.amr", "audio/amr")
        assertTrue(FormatConversionRegistry.AUD_MP3 in audioIds)
        assertTrue(FormatConversionRegistry.AUD_M4A in audioIds)
        assertTrue(FormatConversionRegistry.AUD_OPUS in audioIds)
        assertTrue(FormatConversionRegistry.AUD_WAV in audioIds)

        val mobiIds = ids("book.azw3")
        assertTrue(FormatConversionRegistry.DOC_EPUB3 in mobiIds)
        assertTrue(FormatConversionRegistry.DOC_PDF in mobiIds)
        assertTrue(FormatConversionRegistry.DOC_PDFA2B in mobiIds)
        assertTrue(FormatConversionRegistry.DOC_DOCX in mobiIds)
        assertTrue(FormatConversionRegistry.DOC_MD in mobiIds)
        assertTrue(FormatConversionRegistry.DOC_HTML in mobiIds)

        val pdfIds = ids("paper.pdf", "application/pdf")
        assertFalse(FormatConversionRegistry.DOC_PDF in pdfIds)
        assertTrue(FormatConversionRegistry.DOC_PDFA2B in pdfIds)
        assertTrue(FormatConversionRegistry.DOC_EPUB3 in pdfIds)
        assertTrue(FormatConversionRegistry.COMIC_CBZ in pdfIds)

        assertTrue(FormatConversionRegistry.EML_PDF in ids("mail.eml"))
        assertTrue(FormatConversionRegistry.EML_HTML in ids("archive.mbox"))
        assertTrue(FormatConversionRegistry.SLIDE_NOTES_MD in ids("deck.pptx"))
        assertTrue(FormatConversionRegistry.SLIDE_PNG_DECK in ids("slides.odp"))
        assertTrue(FormatConversionRegistry.IWORK_PREVIEW_PDF in ids("doc.pages"))
        assertTrue(FormatConversionRegistry.IWORK_MEDIA_BUNDLE in ids("keynote.key"))

        assertTrue(FormatConversionRegistry.COMIC_CBZ in ids("issue.cbr"))
        assertTrue(FormatConversionRegistry.COMIC_CBZ in ids("MangaFolder", "inode/directory", isDir = true))

        val archIds = ids("backup.tar.gz")
        assertTrue(FormatConversionRegistry.ARCH_ZIP in archIds)
        assertTrue(FormatConversionRegistry.ARCH_7Z in archIds)
        assertTrue(FormatConversionRegistry.ARCH_TAR_ZST in archIds)
        assertTrue(FormatConversionRegistry.ARCH_ZIP in ids("bundle.rar5"))

        val subIds = ids("movie.srt")
        assertTrue(FormatConversionRegistry.SUB_VTT in subIds)
        assertTrue(FormatConversionRegistry.SUB_ASS in subIds)
        assertTrue(FormatConversionRegistry.SUB_LRC in subIds)
        assertTrue(FormatConversionRegistry.SUB_WHISPER_JSON in subIds)
        assertTrue(FormatConversionRegistry.SUB_SMIL in subIds)

        val plIds = ids("mix.m3u8")
        assertTrue(FormatConversionRegistry.PL_PLS in plIds)
        assertTrue(FormatConversionRegistry.PL_XSPF in plIds)

        val csvIds = ids("contacts.csv", "text/csv")
        assertTrue(FormatConversionRegistry.DATA_XLSX in csvIds)
        assertTrue(FormatConversionRegistry.DATA_SQLITE in csvIds)
        assertTrue(FormatConversionRegistry.DATA_YAML in csvIds)
        assertTrue(FormatConversionRegistry.DATA_TOML in csvIds)
        assertTrue(FormatConversionRegistry.PIM_VCF in csvIds)
        assertTrue(FormatConversionRegistry.PIM_ICS in csvIds)

        val dbIds = ids("app.sqlite")
        assertTrue(FormatConversionRegistry.SQLITE_SQL_DUMP in dbIds)
        assertTrue(FormatConversionRegistry.SQLITE_XLSX in dbIds)

        assertTrue(FormatConversionRegistry.FONT_WOFF in ids("Inter.ttf"))
        assertTrue(FormatConversionRegistry.FONT_TTF in ids("Inter.woff"))
        assertTrue(FormatConversionRegistry.FONT_TTC_UNPACK in ids("Noto.ttc"))
        assertTrue(FormatConversionRegistry.TORRENT_MAGNET in ids("linux.torrent"))
        assertTrue(FormatConversionRegistry.CHECKSUM_SHA256 in ids("linux.torrent"))
        assertTrue(FormatConversionRegistry.LUT_3DL in ids("grade.cube"))
        assertFalse(FormatConversionRegistry.LUT_CUBE in ids("grade.cube"))
        assertTrue(FormatConversionRegistry.LUT_HALD_CLUT in ids("grade.cube"))
        assertTrue(FormatConversionRegistry.PKI_P12 in ids("server.pem"))
        assertTrue(FormatConversionRegistry.PIM_JSON in ids("card.vcf"))
        assertTrue(FormatConversionRegistry.PIM_CSV in ids("events.ics"))
    }

    @Test
    fun `homogeneous multi-select batches resolve while heterogeneous batches return empty`() {
        val batchImages = listOf(ref("a.heic", "image/heic"), ref("b.cr2"), ref("c.png", "image/png"))
        assertTrue(FormatConversionRegistry.resolveTargets(batchImages, allVisible).isNotEmpty())

        val mixed = listOf(ref("a.jpg", "image/jpeg"), ref("db.sqlite"))
        assertTrue(FormatConversionRegistry.resolveTargets(mixed, allVisible).isEmpty())

        val mixedDocAndVideo = listOf(ref("book.epub"), ref("clip.mp4", "video/mp4"))
        assertTrue(FormatConversionRegistry.resolveTargets(mixedDocAndVideo, allVisible).isEmpty())

        assertTrue(FormatConversionRegistry.resolveTargets(emptyList(), allVisible).isEmpty())
    }

    @Test
    fun `hiddenFeatureIds prunes disabled domains and DrawerDestinationRegistry adds zero converter items`() {
        val hiddenSubtitles = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.SUBTITLES.id))
        assertTrue(FormatConversionRegistry.resolveTargets(listOf(ref("a.srt")), hiddenSubtitles).isEmpty())

        val hiddenGifAndExtract = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.GIF_WEBP.id, AppFeature.EXTRACT_AUDIO.id)
        )
        val vidIds = FormatConversionRegistry.resolveTargets(listOf(ref("v.mp4", "video/mp4")), hiddenGifAndExtract).map { it.id }
        assertTrue(FormatConversionRegistry.VID_MP4_REMUX in vidIds)
        assertFalse(FormatConversionRegistry.VID_GIF in vidIds)
        assertFalse(FormatConversionRegistry.VID_MP3 in vidIds)

        val hiddenArchive = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.ARCHIVE_TOOLS.id))
        assertTrue(FormatConversionRegistry.resolveTargets(listOf(ref("comic.cbr")), hiddenArchive).isEmpty())
        assertTrue(FormatConversionRegistry.resolveTargets(listOf(ref("PagesDir", isDir = true)), hiddenArchive).isEmpty())

        val drawerIds = DrawerDestinationRegistry
            .resolveOrderedTopLevelEntries(allVisible, includeHidden = true, configuredRemoteServices = emptySet())
            .flatMap { entry ->
                when (entry) {
                    is DrawerTopLevelEntry.Group -> entry.items.map { it.id }
                    is DrawerTopLevelEntry.Standalone -> listOf(entry.item.id)
                }
            }
        assertFalse("No extra format converter drawer destination allowed", drawerIds.any { it.contains("format_convert", ignoreCase = true) })
    }

    @Test
    fun `FormatConversionBatchSpec json round-trip preserves options without storing raw passwords`() {
        val spec = FormatConversionBatchSpec(
            batchId = "batch_1",
            targetId = FormatConversionRegistry.ARCH_ZIP,
            domain = ConversionDomain.ARCHIVE,
            sources = listOf(ref("files.tar.gz")),
            options = ConversionOptions(
                encryptArchiveAes256 = true,
                ephemeralSecretKey = "job_pwd_ephemeral_1",
                subtitleOffsetMs = -250L,
                subtitleSourceFps = SubtitleFpsPreset.FPS_23_976,
                subtitleTargetFps = SubtitleFpsPreset.FPS_25,
                stripSdhTags = true,
                icoSizes = listOf(16, 32, 256)
            )
        )
        val json = spec.toJsonString()
        val decoded = FormatConversionBatchSpec.fromJsonString(json)
        assertEquals(spec.batchId, decoded.batchId)
        assertEquals(spec.targetId, decoded.targetId)
        assertEquals(spec.options.ephemeralSecretKey, decoded.options.ephemeralSecretKey)
        assertEquals(spec.options.subtitleOffsetMs, decoded.options.subtitleOffsetMs)
        assertEquals(SubtitleFpsPreset.FPS_23_976, decoded.options.subtitleSourceFps)
        assertEquals(listOf(16, 32, 256), decoded.options.icoSizes)
        assertFalse(json.contains("\"password\""))
    }
}
