package com.danielsapps.suite1337.core.explorer.host.webdrop

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebDropTokenAndPathGuardTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun sessionTokenValidatesPinTtlAndRevocation() {
        val t0 = 1_700_000_000_000L
        val token = WebDropTokenAndPathGuard.generateSessionToken(requirePin = true, ttlMs = 120_000L, nowMs = t0)
        assertNotNull(token.pinCode)
        assertEquals(6, token.pinCode!!.length)

        assertTrue(token.isValid(token.tokenUuid, token.pinCode, nowMs = t0 + 1_000L))
        assertFalse(token.isValid("wrong-token", token.pinCode, nowMs = t0 + 1_000L))
        assertFalse(token.isValid(token.tokenUuid, "000000".takeIf { it != token.pinCode } ?: "999999", nowMs = t0 + 1_000L))
        assertFalse(token.isValid(token.tokenUuid, null, nowMs = t0 + 1_000L))
        assertFalse("Expired token must be rejected", token.isValid(token.tokenUuid, token.pinCode, nowMs = t0 + 120_001L))

        token.revoke()
        assertFalse("Revoked token must be rejected", token.isValid(token.tokenUuid, token.pinCode, nowMs = t0 + 1_000L))
    }

    @Test
    fun sanitizeUploadFileNameBlocksTraversalControlCharsHiddenAndReservedNames() {
        assertNull(WebDropTokenAndPathGuard.sanitizeUploadFileName(""))
        assertNull(WebDropTokenAndPathGuard.sanitizeUploadFileName("../secret.txt"))
        assertNull(WebDropTokenAndPathGuard.sanitizeUploadFileName("sub\\..\\evil.apk"))
        assertNull(WebDropTokenAndPathGuard.sanitizeUploadFileName(".."))
        assertNull(WebDropTokenAndPathGuard.sanitizeUploadFileName("."))
        assertNull(WebDropTokenAndPathGuard.sanitizeUploadFileName(".bashrc"))
        assertNull(WebDropTokenAndPathGuard.sanitizeUploadFileName("bad\u0000name.jpg"))
        assertNull(WebDropTokenAndPathGuard.sanitizeUploadFileName("line\nbreak.jpg"))

        assertEquals("photo.jpg", WebDropTokenAndPathGuard.sanitizeUploadFileName("folder/nested/photo.jpg"))
        assertEquals("_CON.txt", WebDropTokenAndPathGuard.sanitizeUploadFileName("CON.txt"))
        assertEquals("a_b_c.png", WebDropTokenAndPathGuard.sanitizeUploadFileName("a:b*c.png"))
    }

    @Test
    fun resolveCollisionFreeFileAndSpaceGuard() {
        val dir = tempDir.newFolder("drop")
        val first = WebDropTokenAndPathGuard.resolveCollisionFreeFile(dir, "report.pdf")
        assertEquals("report.pdf", first.name)
        assertTrue(first.createNewFile())
        val second = WebDropTokenAndPathGuard.resolveCollisionFreeFile(dir, "report.pdf")
        assertEquals("report (2).pdf", second.name)
        assertEquals(dir.canonicalPath, File(second.parent!!).canonicalPath)

        val reserve = WebDropTokenAndPathGuard.MIN_FREE_RESERVE_BYTES
        assertFalse(WebDropTokenAndPathGuard.checkAvailableSpace(availableBytes = reserve - 1L, contentLengthBytes = 100L))
        assertFalse(WebDropTokenAndPathGuard.checkAvailableSpace(availableBytes = reserve + 50L, contentLengthBytes = 100L))
        assertTrue(WebDropTokenAndPathGuard.checkAvailableSpace(availableBytes = reserve + 1_024L, contentLengthBytes = 1_024L))
    }
}
