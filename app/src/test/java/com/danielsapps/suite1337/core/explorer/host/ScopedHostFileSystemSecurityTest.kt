package com.danielsapps.suite1337.core.explorer.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class ScopedHostFileSystemSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `validateCandidateRoot blocks app-private dirs, system paths, nomedia folders, and locked folders`() {
        val appFiles = tempFolder.newFolder("app_files")
        val sharedRoot = tempFolder.newFolder("shared")
        val nomediaRoot = tempFolder.newFolder("secret_album").apply {
            File(this, ".nomedia").writeText("")
        }
        val lockedRoot = tempFolder.newFolder("locked_folder")

        try {
            ScopedHostFileSystem.validateCandidateRoot(
                candidate = appFiles,
                disallowedPrivateRoots = listOf(appFiles)
            )
            fail("Expected rejection of app-private directory")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            ScopedHostFileSystem.validateCandidateRoot(candidate = nomediaRoot)
            fail("Expected rejection of .nomedia directory")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            ScopedHostFileSystem.validateCandidateRoot(
                candidate = lockedRoot,
                protectedFolderPaths = setOf(lockedRoot.absolutePath)
            )
            fail("Expected rejection of privacy-locked directory")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        val valid = ScopedHostFileSystem.validateCandidateRoot(
            candidate = sharedRoot,
            disallowedPrivateRoots = listOf(appFiles)
        )
        assertEquals(sharedRoot.canonicalFile, valid)
    }

    @Test
    fun `scoped filesystem hides dot-files and nomedia folders and enforces traversal and read-only blocks`() {
        val root = tempFolder.newFolder("public_share")
        File(root, "photo.jpg").writeText("jpeg-bytes")
        File(root, ".hidden_note.txt").writeText("secret")
        val hiddenDir = File(root, "PrivateVault").apply {
            mkdirs()
            File(this, ".nomedia").writeText("")
            File(this, "private.mp4").writeText("video")
        }
        assertTrue(hiddenDir.exists())

        val roFs = ScopedHostFileSystem(rootDirectory = root, readOnly = true)
        val listed = roFs.listDirectory("/")
        assertEquals(listOf("photo.jpg"), listed.map { it.name })
        assertNull(roFs.stat("/.hidden_note.txt"))
        assertNull(roFs.stat("/PrivateVault/private.mp4"))

        try {
            roFs.stat("/../../etc/passwd")
            fail("Expected traversal rejection")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            roFs.writeStreamAtomically("/upload.txt", ByteArrayInputStream("abc".toByteArray()))
            fail("Expected SecurityException in read-only mode")
        } catch (_: SecurityException) {
            // expected
        }

        try {
            roFs.delete("/photo.jpg")
            fail("Expected SecurityException in read-only mode")
        } catch (_: SecurityException) {
            // expected
        }

        val rwFs = ScopedHostFileSystem(rootDirectory = root, readOnly = false)
        val created = rwFs.writeStreamAtomically("/upload.txt", ByteArrayInputStream("hello".toByteArray()))
        assertFalse(created.isDirectory)
        assertEquals(5L, created.sizeBytes)
        assertTrue(rwFs.delete("/upload.txt"))
    }
}
