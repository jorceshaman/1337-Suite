package com.danielsapps.suite1337.core.explorer.provider

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.OsConstants
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Pure-Kotlin document ID codec & mount visibility policy for [SuiteDocumentsProvider].
 * Keeps all path-traversal guards and privacy/feature checks runnable in JVM unit tests.
 */
object SafDocumentIdCodec {
    private const val DELIMITER = "::"

    data class DecodedDocId(
        val mountId: String,
        val path: String
    )

    fun encode(mountId: String, path: String): String {
        val cleanMount = mountId.trim()
        if (cleanMount.isEmpty() || cleanMount.contains(DELIMITER)) {
            throw SecurityException("Invalid SAF mount ID.")
        }
        val normPath = ExplorerPathUtils.normalizePath(path)
        return "$cleanMount$DELIMITER$normPath"
    }

    fun decode(documentId: String?): DecodedDocId {
        val raw = documentId?.trim().orEmpty()
        val idx = raw.indexOf(DELIMITER)
        if (idx <= 0) {
            throw FileNotFoundException("Invalid document identifier.")
        }
        val mountId = raw.substring(0, idx).trim()
        val rawPath = raw.substring(idx + DELIMITER.length)
        if (mountId.isEmpty()) {
            throw FileNotFoundException("Missing mount identifier.")
        }
        val segments = rawPath.replace('\\', '/').split('/')
        if (segments.any { it == ".." }) {
            throw SecurityException("Path traversal rejected in SAF document ID.")
        }
        val normPath = ExplorerPathUtils.normalizePath(rawPath)
        return DecodedDocId(mountId = mountId, path = normPath)
    }

    fun isMountEligibleForSaf(
        mount: ExplorerMount,
        settings: AppSettings,
        isPrivacyAccessGranted: Boolean,
        configsByService: Map<RemoteServiceId, RemoteServiceConfig>,
        unlockedSafVaultMountIds: Set<String>
    ): Boolean {
        if (!isPrivacyAccessGranted) return false
        if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) return false
        if (!mount.isGrantValid) return false

        return when (mount.providerType) {
            ExplorerProviderType.SMB ->
                settings.isFeatureVisible(AppFeature.IMMICH_SMB_MEDIA) &&
                    configsByService[RemoteServiceId.SMB]?.isActivelyConfigured(settings) == true
            ExplorerProviderType.SFTP ->
                settings.isFeatureVisible(AppFeature.SFTP_STORAGE) &&
                    configsByService[RemoteServiceId.SFTP]?.isActivelyConfigured(settings) == true
            ExplorerProviderType.WEBDAV ->
                settings.isFeatureVisible(AppFeature.WEBDAV_STORAGE) &&
                    configsByService[RemoteServiceId.WEBDAV]?.isActivelyConfigured(settings) == true
            ExplorerProviderType.NEXTCLOUD ->
                settings.isFeatureVisible(AppFeature.NEXTCLOUD_STORAGE) &&
                    configsByService[RemoteServiceId.NEXTCLOUD]?.isActivelyConfigured(settings) == true
            ExplorerProviderType.S3 ->
                settings.isFeatureVisible(AppFeature.S3_STORAGE) &&
                    configsByService[RemoteServiceId.S3]?.isActivelyConfigured(settings) == true
            ExplorerProviderType.CRYPTOMATOR ->
                settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS) &&
                    mount.mountId in unlockedSafVaultMountIds
            else -> false
        }
    }
}

/**
 * Android System SAF `DocumentsProvider` bridging enabled, configured remote mounts
 * (**SMB, SFTP, WebDAV/Nextcloud, S3, and unlocked opt-in Cryptomator Format 8 vaults**) into the
 * system Files picker and third-party apps via streaming `openProxyFileDescriptor` / reliable pipes.
 *
 * Strictly enforces [com.danielsapps.suite1337.core.settings.PrivacyLockManager] and
 * [AppSettings.hiddenFeatureIds] on every query and open call.
 */
class SuiteDocumentsProvider : DocumentsProvider() {

