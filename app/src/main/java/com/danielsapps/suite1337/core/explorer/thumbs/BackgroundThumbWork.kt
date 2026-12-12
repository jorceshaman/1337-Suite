package com.danielsapps.suite1337.core.explorer.thumbs

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Marks a coroutine as low-priority background thumbnail work (the recursive folder sweep).
 *
 * `SmbThumbnailPackManager.withLanePermit` yields to interactive Tier -1 / 0 / 1 demand from
 * `SmbThumbnailFolderScheduler` before acquiring one of the shared `6` photo / `2` video permits when
 * this element is present, so the user's open folder always wins the app-wide thumbnail budget.
 */
class BackgroundThumbWork(
    val locationKeyId: String = DEFAULT_LOCATION_KEY
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BackgroundThumbWork> {
        /** Poll interval while yielding to interactive work. */
        const val YIELD_POLL_MS = 25L
        const val DEFAULT_LOCATION_KEY = "local:primary"
    }
}
