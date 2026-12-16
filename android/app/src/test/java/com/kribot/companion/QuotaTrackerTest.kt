package com.kribot.companion

import com.kribot.companion.brain.InMemoryQuotaStorage
import com.kribot.companion.brain.QuotaTracker
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaTrackerTest {

    @Test
    fun enforcesMinuteAndDailyCapsAndReservesForUser() = runTest {
        val clock = FakeClock()
        val tracker = QuotaTracker(
            clock = clock,
            storage = InMemoryQuotaStorage(),
            maxPerMinute = 6,
            maxPerDay = 80,
            reservedForUserPerDay = 15,
            reservedForUserPerMinute = 2,
            autonomousCooldownMs = 60_000L
        )

        // 4 autonomous calls allowed per minute (6 - 2 reserve), spaced past 60s cooldown?
        // Actually test cooldown first, then fill minute bucket with direct user calls so autonomous is blocked by reserve!
        assertTrue(tracker.canRequest(isAutonomous = true) is QuotaTracker.Decision.Allowed)
        tracker.recordRequest(isAutonomous = true)
        // Inside 60s cooldown autonomous must be denied while direct user is allowed
        assertTrue(tracker.canRequest(isAutonomous = true) is QuotaTracker.Decision.Denied)
        assertTrue(tracker.canRequest(isAutonomous = false) is QuotaTracker.Decision.Allowed)

        // Advance past autonomous cooldown (still within minute? No, 60s resets minute window),
        // so test minute reserve within the same minute using 3 direct user requests (total 4/6 in minute):
        for (i in 0 until 3) {
            assertTrue(tracker.canRequest(isAutonomous = false) is QuotaTracker.Decision.Allowed)
            tracker.recordRequest(isAutonomous = false)
        }
        // Now 4 requests in current minute == (maxPerMinute - reservedForUserPerMinute), so even after cooldown...
        // Direct user still has 2 reserved requests available in this minute:
        assertTrue(tracker.canRequest(isAutonomous = false) is QuotaTracker.Decision.Allowed)
        tracker.recordRequest(isAutonomous = false)
        assertTrue(tracker.canRequest(isAutonomous = false) is QuotaTracker.Decision.Allowed)
        tracker.recordRequest(isAutonomous = false)
        // 6/6 used -> direct user now denied until minute window rolls
        assertTrue(tracker.canRequest(isAutonomous = false) is QuotaTracker.Decision.Denied)

        clock.advance(60_001L)
        assertTrue(tracker.canRequest(isAutonomous = true) is QuotaTracker.Decision.Allowed)
    }

    @Test
    fun rateLimitBackoffBlocksUntilExpired() = runTest {
        val clock = FakeClock()
        val tracker = QuotaTracker(clock = clock, storage = InMemoryQuotaStorage())
        tracker.recordRateLimit(10_000L)
        assertTrue(tracker.canRequest(isAutonomous = false) is QuotaTracker.Decision.Denied)
        clock.advance(10_001L)
        assertTrue(tracker.canRequest(isAutonomous = false) is QuotaTracker.Decision.Allowed)
    }
}
