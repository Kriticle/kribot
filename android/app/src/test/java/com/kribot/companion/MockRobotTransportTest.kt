package com.kribot.companion

import com.kribot.companion.domain.ArmingState
import com.kribot.companion.domain.ConnectionState
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.MoodDelta
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.ProtocolErrorCode
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.TimeProvider
import com.kribot.companion.domain.ValidatedBehaviorPlan
import com.kribot.companion.domain.ValidatedBehaviorStep
import com.kribot.companion.hardware.MockRobotTransport
import com.kribot.companion.hardware.TransportEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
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
class MockRobotTransportTest {

    private fun schedulerClock(scheduler: TestCoroutineScheduler) = object : TimeProvider {
        override fun epochMillis(): Long = 1_765_880_000_000L + scheduler.currentTime
        override fun monotonicMillis(): Long = 10_000L + scheduler.currentTime
        override fun localHourOfDay(): Int = 14
    }

    private fun forwardPlan(durationMs: Int = 300) = ValidatedBehaviorPlan(
        sequence = listOf(
            ValidatedBehaviorStep(MovementAction.FORWARD, Expression.EXCITED, SoundPreset.HAPPY_CHIRP, durationMs)
        ),
        moodDelta = MoodDelta()
    )

    private fun autoRespondReady(
        transport: MockRobotTransport,
        scope: kotlinx.coroutines.CoroutineScope,
        eventsOut: MutableList<TransportEvent>,
        delayReadyMs: Long = 0L
    ) = scope.launch {
        transport.events.collect { ev ->
            eventsOut.add(ev)
            if (ev is TransportEvent.StepPrepare) {
                if (delayReadyMs > 0L) {
                    scope.launch {
                        kotlinx.coroutines.delay(delayReadyMs)
                        transport.notifyStepReady(ev.sessionId, ev.planId, ev.stepIndex)
                    }
                } else {
                    transport.notifyStepReady(ev.sessionId, ev.planId, ev.stepIndex)
                }
            }
        }
    }

    @Test
    fun startsDisarmedAndRejectsMovementUntilExplicitArm() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = MockRobotTransport(schedulerClock(testScheduler), dispatcher)
        val events = mutableListOf<TransportEvent>()
        val job = autoRespondReady(transport, this, events)

        transport.connect()
        runCurrent()
        assertEquals(ConnectionState.CONNECTED, transport.connectionState.value)
        assertEquals(ArmingState.DISARMED, transport.armingState.value)

        val rejected = transport.submitPlan("p1", forwardPlan())
        assertFalse(rejected)
        runCurrent()
        assertTrue(events.any { it is TransportEvent.PlanAborted && it.code == ProtocolErrorCode.DISARMED })