    private val pipeExecutor = Executors.newCachedThreadPool()
    private val proxyThreadLock = Any()
    private var proxyThread: HandlerThread? = null
    private var proxyHandler: Handler? = null

    private fun ensureProxyHandler(): Handler = synchronized(proxyThreadLock) {
        val existing = proxyHandler
        if (existing != null) return existing
        val thread = HandlerThread("suite1337_saf_proxy").apply { start() }
        val handler = Handler(thread.looper)
        proxyThread = thread
        proxyHandler = handler
        handler
    }

    private fun container() =
        (context?.applicationContext as? VideoEditorApplication)?.container
            ?: throw FileNotFoundException("Application container unavailable.")

    private fun eligibleMounts(): List<ExplorerMount> {
        val c = container()
        val settings = c.appSettingsPreferences.settingsState.value
        val privacyGranted = c.privacyLockManager.isAccessGranted(settings)
        if (!privacyGranted || !settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
            return emptyList()
        }
        val configs = if (c.isRemoteStorageCoordinatorInitialized) {
            c.serverConfigRepository.configsFlow.value
        } else {
            runBlocking(Dispatchers.IO) {
                runCatching { c.serverConfigRepository.awaitLoadedConfigs() }.getOrDefault(emptyMap())
            }
        }
        val unlockedSafVaults = if (c.isCryptomatorVaultManagerInitialized) {
            c.cryptomatorVaultManager.unlockedSafVaultMountIds()
        } else {
            emptySet()
        }
        return c.mountRegistry.mounts.value.filter { mount ->
            SafDocumentIdCodec.isMountEligibleForSaf(
                mount = mount,
                settings = settings,
                isPrivacyAccessGranted = privacyGranted,
                configsByService = configs,
                unlockedSafVaultMountIds = unlockedSafVaults
            )
        }
    }

    private fun requireEligibleMountAndFs(mountId: String): Pair<ExplorerMount, ExplorerFileSystem> {
        val mount = eligibleMounts().firstOrNull { it.mountId == mountId }
            ?: throw FileNotFoundException("Mount is locked, disabled, or unavailable.")
        val fs = container().mountRegistry.getFileSystem(mountId)
            ?: throw FileNotFoundException("Mount filesystem unavailable.")
        return mount to fs
    }

    override fun onCreate(): Boolean = true

