package com.danielsapps.suite1337.core.remote.network

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import com.danielsapps.suite1337.core.remote.smb.SmbSessionPool
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import java.io.Closeable
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicReference

/**
 * Thrown immediately (`0ms`) instead of waiting for a kernel TCP timeout when a LAN socket/share
 * operation targets a non-loopback local network address while `android.permission.ACCESS_LOCAL_NETWORK`
 * is ungranted on Android 17 (`API 37+`, `targetSdk >= 37`).
 *
 * Intentionally subclasses [IOException] (not [SecurityException]) so it never collides with
 * local SAF storage permission error mapping.
 */
class LocalNetworkPermissionRequiredException(
    message: String = "Local network permission (android.permission.ACCESS_LOCAL_NETWORK) is required to reach devices on Wi-Fi or Ethernet.",
    cause: Throwable? = null
) : IOException(message, cause)

data class LocalNetworkTestPermissionOverride(
    val sdkInt: Int,
    val targetSdk: Int,
    val grantedProvider: () -> Boolean
)

/**
 * Central Android 17 (`API 37`) `ACCESS_LOCAL_NETWORK` coordinator managing:
 * - Dynamic runtime grant checks (never permanently cached across sessions),
 * - Fail-fast guards for non-loopback LAN addresses/hosts,
 * - Automatic invalidation of [TwoTierEndpointResolver] + [SmbSessionPool] on `denied -> granted`
 *   transitions, and
 * - Reusable Compose gating via [rememberLocalNetworkPermissionGate] / [LocalNetworkAutoGateEffect].
 */
object LocalNetworkPermissionCoordinator {

    const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    private const val PREFS_NAME = "suite1337_local_net_perm"
    private const val KEY_HAS_PROMPTED = "has_prompted_access_local_network"

    private val appContextRef = AtomicReference<Context?>(null)
    private val testOverrideRef = AtomicReference<LocalNetworkTestPermissionOverride?>(null)
    private val lastObservedGranted = AtomicReference<Boolean?>(null)
    private val onGrantedListeners = CopyOnWriteArrayList<() -> Unit>()

    fun installApplicationContext(context: Context) {
        appContextRef.compareAndSet(null, context.applicationContext)
    }

    internal fun applicationContextOrNull(): Context? = appContextRef.get()

    internal fun installTestOverride(override: LocalNetworkTestPermissionOverride?) {
        testOverrideRef.set(override)
        lastObservedGranted.set(null)
    }

    internal fun resetForTesting() {
        testOverrideRef.set(null)
        lastObservedGranted.set(null)
        onGrantedListeners.clear()
    }

    fun requiresRuntimeGrant(sdkInt: Int, targetSdkVersion: Int): Boolean =
        sdkInt >= 37 && targetSdkVersion >= 37

    fun requiresRuntimeGrant(context: Context? = appContextRef.get()): Boolean {
        val override = testOverrideRef.get()
        if (override != null) {
            return requiresRuntimeGrant(override.sdkInt, override.targetSdk)
        }
        val ctx = context ?: appContextRef.get() ?: return false
        return requiresRuntimeGrant(Build.VERSION.SDK_INT, ctx.applicationInfo.targetSdkVersion)
    }

    fun isGranted(context: Context? = appContextRef.get()): Boolean {
        val override = testOverrideRef.get()
        if (override != null) {
            val required = requiresRuntimeGrant(override.sdkInt, override.targetSdk)
            val granted = !required || override.grantedProvider()
            observePermissionState(granted)
            return granted
        }
        val ctx = context ?: appContextRef.get() ?: return true
        if (!requiresRuntimeGrant(ctx)) {
            observePermissionState(true)
            return true
        }
        val granted = ContextCompat.checkSelfPermission(
            ctx,
            PERMISSION_ACCESS_LOCAL_NETWORK
        ) == PackageManager.PERMISSION_GRANTED
        observePermissionState(granted)
        return granted
    }

    fun recheckOnResume(context: Context? = appContextRef.get()): Boolean = isGranted(context)

    fun registerOnPermissionGrantedListener(listener: () -> Unit): Closeable {
        onGrantedListeners.add(listener)
        return Closeable { onGrantedListeners.remove(listener) }
    }

