package com.danielsapps.suite1337.ui.explorer.viewers.epub

import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicArchiveHelpers
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicWhitespaceTrimmer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.charset.StandardCharsets

class EpubParserAndSanitizerTest {

    private class InMemoryEpubSource(private val files: Map<String, String>) : EpubEntrySource {
        override fun listPaths(): List<String> = files.keys.toList()
        override fun readBytes(entryPath: String): ByteArray? =
            files[entryPath]?.toByteArray(StandardCharsets.UTF_8)
        override fun close() = Unit
    }

    @Test
    fun `parsePackage respects strict OPF spine order even when manifest is out of order`() {
        val source = InMemoryEpubSource(
            mapOf(
                "META-INF/container.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles>
                        <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                      </rootfiles>
                    </container>
                """.trimIndent(),
                "OEBPS/content.opf" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <dc:title>Test Anthology</dc:title>
                        <dc:creator>Ada Lovelace</dc:creator>
                        <dc:language>en</dc:language>
                      </metadata>
                      <manifest>
                        <item id="ch3" href="text/ch3.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="appendix" href="text/appendix.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                      </manifest>
                      <spine toc="ncx">
                        <itemref idref="ch1"/>
                        <itemref idref="ch2"/>
                        <itemref idref="ch3"/>
                        <itemref idref="appendix" linear="no"/>
                      </spine>
                    </package>
                """.trimIndent(),
                "OEBPS/toc.ncx" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                      <navMap>
                        <navPoint id="p1" playOrder="1">
                          <navLabel><text>Chapter One</text></navLabel>
                          <content src="text/ch1.xhtml#start"/>
                        </navPoint>
                        <navPoint id="p2" playOrder="2">
                          <navLabel><text>Chapter Two</text></navLabel>
                          <content src="text/ch2.xhtml"/>
                        </navPoint>
                      </navMap>
                    </ncx>
                """.trimIndent()
            )
        )

        val pkg = EpubParserEngine.parsePackage(source)
        assertEquals("Test Anthology", pkg.metadata.title)
        assertEquals("Ada Lovelace", pkg.metadata.author)
        assertEquals(
            listOf(
                "OEBPS/text/ch1.xhtml",
                "OEBPS/text/ch2.xhtml",
                "OEBPS/text/ch3.xhtml",
                "OEBPS/text/appendix.xhtml"
            ),
            pkg.spine.map { it.resolvedPath }
        )
        assertTrue(pkg.spine[0].linear)
        assertFalse(pkg.spine[3].linear)
        assertEquals(2, pkg.toc.size)
        assertEquals("Chapter One", pkg.toc[0].title)
        assertEquals("start", pkg.toc[0].anchorId)
        assertEquals(0, pkg.toc[0].spineIndex)
        assertEquals(1, pkg.toc[1].spineIndex)
    }

    @Test
    fun `parsePackage supports EPUB 3 nav toc`() {
        val source = InMemoryEpubSource(
            mapOf(
                "META-INF/container.xml" to """
                    <container version="1.0"><rootfiles>
                      <rootfile full-path="EPUB/package.opf"/>
                    </rootfiles></container>
                """.trimIndent(),
                "EPUB/package.opf" to """
                    <package version="3.0">
                      <metadata><dc:title>EPUB3 Novel</dc:title></metadata>
                      <manifest>
                        <item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>
                        <item id="c1" href="chapters/one.xhtml" media-type="application/xhtml+xml"/>
                        <item id="c2" href="chapters/two.xhtml" media-type="application/xhtml+xml"/>
                      </manifest>
                      <spine>
                        <itemref idref="c1"/>
                        <itemref idref="c2"/>
                      </spine>
                    </package>
                """.trimIndent(),
                "EPUB/nav.xhtml" to """
                    <html><body>
                      <nav epub:type="toc">
                        <ol>
                          <li><a href="chapters/one.xhtml">Prologue</a></li>
                          <li><a href="chapters/two.xhtml#sec2">Main Act</a></li>
                        </ol>
                      </nav>
                    </body></html>
                """.trimIndent()
            )
        )

        val pkg = EpubParserEngine.parsePackage(source)
        assertEquals(2, pkg.toc.size)
        assertEquals("Prologue", pkg.toc[0].title)
        assertEquals(0, pkg.toc[0].spineIndex)
        assertEquals("Main Act", pkg.toc[1].title)
        assertEquals("sec2", pkg.toc[1].anchorId)
        assertEquals(1, pkg.toc[1].spineIndex)
    }

    @Test(expected = SecurityException::class)
    fun `normalizeArchivePath blocks zip slip traversal`() {
        EpubParserEngine.normalizeArchivePath("OEBPS/text", "../../../etc/passwd")
    }

    @Test
    fun `EpubXhtmlSanitizer strips dangerous tags normalizes entities and emits native blocks`() {
        val rawXhtml = """
            <!DOCTYPE html>
            <html>
              <head><title>Ignored Title</title><style>body { color: red; }</style></head>
              <body>
                <script>alert("xss")</script>
                <iframe src="https://evil.example"></iframe>
                <h1>Chapter &ldquo;One&rdquo;&mdash;Start</h1>
                <p>Hello <b>bold</b> and <i>italic</i>&nbsp;world.</p>
                <img src="../images/map.png" alt="World Map">
                <ul><li>First item</li><li>Second item</li></ul>
              </body>
            </html>
        """.trimIndent()

        val blocks = EpubXhtmlSanitizer.parseChapterBlocks(rawXhtml, "OEBPS/text")
        assertTrue(blocks.none { it.plainText.contains("xss", ignoreCase = true) })
        assertTrue(blocks.none { it.plainText.contains("color: red", ignoreCase = true) })
        assertTrue(blocks.any { it is EpubContentBlock.Heading && it.text.contains("One") && it.text.contains("\u2014") })
        assertTrue(blocks.any { it is EpubContentBlock.Paragraph && it.text.contains("bold") && it.text.contains("italic") })
        assertTrue(blocks.any { it is EpubContentBlock.ImageBlock && it.resolvedArchivePath == "OEBPS/images/map.png" && it.altText == "World Map" })
        assertEquals(2, blocks.count { it is EpubContentBlock.ListItemBlock })
    }

    @Test
    fun `comic natural sorting ComicInfo XML parsing and whitespace crop bounds work accurately`() {
        val sorted = ComicArchiveHelpers.sortEntriesNaturally(
            listOf("page10.jpg", "page2.jpg", "page1.jpg", "__MACOSX/._page1.jpg", "ComicInfo.xml", "page003.png")
        )
        assertEquals(listOf("page1.jpg", "page2.jpg", "page003.png", "page10.jpg"), sorted)

        val info = ComicArchiveHelpers.parseComicInfoXml(
            """
            <ComicInfo>
              <Series>1337 Chronicles</Series>
              <Number>4</Number>
              <Writer>J. Doe</Writer>
              <Year>2026</Year>
            </ComicInfo>
            """.trimIndent()
        )
        assertEquals("1337 Chronicles", info.series)
        assertEquals("4", info.number)
        assertEquals("J. Doe", info.writer)
        assertEquals("2026", info.year)

        val w = 80
        val h = 80
        val page = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        for (y in 12..68) {
            for (x in 14..66) {
                page[y * w + x] = 0xFF202020.toInt()
            }
        }
        val bounds = ComicWhitespaceTrimmer.detectCropBounds(page, w, h)
        assertFalse(bounds.isFull(w, h))
        assertTrue(bounds.left in 10..15)
        assertTrue(bounds.top in 8..13)
        assertTrue(bounds.right in 65..70)
        assertTrue(bounds.bottom in 67..72)
    }

    @Test
    fun `parsePackage strips internal-subset DOCTYPE survives malformed TOC and escapes bare ampersands`() {
        val source = InMemoryEpubSource(
            mapOf(
                "META-INF/container.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <!DOCTYPE container [
                      <!ENTITY xxe "LEAKED_SECRET">
                    ]>
                    <container version="1.0"><rootfiles>
                      <rootfile full-path="OEBPS/content.opf"/>
                    </rootfiles></container>
                """.trimIndent(),
                "OEBPS/content.opf" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <!DOCTYPE package [
                      <!ELEMENT package ANY>
                      <!ENTITY secret "SHOULD_NOT_EXPAND">
                    ]>
                    <package version="3.0">
                      <metadata>
                        <dc:title>Tom & Jerry &secret;</dc:title>
                      </metadata>
                      <manifest>
                        <item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>
                        <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                        <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                      </manifest>
                      <spine toc="ncx">
                        <itemref idref="missing_id"/>
                      </spine>
                    </package>
                """.trimIndent(),
                "OEBPS/nav.xhtml" to "<html><body><nav epub:type=\"toc\"><ol><li><unclosed>broken",
                "OEBPS/toc.ncx" to "<ncx><navMap><navPoint><navLabel><text>broken",
                "OEBPS/ch1.xhtml" to "<html><body><p>Hello</p></body></html>",
                "OEBPS/ch2.xhtml" to "<html><body><p>World</p></body></html>"
            )
        )

        val pkg = EpubParserEngine.parsePackage(source)
        assertTrue("Entity must not expand into title: ${pkg.metadata.title}", !pkg.metadata.title.contains("SHOULD_NOT_EXPAND"))
        assertTrue("Expected title containing Tom & Jerry: ${pkg.metadata.title}", pkg.metadata.title.contains("Tom") && pkg.metadata.title.contains("Jerry"))
        // Broken spine falls back to manifest XHTML chapters (excluding nav.xhtml)
        assertEquals(listOf("OEBPS/ch1.xhtml", "OEBPS/ch2.xhtml"), pkg.spine.map { it.resolvedPath })
    }
}
