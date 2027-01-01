package com.danielsapps.suite1337.core.system.openwith

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.core.settings.AppSettings
import java.util.Locale

data class CleanedUrlResult(
    val originalUrl: String,
    val cleanedUrl: String,
    val strippedParamNames: List<String>
) {
    val wasModified: Boolean get() = strippedParamNames.isNotEmpty() && cleanedUrl != originalUrl
}

/**
 * Pure-Kotlin RFC-3986 URL tracking-parameter cleaner.
 * Preserves `#fragment` verbatim and leaves non-tracking query parameters in order.
 */
object TrackingUrlCleaner {

    val DEFAULT_EXACT_KEYS: Set<String> = setOf(
        "fbclid", "gclid", "dclid", "igshid", "mc_eid", "si", "ref_src"
    )
    const val DEFAULT_PREFIX_UTM = "utm_"

    fun clean(
        rawUrl: String,
        config: SmartOpenTrackingCleanerConfig
    ): CleanedUrlResult {
        if (!config.enabled) {
            return CleanedUrlResult(rawUrl, rawUrl, emptyList())
        }
        return cleanAlways(rawUrl, config.customKeys)
    }

    fun cleanAlways(
        rawUrl: String,
        customKeys: Set<String> = emptySet()
    ): CleanedUrlResult {
        val trimmed = rawUrl.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") {
            return CleanedUrlResult(rawUrl, rawUrl, emptyList())
        }

        val hashIdx = trimmed.indexOf('#')
        val beforeFragment = if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed
        val fragment = if (hashIdx >= 0) trimmed.substring(hashIdx) else ""

        val queryIdx = beforeFragment.indexOf('?')
        if (queryIdx < 0) {
            return CleanedUrlResult(rawUrl, rawUrl, emptyList())
        }
        val base = beforeFragment.substring(0, queryIdx)
        val rawQuery = beforeFragment.substring(queryIdx + 1)
        if (rawQuery.isEmpty()) {
            return CleanedUrlResult(rawUrl, rawUrl, emptyList())
        }

        val normalizedCustomExact = HashSet<String>()
        val normalizedCustomPrefixes = mutableListOf<String>()
        customKeys.forEach { rawKey ->
            val key = rawKey.trim().lowercase(Locale.US)
            if (key.isEmpty()) return@forEach
            if (key.endsWith("*")) {
                val prefix = key.removeSuffix("*")
                if (prefix.isNotEmpty()) normalizedCustomPrefixes += prefix
            } else {
                normalizedCustomExact += key
            }
        }

        val kept = mutableListOf<String>()
        val stripped = mutableListOf<String>()

        for (segment in rawQuery.split('&')) {
            if (segment.isEmpty()) continue
            val eqIdx = segment.indexOf('=')
            val keyRaw = if (eqIdx >= 0) segment.substring(0, eqIdx) else segment
            val keyLower = keyRaw.lowercase(Locale.US)
            val isTracker = keyLower.startsWith(DEFAULT_PREFIX_UTM) ||
                keyLower in DEFAULT_EXACT_KEYS ||
                keyLower in normalizedCustomExact ||
                normalizedCustomPrefixes.any { keyLower.startsWith(it) }
            if (isTracker) {
                stripped += keyRaw
            } else {
                kept += segment
            }
        }

        if (stripped.isEmpty()) {
            return CleanedUrlResult(rawUrl, rawUrl, emptyList())
        }
        val rebuilt = if (kept.isEmpty()) {
            "$base$fragment"
        } else {
            "$base?${kept.joinToString("&")}$fragment"
        }
        return CleanedUrlResult(
            originalUrl = rawUrl,
            cleanedUrl = rebuilt,
            strippedParamNames = stripped
        )
    }
}

data class ParsedHttpUrl(
    val scheme: String,
    val host: String,
    val path: String
)

/**
 * Pure-Kotlin exact/wildcard/path-prefix matcher for `http`/`https` domain rules.
 * Specificity order: exact host > deeper wildcard > longer path prefix > list order.
 */
object DomainRuleMatcher {

    fun normalizeHostPattern(raw: String): String {
        var clean = raw.trim().lowercase(Locale.US)
        if (clean.startsWith("http://")) clean = clean.removePrefix("http://")
        if (clean.startsWith("https://")) clean = clean.removePrefix("https://")
        clean = clean.substringBefore('/').substringBefore('?').substringBefore('#')
        clean = clean.substringBefore(':').trimEnd('.')
        return clean
    }

