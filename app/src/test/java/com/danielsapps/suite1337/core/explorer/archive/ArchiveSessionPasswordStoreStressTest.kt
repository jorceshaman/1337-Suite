package com.danielsapps.suite1337.core.explorer.archive

import com.danielsapps.suite1337.testing.StressSupport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ArchiveSessionPasswordStoreStressTest {

    private val secret = "correct horse battery staple".toCharArray()

    /**
     * `removePassword` wipes the stored array in place. A concurrent `getPassword` used to copy the array while it was
     * being zeroed and returned a half-wiped password, which surfaced as a bogus "wrong password" error. Every copy
     * handed out must be either the complete password or nothing.
     */
    @Test
    fun `getPassword never returns a torn or partially wiped password`() {
        val store = ArchiveSessionPasswordStore()
        val torn = AtomicInteger(0)
        val observed = AtomicInteger(0)

        StressSupport.runOnThreads { worker ->
            repeat(20_000) {
                when (worker % 4) {
                    0 -> store.putPassword("k", secret)
                    1 -> store.removePassword("k")
                    else -> {
                        val copy = store.getPassword("k")
                        if (copy != null) {
                            observed.incrementAndGet()
                            if (!copy.contentEquals(secret)) torn.incrementAndGet()
                        }
                    }
                }
            }
        }
        assertTrue("readers never saw the password, test did not exercise the race", observed.get() > 0)
        assertTrue("${torn.get()} reads returned a corrupted password", torn.get() == 0)
    }

    @Test
    fun `clear wipes every stored password and callers keep independent copies`() {
        val store = ArchiveSessionPasswordStore()
        store.putPassword("a", secret)
        val copy = store.getPassword("a")!!
        assertArrayEquals(secret, copy)

        store.clear()
        assertNull(store.getPassword("a"))
        // The earlier copy belongs to the caller and must not have been wiped by clear().
        assertArrayEquals(secret, copy)
    }
}
