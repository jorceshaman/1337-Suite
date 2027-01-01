package com.danielsapps.suite1337.ui.security.keepass

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.security.keepass.KeePassBinaryAttachment
import com.danielsapps.suite1337.core.security.keepass.KeePassConflictException
import com.danielsapps.suite1337.core.security.keepass.KeePassConflictResolution
import com.danielsapps.suite1337.core.security.keepass.KeePassCustomField
import com.danielsapps.suite1337.core.security.keepass.KeePassEntry
import com.danielsapps.suite1337.core.security.keepass.KeePassFormatVersion
import com.danielsapps.suite1337.core.security.keepass.KeePassGroup
import com.danielsapps.suite1337.core.security.keepass.KeePassIntegrityException
import com.danielsapps.suite1337.core.security.keepass.KeePassInvalidCredentialsException
import com.danielsapps.suite1337.core.security.keepass.KeePassOuterCipher
import com.danielsapps.suite1337.core.security.keepass.KeePassVaultBookmark
import com.danielsapps.suite1337.core.security.keepass.KeePassVaultRepository
import com.danielsapps.suite1337.core.security.keepass.ProtectedSecretValue
import com.danielsapps.suite1337.core.security.keepass.TotpGenerator
import com.danielsapps.suite1337.core.security.keepass.TotpSnapshot
import com.danielsapps.suite1337.core.security.keepass.UnlockedVaultSummary
import com.danielsapps.suite1337.core.security.keepass.autofill.KeePassAutofillComponentController
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.ui.UiText
import java.io.ByteArrayOutputStream
import java.util.Arrays
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class KeePassEntryDisplayItem(
    val groupUuid: UUID,
    val entry: KeePassEntry,
    val totpSnapshot: TotpSnapshot?,
    val isInRecycleBin: Boolean
)

data class KeePassVaultUiState(
    val bookmarks: List<KeePassVaultBookmark> = emptyList(),
    val unlockedVaults: Map<String, UnlockedVaultSummary> = emptyMap(),
    val activeVaultId: String? = null,
    val mounts: List<ExplorerMount> = emptyList(),
    val groups: List<KeePassGroup> = emptyList(),
    val selectedGroupUuid: UUID? = null,
    val viewingRecycleBin: Boolean = false,
    val recycleBinUuid: UUID? = null,
    val searchQuery: String = "",
    val entries: List<KeePassEntryDisplayItem> = emptyList(),
    val isBusy: Boolean = false,
    val statusMessage: UiText? = null,
    val pendingConflictVaultId: String? = null,
    val pendingConflictVaultName: String? = null,
    val prefillUnlockTarget: KeePassVaultBookmark? = null,
    val clipboardClearSeconds: Int = 30,
    val autofillEnabled: Boolean = false,
    val autofillSelectedInSystem: Boolean = false,
    val canUseBiometric: Boolean = false
) {
    val activeSummary: UnlockedVaultSummary?
        get() = activeVaultId?.let { unlockedVaults[it] }
}