        assertTrue(transport.arm())
        assertTrue(transport.submitPlan("p2", forwardPlan(250)))
        advanceTimeBy(500)
        runCurrent()
        assertTrue(events.any { it is TransportEvent.PlanDone && it.planId == "p2" })
        job.cancel()
    }

    @Test
    fun rejectsDuplicatePlanId() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = MockRobotTransport(schedulerClock(testScheduler), dispatcher)
        val events = mutableListOf<TransportEvent>()
        val job = autoRespondReady(transport, this, events)

        transport.connect()
        transport.arm()
        assertTrue(transport.submitPlan("dup1", forwardPlan(200)))
        advanceTimeBy(400)
        runCurrent()

        assertFalse(transport.submitPlan("dup1", forwardPlan(200)))
        runCurrent()
        assertTrue(events.any { it is TransportEvent.PlanAborted && it.code == ProtocolErrorCode.DUPLICATE_PLAN })
        job.cancel()
    }

    @Test
    fun obstacleDuringMovementLatchesFaultAndRequiresRearm() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = MockRobotTransport(schedulerClock(testScheduler), dispatcher)
        val events = mutableListOf<TransportEvent>()
        val job = autoRespondReady(transport, this, events)

        transport.connect()
        transport.arm()
        transport.submitPlan("p1", forwardPlan(400))
        advanceTimeBy(100)
        runCurrent()

        // Inject obstacle mid-movement
        transport.setSimulatedSensors(distanceCm = 12, cliffDetected = false, sensorValid = true)
        advanceTimeBy(100)
        runCurrent()

        assertEquals(ArmingState.FAULT_LATCHED, transport.armingState.value)
        assertTrue(events.any { it is TransportEvent.PlanAborted && it.code == ProtocolErrorCode.OBSTACLE })

        // Arming while obstacle persists must fail
        assertFalse(transport.arm())
        // Clear obstacle -> explicit arm succeeds
        transport.setSimulatedSensors(distanceCm = 90, cliffDetected = false, sensorValid = true)
        assertTrue(transport.arm())
        job.cancel()
    }

    @Test
    fun detectsCliffStaleSensorAckTimeoutDoneTimeoutAudioTimeoutAndDisconnect() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = MockRobotTransport(schedulerClock(testScheduler), dispatcher)
        val events = mutableListOf<TransportEvent>()
        val job = autoRespondReady(transport, this, events)

        transport.connect()
        // 1. Cliff
        transport.arm()
        transport.setSimulatedSensors(90, cliffDetected = true, sensorValid = true)
        transport.submitPlan("p_cliff", forwardPlan(200))
        advanceTimeBy(100); runCurrent()
        assertTrue(events.any { it is TransportEvent.PlanAborted && it.planId == "p_cliff" && it.code == ProtocolErrorCode.CLIFF })

        // 2. Stale sensor
        transport.setSimulatedSensors(90, cliffDetected = false, sensorValid = true, freezeTimestamp = false)
        transport.arm()
        transport.setSimulatedSensors(90, cliffDetected = false, sensorValid = true, freezeTimestamp = true)
        advanceTimeBy(200); runCurrent()
        transport.submitPlan("p_stale", forwardPlan(200))
        advanceTimeBy(100); runCurrent()
        assertTrue(events.any { it is TransportEvent.PlanAborted && it.planId == "p_stale" && it.code == ProtocolErrorCode.SENSOR_STALE })

        // 3. Missing ACK
        transport.setSimulatedSensors(90, cliffDetected = false, sensorValid = true)
        transport.arm()
        transport.injectDropNextAck()
        transport.submitPlan("p_ack", forwardPlan(200))
        advanceTimeBy(350); runCurrent()
        assertTrue(events.any { it is TransportEvent.PlanAborted && it.planId == "p_ack" && it.code == ProtocolErrorCode.ACK_TIMEOUT })

        // 4. Missing DONE
        transport.arm()
        transport.injectDropNextDone()
        transport.submitPlan("p_done", forwardPlan(200))
        advanceTimeBy(700); runCurrent()
        assertTrue(events.any { it is TransportEvent.PlanAborted && it.planId == "p_done" && it.code == ProtocolErrorCode.DONE_TIMEOUT })

        // 5. Disconnect resets disarmed
        transport.arm()
        transport.injectDisconnect()
        runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, transport.connectionState.value)
        assertEquals(ArmingState.DISARMED, transport.armingState.value)
        job.cancel()
    }

    @Test
    fun audioReadyTimeoutAbortsBeforeMovementStarts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = MockRobotTransport(schedulerClock(testScheduler), dispatcher)
        val events = mutableListOf<TransportEvent>()
        val job = autoRespondReady(transport, this, events, delayReadyMs = 800L)
        runCurrent()

        transport.connect()
        transport.arm()
        transport.submitPlan("p_audio_to", forwardPlan(200))
        advanceTimeBy(600); runCurrent()

        assertTrue(events.any { it is TransportEvent.PlanAborted && it.code == ProtocolErrorCode.AUDIO_READY_TIMEOUT })
        assertFalse(events.any { it is TransportEvent.StepStarted })
        job.cancel()
    }
}
