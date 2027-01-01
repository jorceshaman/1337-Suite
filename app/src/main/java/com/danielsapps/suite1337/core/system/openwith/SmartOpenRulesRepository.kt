package com.danielsapps.suite1337.core.system.openwith

import android.content.Context
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Pure-Kotlin JSON codec built on [ImmichJson] so `.1337backup` v2 and JVM unit tests
 * round-trip deterministically without `org.json` Android stubs.
 */
object SmartOpenConfigCodec {

    fun encode(config: SmartOpenConfig): String {
        val defaults = config.globalDefaults.normalized()
        val categoriesObj = ImmichJson.obj(
            *config.categories.entries.map { (catId, cfg) ->
                catId to ImmichJson.obj(
                    "enabled" to cfg.enabled,
                    "starredTargetKey" to cfg.starredTargetKey,
                    "useGlobalDefaults" to cfg.useGlobalDefaults,
                    "timerMode" to cfg.timerMode?.name,
                    "countdownSeconds" to cfg.countdownSeconds,
                    "hideCountdownBar" to cfg.hideCountdownBar,
                    "layout" to cfg.layout?.name,
                    "columns" to cfg.columns,
                    "sortOrder" to cfg.sortOrder?.name,
                    "disablePopupAnimation" to cfg.disablePopupAnimation,
                    "hiddenTargetKeys" to ImmichJson.arr(cfg.hiddenTargetKeys.sorted()),
                    "manualOrderKeys" to ImmichJson.arr(cfg.manualOrderKeys),
                    "usageCounts" to ImmichJson.obj(
                        *cfg.usageCounts.entries.map { (k, v) -> k to v }.toTypedArray()
                    )
                )
            }.toTypedArray()
        )
        val overridesObj = ImmichJson.obj(
            *config.activeOverrides.entries.map { (catId, ov) ->
                catId to ImmichJson.obj(
                    "categoryId" to ov.categoryId,
                    "targetKey" to ov.targetKey,
                    "targetLabel" to ov.targetLabel,
                    "mode" to ov.mode.name,
                    "remainingOpens" to ov.remainingOpens,
                    "expiresAtEpochMs" to ov.expiresAtEpochMs
                )
            }.toTypedArray()
        )
        val root = ImmichJson.obj(
            "schemaVersion" to SCHEMA_VERSION,
            "globalDefaults" to ImmichJson.obj(
                "timerMode" to defaults.timerMode.name,
                "countdownSeconds" to defaults.countdownSeconds,
                "hideCountdownBar" to defaults.hideCountdownBar,
                "layout" to defaults.layout.name,
                "columns" to defaults.columns,
                "sortOrder" to defaults.sortOrder.name,
                "disablePopupAnimation" to defaults.disablePopupAnimation
            ),
            "categories" to categoriesObj,
            "domainRules" to ImmichJson.arr(
                config.domainRules.map { rule ->
                    ImmichJson.obj(
                        "id" to rule.id,
                        "hostPattern" to rule.hostPattern,
                        "pathPrefix" to rule.pathPrefix,
                        "targetKey" to rule.targetKey,
                        "targetLabel" to rule.targetLabel,
                        "action" to rule.action.name,
                        "enabled" to rule.enabled
                    )
                }
            ),
            "trackingCleaner" to ImmichJson.obj(
                "enabled" to config.trackingCleaner.enabled,
                "customKeys" to ImmichJson.arr(config.trackingCleaner.customKeys.sorted())
            ),
            "activeOverrides" to overridesObj
        )
        return ImmichJson.stringify(root)
    }

