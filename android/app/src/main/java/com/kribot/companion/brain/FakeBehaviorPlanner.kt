package com.kribot.companion.brain

import com.kribot.companion.behavior.PlanValidationResult
import com.kribot.companion.behavior.PlanValidator
import com.kribot.companion.behavior.TriggerNormalizer
import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.MemoryType
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.WireBehaviorPlan
import com.kribot.companion.domain.WireBehaviorStep
import com.kribot.companion.domain.WireLearnedRoutineCandidate
import com.kribot.companion.domain.WireMemoryCandidate
import com.kribot.companion.domain.WireMoodDelta
import kotlinx.serialization.json.Json

class FakeBehaviorPlanner : BehaviorPlanner {
    override val name: String = "FakePlanner"

    private val json = Json { explicitNulls = true }

    private val teachRegex = Regex(
        "^(?:when\\s+i\\s+say|if\\s+i\\s+say|teach\\s+trigger)\\s+(.+?)\\s*(?:,|then|do)\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )
    private val rememberNameRegex = Regex("my name is\\s+([a-z0-9\\s'-]{1,40})", RegexOption.IGNORE_CASE)
    private val rememberLikeRegex = Regex("i (?:really )?(?:like|love|prefer)\\s+([a-z0-9\\s'-]{1,50})", RegexOption.IGNORE_CASE)

    override suspend fun plan(context: PlannerContext): PlannerResult {
        val text = context.transcript.trim()
        val lower = text.lowercase()
        val caps = context.capabilities

        val teachMatch = teachRegex.find(text)
        val wirePlan: WireBehaviorPlan = when {
            teachMatch != null -> buildTeachRoutinePlan(
                rawTrigger = teachMatch.groupValues[1].trim().trim('"', '\''),
                requestedActionText = teachMatch.groupValues[2].trim().lowercase(),
                caps = caps,
                isArmed = context.isArmed
            )

            lower.contains("cat") || lower.contains("kitty") || lower.contains("meow") -> {
                val nodAction = chooseAction(MovementAction.NOD, caps, context.isArmed)
                val wiggleAction = chooseAction(MovementAction.WIGGLE, caps, context.isArmed, fallback = nodAction)
                WireBehaviorPlan(
                    sequence = listOf(
                        WireBehaviorStep(nodAction.name, Expression.CURIOUS.name, SoundPreset.QUESTION_CHIRP.name, 900),
                        WireBehaviorStep(wiggleAction.name, Expression.HAPPY.name, SoundPreset.PURR.name, 1400),
                        WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.PURR.name, 900)
                    ),
                    moodDelta = WireMoodDelta(0.12, -0.05, 0.08, -0.15)
                )
            }

            lower.contains("water") || lower.contains("coffee") || lower.contains("fetch") ||
                lower.contains("bring me") || lower.contains("fly") || lower.contains("cook") -> {
                WireBehaviorPlan(
                    sequence = listOf(
                        WireBehaviorStep(MovementAction.STOP.name, Expression.CONFUSED.name, SoundPreset.REFUSAL_CHIRP.name, 1000),
                        WireBehaviorStep(MovementAction.STOP.name, Expression.SAD.name, SoundPreset.SOFT_HUM.name, 800)
                    ),
                    moodDelta = WireMoodDelta(-0.04, 0.0, 0.02, 0.02)
                )
            }

            lower.contains("dance") || lower.contains("party") || lower.contains("celebrate") -> {
                val danceAction = chooseAction(MovementAction.DANCE, caps, context.isArmed, fallback = MovementAction.NOD)
                WireBehaviorPlan(
                    sequence = listOf(
                        WireBehaviorStep(chooseAction(MovementAction.NOD, caps, context.isArmed).name, Expression.EXCITED.name, SoundPreset.HAPPY_CHIRP.name, 600),
                        WireBehaviorStep(danceAction.name, Expression.EXCITED.name, SoundPreset.CELEBRATION.name, 1800),
                        WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.NONE.name, 500)
                    ),
                    moodDelta = WireMoodDelta(0.15, -0.10, 0.05, -0.15)
                )
            }

            lower.contains("sad") || lower.contains("scared") || lower.contains("nervous") -> {
                val lookDown = chooseAction(MovementAction.LOOK_DOWN, caps, context.isArmed)
                WireBehaviorPlan(
                    sequence = listOf(
                        WireBehaviorStep(lookDown.name, Expression.WORRIED.name, SoundPreset.WHIMPER.name, 1000),
                        WireBehaviorStep(MovementAction.STOP.name, Expression.SAD.name, SoundPreset.SOFT_HUM.name, 800)
                    ),
                    moodDelta = WireMoodDelta(-0.06, -0.04, 0.0, 0.0)
                )
            }

            rememberNameRegex.containsMatchIn(text) -> {
                val match = rememberNameRegex.find(text)!!
                val userName = match.groupValues[1].trim()
                val nodAction = chooseAction(MovementAction.NOD, caps, context.isArmed)
                WireBehaviorPlan(
                    sequence = listOf(
                        WireBehaviorStep(nodAction.name, Expression.HAPPY.name, SoundPreset.HAPPY_CHIRP.name, 900),
                        WireBehaviorStep(MovementAction.STOP.name, Expression.EXCITED.name, SoundPreset.CELEBRATION.name, 900)
                    ),
                    moodDelta = WireMoodDelta(0.14, 0.0, 0.10, -0.10),
                    memoryCandidate = WireMemoryCandidate(
                        type = MemoryType.SOCIAL.name,
                        text = "Owner's name is $userName",
                        sensitive = true
                    )
                )
            }

            rememberLikeRegex.containsMatchIn(text) -> {
                val match = rememberLikeRegex.find(text)!!
                val preference = match.groupValues[1].trim()
                val nodAction = chooseAction(MovementAction.NOD, caps, context.isArmed)
                WireBehaviorPlan(
                    sequence = listOf(
                        WireBehaviorStep(nodAction.name, Expression.CURIOUS.name, SoundPreset.QUESTION_CHIRP.name, 700),
                        WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.HAPPY_CHIRP.name, 800)
                    ),
                    moodDelta = WireMoodDelta(0.10, 0.0, 0.08, -0.08),
                    memoryCandidate = WireMemoryCandidate(
                        type = MemoryType.PREFERENCE.name,
                        text = "Owner likes $preference",
                        sensitive = false
                    )
                )
            }

