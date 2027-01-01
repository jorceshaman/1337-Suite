package com.danielsapps.suite1337.ui.backup.telephony

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupConfig
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupConfigRepository
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupCoordinator
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupFileInfo
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupPackageFormat
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupTargetRef
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupType
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupWorkScheduler
import com.danielsapps.suite1337.core.backup.telephony.TelephonyQrWebDropServer
import com.danielsapps.suite1337.core.backup.telephony.TelephonyRetentionMode
import com.danielsapps.suite1337.core.backup.telephony.TelephonyScheduleCadence
import com.danielsapps.suite1337.core.backup.telephony.role.SmsRolePurpose
import com.danielsapps.suite1337.core.backup.telephony.role.TemporarySmsRoleController
import com.danielsapps.suite1337.core.backup.telephony.role.TelephonyPermissionHelper
import com.danielsapps.suite1337.core.backup.telephony.role.TelephonyPermissionSnapshot
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.system.permissions.PermissionPrivilegedController
import com.danielsapps.suite1337.core.ui.UiText
import java.io.File
import java.util.Arrays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface PendingRoleAction {
    data class Restore(val info: TelephonyBackupFileInfo) : PendingRoleAction
    data object BackupProtectedRcs : PendingRoleAction
    data class FreeUpSpace(val olderThanDays: Int, val includeCalls: Boolean) : PendingRoleAction
}

data class TelephonyBackupUiState(
    val config: TelephonyBackupConfig = TelephonyBackupConfig(),
    val permissions: TelephonyPermissionSnapshot = TelephonyPermissionSnapshot(),
    val availableMounts: List<ExplorerMount> = emptyList(),
    val discoveredBackups: List<TelephonyBackupFileInfo> = emptyList(),
    val isBusy: Boolean = false,
    val statusText: String = "",
    val snackbarMessage: UiText? = null,
    val isHoldingSmsRole: Boolean = false,
    val previousDefaultSmsLabel: String? = null,
    val qrActiveUrl: String? = null,
    val qrBitmap: Bitmap? = null,
    val restorePasswordPromptInfo: TelephonyBackupFileInfo? = null
)

