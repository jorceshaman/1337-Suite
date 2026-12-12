package com.danielsapps.suite1337.core.remote.navidrome

import com.danielsapps.suite1337.testing.StressSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavidromeAuthCircuitBreakerGenerationTest {

    @Test
    fun `error 40 and 44 trip the breaker and other codes do not`() {
        val breaker = NavidromeAuthCircuitBreaker()
        breaker.onSubsonicError(70, "not found")
        assertFalse(breaker.isTripped)
        breaker.onSubsonicError(44, "bad token")
        assertTrue(breaker.isTripped)
        assertEquals(44, breaker.state.value.errorCode)
    }

    /**
     * Scenario: a background request leaves with the OLD password, the user saves a NEW password (reset), and then the
     * old request's Error 40 arrives. That stale response must not lock the user out of the account they just fixed.
     */
    @Test
    fun `a failure from a request sent before the manual reset cannot re-trip the breaker`() {
        val breaker = NavidromeAuthCircuitBreaker()
        val generationAtSend = breaker.currentGeneration()

        breaker.resetForManualRetry()
        breaker.onSubsonicError(40, "Wrong username or password", generationAtSend)

        assertFalse("stale pre-reset failure re-tripped the breaker", breaker.isTripped)
        breaker.ensurePermitted()
    }

    @Test
    fun `a failure from a request sent after the reset still trips the breaker`() {
        val breaker = NavidromeAuthCircuitBreaker()
        breaker.onSubsonicError(40, "bad", breaker.currentGeneration())
        assertTrue(breaker.isTripped)

        breaker.resetForManualRetry()
        assertFalse(breaker.isTripped)

        breaker.onSubsonicError(40, "still bad", breaker.currentGeneration())
        assertTrue(breaker.isTripped)
    }

    @Test
    fun `stress - stale errors racing a reset never leave the breaker tripped`() {
        repeat(100) {
            val breaker = NavidromeAuthCircuitBreaker()
            val staleGeneration = breaker.currentGeneration()
            StressSupport.runOnThreads { worker ->
                if (worker == 0) {
                    breaker.resetForManualRetry()
                } else {
                    // Every other worker reports the failure of a request issued before the reset.
                    breaker.onSubsonicError(40, "stale", staleGeneration)
                }
            }
            // Either the error landed before the reset (then cleared by it) or after (then ignored as stale).
            assertFalse("a stale error survived the reset", breaker.isTripped)
        }
    }
}
