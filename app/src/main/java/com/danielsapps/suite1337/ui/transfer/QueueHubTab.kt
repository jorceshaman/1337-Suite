package com.danielsapps.suite1337.ui.transfer

/**
 * Top-level tabs of `TransfersQueueScreen` (**Transfers, Activity & Quotas**):
 * **Uploads & Downloads**, **Edits & Conversions**, **History**, and **Quotas & Limits**.
 */
enum class QueueHubTab(val routeArg: String) {
    UPLOADS_DOWNLOADS("uploads"),
    EDITS_CONVERSIONS("edits"),
    HISTORY("history"),
    QUOTAS_LIMITS("quotas");

    companion object {
        fun fromRouteArg(arg: String?): QueueHubTab = when (arg?.trim()?.lowercase()) {
            "uploads", "transfers", "uploads_downloads" -> UPLOADS_DOWNLOADS
            "edits", "conversions", "edits_conversions", "batch_queue", "active", "active_queued" -> EDITS_CONVERSIONS
            "history", "edit_history", "history_rerun" -> HISTORY
            "quotas", "limits", "service_limits", "quotas_limits" -> QUOTAS_LIMITS
            else -> UPLOADS_DOWNLOADS
        }
    }
}