    fun decode(rawJson: String): SmartOpenConfig? {
        if (rawJson.isBlank()) return null
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val defaultsObj = root.obj("globalDefaults")
        val defaults = SmartOpenGlobalDefaults(
            timerMode = SmartOpenTimerMode.fromName(defaultsObj?.string("timerMode")),
            countdownSeconds = defaultsObj?.int("countdownSeconds") ?: SmartOpenGlobalDefaults.DEFAULT_COUNTDOWN_SECONDS,
            hideCountdownBar = defaultsObj?.boolean("hideCountdownBar") ?: false,
            layout = SmartOpenPopupLayout.fromName(defaultsObj?.string("layout")),
            columns = defaultsObj?.int("columns") ?: SmartOpenGlobalDefaults.DEFAULT_COLUMNS,
            sortOrder = SmartOpenSortOrder.fromName(defaultsObj?.string("sortOrder")),
            disablePopupAnimation = defaultsObj?.boolean("disablePopupAnimation") ?: false
        ).normalized()

        val categoriesMap = LinkedHashMap<String, SmartOpenCategoryConfig>()
        root.obj("categories")?.fields?.forEach { (catId, element) ->
            val obj = element as? ImmichJsonObject ?: return@forEach
            val usageObj = obj.obj("usageCounts")
            val usage = LinkedHashMap<String, Int>()
            usageObj?.fields?.forEach { (targetKey, _) ->
                val count = usageObj.int(targetKey)
                if (count != null && count > 0) usage[targetKey] = count
            }
            categoriesMap[catId] = SmartOpenCategoryConfig(
                enabled = obj.boolean("enabled") ?: false,
                starredTargetKey = obj.nonBlankString("starredTargetKey"),
                useGlobalDefaults = obj.boolean("useGlobalDefaults") ?: true,
                timerMode = obj.nonBlankString("timerMode")?.let(SmartOpenTimerMode::fromName),
                countdownSeconds = obj.int("countdownSeconds")?.coerceIn(0, SmartOpenGlobalDefaults.MAX_COUNTDOWN_SECONDS),
                hideCountdownBar = obj.boolean("hideCountdownBar"),
                layout = obj.nonBlankString("layout")?.let(SmartOpenPopupLayout::fromName),
                columns = obj.int("columns")?.coerceIn(SmartOpenGlobalDefaults.MIN_COLUMNS, SmartOpenGlobalDefaults.MAX_COLUMNS),
                sortOrder = obj.nonBlankString("sortOrder")?.let(SmartOpenSortOrder::fromName),
                disablePopupAnimation = obj.boolean("disablePopupAnimation"),
                hiddenTargetKeys = obj.array("hiddenTargetKeys")?.strings()?.filter { it.isNotBlank() }?.toSet().orEmpty(),
                manualOrderKeys = obj.array("manualOrderKeys")?.strings()?.filter { it.isNotBlank() }.orEmpty(),
                usageCounts = usage
            )
        }

        val rules = root.array("domainRules")?.objects()?.mapNotNull { obj ->
            val host = obj.nonBlankString("hostPattern") ?: return@mapNotNull null
            val targetKey = obj.nonBlankString("targetKey") ?: return@mapNotNull null
            SmartOpenDomainRule(
                id = obj.nonBlankString("id") ?: UUID.randomUUID().toString(),
                hostPattern = host,
                pathPrefix = obj.string("pathPrefix").orEmpty(),
                targetKey = targetKey,
                targetLabel = obj.string("targetLabel").orEmpty(),
                action = DomainRuleAction.fromName(obj.string("action")),
                enabled = obj.boolean("enabled") ?: true
            )
        }.orEmpty()

        val cleanerObj = root.obj("trackingCleaner")
        val cleaner = SmartOpenTrackingCleanerConfig(
            enabled = cleanerObj?.boolean("enabled") ?: false,
            customKeys = cleanerObj?.array("customKeys")?.strings()
                ?.mapNotNull { it.trim().lowercase().takeIf(String::isNotEmpty) }
                ?.toSet().orEmpty()
        )

        val overrides = LinkedHashMap<String, SmartOpenTempOverride>()
        root.obj("activeOverrides")?.fields?.forEach { (catId, element) ->
            val obj = element as? ImmichJsonObject ?: return@forEach
            val targetKey = obj.nonBlankString("targetKey") ?: return@forEach
            val mode = TempOverrideMode.fromName(obj.string("mode"))
            if (mode == TempOverrideMode.JUST_ONCE) return@forEach
            overrides[catId] = SmartOpenTempOverride(
                categoryId = obj.nonBlankString("categoryId") ?: catId,
                targetKey = targetKey,
                targetLabel = obj.string("targetLabel").orEmpty(),
                mode = mode,
                remainingOpens = obj.int("remainingOpens"),
                expiresAtEpochMs = obj.long("expiresAtEpochMs")
            )
        }

        return SmartOpenConfig(
            globalDefaults = defaults,
            categories = categoriesMap,
            domainRules = rules,
            trackingCleaner = cleaner,
            activeOverrides = overrides
        )
    }

