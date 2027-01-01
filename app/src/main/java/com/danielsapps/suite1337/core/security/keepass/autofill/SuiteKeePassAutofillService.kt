package com.danielsapps.suite1337.core.security.keepass.autofill

import android.app.Activity
import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.security.keepass.KeePassEntry
import com.danielsapps.suite1337.core.security.keepass.KeePassVaultBookmark
import com.danielsapps.suite1337.core.security.keepass.TotpGenerator
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import java.util.Arrays
import kotlinx.coroutines.launch

/**
 * Opt-in Android `AutofillService` backed by unlocked KeePass `.kdbx` vaults.
 * Zero logging of assist structures, domains, usernames, passwords, or OTP codes.
 */
class SuiteKeePassAutofillService : AutofillService() {

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback
    ) {
        val app = applicationContext as? VideoEditorApplication ?: run {
            callback.onSuccess(null); return
        }
        val container = app.container
        val settings = container.appSettingsPreferences.settingsState.value
        if (!settings.keepassAutofillEnabled ||
            !settings.isFeatureVisible(AppFeature.FILE_EXPLORER) ||
            !settings.isFeatureVisible(AppFeature.KEEPASS_VAULT)
        ) {
            callback.onSuccess(null)
            return
        }

        val latestContext = request.fillContexts.lastOrNull() ?: run {
            callback.onSuccess(null); return
        }
        val parsed = AutofillStructureParser.parse(latestContext.structure)
        if (!parsed.hasFillableTargets) {
            callback.onSuccess(null)
            return
        }

        val repo = container.keePassVaultRepository
        if (repo.hasAnyUnlockedVault()) {
            val response = buildUnlockedFillResponse(this, repo.allUnlockedDatabases(), parsed)
            callback.onSuccess(response)
            return
        }

        val bookmarks = KeePassVaultBookmark.parseList(settings.keepassVaultBookmarksJson)
        if (bookmarks.isEmpty()) {
            callback.onSuccess(null)
            return
        }

        val targetIds = listOfNotNull(parsed.usernameId, parsed.passwordId, parsed.otpId).toTypedArray()
        val authIntent = Intent(this, KeePassAutofillAuthActivity::class.java).apply {
            putExtra(EXTRA_CALLER_PACKAGE, parsed.callerPackage)
            putExtra(EXTRA_WEB_DOMAIN, parsed.webDomain)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            AUTH_REQUEST_CODE,
            authIntent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
        )
        val presentation = buildListPresentation(
            context = this,
            title = getString(R.string.keepass_autofill_service_label),
            subtitle = getString(R.string.keepass_autofill_auth_sub, parsed.displayOrigin)
        )
        val response = FillResponse.Builder()
            .setAuthentication(targetIds, pendingIntent.intentSender, presentation)
            .build()
        callback.onSuccess(response)
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        callback.onSuccess()
    }

    companion object {
        const val EXTRA_CALLER_PACKAGE = "extra_caller_pkg"
        const val EXTRA_WEB_DOMAIN = "extra_web_domain"
        private const val AUTH_REQUEST_CODE = 13370

        internal fun buildUnlockedFillResponse(
            context: Context,
            unlockedDbs: List<Pair<String, com.danielsapps.suite1337.core.security.keepass.KeePassDatabase>>,
            parsed: ParsedAutofillRequest
        ): FillResponse? {
            val matches = unlockedDbs.flatMap { (_, db) ->
                KeePassAutofillMatcher.matchEntries(db, parsed.callerPackage, parsed.webDomain)
            }
            if (matches.isEmpty()) return null
            val builder = FillResponse.Builder()
            var added = 0
            for (entry in matches.take(10)) {
                val dataset = buildDataset(context, entry, parsed) ?: continue
                builder.addDataset(dataset)
                added++
            }
            return if (added > 0) builder.build() else null
        }

        private fun buildDataset(
            context: Context,
            entry: KeePassEntry,
            parsed: ParsedAutofillRequest
        ): Dataset? {
            val title = entry.title.ifBlank { parsed.displayOrigin }
            val sub = entry.username.ifBlank { parsed.displayOrigin }
            val presentation = buildListPresentation(context, title, sub)
            val dsBuilder = Dataset.Builder(presentation)
            var hasValue = false
            parsed.usernameId?.let { id ->
                if (entry.username.isNotEmpty()) {
                    dsBuilder.setValue(id, AutofillValue.forText(entry.username))
                    hasValue = true
                }
            }
            parsed.passwordId?.let { id ->
                val pwChars = entry.password.unmaskToChars()
                try {
                    if (pwChars.isNotEmpty()) {
                        dsBuilder.setValue(id, AutofillValue.forText(String(pwChars)))
                        hasValue = true
                    }
                } finally {
                    Arrays.fill(pwChars, '\u0000')
                }
            }
            parsed.otpId?.let { id ->
                val totp = TotpGenerator.extractFromEntry(entry)
                if (totp != null) {
                    try {
                        val snap = TotpGenerator.generateCode(totp)
                        dsBuilder.setValue(id, AutofillValue.forText(snap.code))
                        hasValue = true
                    } finally {
                        totp.zeroize()
                    }
                }
            }
            return if (hasValue) dsBuilder.build() else null
        }

        private fun buildListPresentation(context: Context, title: String, subtitle: String): RemoteViews {
            return RemoteViews(context.packageName, android.R.layout.simple_list_item_2).apply {
                setTextViewText(android.R.id.text1, title)
                setTextViewText(android.R.id.text2, subtitle)
            }
        }
    }
}

