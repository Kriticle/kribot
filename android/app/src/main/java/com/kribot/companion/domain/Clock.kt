package com.kribot.companion.domain

import java.util.Calendar

interface TimeProvider {
    fun epochMillis(): Long
    fun monotonicMillis(): Long
    fun localHourOfDay(): Int
}

object SystemTimeProvider : TimeProvider {
    override fun epochMillis(): Long = System.currentTimeMillis()
    override fun monotonicMillis(): Long = android.os.SystemClock.elapsedRealtime()
    override fun localHourOfDay(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
}
