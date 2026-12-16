package com.kribot.companion

import com.kribot.companion.domain.TimeProvider

class FakeClock(
    var epochMs: Long = 1_765_880_000_000L, // 2025-12-16
    var monoMs: Long = 10_000L,
    var hourOfDay: Int = 14
) : TimeProvider {
    override fun epochMillis(): Long = epochMs
    override fun monotonicMillis(): Long = monoMs
    override fun localHourOfDay(): Int = hourOfDay

    fun advance(ms: Long) {
        epochMs += ms
        monoMs += ms
    }
}