    override fun shutdown() {
        synchronized(proxyThreadLock) {
            proxyHandler = null
            runCatching { proxyThread?.quitSafely() }
            proxyThread = null
        }
        pipeExecutor.shutdownNow()
        super.shutdown()
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cols = projection ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(cols)
        val ctx = context ?: return cursor
        val mounts = runCatching { eligibleMounts() }.getOrDefault(emptyList())
        val quotas = container().mountRegistry.quotas.value

        for (mount in mounts) {
            val rootDocId = SafDocumentIdCodec.encode(mount.mountId, mount.rootPath)
            val quota = quotas[mount.mountId]
            val summaryRes = when (mount.providerType) {
                ExplorerProviderType.SMB -> R.string.saf_provider_summary_smb
                ExplorerProviderType.SFTP -> R.string.saf_provider_summary_sftp
                ExplorerProviderType.WEBDAV -> R.string.saf_provider_summary_webdav
                ExplorerProviderType.NEXTCLOUD -> R.string.saf_provider_summary_nextcloud
                ExplorerProviderType.S3 -> R.string.saf_provider_summary_s3
                ExplorerProviderType.CRYPTOMATOR -> R.string.saf_provider_summary_cryptomator
                else -> R.string.explorer_provider_local
            }
            val flags = if (mount.isReadOnly) {
                0
            } else {
                DocumentsContract.Root.FLAG_SUPPORTS_CREATE or
                    DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
            }
            val row = cursor.newRow()
            for (col in cols) {
                when (col) {
                    DocumentsContract.Root.COLUMN_ROOT_ID -> row.add(mount.mountId)
                    DocumentsContract.Root.COLUMN_DOCUMENT_ID -> row.add(rootDocId)
                    DocumentsContract.Root.COLUMN_TITLE -> row.add(mount.displayName)
                    DocumentsContract.Root.COLUMN_SUMMARY -> row.add(ctx.getString(summaryRes))
                    DocumentsContract.Root.COLUMN_ICON -> row.add(
                        if (mount.providerType == ExplorerProviderType.CRYPTOMATOR) {
                            R.drawable.ic_qs_lan_server
                        } else {
                            R.mipmap.ic_launcher
                        }
                    )
                    DocumentsContract.Root.COLUMN_FLAGS -> row.add(flags)
                    DocumentsContract.Root.COLUMN_AVAILABLE_BYTES -> row.add(quota?.availableBytes ?: -1L)
                    DocumentsContract.Root.COLUMN_CAPACITY_BYTES -> row.add(quota?.totalBytes ?: -1L)
                    else -> row.add(null)
                }
            }
        }
        cursor.setNotificationUri(
            ctx.contentResolver,
            DocumentsContract.buildRootsUri(authorityFor(ctx))
        )
        return cursor
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val decoded = SafDocumentIdCodec.decode(documentId)
        val (mount, fs) = requireEligibleMountAndFs(decoded.mountId)
        val cols = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(cols)
        val node = runBlocking(Dispatchers.IO) {
            fs.stat(decoded.path)
        } ?: throw FileNotFoundException("Document not found.")
        addNodeRow(cursor, cols, mount, node)
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String?,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val decoded = SafDocumentIdCodec.decode(parentDocumentId)
        val (mount, fs) = requireEligibleMountAndFs(decoded.mountId)
        val cols = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(cols)
        val children = runBlocking(Dispatchers.IO) {
            runCatching { fs.listDirectory(decoded.path, includeHidden = false) }.getOrDefault(emptyList())
        }
        for (child in children) {
            addNodeRow(cursor, cols, mount, child)
        }
        context?.let { ctx ->
            val notifyUri = DocumentsContract.buildChildDocumentsUri(authorityFor(ctx), parentDocumentId)
            cursor.setNotificationUri(ctx.contentResolver, notifyUri)
        }
        return cursor
    }

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean {
        val parent = runCatching { SafDocumentIdCodec.decode(parentDocumentId) }.getOrNull() ?: return false
        val child = runCatching { SafDocumentIdCodec.decode(documentId) }.getOrNull() ?: return false
        if (parent.mountId != child.mountId) return false
        return ExplorerPathUtils.isSameOrDescendantPath(parent.path, child.path)
    }

