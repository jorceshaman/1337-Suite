package com.danielsapps.suite1337.ui.queue

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.ui.activity.ActivityHubScreen
import com.danielsapps.suite1337.ui.activity.ActivityHubViewModel

/**
 * Activity & Quotas hub screen backed by the unified 3-tab [ActivityHubScreen].
 */
@Composable
fun JobQueueScreen(
    viewModel: ActivityHubViewModel,
    onInspectOutput: (Uri) -> Unit,
    onOpenExport: ((Uri) -> Unit)? = null,
    onLaunchLocalAi: ((toolId: String, uri: Uri?) -> Unit)? = null,
    onLaunchIOPaintStudio: ((Uri?) -> Unit)? = null,
    onLaunchAiEnhancerStudio: ((Uri?) -> Unit)? = null,
    onLaunchVisionAiStudio: ((Uri?) -> Unit)? = null,
    onLaunchSnapOtterStudio: ((Uri?) -> Unit)? = null,
    onLaunchWorkflowBuilder: ((Uri?) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null
) {
    ActivityHubScreen(
        viewModel = viewModel,
        screenTitle = stringResource(R.string.activity_scr_title),
        onInspectOutput = onInspectOutput,
        onOpenExport = onOpenExport,
        onLaunchLocalAi = onLaunchLocalAi,
        onLaunchIOPaintStudio = onLaunchIOPaintStudio,
        onLaunchAiEnhancerStudio = onLaunchAiEnhancerStudio,
        onLaunchVisionAiStudio = onLaunchVisionAiStudio,
        onLaunchSnapOtterStudio = onLaunchSnapOtterStudio,
        onLaunchWorkflowBuilder = onLaunchWorkflowBuilder,
        onOpenSettings = onOpenSettings,
        onBack = onBack
    )
}
