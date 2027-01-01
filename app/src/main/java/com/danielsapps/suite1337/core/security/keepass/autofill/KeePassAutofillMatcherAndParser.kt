package com.danielsapps.suite1337.core.security.keepass.autofill

import android.app.assist.AssistStructure
import android.content.Context
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import com.danielsapps.suite1337.core.security.keepass.KeePassDatabase
import com.danielsapps.suite1337.core.security.keepass.KeePassEntry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.system.openwith.AndroidComponentStateGateway
import com.danielsapps.suite1337.core.system.openwith.ComponentStateGateway
import java.net.URI
import java.util.Locale

data class ParsedAutofillRequest(
    val callerPackage: String,
    val webDomain: String?,
    val usernameId: AutofillId?,
    val passwordId: AutofillId?,
    val otpId: AutofillId?
) {
    val hasFillableTargets: Boolean
        get() = usernameId != null || passwordId != null || otpId != null

    val displayOrigin: String
        get() = webDomain?.takeIf { it.isNotBlank() } ?: callerPackage
}

/**
 * Pure-Kotlin credential matcher comparing Android `packageName` (`androidapp://<pkg>`) and
 * normalized web domain against unlocked KeePass vault entries without logging credentials.
 */
object KeePassAutofillMatcher {

    const val SELF_PACKAGE_NAME = "com.danielsapps.suite1337"

    private val KNOWN_BROWSER_PACKAGES = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "org.mozilla.firefox",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.opera.browser",
        "com.vivaldi.browser",
        "com.duckduckgo.mobile.android",
        "org.cromite.cromite",
        "app.vanadium.browser",
        "com.kiwibrowser.browser",
        "com.sec.android.app.sbrowser"
    )

    fun matchEntries(
        database: KeePassDatabase,
        callerPackage: String?,
        webDomain: String?
    ): List<KeePassEntry> {
        val cleanPkg = callerPackage?.trim()?.lowercase(Locale.US).orEmpty()
        if (cleanPkg == SELF_PACKAGE_NAME && webDomain.isNullOrBlank()) return emptyList()
        val normalizedWeb = normalizeDomain(webDomain)
        val isBrowser = cleanPkg in KNOWN_BROWSER_PACKAGES
        if (normalizedWeb == null && (cleanPkg.isEmpty() || isBrowser)) return emptyList()

        val scored = mutableListOf<Pair<Int, KeePassEntry>>()
        for ((_, entry) in database.allEntries(includeRecycleBin = false)) {
            val score = computeMatchScore(entry, cleanPkg, normalizedWeb, isBrowser)
            if (score > 0) scored += score to entry
        }
        return scored.sortedWith(compareByDescending<Pair<Int, KeePassEntry>> { it.first }.thenBy { it.second.title.lowercase(Locale.US) })
            .map { it.second }
    }

    private fun computeMatchScore(
        entry: KeePassEntry,
        callerPackage: String,
        webDomain: String?,
        isBrowser: Boolean
    ): Int {
        val urlCandidates = buildList {
            if (entry.url.isNotBlank()) add(entry.url)
            entry.customFields.forEach { cf ->
                if (!cf.isProtected && cf.key.startsWith("KP2A_URL", ignoreCase = true) && cf.plainValue.isNotBlank()) {
                    add(cf.plainValue)
                }
            }
        }
        var best = 0
        for (raw in urlCandidates) {
            val trimmed = raw.trim()
            if (trimmed.startsWith("androidapp://", ignoreCase = true)) {
                val appPkg = trimmed.substring("androidapp://".length).substringBefore('/').lowercase(Locale.US)
                if (!isBrowser && callerPackage.isNotEmpty() && appPkg == callerPackage) {
                    best = maxOf(best, 100)
                }
                continue
            }
            val entryDomain = normalizeDomain(trimmed) ?: continue
            if (webDomain != null) {
                when {
                    entryDomain == webDomain -> best = maxOf(best, 95)
                    webDomain.endsWith(".$entryDomain") || entryDomain.endsWith(".$webDomain") -> best = maxOf(best, 80)
                    registrableDomain(entryDomain) == registrableDomain(webDomain) -> best = maxOf(best, 65)
                }
            }
        }
        return best
    }

    fun normalizeDomain(raw: String?): String? {
        val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isEmpty()) return null
        val host = runCatching {
            val withScheme = if ("://" in clean) clean else "https://$clean"
            URI(withScheme).host
        }.getOrNull() ?: clean.substringBefore('/').substringBefore(':')
        return host.removePrefix("www.").takeIf { it.contains('.') && it.length >= 3 }
    }

    fun registrableDomain(domain: String): String {
        val parts = domain.split('.').filter { it.isNotBlank() }
        if (parts.size <= 2) return domain
        return "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
    }
}

