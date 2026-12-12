package com.danielsapps.suite1337.core.music.podcasts

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.data.local.PodcastEpisodeEntity
import com.danielsapps.suite1337.data.local.PodcastPendingSyncActionEntity
import com.danielsapps.suite1337.data.local.PodcastShowEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastRssOpmlAndGpodderTest {

    @Test
    fun `PodcastXmlParser parses RSS 2_0 with itunes and Podcasting 2_0 chapters and transcripts`() {
        val rss = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"
                 xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
                 xmlns:podcast="https://podcastindex.org/namespace/1.0"
                 xmlns:psc="http://podlove.org/simple-chapters"
                 xmlns:content="http://purl.org/rss/1.0/modules/content/">
              <channel>
                <title>Systems Cast</title>
                <link>https://systems.example.com</link>
                <description>Deep dives into systems engineering.</description>
                <itunes:author>Ada &amp; Grace</itunes:author>
                <itunes:image href="https://systems.example.com/art.jpg"/>
                <podcast:guid>guid-show-1</podcast:guid>
                <item>
                  <guid>ep-42</guid>
                  <title>Episode 42: Schedulers</title>
                  <pubDate>Mon, 15 Jun 2026 12:00:00 GMT</pubDate>
                  <enclosure url="https://systems.example.com/ep42.mp3" length="12345678" type="audio/mpeg"/>
                  <itunes:duration>01:02:03</itunes:duration>
                  <itunes:season>2</itunes:season>
                  <itunes:episode>42</itunes:episode>
                  <content:encoded><![CDATA[<p>Hello <b>world</b>!</p><br/><script>alert(1)</script><p>Line two</p>]]></content:encoded>
                  <podcast:chapters url="https://systems.example.com/ep42.chapters.json" type="application/json+chapters"/>
                  <podcast:transcript url="https://systems.example.com/ep42.vtt" type="text/vtt" language="en"/>
                  <psc:chapters version="1.2">
                    <psc:chapter start="00:00:00.000" title="Intro"/>
                    <psc:chapter start="00:10:00.000" title="Deep Dive"/>
                  </psc:chapters>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        val feed = PodcastXmlParser.parseFeed("https://systems.example.com/feed.xml", rss)
        assertEquals("Systems Cast", feed.title)
        assertEquals("Ada & Grace", feed.author)
        assertEquals("guid-show-1", feed.podcastGuid)
        assertEquals("https://systems.example.com/art.jpg", feed.artworkUrl)
        assertEquals(1, feed.episodes.size)

        val ep = feed.episodes.single()
        assertEquals("ep-42", ep.guid)
        assertEquals(3_723_000L, ep.durationMs)
        assertEquals(2, ep.seasonNumber)
        assertEquals(42, ep.episodeNumber)
        assertEquals("https://systems.example.com/ep42.chapters.json", ep.chaptersUrl)
        assertEquals("text/vtt", ep.transcripts.single().type)
        assertEquals("en", ep.transcripts.single().language)
        assertEquals(2, ep.inlineChapters.size)
        assertEquals("Deep Dive", ep.inlineChapters[1].title)
        assertEquals(600_000L, ep.inlineChapters[1].startMs)
        assertFalse(ep.showNotesText.contains("<script"))
        assertFalse(ep.showNotesText.contains("<b>"))
        assertTrue(ep.showNotesText.contains("Hello world!"))
    }

    @Test
    fun `PodcastXmlParser parses duration formats, JSON chapters, and SRT VTT transcripts`() {
        assertEquals(3_723_000L, PodcastXmlParser.parseDurationMs("01:02:03"))
        assertEquals(754_000L, PodcastXmlParser.parseDurationMs("12:34"))
        assertEquals(95_000L, PodcastXmlParser.parseDurationMs("95"))

        val chapters = PodcastXmlParser.parsePodcasting20ChaptersJson(
            """
            {
              "version": "1.2.0",
              "chapters": [
                { "startTime": 0, "title": "Opening" },
                { "startTime": 120.5, "title": "Topic A", "url": "https://example.com" }
              ]
            }
            """.trimIndent(),
            totalDurationMs = 300_000L
        )
        assertEquals(2, chapters.size)
        assertEquals(120_500L, chapters[0].endMs)
        assertEquals("Topic A", chapters[1].title)
        assertEquals(300_000L, chapters[1].endMs)

        val vtt = """
            WEBVTT

            00:00:01.000 --> 00:00:04.500
            Welcome to the show.

            00:00:05.000 --> 00:00:08.000
            Let's begin.
        """.trimIndent()
        val cues = PodcastXmlParser.parseTranscript(vtt, "text/vtt")
        assertEquals(2, cues.size)
        assertEquals(1_000L, cues[0].startMs)
        assertEquals("Welcome to the show.", cues[0].text)
    }

    @Test
    fun `OpmlCodec imports nested categories with deduplication and exports valid OPML 2_0`() {
        val opml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="2.0">
              <head><title>Exports</title></head>
              <body>
                <outline text="Tech">
                  <outline text="Systems &amp; Code" xmlUrl="https://example.com/sys.xml" htmlUrl="https://example.com"/>
                  <outline text="Duplicate" xmlUrl="https://example.com/sys.xml"/>
                </outline>
                <outline text="Top Level" xmlUrl="https://example.com/top.xml"/>
              </body>
            </opml>
        """.trimIndent()

        val imported = OpmlCodec.parseOpml(opml)
        assertEquals(2, imported.size)
        assertEquals("Tech", imported[0].category)
        assertEquals("Systems & Code", imported[0].title)
        assertEquals("", imported[1].category)

        val exported = OpmlCodec.exportOpml(
            listOf(
                PodcastShowEntity(feedUrl = "https://example.com/sys.xml", title = "Systems & Code", websiteUrl = "https://example.com"),
                PodcastShowEntity(feedUrl = "https://example.com/top.xml", title = "Top Level")
            )
        )
        assertTrue(exported.contains("""<opml version="2.0">"""))
        assertTrue(exported.contains("Systems &amp; Code"))
        val roundTrip = OpmlCodec.parseOpml(exported)
        assertEquals(listOf("https://example.com/sys.xml", "https://example.com/top.xml"), roundTrip.map { it.feedUrl })
    }

    @Test
    fun `PodcastPrunePolicy honors keep forever, immediate, and delay policies`() {
        val nowMs = 100_000_000L
        val played = PodcastEpisodeEntity(
            episodeId = "ep1",
            feedUrl = "https://example.com/feed.xml",
            guid = "ep1",
            title = "Played",
            enclosureUrl = "https://example.com/ep1.mp3",
            isPlayed = true,
            completedAtMs = nowMs - 25L * 3_600_000L,
            localFilePath = "/tmp/ep1.mp3",
            downloadStatus = PodcastEpisodeEntity.STATUS_DOWNLOADED
        )
        assertFalse(PodcastPrunePolicy.shouldPrune(played, pruneAfterHours = 0, nowMs = nowMs))
        assertTrue(PodcastPrunePolicy.shouldPrune(played, pruneAfterHours = -1, nowMs = nowMs))
        assertTrue(PodcastPrunePolicy.shouldPrune(played, pruneAfterHours = 24, nowMs = nowMs))
        assertFalse(PodcastPrunePolicy.shouldPrune(played, pruneAfterHours = 48, nowMs = nowMs))
        assertFalse(PodcastPrunePolicy.shouldPrune(played.copy(isPlayed = false), pruneAfterHours = -1, nowMs = nowMs))
    }

    @Test
    fun `GpodderJsonCodec builds REST v2 and Nextcloud URLs and parses deltas`() {
        val v2Config = RemoteServiceConfig(
            serviceId = RemoteServiceId.GPODDER,
            isEnabled = true,
            username = "josh",
            podcastSyncProvider = GpodderJsonCodec.PROVIDER_GPODDER_V2,
            gpodderDeviceId = "phone-1"
        )
        assertEquals(
            "https://gpo.example.com/api/2/subscriptions/josh/phone-1.json?since=100",
            GpodderJsonCodec.buildSubscriptionsUrl("https://gpo.example.com/", v2Config, 100L)
        )
        assertEquals(
            "https://gpo.example.com/api/2/episodes/josh.json?since=55",
            GpodderJsonCodec.buildEpisodeActionsUrl("https://gpo.example.com", v2Config, 55L)
        )

        val ncConfig = v2Config.copy(podcastSyncProvider = GpodderJsonCodec.PROVIDER_NEXTCLOUD)
        assertEquals(
            "https://nc.example.com/index.php/apps/gpoddersync/subscriptions?since=100",
            GpodderJsonCodec.buildSubscriptionsUrl("https://nc.example.com/remote.php/dav", ncConfig, 100L)
        )
        assertEquals(
            "https://nc.example.com/index.php/apps/gpoddersync/episode_action/create",
            GpodderJsonCodec.buildEpisodeActionCreateUrl("https://nc.example.com", ncConfig)
        )

        val subDelta = GpodderJsonCodec.parseSubscriptionDelta(
            """{ "add": ["https://a.xml"], "remove": ["https://b.xml"], "timestamp": 1700000200 }"""
        )
        assertEquals(listOf("https://a.xml"), subDelta.add)
        assertEquals(listOf("https://b.xml"), subDelta.remove)
        assertEquals(1_700_000_200L, subDelta.timestamp)

        val epDelta = GpodderJsonCodec.parseEpisodeDelta(
            """{ "actions": [ { "podcast": "https://a.xml", "episode": "https://a.xml/1.mp3", "action": "play", "position": 120, "total": 600, "timestamp": "2026-06-15T12:00:00Z" } ], "timestamp": 1700000300 }"""
        )
        assertEquals(1, epDelta.actions.size)
        assertEquals(120, epDelta.actions.single().positionSec)

        val actionsJson = GpodderJsonCodec.buildEpisodeActionsJson(
            listOf(
                PodcastPendingSyncActionEntity(
                    actionKind = PodcastPendingSyncActionEntity.KIND_PLAY,
                    feedUrl = "https://a.xml",
                    episodeUrl = "https://a.xml/1.mp3",
                    startedSec = 0,
                    positionSec = 180,
                    totalSec = 600,
                    timestampEpochSec = 1_700_000_400L
                )
            )
        )
        assertTrue(actionsJson.contains(""""action":"play""""))
        assertTrue(actionsJson.contains(""""position":180"""))
    }
}
