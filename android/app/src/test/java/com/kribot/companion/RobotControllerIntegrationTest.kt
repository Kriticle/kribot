package com.kribot.companion

import com.kribot.companion.audio.NoOpSoundPlayer
import com.kribot.companion.behavior.RobotController
import com.kribot.companion.brain.BehaviorPlanner
import com.kribot.companion.brain.FakeBehaviorPlanner
import com.kribot.companion.brain.InMemoryApiKeyStore
import com.kribot.companion.brain.PlannerContext
import com.kribot.companion.brain.PlannerResult
import com.kribot.companion.brain.QuotaTracker
import com.kribot.companion.domain.ArmingState
import com.kribot.companion.domain.ConnectionState
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.InteractionState
import com.kribot.companion.domain.MoodDelta
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.PendingApproval
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.TimeProvider
import com.kribot.companion.domain.ValidatedBehaviorPlan
import com.kribot.companion.domain.ValidatedBehaviorStep
import com.kribot.companion.hardware.MockRobotTransport
import com.kribot.companion.memory.InMemoryRobotRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RobotControllerIntegrationTest {

    private fun schedulerClock(scheduler: TestCoroutineScheduler) = object : TimeProvider {
        override fun epochMillis(): Long = 1_765_880_000_000L + scheduler.currentTime
        override fun monotonicMillis(): Long = 10_000L + scheduler.currentTime
        override fun localHourOfDay(): Int = 14
    }

    private fun createHarness(
        scheduler: TestCoroutineScheduler,
        livePlanner: BehaviorPlanner? = null,
        fakePlanner: BehaviorPlanner = FakeBehaviorPlanner()
    ): Triple<RobotController, MockRobotTransport, NoOpSoundPlayer> {
        val dispatcher = StandardTestDispatcher(scheduler)
        val clock = schedulerClock(scheduler)
        val repo = InMemoryRobotRepository()
        val transport = MockRobotTransport(clock, dispatcher)
        val sound = NoOpSoundPlayer()
        val keyStore = InMemoryApiKeyStore(if (livePlanner != null) "gsk_test" else null)
        val quota = QuotaTracker(clock, repo)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        val controller = RobotController(
            scope = scope,
            clock = clock,
            repository = repo,
            mockTransport = transport,
            bleTransport = null,
            soundPlayer = sound,
            keyStore = keyStore,
            quotaTracker = quota,
            livePlannerFactory = { livePlanner ?: fakePlanner },
            fakePlanner = fakePlanner,
            enableIdleLoop = false
        )
        return Triple(controller, transport, sound)
    }

    @Test
    fun demoFlowActLikeACatFetchWaterAndTeachPotatoRoutine() = runTest {
        val (controller, _, sound) = createHarness(testScheduler)
        runCurrent()
        assertEquals(ConnectionState.CONNECTED, controller.uiState.value.connectionState)
        assertEquals(ArmingState.DISARMED, controller.uiState.value.armingState)

        // Arm mock mode so expressive movements execute virtually
        controller.arm()
        runCurrent()
        assertEquals(ArmingState.ARMED, controller.uiState.value.armingState)

        // 1. "act like a cat"
        controller.submitUserInput("act like a cat")
        advanceTimeBy(3600)
        runCurrent()
        assertTrue(sound.playedPresets.contains(SoundPreset.PURR))
        assertTrue(controller.uiState.value.lastPlanJson.contains("WIGGLE"))

        // 2. "fetch water" -> stationary refusal
        controller.submitUserInput("fetch water")
        advanceTimeBy(2200)
        runCurrent()
        assertTrue(sound.playedPresets.contains(SoundPreset.REFUSAL_CHIRP))

        // 3. Teach "when I say potato, dance" -> requires explicit approval before active
        controller.submitUserInput("when I say potato, dance")
        advanceTimeBy(1800)
        runCurrent()
        val pending = controller.uiState.value.pendingApprovals
        assertEquals(1, pending.size)
        val routineApproval = pending.single() as PendingApproval.RoutineApproval
        assertEquals("potato", routineApproval.routine.normalizedTrigger)

        controller.approveRoutine(routineApproval.id)
        runCurrent()
        assertEquals(1, controller.uiState.value.approvedRoutines.size)

        // Replay exact trigger locally
        sound.playedPresets.clear()
        controller.submitUserInput("Potato!!")
        advanceTimeBy(2800)
        runCurrent()
        assertTrue(sound.playedPresets.contains(SoundPreset.CELEBRATION))
    }

    @Test
    fun emergencyStopDuringInferenceDiscardsLatePlannerResponse() = runTest {
        val slowPlanner = object : BehaviorPlanner {
            override val name: String = "SlowPlanner"
            override suspend fun plan(context: PlannerContext): PlannerResult {
                delay(2_000L)
                return PlannerResult.Success(
                    plannerName = name,
                    rawJson = "{}",
                    plan = ValidatedBehaviorPlan(
                        sequence = listOf(ValidatedBehaviorStep(MovementAction.FORWARD, Expression.EXCITED, SoundPreset.CELEBRATION, 400)),
                        moodDelta = MoodDelta()
                    ),
                    latencyMs = 2_000L
                )
            }
        }
        val (controller, _, sound) = createHarness(testScheduler, livePlanner = slowPlanner)
        runCurrent()
        controller.updateSettings { it.copy(useLiveGroq = true) }
        controller.arm()
        runCurrent()

        controller.submitUserInput("run forward")
        advanceTimeBy(200)
        runCurrent()
        assertEquals(InteractionState.THINKING, controller.uiState.value.interactionState)

        // User hits STOP while planner request is still in-flight
        controller.emergencyStop("USER_BUTTON")
        runCurrent()
        assertEquals(ArmingState.DISARMED, controller.uiState.value.armingState)
        assertEquals(InteractionState.IDLE, controller.uiState.value.interactionState)

        // Even after slow planner finishes, late response MUST be discarded and never move or play sound
        advanceTimeBy(3_000L)
        runCurrent()
        assertFalse(sound.playedPresets.contains(SoundPreset.CELEBRATION))
        assertEquals(MovementAction.STOP, controller.uiState.value.currentAction)
    }

    @Test
    fun offlineOr429FallsBackCleanlyToStationaryBehavior() = runTest {
        val failingPlanner = object : BehaviorPlanner {
            override val name: String = "FailingLive"
            override suspend fun plan(context: PlannerContext): PlannerResult =
                PlannerResult.RateLimited(30_000L, "HTTP 429")
        }
        val (controller, _, sound) = createHarness(testScheduler, livePlanner = failingPlanner)
        runCurrent()
        controller.updateSettings { it.copy(useLiveGroq = true) }
        runCurrent()

        controller.submitUserInput("tell me a story")
        advanceTimeBy(1500)
        runCurrent()

        assertTrue(controller.uiState.value.lastPlannerSource.contains("RATE_LIMIT"))
        assertTrue(sound.playedPresets.contains(SoundPreset.SOFT_HUM))
        assertEquals(MovementAction.STOP, controller.uiState.value.currentAction)
    }

    @Test
    fun savingGroqKeyAutomaticallyEnablesLivePlannerAndClearingDisablesIt() = runTest {
        var liveCalls = 0
        val countingLivePlanner = object : BehaviorPlanner {
            override val name: String = "CountingLiveGroq"
            override suspend fun plan(context: PlannerContext): PlannerResult {
                liveCalls++
                return PlannerResult.Success(
                    plannerName = name,
                    rawJson = "{}",
                    plan = ValidatedBehaviorPlan(
                        sequence = listOf(ValidatedBehaviorStep(MovementAction.STOP, Expression.HAPPY, SoundPreset.HAPPY_CHIRP, 500)),
                        moodDelta = MoodDelta()
                    ),
                    latencyMs = 10L
                )
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = schedulerClock(testScheduler)
        val repo = InMemoryRobotRepository()
        val transport = MockRobotTransport(clock, dispatcher)
        val sound = NoOpSoundPlayer()
        val keyStore = InMemoryApiKeyStore(null)
        val quota = QuotaTracker(clock, repo)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        val controller = RobotController(
            scope = scope,
            clock = clock,
            repository = repo,
            mockTransport = transport,
            bleTransport = null,
            soundPlayer = sound,
            keyStore = keyStore,
            quotaTracker = quota,
            livePlannerFactory = { countingLivePlanner },
            enableIdleLoop = false
        )
        runCurrent()
        assertFalse(controller.uiState.value.settings.useLiveGroq)

        controller.saveGroqApiKey("gsk_live_test_12345678")
        runCurrent()
        assertTrue(controller.uiState.value.settings.groqKeyConfigured)
        assertTrue(controller.uiState.value.settings.useLiveGroq)

        controller.submitUserInput("do something creative")
        advanceTimeBy(800)
        runCurrent()
        assertEquals(1, liveCalls)
        assertTrue(controller.uiState.value.lastPlannerSource.contains("CountingLiveGroq"))

        controller.clearGroqApiKey()
        runCurrent()
        assertFalse(controller.uiState.value.settings.groqKeyConfigured)
        assertFalse(controller.uiState.value.settings.useLiveGroq)
    }
}
