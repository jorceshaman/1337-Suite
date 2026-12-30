package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.StringReader
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Arrays
import java.util.Base64
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RenameFlags
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.password.PasswordUtils
import net.schmizz.sshj.xfer.FilePermission
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed448PrivateKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.crypto.util.SubjectPublicKeyInfoFactory
import org.bouncycastle.openssl.PEMEncryptedKeyPair
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder
import org.bouncycastle.openssl.jcajce.JcePEMDecryptorProviderBuilder
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo

internal data class SftpEndpointSpec(
    val host: String,
    val port: Int,
    val basePath: String
)

internal data class SftpPoolKey(
    val host: String,
    val port: Int,
    val basePath: String,
    val username: String,
    val secretDigestHex: String,
    val pinnedFingerprintNormalized: String,
    val isLocalTier: Boolean,
    val useLegacySshKex: Boolean
)

internal object SftpAuthAndHostKeySupport {
    fun connectSshClient(
        spec: SftpEndpointSpec,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        serverConfigRepository: ServerConfigRepository
    ): SSHClient {
        val user = config.username.trim().ifBlank {
            throw IllegalStateException("SFTP username is required.")
        }
        val sshConfig = SshjConfigFactory.create(useLegacySshKex = config.useLegacySshKex)
        val ssh = SSHClient(sshConfig)
        val passwordChars = config.password.takeIf { it.isNotEmpty() }?.toCharArray()
        val keyPassChars = config.sshPrivateKeyPassphrase.takeIf { it.isNotEmpty() }?.toCharArray()
        var connected = false
        try {
            val timeoutMs = if (isLocalTier) 4_000 else 10_000
            ssh.socketFactory = com.danielsapps.suite1337.core.remote.network.LanAwareNetworkSocketBinder.Default
                .asSocketFactory(tier = if (isLocalTier) 1 else 2)
            ssh.connectTimeout = timeoutMs
            ssh.timeout = timeoutMs.coerceAtLeast(10_000)
            ssh.addHostKeyVerifier(PinningHostKeyVerifier(config, serverConfigRepository))
            ssh.connect(spec.host, spec.port)
            ssh.connection.keepAlive.keepAliveInterval = 30

            if (config.sshPrivateKeyPem.isNotBlank()) {
                val keyProvider = loadSshKeyProvider(ssh, config.sshPrivateKeyPem.trim(), keyPassChars)
                ssh.authPublickey(user, keyProvider)
            } else if (passwordChars != null) {
                ssh.authPassword(user, passwordChars)
            } else {
                throw IllegalStateException("SFTP password or private key is required.")
            }
            connected = true
            return ssh
        } finally {
            passwordChars?.let { Arrays.fill(it, '\u0000') }
            keyPassChars?.let { Arrays.fill(it, '\u0000') }
            if (!connected) {
                runCatching { ssh.disconnect() }
                runCatching { ssh.close() }
            }
        }
    }

    private fun loadSshKeyProvider(
        ssh: SSHClient,
        pem: String,
        passphrase: CharArray?
    ): KeyProvider {
        val finder = passphrase?.let { PasswordUtils.createOneOff(it) }
        val primary = runCatching { ssh.loadKeys(pem, null, finder) }.getOrNull()
        if (primary != null) {
            val usable = runCatching { primary.public != null && primary.private != null }.getOrDefault(false)
            if (usable) return primary
        }
        val bcKeyPair = loadKeyPairWithBouncyCastle(pem, passphrase)
        if (bcKeyPair != null) {
            return ssh.loadKeys(bcKeyPair)
        }
        return primary?.also {
            it.public
            it.private
        } ?: ssh.loadKeys(pem, null, finder)
    }

