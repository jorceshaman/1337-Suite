package com.danielsapps.suite1337.core.explorer.texteditor

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.security.SecretVault
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

enum class ExternalDiskChange {
    UNCHANGED,
    MODIFIED,
    DELETED
}

@Serializable
data class NotepadTabRecord(
    val tabId: String,
    val title: String,
    val isScratchpad: Boolean = false,
    val mountId: String? = null,
    val path: String? = null,
    val uriString: String? = null,
    val isPinned: Boolean = false,
    val isDirty: Boolean = false,
    val isPrivateOrVault: Boolean = false,
    val isCryptomatorVault: Boolean = false,
    val encodingId: String = NotepadEncoding.UTF_8.id,
    val lineEndingName: String = NotepadLineEnding.LF.name,
    val languageId: String = NotepadLanguage.PLAIN.id,
    val caretOffset: Int = 0,
    val scrollLine: Int = 0,
    val diskLastModifiedMs: Long = 0L,
    val diskSizeBytes: Long = 0L,
    val draftFileName: String? = null,
    val isEncryptedDraft: Boolean = false
)

@Serializable
data class NotepadWorkspaceState(
    val tabs: List<NotepadTabRecord> = emptyList(),
    val activeTabId: String? = null,
    val secondaryTabId: String? = null,
    val isSplitCloned: Boolean = false,
    val splitSyncVertical: Boolean = true,
    val splitSyncHorizontal: Boolean = false,
    val splitDiffHighlight: Boolean = false,
    val nextScratchpadSeq: Int = 1
) {
    val activeTab: NotepadTabRecord? get() = tabs.firstOrNull { it.tabId == activeTabId }
    val secondaryTab: NotepadTabRecord? get() = tabs.firstOrNull { it.tabId == secondaryTabId }
    val isSplitActive: Boolean get() = secondaryTabId != null && (secondaryTab != null)
}

/**
 * Multi-tab workspace state, Notepad++ **"Hot Exit"** persistent scratchpads (`filesDir/notepad_sessions/`),
 * 2-pane Split/Clone management, external disk change detection, and strict privacy hygiene:
 * - Cryptomator vault drafts remain **strictly RAM-only** (never persisted to disk).
 * - `.nomedia`, hidden-tied LAN, and `PrivacyLockManager`-gated drafts are AES-256-GCM encrypted via
 *   [SecretVault] (or omitted when unavailable) and immediately evicted from RAM on privacy lock.
 */
