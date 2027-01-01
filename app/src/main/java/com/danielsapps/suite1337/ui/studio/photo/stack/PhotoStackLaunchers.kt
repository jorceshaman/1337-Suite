package com.danielsapps.suite1337.ui.studio.photo.stack

import android.net.Uri
import androidx.compose.runtime.compositionLocalOf
import com.danielsapps.suite1337.core.studio.photo.stack.BatchLookTarget

/** Launches the non-destructive Snapseed-style Photo Edit Stack workspace for a single photo URI. */
val LocalPhotoStackLauncher = compositionLocalOf<((Uri, String?) -> Unit)?> { null }

/** Launches the global Batch Apply Look sheet for 1..N selected Gallery or Explorer photos. */
val LocalBatchApplyLookLauncher = compositionLocalOf<((List<BatchLookTarget>) -> Unit)?> { null }