    fun normalizePathPrefix(raw: String): String {
        val clean = raw.trim().substringBefore('?').substringBefore('#').removeSuffix("*")
        if (clean.isEmpty()) return ""
        return if (clean.startsWith("/")) clean else "/$clean"
    }

    fun isValidHostPattern(raw: String): Boolean {
        val host = normalizeHostPattern(raw)
        if (host.isEmpty() || host.contains(' ')) return false
        val body = if (host.startsWith("*.")) host.removePrefix("*.") else host
        if (body.isEmpty() || body.contains('*') || !body.contains('.')) return false
        val labels = body.split('.')
        return labels.all { label ->
            label.isNotEmpty() &&
                label.first().isLetterOrDigit() &&
                label.last().isLetterOrDigit() &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
    }

    fun parseHttpUrl(rawUrl: String): ParsedHttpUrl? {
        val trimmed = rawUrl.trim()
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return null
        val rest = trimmed.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#'))
        val authority = if (authorityEnd >= 0) rest.substring(0, authorityEnd) else rest
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringBefore(']') + "]"
        } else {
            hostPort.substringBefore(':')
        }.lowercase(Locale.US).trimEnd('.')
        if (host.isEmpty()) return null
        val afterAuthority = if (authorityEnd >= 0) rest.substring(authorityEnd) else ""
        val path = when {
            afterAuthority.startsWith("/") -> afterAuthority.substringBefore('?').substringBefore('#')
            else -> "/"
        }
        return ParsedHttpUrl(scheme = scheme, host = host, path = path)
    }

    fun matches(rule: SmartOpenDomainRule, url: ParsedHttpUrl): Boolean {
        if (!rule.enabled) return false
        val pattern = normalizeHostPattern(rule.hostPattern)
        if (pattern.isEmpty()) return false
        val hostMatches = if (pattern.startsWith("*.")) {
            val base = pattern.removePrefix("*.")
            base.isNotEmpty() && url.host.endsWith(".$base") && url.host.length > base.length + 1
        } else {
            url.host == pattern
        }
        if (!hostMatches) return false
        val prefix = normalizePathPrefix(rule.pathPrefix)
        if (prefix.isEmpty()) return true
        return url.path == prefix ||
            url.path.startsWith(if (prefix.endsWith("/")) prefix else "$prefix/")
    }

    fun findBestMatch(rawUrl: String, rules: List<SmartOpenDomainRule>): SmartOpenDomainRule? {
        val parsed = parseHttpUrl(rawUrl) ?: return null
        var bestRule: SmartOpenDomainRule? = null
        var bestHostScore = -1
        var bestPathLen = -1
        for (rule in rules) {
            if (!matches(rule, parsed)) continue
            val normHost = normalizeHostPattern(rule.hostPattern)
            val isWildcard = normHost.startsWith("*.")
            val hostScore = if (!isWildcard) 10_000 + normHost.length else normHost.length
            val pathLen = normalizePathPrefix(rule.pathPrefix).length
            if (hostScore > bestHostScore || (hostScore == bestHostScore && pathLen > bestPathLen)) {
                bestRule = rule
                bestHostScore = hostScore
                bestPathLen = pathLen
            }
        }
        return bestRule
    }
}

data class RawResolvedComponent(
    val packageName: String,
    val className: String,
    val label: String,
    val isBrowser: Boolean = false
)

data class SmartOpenCandidateTarget(
    val targetKey: String,
    val packageName: String,
    val className: String,
    val displayLabel: String,
    val isInternalSuiteTarget: Boolean = false,
    val internalTargetId: SmartOpenInternalTargetId? = null,
    val isStarred: Boolean = false,
    val isHidden: Boolean = false,
    val usageCount: Int = 0
)

data class SmartOpenIncomingRequest(
    val uriString: String,
    val mimeType: String?,
    val displayName: String? = null,
    val hasIncomingWriteGrant: Boolean = false,
    val incomingAction: String = Intent.ACTION_VIEW
)

