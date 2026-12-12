package com.danielsapps.suite1337.core.ai.quota

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId

enum class QuotaCapMetric(val label: String) {
    DAILY_REQUESTS("Daily Request Cap (Rolling 24h)"),
    MONTHLY_REQUESTS("Monthly Request Cap (30d)"),
    DAILY_TOKENS("Daily Token Cap (Rolling 24h)"),
    MONTHLY_TOKENS("Monthly Token Cap (30d)"),
    DAILY_IMAGE_CALLS("Daily Image Gen/Edit Cap (Rolling 24h)"),
    MONTHLY_IMAGE_CALLS("Monthly Image Gen/Edit Cap (30d)")
}

/**
 * Rolling 24-hour and 30-day usage ledger summary for an AI provider.
 */
data class CloudAiUsageLedgerSummary(
    val serviceId: RemoteServiceId,
    val rolling24hRequests: Int = 0,
    val rolling24hPromptTokens: Long = 0L,
    val rolling24hOutputTokens: Long = 0L,
    val rolling24hTotalTokens: Long = 0L,
    val rolling24hImageCalls: Int = 0,
    val monthlyRequests: Int = 0,
    val monthlyPromptTokens: Long = 0L,
    val monthlyOutputTokens: Long = 0L,
    val monthlyTotalTokens: Long = 0L,
    val monthlyImageCalls: Int = 0,
    val dailyRequestCap: Int = 0,
    val monthlyRequestCap: Int = 0,
    val dailyTokenCap: Long = 0L,
    val monthlyTokenCap: Long = 0L,
    val dailyImageCallCap: Int = 0,
    val monthlyImageCallCap: Int = 0
) {
    fun firstExceededCapOrNull(): CapViolation? {
        if (dailyRequestCap > 0 && rolling24hRequests >= dailyRequestCap) {
            return CapViolation(
                metric = QuotaCapMetric.DAILY_REQUESTS,
                used = rolling24hRequests.toLong(),
                cap = dailyRequestCap.toLong()
            )
        }
        if (monthlyRequestCap > 0 && monthlyRequests >= monthlyRequestCap) {
            return CapViolation(
                metric = QuotaCapMetric.MONTHLY_REQUESTS,
                used = monthlyRequests.toLong(),
                cap = monthlyRequestCap.toLong()
            )
        }
        if (dailyTokenCap > 0L && rolling24hTotalTokens >= dailyTokenCap) {
            return CapViolation(
                metric = QuotaCapMetric.DAILY_TOKENS,
                used = rolling24hTotalTokens,
                cap = dailyTokenCap
            )
        }
        if (monthlyTokenCap > 0L && monthlyTotalTokens >= monthlyTokenCap) {
            return CapViolation(
                metric = QuotaCapMetric.MONTHLY_TOKENS,
                used = monthlyTotalTokens,
                cap = monthlyTokenCap
            )
        }
        if (dailyImageCallCap > 0 && rolling24hImageCalls >= dailyImageCallCap) {
            return CapViolation(
                metric = QuotaCapMetric.DAILY_IMAGE_CALLS,
                used = rolling24hImageCalls.toLong(),
                cap = dailyImageCallCap.toLong()
            )
        }
        if (monthlyImageCallCap > 0 && monthlyImageCalls >= monthlyImageCallCap) {
            return CapViolation(
                metric = QuotaCapMetric.MONTHLY_IMAGE_CALLS,
                used = monthlyImageCalls.toLong(),
                cap = monthlyImageCallCap.toLong()
            )
        }
        return null
    }

    val isAnyHardCapReached: Boolean
        get() = firstExceededCapOrNull() != null
}

data class CapViolation(
    val metric: QuotaCapMetric,
    val used: Long,
    val cap: Long
)

sealed interface CloudQuotaPreflightResult {
    data class Allowed(val summary: CloudAiUsageLedgerSummary) : CloudQuotaPreflightResult

    data class Blocked(
        val serviceId: RemoteServiceId,
        val metric: QuotaCapMetric,
        val used: Long,
        val cap: Long,
        val reason: String,
        val summary: CloudAiUsageLedgerSummary
    ) : CloudQuotaPreflightResult
}