    override fun createDocument(
        parentDocumentId: String?,
        mimeType: String?,
        displayName: String?
    ): String {
        val decoded = SafDocumentIdCodec.decode(parentDocumentId)
        val (mount, fs) = requireEligibleMountAndFs(decoded.mountId)
        if (mount.isReadOnly) throw IOException("This mount is read-only.")
        val cleanName = ExplorerPathUtils.validateSingleName(displayName ?: "new_file")
        val createdPath = runBlocking(Dispatchers.IO) {
            if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                fs.createDirectory(decoded.path, cleanName).path
            } else {
                val targetPath = ExplorerPathUtils.joinPath(decoded.path, cleanName)
                fs.openOutputStream(
                    targetPath,
                    mimeType = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream",
                    append = false
                ).use { out ->
                    out.flush()
                }
                targetPath
            }
        }
        notifyChildrenChanged(parentDocumentId)
        return SafDocumentIdCodec.encode(mount.mountId, createdPath)
    }

    override fun deleteDocument(documentId: String?) {
        val decoded = SafDocumentIdCodec.decode(documentId)
        val (mount, fs) = requireEligibleMountAndFs(decoded.mountId)
        if (mount.isReadOnly) throw IOException("This mount is read-only.")
        val deleted = runBlocking(Dispatchers.IO) {
            fs.delete(decoded.path, recursive = true)
        }
        if (!deleted) throw IOException("Could not delete document.")
        ExplorerPathUtils.parentPath(decoded.path, mount.rootPath)?.let { parentPath ->
            notifyChildrenChanged(SafDocumentIdCodec.encode(mount.mountId, parentPath))
        }
    }

    override fun renameDocument(documentId: String?, displayName: String?): String {
        val decoded = SafDocumentIdCodec.decode(documentId)
        val (mount, fs) = requireEligibleMountAndFs(decoded.mountId)
        if (mount.isReadOnly) throw IOException("This mount is read-only.")
        val cleanName = ExplorerPathUtils.validateSingleName(displayName ?: throw IOException("Empty name."))
        val renamed = runBlocking(Dispatchers.IO) {
            fs.rename(decoded.path, cleanName)
        }
        ExplorerPathUtils.parentPath(decoded.path, mount.rootPath)?.let { parentPath ->
            notifyChildrenChanged(SafDocumentIdCodec.encode(mount.mountId, parentPath))
        }
        return SafDocumentIdCodec.encode(mount.mountId, renamed.path)
    }

    override fun openDocument(
        documentId: String?,
        mode: String?,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val decoded = SafDocumentIdCodec.decode(documentId)
        val (mount, fs) = requireEligibleMountAndFs(decoded.mountId)
        val accessMode = mode?.lowercase().orEmpty().ifBlank { "r" }
        val isWrite = accessMode.contains('w') || accessMode.contains('t')

        if (!isWrite) {
            val ctx = context ?: throw FileNotFoundException("Context unavailable.")
            val storageManager = ctx.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            val randomAccess: ExplorerRandomAccess? = runCatching {
                runBlocking(Dispatchers.IO) { fs.openRandomAccess(decoded.path) }
            }.getOrNull()
            if (storageManager != null && randomAccess != null) {
                return try {
                    storageManager.openProxyFileDescriptor(
                        ParcelFileDescriptor.MODE_READ_ONLY,
                        object : ProxyFileDescriptorCallback() {
                            override fun onGetSize(): Long = randomAccess.length

                            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                                if (offset < 0L || size < 0) throw ErrnoException("onRead", OsConstants.EINVAL)
                                return try {
                                    randomAccess.seek(offset)
                                    // The proxy FD expects the full requested span unless EOF; a short read would surface as corruption.
                                    val want = minOf(size, data.size)
                                    var total = 0
                                    while (total < want) {
                                        val n = randomAccess.read(data, total, want - total)
                                        if (n <= 0) break
                                        total += n
                                    }
                                    total
                                } catch (_: IOException) {
                                    throw ErrnoException("onRead", OsConstants.EIO)
                                }
                            }

                            override fun onRelease() {
                                runCatching { randomAccess.close() }
                            }
                        },
                        ensureProxyHandler()
                    )
                } catch (t: Throwable) {
                    runCatching { randomAccess.close() }
                    throw t
                }
            } else {
                randomAccess?.let { runCatching { it.close() } }
            }

            // Streaming pipe fallback for providers without random access
            val pipe = ParcelFileDescriptor.createReliablePipe()
            val readEnd = pipe[0]
            val writeEnd = pipe[1]
            pipeExecutor.execute {
                val out = ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)
                var cleanEof = false
                try {
                    runBlocking(Dispatchers.IO) {
                        fs.openInputStream(decoded.path).use { input ->
                            val buf = ByteArray(32 * 1024)
                            while (signal?.isCanceled != true) {
                                val n = input.read(buf)
                                if (n < 0) { cleanEof = true; break }
                                if (n > 0) out.write(buf, 0, n)
                            }
                            out.flush()
                        }
                    }
                    if (cleanEof) {
                        runCatching { out.close() }
                    } else {
                        // Cancelled mid-stream: signal an error instead of a clean EOF so the reader never sees a truncated file as complete.
                        runCatching { writeEnd.closeWithError("Read cancelled") }
                    }
                } catch (_: Throwable) {
                    runCatching { writeEnd.closeWithError("Stream read failed") }
                    runCatching { out.close() }
                }
            }
            return readEnd
        }

        if (mount.isReadOnly) {
            throw FileNotFoundException("This mount is read-only.")
        }
        val append = accessMode.contains("wa") || accessMode.contains('a')
        val pipe = ParcelFileDescriptor.createReliablePipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        pipeExecutor.execute {
            val input = ParcelFileDescriptor.AutoCloseInputStream(readEnd)
            try {
                runBlocking(Dispatchers.IO) {
                    val mime = ExplorerPathUtils.guessMimeType(decoded.path.substringAfterLast('/'), false)
                    var completed = false
                    var streamOpened = false
                    try {
                        fs.openOutputStream(decoded.path, mimeType = mime, append = append).use { out ->
                            streamOpened = true
                            val buf = ByteArray(32 * 1024)
                            while (signal?.isCanceled != true) {
                                val n = input.read(buf)
                                if (n < 0) { completed = true; break }
                                if (n > 0) out.write(buf, 0, n)
                            }
                            out.flush()
                        }
                    } finally {
                        // A cancelled or failed overwrite must not leave a truncated file looking like a finished save.
                        if (streamOpened && !completed && !append) runCatching { fs.delete(decoded.path, recursive = false) }
                    }
                }
                ExplorerPathUtils.parentPath(decoded.path, mount.rootPath)?.let { parentPath ->
                    notifyChildrenChanged(SafDocumentIdCodec.encode(mount.mountId, parentPath))
                }
                runCatching { input.close() }
            } catch (_: Throwable) {
                runCatching { readEnd.closeWithError("Stream write failed") }
                runCatching { input.close() }
            }
        }
        return writeEnd
    }

    private fun addNodeRow(
        cursor: MatrixCursor,
        cols: Array<out String>,
        mount: ExplorerMount,
        node: ExplorerNode
    ) {
        val docId = SafDocumentIdCodec.encode(mount.mountId, node.path)
        val mime = if (node.isDirectory) {
            DocumentsContract.Document.MIME_TYPE_DIR
        } else {
            node.mimeType.ifBlank { "application/octet-stream" }
        }
        var flags = 0
        if (!mount.isReadOnly && node.isWritable) {
            flags = flags or DocumentsContract.Document.FLAG_SUPPORTS_DELETE or
                DocumentsContract.Document.FLAG_SUPPORTS_RENAME
            flags = if (node.isDirectory) {
                flags or DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
            } else {
                flags or DocumentsContract.Document.FLAG_SUPPORTS_WRITE
            }
        }
        val row = cursor.newRow()
        for (col in cols) {
            when (col) {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> row.add(docId)
                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> row.add(node.name)
                DocumentsContract.Document.COLUMN_SIZE -> row.add(if (node.isDirectory) 0L else node.sizeBytes)
                DocumentsContract.Document.COLUMN_MIME_TYPE -> row.add(mime)
                DocumentsContract.Document.COLUMN_LAST_MODIFIED -> row.add(node.lastModifiedMs)
                DocumentsContract.Document.COLUMN_FLAGS -> row.add(flags)
                else -> row.add(null)
            }
        }
    }

    private fun notifyChildrenChanged(parentDocumentId: String?) {
        val ctx = context ?: return
        if (parentDocumentId.isNullOrBlank()) return
        runCatching {
            val uri = DocumentsContract.buildChildDocumentsUri(authorityFor(ctx), parentDocumentId)
            ctx.contentResolver.notifyChange(uri, null)
        }
    }

    companion object {
        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_SUMMARY,
            DocumentsContract.Root.COLUMN_ICON,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES,
            DocumentsContract.Root.COLUMN_CAPACITY_BYTES
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS
        )

        fun authorityFor(context: Context): String = "${context.packageName}.documents"

        fun notifyRootsChanged(context: Context) {
            runCatching {
                val uri = DocumentsContract.buildRootsUri(authorityFor(context))
                context.contentResolver.notifyChange(uri, null)
            }
        }
    }
}