    fun merge(existing: SmartOpenConfig, incoming: SmartOpenConfig): SmartOpenConfig {
        val mergedCategories = LinkedHashMap<String, SmartOpenCategoryConfig>(existing.categories)
        for ((catId, incCfg) in incoming.categories) {
            val prev = mergedCategories[catId]
            if (prev == null) {
                mergedCategories[catId] = incCfg
            } else {
                val mergedUsage = LinkedHashMap<String, Int>(prev.usageCounts)
                incCfg.usageCounts.forEach { (k, v) -> mergedUsage[k] = maxOf(mergedUsage[k] ?: 0, v) }
                mergedCategories[catId] = incCfg.copy(
                    hiddenTargetKeys = prev.hiddenTargetKeys + incCfg.hiddenTargetKeys,
                    manualOrderKeys = (incCfg.manualOrderKeys + prev.manualOrderKeys).distinct(),
                    usageCounts = mergedUsage
                )
            }
        }
        val ruleById = LinkedHashMap<String, SmartOpenDomainRule>()
        existing.domainRules.forEach { ruleById[it.id] = it }
        incoming.domainRules.forEach { ruleById[it.id] = it }
        return SmartOpenConfig(
            globalDefaults = incoming.globalDefaults.normalized(),
            categories = mergedCategories,
            domainRules = ruleById.values.toList(),
            trackingCleaner = SmartOpenTrackingCleanerConfig(
                enabled = existing.trackingCleaner.enabled || incoming.trackingCleaner.enabled,
                customKeys = existing.trackingCleaner.customKeys + incoming.trackingCleaner.customKeys
            ),
            activeOverrides = existing.activeOverrides + incoming.activeOverrides
        )
    }

    private const val SCHEMA_VERSION = 1
}

data class SmartOpenCountdownState(
    val mode: SmartOpenTimerMode,
    val totalMs: Long,
    val remainingMs: Long,
    val isPaused: Boolean,
    val isFired: Boolean,
    val isCancelled: Boolean,
    val targetKey: String?
) {
    val progressFraction: Float
        get() = if (totalMs <= 0L) 0f else (remainingMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)

    val remainingWholeSeconds: Int
        get() = if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1000L).toInt()
}

/** Pure-Kotlin countdown state machine for delayed-default auto-open. */
object SmartOpenCountdownMachine {

    fun initial(
        mode: SmartOpenTimerMode,
        durationSeconds: Int,
        targetKey: String?
    ): SmartOpenCountdownState {
        if (targetKey.isNullOrBlank()) {
            return SmartOpenCountdownState(
                mode = SmartOpenTimerMode.MANUAL,
                totalMs = 0L,
                remainingMs = 0L,
                isPaused = true,
                isFired = false,
                isCancelled = false,
                targetKey = null
            )
        }
        val clampedSec = durationSeconds.coerceIn(0, SmartOpenGlobalDefaults.MAX_COUNTDOWN_SECONDS)
        return when {
            mode == SmartOpenTimerMode.INSTANT || (mode == SmartOpenTimerMode.COUNTDOWN && clampedSec == 0) ->
                SmartOpenCountdownState(
                    mode = SmartOpenTimerMode.INSTANT,
                    totalMs = 0L,
                    remainingMs = 0L,
                    isPaused = false,
                    isFired = true,
                    isCancelled = false,
                    targetKey = targetKey
                )
            mode == SmartOpenTimerMode.MANUAL ->
                SmartOpenCountdownState(
                    mode = SmartOpenTimerMode.MANUAL,
                    totalMs = 0L,
                    remainingMs = 0L,
                    isPaused = true,
                    isFired = false,
                    isCancelled = false,
                    targetKey = targetKey
                )
            else -> {
                val totalMs = clampedSec.coerceAtLeast(1) * 1000L
                SmartOpenCountdownState(
                    mode = SmartOpenTimerMode.COUNTDOWN,
                    totalMs = totalMs,
                    remainingMs = totalMs,
                    isPaused = false,
                    isFired = false,
                    isCancelled = false,
                    targetKey = targetKey
                )
            }
        }
    }

    fun tick(state: SmartOpenCountdownState, deltaMs: Long): SmartOpenCountdownState {
        if (state.mode != SmartOpenTimerMode.COUNTDOWN ||
            state.isPaused ||
            state.isFired ||
            state.isCancelled ||
            state.targetKey.isNullOrBlank()
        ) {
            return state
        }
        val nextRemaining = (state.remainingMs - deltaMs.coerceAtLeast(0L)).coerceAtLeast(0L)
        return state.copy(
            remainingMs = nextRemaining,
            isFired = nextRemaining == 0L
        )
    }

