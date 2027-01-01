package com.danielsapps.suite1337.core.explorer.privileged

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

enum class ShizukuStatus(val label: String) {
    DISABLED("Opt-In Disabled"),
    NOT_RUNNING("Shizuku Service Not Running"),
    PERMISSION_REQUIRED("Permission Required"),
    CONNECTING("Connecting UserService…"),
    CONNECTED("Connected (ADB / Shell)"),
    ERROR("Connection Error")
}

interface ShizukuGateway {
    suspend fun listDirectory(path: String, includeHidden: Boolean): List<ShizukuRemoteEntry>
    suspend fun stat(path: String): ShizukuRemoteEntry?
    suspend fun inspectPosix(path: String): ShizukuRemotePosix?
    suspend fun openReadFd(path: String): ParcelFileDescriptor
    suspend fun openWriteFd(path: String, append: Boolean): ParcelFileDescriptor
    suspend fun createDirectory(parentPath: String, name: String): ShizukuRemoteEntry
    suspend fun rename(path: String, newName: String): ShizukuRemoteEntry
    suspend fun delete(path: String, recursive: Boolean): Boolean
    suspend fun chmod(path: String, octalMode: Int, recursive: Boolean): Boolean
    suspend fun getStatFs(path: String): Pair<Long, Long>?
    suspend fun readProcMounts(): List<ProcMountEntry>
}

data class ShizukuRemoteEntry(
    val path: String,
    val name: String,
    val kind: ExplorerNodeKind,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val hasNomedia: Boolean,
    val isReadable: Boolean,
    val isWritable: Boolean,
    val childCountHint: Int?,
    val modeOctal: Int?,
    val permissionsLabel: String?,
    val ownerGroupLabel: String?,
    val symlinkTarget: String?
)

data class ShizukuRemotePosix(
    val path: String,
    val kind: ExplorerNodeKind,
    val modeRaw: Int,
    val uid: Int,
    val gid: Int,
    val ownerName: String,
    val groupName: String,
    val symlinkTarget: String?
)

/**
 * Strictly opt-in Shizuku manager. Never triggers `Shizuku.requestPermission` or binds
 * `ShizukuFileUserService` at startup unless the user explicitly enables Shizuku in Settings.
 */