data class SmartOpenForwardPlan(
    val action: String,
    val componentPackage: String,
    val componentClass: String,
    val uriString: String,
    val resolvedMimeType: String?,
    val useAtomicSetDataAndType: Boolean,
    val attachClipData: Boolean,
    val grantReadUriPermission: Boolean,
    val grantWriteUriPermission: Boolean,
    val flags: Int,
    val internalTargetId: SmartOpenInternalTargetId? = null,
    val displayName: String? = null
)

/** Abstraction allowing pure-JVM verification of atomic `setDataAndType`, `ClipData`, and grant flags. */
interface IntentBuilderSink {
    fun setAction(action: String)
    fun setComponent(packageName: String, className: String)
    fun setDataAndTypeAtomic(uriString: String, mimeType: String)
    fun setDataOnly(uriString: String)
    fun attachClipData(uriString: String, label: String?)
    fun addFlags(flags: Int)
    fun putStringExtra(key: String, value: String)
}

object SmartOpenIntentForwarder {

    const val FLAG_ACTIVITY_NEW_TASK_VALUE = Intent.FLAG_ACTIVITY_NEW_TASK
    const val FLAG_GRANT_READ_URI_PERMISSION_VALUE = Intent.FLAG_GRANT_READ_URI_PERMISSION
    const val FLAG_GRANT_WRITE_URI_PERMISSION_VALUE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    const val OWN_MAIN_ACTIVITY_CLASS = "com.danielsapps.suite1337.MainActivity"
    const val OWN_CHOOSER_ACTIVITY_CLASS = "com.danielsapps.suite1337.ui.system.openwith.SmartOpenWithActivity"

    fun externalTargetKey(packageName: String, className: String): String = "$packageName/$className"

    /**
     * Excludes ALL `SmartOpen*Alias` handlers, `SmartOpenWithActivity`, and raw `MainActivity`
     * belonging to our package so the chooser never loops into itself or duplicates `1337 Suite`.
     */
    fun isExcludedOwnComponent(
        packageName: String,
        className: String,
        ownPackageName: String
    ): Boolean {
        if (!packageName.equals(ownPackageName, ignoreCase = false)) return false
        val simpleName = className.substringAfterLast('.')
        return className in SmartOpenCategory.ALL_ALIAS_CLASS_NAMES ||
            className == OWN_CHOOSER_ACTIVITY_CLASS ||
            className == OWN_MAIN_ACTIVITY_CLASS ||
            simpleName.startsWith("SmartOpen")
    }

    fun filterAndInjectCandidates(
        category: SmartOpenCategory,
        rawComponents: List<RawResolvedComponent>,
        ownPackageName: String,
        settings: AppSettings,
        policy: SmartOpenEffectiveCategoryPolicy,
        internalLabelResolver: (SmartOpenInternalTargetId) -> String = { it.id },
        includeHidden: Boolean = false
    ): List<SmartOpenCandidateTarget> {
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<SmartOpenCandidateTarget>()

        // Inject direct internal 1337 Suite targets first (respecting hiddenFeatureIds)
        for (internalId in SmartOpenInternalTargetId.forCategory(category, settings)) {
            val key = internalId.targetKey
            if (!seen.add(key)) continue
            val isHidden = key in policy.hiddenTargetKeys
            if (isHidden && !includeHidden) continue
            result += SmartOpenCandidateTarget(
                targetKey = key,
                packageName = ownPackageName,
                className = OWN_MAIN_ACTIVITY_CLASS,
                displayLabel = internalLabelResolver(internalId),
                isInternalSuiteTarget = true,
                internalTargetId = internalId,
                isStarred = key == policy.starredTargetKey,
                isHidden = isHidden,
                usageCount = policy.usageCounts[key] ?: 0
            )
        }

        for (raw in rawComponents) {
            if (raw.packageName.isBlank() || raw.className.isBlank()) continue
            if (isExcludedOwnComponent(raw.packageName, raw.className, ownPackageName)) continue
            val key = externalTargetKey(raw.packageName, raw.className)
            if (!seen.add(key)) continue
            val isHidden = key in policy.hiddenTargetKeys
            if (isHidden && !includeHidden) continue
            result += SmartOpenCandidateTarget(
                targetKey = key,
                packageName = raw.packageName,
                className = raw.className,
                displayLabel = raw.label.ifBlank { raw.packageName },
                isInternalSuiteTarget = false,
                internalTargetId = null,
                isStarred = key == policy.starredTargetKey,
                isHidden = isHidden,
                usageCount = policy.usageCounts[key] ?: 0
            )
        }

        val manualOrderLookup = policy.manualOrderKeys.withIndex().associate { it.value to it.index }
        return result.sortedWith(
            when (policy.sortOrder) {
                SmartOpenSortOrder.PINNED_MOST_USED -> compareBy<SmartOpenCandidateTarget>(
                    { !it.isStarred },
                    { -it.usageCount },
                    { !it.isInternalSuiteTarget },
                    { it.displayLabel.lowercase(Locale.US) },
                    { it.targetKey }
                )
                SmartOpenSortOrder.PINNED_AZ -> compareBy<SmartOpenCandidateTarget>(
                    { !it.isStarred },
                    { it.displayLabel.lowercase(Locale.US) },
                    { it.targetKey }
                )
                SmartOpenSortOrder.MANUAL_ORDER -> compareBy<SmartOpenCandidateTarget>(
                    { !it.isStarred },
                    { manualOrderLookup[it.targetKey] ?: Int.MAX_VALUE },
                    { it.displayLabel.lowercase(Locale.US) },
                    { it.targetKey }
                )
            }
        )
    }