            lower.contains("step forward") || lower.contains("come closer") || lower.contains("forward") -> {
                val forwardAction = chooseAction(MovementAction.FORWARD, caps, context.isArmed)
                WireBehaviorPlan(
                    sequence = listOf(
                        WireBehaviorStep(forwardAction.name, Expression.CURIOUS.name, SoundPreset.HAPPY_CHIRP.name, 400),
                        WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.NONE.name, 400)
                    ),
                    moodDelta = WireMoodDelta(0.06, -0.03, 0.06, -0.06)
                )
            }

            else -> {
                val act1 = chooseAction(MovementAction.LOOK_UP, caps, context.isArmed)
                val act2 = chooseAction(MovementAction.NOD, caps, context.isArmed)
                WireBehaviorPlan(
                    sequence = listOf(
                        WireBehaviorStep(act1.name, Expression.CURIOUS.name, SoundPreset.QUESTION_CHIRP.name, 800),
                        WireBehaviorStep(act2.name, Expression.HAPPY.name, SoundPreset.HAPPY_CHIRP.name, 900),
                        WireBehaviorStep(MovementAction.STOP.name, Expression.NEUTRAL.name, SoundPreset.SOFT_HUM.name, 500)
                    ),
                    moodDelta = WireMoodDelta(0.05, -0.02, 0.08, -0.05)
                )
            }
        }

        val rawJson = json.encodeToString(WireBehaviorPlan.serializer(), wirePlan)
        return when (val validated = PlanValidator.validateJson(rawJson, caps)) {
            is PlanValidationResult.Valid -> PlannerResult.Success(
                plannerName = name,
                rawJson = rawJson,
                plan = validated.plan,
                latencyMs = 15L
            )
            is PlanValidationResult.Invalid -> PlannerResult.RefusedOrInvalid(
                reason = validated.reason,
                rawSnippet = rawJson
            )
        }
    }

    private fun buildTeachRoutinePlan(
        rawTrigger: String,
        requestedActionText: String,
        caps: CapabilitySnapshot,
        isArmed: Boolean
    ): WireBehaviorPlan {
        val cleanTrigger = TriggerNormalizer.normalize(rawTrigger).ifEmpty { "trick" }
        val routineSteps = when {
            requestedActionText.contains("dance") -> {
                val primary = if (caps.enabledActions.contains(MovementAction.DANCE)) MovementAction.DANCE else MovementAction.NOD
                listOf(
                    WireBehaviorStep(primary.name, Expression.EXCITED.name, SoundPreset.CELEBRATION.name, 1800),
                    WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.HAPPY_CHIRP.name, 500)
                )
            }
            requestedActionText.contains("wiggle") -> {
                val primary = if (caps.enabledActions.contains(MovementAction.WIGGLE)) MovementAction.WIGGLE else MovementAction.NOD
                listOf(
                    WireBehaviorStep(primary.name, Expression.HAPPY.name, SoundPreset.SQUEAK.name, 1200),
                    WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.PURR.name, 500)
                )
            }
            requestedActionText.contains("nod") -> {
                listOf(
                    WireBehaviorStep(MovementAction.NOD.name, Expression.CURIOUS.name, SoundPreset.HAPPY_CHIRP.name, 1000),
                    WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.NONE.name, 400)
                )
            }
            else -> {
                val primary = if (caps.enabledActions.contains(MovementAction.WIGGLE)) MovementAction.WIGGLE else MovementAction.NOD
                listOf(
                    WireBehaviorStep(primary.name, Expression.EXCITED.name, SoundPreset.HAPPY_CHIRP.name, 1100),
                    WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.NONE.name, 400)
                )
            }
        }

        val ackAction = chooseAction(MovementAction.NOD, caps, isArmed)
        return WireBehaviorPlan(
            sequence = listOf(
                WireBehaviorStep(ackAction.name, Expression.CURIOUS.name, SoundPreset.QUESTION_CHIRP.name, 600),
                WireBehaviorStep(MovementAction.STOP.name, Expression.HAPPY.name, SoundPreset.HAPPY_CHIRP.name, 700)
            ),
            moodDelta = WireMoodDelta(0.10, -0.02, 0.12, -0.10),
            learnedRoutineCandidate = WireLearnedRoutineCandidate(
                trigger = cleanTrigger,
                steps = routineSteps
            )
        )
    }

    private fun chooseAction(
        preferred: MovementAction,
        caps: CapabilitySnapshot,
        isArmed: Boolean,
        fallback: MovementAction = MovementAction.STOP
    ): MovementAction {
        if (!isArmed) return MovementAction.STOP
        if (caps.enabledActions.contains(preferred)) return preferred
        if (caps.enabledActions.contains(fallback)) return fallback
        return MovementAction.STOP
    }
}
