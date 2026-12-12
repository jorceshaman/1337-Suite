package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import com.danielsapps.suite1337.ui.components.onSecondaryClick
import coil3.request.ImageRequest
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.apk.ApkArchiveIconFetcher
import com.danielsapps.suite1337.core.explorer.fs.ExplorerBaseIconType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRowDisplayPrecomputer
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbReadyRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailRequest
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudPreviewRequest
import java.io.File
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin formatters delegating to [ExplorerRowDisplayPrecomputer] for zero-regex
 * visible-row metadata formatting and unit-test compatibility.
 */
object RootExplorerRowFormatters {
    fun shouldShowParentFolderRow(
        isVirtualRoot: Boolean,
        isSearchResultView: Boolean,
        currentPath: String,
        mountRootPath: String?,
        historySize: Int
    ): Boolean {
        if (isVirtualRoot || isSearchResultView) return false
        val hasParent = mountRootPath != null && ExplorerPathUtils.parentPath(currentPath, mountRootPath) != null
        return hasParent || historySize > 0
    }

    fun formatTimestamp(
        epochMs: Long,
        locale: Locale = Locale.US,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String = ExplorerRowDisplayPrecomputer.formatTimestamp(epochMs, timeZone.toZoneId())

    fun formatCompactSize(bytes: Long): String = ExplorerRowDisplayPrecomputer.formatCompactSize(bytes)

    fun formatNineCharPosix(
        modeOctal: Int?,
        permissionsLabel: String?,
        providerType: ExplorerProviderType
    ): String? = ExplorerRowDisplayPrecomputer.formatNineCharPosix(modeOctal, permissionsLabel, providerType)

    fun formatRowMetadataLine(
        isDirectory: Boolean,
        lastModifiedMs: Long,
        sizeBytes: Long,
        modeOctal: Int?,
        permissionsLabel: String?,
        providerType: ExplorerProviderType,
        locale: Locale = Locale.US,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String = ExplorerRowDisplayPrecomputer.formatMetadataLine(
        isDirectory = isDirectory,
        lastModifiedMs = lastModifiedMs,
        sizeBytes = sizeBytes,
        modeOctal = modeOctal,
        permissionsLabel = permissionsLabel,
        providerType = providerType,
        zoneId = timeZone.toZoneId()
    )
}

@Composable
fun RootExplorerParentFolderRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bgColor = rootExplorerChromeBackground()
    val primaryText = if (bgColor == RootExplorerAmoledBlack) Color.White else MaterialTheme.colorScheme.onSurface
    val secondaryText = if (bgColor == RootExplorerAmoledBlack) Color.White.copy(alpha = 0.65f) else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Folder, contentDescription = null, tint = RootExplorerSkyBlue, modifier = Modifier.size(38.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text("..", fontSize = 15.sp, fontWeight = FontWeight.Normal, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(stringResource(R.string.explorer_row_parent_folder), fontSize = 12.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RootExplorerRowItem(
    node: ExplorerNode,
    isSelected: Boolean,
    selectionActive: Boolean,
    isDetailedMode: Boolean,
    searchBasePath: String?,
    imageLoader: ImageLoader,
    apkIconFetcher: ApkArchiveIconFetcher?,
    apkStagingDir: File?,
    allowRemoteThumbnails: Boolean,
    isThumbCached: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    onSecondaryClick: (() -> Unit)? = null,
    serverLabelOrHost: String = "",
    shareOrVolumeLabel: String = "",
    showThumbnails: Boolean = true,
    isDirectoryPaginating: Boolean = false,
    isFastFlinging: Boolean = false,
    thumbReadyRegistry: ExplorerThumbReadyRegistry? = null,
    thumbReadyGeneration: Long = 0L
) {
    val bgBase = rootExplorerChromeBackground()
    val rowBg = if (isSelected) RootExplorerSkyBlue.copy(alpha = 0.20f) else bgBase
    val primaryText = if (bgBase == RootExplorerAmoledBlack) Color.White else MaterialTheme.colorScheme.onSurface
    val secondaryText = if (bgBase == RootExplorerAmoledBlack) Color.White.copy(alpha = 0.65f) else MaterialTheme.colorScheme.onSurfaceVariant
    val baseSubtitle = remember(node.modifiedMs, node.sizeBytes, node.packedFlags) {
        ExplorerRowDisplayPrecomputer.formatPackedSubtitle(
            modifiedMs = node.modifiedMs,
            sizeBytes = node.sizeBytes,
            packedFlags = node.packedFlags,
            permissionsLabelFallback = node.permissionsLabel
        )
    }
    val metadataLine = if (searchBasePath != null) {
        remember(baseSubtitle, searchBasePath, node.parentPath, node.name) {
            val rel = ExplorerPathUtils.formatPathSummary(searchBasePath, ".", node.path)
            if (rel.isNotBlank() && rel != ".") "$baseSubtitle  $rel" else baseSubtitle
        }
    } else baseSubtitle

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(rowBg)
            .let { base ->
                if (onSecondaryClick != null) base.onSecondaryClick(onRightClick = onSecondaryClick) else base
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (selectionActive) {
            Icon(
                imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (isSelected) RootExplorerSkyBlue else secondaryText,
                modifier = Modifier.size(20.dp)
            )
        }
        RootExplorerLeadingIcon(
            node = node,
            imageLoader = imageLoader,
            apkIconFetcher = apkIconFetcher,
            apkStagingDir = apkStagingDir,
            allowRemoteThumbnails = allowRemoteThumbnails,
            serverLabelOrHost = serverLabelOrHost,
            shareOrVolumeLabel = shareOrVolumeLabel,
            showThumbnails = showThumbnails,
            isDirectoryPaginating = isDirectoryPaginating,
            isFastFlinging = isFastFlinging,
            thumbReadyRegistry = thumbReadyRegistry,
            modifier = Modifier.size(40.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = node.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                    color = primaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (node.hasNomediaSentinel) {
                    Icon(Icons.Rounded.VisibilityOff, contentDescription = stringResource(R.string.explorer_pane_nomedia_cd), tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(14.dp))
                }
            }
            if (metadataLine.isNotEmpty()) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(metadataLine, fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ScopedThumbnailImage(
    node: ExplorerNode,
    imageLoader: ImageLoader,
    targetPx: Int,
    contentScale: ContentScale,
    allowRemoteThumbnails: Boolean,
    isDirectoryPaginating: Boolean,
    isFastFlinging: Boolean,
    serverLabelOrHost: String,
    shareOrVolumeLabel: String,
    thumbReadyRegistry: ExplorerThumbReadyRegistry?,
    placeholderIconSize: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val folderKey = remember(node.mountId, node.parentPath, thumbReadyRegistry) {
        thumbReadyRegistry?.folderKey(node.mountId, node.parentPath)
    }
    var thumbSucceeded by remember(node.parentUri, node.name, node.modifiedMs) { mutableStateOf(false) }
    var itemReadyVersion by remember(node.parentUri, node.name, node.modifiedMs) {
        mutableIntStateOf(thumbReadyRegistry?.versionOf(node.mountId, node.parentPath, node.name) ?: 0)
    }

    // Subscribe ONLY while this visible row lacks a rendered bitmap; keyed on entry.name inside folderKey.
    if (!thumbSucceeded && thumbReadyRegistry != null && folderKey != null) {
        LaunchedEffect(thumbReadyRegistry, folderKey, node.name) {
            thumbReadyRegistry.readyFolderBatches.collect { batch ->
                if (batch.folderKey == folderKey && (batch.folderWideInvalidate || node.name in batch.entryNames)) {
                    itemReadyVersion = thumbReadyRegistry.versionOf(node.mountId, node.parentPath, node.name)
                }
            }
        }
    }

    val useNcPreview = node.useNextcloudPreview
    val req = remember(
        node.parentUri, node.name, node.modifiedMs, targetPx,
        isDirectoryPaginating, allowRemoteThumbnails, isFastFlinging, itemReadyVersion
    ) {
        val model: Any = if (useNcPreview) {
            NextcloudPreviewRequest(
                fileId = node.remoteFileId!!,
                width = targetPx.coerceIn(128, 512),
                height = targetPx.coerceIn(128, 512),
                aspectMaintain = true,
                etag = node.etag
            )
        } else {
            ExplorerThumbnailRequest(
                node = node,
                serverLabelOrHost = serverLabelOrHost,
                shareOrVolumeLabel = shareOrVolumeLabel,
                isDirectoryPaginating = isDirectoryPaginating,
                allowRemoteDecode = !isDirectoryPaginating && allowRemoteThumbnails && !isFastFlinging,
                ramOnlyDuringFling = isFastFlinging
            )
        }
        ImageRequest.Builder(context)
            .data(model)
            .size(targetPx, targetPx)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }

    if (!thumbSucceeded) {
        val (vec, tint) = iconAndTintForType(node.baseIconType)
        Icon(imageVector = vec, contentDescription = null, tint = tint, modifier = Modifier.size(placeholderIconSize.dp))
    }
    if (!isFastFlinging || thumbSucceeded) {
        androidx.compose.runtime.key(itemReadyVersion, isDirectoryPaginating, allowRemoteThumbnails) {
            AsyncImage(
                model = req,
                imageLoader = imageLoader,
                contentDescription = node.name,
                contentScale = contentScale,
                onSuccess = { thumbSucceeded = true },
                onError = { thumbSucceeded = false },
                modifier = modifier
            )
        }
    }
}

@Composable
private fun RootExplorerLeadingIcon(
    node: ExplorerNode,
    imageLoader: ImageLoader,
    apkIconFetcher: ApkArchiveIconFetcher?,
    apkStagingDir: File?,
    allowRemoteThumbnails: Boolean,
    serverLabelOrHost: String,
    shareOrVolumeLabel: String,
    showThumbnails: Boolean,
    isDirectoryPaginating: Boolean,
    isFastFlinging: Boolean,
    thumbReadyRegistry: ExplorerThumbReadyRegistry?,
    modifier: Modifier = Modifier
) {
    val iconType = node.baseIconType
    if (iconType == ExplorerBaseIconType.FOLDER) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Folder, contentDescription = null, tint = RootExplorerSkyBlue, modifier = Modifier.size(38.dp))
        }
        return
    }
    if (node.isAndroidInstallablePackage && apkIconFetcher != null && apkStagingDir != null) {
        val apkBitmap by produceState<android.graphics.Bitmap?>(null, node.parentUri, node.name, node.sizeBytes, node.modifiedMs, isFastFlinging) {
            if (!isFastFlinging) value = apkIconFetcher.loadApkIcon(node, apkStagingDir)
        }
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            val loaded = apkBitmap
            if (loaded != null) {
                Image(loaded.asImageBitmap(), contentDescription = node.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(2.dp))
            } else {
                Icon(Icons.Rounded.Android, contentDescription = null, tint = Color(0xFF66BB6A), modifier = Modifier.size(34.dp))
            }
        }
        return
    }
    if ((node.useNextcloudPreview || node.isVisualMedia) && node.hasResolvableUri && showThumbnails) {
        Box(
            modifier = modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            ScopedThumbnailImage(
                node = node, imageLoader = imageLoader, targetPx = 256,
                contentScale = ContentScale.Crop, allowRemoteThumbnails = allowRemoteThumbnails,
                isDirectoryPaginating = isDirectoryPaginating, isFastFlinging = isFastFlinging,
                serverLabelOrHost = serverLabelOrHost, shareOrVolumeLabel = shareOrVolumeLabel,
                thumbReadyRegistry = thumbReadyRegistry, placeholderIconSize = 26, modifier = Modifier.fillMaxSize()
            )
        }
        return
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val (vec, tint) = iconAndTintForType(iconType)
        Icon(vec, contentDescription = null, tint = tint, modifier = Modifier.size(32.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExplorerMediaGridTile(
    node: ExplorerNode,
    isSelected: Boolean,
    selectionActive: Boolean,
    formattedSize: String,
    imageLoader: ImageLoader,
    apkIconFetcher: ApkArchiveIconFetcher?,
    apkStagingDir: File?,
    thumbnailsReady: Boolean,
    isThumbCached: Boolean,
    thumbnailFitMode: ThumbnailFitMode,
    targetThumbnailPx: Int,
    compactMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSecondaryClick: (() -> Unit)? = null,
    serverLabelOrHost: String = "",
    shareOrVolumeLabel: String = "",
    showThumbnails: Boolean = true,
    isDirectoryPaginating: Boolean = false,
    isFastFlinging: Boolean = false,
    thumbReadyRegistry: ExplorerThumbReadyRegistry? = null,
    thumbReadyGeneration: Long = 0L
) {
    val isNoCrop = thumbnailFitMode == ThumbnailFitMode.NO_CROP
    val iconType = node.baseIconType
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) RootExplorerSkyBlue.copy(alpha = 0.25f)
            else MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = if (isSelected) BorderStroke(1.5.dp, RootExplorerSkyBlue) else null,
        modifier = Modifier
            .fillMaxWidth()
            .let { base ->
                if (onSecondaryClick != null) base.onSecondaryClick(onRightClick = onSecondaryClick) else base
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column(modifier = Modifier.padding(6.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (compactMode) 1f else 1.15f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isNoCrop) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer),
                contentAlignment = Alignment.Center
            ) {
                when {
                    iconType == ExplorerBaseIconType.FOLDER -> Icon(Icons.Rounded.Folder, contentDescription = null, tint = RootExplorerSkyBlue, modifier = Modifier.size(44.dp))
                    node.isAndroidInstallablePackage && apkIconFetcher != null && apkStagingDir != null -> {
                        val bmp by produceState<android.graphics.Bitmap?>(null, node.parentUri, node.name, node.sizeBytes, node.modifiedMs, isFastFlinging) {
                            if (!isFastFlinging) value = apkIconFetcher.loadApkIcon(node, apkStagingDir)
                        }
                        if (bmp != null) Image(bmp!!.asImageBitmap(), contentDescription = node.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp))
                        else Icon(Icons.Rounded.Android, contentDescription = null, tint = Color(0xFF66BB6A), modifier = Modifier.size(40.dp))
                    }
                    (node.useNextcloudPreview || node.isVisualMedia) && node.hasResolvableUri && showThumbnails -> {
                        ScopedThumbnailImage(
                            node = node, imageLoader = imageLoader, targetPx = targetThumbnailPx,
                            contentScale = if (isNoCrop) ContentScale.Fit else ContentScale.Crop,
                            allowRemoteThumbnails = thumbnailsReady, isDirectoryPaginating = isDirectoryPaginating,
                            isFastFlinging = isFastFlinging, serverLabelOrHost = serverLabelOrHost,
                            shareOrVolumeLabel = shareOrVolumeLabel, thumbReadyRegistry = thumbReadyRegistry,
                            placeholderIconSize = 38, modifier = Modifier.fillMaxSize()
                        )
                    }
                    else -> {
                        val (vec, tint) = iconAndTintForType(iconType)
                        Icon(vec, contentDescription = null, tint = tint, modifier = Modifier.size(38.dp))
                    }
                }
                if (selectionActive) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (isSelected) RootExplorerSkyBlue else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(20.dp)
                    )
                }
                if (node.isFavorite || node.isEncrypted) {
                    Row(modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (node.isEncrypted) Icon(Icons.Rounded.Lock, contentDescription = stringResource(R.string.nextcloud_badge_encrypted), tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(14.dp))
                        if (node.isFavorite) Icon(Icons.Rounded.Star, contentDescription = stringResource(R.string.nextcloud_badge_favorite), tint = RootExplorerSkyBlue, modifier = Modifier.size(14.dp))
                    }
                }
            }
            Spacer(Modifier.size(4.dp))
            Text(node.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.heightIn(min = 18.dp))
            Text(formattedSize, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun iconAndTintForType(type: ExplorerBaseIconType): Pair<ImageVector, Color> = when (type) {
    ExplorerBaseIconType.FOLDER -> Icons.Rounded.Folder to RootExplorerSkyBlue
    ExplorerBaseIconType.ARCHIVE -> Icons.Rounded.Inventory2 to Color(0xFFFFB74D)
    ExplorerBaseIconType.ANDROID_APK -> Icons.Rounded.Android to Color(0xFF66BB6A)
    ExplorerBaseIconType.IMAGE -> Icons.Rounded.Image to Color(0xFF4FC3F7)
    ExplorerBaseIconType.VIDEO -> Icons.Rounded.VideoFile to Color(0xFFE57373)
    ExplorerBaseIconType.AUDIO -> Icons.Rounded.AudioFile to Color(0xFFBA68C8)
    ExplorerBaseIconType.PDF -> Icons.Rounded.PictureAsPdf to Color(0xFFEF5350)
    ExplorerBaseIconType.EPUB -> Icons.Rounded.Description to Color(0xFF81C784)
    ExplorerBaseIconType.SQLITE -> Icons.Rounded.TableChart to Color(0xFF4DB6AC)
    ExplorerBaseIconType.ONNX -> Icons.Rounded.Memory to Color(0xFF90CAF9)
    ExplorerBaseIconType.CODE_TEXT -> Icons.Rounded.Code to Color(0xFFB0BEC5)
    ExplorerBaseIconType.GENERIC_FILE -> Icons.AutoMirrored.Rounded.InsertDriveFile to Color(0xFFB0BEC5)
}