    fun buildForwardPlan(
        target: SmartOpenCandidateTarget,
        request: SmartOpenIncomingRequest,
        ownPackageName: String,
        overrideUriString: String? = null
    ): SmartOpenForwardPlan {
        val finalUri = (overrideUriString ?: request.uriString).trim()
        val resolvedMime = request.mimeType?.trim()?.takeIf { it.isNotEmpty() && it != "*/*" }
        val isContentUri = finalUri.startsWith("content://", ignoreCase = true)
        val grantRead = isContentUri
        val grantWrite = isContentUri && request.hasIncomingWriteGrant
        var flags = FLAG_ACTIVITY_NEW_TASK_VALUE
        if (grantRead) flags = flags or FLAG_GRANT_READ_URI_PERMISSION_VALUE
        if (grantWrite) flags = flags or FLAG_GRANT_WRITE_URI_PERMISSION_VALUE

        return if (target.isInternalSuiteTarget && target.internalTargetId != null) {
            SmartOpenForwardPlan(
                action = MainActivity.ACTION_SMART_OPEN_INTERNAL,
                componentPackage = ownPackageName,
                componentClass = OWN_MAIN_ACTIVITY_CLASS,
                uriString = finalUri,
                resolvedMimeType = resolvedMime,
                useAtomicSetDataAndType = resolvedMime != null,
                attachClipData = isContentUri,
                grantReadUriPermission = grantRead,
                grantWriteUriPermission = grantWrite,
                flags = flags,
                internalTargetId = target.internalTargetId,
                displayName = request.displayName
            )
        } else {
            SmartOpenForwardPlan(
                action = Intent.ACTION_VIEW,
                componentPackage = target.packageName,
                componentClass = target.className,
                uriString = finalUri,
                resolvedMimeType = resolvedMime,
                useAtomicSetDataAndType = resolvedMime != null,
                attachClipData = isContentUri,
                grantReadUriPermission = grantRead,
                grantWriteUriPermission = grantWrite,
                flags = flags,
                internalTargetId = null,
                displayName = request.displayName
            )
        }
    }

    fun applyPlanToSink(plan: SmartOpenForwardPlan, sink: IntentBuilderSink) {
        sink.setAction(plan.action)
        sink.setComponent(plan.componentPackage, plan.componentClass)
        if (plan.useAtomicSetDataAndType && plan.resolvedMimeType != null) {
            sink.setDataAndTypeAtomic(plan.uriString, plan.resolvedMimeType)
        } else {
            sink.setDataOnly(plan.uriString)
        }
        if (plan.attachClipData) {
            sink.attachClipData(plan.uriString, plan.displayName)
        }
        sink.addFlags(plan.flags)
        plan.internalTargetId?.let {
            sink.putStringExtra(MainActivity.EXTRA_SMART_OPEN_INTERNAL_TARGET, it.id)
        }
        plan.displayName?.takeIf { it.isNotBlank() }?.let {
            sink.putStringExtra(MainActivity.EXTRA_SMART_OPEN_DISPLAY_NAME, it)
        }
    }

