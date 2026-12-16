package com.kribot.companion.brain

import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.InteractionEventRecord
import com.kribot.companion.domain.MemoryRecord
import com.kribot.companion.domain.MoodState
import com.kribot.companion.domain.PersonalityTraits
import com.kribot.companion.domain.SensorSnapshot
import com.kribot.companion.domain.ValidatedBehaviorPlan

data class PlannerContext(
    val eventType: String,
    val transcript: String,
    val mood: MoodState,
    val traits: PersonalityTraits,
    val recentEvents: List<InteractionEventRecord>,
    val relevantMemories: List<MemoryRecord>,
    val capabilities: CapabilitySnapshot,
    val sensors: SensorSnapshot,
    val quietMode: Boolean,
    val isArmed: Boolean,
    val isAutonomous: Boolean = false
)

sealed interface PlannerResult {
    data class Success(
        val plannerName: String,
        val rawJson: String,
        val plan: ValidatedBehaviorPlan,
        val latencyMs: Long,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0
    ) : PlannerResult

    data class RateLimited(
        val retryAfterMs: Long,
        val reason: String
    ) : PlannerResult

    data class Offline(val reason: String) : PlannerResult

    data class RefusedOrInvalid(
        val reason: String,
        val rawSnippet: String? = null
    ) : PlannerResult

    data class Error(val reason: String) : PlannerResult
}

interface BehaviorPlanner {
    val name: String
    suspend fun plan(context: PlannerContext): PlannerResult
}
