package com.danielsapps.suite1337.core.remote.audiobookshelf

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfigCodec
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.AudiobookshelfPendingSyncEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookshelfReconciliationAndCodecTest {

    @Test
    fun `reconcileProgress applies newer remote progress and never lets stale offline queue clobber it`() {
        val local = PlaybackProgressEntity(
            mediaUri = "abs://audio/book-1",
            bucketId = "abs:book-1",
            title = "Dune",
            positionMs = 120_000L,
            durationMs = 3_600_000L,
            playbackSpeed = 1.35f,
            isAudiobookMode = true,
            updatedAtMs = 10_000L
        )
        val stalePending = AudiobookshelfPendingSyncEntity(
            id = 1L,
            serverId = "default",
            itemId = "book-1",
            sessionId = "sess-old",
            actionType = AudiobookshelfPendingSyncEntity.ACTION_PROGRESS,
            currentTimeMs = 150_000L,
            durationMs = 3_600_000L,
            timeListenedMs = 30_000L,
            isFinished = false,
            clientUpdatedAtMs = 20_000L
        )
        val newerRemote = AudiobookshelfMediaProgress(
            libraryItemId = "book-1",
            currentTimeMs = 950_000L,
            durationMs = 3_600_000L,
            progressFraction = 950_000f / 3_600_000f,
            isFinished = false,
            lastUpdateMs = 50_000L
        )

        val decision = AudiobookshelfProgressReconciler.reconcileProgress(
            localProgress = local,
            pendingSync = stalePending,
            remoteProgress = newerRemote
        )

        assertTrue(decision is AbsProgressReconcileDecision.ApplyRemoteToLocal)
        val apply = decision as AbsProgressReconcileDecision.ApplyRemoteToLocal
        assertEquals(950_000L, apply.positionMs)
        assertEquals(1.35f, apply.preservedSpeed, 0.001f)
        assertFalse(apply.isFinished)
        assertEquals(50_000L, apply.remoteUpdatedAtMs)
    }

    @Test
    fun `reconcileProgress pushes newer offline local session to remote`() {
        val local = PlaybackProgressEntity(
            mediaUri = "abs://audio/book-2",
            bucketId = "abs:book-2",
            title = "Hyperion",
            positionMs = 400_000L,
            durationMs = 2_000_000L,
            playbackSpeed = 1.25f,
            isAudiobookMode = true,
            updatedAtMs = 60_000L
        )
        val pending = AudiobookshelfPendingSyncEntity(
            id = 2L,
            serverId = "default",
            itemId = "book-2",
            sessionId = "sess-new",
            actionType = AudiobookshelfPendingSyncEntity.ACTION_PROGRESS,
            currentTimeMs = 640_000L,
            durationMs = 2_000_000L,
            timeListenedMs = 240_000L,
            isFinished = false,
            clientUpdatedAtMs = 90_000L
        )
        val olderRemote = AudiobookshelfMediaProgress(
            libraryItemId = "book-2",
            currentTimeMs = 300_000L,
            durationMs = 2_000_000L,
            progressFraction = 0.15f,
            isFinished = false,
            lastUpdateMs = 40_000L
        )

        val decision = AudiobookshelfProgressReconciler.reconcileProgress(
            localProgress = local,
            pendingSync = pending,
            remoteProgress = olderRemote
        )

        assertTrue(decision is AbsProgressReconcileDecision.PushLocalToRemote)
        val push = decision as AbsProgressReconcileDecision.PushLocalToRemote
        assertEquals(640_000L, push.positionMs)
        assertEquals(240_000L, push.timeListenedMs)
        assertEquals("sess-new", push.sessionId)
        assertEquals(90_000L, push.clientUpdatedAtMs)
    }

    @Test
    fun `multi-file track offset resolution maps cleanly back and forth`() {
        val tracks = listOf(
            AudiobookshelfAudioTrack(
                index = 0,
                title = "Part 1",
                contentUrl = "/api/items/b1/file/1",
                fileIno = "1",
                startOffsetMs = 0L,
                durationMs = 600_000L,
                ext = "mp3"
            ),
            AudiobookshelfAudioTrack(
                index = 1,
                title = "Part 2",
                contentUrl = "/api/items/b1/file/2",
                fileIno = "2",
                startOffsetMs = 600_000L,
                durationMs = 900_000L,
                ext = "mp3"
            )
        )

        val resolved = AudiobookshelfProgressReconciler.resolveTrackAndOffsetMs(tracks, 750_000L)
        assertEquals(1, resolved.trackIndex)
        assertEquals(150_000L, resolved.offsetWithinTrackMs)

        val globalBack = AudiobookshelfProgressReconciler.computeBookGlobalPositionMs(
            tracks = tracks,
            trackIndex = resolved.trackIndex,
            positionWithinTrackMs = resolved.offsetWithinTrackMs
        )
        assertEquals(750_000L, globalBack)
    }

    @Test
    fun `reconcileBookmarks merges server additions and honors pending local deletes and upserts`() {
        val local = listOf(
            AudiobookBookmarkEntity(id = 1L, mediaUri = "abs://audio/b1", positionMs = 30_000L, label = "Keep"),
            AudiobookBookmarkEntity(id = 2L, mediaUri = "abs://audio/b1", positionMs = 120_000L, label = "LocalNew")
        )
        val remote = listOf(
            AudiobookshelfServerBookmark(libraryItemId = "b1", timeSec = 30.0, title = "Keep"),
            AudiobookshelfServerBookmark(libraryItemId = "b1", timeSec = 60.0, title = "DeleteMe"),
            AudiobookshelfServerBookmark(libraryItemId = "b1", timeSec = 240.0, title = "RemoteNew")
        )
        val pending = listOf(
            AudiobookshelfPendingSyncEntity(
                id = 10L,
                serverId = "default",
                itemId = "b1",
                actionType = AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE,
                bookmarkTimeSec = 60.0
            ),
            AudiobookshelfPendingSyncEntity(
                id = 11L,
                serverId = "default",
                itemId = "b1",
                actionType = AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT,
                bookmarkTimeSec = 120.0,
                bookmarkTitle = "LocalNew"
            )
        )

        val plan = AudiobookshelfProgressReconciler.reconcileBookmarks("b1", local, remote, pending)
        assertEquals(listOf("RemoteNew"), plan.toAddLocal.map { it.title })
        assertEquals(listOf(60.0), plan.toPushDeleteRemoteTimesSec)
        assertEquals(listOf("LocalNew"), plan.toPushUpsertRemote.map { it.title })
    }

    @Test
    fun `AudiobookshelfJsonCodec parses login, libraries, narrator, series sequence, chapters, and bookmarks`() {
        val loginJson = """
            {
              "user": { "id": "u-1", "username": "reader", "token": "abs-tok-123" },
              "userDefaultLibraryId": "lib-books"
            }
        """.trimIndent()
        val session = AudiobookshelfJsonCodec.parseLoginSession(loginJson)
        assertNotNull(session)
        assertEquals("abs-tok-123", session!!.token)
        assertEquals("reader", session.username)
        assertEquals("lib-books", session.defaultLibraryId)

        val libsJson = """{ "libraries": [ { "id": "lib-books", "name": "Audiobooks", "mediaType": "book" } ] }"""
        val libs = AudiobookshelfJsonCodec.parseLibraries(libsJson)
        assertEquals(1, libs.size)
        assertEquals("Audiobooks", libs.first().name)

        val itemJson = """
            {
              "id": "li-42",
              "libraryId": "lib-books",
              "media": {
                "metadata": {
                  "title": "Project Hail Mary",
                  "subtitle": "A Novel",
                  "authorName": "Andy Weir",
                  "narratorName": "Ray Porter",
                  "seriesName": "Standalone #1"
                },
                "duration": 58000.0,
                "chapters": [
                  { "id": 0, "start": 0.0, "end": 1800.0, "title": "Chapter 1" }
                ],
                "tracks": [
                  { "index": 0, "title": "Book.m4b", "contentUrl": "/api/items/li-42/file/99", "startOffset": 0.0, "duration": 58000.0, "ext": "m4b", "metadata": { "size": 500000000 } }
                ]
              },
              "userMediaProgress": {
                "libraryItemId": "li-42",
                "currentTime": 1200.0,
                "duration": 58000.0,
                "progress": 0.02,
                "isFinished": false,
                "lastUpdate": 1700000000000
              }
            }
        """.trimIndent()
        val book = AudiobookshelfJsonCodec.parseSingleBookItem(itemJson)
        assertNotNull(book)
        assertEquals("Project Hail Mary", book!!.title)
        assertEquals("Ray Porter", book.narratorName)
        assertEquals("Standalone", book.seriesName)
        assertEquals("1", book.seriesSequence)
        assertEquals(1, book.chapters.size)
        assertEquals("Chapter 1", book.chapters.first().title)
        assertEquals(1, book.tracks.size)
        assertEquals(1_200_000L, book.progress?.currentTimeMs)

        val meJson = """
            {
              "id": "u-1",
              "username": "reader",
              "mediaProgress": [
                { "libraryItemId": "li-42", "currentTime": 1250.5, "duration": 58000.0, "progress": 0.021, "isFinished": false, "lastUpdate": 1700000010000 }
              ],
              "bookmarks": [
                { "libraryItemId": "li-42", "time": 600.0, "title": "Airlock" }
              ]
            }
        """.trimIndent()
        val me = AudiobookshelfJsonCodec.parseMeSnapshot(meJson)
        assertNotNull(me)
        assertEquals(1_250_500L, me!!.progressByItemId["li-42"]?.currentTimeMs)
        assertEquals("Airlock", me.bookmarksByItemId["li-42"]?.single()?.title)
    }

    @Test
    fun `RemoteServiceConfigCodec round-trips Audiobookshelf, gPodder, and ListenBrainz fields`() {
        val abs = RemoteServiceConfig(
            serviceId = RemoteServiceId.AUDIOBOOKSHELF,
            isEnabled = true,
            tier1LocalUrl = "http://192.168.1.25:13378",
            tier2HostedUrl = "https://books.example.com",
            apiKeyOrToken = "abs-token",
            username = "reader",
            absDefaultLibraryId = "lib-books"
        )
        val gpo = RemoteServiceConfig(
            serviceId = RemoteServiceId.GPODDER,
            isEnabled = true,
            tier2HostedUrl = "https://cloud.example.com",
            username = "alice",
            password = "app-password",
            podcastSyncProvider = "NEXTCLOUD_GPODDERSYNC",
            gpodderDeviceId = "pixel-1337"
        )
        val lb = RemoteServiceConfig(
            serviceId = RemoteServiceId.LISTENBRAINZ,
            isEnabled = true,
            apiKeyOrToken = "lb-user-token",
            username = "musicfan",
            listenBrainzBackend = "MALOJA"
        )

        val absDecoded = RemoteServiceConfigCodec.deserialize(
            RemoteServiceId.AUDIOBOOKSHELF,
            RemoteServiceConfigCodec.serialize(abs)
        )
        val gpoDecoded = RemoteServiceConfigCodec.deserialize(
            RemoteServiceId.GPODDER,
            RemoteServiceConfigCodec.serialize(gpo)
        )
        val lbDecoded = RemoteServiceConfigCodec.deserialize(
            RemoteServiceId.LISTENBRAINZ,
            RemoteServiceConfigCodec.serialize(lb)
        )

        assertEquals("lib-books", absDecoded?.absDefaultLibraryId)
        assertEquals("NEXTCLOUD_GPODDERSYNC", gpoDecoded?.podcastSyncProvider)
        assertEquals("pixel-1337", gpoDecoded?.gpodderDeviceId)
        assertEquals("MALOJA", lbDecoded?.listenBrainzBackend)
    }
}
