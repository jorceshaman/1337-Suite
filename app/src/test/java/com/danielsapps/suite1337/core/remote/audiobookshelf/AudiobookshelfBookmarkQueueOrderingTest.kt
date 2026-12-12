package com.danielsapps.suite1337.core.remote.audiobookshelf

import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.AudiobookshelfPendingSyncEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The offline queue can contain several ops for the same bookmark. Flushing them must honour their order, otherwise a
 * bookmark the user deleted offline is re-created on the server (or one they re-added is wiped).
 */
class AudiobookshelfBookmarkQueueOrderingTest {

    private fun op(action: String, sec: Double, at: Long) = AudiobookshelfPendingSyncEntity(
        serverId = "srv",
        itemId = "item",
        actionType = action,
        bookmarkTimeSec = sec,
        bookmarkTitle = "bm@$sec",
        clientUpdatedAtMs = at
    )

    private fun local(id: Long, sec: Double) = AudiobookBookmarkEntity(
        id = id, mediaUri = "abs://item", positionMs = (sec * 1000).toLong(), label = "L"
    )

    private fun remote(sec: Double) = AudiobookshelfServerBookmark("item", sec, "R")

    private fun plan(
        local: List<AudiobookBookmarkEntity> = emptyList(),
        remote: List<AudiobookshelfServerBookmark> = emptyList(),
        ops: List<AudiobookshelfPendingSyncEntity>
    ) = AudiobookshelfProgressReconciler.reconcileBookmarks("item", local, remote, ops)

    @Test
    fun `add then delete offline pushes nothing and does not resurrect the bookmark`() {
        val p = plan(ops = listOf(
            op(AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT, 120.0, at = 1_000),
            op(AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE, 120.0, at = 2_000)
        ))
        assertTrue("deleted bookmark must not be pushed", p.toPushUpsertRemote.isEmpty())
    }

    @Test
    fun `delete then re-add offline keeps the new bookmark locally and pushes it`() {
        val p = plan(
            local = listOf(local(7, 120.0)),
            ops = listOf(
                op(AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE, 120.0, at = 1_000),
                op(AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT, 120.0, at = 2_000)
            )
        )
        assertTrue("the re-added local bookmark must not be deleted", p.toDeleteLocalIds.isEmpty())
        assertEquals(1, p.toPushUpsertRemote.size)
    }

    @Test
    fun `a plain pending delete still removes the local copy and the remote one`() {
        val p = plan(
            local = listOf(local(3, 60.0)),
            remote = listOf(remote(60.2)),
            ops = listOf(op(AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE, 60.0, at = 5_000))
        )
        assertEquals(listOf(3L), p.toDeleteLocalIds)
        assertEquals(listOf(60.0), p.toPushDeleteRemoteTimesSec)
        assertTrue("a locally deleted bookmark must not be pulled back", p.toAddLocal.isEmpty())
    }

    @Test
    fun `a plain pending add is pushed when the server does not have it`() {
        val p = plan(ops = listOf(op(AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT, 33.0, at = 1)))
        assertEquals(1, p.toPushUpsertRemote.size)
    }

    @Test
    fun `different buckets do not interfere with each other`() {
        val p = plan(ops = listOf(
            op(AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT, 10.0, at = 1_000),
            op(AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE, 500.0, at = 2_000)
        ))
        assertEquals(1, p.toPushUpsertRemote.size)
        assertEquals(10.0, p.toPushUpsertRemote.single().timeSec, 0.0)
    }
}