    private fun loadKeyPairWithBouncyCastle(pem: String, passphrase: CharArray?): KeyPair? {
        BouncyCastleInitializer.ensureInstalled()
        val converter = JcaPEMKeyConverter().setProvider("BC")
        return PEMParser(StringReader(pem)).use { parser ->
            when (val parsed = parser.readObject()) {
                is PEMKeyPair -> converter.getKeyPair(parsed)
                is PEMEncryptedKeyPair -> {
                    val pw = passphrase
                        ?: throw IllegalStateException("Passphrase required for encrypted SSH private key.")
                    val decryptor = JcePEMDecryptorProviderBuilder().setProvider("BC").build(pw)
                    converter.getKeyPair(parsed.decryptKeyPair(decryptor))
                }
                is PKCS8EncryptedPrivateKeyInfo -> {
                    val pw = passphrase
                        ?: throw IllegalStateException("Passphrase required for encrypted SSH private key.")
                    val decryptor = JceOpenSSLPKCS8DecryptorProviderBuilder().setProvider("BC").build(pw)
                    privateKeyInfoToKeyPair(parsed.decryptPrivateKeyInfo(decryptor), converter)
                }
                is PrivateKeyInfo -> privateKeyInfoToKeyPair(parsed, converter)
                else -> null
            }
        }
    }

    private fun privateKeyInfoToKeyPair(
        privateKeyInfo: PrivateKeyInfo,
        converter: JcaPEMKeyConverter
    ): KeyPair? {
        val privateKey = converter.getPrivateKey(privateKeyInfo)
        val pubKeyInfo = when (val params = PrivateKeyFactory.createKey(privateKeyInfo)) {
            is Ed25519PrivateKeyParameters ->
                SubjectPublicKeyInfoFactory.createSubjectPublicKeyInfo(params.generatePublicKey())
            is Ed448PrivateKeyParameters ->
                SubjectPublicKeyInfoFactory.createSubjectPublicKeyInfo(params.generatePublicKey())
            else -> null
        } ?: return null
        val publicKey = converter.getPublicKey(pubKeyInfo)
        return KeyPair(publicKey, privateKey)
    }