class NotepadSessionManager(
    private val sessionsDir: File,
    private val secretVault: SecretVault? = null
) {
    private val manifestFile: File get() = File(sessionsDir, "workspace_state.json")
    private val lock = Any()
    private val secureRandom = SecureRandom()

    private val _workspace = MutableStateFlow(NotepadWorkspaceState())
    val workspace: StateFlow<NotepadWorkspaceState> = _workspace.asStateFlow()

    /** In-memory cache of live open buffers keyed by `tabId`. */
    private val liveBuffers = ConcurrentHashMap<String, PieceTableTextBuffer>()

    fun loadPersistedWorkspace(isPrivacyUnlocked: Boolean): NotepadWorkspaceState {
        synchronized(lock) {
            if (!manifestFile.isFile) return _workspace.value
            val decoded = runCatching { NotepadWorkspaceCodec.decode(manifestFile.readText(StandardCharsets.UTF_8)) }
                .getOrNull() ?: return _workspace.value
            val visibleTabs = if (isPrivacyUnlocked) {
                decoded.tabs
            } else {
                decoded.tabs.filterNot { it.isPrivateOrVault || it.isCryptomatorVault }
            }
            val nextActive = decoded.activeTabId?.takeIf { id -> visibleTabs.any { it.tabId == id } }
                ?: visibleTabs.firstOrNull()?.tabId
            val nextSecondary = decoded.secondaryTabId?.takeIf { id -> visibleTabs.any { it.tabId == id } }
            val state = decoded.copy(
                tabs = visibleTabs,
                activeTabId = nextActive,
                secondaryTabId = nextSecondary
            )
            _workspace.value = state
            return state
        }
    }

    fun getLiveBuffer(tabId: String): PieceTableTextBuffer? = liveBuffers[tabId]

    fun putLiveBuffer(tabId: String, buffer: PieceTableTextBuffer) {
        liveBuffers[tabId] = buffer
    }

    fun removeLiveBuffer(tabId: String, close: Boolean = true) {
        val prev = liveBuffers.remove(tabId)
        if (close) runCatching { prev?.close() }
    }

    fun openOrFocusFile(
        mountId: String?,
        path: String?,
        uriString: String?,
        displayName: String,
        isPrivateOrVault: Boolean = classifyPrivatePath(mountId, path, uriString, emptySet()),
        diskLastModifiedMs: Long = 0L,
        diskSizeBytes: Long = 0L
    ): Pair<NotepadTabRecord, Boolean> = synchronized(lock) {
        val cur = _workspace.value
        val existing = cur.tabs.firstOrNull { tab ->
            !tab.isScratchpad && (
                (tab.mountId == mountId && !path.isNullOrBlank() && tab.path == path) ||
                    (!uriString.isNullOrBlank() && tab.uriString == uriString)
                )
        }
        if (existing != null) {
            val updated = cur.copy(activeTabId = existing.tabId)
            _workspace.value = updated
            persistManifestLocked(updated)
            return existing to false
        }
        val tabId = "tab_${UUID.randomUUID().toString().take(12)}"
        val isVault = mountId?.startsWith(CRYPTOMATOR_PREFIX, ignoreCase = true) == true
        val record = NotepadTabRecord(
            tabId = tabId,
            title = displayName.ifBlank { path?.substringAfterLast('/') ?: "untitled.txt" },
            isScratchpad = false,
            mountId = mountId,
            path = path,
            uriString = uriString,
            isPrivateOrVault = isPrivateOrVault || isVault,
            isCryptomatorVault = isVault,
            languageId = NotepadLanguage.fromFileName(displayName).id,
            diskLastModifiedMs = diskLastModifiedMs,
            diskSizeBytes = diskSizeBytes
        )
        val updated = cur.copy(tabs = cur.tabs + record, activeTabId = tabId)
        _workspace.value = updated
        persistManifestLocked(updated)
        record to true
    }

    fun createScratchpad(): NotepadTabRecord = synchronized(lock) {
        val cur = _workspace.value
        val seq = cur.nextScratchpadSeq
        val tabId = "scratch_${UUID.randomUUID().toString().take(10)}"
        val record = NotepadTabRecord(
            tabId = tabId,
            title = "new $seq",
            isScratchpad = true,
            languageId = NotepadLanguage.PLAIN.id
        )
        val updated = cur.copy(
            tabs = cur.tabs + record,
            activeTabId = tabId,
            nextScratchpadSeq = seq + 1
        )
        _workspace.value = updated
        persistManifestLocked(updated)
        record
    }

    fun selectTab(tabId: String) = synchronized(lock) {
        val cur = _workspace.value
        if (cur.tabs.none { it.tabId == tabId }) return
        val updated = cur.copy(activeTabId = tabId)
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    fun updateTab(tabId: String, transform: (NotepadTabRecord) -> NotepadTabRecord) = synchronized(lock) {
        val cur = _workspace.value
        val idx = cur.tabs.indexOfFirst { it.tabId == tabId }
        if (idx < 0) return
        val mutable = cur.tabs.toMutableList()
        mutable[idx] = transform(mutable[idx])
        val updated = cur.copy(tabs = mutable)
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    fun togglePin(tabId: String) = updateTab(tabId) { it.copy(isPinned = !it.isPinned) }

    fun closeTab(tabId: String): Boolean = synchronized(lock) {
        val cur = _workspace.value
        val target = cur.tabs.firstOrNull { it.tabId == tabId } ?: return false
        if (target.isPinned) return false
        deleteDraftFile(target.draftFileName)
        removeLiveBuffer(tabId, close = true)
        val remaining = cur.tabs.filterNot { it.tabId == tabId }
        val nextActive = if (cur.activeTabId == tabId) remaining.lastOrNull()?.tabId else cur.activeTabId
        val nextSecondary = if (cur.secondaryTabId == tabId) null else cur.secondaryTabId
        val updated = cur.copy(tabs = remaining, activeTabId = nextActive, secondaryTabId = nextSecondary, isSplitCloned = nextSecondary != null && cur.isSplitCloned)
        _workspace.value = updated
        persistManifestLocked(updated)
        true
    }

    fun closeOtherTabs(keepTabId: String) = synchronized(lock) {
        val cur = _workspace.value
        val toClose = cur.tabs.filter { it.tabId != keepTabId && !it.isPinned }
        toClose.forEach { tab ->
            deleteDraftFile(tab.draftFileName)
            removeLiveBuffer(tab.tabId, close = true)
        }
        val remaining = cur.tabs.filter { it.tabId == keepTabId || it.isPinned }
        val nextSecondary = cur.secondaryTabId?.takeIf { id -> remaining.any { it.tabId == id } }
        val updated = cur.copy(tabs = remaining, activeTabId = keepTabId, secondaryTabId = nextSecondary, isSplitCloned = nextSecondary != null && cur.isSplitCloned)
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    fun closeTabsToRight(anchorTabId: String) = synchronized(lock) {
        val cur = _workspace.value
        val idx = cur.tabs.indexOfFirst { it.tabId == anchorTabId }
        if (idx < 0 || idx == cur.tabs.lastIndex) return
        val kept = ArrayList<NotepadTabRecord>()
        cur.tabs.forEachIndexed { i, tab ->
            if (i <= idx || tab.isPinned) {
                kept.add(tab)
            } else {
                deleteDraftFile(tab.draftFileName)
                removeLiveBuffer(tab.tabId, close = true)
            }
        }
        val nextActive = cur.activeTabId?.takeIf { id -> kept.any { it.tabId == id } } ?: anchorTabId
        val nextSecondary = cur.secondaryTabId?.takeIf { id -> kept.any { it.tabId == id } }
        val updated = cur.copy(tabs = kept, activeTabId = nextActive, secondaryTabId = nextSecondary)
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    fun closeUnmodifiedTabs() = synchronized(lock) {
        val cur = _workspace.value
        val kept = ArrayList<NotepadTabRecord>()
        cur.tabs.forEach { tab ->
            if (tab.isDirty || tab.isPinned) {
                kept.add(tab)
            } else {
                deleteDraftFile(tab.draftFileName)
                removeLiveBuffer(tab.tabId, close = true)
            }
        }
        val nextActive = cur.activeTabId?.takeIf { id -> kept.any { it.tabId == id } } ?: kept.firstOrNull()?.tabId
        val nextSecondary = cur.secondaryTabId?.takeIf { id -> kept.any { it.tabId == id } }
        val updated = cur.copy(tabs = kept, activeTabId = nextActive, secondaryTabId = nextSecondary)
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    fun moveTabToSecondaryPane(tabId: String) = synchronized(lock) {
        val cur = _workspace.value
        if (cur.tabs.none { it.tabId == tabId }) return
        val nextPrimary = if (cur.activeTabId == tabId) {
            cur.tabs.firstOrNull { it.tabId != tabId }?.tabId ?: tabId
        } else cur.activeTabId
        val updated = cur.copy(
            activeTabId = nextPrimary,
            secondaryTabId = tabId,
            isSplitCloned = nextPrimary == tabId
        )
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    fun cloneTabToSecondaryPane(tabId: String) = synchronized(lock) {
        val cur = _workspace.value
        if (cur.tabs.none { it.tabId == tabId }) return
        val updated = cur.copy(
            activeTabId = tabId,
            secondaryTabId = tabId,
            isSplitCloned = true
        )
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    fun closeSecondaryPane() = synchronized(lock) {
        val updated = _workspace.value.copy(secondaryTabId = null, isSplitCloned = false)
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    fun setSplitOptions(syncVertical: Boolean, syncHorizontal: Boolean, diffHighlight: Boolean) = synchronized(lock) {
        val updated = _workspace.value.copy(
            splitSyncVertical = syncVertical,
            splitSyncHorizontal = syncHorizontal,
            splitDiffHighlight = diffHighlight
        )
        _workspace.value = updated
        persistManifestLocked(updated)
    }

    suspend fun saveHotExitDraft(tabId: String, text: String, isDirty: Boolean) = withContext(Dispatchers.IO) {
        val tab = synchronized(lock) { _workspace.value.tabs.firstOrNull { it.tabId == tabId } } ?: return@withContext
        if (tab.isCryptomatorVault) {
            // Cryptomator vaults remain strictly RAM-only: never touch disk.
            updateTab(tabId) { it.copy(isDirty = isDirty, draftFileName = null, isEncryptedDraft = false) }
            return@withContext
        }
        if (!isDirty && !tab.isScratchpad) {
            deleteDraftFile(tab.draftFileName)
            updateTab(tabId) { it.copy(isDirty = false, draftFileName = null, isEncryptedDraft = false) }
            return@withContext
        }
        sessionsDir.mkdirs()
        if (tab.isPrivateOrVault) {
            val vault = secretVault
            if (vault == null) {
                deleteDraftFile(tab.draftFileName)
                updateTab(tabId) { it.copy(isDirty = isDirty, draftFileName = null, isEncryptedDraft = false) }
                return@withContext
            }
            val key = loadOrCreateDraftAesKey(vault)
            val encBytes = encryptAesGcm(key, text.toByteArray(StandardCharsets.UTF_8))
            val fileName = "draft_$tabId.enc"
            writeAtomicBytes(File(sessionsDir, fileName), encBytes)
            updateTab(tabId) { it.copy(isDirty = isDirty, draftFileName = fileName, isEncryptedDraft = true) }
        } else {
            val fileName = "draft_$tabId.txt"
            writeAtomicBytes(File(sessionsDir, fileName), text.toByteArray(StandardCharsets.UTF_8))
            updateTab(tabId) { it.copy(isDirty = isDirty, draftFileName = fileName, isEncryptedDraft = false) }
        }
    }

    suspend fun loadHotExitDraft(tab: NotepadTabRecord): String? = withContext(Dispatchers.IO) {
        val fileName = tab.draftFileName ?: return@withContext null
        val file = File(sessionsDir, fileName)
        if (!file.isFile) return@withContext null
        if (!tab.isEncryptedDraft) {
            return@withContext runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
        }
        val vault = secretVault ?: return@withContext null
        val key = loadExistingDraftAesKey(vault) ?: return@withContext null
        runCatching {
            val plain = decryptAesGcm(key, file.readBytes())
            String(plain, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    fun evictPrivateTabsFromRam(deleteEncryptedDrafts: Boolean = false) {
        synchronized(lock) {
            val cur = _workspace.value
            val privateTabs = cur.tabs.filter { it.isPrivateOrVault || it.isCryptomatorVault }
            if (privateTabs.isEmpty()) return
            privateTabs.forEach { tab ->
                removeLiveBuffer(tab.tabId, close = true)
                if (deleteEncryptedDrafts || tab.isCryptomatorVault) {
                    deleteDraftFile(tab.draftFileName)
                }
            }
            val visible = cur.tabs.filterNot { it.isPrivateOrVault || it.isCryptomatorVault }
            val nextActive = cur.activeTabId?.takeIf { id -> visible.any { it.tabId == id } } ?: visible.firstOrNull()?.tabId
            val nextSecondary = cur.secondaryTabId?.takeIf { id -> visible.any { it.tabId == id } }
            val updated = cur.copy(tabs = visible, activeTabId = nextActive, secondaryTabId = nextSecondary, isSplitCloned = nextSecondary != null && cur.isSplitCloned)
            _workspace.value = updated
            persistManifestLocked(updated)
        }
    }

    fun checkExternalFileChange(
        tab: NotepadTabRecord,
        existsOnDisk: Boolean,
        currentLastModifiedMs: Long,
        currentSizeBytes: Long
    ): ExternalDiskChange {
        if (tab.isScratchpad) return ExternalDiskChange.UNCHANGED
        if (!existsOnDisk) return ExternalDiskChange.DELETED
        if (tab.diskLastModifiedMs <= 0L && tab.diskSizeBytes <= 0L) return ExternalDiskChange.UNCHANGED
        return if (currentLastModifiedMs != tab.diskLastModifiedMs || currentSizeBytes != tab.diskSizeBytes) {
            ExternalDiskChange.MODIFIED
        } else {
            ExternalDiskChange.UNCHANGED
        }
    }

    private fun persistManifestLocked(state: NotepadWorkspaceState) {
        runCatching {
            sessionsDir.mkdirs()
            // Never write Cryptomator vault tab entries into persistent manifest JSON
            val persistable = state.copy(tabs = state.tabs.filterNot { it.isCryptomatorVault })
            writeAtomicBytes(manifestFile, NotepadWorkspaceCodec.encode(persistable).toByteArray(StandardCharsets.UTF_8))
        }
    }

    private fun writeAtomicBytes(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, ".${target.name}.${UUID.randomUUID().toString().take(6)}.1337part")
        part.writeBytes(bytes)
        runCatching {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {
            if (target.exists()) target.delete()
            part.renameTo(target)
        }
    }

    private fun deleteDraftFile(fileName: String?) {
        if (fileName.isNullOrBlank()) return
        runCatching { File(sessionsDir, fileName).delete() }
    }

    private suspend fun loadOrCreateDraftAesKey(vault: SecretVault): ByteArray {
        val existing = loadExistingDraftAesKey(vault)
        if (existing != null) return existing
        val fresh = ByteArray(32).also(secureRandom::nextBytes)
        vault.putSecret(DRAFT_KEY_SECRET_ALIAS, Base64.getEncoder().encodeToString(fresh))
        return fresh
    }

    private suspend fun loadExistingDraftAesKey(vault: SecretVault): ByteArray? {
        val b64 = vault.getSecret(DRAFT_KEY_SECRET_ALIAS)?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { Base64.getDecoder().decode(b64) }.getOrNull()?.takeIf { it.size == 32 }
    }

    private fun encryptAesGcm(key: ByteArray, plaintext: ByteArray): ByteArray {
        val iv = ByteArray(12).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(iv.size + ct.size).put(iv).put(ct).array()
    }

    private fun decryptAesGcm(key: ByteArray, blob: ByteArray): ByteArray {
        require(blob.size > 12) { "Invalid encrypted draft payload." }
        val iv = blob.copyOfRange(0, 12)
        val ct = blob.copyOfRange(12, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }

    companion object {
        const val CRYPTOMATOR_PREFIX = "cryptomator:"
        private const val DRAFT_KEY_SECRET_ALIAS = "notepad_hot_exit_aes_key_v1"

        fun classifyPrivatePath(
            mountId: String?,
            path: String?,
            uriString: String?,
            hiddenLanRoots: Set<String>
        ): Boolean {
            if (mountId?.startsWith(CRYPTOMATOR_PREFIX, ignoreCase = true) == true) return true
            val combined = "${path.orEmpty()} ${uriString.orEmpty()}".lowercase(Locale.US)
            if (combined.contains(".nomedia") || combined.contains("hidden:")) return true
            return hiddenLanRoots.any { root ->
                root.isNotBlank() && combined.contains(root.lowercase(Locale.US))
            }
        }
    }
}

object NotepadWorkspaceCodec {
    fun encode(state: NotepadWorkspaceState): String = ImmichJson.stringify(
        ImmichJson.obj(
            "activeTabId" to state.activeTabId,
            "secondaryTabId" to state.secondaryTabId,
            "isSplitCloned" to state.isSplitCloned,
            "splitSyncVertical" to state.splitSyncVertical,
            "splitSyncHorizontal" to state.splitSyncHorizontal,
            "splitDiffHighlight" to state.splitDiffHighlight,
            "nextScratchpadSeq" to state.nextScratchpadSeq,
            "tabs" to ImmichJson.arr(state.tabs.map(::encodeTab))
        )
    )

    fun decode(rawJson: String): NotepadWorkspaceState? {
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val tabs = root.array("tabs")?.objects()?.mapNotNull(::decodeTab).orEmpty()
        return NotepadWorkspaceState(
            tabs = tabs,
            activeTabId = root.nonBlankString("activeTabId"),
            secondaryTabId = root.nonBlankString("secondaryTabId"),
            isSplitCloned = root.boolean("isSplitCloned") ?: false,
            splitSyncVertical = root.boolean("splitSyncVertical") ?: true,
            splitSyncHorizontal = root.boolean("splitSyncHorizontal") ?: false,
            splitDiffHighlight = root.boolean("splitDiffHighlight") ?: false,
            nextScratchpadSeq = (root.int("nextScratchpadSeq") ?: 1).coerceAtLeast(1)
        )
    }

    private fun encodeTab(t: NotepadTabRecord): ImmichJsonObject = ImmichJson.obj(
        "tabId" to t.tabId,
        "title" to t.title,
        "isScratchpad" to t.isScratchpad,
        "mountId" to t.mountId,
        "path" to t.path,
        "uriString" to t.uriString,
        "isPinned" to t.isPinned,
        "isDirty" to t.isDirty,
        "isPrivateOrVault" to t.isPrivateOrVault,
        "isCryptomatorVault" to t.isCryptomatorVault,
        "encodingId" to t.encodingId,
        "lineEndingName" to t.lineEndingName,
        "languageId" to t.languageId,
        "caretOffset" to t.caretOffset,
        "scrollLine" to t.scrollLine,
        "diskLastModifiedMs" to t.diskLastModifiedMs,
        "diskSizeBytes" to t.diskSizeBytes,
        "draftFileName" to t.draftFileName,
        "isEncryptedDraft" to t.isEncryptedDraft
    )

    private fun decodeTab(o: ImmichJsonObject): NotepadTabRecord? {
        val tabId = o.nonBlankString("tabId") ?: return null
        val title = o.nonBlankString("title") ?: return null
        return NotepadTabRecord(
            tabId = tabId,
            title = title,
            isScratchpad = o.boolean("isScratchpad") ?: false,
            mountId = o.nonBlankString("mountId"),
            path = o.nonBlankString("path"),
            uriString = o.nonBlankString("uriString"),
            isPinned = o.boolean("isPinned") ?: false,
            isDirty = o.boolean("isDirty") ?: false,
            isPrivateOrVault = o.boolean("isPrivateOrVault") ?: false,
            isCryptomatorVault = o.boolean("isCryptomatorVault") ?: false,
            encodingId = o.nonBlankString("encodingId") ?: NotepadEncoding.UTF_8.id,
            lineEndingName = o.nonBlankString("lineEndingName") ?: NotepadLineEnding.LF.name,
            languageId = o.nonBlankString("languageId") ?: NotepadLanguage.PLAIN.id,
            caretOffset = (o.int("caretOffset") ?: 0).coerceAtLeast(0),
            scrollLine = (o.int("scrollLine") ?: 0).coerceAtLeast(0),
            diskLastModifiedMs = o.long("diskLastModifiedMs") ?: 0L,
            diskSizeBytes = o.long("diskSizeBytes") ?: 0L,
            draftFileName = o.nonBlankString("draftFileName"),
            isEncryptedDraft = o.boolean("isEncryptedDraft") ?: false
        )
    }
}
