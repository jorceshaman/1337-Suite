package com.danielsapps.suite1337.ui.queue

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.data.queue.JobQueueRepository

/**
 * Top-bar action button displaying the live count of running + queued WorkManager background jobs
 * and remote transfers.
 */
@Composable
fun QueueBadgeIconButton(
    jobQueueRepository: JobQueueRepository,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    remoteTransferQueue: RemoteTransferQueue? = null
) {
    val jobs by jobQueueRepository.jobSummariesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val transfers by (remoteTransferQueue?.activeQueueFlow ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val activeOrQueued = jobs.count { it.status.isActive } + transfers.size

    IconButton(onClick = onClick, modifier = modifier) {
        if (activeOrQueued > 0) {
            BadgedBox(
                badge = {
                    Badge {
                        Text(if (activeOrQueued > 99) "99+" else activeOrQueued.toString())
                    }
                }
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                    contentDescription = stringResource(R.string.queue_badge_count_cd, activeOrQueued)
                )
            }
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                contentDescription = stringResource(R.string.activity_scr_title)
            )
        }
    }
}