    private class PinningHostKeyVerifier(
        private val config: RemoteServiceConfig,
        private val serverConfigRepository: ServerConfigRepository
    ) : HostKeyVerifier {
        private val expectedPin = config.pinnedHostFingerprint.trim()

        override fun verify(hostname: String?, port: Int, key: PublicKey?): Boolean {
            if (key == null) return false
            val keyBlob = Buffer.PlainBuffer().putPublicKey(key).compactData
            val actualDigest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
            val actualOpenSshPin = "SHA256:${Base64.getEncoder().withoutPadding().encodeToString(actualDigest)}"

            if (expectedPin.isBlank()) {
                runCatching {
                    runBlocking(Dispatchers.IO) {
                        val latest = serverConfigRepository.getConfig(RemoteServiceId.SFTP)
                        if (latest.pinnedHostFingerprint.isBlank()) {
                            serverConfigRepository.saveConfig(
                                latest.copy(
                                    pinnedHostFingerprint = actualOpenSshPin,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
                return true
            }

            val expectedBytes = RemoteTlsPinning.parseFingerprintBytes(expectedPin) ?: return false
            return MessageDigest.isEqual(expectedBytes, actualDigest)
        }

        override fun findExistingAlgorithms(hostname: String?, port: Int): List<String> = emptyList()
    }

    fun renameSftpWithOverwrite(sftp: SFTPClient, srcRemote: String, dstRemote: String, overwrite: Boolean) {
        if (srcRemote == dstRemote) return
        if (!overwrite) {
            sftp.rename(srcRemote, dstRemote)
            return
        }
        val posixSupported = runCatching {
            sftp.sftpEngine.supportsServerExtension("posix-rename", "openssh.com")
        }.getOrDefault(false)
        if (posixSupported) {
            val engine = sftp.sftpEngine
            val req = engine.newExtendedRequest("posix-rename@openssh.com").putString(srcRemote).putString(dstRemote)
            val resp = engine.request(req).retrieve(engine.timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (resp.type == PacketType.STATUS) {
                val statusCode = resp.readUInt32().toInt()
                if (statusCode == Response.StatusCode.OK.code) return
            }
        }
        val overwriteViaFlag = runCatching {
            sftp.rename(srcRemote, dstRemote, EnumSet.of(RenameFlags.OVERWRITE))
            true
        }.getOrDefault(false)
        if (overwriteViaFlag) return
        val dstExists = runCatching { sftp.lstat(dstRemote) }.isSuccess
        if (!dstExists) {
            sftp.rename(srcRemote, dstRemote)
            return
        }
        // Rollback-safe two-step .1337ovw_<uuid8> swap so destination bytes are never lost mid-move
        val backupRemote = "$dstRemote.1337ovw_${java.util.UUID.randomUUID().toString().replace("-", "").take(8)}"
        sftp.rename(dstRemote, backupRemote)
        try {
            sftp.rename(srcRemote, dstRemote)
        } catch (t: Throwable) {
            runCatching { sftp.rename(backupRemote, dstRemote) }
            throw t
        }
        runCatching { sftp.rm(backupRemote) }
    }

    /**
     * Iterative server-side SFTP directory merge-move when overwriting an existing destination directory.
     */
    fun moveSftpWithDirectoryMerge(
        sftp: SFTPClient,
        srcRemote: String,
        dstRemote: String,
        overwrite: Boolean,
        sourceSizeBytesHint: Long = 0L,
        countBudgetMs: Long = 400L,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback? = null
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats {
        val clockMs = { System.nanoTime() / 1_000_000L }
        val srcAttrs = sftp.lstat(srcRemote)
        if (srcRemote == dstRemote) {
            val isDir = srcAttrs.type == FileMode.Type.DIRECTORY
            val bytes = if (isDir) 0L else maxOf(srcAttrs.size.coerceAtLeast(0L), sourceSizeBytesHint)
            return com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, if (isDir) 0 else 1, if (isDir) 1 else 0, bytes)
        }
        if (srcAttrs.type != FileMode.Type.DIRECTORY) {
            val fileBytes = maxOf(srcAttrs.size.coerceAtLeast(0L), sourceSizeBytesHint)
            renameSftpWithOverwrite(sftp, srcRemote, dstRemote, overwrite)
            onProgress?.invoke(1, 0, fileBytes, dstRemote.substringAfterLast('/'))
            return com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, 1, 0, fileBytes)
        }
        fun walkSftpBounded(root: String, deadlineMs: Long): Triple<Int, Long, Boolean> {
            var fc = 0; var bc = 0L; var trunc = false
            val q = ArrayDeque<String>().apply { addLast(root) }
            while (q.isNotEmpty()) {
                if (clockMs() >= deadlineMs) { trunc = true; break }
                val d = q.removeLast()
                val kids = runCatching { sftp.ls(d) }.getOrNull() ?: run { trunc = true; break }
                var seen = 0
                for (k in kids) {
                    if (k.name == "." || k.name == "..") continue
                    val p = if (d == "/") "/${k.name}" else "$d/${k.name}"
                    if (k.attributes.type == FileMode.Type.DIRECTORY) q.addLast(p)
                    else { fc++; bc += k.attributes.size.coerceAtLeast(0L) }
                    if ((++seen and 63) == 0 && clockMs() >= deadlineMs) { trunc = true; break }
                }
                if (trunc) break
            }
            return Triple(fc, bc, trunc)
        }
        val dstAttrs = runCatching { sftp.lstat(dstRemote) }.getOrNull()
        val deadlineMs = clockMs() + countBudgetMs
        if (dstAttrs == null) {
            sftp.rename(srcRemote, dstRemote)
            val (fc, bc, trunc) = walkSftpBounded(dstRemote, deadlineMs)
            onProgress?.invoke(fc, 1, bc, dstRemote.substringAfterLast('/'))
            return com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, fc, 1, bc, trunc)
        }
        if (!overwrite) throw IOException("Remote SFTP folder already exists: $dstRemote")
        if (dstAttrs.type != FileMode.Type.DIRECTORY) {
            val backupRemote = "$dstRemote.1337ovw_${java.util.UUID.randomUUID().toString().replace("-", "").take(8)}"
            sftp.rename(dstRemote, backupRemote)
            try { sftp.rename(srcRemote, dstRemote) } catch (t: Throwable) { runCatching { sftp.rename(backupRemote, dstRemote) }; throw t }
            runCatching { sftp.rm(backupRemote) }
            val (fc, bc, trunc) = walkSftpBounded(dstRemote, deadlineMs)
            onProgress?.invoke(fc, 1, bc, dstRemote.substringAfterLast('/'))
            return com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, fc, 1, bc, trunc)
        }
        data class Frame(val srcDir: String, val dstDir: String, val cleanup: Boolean)
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(srcRemote, dstRemote, cleanup = false))
        var filesDone = 0; var bytesDone = 0L; var trunc = false; var lastEmitMs = clockMs()
        while (stack.isNotEmpty()) {
            val frame = stack.removeLast()
            if (frame.cleanup) { sftp.rmdir(frame.srcDir); continue }
            if (runCatching { sftp.stat(frame.dstDir) }.isFailure) sftp.mkdir(frame.dstDir)
            val children = sftp.ls(frame.srcDir).filter { it.name != "." && it.name != ".." }
            stack.addLast(Frame(frame.srcDir, frame.dstDir, cleanup = true))
            for (child in children) {
                val cSrc = if (frame.srcDir == "/") "/${child.name}" else "${frame.srcDir}/${child.name}"
                val cDst = if (frame.dstDir == "/") "/${child.name}" else "${frame.dstDir}/${child.name}"
                val cDstAttrs = runCatching { sftp.lstat(cDst) }.getOrNull()
                if (child.attributes.type == FileMode.Type.DIRECTORY) {
                    if (cDstAttrs == null) {
                        sftp.rename(cSrc, cDst)
                        if (!trunc && clockMs() < deadlineMs) {
                            val (fc, bc, t) = walkSftpBounded(cDst, deadlineMs); filesDone += fc; bytesDone += bc; if (t) trunc = true
                        } else trunc = true
                    } else if (cDstAttrs.type == FileMode.Type.DIRECTORY) {
                        stack.addLast(Frame(cSrc, cDst, cleanup = false))
                    } else {
                        val backup = "$cDst.1337ovw_${java.util.UUID.randomUUID().toString().replace("-", "").take(8)}"
                        sftp.rename(cDst, backup)
                        try { sftp.rename(cSrc, cDst) } catch (t: Throwable) { runCatching { sftp.rename(backup, cDst) }; throw t }
                        runCatching { sftp.rm(backup) }
                        if (!trunc && clockMs() < deadlineMs) {
                            val (fc, bc, t) = walkSftpBounded(cDst, deadlineMs); filesDone += fc; bytesDone += bc; if (t) trunc = true
                        } else trunc = true
                    }
                } else {
                    if (cDstAttrs?.type == FileMode.Type.DIRECTORY) throw IOException("Cannot overwrite SFTP folder with file: $cDst")
                    renameSftpWithOverwrite(sftp, cSrc, cDst, overwrite = true)
                    filesDone++; bytesDone += child.attributes.size.coerceAtLeast(0L)
                    if (onProgress != null && clockMs() - lastEmitMs >= 300L) {
                        lastEmitMs = clockMs(); onProgress(filesDone, 1, bytesDone, child.name)
                    }
                }
            }
        }
        onProgress?.invoke(filesDone, 1, bytesDone, dstRemote.substringAfterLast('/'))
        return com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, filesDone, 1, bytesDone, trunc)
    }

    fun ensureRemoteParentDirs(sftp: SFTPClient, remoteFilePath: String) {
        val idx = remoteFilePath.lastIndexOf('/')
        if (idx > 0) ensureRemoteDirsRecursive(sftp, remoteFilePath.substring(0, idx))
    }

    fun ensureRemoteDirsRecursive(sftp: SFTPClient, remoteDirPath: String) {
        val segments = remoteDirPath.split('/').filter { it.isNotBlank() }
        var current = ""
        for (seg in segments) {
            current += "/$seg"
            if (runCatching { sftp.stat(current) }.isFailure) runCatching { sftp.mkdir(current) }
        }
    }

    fun deleteDirectoryRecursive(sftp: SFTPClient, remoteDirPath: String, recursive: Boolean) {
        val children = sftp.ls(remoteDirPath).filter { it.name != "." && it.name != ".." }
        if (!recursive && children.isNotEmpty()) throw IOException("SFTP directory not empty: $remoteDirPath")
        for (child in children) {
            val childRemote = if (remoteDirPath == "/") "/${child.name}" else "$remoteDirPath/${child.name}"
            if (child.attributes.type == FileMode.Type.DIRECTORY) {
                deleteDirectoryRecursive(sftp, childRemote, recursive = true)
            } else {
                sftp.rm(childRemote)
            }
        }
        sftp.rmdir(remoteDirPath)
    }

    fun isEntryDirectory(sftp: SFTPClient, remoteDir: String, name: String, attrs: FileAttributes): Boolean {
        if (attrs.type == FileMode.Type.DIRECTORY) return true
        if (attrs.type != FileMode.Type.SYMLINK) return false
        val childRemote = if (remoteDir == "/") "/$name" else "$remoteDir/$name"
        return runCatching { sftp.stat(childRemote).type == FileMode.Type.DIRECTORY }.getOrDefault(false)
    }

    fun parseSpec(rawUrl: String, config: RemoteServiceConfig, defaultPort: Int): SftpEndpointSpec {
        val raw = rawUrl.trim().let { if (it.contains("://")) it else "sftp://$it" }
        val uri = URI(raw)
        val schemeLower = uri.scheme?.lowercase().orEmpty()
        require(schemeLower == "sftp" || schemeLower == "ssh") {
            "Invalid SFTP scheme '$schemeLower' in '$rawUrl'"
        }
        val host = RemoteEndpointHelper.extractUriHost(raw)
            ?: throw IllegalArgumentException("Missing host in SFTP endpoint URL.")
        val port = if (uri.port in 1..65535) uri.port else defaultPort
        val urlPath = uri.path?.takeIf { it.isNotBlank() && it != "/" }.orEmpty()
        val combinedBase = RemoteEndpointHelper.combineBaseAndVirtualPath(urlPath, config.remoteRootPath)
        return SftpEndpointSpec(host = host, port = port, basePath = combinedBase)
    }

    fun buildPoolKey(
        spec: SftpEndpointSpec,
        config: RemoteServiceConfig,
        isLocalTier: Boolean
    ): SftpPoolKey {
        val secretRaw = "${config.password}\n${config.sshPrivateKeyPem}\n${config.sshPrivateKeyPassphrase}"
        val digest = MessageDigest.getInstance("SHA-256").digest(secretRaw.toByteArray(StandardCharsets.UTF_8))
        val digestHex = digest.joinToString("") { "%02x".format(it) }
        return SftpPoolKey(
            host = spec.host.lowercase(),
            port = spec.port,
            basePath = spec.basePath,
            username = config.username.trim(),
            secretDigestHex = digestHex,
            pinnedFingerprintNormalized = config.pinnedHostFingerprint.trim(),
            isLocalTier = isLocalTier,
            useLegacySshKex = config.useLegacySshKex
        )
    }

    fun formatPermissions(attrs: FileAttributes): String {
        val perms = attrs.permissions ?: return "---------"
        val prefix = when (attrs.type) {
            FileMode.Type.DIRECTORY -> 'd'
            FileMode.Type.SYMLINK -> 'l'
            else -> '-'
        }
        return buildString(10) {
            append(prefix)
            append(if (FilePermission.USR_R in perms) 'r' else '-')
            append(if (FilePermission.USR_W in perms) 'w' else '-')
            append(if (FilePermission.USR_X in perms) 'x' else '-')
            append(if (FilePermission.GRP_R in perms) 'r' else '-')
            append(if (FilePermission.GRP_W in perms) 'w' else '-')
            append(if (FilePermission.GRP_X in perms) 'x' else '-')
            append(if (FilePermission.OTH_R in perms) 'r' else '-')
            append(if (FilePermission.OTH_W in perms) 'w' else '-')
            append(if (FilePermission.OTH_X in perms) 'x' else '-')
        }
    }

    fun isHostKeyMismatch(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            val m = cur.message.orEmpty().lowercase()
            if (m.contains("hostkey") || m.contains("host key") || m.contains("not verifiable")) {
                return true
            }
            cur = cur.cause
        }
        return false
    }
}