    fun pauseOnUserInteraction(state: SmartOpenCountdownState): SmartOpenCountdownState {
        if (state.mode != SmartOpenTimerMode.COUNTDOWN || state.isFired || state.isCancelled) return state
        return state.copy(isPaused = true)
    }

    fun resume(state: SmartOpenCountdownState): SmartOpenCountdownState {
        if (state.mode != SmartOpenTimerMode.COUNTDOWN || state.isFired || state.isCancelled || state.targetKey.isNullOrBlank()) {
            return state
        }
        return state.copy(isPaused = false)
    }

    fun cancel(state: SmartOpenCountdownState): SmartOpenCountdownState =
        state.copy(isPaused = true, isCancelled = true)
}

/** Pure-Kotlin temporary override session calculator (counter decrement & timestamp expiry). */
object SmartOpenTempOverrideEngine {

    fun create(
        category: SmartOpenCategory,
        targetKey: String,
        targetLabel: String = "",
        mode: TempOverrideMode,
        nowMs: Long
    ): SmartOpenTempOverride? {
        if (targetKey.isBlank()) return null
        return when (mode) {
            TempOverrideMode.JUST_ONCE -> null
            TempOverrideMode.NEXT_5_OPENS -> SmartOpenTempOverride(
                categoryId = category.id,
                targetKey = targetKey,
                targetLabel = targetLabel,
                mode = mode,
                remainingOpens = mode.maxOpens ?: 5,
                expiresAtEpochMs = null
            )
            TempOverrideMode.MINUTES_15, TempOverrideMode.HOUR_1 -> SmartOpenTempOverride(
                categoryId = category.id,
                targetKey = targetKey,
                targetLabel = targetLabel,
                mode = mode,
                remainingOpens = null,
                expiresAtEpochMs = nowMs + (mode.durationMs ?: 0L)
            )
        }
    }

    fun isActive(override: SmartOpenTempOverride?, nowMs: Long): Boolean {
        if (override == null || override.targetKey.isBlank()) return false
        return when (override.mode) {
            TempOverrideMode.JUST_ONCE -> false
            TempOverrideMode.NEXT_5_OPENS -> (override.remainingOpens ?: 0) > 0
            TempOverrideMode.MINUTES_15, TempOverrideMode.HOUR_1 ->
                (override.expiresAtEpochMs ?: Long.MIN_VALUE) > nowMs
        }
    }

    /**
     * Returns `(matchedTargetKey, updatedOverrideOrNull)`.
     * Decrements open counters (dropping when `<= 0`) and drops expired timestamp overrides.
     */
    fun consume(
        override: SmartOpenTempOverride?,
        nowMs: Long
    ): Pair<String?, SmartOpenTempOverride?> {
        if (!isActive(override, nowMs) || override == null) return null to null
        return when (override.mode) {
            TempOverrideMode.JUST_ONCE -> null to null
            TempOverrideMode.NEXT_5_OPENS -> {
                val next = (override.remainingOpens ?: 0) - 1
                override.targetKey to if (next > 0) override.copy(remainingOpens = next) else null
            }
            TempOverrideMode.MINUTES_15, TempOverrideMode.HOUR_1 -> override.targetKey to override
        }
    }
}

/**
 * Atomic JSON-file repository for Smart Open With rules, per-category preferences,
 * URL tracking cleaner settings, and temporary override sessions.
 * Uses an injectable [storageFile] + [clockMs] so JVM unit tests run with `@TempDir`.
 */
