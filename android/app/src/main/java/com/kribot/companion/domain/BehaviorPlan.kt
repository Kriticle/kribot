package com.kribot.companion.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class WireBehaviorStep(
    val action: String,
    val expression: String,
    val sound: String,
    @SerialName("duration_ms") val durationMs: Int
)

@Serializable
data class WireMoodDelta(
    val happiness: Double,
    val energy: Double,
    val curiosity: Double,
    val boredom: Double
)

@Serializable
data class WireMemoryCandidate(
    val type: String,
    val text: String,
    val sensitive: Boolean
)

@Serializable
data class WireLearnedRoutineCandidate(
    val trigger: String,
    val steps: List<WireBehaviorStep>
)

@Serializable
data class WireBehaviorPlan(
    val sequence: List<WireBehaviorStep>,
    @SerialName("mood_delta") val moodDelta: WireMoodDelta,
    @SerialName("memory_candidate") val memoryCandidate: WireMemoryCandidate? = null,
    @SerialName("learned_routine_candidate") val learnedRoutineCandidate: WireLearnedRoutineCandidate? = null
)

data class ValidatedBehaviorStep(
    val action: MovementAction,
    val expression: Expression,
    val sound: SoundPreset,
    val durationMs: Int
) {
    fun toWire(): WireBehaviorStep = WireBehaviorStep(
        action = action.name,
        expression = expression.name,
        sound = sound.name,
        durationMs = durationMs
    )
}

data class MoodDelta(
    val happiness: Float = 0f,
    val energy: Float = 0f,
    val curiosity: Float = 0f,
    val boredom: Float = 0f
)

enum class MemoryType {
    FACT,
    PREFERENCE,
    SOCIAL;

    companion object {
        fun fromWireName(name: String): MemoryType? = entries.firstOrNull { it.name == name }
    }
}

data class MemoryCandidate(
    val type: MemoryType,
    val text: String,
    val sensitive: Boolean
)

data class LearnedRoutineCandidate(
    val rawTrigger: String,
    val normalizedTrigger: String,
    val steps: List<ValidatedBehaviorStep>
)

data class ValidatedBehaviorPlan(
    val sequence: List<ValidatedBehaviorStep>,
    val moodDelta: MoodDelta,
    val memoryCandidate: MemoryCandidate? = null,
    val learnedRoutineCandidate: LearnedRoutineCandidate? = null
) {
    val totalDurationMs: Int get() = sequence.sumOf { it.durationMs }

    fun toWire(): WireBehaviorPlan = WireBehaviorPlan(
        sequence = sequence.map { it.toWire() },
        moodDelta = WireMoodDelta(
            happiness = moodDelta.happiness.toDouble(),
            energy = moodDelta.energy.toDouble(),
            curiosity = moodDelta.curiosity.toDouble(),
            boredom = moodDelta.boredom.toDouble()
        ),
        memoryCandidate = memoryCandidate?.let {
            WireMemoryCandidate(type = it.type.name, text = it.text, sensitive = it.sensitive)
        },
        learnedRoutineCandidate = learnedRoutineCandidate?.let {
            WireLearnedRoutineCandidate(trigger = it.rawTrigger, steps = it.steps.map { s -> s.toWire() })
        }
    )
}
