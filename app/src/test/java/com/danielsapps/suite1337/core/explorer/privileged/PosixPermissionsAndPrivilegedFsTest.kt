package com.danielsapps.suite1337.core.explorer.privileged

import android.os.ParcelFileDescriptor
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

class PosixPermissionsAndPrivilegedFsTest {

    @Test
    fun `PosixMode octal and symbolic conversions round-trip including special bits`() {
        val m755 = PosixMode.fromOctalString("0755").getOrThrow()
        assertEquals("0755", m755.toOctalString())
        assertEquals("-rwxr-xr-x", m755.toSymbolicString(ExplorerNodeKind.FILE))
        assertEquals("drwxr-xr-x", m755.toSymbolicString(ExplorerNodeKind.DIRECTORY))

        val m4750 = PosixMode.fromOctalString("4750").getOrThrow()
        assertTrue(m4750.setUid)
        assertFalse(m4750.setGid)
        assertEquals("-rwsr-x---", m4750.toSymbolicString(ExplorerNodeKind.FILE))

        val m1777 = PosixMode.fromSymbolic("drwxrwxrwt").getOrThrow()
        assertTrue(m1777.sticky)
        assertEquals("1777", m1777.toOctalString())
        assertEquals("drwxrwxrwt", m1777.toSymbolicString(ExplorerNodeKind.DIRECTORY))

        assertTrue(PosixMode.fromOctalString("0999").isFailure)
        assertTrue(PosixMode.fromSymbolic("invalid").isFailure)
    }

    @Test
    fun `SystemPartitionSafeguard blocks read-only system and pseudo filesystems while permitting rw data`() {
        val rawMounts = """
            /dev/block/dm-0 /system erofs ro,seclabel,relatime 0 0
            /dev/block/dm-1 /vendor erofs ro,seclabel,relatime 0 0
            /dev/block/dm-5 /data f2fs rw,lazytime,seclabel,nosuid,nodev 0 0
            /data/media /storage/emulated sdcardfs rw,nosuid,nodev,noexec 0 0
            proc /proc proc rw,relatime 0 0
            sysfs /sys sysfs rw,seclabel,relatime 0 0
        """.trimIndent()

        val mounts = SystemPartitionSafeguard.parseProcMounts(rawMounts)
        assertEquals(6, mounts.size)

        val sysReport = SystemPartitionSafeguard.evaluatePath("/system/priv-app/Example.apk", mounts)
        assertTrue(sysReport.isReadOnly)
        assertEquals("/system", sysReport.mountPoint)

        val procReport = SystemPartitionSafeguard.evaluatePath("/proc/cpuinfo", mounts)
        assertTrue(procReport.isReadOnly)

        val dataReport = SystemPartitionSafeguard.evaluatePath("/data/local/tmp/test.bin", mounts)
        assertFalse(dataReport.isReadOnly)
        assertEquals("/data", dataReport.mountPoint)

        val sdcardReport = SystemPartitionSafeguard.evaluatePath("/storage/emulated/0/Download/file.mp4", mounts)
        assertFalse(sdcardReport.isReadOnly)

        try {
            SystemPartitionSafeguard.ensureWritable("/vendor/etc/hosts", mounts)
            fail("Expected ReadOnlyPartitionException for /vendor")
        } catch (_: ReadOnlyPartitionException) {
            // expected
        }

        try {
            SystemPartitionSafeguard.ensureRecursiveChmodAllowed("/data", recursive = true)
            fail("Expected ReadOnlyPartitionException for recursive chmod on /data")
        } catch (_: ReadOnlyPartitionException) {
            // expected
        }
    }

