package com.danielsapps.suite1337.ui.studio.portrait

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.photo.stack.BatchLookTarget
import com.danielsapps.suite1337.ui.studio.photo.stack.LocalBatchApplyLookLauncher
import com.danielsapps.suite1337.ui.studio.photo.stack.LocalPhotoStackLauncher

/** Launches the Portrait 3D Relight, Optical Depth Bokeh & Retouch Studio for a single photo URI. */
val LocalPortraitStudioLauncher = compositionLocalOf<((Uri) -> Unit)?> { null }

/** Launches the Group Photo "Best Take" expression swapper for 2–8 burst photo URIs. */
val LocalBestTakeLauncher = compositionLocalOf<((List<Uri>) -> Unit)?> { null }

/**
 * Provides all photo-studio launcher CompositionLocals in one call so `AppNavHost.kt` stays
 * compact and feature visibility is enforced consistently at the root.
 */
@Composable
fun ProvidePhotoStudioLaunchers(
    settings: AppSettings,
    onOpenPhotoStack: (Uri, String?) -> Unit,
    onOpenBatchLook: (List<BatchLookTarget>) -> Unit,
    onOpenPortraitStudio: (Uri) -> Unit,
    onOpenBestTake: (List<Uri>) -> Unit,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalPhotoStackLauncher provides { uri, look ->
            if (settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)) onOpenPhotoStack(uri, look)
        },
        LocalBatchApplyLookLauncher provides { targets ->
            if (targets.isNotEmpty() && settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)) onOpenBatchLook(targets)
        },
        LocalPortraitStudioLauncher provides { uri ->
            if (settings.isFeatureVisible(AppFeature.PORTRAIT_RELIGHT_STUDIO)) onOpenPortraitStudio(uri)
        },
        LocalBestTakeLauncher provides { uris ->
            if (settings.isFeatureVisible(AppFeature.BEST_TAKE_SWAP)) onOpenBestTake(uris)
        },
        content = content
    )
}