class TelephonyBackupViewModel(
    private val appContext: Context,
    private val configRepository: TelephonyBackupConfigRepository,
    private val coordinator: TelephonyBackupCoordinator,
    private val roleController: TemporarySmsRoleController,
    private val mountRegistry: MountRegistry,
    private val settingsPreferences: AppSettingsPreferences,
    private val privilegedController: PermissionPrivilegedController
) : ViewModel() {

    private val _uiState = MutableStateFlow(TelephonyBackupUiState())
    val uiState: StateFlow<TelephonyBackupUiState> = _uiState.asStateFlow()

    private var requestedPermissionsOnce = false
    private var qrServer: TelephonyQrWebDropServer? = null
    private var pendingRoleAction: PendingRoleAction? = null

    init {
        viewModelScope.launch {
            val loaded = configRepository.awaitLoadedConfig()
            _uiState.update { it.copy(config = loaded) }
            refreshMounts()
            refreshDiscoveredBackups()
        }
        viewModelScope.launch {
            configRepository.configFlow.collect { cfg ->
                _uiState.update { it.copy(config = cfg) }
            }
        }
        viewModelScope.launch {
            mountRegistry.mounts.collect { mounts ->
                _uiState.update { it.copy(availableMounts = mounts) }
            }
        }
    }

    fun refreshPermissionsAndRole(activity: Activity? = null) {
        val snap = TelephonyPermissionHelper.evaluate(
            context = appContext,
            activity = activity,
            requestedOnce = requestedPermissionsOnce,
            privilegedController = privilegedController
        )
        val holding = roleController.isRoleHeld()
        if (!holding && roleController.areAnyComponentsEnabled()) {
            roleController.releaseAndDisableComponents(forceDisable = false)
        }
        _uiState.update {
            it.copy(
                permissions = snap,
                isHoldingSmsRole = holding,
                previousDefaultSmsLabel = roleController.previousDefaultSmsLabel
            )
        }
    }

    fun markPermissionsRequested(activity: Activity?) {
        requestedPermissionsOnce = true
        refreshPermissionsAndRole(activity)
    }

    fun grantPermissionsViaPrivileged(activity: Activity?) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val (count, err) = TelephonyPermissionHelper.grantAllViaPrivileged(appContext, privilegedController)
            refreshPermissionsAndRole(activity)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    snackbarMessage = if (count > 0) UiText.StringResource(R.string.telephony_backup_perm_ok)
                    else UiText.DynamicString(err ?: "Shizuku / Root grant failed")
                )
            }
        }
    }

    fun refreshMounts() {
        viewModelScope.launch {
            runCatching { mountRegistry.refreshMounts() }
            _uiState.update { it.copy(availableMounts = mountRegistry.mounts.value) }
        }
    }

    fun refreshDiscoveredBackups() {
        viewModelScope.launch {
            val found = runCatching { coordinator.discoverBackupsAcrossTargets() }.getOrDefault(emptyList())
            _uiState.update { it.copy(discoveredBackups = found) }
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun updateBackupType(type: TelephonyBackupType) = mutateConfig { it.copy(backupType = type) }
    fun updatePackageFormat(format: TelephonyBackupPackageFormat) = mutateConfig { it.copy(packageFormat = format) }
    fun updateSchedule(cadence: TelephonyScheduleCadence, intervalHours: Int = _uiState.value.config.scheduleIntervalHours) =
        mutateConfig {
            it.copy(
                scheduleCadence = cadence,
                scheduleIntervalHours = intervalHours.coerceIn(1, 168)
            )
        }
    fun updateRetention(mode: TelephonyRetentionMode, keepDays: Int = _uiState.value.config.retentionKeepDays, keepLatest: Int = _uiState.value.config.retentionKeepLatestCount) =
        mutateConfig {
            it.copy(
                retentionMode = mode,
                retentionKeepDays = keepDays.coerceIn(1, 3650),
                retentionKeepLatestCount = keepLatest.coerceIn(1, 365)
            )
        }
    fun updateWifiOnly(enabled: Boolean) = mutateConfig { it.copy(requireWifiForRemote = enabled) }
    fun updateChargingOnly(enabled: Boolean) = mutateConfig { it.copy(requireCharging = enabled) }
    fun updateFilter(
        includeSms: Boolean,
        includeMms: Boolean,
        includeMmsMedia: Boolean,
        includeCalls: Boolean,
        whitelistCsv: String
    ) {
        val addrs = whitelistCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        mutateConfig { cur ->
            cur.copy(
                filter = cur.filter.copy(
                    includeSms = includeSms,
                    includeMms = includeMms,
                    includeMmsMedia = includeMmsMedia,
                    includeCalls = includeCalls,
                    allowedAddresses = addrs
                )
            )
        }
    }

    fun addTarget(target: TelephonyBackupTargetRef) = mutateConfig { cur ->
        val next = (cur.targets + target).distinctBy { "${it.mountId}::${it.folderPath}" }
        cur.copy(targets = next)
    }

    fun removeTarget(target: TelephonyBackupTargetRef) = mutateConfig { cur ->
        val next = cur.targets.filterNot { it.mountId == target.mountId && it.folderPath == target.folderPath }
        cur.copy(targets = next.ifEmpty { listOf(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET) })
    }

    fun applyRecommendedSetup() {
        viewModelScope.launch {
            val updated = configRepository.applyRecommendedSetup(
                cadence = TelephonyScheduleCadence.DAILY,
                targets = _uiState.value.config.targets.ifEmpty { listOf(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET) },
                keepLatestCount = 7
            )
            syncWorkScheduler(updated)
            _uiState.update {
                it.copy(snackbarMessage = UiText.StringResource(R.string.telephony_backup_recommended_applied))
            }
        }
    }

    fun saveSchedulePassphrase(passphrase: CharArray?) {
        viewModelScope.launch {
            configRepository.saveSchedulePassphrase(passphrase)
            passphrase?.let { Arrays.fill(it, '\u0000') }
        }
    }

    fun runBackupNow(explicitPassphrase: CharArray? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusText = "") }
            val pwd = explicitPassphrase?.copyOf() ?: if (_uiState.value.config.packageFormat.requiresPassword) {
                configRepository.readSchedulePassphrase()
            } else null
            try {
                val summary = coordinator.runBackup(
                    config = _uiState.value.config,
                    explicitPassphrase = pwd,
                    onStatus = { msg -> _uiState.update { it.copy(statusText = msg) } }
                )
                refreshDiscoveredBackups()
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusText = "",
                        snackbarMessage = if (summary.errorSummary != null && summary.targetsUploaded == 0) {
                            UiText.DynamicString(summary.errorSummary)
                        } else {
                            UiText.StringResource(
                                R.string.telephony_backup_done_summary,
                                summary.smsBackedUp,
                                summary.mmsBackedUp,
                                summary.callsBackedUp,
                                summary.targetsUploaded
                            )
                        }
                    )
                }
            } finally {
                pwd?.let { Arrays.fill(it, '\u0000') }
                explicitPassphrase?.let { Arrays.fill(it, '\u0000') }
            }
        }
    }

    fun prepareRoleRequestIntent(purpose: SmsRolePurpose, action: PendingRoleAction? = null): Intent? {
        pendingRoleAction = action
        return roleController.enableComponentsAndPrepareRoleRequest(purpose)
    }

    fun onRoleActivityResult(activity: Activity?) {
        refreshPermissionsAndRole(activity)
        val action = pendingRoleAction ?: return
        pendingRoleAction = null
        val holding = roleController.isRoleHeld()
        when (action) {
            is PendingRoleAction.Restore -> executeRestoreForInfo(action.info, null)
            PendingRoleAction.BackupProtectedRcs -> runBackupNow()
            is PendingRoleAction.FreeUpSpace -> {
                if (holding) {
                    freeUpPhoneSpace(action.olderThanDays, action.includeCalls)
                } else {
                    roleController.releaseAndDisableComponents(forceDisable = false)
                }
            }
        }
    }

    fun createSwitchBackDefaultSmsIntent(): Intent? =
        roleController.createRestorePreviousDefaultSmsIntent()

    fun releaseRoleComponentsIfNotHeld() {
        roleController.releaseAndDisableComponents(forceDisable = false)
        _uiState.update { it.copy(isHoldingSmsRole = roleController.isRoleHeld()) }
    }

    fun dismissRestorePasswordPrompt() {
        _uiState.update { it.copy(restorePasswordPromptInfo = null) }
    }

    fun executeRestoreForInfo(info: TelephonyBackupFileInfo, passphrase: CharArray?) {
        viewModelScope.launch {
            val passCopy = passphrase?.copyOf()
            passphrase?.let { Arrays.fill(it, '\u0000') }
            _uiState.update { it.copy(isBusy = true, restorePasswordPromptInfo = null) }
            try {
                val file = coordinator.stageRemoteBackupToLocal(info)
                val res = coordinator.restoreFromBackupFile(
                    sourceFile = file,
                    passphrase = passCopy,
                    onStatus = { msg -> _uiState.update { it.copy(statusText = msg) } }
                )
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusText = "",
                        snackbarMessage = UiText.StringResource(
                            R.string.telephony_backup_restore_done,
                            res.smsRestored,
                            res.mmsRestored,
                            res.callsRestored,
                            res.smsSkippedDuplicates + res.mmsSkippedDuplicates + res.callsSkippedDuplicates
                        )
                    )
                }
            } catch (_: ArchivePasswordRequiredException) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusText = "",
                        restorePasswordPromptInfo = info
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusText = "",
                        snackbarMessage = UiText.DynamicString(t.message ?: "Restore failed")
                    )
                }
            } finally {
                passCopy?.let { Arrays.fill(it, '\u0000') }
                if (!roleController.isRoleHeld()) {
                    roleController.releaseAndDisableComponents(forceDisable = false)
                }
            }
        }
    }

    fun freeUpPhoneSpace(olderThanDays: Int, includeCalls: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val cutoffMs = System.currentTimeMillis() - olderThanDays.toLong() * 86_400_000L
            runCatching {
                coordinator.freeUpPhoneSpaceOlderThan(cutoffMs, includeCalls)
            }.onSuccess { (smsDel, mmsDel, callsDel) ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        snackbarMessage = UiText.StringResource(
                            R.string.telephony_backup_deleted_done,
                            smsDel,
                            mmsDel,
                            callsDel
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        snackbarMessage = UiText.DynamicString(err.message ?: "Cleanup failed")
                    )
                }
            }
        }
    }

    fun startQrWebDrop() {
        viewModelScope.launch {
            if (!LocalNetworkPermissionCoordinator.isGranted(appContext)) {
                _uiState.update {
                    it.copy(snackbarMessage = UiText.StringResource(R.string.error_local_network_permission_required))
                }
                return@launch
            }
            val cfg = _uiState.value.config
            val files = withContext(Dispatchers.IO) {
                val localDir = File(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET.folderPath)
                val out = mutableListOf<File>()
                if (cfg.lastVerifiedSmsFileName.isNotBlank()) {
                    File(localDir, cfg.lastVerifiedSmsFileName).takeIf { it.isFile }?.let(out::add)
                }
                if (cfg.lastVerifiedCallsFileName.isNotBlank()) {
                    File(localDir, cfg.lastVerifiedCallsFileName).takeIf { it.isFile }?.let(out::add)
                }
                if (out.isEmpty()) {
                    localDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }?.take(4)?.let(out::addAll)
                }
                out
            }
            if (files.isEmpty()) {
                _uiState.update { it.copy(snackbarMessage = UiText.StringResource(R.string.telephony_backup_no_files)) }
                return@launch
            }
            stopQrWebDrop()
            val server = TelephonyQrWebDropServer(files)
            val url = withContext(Dispatchers.IO) { server.start() }
            val bmp = withContext(Dispatchers.Default) { renderQrBitmap(url, 512) }
            qrServer = server
            _uiState.update { it.copy(qrActiveUrl = url, qrBitmap = bmp) }
        }
    }

    fun stopQrWebDrop() {
        runCatching { qrServer?.close() }
        qrServer = null
        _uiState.update { it.copy(qrActiveUrl = null, qrBitmap = null) }
    }

    fun collectLatestLocalBackupUris(): List<Uri> {
        val cfg = _uiState.value.config
        val localDir = File(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET.folderPath)
        val candidates = listOf(cfg.lastVerifiedSmsFileName, cfg.lastVerifiedCallsFileName)
            .filter { it.isNotBlank() }
            .map { File(localDir, it) }
            .filter { it.isFile }
        return candidates.map { Uri.fromFile(it) }
    }

    private fun mutateConfig(transform: (TelephonyBackupConfig) -> TelephonyBackupConfig) {
        viewModelScope.launch {
            val updated = configRepository.updateConfig(transform)
            syncWorkScheduler(updated)
        }
    }

    private suspend fun syncWorkScheduler(config: TelephonyBackupConfig) {
        val s = settingsPreferences.awaitLoadedSettings()
        TelephonyBackupWorkScheduler.syncSchedule(
            context = appContext,
            config = config,
            isFeatureVisible = s.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
                s.isFeatureVisible(AppFeature.SMS_CALL_BACKUP)
        )
    }

    override fun onCleared() {
        super.onCleared()
        stopQrWebDrop()
    }

    private fun renderQrBitmap(content: String, sizePx: Int): Bitmap {
        val matrix = TelephonyQrWebDropServer.encodeQrMatrix(content, sizePx)
        val ints = IntArray(matrix.size) { if (matrix[it]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(ints, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    }

    companion object {
        fun factory(
            context: Context,
            configRepository: TelephonyBackupConfigRepository,
            coordinator: TelephonyBackupCoordinator,
            roleController: TemporarySmsRoleController,
            mountRegistry: MountRegistry,
            settingsPreferences: AppSettingsPreferences,
            privilegedController: PermissionPrivilegedController
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TelephonyBackupViewModel(
                    appContext = context.applicationContext,
                    configRepository = configRepository,
                    coordinator = coordinator,
                    roleController = roleController,
                    mountRegistry = mountRegistry,
                    settingsPreferences = settingsPreferences,
                    privilegedController = privilegedController
                ) as T
        }
    }
}
