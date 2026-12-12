package com.danielsapps.suite1337.core.di

import android.net.Uri
import com.danielsapps.suite1337.testing.StressSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The hand-off slots are set from the UI thread and consumed while a route composes. "Consume" must be an atomic
 * get-and-clear: with a plain read-then-write two consumers could both receive the same pending selection and open
 * two editors / queue the same photos twice.
 */
class GallerySelectionHolderStressTest {

    // Each list is a distinct instance (empty on purpose: the holder never inspects elements, so no Android Uri is needed).
    private fun marker(): List<Uri> = ArrayList()

    @Test
    fun `scanner hand-off is delivered to at most one consumer`() {
        repeat(200) {
            val holder = GallerySelectionHolder()
            val payload = marker()
            holder.setPendingScannerUris(payload)
            val received = Collections.synchronizedList(ArrayList<List<Uri>>())
            StressSupport.runOnThreads { _ ->
                val got = holder.consumePendingScannerUris()
                if (got === payload) received += got
            }
            assertEquals("hand-off must be consumed exactly once", 1, received.size)
            assertTrue("slot must be empty after consumption", holder.consumePendingScannerUris().isEmpty())
        }
    }

    @Test
    fun `batch selection hand-off is delivered to at most one consumer`() {
        repeat(200) {
            val holder = GallerySelectionHolder()
            val payload = marker()
            holder.setPendingUris(payload)
            val winners = AtomicInteger(0)
            StressSupport.runOnThreads { _ ->
                if (holder.consumePendingUris() === payload) winners.incrementAndGet()
            }
            assertEquals(1, winners.get())
        }
    }

    @Test
    fun `concurrent set and consume never duplicates a payload`() {
        val holder = GallerySelectionHolder()
        val consumedTwice = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap<List<Uri>, Boolean>()))
        val seen = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap<List<Uri>, Boolean>()))
        StressSupport.runOnThreads { _ ->
            repeat(5_000) {
                holder.setPendingScannerUris(marker())
                val got = holder.consumePendingScannerUris()
                if (got.javaClass.name != "kotlin.collections.EmptyList" && !seen.add(got)) consumedTwice += got
            }
        }
        assertTrue("a pending selection was handed to two consumers", consumedTwice.isEmpty())
    }

    @Test
    fun `scanner and batch slots are independent`() {
        val holder = GallerySelectionHolder()
        val batch = marker()
        val scan = marker()
        holder.setPendingUris(batch)
        holder.setPendingScannerUris(scan)
        assertTrue(holder.consumePendingScannerUris() === scan)
        assertTrue(holder.consumePendingUris() === batch)
    }
}
