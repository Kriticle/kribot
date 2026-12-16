package com.kribot.companion.behavior

import com.kribot.companion.domain.MoodDelta
import com.kribot.companion.domain.MoodState
import com.kribot.companion.domain.ProtocolConstants

object PersonalityEngine {

    fun applyDelta(state: MoodState, delta: MoodDelta): MoodState {
        val dh = delta.happiness.coerceIn(ProtocolConstants.MOOD_DELTA_MIN, ProtocolConstants.MOOD_DELTA_MAX)
        val de = delta.energy.coerceIn(ProtocolConstants.MOOD_DELTA_MIN, ProtocolConstants.MOOD_DELTA_MAX)
        val dc = delta.curiosity.coerceIn(ProtocolConstants.MOOD_DELTA_MIN, ProtocolConstants.MOOD_DELTA_MAX)
        val db = delta.boredom.coerceIn(ProtocolConstants.MOOD_DELTA_MIN, ProtocolConstants.MOOD_DELTA_MAX)
        return clampState(
            MoodState(
                happiness = state.happiness + dh,
                energy = state.energy + de,
                curiosity = state.curiosity + dc,
                boredom = state.boredom + db
            )
        )
    }

    fun applyIdleDecay(state: MoodState, isSleeping: Boolean): MoodState {
        return if (isSleeping) {
            clampState(
                state.copy(
                    energy = state.energy + 0.015f,
                    boredom = state.boredom - 0.010f
                )
            )
        } else {
            clampState(
                state.copy(
                    energy = state.energy - 0.004f,
                    boredom = state.boredom + 0.008f,
                    curiosity = state.curiosity + 0.002f
                )
            )
        }
    }

    fun onFault(state: MoodState): MoodState {
        return applyDelta(
            state,
            MoodDelta(happiness = -0.10f, energy = -0.05f, curiosity = -0.05f, boredom = 0.05f)
        )
    }

    fun onUserStop(state: MoodState): MoodState {
        return applyDelta(
            state,
            MoodDelta(happiness = -0.02f, energy = 0.0f, curiosity = 0.0f, boredom = 0.0f)
        )
    }

    fun clampState(state: MoodState): MoodState = MoodState(
        happiness = state.happiness.coerceIn(ProtocolConstants.MOOD_STATE_MIN, ProtocolConstants.MOOD_STATE_MAX),
        energy = state.energy.coerceIn(ProtocolConstants.MOOD_STATE_MIN, ProtocolConstants.MOOD_STATE_MAX),
        curiosity = state.curiosity.coerceIn(ProtocolConstants.MOOD_STATE_MIN, ProtocolConstants.MOOD_STATE_MAX),
        boredom = state.boredom.coerceIn(ProtocolConstants.MOOD_STATE_MIN, ProtocolConstants.MOOD_STATE_MAX)
    )

    fun isQuietHour(hourOfDay: Int, startHour: Int, endHour: Int): Boolean {
        val h = ((hourOfDay % 24) + 24) % 24
        val start = ((startHour % 24) + 24) % 24
        val end = ((endHour % 24) + 24) % 24
        return if (start == end) {
            false
        } else if (start < end) {
            h in start until end
        } else {
            h >= start || h < end
        }
    }
}