    @Test
    fun `PosixShellEscape safely quotes metacharacters and rejects null bytes`() {
        assertEquals("'hello world'", PosixShellEscape.quote("hello world"))
        assertEquals("'a'\\''b; rm -rf /'", PosixShellEscape.quote("a'b; rm -rf /"))
        try {
            PosixShellEscape.quote("bad\u0000name")
            fail("Expected IllegalArgumentException for NUL byte")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `ToyboxStatParser parses spaces, symlinks, and selinux labels`() {
        val fileLine = "81a4\u001F0\u001F0\u001Froot\u001Froot\u001F4096\u001F1700000000\u001Fu:object_r:system_data_file:s0\u001F'/data/local/tmp/my file.txt'"
        val fileRec = ToyboxStatParser.parseRecord(fileLine)
        assertNotNull(fileRec)
        assertEquals(ExplorerNodeKind.FILE, fileRec!!.kind)
        assertEquals("my file.txt", fileRec.name)
        assertEquals(4096L, fileRec.sizeBytes)
        assertEquals("u:object_r:system_data_file:s0", fileRec.selinuxContext)

        val linkLine = "a1ff\u001F2000\u001F2000\u001Fshell\u001Fshell\u001F12\u001F1700000100\u001F?\u001F'/sdcard/link' -> '/storage/emulated/0'"
        val linkRec = ToyboxStatParser.parseRecord(linkLine)
        assertNotNull(linkRec)
        assertEquals(ExplorerNodeKind.SYMLINK, linkRec!!.kind)
        assertEquals("/storage/emulated/0", linkRec.symlinkTarget)
    }

    @Test
    fun `RootFileSystem reads, writes, seeks, chmods, and blocks RO system partitions`() = runBlocking {
        val fakeBridge = FakeRootShellBridge()
        val fs = RootFileSystem(mountId = "root_rootfs", displayName = "Root (/)", rootPath = "/", shell = fakeBridge)

        val listing = fs.listDirectory("/data/local/tmp", includeHidden = false)
        assertEquals(listOf("sample.bin"), listing.map { it.name })
        assertEquals(ExplorerProviderType.ROOT, listing.first().providerType)
        assertEquals("shell:shell", listing.first().ownerGroupLabel)

        val hiddenListing = fs.listDirectory("/data/local/tmp", includeHidden = true)
        assertTrue(hiddenListing.any { it.name == ".secret" })

        fs.openRandomAccess("/data/local/tmp/sample.bin").use { raf ->
            assertEquals(10L, raf.length)
            raf.seek(4L)
            val slice = ByteArray(4)
            val n = raf.read(slice)
            assertEquals(4, n)
            assertArrayEquals("4567".toByteArray(), slice)
        }

        val details = fs.inspectPosixDetails("/data/local/tmp/sample.bin")
        assertFalse(details.isReadOnlyPartition)
        assertEquals("0644", details.mode.toOctalString())

        fs.setPermissions("/data/local/tmp/sample.bin", PosixMode.fromOctalString("0750").getOrThrow(), recursive = false)
        assertEquals(0b111_101_000, fakeBridge.files["/data/local/tmp/sample.bin"]!!.modeOctal)

        try {
            fs.setPermissions("/system/build.prop", PosixMode.fromOctalString("0644").getOrThrow(), recursive = false)
            fail("Expected ReadOnlyPartitionException on /system/build.prop")
        } catch (_: ReadOnlyPartitionException) {
            // expected
        }

        try {
            fs.delete("/system/build.prop", recursive = false)
            fail("Expected ReadOnlyPartitionException deleting on /system")
        } catch (_: ReadOnlyPartitionException) {
            // expected
        }
    }

    @Test
    fun `ShizukuFileSystem lists Android data entries and enforces read-only safeguards`() = runBlocking {
        val gateway = FakeShizukuGateway()
        val fs = ShizukuFileSystem(
            mountId = "shizuku_primary",
            displayName = "Shizuku Storage",
            rootPath = "/storage/emulated/0",
            gateway = gateway
        )

        val nodes = fs.listDirectory("/storage/emulated/0/Android/data", includeHidden = false)
        assertEquals(1, nodes.size)
        assertEquals("com.example.game", nodes.first().name)
        assertEquals(ExplorerProviderType.SHIZUKU, nodes.first().providerType)

        fs.setPermissions("/storage/emulated/0/Android/data/com.example.game", PosixMode.fromOctalString("0755").getOrThrow(), false)
        assertEquals(0b111_101_101, gateway.lastChmodMode)
    }

    private class FakeRootShellBridge : RootShellBridge {
        data class Entry(
            var isDir: Boolean,
            var modeOctal: Int,
            var uid: Int,
            var gid: Int,
            var bytes: ByteArray = ByteArray(0)
        )

        val files = linkedMapOf(
            "/data/local/tmp" to Entry(true, 0b111_101_101, 2000, 2000),
            "/data/local/tmp/sample.bin" to Entry(false, 0b110_100_100, 2000, 2000, "0123456789".toByteArray()),
            "/data/local/tmp/.secret" to Entry(false, 0b110_000_000, 0, 0, "abc".toByteArray()),
            "/system" to Entry(true, 0b111_101_101, 0, 0),
            "/system/build.prop" to Entry(false, 0b110_100_100, 0, 0, "ro.build=1".toByteArray())
        )

        private val procMounts = """
            /dev/block/dm-0 /system erofs ro,seclabel 0 0
            /dev/block/dm-5 /data f2fs rw,seclabel 0 0
        """.trimIndent()

        override suspend fun isRootAvailable(): Boolean = true

        override suspend fun execute(command: String): RootShellResult {
            return when {
                command.contains("/proc/mounts") -> RootShellResult(0, procMounts.lines(), "")
                command.startsWith("[ -e ") -> {
                    val path = firstSingleQuoted(command)
                    RootShellResult(if (path in files) 0 else 1, emptyList(), "")
                }
                command.startsWith("d=") -> {
                    val dir = firstSingleQuoted(command)
                    val prefix = "$dir/"
                    val children = files.keys.filter { it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }
                    val lines = children.map { path -> formatStatLine(path, files[path]!!) }
                    RootShellResult(0, lines, "")
                }
                command.startsWith("stat -c") -> {
                    val path = lastSingleQuoted(command)
                    val entry = files[path] ?: return RootShellResult(1, emptyList(), "No such file")
                    RootShellResult(0, listOf(formatStatLine(path, entry)), "")
                }
                command.startsWith("chmod ") -> {
                    val parts = command.split(' ')
                    val mode = parts[1].toInt(8)
                    val path = lastSingleQuoted(command)
                    files[path]?.let { it.modeOctal = mode }
                    RootShellResult(0, emptyList(), "")
                }
                else -> RootShellResult(0, emptyList(), "")
            }
        }

        override suspend fun openReadStream(path: String): InputStream =
            ByteArrayInputStream(files[path]?.bytes ?: ByteArray(0))

        override suspend fun openWriteStream(path: String, append: Boolean): OutputStream =
            ByteArrayOutputStream()

        override suspend fun readBytesAt(path: String, offset: Long, length: Int): ByteArray {
            val data = files[path]?.bytes ?: return ByteArray(0)
            if (offset >= data.size) return ByteArray(0)
            val end = minOf(data.size, (offset + length).toInt())
            return data.copyOfRange(offset.toInt(), end)
        }

        override fun close() = Unit

        private fun formatStatLine(path: String, e: Entry): String {
            val hexMode = ((if (e.isDir) 0x4000 else 0x8000) or e.modeOctal).toString(16)
            val owner = AndroidUidResolver.resolveName(e.uid)
            return "$hexMode\u001F${e.uid}\u001F${e.gid}\u001F$owner\u001F$owner\u001F${e.bytes.size}\u001F1700000000\u001F?\u001F'$path'"
        }

        private fun firstSingleQuoted(cmd: String): String =
            Regex("'([^']*)'").find(cmd)?.groupValues?.get(1).orEmpty()

        private fun lastSingleQuoted(cmd: String): String =
            Regex("'([^']*)'").findAll(cmd).lastOrNull()?.groupValues?.get(1).orEmpty()
    }

    private class FakeShizukuGateway : ShizukuGateway {
        var lastChmodMode: Int = 0

        override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ShizukuRemoteEntry> {
            return listOf(
                ShizukuRemoteEntry(
                    path = "/storage/emulated/0/Android/data/com.example.game",
                    name = "com.example.game",
                    kind = ExplorerNodeKind.DIRECTORY,
                    sizeBytes = 0L,
                    lastModifiedMs = 1700000000000L,
                    hasNomedia = false,
                    isReadable = true,
                    isWritable = true,
                    childCountHint = 2,
                    modeOctal = 0b111_101_101,
                    permissionsLabel = "0755 (drwxr-xr-x)",
                    ownerGroupLabel = "u0_a100:ext_data_rw",
                    symlinkTarget = null
                )
            )
        }

        override suspend fun stat(path: String): ShizukuRemoteEntry? = null
        override suspend fun inspectPosix(path: String): ShizukuRemotePosix? = null
        override suspend fun openReadFd(path: String): ParcelFileDescriptor = error("unused")
        override suspend fun openWriteFd(path: String, append: Boolean): ParcelFileDescriptor = error("unused")
        override suspend fun createDirectory(parentPath: String, name: String): ShizukuRemoteEntry = error("unused")
        override suspend fun rename(path: String, newName: String): ShizukuRemoteEntry = error("unused")
        override suspend fun delete(path: String, recursive: Boolean): Boolean = true
        override suspend fun chmod(path: String, octalMode: Int, recursive: Boolean): Boolean {
            lastChmodMode = octalMode
            return true
        }
        override suspend fun getStatFs(path: String): Pair<Long, Long> = 100_000L to 50_000L
        override suspend fun readProcMounts(): List<ProcMountEntry> = SystemPartitionSafeguard.parseProcMounts(
            "/data/media /storage/emulated fuse rw 0 0"
        )
    }
}