class KeePassVaultViewModel(
    private val appContext: Context,
    private val repository: KeePassVaultRepository,
    private val mountRegistry: MountRegistry,
    private val settingsPreferences: AppSettingsPreferences,
    private val privacyLockManager: PrivacyLockManager,
    private val autofillController: KeePassAutofillComponentController,
    private val initialMountId: String? = null,
    private val initialPath: String? = null,
    private val initialName: String? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(KeePassVaultUiState())
    val uiState: StateFlow<KeePassVaultUiState> = _uiState.asStateFlow()

    init {
        _uiState.update {
            it.copy(
                mounts = mountRegistry.mounts.value,
                canUseBiometric = privacyLockManager.canAuthenticate(appContext),
                autofillSelectedInSystem = autofillController.isServiceSelectedInAndroid()
            )
        }
        viewModelScope.launch {
            settingsPreferences.settingsFlow.collect { s ->
                val bms = KeePassVaultBookmark.parseList(s.keepassVaultBookmarksJson)
                _uiState.update {
                    it.copy(
                        bookmarks = bms,
                        clipboardClearSeconds = s.keepassClipboardClearSeconds,
                        autofillEnabled = s.keepassAutofillEnabled,
                        autofillSelectedInSystem = autofillController.isServiceSelectedInAndroid()
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.unlockedSummaries.collect { summaries ->
                _uiState.update { cur ->
                    val nextActive = cur.activeVaultId?.takeIf { it in summaries } ?: summaries.keys.firstOrNull()
                    cur.copy(unlockedVaults = summaries, activeVaultId = nextActive)
                }
                refreshActiveEntries()
            }
        }
        // 1 Hz TOTP countdown refresh only while an unlocked vault is visible
        viewModelScope.launch {
            while (true) {
                delay(1_000L)
                if (_uiState.value.activeVaultId != null) refreshActiveEntries()
            }
        }
        if (!initialMountId.isNullOrBlank() && !initialPath.isNullOrBlank()) {
            val existing = KeePassVaultBookmark.parseList(settingsPreferences.settingsState.value.keepassVaultBookmarksJson)
                .firstOrNull { it.mountId == initialMountId && it.path == initialPath }
            val target = existing ?: KeePassVaultBookmark(
                vaultId = "kp_${UUID.nameUUIDFromBytes("$initialMountId|$initialPath".toByteArray())}",
                displayName = initialName?.takeIf { it.isNotBlank() } ?: initialPath.substringAfterLast('/'),
                mountId = initialMountId,
                path = initialPath
            )
            _uiState.update { it.copy(prefillUnlockTarget = target) }
        }
    }

    fun consumePrefill() { _uiState.update { it.copy(prefillUnlockTarget = null) } }
    fun clearStatusMessage() { _uiState.update { it.copy(statusMessage = null) } }
    fun dismissConflict() { _uiState.update { it.copy(pendingConflictVaultId = null, pendingConflictVaultName = null) } }
    fun refreshAutofillSystemState() {
        _uiState.update {
            it.copy(
                autofillSelectedInSystem = autofillController.isServiceSelectedInAndroid(),
                mounts = mountRegistry.mounts.value
            )
        }
    }

    fun selectActiveVault(vaultId: String) {
        _uiState.update { it.copy(activeVaultId = vaultId, selectedGroupUuid = null, viewingRecycleBin = false, searchQuery = "") }
        refreshActiveEntries()
    }

    fun setSearchQuery(q: String) { _uiState.update { it.copy(searchQuery = q) }; refreshActiveEntries() }
    fun selectGroup(groupUuid: UUID?) { _uiState.update { it.copy(selectedGroupUuid = groupUuid, viewingRecycleBin = false) }; refreshActiveEntries() }
    fun selectRecycleBin() { _uiState.update { it.copy(viewingRecycleBin = true, selectedGroupUuid = null) }; refreshActiveEntries() }

    suspend fun listDirectory(mountId: String, path: String, filterExt: String? = null): List<ExplorerNode> =
        withContext(Dispatchers.IO) {
            val fs = mountRegistry.getFileSystem(mountId) ?: return@withContext emptyList()
            val all = runCatching { fs.listDirectory(path, includeHidden = false) }.getOrDefault(emptyList())
            all.filter { node ->
                node.isDirectory || filterExt == null || node.name.endsWith(filterExt, ignoreCase = true)
            }.sortedWith(compareByDescending<ExplorerNode> { it.isDirectory }.thenBy { it.name.lowercase() })
        }

    fun unlockVault(
        bookmark: KeePassVaultBookmark,
        passwordChars: CharArray?,
        keyfileMountId: String?,
        keyfilePath: String?,
        enrollBiometric: Boolean
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val keyfileBytes = loadKeyfileBytes(keyfileMountId, keyfilePath)
            try {
                val summary = repository.openVault(
                    vaultId = bookmark.vaultId,
                    displayName = bookmark.displayName,
                    mountId = bookmark.mountId,
                    path = bookmark.path,
                    masterPassword = passwordChars,
                    keyfileBytes = keyfileBytes,
                    enrollBiometric = enrollBiometric && privacyLockManager.canAuthenticate(appContext)
                )
                saveBookmark(
                    bookmark.copy(
                        keyfileMountId = keyfileMountId,
                        keyfilePath = keyfilePath,
                        biometricEnabled = bookmark.biometricEnabled || (enrollBiometric && privacyLockManager.canAuthenticate(appContext))
                    )
                )
                _uiState.update { it.copy(activeVaultId = summary.vaultId, isBusy = false) }
                refreshActiveEntries()
            } catch (_: KeePassInvalidCredentialsException) {
                postMsg(UiText.StringResource(R.string.keepass_error_invalid_credentials))
            } catch (_: KeePassIntegrityException) {
                postMsg(UiText.StringResource(R.string.keepass_error_integrity))
            } catch (e: Exception) {
                postMsg(UiText.DynamicString(e.message ?: e.javaClass.simpleName))
            } finally {
                passwordChars?.let { Arrays.fill(it, '\u0000') }
                keyfileBytes?.let { Arrays.fill(it, 0.toByte()) }
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun unlockVaultWithBiometric(activity: FragmentActivity, bookmark: KeePassVaultBookmark) {
        privacyLockManager.authenticate(
            activity = activity,
            title = appContext.getString(R.string.keepass_biometric_prompt_title),
            subtitle = appContext.getString(R.string.keepass_biometric_prompt_sub, bookmark.displayName),
            onSuccess = {
                viewModelScope.launch {
                    _uiState.update { it.copy(isBusy = true) }
                    runCatching {
                        repository.openVaultWithBiometricKey(bookmark.vaultId, bookmark.displayName, bookmark.mountId, bookmark.path)
                    }.onSuccess { summary ->
                        _uiState.update { it.copy(activeVaultId = summary.vaultId, isBusy = false) }
                        refreshActiveEntries()
                    }.onFailure { err ->
                        _uiState.update { it.copy(isBusy = false) }
                        postMsg(UiText.DynamicString(err.message ?: appContext.getString(R.string.keepass_error_invalid_credentials)))
                    }
                }
            },
            onError = { msg -> postMsg(UiText.DynamicString(msg)) }
        )
    }

    fun createVault(
        displayName: String,
        mountId: String,
        parentFolderPath: String,
        fileName: String,
        passwordChars: CharArray?,
        keyfileMountId: String?,
        keyfilePath: String?,
        formatVersion: KeePassFormatVersion,
        outerCipher: KeePassOuterCipher,
        useArgon2id: Boolean,
        useArgon2d: Boolean,
        enrollBiometric: Boolean
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val keyfileBytes = loadKeyfileBytes(keyfileMountId, keyfilePath)
            val vaultId = "kp_${UUID.randomUUID()}"
            try {
                val (fullPath, summary) = repository.createNewVault(
                    vaultId = vaultId,
                    displayName = displayName.ifBlank { "1337 Vault" },
                    mountId = mountId,
                    parentFolderPath = parentFolderPath,
                    fileName = fileName.ifBlank { "passwords.kdbx" },
                    masterPassword = passwordChars,
                    keyfileBytes = keyfileBytes,
                    formatVersion = formatVersion,
                    outerCipher = outerCipher,
                    useArgon2id = useArgon2id,
                    useArgon2d = useArgon2d,
                    enrollBiometric = enrollBiometric && privacyLockManager.canAuthenticate(appContext)
                )
                saveBookmark(
                    KeePassVaultBookmark(
                        vaultId = vaultId,
                        displayName = summary.displayName,
                        mountId = mountId,
                        path = fullPath,
                        keyfileMountId = keyfileMountId,
                        keyfilePath = keyfilePath,
                        biometricEnabled = enrollBiometric && privacyLockManager.canAuthenticate(appContext)
                    )
                )
                _uiState.update { it.copy(activeVaultId = vaultId, isBusy = false) }
                refreshActiveEntries()
            } catch (e: Exception) {
                postMsg(UiText.DynamicString(e.message ?: e.javaClass.simpleName))
            } finally {
                passwordChars?.let { Arrays.fill(it, '\u0000') }
                keyfileBytes?.let { Arrays.fill(it, 0.toByte()) }
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun removeBookmark(vaultId: String) {
        viewModelScope.launch {
            repository.lockVault(vaultId)
            repository.biometricStore.removeKey(vaultId)
            val next = _uiState.value.bookmarks.filterNot { it.vaultId == vaultId }
            settingsPreferences.setKeepassVaultBookmarksJson(KeePassVaultBookmark.serializeList(next))
        }
    }

    fun saveActiveVault(resolution: KeePassConflictResolution? = null) {
        val vaultId = _uiState.value.activeVaultId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val out = repository.saveVault(vaultId, resolution)
                dismissConflict()
                val msg = when {
                    out.conflictCopyName != null -> UiText.StringResource(R.string.keepass_vault_conflict_copy_msg, out.conflictCopyName)
                    out.mergedRemote -> UiText.StringResource(R.string.keepass_vault_merged_msg, out.savedPath.substringAfterLast('/'))
                    else -> UiText.StringResource(R.string.keepass_vault_saved_msg, out.savedPath.substringAfterLast('/'))
                }
                postMsg(msg)
            } catch (conflict: KeePassConflictException) {
                _uiState.update {
                    it.copy(
                        pendingConflictVaultId = vaultId,
                        pendingConflictVaultName = conflict.vaultName
                    )
                }
            } catch (e: Exception) {
                postMsg(UiText.DynamicString(e.message ?: e.javaClass.simpleName))
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun upsertEntry(
        existingUuid: UUID?,
        groupUuid: UUID,
        title: String,
        username: String,
        passwordChars: CharArray,
        url: String,
        notes: String,
        tags: String,
        totpRaw: String,
        customFields: List<KeePassCustomField>,
        attachments: List<KeePassBinaryAttachment>
    ) {
        val vaultId = _uiState.value.activeVaultId ?: return
        viewModelScope.launch {
            val cleanedFields = customFields.filter { it.key.isNotBlank() }.toMutableList()
            cleanedFields.removeAll { it.key.equals("otp", ignoreCase = true) }
            if (totpRaw.isNotBlank()) {
                cleanedFields += KeePassCustomField(
                    key = "otp",
                    isProtected = true,
                    protectedValue = ProtectedSecretValue.fromChars(totpRaw.trim().toCharArray(), zeroSource = true)
                )
            }
            val entry = KeePassEntry(
                uuid = existingUuid ?: UUID.randomUUID(),
                title = title.trim(),
                username = username.trim(),
                password = ProtectedSecretValue.fromChars(passwordChars, zeroSource = true),
                url = url.trim(),
                notes = notes,
                tags = tags.trim(),
                customFields = cleanedFields,
                attachments = attachments
            )
            repository.mutateDatabase(vaultId) { db -> db.upsertEntry(groupUuid, entry) }
            refreshActiveEntries()
            postMsg(UiText.StringResource(R.string.keepass_entry_saved_msg))
        }
    }

    fun deleteOrTrashEntry(entryUuid: UUID) {
        val vaultId = _uiState.value.activeVaultId ?: return
        viewModelScope.launch {
            var permanent = false
            repository.mutateDatabase(vaultId) { db ->
                val (updated, wasPerm) = db.moveEntryToRecycleBinOrDelete(entryUuid)
                permanent = wasPerm
                updated
            }
            refreshActiveEntries()
            postMsg(UiText.StringResource(if (permanent) R.string.keepass_entry_deleted_msg else R.string.keepass_entry_move_bin_msg))
        }
    }

    fun restoreEntry(entryUuid: UUID) {
        val vaultId = _uiState.value.activeVaultId ?: return
        viewModelScope.launch {
            repository.mutateDatabase(vaultId) { db -> db.restoreEntry(entryUuid) }
            refreshActiveEntries()
        }
    }

    fun copySensitiveSecret(label: String, chars: CharArray) {
        val seconds = _uiState.value.clipboardClearSeconds
        repository.clipboardController?.copySensitive(label, chars, seconds) {
            postMsg(UiText.StringResource(R.string.keepass_clipboard_cleared))
        }
        Arrays.fill(chars, '\u0000')
        postMsg(UiText.StringResource(R.string.keepass_copied_sensitive, label, seconds))
    }

    fun copyPlain(label: String, text: String) {
        repository.clipboardController?.copyPlain(label, text)
        postMsg(UiText.StringResource(R.string.keepass_copied_plain, label))
    }

    fun copyEntryTotp(entry: KeePassEntry) {
        val cfg = TotpGenerator.extractFromEntry(entry) ?: return
        try {
            val code = TotpGenerator.generateCode(cfg).code
            copySensitiveSecret(appContext.getString(R.string.keepass_label_totp), code.toCharArray())
        } finally {
            cfg.zeroize()
        }
    }

    fun lockActiveVault() {
        val id = _uiState.value.activeVaultId ?: return
        repository.lockVault(id)
        postMsg(UiText.StringResource(R.string.keepass_vault_locked_msg))
    }

    fun lockAllVaults() {
        repository.lockAllVaults()
        postMsg(UiText.StringResource(R.string.keepass_vault_locked_msg))
    }

    fun setClipboardTimeoutSeconds(seconds: Int) {
        viewModelScope.launch { settingsPreferences.setKeepassClipboardClearSeconds(seconds) }
    }

    fun setAutofillEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsPreferences.setKeepassAutofillEnabled(enabled)
            autofillController.syncComponentState(settingsPreferences.settingsState.value.copy(keepassAutofillEnabled = enabled))
            refreshAutofillSystemState()
        }
    }

    fun createOpenSystemAutofillIntent(): Intent =
        Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).apply {
            data = Uri.parse("package:${appContext.packageName}")
        }

    private suspend fun saveBookmark(bm: KeePassVaultBookmark) {
        val current = _uiState.value.bookmarks.toMutableList()
        val idx = current.indexOfFirst { it.vaultId == bm.vaultId || (it.mountId == bm.mountId && it.path == bm.path) }
        if (idx >= 0) current[idx] = bm else current += bm
        settingsPreferences.setKeepassVaultBookmarksJson(KeePassVaultBookmark.serializeList(current))
    }

    private suspend fun loadKeyfileBytes(mountId: String?, path: String?): ByteArray? = withContext(Dispatchers.IO) {
        if (mountId.isNullOrBlank() || path.isNullOrBlank()) return@withContext null
        val fs = mountRegistry.getFileSystem(mountId) ?: return@withContext null
        runCatching {
            fs.openInputStream(path).use { inp ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    if (out.size() + n > 1024 * 1024) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull()
    }

    private fun refreshActiveEntries() {
        val state = _uiState.value
        val activeId = state.activeVaultId ?: run {
            _uiState.update { it.copy(entries = emptyList(), groups = emptyList(), recycleBinUuid = null) }
            return
        }
        val db = repository.getDatabaseSnapshot(activeId) ?: return
        val binId = db.meta.recycleBinUuid
        val groups = db.rootGroup.flattenGroups().filterNot { it.uuid == binId }
        val rawPairs = when {
            state.viewingRecycleBin && binId != null -> db.rootGroup.findGroup(binId)?.flattenEntries().orEmpty()
            state.searchQuery.isNotBlank() -> db.searchEntries(state.searchQuery, includeRecycleBin = false)
            state.selectedGroupUuid != null -> db.rootGroup.findGroup(state.selectedGroupUuid)?.flattenEntries(excludeGroupUuid = binId).orEmpty()
            else -> db.allEntries(includeRecycleBin = false)
        }
        val nowSec = System.currentTimeMillis() / 1000L
        val items = rawPairs.map { (gId, entry) ->
            val totpCfg = TotpGenerator.extractFromEntry(entry)
            val snap = totpCfg?.let {
                try {
                    TotpGenerator.generateCode(it, nowSec)
                } finally {
                    it.zeroize()
                }
            }
            KeePassEntryDisplayItem(
                groupUuid = gId,
                entry = entry,
                totpSnapshot = snap,
                isInRecycleBin = binId != null && gId == binId
            )
        }
        _uiState.update {
            it.copy(
                groups = groups,
                recycleBinUuid = binId,
                entries = items
            )
        }
    }

    private fun postMsg(msg: UiText) { _uiState.update { it.copy(statusMessage = msg) } }

    companion object {
        fun factory(
            context: Context,
            repository: KeePassVaultRepository,
            mountRegistry: MountRegistry,
            settingsPreferences: AppSettingsPreferences,
            privacyLockManager: PrivacyLockManager,
            autofillController: KeePassAutofillComponentController,
            initialMountId: String? = null,
            initialPath: String? = null,
            initialName: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                KeePassVaultViewModel(
                    appContext = context.applicationContext,
                    repository = repository,
                    mountRegistry = mountRegistry,
                    settingsPreferences = settingsPreferences,
                    privacyLockManager = privacyLockManager,
                    autofillController = autofillController,
                    initialMountId = initialMountId,
                    initialPath = initialPath,
                    initialName = initialName
                ) as T
        }
    }
}