    fun bindInvalidationTargets(
        resolver: TwoTierEndpointResolver,
        sessionPool: SmbSessionPool?,
        onExtraInvalidate: (() -> Unit)? = null
    ): Closeable = registerOnPermissionGrantedListener {
        resolver.invalidateAllCachedEndpoints()
        sessionPool?.evictAll()
        onExtraInvalidate?.invoke()
    }

    fun notifyPermissionGranted(context: Context? = appContextRef.get()) {
        val wasDenied = lastObservedGranted.getAndSet(true) == false
        val override = testOverrideRef.get()
        if (override != null || context != null || wasDenied || onGrantedListeners.isNotEmpty()) {
            firePermissionGrantedListeners()
        }
    }

    private fun observePermissionState(granted: Boolean) {
        val prev = lastObservedGranted.getAndSet(granted)
        if (prev == false && granted) {
            firePermissionGrantedListeners()
        }
    }

    private fun firePermissionGrantedListeners() {
        onGrantedListeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    fun isLoopbackHostOrAddress(rawHost: String?): Boolean {
        val clean = rawHost?.trim()?.removeSurrounding("[", "]")?.lowercase(Locale.US).orEmpty()
        if (clean.isEmpty()) return false
        if (clean == "localhost" || clean == "::1" || clean.startsWith("127.")) return true
        return SmbNetBiosHostResolver.parseNumericInetAddressOrNull(clean)?.isLoopbackAddress == true
    }

    fun isNonLoopbackLanAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress) return false
        return address.isSiteLocalAddress ||
            address.isLinkLocalAddress ||
            address.isMulticastAddress ||
            isIpv6Ula(address) ||
            isCgnatIpv4(address)
    }

    fun isNonLoopbackLanHost(rawHostOrUrl: String?): Boolean {
        if (rawHostOrUrl.isNullOrBlank()) return false
        val clean = SmbUriAndHostResolver.extractCleanHost(rawHostOrUrl)
            .ifBlank { rawHostOrUrl.trim() }
            .removeSurrounding("[", "]")
            .substringBefore('%')
            .trim()
        if (clean.isEmpty() || isLoopbackHostOrAddress(clean)) return false
        val parsed = SmbNetBiosHostResolver.parseNumericInetAddressOrNull(clean)
        if (parsed != null) {
            return isNonLoopbackLanAddress(parsed)
        }
        return SmartEndpointNormalizer.isPrivateOrLocalHost(clean)
    }

    fun configUsesLocalLan(config: RemoteServiceConfig?): Boolean {
        if (config == null || (!config.isEnabled && !config.hasAnyEndpoint)) return false
        if (isNonLoopbackLanHost(config.tier1LocalUrl)) return true
        return config.tier1LocalUrl.isBlank() && isNonLoopbackLanHost(config.effectiveTier2Url)
    }

    fun ensureLanPermissionOrThrow(
        targetAddress: InetAddress,
        context: Context? = appContextRef.get()
    ) {
        if (isNonLoopbackLanAddress(targetAddress) && !isGranted(context)) {
            throw LocalNetworkPermissionRequiredException()
        }
    }

    fun ensureLanPermissionForHostOrThrow(
        rawHostOrUrl: String?,
        context: Context? = appContextRef.get()
    ) {
        if (isNonLoopbackLanHost(rawHostOrUrl) && !isGranted(context)) {
            throw LocalNetworkPermissionRequiredException()
        }
    }

    fun isLocalNetworkPermissionError(throwable: Throwable?): Boolean {
        if (throwable == null) return false
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var cur: Throwable? = throwable
        while (cur != null && seen.add(cur)) {
            if (cur is LocalNetworkPermissionRequiredException) return true
            cur = when (cur) {
                is InvocationTargetException -> cur.targetException ?: cur.cause
                is ExecutionException -> cur.cause
                else -> cur.cause
            }
        }
        return false
    }

    internal fun hasPromptedBefore(context: Context): Boolean =
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_HAS_PROMPTED, false)
        }.getOrDefault(false)

    internal fun markPrompted(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_HAS_PROMPTED, true)
                .apply()
        }
    }

    internal fun createAppSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )

    private fun isIpv6Ula(address: InetAddress): Boolean {
        if (address !is Inet6Address) return false
        val bytes = address.address
        return bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
    }

    private fun isCgnatIpv4(address: InetAddress): Boolean {
        if (address !is Inet4Address) return false
        val bytes = address.address
        if (bytes.size != 4) return false
        val a = bytes[0].toInt() and 0xFF
        val b = bytes[1].toInt() and 0xFF
        return a == 100 && b in 64..127
    }
}