class SmartOpenRulesRepository(
    private val storageFile: File,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    constructor(context: Context) : this(
        storageFile = File(context.applicationContext.filesDir, DEFAULT_FILE_NAME),
        clockMs = System::currentTimeMillis
    )

    private val mutex = Mutex()

    @Volatile
    private var loaded = false

    private val _configFlow = MutableStateFlow(SmartOpenConfig())
    val configFlow: StateFlow<SmartOpenConfig> = _configFlow.asStateFlow()

    fun hasPersistedConfigFile(): Boolean = storageFile.isFile && storageFile.length() > 0L

    fun loadSyncIfNeeded(): SmartOpenConfig {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    _configFlow.value = readFromDisk()
                    loaded = true
                }
            }
        }
        return _configFlow.value
    }

    suspend fun awaitLoadedConfig(): SmartOpenConfig = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!loaded) {
                _configFlow.value = readFromDisk()
                loaded = true
            }
            pruneExpiredOverridesLocked(_configFlow.value)
        }
    }

    private suspend fun mutate(transform: (SmartOpenConfig) -> SmartOpenConfig): SmartOpenConfig =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!loaded) {
                    _configFlow.value = readFromDisk()
                    loaded = true
                }
                val updated = transform(_configFlow.value)
                writeToDiskAtomic(updated)
                _configFlow.value = updated
                updated
            }
        }

    private fun readFromDisk(): SmartOpenConfig {
        if (!storageFile.isFile) return SmartOpenConfig()
        val raw = runCatching { storageFile.readText(StandardCharsets.UTF_8) }.getOrNull().orEmpty()
        return SmartOpenConfigCodec.decode(raw) ?: SmartOpenConfig()
    }

    private fun writeToDiskAtomic(config: SmartOpenConfig) {
        storageFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val encoded = SmartOpenConfigCodec.encode(config)
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.writeText(encoded, StandardCharsets.UTF_8)
        if (!tmp.renameTo(storageFile)) {
            storageFile.writeText(encoded, StandardCharsets.UTF_8)
            tmp.delete()
        }
    }

    private fun pruneExpiredOverridesLocked(config: SmartOpenConfig): SmartOpenConfig {
        val now = clockMs()
        val active = config.activeOverrides.filterValues { SmartOpenTempOverrideEngine.isActive(it, now) }
        if (active.size == config.activeOverrides.size) return config
        val updated = config.copy(activeOverrides = active)
        writeToDiskAtomic(updated)
        _configFlow.value = updated
        return updated
    }

    suspend fun setCategoryEnabled(category: SmartOpenCategory, enabled: Boolean) {
        mutate { cfg ->
            val current = cfg.categoryConfig(category)
            cfg.copy(categories = cfg.categories + (category.id to current.copy(enabled = enabled)))
        }
    }

    suspend fun updateGlobalDefaults(defaults: SmartOpenGlobalDefaults) {
        mutate { cfg -> cfg.copy(globalDefaults = defaults.normalized()) }
    }

    suspend fun updateCategoryConfig(category: SmartOpenCategory, transform: (SmartOpenCategoryConfig) -> SmartOpenCategoryConfig) {
        mutate { cfg ->
            val next = transform(cfg.categoryConfig(category))
            cfg.copy(categories = cfg.categories + (category.id to next))
        }
    }

    suspend fun setStarredDefault(category: SmartOpenCategory, targetKey: String?) {
        updateCategoryConfig(category) { it.copy(starredTargetKey = targetKey?.takeIf(String::isNotBlank)) }
    }

    suspend fun setTargetHidden(category: SmartOpenCategory, targetKey: String, hidden: Boolean) {
        updateCategoryConfig(category) { current ->
            val nextHidden = if (hidden) current.hiddenTargetKeys + targetKey else current.hiddenTargetKeys - targetKey
            val nextStar = if (hidden && current.starredTargetKey == targetKey) null else current.starredTargetKey
            current.copy(hiddenTargetKeys = nextHidden, starredTargetKey = nextStar)
        }
    }

    suspend fun moveTargetInManualOrder(
        category: SmartOpenCategory,
        orderedKeys: List<String>,
        targetKey: String,
        delta: Int
    ) {
        updateCategoryConfig(category) { current ->
            val merged = (current.manualOrderKeys + orderedKeys).distinct().toMutableList()
            val idx = merged.indexOf(targetKey)
            if (idx < 0) return@updateCategoryConfig current
            val targetIdx = (idx + delta).coerceIn(0, merged.lastIndex)
            if (targetIdx == idx) return@updateCategoryConfig current
            merged.add(targetIdx, merged.removeAt(idx))
            current.copy(manualOrderKeys = merged)
        }
    }

    suspend fun recordTargetUsed(category: SmartOpenCategory, targetKey: String) {
        if (targetKey.isBlank()) return
        updateCategoryConfig(category) { current ->
            val nextCount = (current.usageCounts[targetKey] ?: 0) + 1
            current.copy(usageCounts = current.usageCounts + (targetKey to nextCount))
        }
    }

    suspend fun upsertDomainRule(rule: SmartOpenDomainRule) {
        val cleanHost = DomainRuleMatcher.normalizeHostPattern(rule.hostPattern)
        if (cleanHost.isEmpty() || rule.targetKey.isBlank()) return
        val normalized = rule.copy(
            id = rule.id.ifBlank { UUID.randomUUID().toString() },
            hostPattern = cleanHost,
            pathPrefix = DomainRuleMatcher.normalizePathPrefix(rule.pathPrefix)
        )
        mutate { cfg ->
            val idx = cfg.domainRules.indexOfFirst { it.id == normalized.id }
            val nextRules = if (idx >= 0) {
                cfg.domainRules.toMutableList().apply { set(idx, normalized) }
            } else {
                cfg.domainRules + normalized
            }
            cfg.copy(domainRules = nextRules)
        }
    }

    suspend fun deleteDomainRule(ruleId: String) {
        mutate { cfg -> cfg.copy(domainRules = cfg.domainRules.filterNot { it.id == ruleId }) }
    }

    suspend fun setDomainRuleEnabled(ruleId: String, enabled: Boolean) {
        mutate { cfg ->
            cfg.copy(
                domainRules = cfg.domainRules.map { if (it.id == ruleId) it.copy(enabled = enabled) else it }
            )
        }
    }

    suspend fun setTrackingCleanerEnabled(enabled: Boolean) {
        mutate { cfg -> cfg.copy(trackingCleaner = cfg.trackingCleaner.copy(enabled = enabled)) }
    }

    suspend fun addCustomTrackingKey(rawKey: String) {
        val clean = rawKey.trim().lowercase()
        if (clean.isEmpty()) return
        mutate { cfg ->
            cfg.copy(
                trackingCleaner = cfg.trackingCleaner.copy(
                    customKeys = cfg.trackingCleaner.customKeys + clean
                )
            )
        }
    }

    suspend fun removeCustomTrackingKey(key: String) {
        val clean = key.trim().lowercase()
        mutate { cfg ->
            cfg.copy(
                trackingCleaner = cfg.trackingCleaner.copy(
                    customKeys = cfg.trackingCleaner.customKeys - clean
                )
            )
        }
    }

    suspend fun startTemporaryOverride(
        category: SmartOpenCategory,
        targetKey: String,
        targetLabel: String,
        mode: TempOverrideMode
    ): SmartOpenTempOverride? {
        val created = SmartOpenTempOverrideEngine.create(
            category = category,
            targetKey = targetKey,
            targetLabel = targetLabel,
            mode = mode,
            nowMs = clockMs()
        ) ?: return null
        mutate { cfg -> cfg.copy(activeOverrides = cfg.activeOverrides + (category.id to created)) }
        return created
    }

    suspend fun consumeTemporaryOverride(category: SmartOpenCategory): String? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!loaded) {
                    _configFlow.value = readFromDisk()
                    loaded = true
                }
                val current = _configFlow.value
                val (targetKey, updated) = SmartOpenTempOverrideEngine.consume(
                    current.activeOverrides[category.id],
                    clockMs()
                )
                val nextOverrides = if (updated == null) {
                    current.activeOverrides - category.id
                } else {
                    current.activeOverrides + (category.id to updated)
                }
                if (nextOverrides != current.activeOverrides) {
                    val nextConfig = current.copy(activeOverrides = nextOverrides)
                    writeToDiskAtomic(nextConfig)
                    _configFlow.value = nextConfig
                }
                targetKey
            }
        }

    suspend fun clearTemporaryOverride(category: SmartOpenCategory) {
        mutate { cfg -> cfg.copy(activeOverrides = cfg.activeOverrides - category.id) }
    }

    suspend fun exportBackupJson(): String = SmartOpenConfigCodec.encode(awaitLoadedConfig())

    suspend fun importBackupJson(rawJson: String, merge: Boolean): Int {
        val decoded = SmartOpenConfigCodec.decode(rawJson) ?: return 0
        mutate { existing ->
            if (merge) SmartOpenConfigCodec.merge(existing, decoded) else decoded
        }
        return decoded.categories.count { it.value.enabled } + decoded.domainRules.size
    }

    companion object {
        const val DEFAULT_FILE_NAME = "smart_open_with_config.json"
    }
}