/**
 * Extracts autofill field IDs and origin from an [AssistStructure] strictly in RAM with zero logging.
 */
object AutofillStructureParser {

    fun parse(structure: AssistStructure): ParsedAutofillRequest {
        val pkg = structure.activityComponent?.packageName.orEmpty()
        var webDomain: String? = null
        var usernameId: AutofillId? = null
        var passwordId: AutofillId? = null
        var otpId: AutofillId? = null

        fun walk(node: AssistStructure.ViewNode?) {
            if (node == null) return
            if (webDomain == null && !node.webDomain.isNullOrBlank()) {
                webDomain = node.webDomain
            }
            val hints = node.autofillHints.orEmpty().map { it.lowercase(Locale.US) }
            val inputType = node.inputType
            val isPasswordType = (inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD) == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                (inputType and InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                (inputType and InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            val hintText = listOfNotNull(node.hint, node.idEntry).joinToString(" ").lowercase(Locale.US)
            val id = node.autofillId
            if (id != null && node.autofillType != View.AUTOFILL_TYPE_NONE) {
                when {
                    passwordId == null && (hints.any { it.contains("password") } || isPasswordType || hintText.contains("password")) ->
                        passwordId = id
                    otpId == null && (hints.any { it.contains("otp") || it.contains("2fa") || it.contains("code") } ||
                        hintText.contains("totp") || hintText.contains("otp") || hintText.contains("2fa")) ->
                        otpId = id
                    usernameId == null && (hints.any { it.contains("username") || it.contains("email") || it.contains("phone") } ||
                        hintText.contains("username") || hintText.contains("email") || hintText.contains("login")) ->
                        usernameId = id
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChildAt(i))
            }
        }

        for (w in 0 until structure.windowNodeCount) {
            walk(structure.getWindowNodeAt(w)?.rootViewNode)
        }
        return ParsedAutofillRequest(
            callerPackage = pkg,
            webDomain = webDomain,
            usernameId = usernameId,
            passwordId = passwordId,
            otpId = otpId
        )
    }
}

/**
 * Reconciles the disabled-by-default manifest enabled state of [SuiteKeePassAutofillService]
 * against user opt-in and `hiddenFeatureIds` (`file_explorer` + `keepass_vault`).
 */
class KeePassAutofillComponentController(
    private val gateway: ComponentStateGateway,
    private val appContext: Context? = null
) {
    constructor(context: Context) : this(
        gateway = AndroidComponentStateGateway(context),
        appContext = context.applicationContext
    )

    fun syncComponentState(settings: AppSettings): Boolean {
        val shouldEnable = settings.keepassAutofillEnabled &&
            settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
            settings.isFeatureVisible(AppFeature.KEEPASS_VAULT)
        runCatching {
            gateway.setComponentEnabledSetting(SERVICE_CLASS_NAME, enabled = shouldEnable)
        }
        return shouldEnable
    }

    fun isServiceSelectedInAndroid(): Boolean {
        val ctx = appContext ?: return false
        val am = ctx.getSystemService(AutofillManager::class.java)
        if (am != null && runCatching { am.hasEnabledAutofillServices() }.getOrDefault(false)) {
            return true
        }
        val flat = runCatching {
            Settings.Secure.getString(ctx.contentResolver, "autofill_service")
        }.getOrNull().orEmpty()
        return flat.contains(ctx.packageName) && flat.contains("SuiteKeePassAutofillService")
    }

    companion object {
        const val SERVICE_CLASS_NAME =
            "com.danielsapps.suite1337.core.security.keepass.autofill.SuiteKeePassAutofillService"
    }
}