class LocalNetworkPermissionGate internal constructor(
    private val checkIsGranted: () -> Boolean,
    private val executeRequest: ((() -> Unit)?) -> Unit
) {
    val isCurrentlyGranted: Boolean
        get() = checkIsGranted()

    fun launch() = executeRequest(null)

    fun runOrRequest(action: () -> Unit) = executeRequest(action)

    operator fun invoke(action: (() -> Unit)? = null) = executeRequest(action)
}

@Composable
fun rememberLocalNetworkPermissionGate(
    onGranted: () -> Unit = {}
): LocalNetworkPermissionGate {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnGranted by rememberUpdatedState(onGranted)
    val markTransientSystemLaunch = LocalMarkTransientSystemLaunch.current

    val pendingActionRef = remember { AtomicReference<(() -> Unit)?>(null) }
    val awaitingSettingsReturn = remember { mutableStateOf(false) }
    val hadPriorPromptBeforeLaunch = remember { mutableStateOf(false) }

    val settingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val nowGranted = LocalNetworkPermissionCoordinator.recheckOnResume(context)
        if (nowGranted) {
            awaitingSettingsReturn.value = false
            LocalNetworkPermissionCoordinator.notifyPermissionGranted(context)
            val action = pendingActionRef.getAndSet(null)
            currentOnGranted()
            action?.invoke()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted || LocalNetworkPermissionCoordinator.isGranted(context)) {
            awaitingSettingsReturn.value = false
            LocalNetworkPermissionCoordinator.notifyPermissionGranted(context)
            val action = pendingActionRef.getAndSet(null)
            currentOnGranted()
            action?.invoke()
        } else {
            val activity = context.findActivity()
            val showRationale = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                LocalNetworkPermissionCoordinator.PERMISSION_ACCESS_LOCAL_NETWORK
            )
            if (hadPriorPromptBeforeLaunch.value && !showRationale) {
                val intent = LocalNetworkPermissionCoordinator.createAppSettingsIntent(context)
                awaitingSettingsReturn.value = true
                markTransientSystemLaunch()
                runCatching { settingsLauncher.launch(intent) }
                    .onFailure {
                        runCatching {
                            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
            } else {
                pendingActionRef.set(null)
            }
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowGranted = LocalNetworkPermissionCoordinator.recheckOnResume(context)
                if (nowGranted && awaitingSettingsReturn.value) {
                    awaitingSettingsReturn.value = false
                    val action = pendingActionRef.getAndSet(null)
                    currentOnGranted()
                    action?.invoke()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return remember(context, permissionLauncher, settingsLauncher, markTransientSystemLaunch) {
        LocalNetworkPermissionGate(
            checkIsGranted = { LocalNetworkPermissionCoordinator.isGranted(context) },
            executeRequest = { customAction ->
                if (LocalNetworkPermissionCoordinator.isGranted(context)) {
                    if (customAction != null) customAction() else currentOnGranted()
                } else {
                    pendingActionRef.set(customAction)
                    hadPriorPromptBeforeLaunch.value = LocalNetworkPermissionCoordinator.hasPromptedBefore(context)
                    LocalNetworkPermissionCoordinator.markPrompted(context)
                    markTransientSystemLaunch()
                    permissionLauncher.launch(LocalNetworkPermissionCoordinator.PERMISSION_ACCESS_LOCAL_NETWORK)
                }
            }
        )
    }
}

@Composable
fun LocalNetworkAutoGateEffect(
    requiresLan: Boolean,
    key: Any? = Unit,
    onGranted: () -> Unit
) {
    val context = LocalContext.current
    val gate = rememberLocalNetworkPermissionGate(onGranted = onGranted)
    LaunchedEffect(requiresLan, key) {
        if (requiresLan && !LocalNetworkPermissionCoordinator.isGranted(context)) {
            gate.launch()
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
