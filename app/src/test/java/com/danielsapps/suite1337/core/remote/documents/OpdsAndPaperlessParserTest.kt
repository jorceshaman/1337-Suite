package com.danielsapps.suite1337.core.remote.documents

import com.danielsapps.suite1337.core.documents.pdf.PdfPageRangeParser
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpdsAndPaperlessParserTest {

    @Test
    fun `OPDS v1_2 Atom XML parses navigation, multi-format acquisitions, next page, and OpenSearch`() {
        val atomXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Komga Library</title>
              <link rel="self" href="/opds/v1.2/catalog"/>
              <link rel="next" href="/opds/v1.2/catalog?page=2"/>
              <link rel="search" type="application/opensearchdescription+xml" href="/opds/v1.2/search"/>
              <entry>
                <id>shelf-1</id>
                <title>Manga Series</title>
                <link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/opds/v1.2/series"/>
              </entry>
              <entry>
                <id>book-42</id>
                <title>Cyberpunk Volume 1</title>
                <author><name>K. Author</name></author>
                <summary>&lt;p&gt;A thrilling &amp; crisp story.&lt;/p&gt;</summary>
                <link rel="http://opds-spec.org/image/thumbnail" href="/covers/42.jpg"/>
                <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/books/42.epub"/>
                <link rel="http://opds-spec.org/acquisition" type="application/vnd.comicbook+zip" href="/books/42.cbz"/>
              </entry>
            </feed>
        """.trimIndent()

        val feed = OpdsFeedParser.parse(atomXml, "https://books.example.com/opds/v1.2/catalog")
        assertFalse(feed.isOpdsV2)
        assertEquals("Komga Library", feed.title)
        assertEquals("https://books.example.com/opds/v1.2/catalog?page=2", feed.nextPageUrl)
        assertEquals("https://books.example.com/opds/v1.2/search", feed.openSearchDescriptionUrl)
        assertEquals(2, feed.entries.size)

        val shelf = feed.entries[0]
        assertTrue(shelf.isNavigation)
        assertEquals("https://books.example.com/opds/v1.2/series", shelf.navigationHref)

        val book = feed.entries[1]
        assertFalse(book.isNavigation)
        assertEquals("K. Author", book.author)
        assertEquals("https://books.example.com/covers/42.jpg", book.coverUrl)
        assertEquals(2, book.acquisitionLinks.size)
        assertEquals(OpdsBookFormat.EPUB, book.acquisitionLinks[0].format)
        assertEquals(OpdsBookFormat.CBZ, book.acquisitionLinks[1].format)

        val openSearchXml = """
            <OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/">
              <Url type="application/atom+xml;profile=opds-catalog" template="/opds/search?q={searchTerms}"/>
            </OpenSearchDescription>
        """.trimIndent()
        val template = OpdsFeedParser.parseOpenSearchTemplate(openSearchXml, "https://books.example.com")
        assertEquals("https://books.example.com/opds/search?q={searchTerms}", template)
        assertEquals(
            "https://books.example.com/opds/search?q=sci+fi",
            OpdsUrlResolver.expandSearchTemplate(template!!, "sci fi")
        )
    }

    @Test
    fun `OPDS v2_0 JSON parses groups, publications, RFC 6570 search, and presets`() {
        val opdsJson = """
            {
              "metadata": { "title": "Calibre-Web OPDS 2" },
              "links": [
                { "rel": "self", "href": "https://calibre.example.com/opds/v2" },
                { "rel": "next", "href": "/opds/v2?offset=20" },
                { "rel": "search", "href": "/opds/v2/search{?query}", "templated": true }
              ],
              "navigation": [
                { "title": "Recently Added", "href": "/opds/v2/recent" }
              ],
              "groups": [
                {
                  "metadata": { "title": "Featured" },
                  "publications": [
                    {
                      "metadata": {
                        "title": "Dune",
                        "author": [{ "name": "Frank Herbert" }]
                      },
                      "images": [{ "href": "/cover/dune.webp" }],
                      "links": [
                        { "rel": "http://opds-spec.org/acquisition", "type": "application/pdf", "href": "/download/dune.pdf" }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val feed = OpdsFeedParser.parse(opdsJson, "https://calibre.example.com/opds/v2", "application/opds+json")
        assertTrue(feed.isOpdsV2)
        assertEquals("Calibre-Web OPDS 2", feed.title)
        assertEquals("https://calibre.example.com/opds/v2?offset=20", feed.nextPageUrl)
        assertEquals(
            "https://calibre.example.com/opds/v2/search?query=dune+messiah",
            OpdsUrlResolver.expandSearchTemplate(feed.searchUrlTemplate!!, "dune messiah")
        )
        assertEquals(2, feed.entries.size)
        assertTrue(feed.entries[0].isNavigation)
        val pub = feed.entries[1]
        assertEquals("Frank Herbert", pub.author)
        assertEquals(OpdsBookFormat.PDF, pub.acquisitionLinks.single().format)

        val kavitaCfg = RemoteServiceConfig(serviceId = RemoteServiceId.OPDS, apiKeyOrToken = "secret-key")
        assertEquals(
            "http://192.168.1.50:5000/api/opds/secret-key",
            OpdsUrlResolver.resolveRootFeedUrl("http://192.168.1.50:5000", kavitaCfg)
        )
        val komgaCfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.OPDS,
            remoteRootPath = "/opds/v1.2/catalog",
            username = "u"
        )
        assertEquals(
            "https://komga.example.com/opds/v1.2/catalog",
            OpdsUrlResolver.resolveRootFeedUrl("https://komga.example.com", komgaCfg)
        )
    }

    @Test
    fun `Paperless-ngx parser handles documents, catalogs, task ids, and polling payloads`() {
        val docsJson = """
            {
              "count": 42,
              "next": "https://docs.example.com/api/documents/?page=2",
              "results": [
                {
                  "id": 17,
                  "title": "Utility Bill",
                  "original_file_name": "utility_jan.pdf",
                  "created_date": "2026-01-15",
                  "added": "2026-01-16T08:00:00Z",
                  "correspondent": 3,
                  "document_type": 5,
                  "tags": [1, 8],
                  "archive_serial_number": 102,
                  "page_count": 2,
                  "content": "Total due   \$89.50"
                }
              ]
            }
        """.trimIndent()
        val page = PaperlessNgxParser.parseDocumentsPage(docsJson, currentPage = 1)
        assertEquals(42, page.count)
        assertTrue(page.hasNext)
        assertEquals(2, page.nextPage)
        assertEquals(1, page.results.size)
        val doc = page.results.single()
        assertEquals(17, doc.id)
        assertEquals(listOf(1, 8), doc.tagIds)
        assertEquals(3, doc.correspondentId)
        assertEquals(5, doc.documentTypeId)

        val tags = PaperlessNgxParser.parseTags("""{"results":[{"id":1,"name":"Inbox","color":"#ff0000","document_count":4}]}""")
        assertEquals("Inbox", tags.single().name)
        assertEquals(
            "task-abc-123",
            PaperlessNgxParser.parsePostDocumentTaskId("\"task-abc-123\"")
        )
        val task = PaperlessNgxParser.parseTaskStatus(
            """[{"task_id":"task-abc-123","status":"SUCCESS","result":"Done","related_document":19}]""",
            fallbackTaskId = "fallback"
        )
        assertNotNull(task)
        assertTrue(task!!.isSuccess)
        assertEquals(19, task.relatedDocumentId)
    }

    @Test
    fun `opaque Coil cache keys never leak server URLs or API tokens`() {
        val paperlessKey = PaperlessThumbnailRequest(documentId = 99).cacheKey
        assertEquals("paperless_thumb:99", paperlessKey)
        assertFalse(paperlessKey.contains("http"))

        val secretUrl = "https://books.example.com/api/opds/SUPER_SECRET_TOKEN/cover/77.jpg"
        val opdsKey = OpdsCoverRequest(coverUrl = secretUrl).cacheKey
        assertTrue(opdsKey.startsWith("opds_cover:"))
        assertFalse(opdsKey.contains("books.example.com"))
        assertFalse(opdsKey.contains("SUPER_SECRET_TOKEN"))
        assertEquals(opdsKey, OpdsCoverRequest(coverUrl = secretUrl).toString())
    }

    @Test
    fun `PdfPageRangeParser handles ordered ranges, reverse ranges, and rejects out of bounds`() {
        assertEquals(listOf(0, 1, 2, 4, 7, 6), PdfPageRangeParser.parseOneBasedRanges("1-3, 5, 8-7", 10))
        assertTrue(PdfPageRangeParser.parseOneBasedRanges("0, 2", 10).isEmpty())
        assertTrue(PdfPageRangeParser.parseOneBasedRanges("1-11", 10).isEmpty())
        assertTrue(PdfPageRangeParser.parseOneBasedRanges("abc", 10).isEmpty())
        assertNull(OpdsBookFormat.fromMimeOrUrl("application/octet-stream", "/files/readme.txt"))
    }
}