class ShizukuPrivilegeManager(
    private val context: Context,
    private val onConnectionChanged: () -> Unit = {}
) : ShizukuGateway {

    private val mutex = Mutex()

    private val _status = MutableStateFlow(ShizukuStatus.DISABLED)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private val _serviceUid = MutableStateFlow<Int?>(null)
    val serviceUid: StateFlow<Int?> = _serviceUid.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var optInEnabled = false

    @Volatile
    private var userService: IShizukuFileService? = null

    @Volatile
    private var pendingBindDeferred: CompletableDeferred<IShizukuFileService?>? = null

    private val activeCalls = AtomicInteger(0)
    @Volatile
    private var lastUsedAtMs: Long = 0L

    private var listenersRegistered = false

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuFileUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_fs")
            .debuggable(false)
            .version(2)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = service?.let { IShizukuFileService.Stub.asInterface(it) }
            userService = stub
            if (stub != null) {
                _serviceUid.value = runCatching { stub.uid }.getOrNull()
                _status.value = ShizukuStatus.CONNECTED
                _lastError.value = null
            } else {
                _status.value = ShizukuStatus.ERROR
            }
            pendingBindDeferred?.complete(stub)
            pendingBindDeferred = null
            onConnectionChanged()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            userService = null
            _serviceUid.value = null
            pendingBindDeferred?.complete(null)
            pendingBindDeferred = null
            refreshStatusOnly()
            onConnectionChanged()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (!optInEnabled) return@OnBinderReceivedListener
        refreshStatusOnly()
        onConnectionChanged()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        userService = null
        _serviceUid.value = null
        refreshStatusOnly()
        onConnectionChanged()
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != REQUEST_CODE_SHIZUKU || !optInEnabled) return@OnRequestPermissionResultListener
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            _lastError.value = null
            refreshStatusOnly()
            onConnectionChanged()
        } else {
            _status.value = ShizukuStatus.PERMISSION_REQUIRED
            _lastError.value = context.getString(R.string.privileged_shizuku_perm_denied)
        }
    }

    fun isShizukuAppInstalled(): Boolean {
        val pm = context.packageManager
        return runCatching { pm.getPackageInfo("moe.shizuku.privileged.api", 0) }.isSuccess ||
            runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    }

    fun setOptInEnabled(enabled: Boolean) {
        optInEnabled = enabled
        if (!enabled) {
            disconnect()
            return
        }
        registerListenersIfNeeded()
        refreshStatusOnly()
    }

    fun refreshStatusOnly() {
        if (!optInEnabled) {
            _status.value = ShizukuStatus.DISABLED
            return
        }
        if (userService != null && runCatching { userService?.asBinder()?.isBinderAlive == true }.getOrDefault(false)) {
            _status.value = ShizukuStatus.CONNECTED
            return
        }
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            _status.value = ShizukuStatus.NOT_RUNNING
            return
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        _status.value = if (granted) ShizukuStatus.CONNECTING else ShizukuStatus.PERMISSION_REQUIRED
    }

    fun requestPermissionIfNeeded(): Boolean {
        if (!optInEnabled) return false
        registerListenersIfNeeded()
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            _status.value = ShizukuStatus.NOT_RUNNING
            _lastError.value = context.getString(R.string.privileged_shizuku_start_adb)
            return false
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) return true
        Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
        return false
    }

    suspend fun connectIfPermitted(): Boolean = withContext(Dispatchers.IO) {
        if (!optInEnabled) {
            _status.value = ShizukuStatus.DISABLED
            return@withContext false
        }
        registerListenersIfNeeded()
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            _status.value = ShizukuStatus.NOT_RUNNING
            return@withContext false
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) {
            _status.value = ShizukuStatus.PERMISSION_REQUIRED
            return@withContext false
        }
        ensureServiceConnected() != null
    }

    fun disconnect() {
        runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
        userService = null
        _serviceUid.value = null
        pendingBindDeferred?.complete(null)
        pendingBindDeferred = null
        unregisterListenersIfNeeded()
        _status.value = if (optInEnabled) ShizukuStatus.NOT_RUNNING else ShizukuStatus.DISABLED
        _lastError.value = null
        onConnectionChanged()
    }

    /**
     * Unbinds the Shizuku UserService after inactivity while preserving the user's opt-in state,
     * so opening a privileged tab later rebinds seamlessly on demand.
     */
    fun disconnectIfIdle(
        idleTtlMs: Long = 300_000L,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val current = userService ?: return false
        if (activeCalls.get() > 0) return false
        if (idleTtlMs > 0L && (nowMs - lastUsedAtMs) < idleTtlMs) return false
        runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
        if (userService === current) {
            userService = null
        }
        _serviceUid.value = null
        pendingBindDeferred?.complete(null)
        pendingBindDeferred = null
        refreshStatusOnly()
        onConnectionChanged()
        return true
    }

    private fun registerListenersIfNeeded() {
        if (listenersRegistered) return
        listenersRegistered = true
        runCatching { Shizuku.addBinderReceivedListener(binderReceivedListener) }
        runCatching { Shizuku.addBinderDeadListener(binderDeadListener) }
        runCatching { Shizuku.addRequestPermissionResultListener(permissionResultListener) }
    }

    private fun unregisterListenersIfNeeded() {
        if (!listenersRegistered) return
        listenersRegistered = false
        runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
        runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionResultListener) }
    }

    private suspend fun ensureServiceConnected(): IShizukuFileService? = mutex.withLock {
        if (!optInEnabled) return null
        val existing = userService
        if (existing != null && runCatching { existing.asBinder().isBinderAlive }.getOrDefault(false)) {
            _status.value = ShizukuStatus.CONNECTED
            return existing
        }
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            _status.value = ShizukuStatus.NOT_RUNNING
            return null
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) {
            _status.value = ShizukuStatus.PERMISSION_REQUIRED
            return null
        }

        _status.value = ShizukuStatus.CONNECTING
        val deferred = CompletableDeferred<IShizukuFileService?>()
        pendingBindDeferred = deferred
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (t: Throwable) {
            pendingBindDeferred = null
            _status.value = ShizukuStatus.ERROR
            _lastError.value = context.getString(R.string.privileged_shizuku_bind_failed)
            return null
        }

        val bound = withTimeoutOrNull(8_000L) { deferred.await() }
        if (bound == null) {
            pendingBindDeferred = null
            _status.value = ShizukuStatus.ERROR
            _lastError.value = context.getString(R.string.privileged_shizuku_timeout)
        }
        return bound
    }

    private suspend fun requireService(): IShizukuFileService {
        return ensureServiceConnected()
            ?: throw IOException(_lastError.value ?: context.getString(R.string.privileged_shizuku_unavailable))
    }

    private suspend fun <T> withService(block: (IShizukuFileService) -> T): T = withContext(Dispatchers.IO) {
        activeCalls.incrementAndGet()
        lastUsedAtMs = System.currentTimeMillis()
        try {
            val svc = requireService()
            try {
                block(svc)
            } catch (e: RemoteException) {
                throw IOException("Shizuku IPC failed: ${e.message ?: e.javaClass.simpleName}", e)
            }
        } finally {
            lastUsedAtMs = System.currentTimeMillis()
            activeCalls.decrementAndGet().coerceAtLeast(0)
        }
    }

    override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ShizukuRemoteEntry> {
        return withService { svc ->
            val pfd = svc.listDirectoryPipe(path, includeHidden)
            val entries = mutableListOf<ShizukuRemoteEntry>()
            BufferedReader(
                InputStreamReader(ParcelFileDescriptor.AutoCloseInputStream(pfd), StandardCharsets.UTF_8)
            ).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    parseEntryJson(line)?.let { entries += it }
                }
            }
            entries
        }
    }

    override suspend fun stat(path: String): ShizukuRemoteEntry? {
        return withService { svc ->
            val raw = svc.statJson(path) ?: return@withService null
            parseEntryJson(raw)
        }
    }

    override suspend fun inspectPosix(path: String): ShizukuRemotePosix? {
        return withService { svc ->
            val raw = svc.inspectPosixJson(path) ?: return@withService null
            val obj = JSONObject(raw)
            ShizukuRemotePosix(
                path = obj.getString("path"),
                kind = ExplorerNodeKind.valueOf(obj.getString("kind")),
                modeRaw = obj.getInt("mode"),
                uid = obj.getInt("uid"),
                gid = obj.getInt("gid"),
                ownerName = obj.getString("owner"),
                groupName = obj.getString("group"),
                symlinkTarget = obj.optString("symlinkTarget").takeIf { it.isNotBlank() }
            )
        }
    }

    override suspend fun openReadFd(path: String): ParcelFileDescriptor =
        withService { svc -> svc.openReadFd(path) }

    override suspend fun openWriteFd(path: String, append: Boolean): ParcelFileDescriptor =
        withService { svc -> svc.openWriteFd(path, append) }

    override suspend fun createDirectory(parentPath: String, name: String): ShizukuRemoteEntry {
        return withService { svc ->
            parseEntryJson(svc.createDirectoryJson(parentPath, name))
                ?: throw IOException("Invalid directory response from Shizuku.")
        }
    }

    override suspend fun rename(path: String, newName: String): ShizukuRemoteEntry {
        return withService { svc ->
            parseEntryJson(svc.renameJson(path, newName))
                ?: throw IOException("Invalid rename response from Shizuku.")
        }
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        withService { svc -> svc.deletePath(path, recursive) }

    override suspend fun chmod(path: String, octalMode: Int, recursive: Boolean): Boolean =
        withService { svc -> svc.chmodPath(path, octalMode, recursive) }

    override suspend fun getStatFs(path: String): Pair<Long, Long>? = withService { svc ->
        val arr = svc.getStatFs(path) ?: return@withService null
        if (arr.size >= 2) arr[0] to arr[1] else null
    }

    val isActivelyAuthorized: Boolean
        get() = optInEnabled && _status.value == ShizukuStatus.CONNECTED

    suspend fun silentInstallApks(
        apkFiles: List<File>,
        allowDowngrade: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isActivelyAuthorized) {
            return@withContext Result.failure(IllegalStateException("Shizuku is not currently authorized."))
        }
        runCatching {
            val openFds = mutableListOf<ParcelFileDescriptor>()
            try {
                val sizes = LongArray(apkFiles.size)
                val names = Array(apkFiles.size) { idx -> apkFiles[idx].name }
                apkFiles.forEachIndexed { idx, file ->
                    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    openFds += pfd
                    sizes[idx] = file.length().coerceAtLeast(0L)
                }
                val raw = withService { svc ->
                    svc.installPackageSessionFromFdsWithFlags(openFds.toTypedArray(), sizes, names, allowDowngrade)
                }
                val json = JSONObject(raw)
                if (json.optBoolean("ok", false)) {
                    json.optString("output").ifBlank { "Success" }
                } else {
                    throw IOException(json.optString("error").ifBlank { "Shizuku package install failed." })
                }
            } finally {
                openFds.forEach { runCatching { it.close() } }
            }
        }
    }

    suspend fun runPackageCommand(action: String, packageName: String): Result<String> = withContext(Dispatchers.IO) {
        if (!isActivelyAuthorized) {
            return@withContext Result.failure(IllegalStateException("Shizuku is not currently authorized."))
        }
        runCatching {
            val raw = withService { svc -> svc.runPackageCommand(action, packageName) }
            val json = JSONObject(raw)
            if (json.optBoolean("ok", false)) {
                json.optString("output").ifBlank { "Success" }
            } else {
                throw IOException(json.optString("error").ifBlank { "Shizuku package command failed." })
            }
        }
    }

    suspend fun trimCaches(desiredFreeBytes: Long = 999_999_999_999L): Result<String> = withContext(Dispatchers.IO) {
        if (!isActivelyAuthorized) {
            return@withContext Result.failure(IllegalStateException("Shizuku is not currently authorized."))
        }
        runCatching {
            val raw = withService { svc -> svc.trimCaches(desiredFreeBytes) }
            val json = JSONObject(raw)
            if (json.optBoolean("ok", false)) {
                json.optString("output").ifBlank { "Success" }
            } else {
                throw IOException(json.optString("error").ifBlank { "Shizuku trim-caches failed." })
            }
        }
    }

    suspend fun runPermissionCommand(
        action: String,
        packageName: String,
        target: String,
        mode: String = "",
        userId: Int = 0
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isActivelyAuthorized) {
            return@withContext Result.failure(IllegalStateException("Shizuku is not currently authorized."))
        }
        runCatching {
            val raw = withService { svc -> svc.runPermissionCommand(action, packageName, target, mode, userId) }
            val json = JSONObject(raw)
            if (json.optBoolean("ok", false)) {
                json.optString("output").ifBlank { "Success" }
            } else {
                throw IOException(json.optString("error").ifBlank { "Shizuku permission command failed." })
            }
        }
    }

    suspend fun openLogcatStream(
        minPriority: String = "V",
        tagFilter: String = "",
        pidFilter: Int = -1
    ): java.io.InputStream = withService { svc ->
        val pfd = svc.openLogcatPipe(minPriority, tagFilter, pidFilter)
        ParcelFileDescriptor.AutoCloseInputStream(pfd)
    }

    override suspend fun readProcMounts(): List<ProcMountEntry> = withContext(Dispatchers.IO) {
        val raw = runCatching { File("/proc/mounts").readText() }.getOrDefault("")
        SystemPartitionSafeguard.parseProcMounts(raw)
    }

    private fun parseEntryJson(raw: String): ShizukuRemoteEntry? {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val path = ExplorerPathUtils.normalizePath(obj.optString("path"))
        if (path.isBlank()) return null
        val kind = runCatching { ExplorerNodeKind.valueOf(obj.optString("kind")) }
            .getOrDefault(ExplorerNodeKind.FILE)
        return ShizukuRemoteEntry(
            path = path,
            name = obj.optString("name").ifBlank { path.substringAfterLast('/') },
            kind = kind,
            sizeBytes = obj.optLong("sizeBytes", 0L).coerceAtLeast(0L),
            lastModifiedMs = obj.optLong("lastModifiedMs", 0L).coerceAtLeast(0L),
            hasNomedia = obj.optBoolean("hasNomedia", false),
            isReadable = obj.optBoolean("isReadable", true),
            isWritable = obj.optBoolean("isWritable", true),
            childCountHint = if (obj.has("childCount")) obj.optInt("childCount") else null,
            modeOctal = if (obj.has("mode")) obj.optInt("mode") and 0xFFF else null,
            permissionsLabel = obj.optString("permLabel").takeIf { it.isNotBlank() },
            ownerGroupLabel = obj.optString("ownerGroup").takeIf { it.isNotBlank() },
            symlinkTarget = obj.optString("symlinkTarget").takeIf { it.isNotBlank() }
        )
    }

    companion object {
        private const val REQUEST_CODE_SHIZUKU = 0x1337
    }
}