/**
 * Translucent authentication trampoline launched by Android Autofill when vaults are locked.
 */
class KeePassAutofillAuthActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext as? VideoEditorApplication ?: run {
            setResult(Activity.RESULT_CANCELED); finish(); return
        }
        val container = app.container
        val settings = container.appSettingsPreferences.settingsState.value
        val bookmarks = KeePassVaultBookmark.parseList(settings.keepassVaultBookmarksJson)
        val structure: AssistStructure? = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE, AssistStructure::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE)
        }
        if (structure == null || bookmarks.isEmpty()) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val parsed = AutofillStructureParser.parse(structure)
        val firstBookmark = bookmarks.first()

        setContent {
            _1337VideoEditorTheme(darkTheme = true) {
                var passwordText by remember { mutableStateOf("") }
                var errorText by remember { mutableStateOf<String?>(null) }
                var isBusy by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()

                fun finishWithUnlocked() {
                    val response = SuiteKeePassAutofillService.buildUnlockedFillResponse(
                        this@KeePassAutofillAuthActivity,
                        container.keePassVaultRepository.allUnlockedDatabases(),
                        parsed
                    )
                    if (response != null) {
                        val reply = Intent().apply {
                            putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, response)
                        }
                        setResult(Activity.RESULT_OK, reply)
                        finish()
                    } else {
                        errorText = getString(R.string.keepass_autofill_no_matches, parsed.displayOrigin)
                    }
                }

                Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.padding(24.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.keepass_autofill_auth_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.keepass_autofill_auth_sub, parsed.displayOrigin),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = passwordText,
                            onValueChange = { passwordText = it; errorText = null },
                            label = { Text(stringResource(R.string.keepass_master_password_label)) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        errorText?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        if (firstBookmark.biometricEnabled) {
                            OutlinedButton(
                                onClick = {
                                    container.privacyLockManager.authenticate(
                                        activity = this@KeePassAutofillAuthActivity,
                                        title = getString(R.string.keepass_biometric_prompt_title),
                                        subtitle = getString(R.string.keepass_biometric_prompt_sub, firstBookmark.displayName),
                                        onSuccess = {
                                            isBusy = true
                                            scope.launch {
                                                runCatching {
                                                    container.keePassVaultRepository.openVaultWithBiometricKey(
                                                        firstBookmark.vaultId,
                                                        firstBookmark.displayName,
                                                        firstBookmark.mountId,
                                                        firstBookmark.path
                                                    )
                                                }.onSuccess { finishWithUnlocked() }
                                                    .onFailure { errorText = getString(R.string.keepass_error_invalid_credentials) }
                                                isBusy = false
                                            }
                                        },
                                        onError = { errorText = it }
                                    )
                                },
                                enabled = !isBusy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.keepass_action_unlock_biometric))
                            }
                        }
                        Button(
                            onClick = {
                                val chars = passwordText.toCharArray()
                                passwordText = ""
                                isBusy = true
                                scope.launch {
                                    try {
                                        container.keePassVaultRepository.openVault(
                                            vaultId = firstBookmark.vaultId,
                                            displayName = firstBookmark.displayName,
                                            mountId = firstBookmark.mountId,
                                            path = firstBookmark.path,
                                            masterPassword = chars
                                        )
                                        finishWithUnlocked()
                                    } catch (_: Exception) {
                                        errorText = getString(R.string.keepass_error_invalid_credentials)
                                    } finally {
                                        Arrays.fill(chars, '\u0000')
                                        isBusy = false
                                    }
                                }
                            },
                            enabled = !isBusy && passwordText.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.keepass_action_unlock))
                        }
                        OutlinedButton(
                            onClick = { setResult(Activity.RESULT_CANCELED); finish() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                }
            }
        }
    }
}
