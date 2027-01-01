package com.danielsapps.suite1337.core.system.openwith

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

interface ComponentStateGateway {
    fun getComponentEnabledSetting(className: String): Int
    fun setComponentEnabledSetting(className: String, enabled: Boolean)
}

class AndroidComponentStateGateway(
    context: Context
) : ComponentStateGateway {
    private val appContext = context.applicationContext
    private val pm = appContext.packageManager
    private val pkg = appContext.packageName

    override fun getComponentEnabledSetting(className: String): Int =
        runCatching {
            pm.getComponentEnabledSetting(ComponentName(pkg, className))
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)

    override fun setComponentEnabledSetting(className: String, enabled: Boolean) {
        val desired = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        val current = getComponentEnabledSetting(className)
        val effectiveCurrent = if (current == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            current
        }
        if (effectiveCurrent == desired) return
        pm.setComponentEnabledSetting(
            ComponentName(pkg, className),
            desired,
            PackageManager.DONT_KILL_APP
        )
    }
}

data class AliasReconcileResult(
    val enabledAliases: Set<String>,
    val disabledAliases: Set<String>
)

/**
 * Reconciles all 11 disabled-by-default `SmartOpen*Alias` `<activity-alias>` entries
 * with `DONT_KILL_APP`, automatically disabling every alias when `smart_open_with` is hidden.
 */
class SmartOpenAliasController(
    private val gateway: ComponentStateGateway,
    private val appContext: Context? = null
) {
    constructor(context: Context) : this(
        gateway = AndroidComponentStateGateway(context),
        appContext = context.applicationContext
    )

    fun reconcileAliases(
        enabledCategories: Set<SmartOpenCategory>,
        isFeatureVisible: Boolean
    ): AliasReconcileResult {
        val enabledOut = LinkedHashSet<String>()
        val disabledOut = LinkedHashSet<String>()
        for (category in SmartOpenCategory.entries) {
            val shouldEnable = isFeatureVisible && category in enabledCategories
            runCatching {
                gateway.setComponentEnabledSetting(category.aliasClassName, shouldEnable)
            }
            if (shouldEnable) {
                enabledOut += category.aliasClassName
            } else {
                disabledOut += category.aliasClassName
            }
        }
        return AliasReconcileResult(enabledAliases = enabledOut, disabledAliases = disabledOut)
    }

    fun setCategoryAliasEnabled(
        category: SmartOpenCategory,
        enabled: Boolean,
        isFeatureVisible: Boolean
    ) {
        val shouldEnable = isFeatureVisible && enabled
        runCatching {
            gateway.setComponentEnabledSetting(category.aliasClassName, shouldEnable)
        }
    }

    fun disableAllAliases(): AliasReconcileResult =
        reconcileAliases(enabledCategories = emptySet(), isFeatureVisible = false)

    fun readLiveEnabledCategories(): Set<SmartOpenCategory> =
        SmartOpenCategory.entries.filterTo(LinkedHashSet()) { category ->
            gateway.getComponentEnabledSetting(category.aliasClassName) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }

    fun isBrowserRoleAvailable(): Boolean {
        val ctx = appContext ?: return false
        val roleManager = ctx.getSystemService(RoleManager::class.java) ?: return false
        return runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER) }.getOrDefault(false)
    }

    fun isBrowserRoleHeld(): Boolean {
        val ctx = appContext ?: return false
        val roleManager = ctx.getSystemService(RoleManager::class.java) ?: return false
        return runCatching { roleManager.isRoleHeld(RoleManager.ROLE_BROWSER) }.getOrDefault(false)
    }

    fun createRequestBrowserRoleIntent(isFeatureVisible: Boolean): Intent? {
        val ctx = appContext ?: return null
        if (!isFeatureVisible) return null
        setCategoryAliasEnabled(SmartOpenCategory.BROWSER, enabled = true, isFeatureVisible = true)
        val roleManager = ctx.getSystemService(RoleManager::class.java)
        if (roleManager != null && runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER) }.getOrDefault(false)) {
            return runCatching { roleManager.createRequestRoleIntent(RoleManager.ROLE_BROWSER) }.getOrNull()
        }
        return Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
