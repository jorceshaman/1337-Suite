package com.danielsapps.suite1337.ui.remote.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.settings.AppSettings

@Composable
internal fun GuidedServerGroupsPicker(
    settings: AppSettings,
    visibleCloudServices: List<RemoteServiceId>,
    visibleSelfHostedServices: List<RemoteServiceId>,
    onSelectDirectService: (RemoteServiceId) -> Unit,
    onOpenCloudSubpicker: () -> Unit,
    onOpenSelfHostedSubpicker: () -> Unit
) {
    Text(
        text = stringResource(R.string.onboarding_choose_service_subtitle),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val directGroups = listOf(
        Triple(RemoteServiceId.SMB, Icons.Default.FolderShared, R.string.onboarding_group_smb_label to R.string.onboarding_group_smb_desc),
        Triple(RemoteServiceId.SFTP, Icons.Default.Lock, R.string.onboarding_group_sftp_label to R.string.onboarding_group_sftp_desc),
        Triple(RemoteServiceId.FTPS, Icons.Default.Storage, R.string.onboarding_group_ftps_label to R.string.onboarding_group_ftps_desc),
        Triple(RemoteServiceId.WEBDAV, Icons.Default.Language, R.string.onboarding_group_webdav_label to R.string.onboarding_group_webdav_desc),
        Triple(RemoteServiceId.NEXTCLOUD, Icons.Default.Cloud, R.string.onboarding_group_nextcloud_label to R.string.onboarding_group_nextcloud_desc)
    )
    directGroups.forEach { (svc, icon, copyPair) ->
        if (svc.featureIds.all { settings.isFeatureIdVisible(it) }) {
            GuidedServiceGroupRow(
                icon = icon,
                title = stringResource(copyPair.first),
                subtitle = stringResource(copyPair.second),
                onClick = { onSelectDirectService(svc) }
            )
        }
    }
    if (visibleCloudServices.isNotEmpty()) {
        GuidedServiceGroupRow(
            icon = Icons.Default.Cloud,
            title = stringResource(R.string.onboarding_group_cloud_label),
            subtitle = stringResource(R.string.onboarding_group_cloud_desc),
            onClick = onOpenCloudSubpicker
        )
    }
    if (visibleSelfHostedServices.isNotEmpty()) {
        GuidedServiceGroupRow(
            icon = Icons.Default.Dns,
            title = stringResource(R.string.onboarding_group_self_hosted_label),
            subtitle = stringResource(R.string.onboarding_group_self_hosted_desc),
            onClick = onOpenSelfHostedSubpicker
        )
    }
}

@Composable
internal fun GuidedCloudSubpicker(
    visibleCloudServices: List<RemoteServiceId>,
    onSelectService: (RemoteServiceId) -> Unit
) {
    visibleCloudServices.forEach { svc ->
        GuidedServiceGroupRow(
            icon = Icons.Default.Cloud,
            title = svc.displayName,
            subtitle = svc.subtitle,
            onClick = { onSelectService(svc) }
        )
    }
}

@Composable
internal fun GuidedSelfHostedSubpicker(
    visibleSelfHostedServices: List<RemoteServiceId>,
    onSelectService: (RemoteServiceId) -> Unit
) {
    visibleSelfHostedServices.forEach { svc ->
        val defaultPort = SmartEndpointNormalizer.primaryDefaultPort(svc)
        GuidedServiceGroupRow(
            icon = Icons.Default.Dns,
            title = svc.displayName,
            subtitle = if (defaultPort != null) "${svc.subtitle} (:$defaultPort)" else svc.subtitle,
            onClick = { onSelectService(svc) }
        )
    }
}

@Composable
internal fun GuidedServiceGroupRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(onClick = onClick)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HorizontalDivider()
    }
}
