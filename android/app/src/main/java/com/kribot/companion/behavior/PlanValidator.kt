package com.kribot.companion.behavior

import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.LearnedRoutineCandidate
import com.kribot.companion.domain.MemoryCandidate
import com.kribot.companion.domain.MemoryType
import com.kribot.companion.domain.MoodDelta
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.ProtocolConstants
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.ValidatedBehaviorPlan
import com.kribot.companion.domain.ValidatedBehaviorStep
import com.kribot.companion.domain.WireBehaviorPlan
import com.kribot.companion.domain.WireBehaviorStep
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

sealed interface PlanValidationResult {
    data class Valid(val plan: ValidatedBehaviorPlan) : PlanValidationResult
    data class Invalid(val reason: String) : PlanValidationResult
}

object PlanValidator {
    private val strictJson = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = true
    }

    private val unsafeUrlRegex = Regex("https?://|ftp://", RegexOption.IGNORE_CASE)
    private val controlCharRegex = Regex("[\\u0000-\\u001F\\u007F]")

    fun validateJson(
        rawJson: String,
        capabilities: CapabilitySnapshot,
        requireStationary: Boolean = false
    ): PlanValidationResult {
        if (rawJson.isBlank()) {
            return PlanValidationResult.Invalid("Empty plan JSON")
        }
        val byteLen = rawJson.toByteArray(Charsets.UTF_8).size
        if (byteLen > ProtocolConstants.MAX_BLE_MESSAGE_BYTES) {
            return PlanValidationResult.Invalid("Plan JSON exceeds ${ProtocolConstants.MAX_BLE_MESSAGE_BYTES} bytes ($byteLen)")
        }

        val wirePlan = try {
            strictJson.decodeFromString(WireBehaviorPlan.serializer(), rawJson)
        } catch (e: SerializationException) {
            return PlanValidationResult.Invalid("Malformed or non-strict plan JSON: ${e.message}")
        } catch (e: IllegalArgumentException) {
            return PlanValidationResult.Invalid("Invalid JSON payload: ${e.message}")
        }

        return validateWirePlan(wirePlan, capabilities, requireStationary)
    }

    fun validateWirePlan(
        wire: WireBehaviorPlan,
        capabilities: CapabilitySnapshot,
        requireStationary: Boolean = false
    ): PlanValidationResult {
        val validatedSteps = validateSteps(
            rawSteps = wire.sequence,
            capabilities = capabilities,
            requireStationary = requireStationary,
            contextLabel = "sequence"
        )
        val steps = when (validatedSteps) {
            is StepListResult.Valid -> validatedSteps.steps
            is StepListResult.Invalid -> return PlanValidationResult.Invalid(validatedSteps.reason)
        }

        val delta = wire.moodDelta
        val deltaValues = listOf(
            "happiness" to delta.happiness,
            "energy" to delta.energy,
            "curiosity" to delta.curiosity,
            "boredom" to delta.boredom
        )
        for ((field, value) in deltaValues) {
            if (!value.isFinite()) {
                return PlanValidationResult.Invalid("mood_delta.$field must be finite")
            }
            if (value < ProtocolConstants.MOOD_DELTA_MIN.toDouble() - 1e-6 ||
                value > ProtocolConstants.MOOD_DELTA_MAX.toDouble() + 1e-6
            ) {
                return PlanValidationResult.Invalid(
                    "mood_delta.$field=$value out of range [${ProtocolConstants.MOOD_DELTA_MIN}, ${ProtocolConstants.MOOD_DELTA_MAX}]"
                )
            }
        }

        val moodDelta = MoodDelta(
            happiness = delta.happiness.toFloat().coerceIn(ProtocolConstants.MOOD_DELTA_MIN, ProtocolConstants.MOOD_DELTA_MAX),
            energy = delta.energy.toFloat().coerceIn(ProtocolConstants.MOOD_DELTA_MIN, ProtocolConstants.MOOD_DELTA_MAX),
            curiosity = delta.curiosity.toFloat().coerceIn(ProtocolConstants.MOOD_DELTA_MIN, ProtocolConstants.MOOD_DELTA_MAX),
            boredom = delta.boredom.toFloat().coerceIn(ProtocolConstants.MOOD_DELTA_MIN, ProtocolConstants.MOOD_DELTA_MAX)
        )

        val validatedMemory = wire.memoryCandidate?.let { candidate ->
            val memType = MemoryType.fromWireName(candidate.type)
                ?: return PlanValidationResult.Invalid("Invalid memory_candidate.type: ${candidate.type}")
            val cleanedText = candidate.text.trim()
            if (cleanedText.isEmpty() || cleanedText.length > ProtocolConstants.MAX_MEMORY_CHARS) {
                return PlanValidationResult.Invalid("memory_candidate.text length out of range 1..${ProtocolConstants.MAX_MEMORY_CHARS}")
            }
            if (unsafeUrlRegex.containsMatchIn(cleanedText) || controlCharRegex.containsMatchIn(cleanedText)) {
                return PlanValidationResult.Invalid("memory_candidate.text contains disallowed URL or control characters")
            }
            MemoryCandidate(
                type = memType,
                text = cleanedText,
                sensitive = candidate.sensitive
            )
        }

        val validatedRoutine = wire.learnedRoutineCandidate?.let { candidate ->
            val rawTrigger = candidate.trigger.trim()
            if (rawTrigger.isEmpty() || rawTrigger.length > ProtocolConstants.MAX_TRIGGER_CHARS) {
                return PlanValidationResult.Invalid("learned_routine_candidate.trigger length out of range 1..${ProtocolConstants.MAX_TRIGGER_CHARS}")
            }
            if (unsafeUrlRegex.containsMatchIn(rawTrigger) || controlCharRegex.containsMatchIn(rawTrigger)) {
                return PlanValidationResult.Invalid("learned_routine_candidate.trigger contains disallowed characters")
            }
            val normalizedTrigger = TriggerNormalizer.normalize(rawTrigger)
            if (normalizedTrigger.isEmpty()) {
                return PlanValidationResult.Invalid("learned_routine_candidate.trigger normalizes to empty")
            }
            val routineStepsResult = validateSteps(
                rawSteps = candidate.steps,
                capabilities = capabilities,
                requireStationary = requireStationary,
                contextLabel = "learned_routine_candidate.steps"
            )
            val routineSteps = when (routineStepsResult) {
                is StepListResult.Valid -> routineStepsResult.steps
                is StepListResult.Invalid -> return PlanValidationResult.Invalid(routineStepsResult.reason)
            }
            LearnedRoutineCandidate(
                rawTrigger = rawTrigger,
                normalizedTrigger = normalizedTrigger,
                steps = routineSteps
            )
        }

        return PlanValidationResult.Valid(
            ValidatedBehaviorPlan(
                sequence = steps,
                moodDelta = moodDelta,
                memoryCandidate = validatedMemory,
                learnedRoutineCandidate = validatedRoutine
            )
        )
    }

    fun validateRoutineStepsJson(
        stepsJson: String,
        capabilities: CapabilitySnapshot,
        requireStationary: Boolean = false
    ): StepListResult {
        val wireSteps = try {
            strictJson.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(WireBehaviorStep.serializer()),
                stepsJson
            )
        } catch (e: Exception) {
            return StepListResult.Invalid("Malformed stored routine steps JSON: ${e.message}")
        }
        return validateSteps(wireSteps, capabilities, requireStationary, "stored_routine")
    }

    fun serializeSteps(steps: List<ValidatedBehaviorStep>): String {
        return strictJson.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(WireBehaviorStep.serializer()),
            steps.map { it.toWire() }
        )
    }

    fun serializePlan(plan: ValidatedBehaviorPlan): String {
        return strictJson.encodeToString(WireBehaviorPlan.serializer(), plan.toWire())
    }

    sealed interface StepListResult {
        data class Valid(val steps: List<ValidatedBehaviorStep>) : StepListResult
        data class Invalid(val reason: String) : StepListResult
    }

    fun validateSteps(
        rawSteps: List<WireBehaviorStep>,
        capabilities: CapabilitySnapshot,
        requireStationary: Boolean,
        contextLabel: String
    ): StepListResult {
        if (rawSteps.size < ProtocolConstants.MIN_STEPS || rawSteps.size > ProtocolConstants.MAX_STEPS) {
            return StepListResult.Invalid("$contextLabel step count ${rawSteps.size} not in ${ProtocolConstants.MIN_STEPS}..${ProtocolConstants.MAX_STEPS}")
        }

        var aggregateMs = 0
        val out = ArrayList<ValidatedBehaviorStep>(rawSteps.size)
        for ((index, rawStep) in rawSteps.withIndex()) {
            val action = MovementAction.fromWireName(rawStep.action)
                ?: return StepListResult.Invalid("$contextLabel[$index].action unknown: '${rawStep.action}'")
            val expression = Expression.fromWireName(rawStep.expression)
                ?: return StepListResult.Invalid("$contextLabel[$index].expression unknown: '${rawStep.expression}'")
            val sound = SoundPreset.fromWireName(rawStep.sound)
                ?: return StepListResult.Invalid("$contextLabel[$index].sound unknown: '${rawStep.sound}'")

            if (!capabilities.enabledActions.contains(action)) {
                return StepListResult.Invalid("$contextLabel[$index].action '${action.name}' is disabled in current capabilities")
            }
            if (!capabilities.expressions.contains(expression)) {
                return StepListResult.Invalid("$contextLabel[$index].expression '${expression.name}' is unsupported")
            }
            if (!capabilities.sounds.contains(sound)) {
                return StepListResult.Invalid("$contextLabel[$index].sound '${sound.name}' is unsupported")
            }
            if (requireStationary && action != MovementAction.STOP) {
                return StepListResult.Invalid("$contextLabel[$index].action '${action.name}' rejected while stationary-only mode active")
            }
            if (rawStep.durationMs > ProtocolConstants.MAX_STEP_DURATION_MS ||
                rawStep.durationMs < action.minMs ||
                rawStep.durationMs > action.maxMs
            ) {
                return StepListResult.Invalid(
                    "$contextLabel[$index].duration_ms=${rawStep.durationMs} outside [${action.minMs}, ${action.maxMs}] for ${action.name}"
                )
            }
            aggregateMs += rawStep.durationMs
            if (aggregateMs > ProtocolConstants.MAX_AGGREGATE_DURATION_MS) {
                return StepListResult.Invalid(
                    "$contextLabel aggregate duration ${aggregateMs}ms exceeds ${ProtocolConstants.MAX_AGGREGATE_DURATION_MS}ms"
                )
            }
            out.add(
                ValidatedBehaviorStep(
                    action = action,
                    expression = expression,
                    sound = sound,
                    durationMs = rawStep.durationMs
                )
            )
        }
        return StepListResult.Valid(out)
    }

    fun safeStationaryFallback(
        expression: Expression = Expression.CONFUSED,
        sound: SoundPreset = SoundPreset.REFUSAL_CHIRP,
        durationMs: Int = 900
    ): ValidatedBehaviorPlan {
        val boundedMs = durationMs.coerceIn(MovementAction.STOP.minMs, MovementAction.STOP.maxMs)
        return ValidatedBehaviorPlan(
            sequence = listOf(
                ValidatedBehaviorStep(
                    action = MovementAction.STOP,
                    expression = expression,
                    sound = sound,
                    durationMs = boundedMs
                )
            ),
            moodDelta = MoodDelta()
        )
    }
}
