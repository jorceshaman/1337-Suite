package com.danielsapps.suite1337.ui.gallery

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.ui.components.StableSearchTextField
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface PickerRoot {
    val key: String
    val label: String

    data class LocalVolume(
        override val key: String,
        override val label: String,
        val rootDir: File,
        val isRemovable: Boolean
    ) : PickerRoot

    data class RemoteOrSafMount(
        override val key: String,
        override val label: String,
        val mount: ExplorerMount
    ) : PickerRoot
}

private data class FolderEntryRow(
    val name: String,
    val absolutePathOrRemote: String,
    val isHidden: Boolean
)

/**
 * Unrestricted storage destination picker replacing the old `DCIM`/`Pictures`-only album picker.
 * Lets users browse, filter, create new folders inside, and move/copy media into **any**
 * Internal Storage root folder (including `.nomedia`), removable SD/USB OTG volume, SAF folder
 * grant (`OpenDocumentTree`), or mounted remote `ExplorerFileSystem` share.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UniversalStorageFolderPickerSheet(
    action: AlbumTransferAction,
    itemCount: Int,
    mountRegistry: MountRegistry? = null,
    initialShowHidden: Boolean = false,
    onSelectDestination: (TransferDestination) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val markTransientSystemLaunch = LocalMarkTransientSystemLaunch.current

    val internalLabel = stringResource(R.string.folder_picker_internal_storage)
    val roots = remember(context, mountRegistry) {
        buildList {
            val primaryRoot = Environment.getExternalStorageDirectory()
            add(
                PickerRoot.LocalVolume(
                    key = "local_internal",
                    label = internalLabel,
                    rootDir = primaryRoot,
                    isRemovable = false
                )
            )
            val primaryCanonical = runCatching { primaryRoot.canonicalPath }.getOrDefault(primaryRoot.absolutePath)
            val seen = mutableSetOf(primaryCanonical)
            val extDirs = runCatching { ContextCompat.getExternalFilesDirs(context, null) }.getOrNull().orEmpty()
            var volIdx = 1
            extDirs.filterNotNull().forEach { appDir ->
                val marker = "${File.separator}Android${File.separator}data${File.separator}"
                val rootPath = appDir.absolutePath.substringBefore(marker, "")
                if (rootPath.isNotBlank()) {
                    val vol = File(rootPath)
                    val canon = runCatching { vol.canonicalPath }.getOrDefault(vol.absolutePath)
                    if (vol.exists() && seen.add(canon)) {
                        add(
                            PickerRoot.LocalVolume(
                                key = "local_ext_$volIdx",
                                label = resources.getString(R.string.folder_picker_sd_otg, vol.name.ifBlank { "#$volIdx" }),
                                rootDir = vol,
                                isRemovable = true
                            )
                        )
                        volIdx++
                    }
                }
            }
            mountRegistry?.mounts?.value
                ?.filter { it.providerType != ExplorerProviderType.LOCAL_DIRECT }
                ?.forEach { mount ->
                    add(
                        PickerRoot.RemoteOrSafMount(
                            key = "mount_${mount.mountId}",
                            label = if (mount.providerType == ExplorerProviderType.SAF_TREE) {
                                resources.getString(R.string.folder_picker_saf_mount, mount.displayName)
                            } else {
                                resources.getString(R.string.folder_picker_remote_mount, mount.displayName)
                            },
                            mount = mount
                        )
                    )
                }
        }
    }

    var activeRoot by remember(roots) { mutableStateOf(roots.first()) }
    var currentPath by remember(activeRoot) {
        mutableStateOf(
            when (val r = activeRoot) {
                is PickerRoot.LocalVolume -> r.rootDir.absolutePath
                is PickerRoot.RemoteOrSafMount -> r.mount.rootPath
            }
        )
    }
    var showHidden by remember { mutableStateOf(initialShowHidden) }
    var filterQuery by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<FolderEntryRow>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableStateOf(0) }

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var newFolderError by remember { mutableStateOf<String?>(null) }
    var permissionPromptDir by remember { mutableStateOf<File?>(null) }

    val allFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val pending = permissionPromptDir
        permissionPromptDir = null
        if (pending != null && LocalDirectFileSystem.hasAllFilesAccess()) {
            onSelectDestination(TransferDestination.LocalDirectory(pending))
        }
    }

    val safTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        permissionPromptDir = null
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val label = runCatching {
                DocumentsContract.getTreeDocumentId(treeUri).substringAfterLast(':').substringAfterLast('/')
            }.getOrNull().orEmpty().ifBlank { treeUri.lastPathSegment ?: "SAF" }
            onSelectDestination(TransferDestination.SafTreeDirectory(treeUri, label))
        }
    }

    LaunchedEffect(activeRoot, currentPath, showHidden, refreshNonce) {
        isLoading = true
        loadError = null
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                when (val root = activeRoot) {
                    is PickerRoot.LocalVolume -> {
                        val dir = File(currentPath)
                        val children = dir.listFiles().orEmpty()
                            .filter { it.isDirectory }
                            .filter { showHidden || !it.name.startsWith(".") }
                            .sortedBy { it.name.lowercase() }
                        children.map { child ->
                            FolderEntryRow(
                                name = child.name,
                                absolutePathOrRemote = child.absolutePath,
                                isHidden = child.name.startsWith(".") || File(child, ".nomedia").exists()
                            )
                        }
                    }
                    is PickerRoot.RemoteOrSafMount -> {
                        val fs = mountRegistry?.getFileSystem(root.mount.mountId)
                            ?: error("Mount unavailable")
                        fs.listDirectory(currentPath, includeHidden = showHidden)
                            .filter { it.isDirectory }
                            .sortedBy { it.name.lowercase() }
                            .map { node ->
                                FolderEntryRow(
                                    name = node.name,
                                    absolutePathOrRemote = node.path,
                                    isHidden = node.isHidden
                                )
                            }
                    }
                }
            }
        }
        loaded.onSuccess { entries = it }
            .onFailure {
                entries = emptyList()
                loadError = resources.getString(R.string.folder_picker_folder_error)
            }
        isLoading = false
    }

    val visibleEntries = remember(entries, filterQuery) {
        val q = filterQuery.trim().lowercase()
        if (q.isEmpty()) entries else entries.filter { it.name.lowercase().contains(q) }
    }

    val canGoUp = remember(activeRoot, currentPath) {
        when (val root = activeRoot) {
            is PickerRoot.LocalVolume -> {
                val cur = runCatching { File(currentPath).canonicalPath }.getOrDefault(currentPath)
                val base = runCatching { root.rootDir.canonicalPath }.getOrDefault(root.rootDir.absolutePath)
                cur != base && File(currentPath).parentFile != null
            }
            is PickerRoot.RemoteOrSafMount -> {
                ExplorerPathUtils.normalizePath(currentPath) != ExplorerPathUtils.normalizePath(root.mount.rootPath)
            }
        }
    }

    val currentFolderDisplay = remember(activeRoot, currentPath) {
        when (val root = activeRoot) {
            is PickerRoot.LocalVolume -> {
                val rel = FileTransferManager.computeRelativePathFromStorageRoot(File(currentPath), root.rootDir)
                if (rel.isNullOrBlank()) root.label else "${root.label}/$rel"
            }
            is PickerRoot.RemoteOrSafMount -> "${root.label}: $currentPath"
        }
    }

    fun confirmCurrentDestination() {
        when (val root = activeRoot) {
            is PickerRoot.LocalVolume -> {
                val dir = File(currentPath)
                val needsGrant = FileTransferManager.requiresStoragePermissionGrant(
                    targetDir = dir,
                    isExternalStorageManager = LocalDirectFileSystem.hasAllFilesAccess(),
                    hasMatchingSafGrant = false,
                    storageRoot = root.rootDir
                )
                if (needsGrant) {
                    permissionPromptDir = dir
                } else {
                    onSelectDestination(
                        TransferDestination.LocalDirectory(
                            directory = dir,
                            displayName = dir.name.ifBlank { root.label }
                        )
                    )
                }
            }
            is PickerRoot.RemoteOrSafMount -> {
                val label = currentPath.trimEnd('/').substringAfterLast('/').ifBlank { root.label }
                onSelectDestination(
                    TransferDestination.ExplorerMountDirectory(
                        mountId = root.mount.mountId,
                        remotePath = currentPath,
                        displayName = label
                    )
                )
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(
                    if (action == AlbumTransferAction.COPY) {
                        R.string.folder_picker_title_copy
                    } else {
                        R.string.folder_picker_title_move
                    }
                ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            // Storage volume / mount chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                roots.forEach { root ->
                    FilterChip(
                        selected = activeRoot.key == root.key,
                        onClick = { activeRoot = root },
                        leadingIcon = {
                            Icon(
                                imageVector = when (root) {
                                    is PickerRoot.LocalVolume ->
                                        if (root.isRemovable) Icons.Default.SdStorage else Icons.Default.Smartphone
                                    is PickerRoot.RemoteOrSafMount ->
                                        if (root.mount.providerType == ExplorerProviderType.SAF_TREE) {
                                            Icons.Default.FolderOpen
                                        } else {
                                            Icons.Default.Cloud
                                        }
                                },
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        label = { Text(root.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Current path + Up + Show Hidden
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (canGoUp) {
                    IconButton(
                        onClick = {
                            when (val root = activeRoot) {
                                is PickerRoot.LocalVolume -> {
                                    File(currentPath).parentFile?.let { currentPath = it.absolutePath }
                                }
                                is PickerRoot.RemoteOrSafMount -> {
                                    val parent = ExplorerPathUtils.parentPath(currentPath, root.mount.rootPath)
                                    currentPath = parent
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.folder_picker_up_level)
                        )
                    }
                }
                Text(
                    text = currentFolderDisplay,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { showHidden = !showHidden },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = if (showHidden) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = stringResource(R.string.folder_picker_show_hidden)
                    )
                }
            }

            StableSearchTextField(
                initialQuery = "",
                onQueryChanged = { filterQuery = it },
                placeholderText = stringResource(R.string.folder_picker_search_hint),
                modifier = Modifier.fillMaxWidth()
            )

            // Directory listing
            when {
                isLoading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center
                    ) { CircularProgressIndicator() }
                }
                loadError != null -> {
                    Text(
                        text = loadError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
                visibleEntries.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.folder_picker_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                    ) {
                        items(visibleEntries, key = { it.absolutePathOrRemote }) { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { currentPath = entry.absolutePathOrRemote }
                                    .padding(horizontal = 4.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = if (entry.isHidden) Icons.Default.VisibilityOff else Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = if (entry.isHidden) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    }
                                )
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }

            // Bottom summary & actions
            Text(
                text = stringResource(R.string.folder_picker_target_summary, itemCount, currentFolderDisplay),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        newFolderName = ""
                        newFolderError = null
                        showNewFolderDialog = true
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.folder_picker_new_folder_btn))
                }
                Button(
                    onClick = ::confirmCurrentDestination,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        stringResource(
                            if (action == AlbumTransferAction.COPY) {
                                R.string.folder_picker_copy_here
                            } else {
                                R.string.folder_picker_move_here
                            }
                        )
                    )
                }
            }
        }
    }

    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text(stringResource(R.string.folder_picker_new_folder_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = {
                            newFolderName = it
                            newFolderError = null
                        },
                        label = { Text(stringResource(R.string.folder_picker_new_folder_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                    )
                    newFolderError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = newFolderName.trim()
                        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\')) {
                            newFolderError = resources.getString(R.string.folder_picker_invalid_name)
                            return@TextButton
                        }
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    when (val root = activeRoot) {
                                        is PickerRoot.LocalVolume -> {
                                            val target = File(currentPath, trimmed)
                                            if (!target.exists() && !target.mkdirs()) {
                                                error("mkdirs failed")
                                            }
                                            target.absolutePath
                                        }
                                        is PickerRoot.RemoteOrSafMount -> {
                                            val fs = mountRegistry?.getFileSystem(root.mount.mountId)
                                                ?: error("Mount unavailable")
                                            fs.createDirectory(currentPath, trimmed).path
                                        }
                                    }
                                }
                            }
                            result.onSuccess { createdPath ->
                                showNewFolderDialog = false
                                currentPath = createdPath
                                refreshNonce++
                            }.onFailure {
                                newFolderError = resources.getString(R.string.folder_picker_create_failed)
                            }
                        }
                    }
                ) { Text(stringResource(R.string.folder_picker_create_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    permissionPromptDir?.let { blockedDir ->
        AlertDialog(
            onDismissRequest = { permissionPromptDir = null },
            title = { Text(stringResource(R.string.folder_picker_permission_title)) },
            text = {
                Text(stringResource(R.string.folder_picker_permission_body, blockedDir.absolutePath))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        markTransientSystemLaunch()
                        runCatching {
                            allFilesLauncher.launch(LocalDirectFileSystem.createAllFilesAccessIntent(context.packageName))
                        }.onFailure {
                            runCatching { allFilesLauncher.launch(LocalDirectFileSystem.createFallbackAllFilesAccessIntent()) }
                        }
                    }
                ) { Text(stringResource(R.string.folder_picker_grant_all_files)) }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            markTransientSystemLaunch()
                            safTreeLauncher.launch(null)
                        }
                    ) { Text(stringResource(R.string.folder_picker_grant_saf_tree)) }
                    TextButton(onClick = { permissionPromptDir = null }) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }
        )
    }
}
