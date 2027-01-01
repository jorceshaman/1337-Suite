package com.danielsapps.suite1337.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.media.AudioRingtoneSetter
import com.danielsapps.suite1337.core.media.AudioSpectrogramAnalyzer
import com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier
import com.danielsapps.suite1337.core.security.filecrypto.FileCryptoBatchCoordinator
import com.danielsapps.suite1337.core.security.filecrypto.FileCryptoKeyManager
import com.danielsapps.suite1337.core.security.filecrypto.FileCryptoMode
import com.danielsapps.suite1337.core.security.filecrypto.OpenPgpDetachedVerifier
import com.danielsapps.suite1337.core.security.filecrypto.SignatureVerificationResult
import com.danielsapps.suite1337.core.security.filecrypto.SignatureVerificationStatus
import com.danielsapps.suite1337.core.security.filecrypto.SuiteFileCryptoEngine
import com.danielsapps.suite1337.core.studio.video.MediaChapterEditorService
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.security.keepass.KeePassFilePickerDialog
import java.io.ByteArrayOutputStream
import java.util.Arrays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ExplorerEncryptFileSheet(
    targets: List<ExplorerNode>,
    mountRegistry: MountRegistry?,
    keyManager: FileCryptoKeyManager?,
    coordinator: FileCryptoBatchCoordinator,
    onQueued: (UiText) -> Unit,
    onDismiss: () -> Unit
) {
    val mounts = remember(mountRegistry) { mountRegistry?.mounts?.value.orEmpty() }
    val scope = rememberCoroutineScope()
    var usePqcMode by remember { mutableStateOf(false) }
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var pubKeyText by remember { mutableStateOf("") }
    var pubKeyFileLabel by remember { mutableStateOf<String?>(null) }
    var pubKeyBytes by remember { mutableStateOf<ByteArray?>(null) }
    var showPubPicker by remember { mutableStateOf(false) }
    var showGenKeypair by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val shortMsg = stringResource(R.string.filecrypto_error_passphrase_short)
    val mismatchMsg = stringResource(R.string.filecrypto_error_passphrase_mismatch)
    val keyReqMsg = stringResource(R.string.filecrypto_error_key_required)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSuiteModalBottomSheetState(true)) {
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.EnhancedEncryption, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.filecrypto_encrypt_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(pluralStringResource(R.plurals.filecrypto_batch_count, targets.size, targets.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !usePqcMode, onClick = { usePqcMode = false; errorText = null }, label = { Text(stringResource(R.string.filecrypto_mode_passphrase)) })
                FilterChip(selected = usePqcMode, onClick = { usePqcMode = true; errorText = null }, label = { Text(stringResource(R.string.filecrypto_mode_pqc_pubkey)) })
            }
            if (!usePqcMode) {
                OutlinedTextField(value = passphrase, onValueChange = { passphrase = it; errorText = null }, label = { Text(stringResource(R.string.filecrypto_passphrase_label)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = confirmPassphrase, onValueChange = { confirmPassphrase = it; errorText = null }, label = { Text(stringResource(R.string.filecrypto_passphrase_confirm_label)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.filecrypto_passphrase_min_hint), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                OutlinedTextField(
                    value = pubKeyFileLabel ?: pubKeyText,
                    onValueChange = { pubKeyFileLabel = null; pubKeyBytes = null; pubKeyText = it; errorText = null },
                    label = { Text(stringResource(R.string.filecrypto_pubkey_label)) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showPubPicker = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.filecrypto_pick_file_btn))
                    }
                    if (keyManager != null && mountRegistry != null && targets.isNotEmpty()) {
                        OutlinedButton(onClick = { showGenKeypair = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.filecrypto_generate_pqc_keypair_btn))
                        }
                    }
                }
            }
            Text(stringResource(R.string.filecrypto_delete_original_hint), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = {
                    if (!usePqcMode) {
                        if (passphrase.length < 8) { errorText = shortMsg; return@Button }
                        if (passphrase != confirmPassphrase) { errorText = mismatchMsg; return@Button }
                        val pw = passphrase.toCharArray(); passphrase = ""; confirmPassphrase = ""
                        coordinator.enqueueEncryptBatch(targets, passphrase = pw)
                        Arrays.fill(pw, '\u0000')
                    } else {
                        val raw = pubKeyBytes ?: pubKeyText.toByteArray(Charsets.UTF_8)
                        val pub = FileCryptoKeyManager.parsePublicKey(raw)
                        if (pub == null) { errorText = keyReqMsg; return@Button }
                        coordinator.enqueueEncryptBatch(targets, recipientPublicKey = pub)
                    }
                    onQueued(UiText.StringResource(R.string.filecrypto_job_queued_msg, targets.first().name))
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.filecrypto_start_encrypt_btn))
            }
            Spacer(Modifier.size(8.dp))
        }
    }

    if (showPubPicker && mountRegistry != null) {
        KeePassFilePickerDialog(
            title = stringResource(R.string.filecrypto_pubkey_label),
            mounts = mounts,
            pickFolderOnly = false,
            filterExt = null,
            onListDirectory = { mId, p, _ -> listFsNodes(mountRegistry, mId, p) },
            onPicked = { mId, p ->
                showPubPicker = false
                scope.launch {
                    val bytes = readFsBytes(mountRegistry, mId, p, maxBytes = 128 * 1024)
                    if (bytes != null) { pubKeyBytes = bytes; pubKeyFileLabel = p.substringAfterLast('/') }
                }
            },
            onDismiss = { showPubPicker = false }
        )
    }

    if (showGenKeypair && mountRegistry != null && targets.isNotEmpty()) {
        GeneratePqcKeypairDialog(
            mountRegistry = mountRegistry,
            targetMountId = targets.first().mountId,
            targetParentPath = ExplorerPathUtils.parentPath(targets.first().path, "/") ?: "/",
            onGenerated = { pubBytes, label, notice ->
                pubKeyBytes = pubBytes
                pubKeyFileLabel = label
                showGenKeypair = false
                onQueued(notice)
            },
            onDismiss = { showGenKeypair = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExplorerDecryptFileSheet(
    targets: List<ExplorerNode>,
    mountRegistry: MountRegistry?,
    coordinator: FileCryptoBatchCoordinator,
    onQueued: (UiText) -> Unit,
    onDismiss: () -> Unit
) {
    val mounts = remember(mountRegistry) { mountRegistry?.mounts?.value.orEmpty() }
    val scope = rememberCoroutineScope()
    var detectedMode by remember { mutableStateOf<FileCryptoMode?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var privKeyBytes by remember { mutableStateOf<ByteArray?>(null) }
    var privKeyLabel by remember { mutableStateOf<String?>(null) }
    var showPrivPicker by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val keyReqMsg = stringResource(R.string.filecrypto_error_key_required)

    LaunchedEffect(targets.firstOrNull()?.path) {
        val first = targets.firstOrNull() ?: return@LaunchedEffect
        val fs = mountRegistry?.getFileSystem(first.mountId) ?: return@LaunchedEffect
        detectedMode = withContext(Dispatchers.IO) {
            runCatching { fs.openInputStream(first.path).use { SuiteFileCryptoEngine.inspectHeader(it).mode } }.getOrNull()
        }
    }

    val needsPqcKey = detectedMode == FileCryptoMode.HYBRID_PQC_X25519_MLKEM768
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSuiteModalBottomSheetState(true)) {
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.LockOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.filecrypto_decrypt_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(pluralStringResource(R.plurals.filecrypto_batch_count, targets.size, targets.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (needsPqcKey) {
                StatusBadgeChip(text = stringResource(R.string.filecrypto_mode_pqc_pubkey))
                OutlinedButton(onClick = { showPrivPicker = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(privKeyLabel ?: stringResource(R.string.filecrypto_privkey_label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                StatusBadgeChip(text = stringResource(R.string.filecrypto_mode_passphrase))
            }
            OutlinedTextField(value = passphrase, onValueChange = { passphrase = it; errorText = null }, label = { Text(stringResource(R.string.filecrypto_passphrase_label)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
            errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = {
                    val pw = passphrase.toCharArray(); passphrase = ""
                    if (needsPqcKey) {
                        val key = privKeyBytes
                        if (key == null) { Arrays.fill(pw, '\u0000'); errorText = keyReqMsg; return@Button }
                        coordinator.enqueueDecryptBatch(targets, privateKeyBytes = key, privateKeyPassphrase = pw)
                    } else {
                        coordinator.enqueueDecryptBatch(targets, passphrase = pw)
                    }
                    Arrays.fill(pw, '\u0000')
                    onQueued(UiText.StringResource(R.string.filecrypto_job_queued_msg, targets.first().name))
                    onDismiss()
                },
                enabled = passphrase.isNotEmpty() && (!needsPqcKey || privKeyBytes != null),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(stringResource(R.string.filecrypto_start_decrypt_btn)) }
            Spacer(Modifier.size(8.dp))
        }
    }

    if (showPrivPicker && mountRegistry != null) {
        KeePassFilePickerDialog(
            title = stringResource(R.string.filecrypto_privkey_label),
            mounts = mounts,
            pickFolderOnly = false,
            filterExt = null,
            onListDirectory = { mId, p, _ -> listFsNodes(mountRegistry, mId, p) },
            onPicked = { mId, p ->
                showPrivPicker = false
                scope.launch {
                    val bytes = readFsBytes(mountRegistry, mId, p, maxBytes = 128 * 1024)
                    if (bytes != null) { privKeyBytes = bytes; privKeyLabel = p.substringAfterLast('/') }
                }
            },
            onDismiss = { showPrivPicker = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DetachedSignatureSheet(
    initialNode: ExplorerNode,
    mountRegistry: MountRegistry?,
    verifier: DetachedSignatureVerifier,
    keyManager: FileCryptoKeyManager?,
    onNotice: (UiText) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mounts = remember(mountRegistry) { mountRegistry?.mounts?.value.orEmpty() }
    val clickedIsSig = DetachedSignatureVerifier.isSignatureFileName(initialNode.name)
    var payloadPath by remember { mutableStateOf(if (clickedIsSig) "" else initialNode.path) }
    var sigPath by remember { mutableStateOf(if (clickedIsSig) initialNode.path else "") }
    var pubKeyText by remember { mutableStateOf("") }
    var pubKeyBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pubKeyLabel by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SignatureVerificationResult?>(null) }
    var pickingKind by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialNode.path) {
        val fs = mountRegistry?.getFileSystem(initialNode.mountId) ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            if (clickedIsSig) {
                verifier.findSiblingPayloadPath(fs, initialNode.path)?.let { payloadPath = it }
            } else {
                verifier.findSiblingSignaturePath(fs, initialNode.path)?.let { sigPath = it }
            }
            verifier.findSiblingPublicKeyPath(fs, initialNode.path)?.let { kPath ->
                pubKeyLabel = kPath.substringAfterLast('/')
                pubKeyBytes = readFsBytes(mountRegistry, initialNode.mountId, kPath, maxBytes = 512 * 1024)
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSuiteModalBottomSheetState(true)) {
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.sig_sheet_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onClick = { pickingKind = "PAYLOAD" }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("${stringResource(R.string.sig_payload_file_label)}: ${payloadPath.substringAfterLast('/').ifBlank { "—" }}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(onClick = { pickingKind = "SIG" }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("${stringResource(R.string.sig_signature_file_label)}: ${sigPath.substringAfterLast('/').ifBlank { "—" }}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedTextField(
                value = pubKeyLabel ?: pubKeyText,
                onValueChange = { pubKeyLabel = null; pubKeyBytes = null; pubKeyText = it },
                label = { Text(stringResource(R.string.sig_public_key_label)) },
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(onClick = { pickingKind = "KEY" }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.filecrypto_pick_file_btn))
            }
            if (isWorking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.sig_verifying_label), style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = {
                    val fs = mountRegistry?.getFileSystem(initialNode.mountId) ?: return@Button
                    isWorking = true
                    scope.launch {
                        result = withContext(Dispatchers.IO) {
                            val sigBytes = readFsBytes(mountRegistry, initialNode.mountId, sigPath, maxBytes = 1024 * 1024)
                                ?: return@withContext SignatureVerificationResult(SignatureVerificationStatus.INVALID_OR_UNSUPPORTED, "Error", detailMessage = "Could not read signature file.")
                            val keyBytes = pubKeyBytes ?: pubKeyText.trim().takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
                            verifier.verifyStreaming(
                                openPayload = { kotlinx.coroutines.runBlocking { fs.openInputStream(payloadPath) } },
                                signatureBytes = sigBytes,
                                publicKeyBytes = keyBytes,
                                payloadFileName = payloadPath.substringAfterLast('/')
                            )
                        }
                        isWorking = false
                    }
                },
                enabled = !isWorking && payloadPath.isNotBlank() && sigPath.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(stringResource(R.string.sig_verify_btn)) }

            result?.let { res ->
                val isOk = res.isAuthentic
                Surface(
                    color = if (isOk) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(if (isOk) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, contentDescription = null)
                            StatusBadgeChip(
                                text = stringResource(
                                    when (res.status) {
                                        SignatureVerificationStatus.VERIFIED_AUTHENTIC -> R.string.sig_badge_verified
                                        SignatureVerificationStatus.SIGNATURE_MISMATCH -> R.string.sig_badge_mismatch
                                        SignatureVerificationStatus.MISSING_PUBLIC_KEY -> R.string.sig_badge_missing_key
                                        SignatureVerificationStatus.INVALID_OR_UNSUPPORTED -> R.string.sig_badge_invalid
                                    }
                                )
                            )
                        }
                        Text("${stringResource(R.string.sig_field_algorithm)}: ${res.algorithmLabel}", style = MaterialTheme.typography.bodySmall)
                        res.signerIdentity?.let { Text("${stringResource(R.string.sig_field_signer_uid)}: $it", style = MaterialTheme.typography.bodySmall) }
                        res.fingerprintHex?.let { fp ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(fp, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(
                                    onClick = {
                                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                            ?.setPrimaryClip(ClipData.newPlainText("Fingerprint", fp))
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) { Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.sig_copy_fingerprint_cd), modifier = Modifier.size(16.dp)) }
                            }
                        }
                        if (res.bytesVerified > 0L) {
                            Text("${stringResource(R.string.sig_field_bytes_verified)}: ${Formatter.formatFileSize(context, res.bytesVerified)}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            if (keyManager != null && mountRegistry != null && payloadPath.isNotBlank()) {
                HorizontalDivider()
                Text(stringResource(R.string.sig_sign_tab_heading), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val seed = keyManager.getOrCreateUserEd25519SigningKey().let { keyManager.loadUserEd25519PrivateSeedOrNull() } ?: return@launch
                                val fs = mountRegistry.getFileSystem(initialNode.mountId) ?: return@launch
                                val outName = "${payloadPath.substringAfterLast('/')}.sig"
                                val outPath = ExplorerPathUtils.joinPath(ExplorerPathUtils.parentPath(payloadPath, fs.rootPath) ?: fs.rootPath, outName)
                                withContext(Dispatchers.IO) {
                                    val (sigBytes, _) = fs.openInputStream(payloadPath).use { verifier.signDetachedRawEd25519(it, seed) }
                                    Arrays.fill(seed, 0.toByte())
                                    fs.openOutputStream(outPath, "application/octet-stream", false).use { it.write(sigBytes); it.flush() }
                                }
                                sigPath = outPath
                                onNotice(UiText.StringResource(R.string.sig_sign_success_msg, outName))
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.sig_sign_ed25519_btn)) }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val seed = keyManager.getOrCreateUserEd25519SigningKey().let { keyManager.loadUserEd25519PrivateSeedOrNull() } ?: return@launch
                                val fs = mountRegistry.getFileSystem(initialNode.mountId) ?: return@launch
                                val outName = "${payloadPath.substringAfterLast('/')}.asc"
                                val outPath = ExplorerPathUtils.joinPath(ExplorerPathUtils.parentPath(payloadPath, fs.rootPath) ?: fs.rootPath, outName)
                                withContext(Dispatchers.IO) {
                                    val (ascBytes, _) = fs.openInputStream(payloadPath).use { OpenPgpDetachedVerifier.signDetachedEd25519(it, seed, armored = true) }
                                    Arrays.fill(seed, 0.toByte())
                                    fs.openOutputStream(outPath, "text/plain", false).use { it.write(ascBytes); it.flush() }
                                }
                                sigPath = outPath
                                onNotice(UiText.StringResource(R.string.sig_sign_success_msg, outName))
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.sig_sign_openpgp_btn)) }
                }
            }
            Spacer(Modifier.size(8.dp))
        }
    }

    pickingKind?.let { kind ->
        if (mountRegistry != null) {
            KeePassFilePickerDialog(
                title = stringResource(R.string.filecrypto_pick_file_btn),
                mounts = mounts,
                pickFolderOnly = false,
                filterExt = null,
                onListDirectory = { mId, p, _ -> listFsNodes(mountRegistry, mId, p) },
                onPicked = { mId, p ->
                    pickingKind = null
                    when (kind) {
                        "PAYLOAD" -> payloadPath = p
                        "SIG" -> sigPath = p
                        "KEY" -> scope.launch {
                            pubKeyBytes = readFsBytes(mountRegistry, mId, p, maxBytes = 512 * 1024)
                            pubKeyLabel = p.substringAfterLast('/')
                        }
                    }
                },
                onDismiss = { pickingKind = null }
            )
        }
    }
}

@Composable
private fun GeneratePqcKeypairDialog(
    mountRegistry: MountRegistry,
    targetMountId: String,
    targetParentPath: String,
    onGenerated: (ByteArray, String, UiText) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var prefix by remember { mutableStateOf("recipient_pqc") }
    var pw by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filecrypto_keypair_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = prefix, onValueChange = { prefix = it }, label = { Text(stringResource(R.string.filecrypto_keypair_name_label)) }, singleLine = true)
                OutlinedTextField(value = pw, onValueChange = { pw = it }, label = { Text(stringResource(R.string.filecrypto_passphrase_label)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                if (isBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chars = pw.toCharArray(); pw = ""; isBusy = true
                    scope.launch {
                        val fs = mountRegistry.getFileSystem(targetMountId) ?: return@launch
                        val cleanPrefix = prefix.trim().ifBlank { "recipient_pqc" }.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                        val pubName = "$cleanPrefix.1337pubkey"
                        val privName = "$cleanPrefix.1337privkey"
                        val bundle = withContext(Dispatchers.IO) {
                            val b = FileCryptoKeyManager.generateRecipientKeyPair(chars)
                            Arrays.fill(chars, '\u0000')
                            val pubPath = ExplorerPathUtils.joinPath(targetParentPath, pubName)
                            val privPath = ExplorerPathUtils.joinPath(targetParentPath, privName)
                            fs.openOutputStream(pubPath, "text/plain", false).use { it.write(b.publicKeyFileBytes); it.flush() }
                            fs.openOutputStream(privPath, "application/octet-stream", false).use { it.write(b.encryptedPrivateKeyBytes); it.flush() }
                            b
                        }
                        onGenerated(bundle.publicKeyFileBytes, pubName, UiText.StringResource(R.string.filecrypto_keypair_saved_msg, pubName, privName))
                    }
                },
                enabled = !isBusy && pw.length >= 8
            ) { Text(stringResource(R.string.explorer_scr_btn_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

@Composable
internal fun ExplorerAuxiliaryTargetSheetsHost(
    spectrogramTarget: Pair<Uri, String>?,
    audioSpectrogramAnalyzer: AudioSpectrogramAnalyzer?,
    onDismissSpectrogram: () -> Unit,
    ringtoneTarget: Pair<Uri, String>?,
    audioRingtoneSetter: AudioRingtoneSetter?,
    onDismissRingtone: () -> Unit,
    chapterTarget: Pair<Uri, String>?,
    mediaChapterEditorService: MediaChapterEditorService?,
    onDismissChapter: () -> Unit,
    onStatusMessage: (UiText) -> Unit
) {
    spectrogramTarget?.let { (uri, name) ->
        if (audioSpectrogramAnalyzer != null) {
            com.danielsapps.suite1337.ui.music.AudioSpectrogramSheet(uri, name, audioSpectrogramAnalyzer, onDismissSpectrogram)
        }
    }
    ringtoneTarget?.let { (uri, name) ->
        if (audioRingtoneSetter != null) {
            com.danielsapps.suite1337.ui.music.SetRingtoneDialog(
                uri, name, audioRingtoneSetter,
                onResultMessage = { msg -> onStatusMessage(UiText.DynamicString(msg)) },
                onDismiss = onDismissRingtone
            )
        }
    }
    chapterTarget?.let { (uri, name) ->
        if (mediaChapterEditorService != null) {
            com.danielsapps.suite1337.ui.studio.ChapterEditorSheet(uri, name, 0L, 0L, mediaChapterEditorService, onDismissChapter)
        }
    }
}

@Composable
internal fun ExplorerSecuritySheetsHost(
    encryptTargets: List<ExplorerNode>?,
    decryptTargets: List<ExplorerNode>?,
    verifySigNode: ExplorerNode?,
    mountRegistry: MountRegistry?,
    fileCryptoKeyManager: FileCryptoKeyManager?,
    fileCryptoBatchCoordinator: FileCryptoBatchCoordinator?,
    detachedSignatureVerifier: DetachedSignatureVerifier?,
    onDismissEncrypt: () -> Unit,
    onDismissDecrypt: () -> Unit,
    onDismissVerifySig: () -> Unit,
    onStatusMessage: (UiText) -> Unit
) {
    encryptTargets?.takeIf { it.isNotEmpty() }?.let { targets ->
        if (fileCryptoBatchCoordinator != null) {
            ExplorerEncryptFileSheet(targets, mountRegistry, fileCryptoKeyManager, fileCryptoBatchCoordinator, onStatusMessage, onDismissEncrypt)
        }
    }
    decryptTargets?.takeIf { it.isNotEmpty() }?.let { targets ->
        if (fileCryptoBatchCoordinator != null) {
            ExplorerDecryptFileSheet(targets, mountRegistry, fileCryptoBatchCoordinator, onStatusMessage, onDismissDecrypt)
        }
    }
    verifySigNode?.let { node ->
        if (detachedSignatureVerifier != null) {
            DetachedSignatureSheet(node, mountRegistry, detachedSignatureVerifier, fileCryptoKeyManager, onStatusMessage, onDismissVerifySig)
        }
    }
}

@Composable
internal fun FilePropertiesSignatureSection(
    node: ExplorerNode,
    onOpenVerifySignature: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.sig_props_section_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            OutlinedButton(
                onClick = onOpenVerifySignature,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(
                        if (DetachedSignatureVerifier.isSignatureFileName(node.name)) {
                            R.string.filecrypto_action_verify_sig
                        } else {
                            R.string.filecrypto_action_sign_detached
                        }
                    )
                )
            }
        }
    }
}

private suspend fun listFsNodes(registry: MountRegistry, mountId: String, path: String): List<ExplorerNode> =
    withContext(Dispatchers.IO) {
        val fs = registry.getFileSystem(mountId) ?: return@withContext emptyList()
        runCatching { fs.listDirectory(path, includeHidden = false) }.getOrDefault(emptyList())
            .sortedWith(compareByDescending<ExplorerNode> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

private suspend fun readFsBytes(registry: MountRegistry, mountId: String, path: String, maxBytes: Int): ByteArray? =
    withContext(Dispatchers.IO) {
        val fs = registry.getFileSystem(mountId) ?: return@withContext null
        runCatching {
            fs.openInputStream(path).use { inp ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    if (out.size() + n > maxBytes) return@use null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull()
    }
