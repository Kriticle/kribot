package com.kribot.companion.behavior

import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.LearnedRoutineRecord
import com.kribot.companion.domain.MoodDelta
import com.kribot.companion.domain.MoodState
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.ValidatedBehaviorPlan
import com.kribot.companion.domain.ValidatedBehaviorStep
import kotlin.random.Random

sealed interface LocalResolution {
    data class ImmediateStop(val reason: String) : LocalResolution
    data class MatchedRoutine(val routine: LearnedRoutineRecord, val plan: ValidatedBehaviorPlan) : LocalResolution
    data class FamiliarReaction(val label: String, val plan: ValidatedBehaviorPlan) : LocalResolution
    data object NeedsPlanner : LocalResolution
}

class LocalBehaviorEngine(seed: Long = 42L) {
    private val rng = Random(seed)

    private val stopTriggers = setOf(
        "stop",
        "stop now",
        "halt",
        "freeze",
        "pause",
        "wait stop",
        "emergency stop"
    )

    private val praiseTriggers = setOf(
        "good boy",
        "good girl",
        "good robot",
        "good job",
        "love you",
        "i love you",
        "cute",
        "good companion",
        "yay"
    )

    private val greetingTriggers = setOf(
        "hi",
        "hello",
        "hey",
        "hi kribot",
        "hello kribot",
        "good morning"
    )

    private val petTriggers = setOf(
        "pet",
        "pat",
        "head pat",
        "scritch",
        "boop"
    )

    private val sleepTriggers = setOf(
        "sleep",
        "go to sleep",
        "nap",
        "bedtime",
        "rest"
    )

    private val wakeTriggers = setOf(
        "wake",
        "wake up",
        "goodnight", // not wake - keep separate
    ) - "goodnight"

