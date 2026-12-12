package com.danielsapps.suite1337.core.settings

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.danielsapps.suite1337.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure-Kotlin decision engine governing how `.nomedia` hidden folder visibility and
 * [PrivacyLockManager] behave across process start, backgrounding, complete close, and
 * manual toggle for each [HiddenFoldersAutoHidePolicy].
 */
object HiddenFoldersLifecyclePolicyEngine {

    data class LifecycleAction(
        val shouldHideFolders: Boolean,
        val shouldLockPrivacy: Boolean
    ) {
        val shouldHideAndLock: Boolean
            get() = shouldHideFolders && shouldLockPrivacy
    }

    fun resolveEffectiveVisibility(
        policy: HiddenFoldersAutoHidePolicy,
        persistedShowHidden: Boolean,
        sessionShowHidden: Boolean,
        hiddenFoldersFeatureEnabled: Boolean,
        requirePrivacyAuth: Boolean,
        isPrivacyUnlocked: Boolean
    ): Boolean {
        if (!hiddenFoldersFeatureEnabled) return false
        return when (policy) {
            HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY ->
                (persistedShowHidden || sessionShowHidden) &&
                    (!requirePrivacyAuth || isPrivacyUnlocked)
            HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED,
            HiddenFoldersAutoHidePolicy.ON_BACKGROUND ->
                sessionShowHidden
        }
    }

    fun onColdProcessStart(
        policy: HiddenFoldersAutoHidePolicy,
        persistedShowHidden: Boolean,
        requirePrivacyAuth: Boolean,
        isPrivacyUnlocked: Boolean
    ): Boolean = resolveEffectiveVisibility(
        policy = policy,
        persistedShowHidden = persistedShowHidden,
        sessionShowHidden = false,
        hiddenFoldersFeatureEnabled = true,
        requirePrivacyAuth = requirePrivacyAuth,
        isPrivacyUnlocked = isPrivacyUnlocked
    )

    fun onAppBackgrounded(
        policy: HiddenFoldersAutoHidePolicy,
        isChangingConfigurations: Boolean = false,
        isTransientSystemLaunch: Boolean = false
    ): LifecycleAction {
        if (isChangingConfigurations || isTransientSystemLaunch) {
            return LifecycleAction(shouldHideFolders = false, shouldLockPrivacy = false)
        }
        return when (policy) {
            HiddenFoldersAutoHidePolicy.ON_BACKGROUND ->
                LifecycleAction(shouldHideFolders = true, shouldLockPrivacy = true)
            HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED,
            HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY ->
                LifecycleAction(shouldHideFolders = false, shouldLockPrivacy = false)
        }
    }

    fun onAppCompletelyClosed(
        policy: HiddenFoldersAutoHidePolicy,
        isChangingConfigurations: Boolean = false
    ): LifecycleAction {
        if (isChangingConfigurations) {
            return LifecycleAction(shouldHideFolders = false, shouldLockPrivacy = false)
        }
        return when (policy) {
            HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED,
            HiddenFoldersAutoHidePolicy.ON_BACKGROUND ->
                LifecycleAction(shouldHideFolders = true, shouldLockPrivacy = true)
            HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY ->
                LifecycleAction(shouldHideFolders = false, shouldLockPrivacy = true)
        }
    }

    fun shouldPersistManualToggle(policy: HiddenFoldersAutoHidePolicy): Boolean =
        policy == HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY
}

/**
 * Process-level visibility observer registered on `ProcessLifecycleOwner` so hidden `.nomedia`
 * folders and [PrivacyLockManager] follow the user's configured [HiddenFoldersAutoHidePolicy] —
 * while ignoring configuration changes and transient system permission/picker launches.
 */
class AppVisibilitySessionObserver(
    private val onResetHiddenFolders: () -> Unit,
    private val onLockPrivacy: () -> Unit,
    private val onAppBackgrounded: () -> Unit = {},
    private val onAppForegrounded: () -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val policyProvider: () -> HiddenFoldersAutoHidePolicy = {
        HiddenFoldersAutoHidePolicy.ON_BACKGROUND
    }
) : DefaultLifecycleObserver {

    @Volatile
    var isChangingConfigurations: Boolean = false

    @Volatile
    private var transientLaunchUntilMs: Long = 0L

    fun markTransientSystemLaunch(windowMs: Long = 180_000L) {
        val safeWindow = windowMs.coerceAtLeast(0L)
        transientLaunchUntilMs = clockMs() + safeWindow
    }

    override fun onStop(owner: LifecycleOwner) {
        val changingConfig = isChangingConfigurations
        if (changingConfig) {
            isChangingConfigurations = false
            return
        }
        val transientActive = transientLaunchUntilMs > clockMs()
        if (transientActive) {
            return
        }
        transientLaunchUntilMs = 0L
        val action = HiddenFoldersLifecyclePolicyEngine.onAppBackgrounded(
            policy = policyProvider(),
            isChangingConfigurations = false,
            isTransientSystemLaunch = false
        )
        if (action.shouldHideFolders) {
            onResetHiddenFolders()
        }
        if (action.shouldLockPrivacy) {
            onLockPrivacy()
        }
        onAppBackgrounded()
    }

    fun onAppCompletelyClosed(isChangingConfigurations: Boolean = false) {
        val action = HiddenFoldersLifecyclePolicyEngine.onAppCompletelyClosed(
            policy = policyProvider(),
            isChangingConfigurations = isChangingConfigurations || this.isChangingConfigurations
        )
        if (action.shouldHideFolders) {
            onResetHiddenFolders()
        }
        if (action.shouldLockPrivacy) {
            onLockPrivacy()
        }
    }

    override fun onResume(owner: LifecycleOwner) {
        transientLaunchUntilMs = 0L
        isChangingConfigurations = false
        onAppForegrounded()
    }
}

/**
 * Coordinates optional biometric / device credential authentication (`requirePrivacyAuth`)
 * before revealing Hidden (`.nomedia`) Folders or entering the App Recycle Bin.
 * Automatically re-locks whenever the host Activity transitions to `ON_STOP`.
 */
class PrivacyLockManager {

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    fun isAccessGranted(settings: AppSettings): Boolean {
        return !settings.requirePrivacyAuth || _isUnlocked.value
    }

    fun lock() {
        _isUnlocked.value = false
    }

    fun canAuthenticate(context: Context): Boolean {
        val manager = BiometricManager.from(context)
        val status = manager.canAuthenticate(ALLOWED_AUTHENTICATORS)
        return status == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String = activity.getString(R.string.privacy_lock_prompt_title),
        subtitle: String = activity.getString(R.string.privacy_lock_prompt_subtitle),
        onSuccess: () -> Unit,
        onError: (String) -> Unit = {}
    ) {
        if (!canAuthenticate(activity)) {
            onError(activity.getString(R.string.privacy_lock_error_no_device_lock))
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    _isUnlocked.value = true
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    ) {
                        onError(errString.toString())
                    }
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()

        prompt.authenticate(promptInfo)
    }

    companion object {
        const val ALLOWED_AUTHENTICATORS: Int =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }
}