internal class SftpManagedInputStream(
    private val delegate: InputStream,
    private val remoteFile: RemoteFile,
    private val sftp: SFTPClient,
    private val closeLease: () -> Unit,
    private val closePermit: () -> Unit,
    private val onClosedBytes: (Long) -> Unit
) : InputStream() {
    private val bytesRead = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    override fun read(): Int {
        val b = delegate.read()
        if (b >= 0) bytesRead.incrementAndGet()
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = delegate.read(b, off, len)
        if (n > 0) bytesRead.addAndGet(n.toLong())
        return n
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val total = bytesRead.get()
        runCatching { delegate.close() }
        runCatching { remoteFile.close() }
        runCatching { sftp.close() }
        runCatching { closeLease() }
        runCatching { closePermit() }
        if (total > 0L) onClosedBytes(total)
    }
}

internal class SftpManagedOutputStream(
    private val delegate: OutputStream,
    private val remoteFile: RemoteFile,
    private val sftp: SFTPClient,
    private val closeLease: () -> Unit,
    private val closePermit: () -> Unit,
    private val onClosedBytes: (Long) -> Unit
) : OutputStream() {
    private val bytesWritten = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    override fun write(b: Int) {
        delegate.write(b)
        bytesWritten.incrementAndGet()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        delegate.write(b, off, len)
        if (len > 0) bytesWritten.addAndGet(len.toLong())
    }

    override fun flush() {
        delegate.flush()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val total = bytesWritten.get()
        runCatching { delegate.flush() }
        runCatching { delegate.close() }
        runCatching { remoteFile.close() }
        runCatching { sftp.close() }
        runCatching { closeLease() }
        runCatching { closePermit() }
        if (total > 0L) onClosedBytes(total)
    }
}

internal class SftpExplorerRandomAccess(
    override val length: Long,
    private val openAtOffset: suspend (Long) -> InputStream
) : ExplorerRandomAccess {
    private var position: Long = 0L
    private var streamOffset: Long = -1L
    private var currentStream: InputStream? = null
    private val closed = AtomicBoolean(false)

    override fun seek(position: Long) {
        require(position >= 0L) { "Negative seek position $position" }
        this.position = position.coerceAtMost(length)
    }

    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
        if (byteCount == 0) return 0
        if (closed.get()) throw IOException("SFTP RandomAccess closed")
        if (position >= length) return -1
        if (currentStream == null || streamOffset != position) {
            runCatching { currentStream?.close() }
            currentStream = runBlocking(Dispatchers.IO) { openAtOffset(position) }
            streamOffset = position
        }
        val n = currentStream!!.read(buffer, offset, min(byteCount.toLong(), length - position).toInt())
        if (n > 0) {
            position += n
            streamOffset = position
        } else if (n < 0) {
            streamOffset = -1L
        }
        return n
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { currentStream?.close() }
            currentStream = null
        }
    }
}