    fun resolveUserText(
        rawText: String,
        approvedRoutines: List<LearnedRoutineRecord>,
        capabilities: CapabilitySnapshot,
        isArmed: Boolean
    ): LocalResolution {
        val normalized = TriggerNormalizer.normalize(rawText)
        if (normalized.isEmpty()) {
            return LocalResolution.FamiliarReaction(
                label = "empty_curious",
                plan = PlanValidator.safeStationaryFallback(
                    expression = Expression.CURIOUS,
                    sound = SoundPreset.QUESTION_CHIRP,
                    durationMs = 700
                )
            )
        }

        if (normalized in stopTriggers || normalized.startsWith("stop ")) {
            return LocalResolution.ImmediateStop("LOCAL_COMMAND:$normalized")
        }

        val matchingRoutine = approvedRoutines.firstOrNull {
            it.enabled && it.normalizedTrigger == normalized
        }
        if (matchingRoutine != null) {
            val stepResult = PlanValidator.validateRoutineStepsJson(
                stepsJson = matchingRoutine.planJson,
                capabilities = capabilities,
                requireStationary = false
            )
            if (stepResult is PlanValidator.StepListResult.Valid) {
                val runnableSteps = if (isArmed) {
                    stepResult.steps
                } else {
                    stepResult.steps.map { step ->
                        if (step.action.usesWheels || step.action.usesServo) {
                            step.copy(action = MovementAction.STOP)
                        } else {
                            step
                        }
                    }
                }
                return LocalResolution.MatchedRoutine(
                    routine = matchingRoutine,
                    plan = ValidatedBehaviorPlan(
                        sequence = runnableSteps,
                        moodDelta = MoodDelta(happiness = 0.08f, energy = -0.03f, curiosity = 0.02f, boredom = -0.10f)
                    )
                )
            }
        }

        if (normalized in praiseTriggers) {
            val nodOrStop = if (isArmed && capabilities.enabledActions.contains(MovementAction.NOD)) {
                MovementAction.NOD
            } else {
                MovementAction.STOP
            }
            return LocalResolution.FamiliarReaction(
                label = "praise",
                plan = ValidatedBehaviorPlan(
                    sequence = listOf(
                        ValidatedBehaviorStep(nodOrStop, Expression.HAPPY, SoundPreset.HAPPY_CHIRP, 900),
                        ValidatedBehaviorStep(MovementAction.STOP, Expression.EXCITED, SoundPreset.PURR, 800)
                    ),
                    moodDelta = MoodDelta(happiness = 0.12f, energy = 0.02f, curiosity = 0.05f, boredom = -0.10f)
                )
            )
        }

        if (normalized in petTriggers) {
            return LocalResolution.FamiliarReaction(
                label = "affection",
                plan = ValidatedBehaviorPlan(
                    sequence = listOf(
                        ValidatedBehaviorStep(MovementAction.STOP, Expression.HAPPY, SoundPreset.PURR, 1400)
                    ),
                    moodDelta = MoodDelta(happiness = 0.14f, energy = 0.0f, curiosity = 0.02f, boredom = -0.12f)
                )
            )
        }

        if (normalized in greetingTriggers) {
            val nodOrStop = if (isArmed && capabilities.enabledActions.contains(MovementAction.NOD)) {
                MovementAction.NOD
            } else {
                MovementAction.STOP
            }
            return LocalResolution.FamiliarReaction(
                label = "greeting",
                plan = ValidatedBehaviorPlan(
                    sequence = listOf(
                        ValidatedBehaviorStep(nodOrStop, Expression.HAPPY, SoundPreset.HAPPY_CHIRP, 800),
                        ValidatedBehaviorStep(MovementAction.STOP, Expression.CURIOUS, SoundPreset.QUESTION_CHIRP, 600)
                    ),
                    moodDelta = MoodDelta(happiness = 0.08f, energy = 0.03f, curiosity = 0.08f, boredom = -0.08f)
                )
            )
        }

        if (normalized in sleepTriggers || normalized == "goodnight") {
            return LocalResolution.FamiliarReaction(
                label = "sleep",
                plan = ValidatedBehaviorPlan(
                    sequence = listOf(
                        ValidatedBehaviorStep(MovementAction.STOP, Expression.SLEEPY, SoundPreset.SOFT_HUM, 1500)
                    ),
                    moodDelta = MoodDelta(happiness = 0.02f, energy = 0.10f, curiosity = -0.08f, boredom = -0.05f)
                )
            )
        }

        if (normalized in wakeTriggers) {
            return LocalResolution.FamiliarReaction(
                label = "wake",
                plan = ValidatedBehaviorPlan(
                    sequence = listOf(
                        ValidatedBehaviorStep(MovementAction.STOP, Expression.CURIOUS, SoundPreset.SQUEAK, 700),
                        ValidatedBehaviorStep(MovementAction.STOP, Expression.HAPPY, SoundPreset.HAPPY_CHIRP, 700)
                    ),
                    moodDelta = MoodDelta(happiness = 0.05f, energy = 0.08f, curiosity = 0.10f, boredom = -0.05f)
                )
            )
        }

        return LocalResolution.NeedsPlanner
    }

    fun generateLocalIdleBehavior(
        mood: MoodState,
        quietMode: Boolean
    ): ValidatedBehaviorPlan? {
        if (quietMode) {
            return null
        }
        if (mood.energy < 0.25f) {
            return ValidatedBehaviorPlan(
                sequence = listOf(
                    ValidatedBehaviorStep(MovementAction.STOP, Expression.SLEEPY, SoundPreset.NONE, 1400)
                ),
                moodDelta = MoodDelta(energy = 0.03f)
            )
        }
        val roll = rng.nextInt(100)
        return when {
            roll < 35 -> ValidatedBehaviorPlan(
                sequence = listOf(
                    ValidatedBehaviorStep(MovementAction.STOP, Expression.CURIOUS, SoundPreset.SOFT_HUM, 900)
                ),
                moodDelta = MoodDelta(curiosity = 0.02f, boredom = -0.02f)
            )
            roll < 65 -> ValidatedBehaviorPlan(
                sequence = listOf(
                    ValidatedBehaviorStep(MovementAction.STOP, Expression.NEUTRAL, SoundPreset.NONE, 800)
                ),
                moodDelta = MoodDelta()
            )
            else -> null
        }
    }

    fun offlineFallback(reason: String): ValidatedBehaviorPlan {
        val sound = if (reason.contains("rate", ignoreCase = true) || reason.contains("quota", ignoreCase = true)) {
            SoundPreset.SOFT_HUM
        } else {
            SoundPreset.NERVOUS_CHIRP
        }
        return PlanValidator.safeStationaryFallback(
            expression = Expression.CONFUSED,
            sound = sound,
            durationMs = 950
        )
    }
}
