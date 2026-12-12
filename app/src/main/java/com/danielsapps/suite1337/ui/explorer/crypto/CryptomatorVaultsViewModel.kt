package com.danielsapps.suite1337.ui.explorer.crypto

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorAuthenticationException
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorInvalidPasswordException
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorUnsupportedFormatException
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultBookmark
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultLockedException
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultManager
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultStatus
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class VaultFolderPickerState(
    val isOpen: Boolean = false,
    val mountId: String = "",
    val currentPath: String = "/",
    val entries: List<ExplorerNode> = emptyList(),
    val isLoading: Boolean = false,
    val targetForCreate: Boolean = true
)

data class CryptomatorVaultsUiState(
    val vaults: List<CryptomatorVaultStatus> = emptyList(),
    val backingMounts: List<ExplorerMount> = emptyList(),
    val isBusy: Boolean = false,
    val message: UiText? = null,
    val isError: Boolean = false,
    val folderPicker: VaultFolderPickerState = VaultFolderPickerState(),
    val prefillMountId: String? = null,
    val prefillPath: String? = null
)

class CryptomatorVaultsViewModel(
    private val vaultManager: CryptomatorVaultManager,
    private val mountRegistry: MountRegistry,
    private val initialMountId: String? = null,
    private val initialPath: String? = null
) : ViewModel() {

    private val localState = MutableStateFlow(
        LocalMutableState(
            prefillMountId = initialMountId?.takeIf { it.isNotBlank() },
            prefillPath = initialPath?.takeIf { it.isNotBlank() }
        )
    )

    private data class LocalMutableState(
        val isBusy: Boolean = false,
        val message: UiText? = null,
        val isError: Boolean = false,
        val folderPicker: VaultFolderPickerState = VaultFolderPickerState(),
        val prefillMountId: String? = null,
        val prefillPath: String? = null
    )

    val uiState: StateFlow<CryptomatorVaultsUiState> = combine(
        vaultManager.bookmarks,
        vaultManager.unlockedVaultIds,
        mountRegistry.mounts,
        localState
    ) { bookmarks, unlockedIds, mounts, local ->
        val backingMounts = mounts.filter {
            it.isGrantValid &&
                it.providerType != ExplorerProviderType.ARCHIVE &&
                it.providerType != ExplorerProviderType.CRYPTOMATOR
        }
        val mountIdSet = backingMounts.mapTo(HashSet()) { it.mountId }
        val statuses = bookmarks.map { bm ->
            val unlockedFs = vaultManager.getUnlockedFileSystem(bm.vaultId)
            CryptomatorVaultStatus(
                bookmark = bm,
                isUnlocked = bm.vaultId in unlockedIds && unlockedFs?.isLocked == false,
                isBackingMountAvailable = bm.backingMountId in mountIdSet,
                shorteningThreshold = unlockedFs?.vaultConfig?.shorteningThreshold ?: 220
            )
        }
        CryptomatorVaultsUiState(
            vaults = statuses,
            backingMounts = backingMounts,
            isBusy = local.isBusy,
            message = local.message,
            isError = local.isError,
            folderPicker = local.folderPicker,
            prefillMountId = local.prefillMountId,
            prefillPath = local.prefillPath
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = CryptomatorVaultsUiState()
    )

    fun clearMessage() {
        localState.update { it.copy(message = null, isError = false) }
    }

    fun consumePrefill() {
        localState.update { it.copy(prefillMountId = null, prefillPath = null) }
    }

    fun createVault(
        backingMountId: String,
        parentPath: String,
        folderName: String,
        label: String,
        passwordChars: CharArray,
        confirmChars: CharArray,
        exposeInSaf: Boolean
    ) {
        if (passwordChars.isEmpty()) {
            passwordChars.fill('\u0000')
            confirmChars.fill('\u0000')
            localState.update {
                it.copy(message = UiText.StringResource(R.string.cryptomator_password_empty), isError = true)
            }
            return
        }
        if (!passwordChars.contentEquals(confirmChars)) {
            passwordChars.fill('\u0000')
            confirmChars.fill('\u0000')
            localState.update {
                it.copy(message = UiText.StringResource(R.string.cryptomator_password_mismatch), isError = true)
            }
            return
        }
        confirmChars.fill('\u0000')
        localState.update { it.copy(isBusy = true, message = null, isError = false) }
        viewModelScope.launch {
            val result = vaultManager.createVault(
                backingMountId = backingMountId,
                parentPath = parentPath,
                vaultFolderName = folderName,
                displayLabel = label,
                password = passwordChars,
                exposeInAndroidSaf = exposeInSaf
            )
            result.fold(
                onSuccess = { bm ->
                    localState.update {
                        it.copy(
                            isBusy = false,
                            message = UiText.StringResource(R.string.cryptomator_vault_created, bm.label),
                            isError = false
                        )
                    }
                },
                onFailure = { err ->
                    localState.update {
                        it.copy(isBusy = false, message = mapCryptoError(err), isError = true)
                    }
                }
            )
        }
    }

    fun addExistingVault(
        backingMountId: String,
        vaultPath: String,
        label: String,
        exposeInSaf: Boolean
    ) {
        localState.update { it.copy(isBusy = true, message = null, isError = false) }
        viewModelScope.launch {
            val result = vaultManager.addExistingVaultBookmark(
                backingMountId = backingMountId,
                vaultPath = vaultPath,
                displayLabel = label,
                exposeInAndroidSaf = exposeInSaf
            )
            result.fold(
                onSuccess = { bm ->
                    localState.update {
                        it.copy(
                            isBusy = false,
                            message = UiText.StringResource(R.string.cryptomator_vault_added, bm.label),
                            isError = false
                        )
                    }
                },
                onFailure = { err ->
                    localState.update {
                        it.copy(isBusy = false, message = mapCryptoError(err), isError = true)
                    }
                }
            )
        }
    }

    fun unlockVault(bookmark: CryptomatorVaultBookmark, passwordChars: CharArray) {
        if (passwordChars.isEmpty()) {
            passwordChars.fill('\u0000')
            localState.update {
                it.copy(message = UiText.StringResource(R.string.cryptomator_password_empty), isError = true)
            }
            return
        }
        localState.update { it.copy(isBusy = true, message = null, isError = false) }
        viewModelScope.launch {
            val result = vaultManager.unlockVault(bookmark.vaultId, passwordChars)
            result.fold(
                onSuccess = {
                    localState.update {
                        it.copy(
                            isBusy = false,
                            message = UiText.StringResource(R.string.cryptomator_vault_unlocked, bookmark.label),
                            isError = false
                        )
                    }
                },
                onFailure = { err ->
                    localState.update {
                        it.copy(isBusy = false, message = mapCryptoError(err), isError = true)
                    }
                }
            )
        }
    }

    fun lockVault(bookmark: CryptomatorVaultBookmark) {
        vaultManager.lockVault(bookmark.vaultId)
        localState.update {
            it.copy(
                message = UiText.StringResource(R.string.cryptomator_vault_locked, bookmark.label),
                isError = false
            )
        }
    }

    fun lockAllVaults() {
        vaultManager.lockAllVaults()
        localState.update {
            it.copy(
                message = UiText.StringResource(R.string.cryptomator_all_locked),
                isError = false
            )
        }
    }

    fun setExposeInSaf(vaultId: String, expose: Boolean) {
        viewModelScope.launch {
            vaultManager.setExposeInAndroidSaf(vaultId, expose)
        }
    }

    fun removeBookmark(bookmark: CryptomatorVaultBookmark) {
        viewModelScope.launch {
            vaultManager.removeBookmark(bookmark.vaultId)
            localState.update {
                it.copy(
                    message = UiText.StringResource(R.string.cryptomator_vault_removed, bookmark.label),
                    isError = false
                )
            }
        }
    }

    fun openFolderPicker(mountId: String, startPath: String, targetForCreate: Boolean) {
        val mount = mountRegistry.getMount(mountId) ?: return
        val effectiveStart = startPath.ifBlank { mount.rootPath }
        localState.update {
            it.copy(
                folderPicker = VaultFolderPickerState(
                    isOpen = true,
                    mountId = mountId,
                    currentPath = effectiveStart,
                    isLoading = true,
                    targetForCreate = targetForCreate
                )
            )
        }
        loadFolderPickerDirectory(mountId, effectiveStart)
    }

    fun navigateFolderPicker(path: String) {
        val picker = localState.value.folderPicker
        if (!picker.isOpen) return
        localState.update { it.copy(folderPicker = picker.copy(currentPath = path, isLoading = true)) }
        loadFolderPickerDirectory(picker.mountId, path)
    }

    fun navigateFolderPickerUp() {
        val picker = localState.value.folderPicker
        val rootPath = mountRegistry.getMount(picker.mountId)?.rootPath ?: "/"
        val parent = ExplorerPathUtils.parentPath(picker.currentPath, rootPath) ?: return
        navigateFolderPicker(parent)
    }

    fun closeFolderPicker() {
        localState.update { it.copy(folderPicker = VaultFolderPickerState()) }
    }

    private fun loadFolderPickerDirectory(mountId: String, path: String) {
        viewModelScope.launch {
            val fs = mountRegistry.getFileSystem(mountId)
            val dirs = withContext(Dispatchers.IO) {
                if (fs == null) emptyList()
                else runCatching {
                    fs.listDirectory(path, includeHidden = false).filter { it.isDirectory }
                }.getOrDefault(emptyList())
            }.sortedBy { it.name.lowercase() }
            localState.update { state ->
                if (state.folderPicker.isOpen && state.folderPicker.mountId == mountId) {
                    state.copy(
                        folderPicker = state.folderPicker.copy(entries = dirs, isLoading = false)
                    )
                } else {
                    state
                }
            }
        }
    }

    private fun mapCryptoError(t: Throwable): UiText = when (t) {
        is CryptomatorInvalidPasswordException ->
            UiText.StringResource(R.string.cryptomator_error_wrong_password)
        is CryptomatorUnsupportedFormatException ->
            if (t.message?.contains("Missing", ignoreCase = true) == true ||
                t.message?.contains("vault.cryptomator", ignoreCase = true) == true
            ) {
                UiText.StringResource(R.string.cryptomator_error_missing_files)
            } else {
                UiText.StringResource(R.string.cryptomator_error_unsupported_format)
            }
        is CryptomatorAuthenticationException ->
            if (t.message?.contains("JWT", ignoreCase = true) == true) {
                UiText.StringResource(R.string.cryptomator_error_tampered_jwt)
            } else {
                UiText.StringResource(R.string.cryptomator_error_tampered_chunk)
            }
        is CryptomatorVaultLockedException ->
            UiText.StringResource(R.string.cryptomator_error_vault_locked)
        else -> {
            val msg = t.message.orEmpty()
            if (msg.contains("mount", ignoreCase = true) && msg.contains("unavailable", ignoreCase = true)) {
                UiText.StringResource(R.string.cryptomator_error_mount_unavailable)
            } else {
                UserFriendlyErrorMapper.map(t)
            }
        }
    }

    companion object {
        fun factory(
            vaultManager: CryptomatorVaultManager,
            mountRegistry: MountRegistry,
            initialMountId: String? = null,
            initialPath: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                CryptomatorVaultsViewModel(
                    vaultManager = vaultManager,
                    mountRegistry = mountRegistry,
                    initialMountId = initialMountId,
                    initialPath = initialPath
                ) as T
        }
    }
}
