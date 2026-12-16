package com.kribot.companion.brain

import com.kribot.companion.domain.QuotaSnapshot
import com.kribot.companion.domain.TimeProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

interface QuotaStorage {
    suspend fun loadQuota(dayKey: String): StoredQuotaState?
    suspend fun saveQuota(state: StoredQuotaState)
}

data class StoredQuotaState(
    val dayKey: String,
    val dayCount: Int,
    val minuteWindowStartMs: Long,
    val minuteCount: Int,
    val backoffUntilMs: Long
)

class InMemoryQuotaStorage : QuotaStorage {
    private var state: StoredQuotaState? = null
    override suspend fun loadQuota(dayKey: String): StoredQuotaState? =
        state?.takeIf { it.dayKey == dayKey }

    override suspend fun saveQuota(state: StoredQuotaState) {
        this.state = state
    }
}

class QuotaTracker(
    private val clock: TimeProvider,
    private val storage: QuotaStorage,
    private val maxPerMinute: Int = 6,
    private val maxPerDay: Int = 80,
    private val reservedForUserPerDay: Int = 15,
    private val reservedForUserPerMinute: Int = 2,
    private val autonomousCooldownMs: Long = 60_000L
) {
    private var lastAutonomousMs: Long = Long.MIN_VALUE
    private var cachedState: StoredQuotaState? = null

    sealed interface Decision {
        data object Allowed : Decision
        data class Denied(val reason: String, val waitMs: Long = 0L) : Decision
    }

    suspend fun canRequest(isAutonomous: Boolean): Decision {
        val state = loadOrRollState()
        val now = clock.monotonicMillis()

        if (state.backoffUntilMs > now) {
            val remaining = state.backoffUntilMs - now
            return Decision.Denied("Rate-limit backoff active (${remaining}ms remaining)", remaining)
        }

        if (isAutonomous) {
            if (lastAutonomousMs != Long.MIN_VALUE && (now - lastAutonomousMs) < autonomousCooldownMs) {
                val wait = autonomousCooldownMs - (now - lastAutonomousMs)
                return Decision.Denied("Autonomous cooldown active", wait)
            }
            val autonomousDayCap = (maxPerDay - reservedForUserPerDay).coerceAtLeast(0)
            if (state.dayCount >= autonomousDayCap) {
                return Decision.Denied("Daily quota reserved for direct user requests")
            }
            val autonomousMinCap = (maxPerMinute - reservedForUserPerMinute).coerceAtLeast(0)
            if (state.minuteCount >= autonomousMinCap) {
                return Decision.Denied("Per-minute quota reserved for direct user requests")
            }
        } else {
            if (state.dayCount >= maxPerDay) {
                return Decision.Denied("Conservative daily quota limit ($maxPerDay) reached")
            }
            if (state.minuteCount >= maxPerMinute) {
                val wait = (60_000L - (now - state.minuteWindowStartMs)).coerceAtLeast(1_000L)
                return Decision.Denied("Conservative per-minute limit ($maxPerMinute/min) reached", wait)
            }
        }
        return Decision.Allowed
    }

    suspend fun recordRequest(isAutonomous: Boolean) {
        val state = loadOrRollState()
        val now = clock.monotonicMillis()
        if (isAutonomous) {
            lastAutonomousMs = now
        }
        val updated = state.copy(
            dayCount = state.dayCount + 1,
            minuteCount = state.minuteCount + 1
        )
        cachedState = updated
        storage.saveQuota(updated)
    }

    suspend fun recordRateLimit(retryAfterMs: Long) {
        val state = loadOrRollState()
        val now = clock.monotonicMillis()
        val boundedRetry = retryAfterMs.coerceIn(2_000L, 15 * 60_000L)
        val updated = state.copy(backoffUntilMs = now + boundedRetry)
        cachedState = updated
        storage.saveQuota(updated)
    }

    suspend fun snapshot(): QuotaSnapshot {
        val state = loadOrRollState()
        val now = clock.monotonicMillis()
        return QuotaSnapshot(
            dayKey = state.dayKey,
            requestsToday = state.dayCount,
            maxPerDay = maxPerDay,
            requestsThisMinute = state.minuteCount,
            maxPerMinute = maxPerMinute,
            reservedForUserToday = reservedForUserPerDay,
            backoffRemainingMs = (state.backoffUntilMs - now).coerceAtLeast(0L)
        )
    }

    private suspend fun loadOrRollState(): StoredQuotaState {
        val dayKey = currentDayKey(clock.epochMillis())
        val monoNow = clock.monotonicMillis()
        val existing = cachedState?.takeIf { it.dayKey == dayKey }
            ?: storage.loadQuota(dayKey)
            ?: StoredQuotaState(
                dayKey = dayKey,
                dayCount = 0,
                minuteWindowStartMs = monoNow,
                minuteCount = 0,
                backoffUntilMs = 0L
            )

        val rolled = if (monoNow - existing.minuteWindowStartMs >= 60_000L || monoNow < existing.minuteWindowStartMs) {
            existing.copy(
                minuteWindowStartMs = monoNow,
                minuteCount = 0
            )
        } else {
            existing
        }
        cachedState = rolled
        return rolled
    }

    private fun currentDayKey(epochMillis: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochMillis))
    }
}
