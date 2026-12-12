package com.danielsapps.suite1337.ui.transfer

/** Top-level tabs of `TransfersQueueScreen` (**Uploads & Downloads**, **Edits & Conversions**, **History**). */
enum class QueueHubTab(val routeArg: String) {
    UPLOADS_DOWNLOADS("uploads"),
    EDITS_CONVERSIONS("edits"),
    HISTORY("history");

    companion object {
        fun fromRouteArg(arg: String?): QueueHubTab =
            entries.firstOrNull { it.routeArg.equals(arg, ignoreCase = true) } ?: UPLOADS_DOWNLOADS
    }
}
