package com.danielsapps.suite1337.core.explorer.watch

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Atomic pure-Kotlin (`ImmichJson`) repository for local Watch-Folder Automation Rules,
 * stored at `filesDir/watch_folder_rules.json` with `.1337backup` v2 export/import hooks.
 */
class WatchFolderRuleRepository(
    private val storeFile: File,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val _rulesFlow = MutableStateFlow<List<WatchFolderRule>>(emptyList())
    val rulesFlow: StateFlow<List<WatchFolderRule>> = _rulesFlow.asStateFlow()

    @Volatile
    private var loaded = false

    suspend fun loadRules(): List<WatchFolderRule> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val list = readLocked()
            loaded = true
            _rulesFlow.value = list
            list
        }
    }

    suspend fun getRulesSnapshot(): List<WatchFolderRule> =
        if (loaded) _rulesFlow.value else loadRules()

    suspend fun upsertRule(rule: WatchFolderRule): WatchFolderRule = withContext(Dispatchers.IO) {
        val clean = rule.copy(
            name = rule.name.trim().ifBlank { rule.watchedDirPath.substringAfterLast('/').ifBlank { "Rule" } },
            watchedDirPath = rule.watchedDirPath.trim().trimEnd('/').ifBlank { rule.watchedDirPath.trim() },
            globPattern = rule.globPattern.trim().ifBlank { "*" },
            debounceSeconds = rule.debounceSeconds.coerceIn(1, 300)
        )
        mutex.withLock {
            val current = if (loaded) _rulesFlow.value else readLocked()
            val idx = current.indexOfFirst { it.id == clean.id }
            val updated = if (idx >= 0) {
                current.toMutableList().apply { set(idx, clean) }
            } else {
                listOf(clean) + current
            }
            writeLocked(updated)
            loaded = true
            _rulesFlow.value = updated
        }
        clean
    }

    suspend fun setRuleEnabled(ruleId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = if (loaded) _rulesFlow.value else readLocked()
            val updated = current.map { if (it.id == ruleId) it.copy(enabled = enabled) else it }
            writeLocked(updated)
            loaded = true
            _rulesFlow.value = updated
        }
    }

    suspend fun recordRuleRun(ruleId: String, atMs: Long = clockMs()) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = if (loaded) _rulesFlow.value else readLocked()
            val updated = current.map { if (it.id == ruleId) it.copy(lastRunAtMs = atMs) else it }
            writeLocked(updated)
            loaded = true
            _rulesFlow.value = updated
        }
    }

    suspend fun deleteRule(ruleId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = if (loaded) _rulesFlow.value else readLocked()
            val updated = current.filterNot { it.id == ruleId }
            writeLocked(updated)
            loaded = true
            _rulesFlow.value = updated
        }
    }

    suspend fun exportBackupJson(): String = withContext(Dispatchers.IO) {
        WatchFolderRuleCodec.encodeRulesJson(getRulesSnapshot())
    }

    suspend fun importBackupJson(rawJson: String, merge: Boolean): Int = withContext(Dispatchers.IO) {
        val incoming = WatchFolderRuleCodec.decodeRulesJson(rawJson)
        if (incoming.isEmpty()) return@withContext 0
        mutex.withLock {
            val current = if (merge) (if (loaded) _rulesFlow.value else readLocked()) else emptyList()
            val merged = LinkedHashMap<String, WatchFolderRule>()
            current.forEach { merged[it.id] = it }
            incoming.forEach { merged[it.id] = it }
            val result = merged.values.toList()
            writeLocked(result)
            loaded = true
            _rulesFlow.value = result
        }
        incoming.size
    }

    private fun readLocked(): List<WatchFolderRule> {
        if (!storeFile.isFile) return emptyList()
        val raw = runCatching { storeFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return emptyList()
        return WatchFolderRuleCodec.decodeRulesJson(raw)
    }

    private fun writeLocked(rules: List<WatchFolderRule>) {
        storeFile.parentFile?.mkdirs()
        val tmp = File(storeFile.parentFile, "${storeFile.name}.1337part")
        tmp.writeText(WatchFolderRuleCodec.encodeRulesJson(rules), StandardCharsets.UTF_8)
        Files.move(tmp.toPath(), storeFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