    fun buildAndroidIntent(
        plan: SmartOpenForwardPlan,
        incomingIntent: Intent? = null
    ): Intent {
        val out = Intent()
        val parsedUri = Uri.parse(plan.uriString)
        out.action = plan.action
        out.component = ComponentName(plan.componentPackage, plan.componentClass)
        if (plan.useAtomicSetDataAndType && plan.resolvedMimeType != null) {
            out.setDataAndType(parsedUri, plan.resolvedMimeType)
        } else {
            out.data = parsedUri
        }
        if (plan.attachClipData) {
            out.clipData = ClipData.newRawUri(plan.displayName ?: "item", parsedUri)
        }
        out.addFlags(plan.flags)
        incomingIntent?.extras?.let { extras -> copySafeExtras(extras, out) }
        plan.internalTargetId?.let {
            out.putExtra(MainActivity.EXTRA_SMART_OPEN_INTERNAL_TARGET, it.id)
        }
        plan.displayName?.takeIf { it.isNotBlank() }?.let {
            out.putExtra(MainActivity.EXTRA_SMART_OPEN_DISPLAY_NAME, it)
        }
        return out
    }

    private fun copySafeExtras(source: Bundle, target: Intent) {
        val blockedKeys = setOf(
            MainActivity.EXTRA_SMART_OPEN_INTERNAL_TARGET,
            MainActivity.EXTRA_SMART_OPEN_DISPLAY_NAME,
            MainActivity.EXTRA_OPEN_ROUTE
        )
        for (key in source.keySet()) {
            if (key in blockedKeys) continue
            if (key.startsWith("com.danielsapps.suite1337.")) continue
            @Suppress("DEPRECATION")
            when (val value = source.get(key)) {
                is String -> target.putExtra(key, value)
                is CharSequence -> target.putExtra(key, value)
                is Boolean -> target.putExtra(key, value)
                is Int -> target.putExtra(key, value)
                is Long -> target.putExtra(key, value)
                is Float -> target.putExtra(key, value)
                is Double -> target.putExtra(key, value)
                is Byte -> target.putExtra(key, value)
                is Short -> target.putExtra(key, value)
                is Char -> target.putExtra(key, value)
            }
        }
    }

    fun queryCandidatesForCategory(
        context: Context,
        category: SmartOpenCategory,
        settings: AppSettings,
        policy: SmartOpenEffectiveCategoryPolicy,
        liveUri: Uri? = null,
        liveMimeType: String? = null,
        includeHidden: Boolean = false
    ): List<SmartOpenCandidateTarget> {
        val pm = context.packageManager
        val rawMap = LinkedHashMap<String, RawResolvedComponent>()

        val probes = if (liveUri != null) {
            listOf(liveUri.toString() to liveMimeType)
        } else {
            category.probeSpecs
        }

        for ((probeUriStr, probeMime) in probes) {
            val probeIntent = Intent(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addCategory(Intent.CATEGORY_BROWSABLE)
                val uri = Uri.parse(probeUriStr)
                if (!probeMime.isNullOrBlank() && probeMime != "*/*") {
                    setDataAndType(uri, probeMime)
                } else {
                    data = uri
                }
            }
            val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    probeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(probeIntent, PackageManager.MATCH_ALL)
            }
            for (info in infos) {
                val ai = info.activityInfo ?: continue
                val key = externalTargetKey(ai.packageName, ai.name)
                if (key in rawMap) continue
                val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: ai.packageName
                rawMap[key] = RawResolvedComponent(
                    packageName = ai.packageName,
                    className = ai.name,
                    label = label,
                    isBrowser = category == SmartOpenCategory.BROWSER
                )
            }
        }

        return filterAndInjectCandidates(
            category = category,
            rawComponents = rawMap.values.toList(),
            ownPackageName = context.packageName,
            settings = settings,
            policy = policy,
            internalLabelResolver = { context.getString(it.titleRes) },
            includeHidden = includeHidden
        )
    }

    fun launchTarget(
        context: Context,
        target: SmartOpenCandidateTarget,
        request: SmartOpenIncomingRequest,
        incomingIntent: Intent? = null,
        overrideUriString: String? = null
    ): Result<Unit> = runCatching {
        val plan = buildForwardPlan(
            target = target,
            request = request,
            ownPackageName = context.packageName,
            overrideUriString = overrideUriString
        )
        val outIntent = buildAndroidIntent(plan, incomingIntent)
        context.startActivity(outIntent)
    }
}
