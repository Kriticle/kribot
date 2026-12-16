package com.kribot.companion.hardware

import com.kribot.companion.domain.ArmingState
import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.ConnectionState
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.ProtocolConstants
import com.kribot.companion.domain.ProtocolErrorCode
import com.kribot.companion.domain.SensorSnapshot
import com.kribot.companion.domain.TimeProvider
import com.kribot.companion.domain.TransportMode
import com.kribot.companion.domain.ValidatedBehaviorPlan
import com.kribot.companion.domain.ValidatedBehaviorStep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

enum class MockCoordinatorState {
    DISCONNECTED,
    DISARMED,
    IDLE,
    PREPARING_STEP,
    WAIT_ARDUINO_ACK,
    RUNNING_STEP,
    STEP_COMPLETE,
    FAULT
}

class MockRobotTransport(
    private val clock: TimeProvider,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ackDelayMs: Long = 15L
) : RobotTransport {

    override val mode: TransportMode = TransportMode.MOCK

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _armingState = MutableStateFlow(ArmingState.DISARMED)
    override val armingState: StateFlow<ArmingState> = _armingState.asStateFlow()

    private val _capabilities = MutableStateFlow(CapabilitySnapshot.mockDefault())
    override val capabilities: StateFlow<CapabilitySnapshot> = _capabilities.asStateFlow()

    private val _sensors = MutableStateFlow(
        SensorSnapshot(distanceCm = 85, cliffDetected = false, sensorValid = true, timestampMs = clock.monotonicMillis())
    )
    override val sensors: StateFlow<SensorSnapshot> = _sensors.asStateFlow()

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private var sessionCounter = 0
    override var currentSessionId: String = "mock-s0"
        private set

    var coordinatorState: MockCoordinatorState = MockCoordinatorState.DISCONNECTED
        private set

    private val seenPlanIds = mutableSetOf<String>()
    private var activePlanJob: Job? = null
    private var activePlanId: String? = null
    private var pendingReadyDeferred: CompletableDeferred<Unit>? = null
    private var expectedReadyStepIndex: Int = -1

    // Fault injection toggles for M4 verification & dashboard controls
    private var dropNextAck = false
    private var dropNextDone = false
    private var sensorFrozen = false

    override suspend fun connect() {
        if (_connectionState.value == ConnectionState.CONNECTED) return
        sessionCounter++
        currentSessionId = "mock-s$sessionCounter"
        seenPlanIds.clear()
        _connectionState.value = ConnectionState.CONNECTED
        _armingState.value = ArmingState.DISARMED
        coordinatorState = MockCoordinatorState.DISARMED
        refreshSensorTimestamp()
        _capabilities.value = CapabilitySnapshot.mockDefault()
        _events.emit(TransportEvent.Connected(currentSessionId, _capabilities.value))
        _events.emit(TransportEvent.ArmingChanged(ArmingState.DISARMED, "Connected disarmed by default"))
    }

    override suspend fun disconnect(reason: String) {
        cancelActivePlanInternal(ProtocolErrorCode.BLE_DISCONNECTED, reason, latchFault = false)
        _armingState.value = ArmingState.DISARMED
        _connectionState.value = ConnectionState.DISCONNECTED
        coordinatorState = MockCoordinatorState.DISCONNECTED
        _events.emit(TransportEvent.Disconnected(reason))
    }

    override suspend fun arm(): Boolean {
        if (_connectionState.value != ConnectionState.CONNECTED) {
            _events.emit(TransportEvent.TransportError(ProtocolErrorCode.BLE_DISCONNECTED, "Cannot arm while disconnected"))
            return false
        }
        refreshSensorTimestampIfNotFrozen()
        val sensorFault = checkSensorsForWheels(_sensors.value)
        if (sensorFault != null) {
            _armingState.value = ArmingState.FAULT_LATCHED
            coordinatorState = MockCoordinatorState.FAULT
            _events.emit(TransportEvent.TransportError(sensorFault.first, "Arm rejected: ${sensorFault.second}"))
            _events.emit(TransportEvent.ArmingChanged(ArmingState.FAULT_LATCHED, sensorFault.second))
            return false
        }
        _armingState.value = ArmingState.ARMED
        coordinatorState = MockCoordinatorState.IDLE
        _events.emit(TransportEvent.ArmingChanged(ArmingState.ARMED, "Mock actuators armed"))
        return true
    }

    override suspend fun disarm(reason: String) {
        cancelActivePlanInternal(ProtocolErrorCode.USER_STOP, reason, latchFault = false)
        _armingState.value = ArmingState.DISARMED
        coordinatorState = if (_connectionState.value == ConnectionState.CONNECTED) {
            MockCoordinatorState.DISARMED
        } else {
            MockCoordinatorState.DISCONNECTED
        }
        _events.emit(TransportEvent.ArmingChanged(ArmingState.DISARMED, reason))
    }

    override suspend fun submitPlan(planId: String, plan: ValidatedBehaviorPlan): Boolean {
        if (_connectionState.value != ConnectionState.CONNECTED) {
            _events.emit(
                TransportEvent.PlanAborted(currentSessionId, planId, ProtocolErrorCode.BLE_DISCONNECTED, "Mock disconnected")
            )
            return false
        }
        if (activePlanJob?.isActive == true) {
            _events.emit(
                TransportEvent.PlanAborted(currentSessionId, planId, ProtocolErrorCode.BUSY, "Another plan is active ($activePlanId)")
            )
            return false
        }
        if (!seenPlanIds.add(planId)) {
            _events.emit(
                TransportEvent.PlanAborted(currentSessionId, planId, ProtocolErrorCode.DUPLICATE_PLAN, "Duplicate plan ID '$planId'")
            )
            return false
        }

        val requiresActuator = plan.sequence.any { it.action != MovementAction.STOP }
        if (requiresActuator && _armingState.value != ArmingState.ARMED) {
            _events.emit(
                TransportEvent.PlanAborted(
                    currentSessionId,
                    planId,
                    ProtocolErrorCode.DISARMED,
                    "Movement plan rejected while ${_armingState.value.name}"
                )
            )
            return false
        }

        val sessionAtSubmit = currentSessionId
        activePlanId = planId
        _events.emit(TransportEvent.PlanAccepted(sessionAtSubmit, planId))

        activePlanJob = scope.launch {
            runPlanFsm(sessionAtSubmit, planId, plan)
        }
        return true
    }

    override suspend fun notifyStepReady(sessionId: String, planId: String, stepIndex: Int) {
        if (sessionId != currentSessionId || planId != activePlanId || stepIndex != expectedReadyStepIndex) {
            return
        }
        pendingReadyDeferred?.complete(Unit)
    }

    override suspend fun sendUrgentStop(reason: String) {
        cancelActivePlanInternal(ProtocolErrorCode.USER_STOP, reason, latchFault = false)
        if (_armingState.value == ArmingState.ARMED) {
            _armingState.value = ArmingState.DISARMED
            _events.emit(TransportEvent.ArmingChanged(ArmingState.DISARMED, "Disarmed on urgent STOP ($reason)"))
        }
        if (_connectionState.value == ConnectionState.CONNECTED) {
            coordinatorState = MockCoordinatorState.DISARMED
        }
    }

    fun setSimulatedSensors(distanceCm: Int, cliffDetected: Boolean, sensorValid: Boolean, freezeTimestamp: Boolean = false) {
        sensorFrozen = freezeTimestamp
        val ts = if (freezeTimestamp) _sensors.value.timestampMs else clock.monotonicMillis()
        _sensors.value = SensorSnapshot(
            distanceCm = distanceCm.coerceIn(-1, 500),
            cliffDetected = cliffDetected,
            sensorValid = sensorValid,
            timestampMs = ts
        )
    }

    fun refreshSensorTimestamp() {
        sensorFrozen = false
        _sensors.value = _sensors.value.copy(timestampMs = clock.monotonicMillis())
    }

    fun injectDropNextAck() {
        dropNextAck = true
    }

    fun injectDropNextDone() {
        dropNextDone = true
    }

    suspend fun injectDisconnect() {
        disconnect("SIMULATED_BLE_DISCONNECT")
    }

    private suspend fun runPlanFsm(
        sessionId: String,
        planId: String,
        plan: ValidatedBehaviorPlan
    ) {
        try {
            for ((index, step) in plan.sequence.withIndex()) {
                if (!isSessionStillActive(sessionId, planId)) return

                // 1. STEP_PREPARE -> await STEP_READY (500 ms)
                coordinatorState = MockCoordinatorState.PREPARING_STEP
                val readyDeferred = CompletableDeferred<Unit>()
                pendingReadyDeferred = readyDeferred
                expectedReadyStepIndex = index
                _events.emit(
                    TransportEvent.StepPrepare(
                        sessionId = sessionId,
                        planId = planId,
                        stepIndex = index,
                        sound = step.sound,
                        durationMs = step.durationMs
                    )
                )

                val readyResult = withTimeoutOrNull(ProtocolConstants.AUDIO_READY_TIMEOUT_MS) {
                    readyDeferred.await()
                }
                pendingReadyDeferred = null
                expectedReadyStepIndex = -1
                if (readyResult == null) {
                    abortWithFault(sessionId, planId, ProtocolErrorCode.AUDIO_READY_TIMEOUT, "Phone audio prepare timeout at step $index", latchFault = false)
                    return
                }

                // 2. Check safety before sending ACTION,duration_ms to simulated Arduino
                refreshSensorTimestampIfNotFrozen()
                val preCheckError = checkStepSafety(step)
                if (preCheckError != null) {
                    abortWithFault(sessionId, planId, preCheckError.first, preCheckError.second, latchFault = true)
                    return
                }

                // 3. WAIT_ARDUINO_ACK (250 ms)
                coordinatorState = MockCoordinatorState.WAIT_ARDUINO_ACK
                if (dropNextAck) {
                    dropNextAck = false
                    delay(ProtocolConstants.ARDUINO_ACK_TIMEOUT_MS + 10L)
                    abortWithFault(sessionId, planId, ProtocolErrorCode.ACK_TIMEOUT, "Simulated Arduino ACK timeout at step $index", latchFault = true)
                    return
                }
                delay(ackDelayMs.coerceAtMost(ProtocolConstants.ARDUINO_ACK_TIMEOUT_MS - 1))

                // 4. RUNNING_STEP
                coordinatorState = MockCoordinatorState.RUNNING_STEP
                _events.emit(
                    TransportEvent.StepStarted(
                        sessionId = sessionId,
                        planId = planId,
                        stepIndex = index,
                        action = step.action,
                        expression = step.expression,
                        sound = step.sound,
                        durationMs = step.durationMs
                    )
                )

                val stepElapsedOk = runMonitoredStepDuration(sessionId, planId, step)
                if (!stepElapsedOk) return

                // 5. Wait for Arduino DONE (or simulate missing DONE timeout)
                if (dropNextDone) {
                    dropNextDone = false
                    delay(ProtocolConstants.ARDUINO_DONE_GRACE_MS + 10L)
                    abortWithFault(sessionId, planId, ProtocolErrorCode.DONE_TIMEOUT, "Simulated Arduino DONE timeout at step $index", latchFault = true)
                    return
                }

                coordinatorState = MockCoordinatorState.STEP_COMPLETE
                _events.emit(TransportEvent.StepDone(sessionId, planId, index))
            }

            if (isSessionStillActive(sessionId, planId)) {
                activePlanId = null
                coordinatorState = if (_armingState.value == ArmingState.ARMED) {
                    MockCoordinatorState.IDLE
                } else {
                    MockCoordinatorState.DISARMED
                }
                _events.emit(TransportEvent.PlanDone(sessionId, planId))
            }
        } catch (_: CancellationException) {
            // Cancelled cleanly by urgent stop or disconnect
        }
    }

    private suspend fun runMonitoredStepDuration(
        sessionId: String,
        planId: String,
        step: ValidatedBehaviorStep
    ): Boolean {
        val totalMs = step.durationMs.toLong()
        if (totalMs <= 0L) return true
        val startMono = clock.monotonicMillis()
        val pollMs = 30L
        while (true) {
            if (!isSessionStillActive(sessionId, planId)) return false
            refreshSensorTimestampIfNotFrozen()
            val fault = checkStepSafety(step)
            if (fault != null) {
                abortWithFault(sessionId, planId, fault.first, fault.second, latchFault = true)
                return false
            }
            val elapsed = clock.monotonicMillis() - startMono
            if (elapsed >= totalMs) {
                return true
            }
            delay(minOf(pollMs, totalMs - elapsed).coerceAtLeast(1L))
        }
    }

    private fun checkStepSafety(step: ValidatedBehaviorStep): Pair<ProtocolErrorCode, String>? {
        if (step.action == MovementAction.STOP) return null
        if (_armingState.value != ArmingState.ARMED) {
            return ProtocolErrorCode.DISARMED to "Actuators disarmed"
        }
        if (step.action.usesWheels) {
            return checkSensorsForWheels(_sensors.value)
        }
        return null
    }

    private fun checkSensorsForWheels(snapshot: SensorSnapshot): Pair<ProtocolErrorCode, String>? {
        if (!snapshot.sensorValid || snapshot.distanceCm < 0) {
            return ProtocolErrorCode.SENSOR_INVALID to "Sensor reading invalid"
        }
        val age = clock.monotonicMillis() - snapshot.timestampMs
        if (age > ProtocolConstants.SENSOR_FRESHNESS_LIMIT_MS) {
            return ProtocolErrorCode.SENSOR_STALE to "Sensor data stale (${age}ms > ${ProtocolConstants.SENSOR_FRESHNESS_LIMIT_MS}ms)"
        }
        if (snapshot.cliffDetected) {
            return ProtocolErrorCode.CLIFF to "Downward cliff sensor triggered"
        }
        if (snapshot.distanceCm <= ProtocolConstants.DEFAULT_OBSTACLE_THRESHOLD_CM) {
            return ProtocolErrorCode.OBSTACLE to "Obstacle at ${snapshot.distanceCm}cm (<= ${ProtocolConstants.DEFAULT_OBSTACLE_THRESHOLD_CM}cm)"
        }
        return null
    }

    private fun refreshSensorTimestampIfNotFrozen() {
        if (!sensorFrozen) {
            _sensors.value = _sensors.value.copy(timestampMs = clock.monotonicMillis())
        }
    }

    private fun isSessionStillActive(sessionId: String, planId: String): Boolean =
        _connectionState.value == ConnectionState.CONNECTED &&
            currentSessionId == sessionId &&
            activePlanId == planId

    private suspend fun abortWithFault(
        sessionId: String,
        planId: String,
        code: ProtocolErrorCode,
        reason: String,
        latchFault: Boolean
    ) {
        activePlanId = null
        pendingReadyDeferred?.cancel()
        pendingReadyDeferred = null
        expectedReadyStepIndex = -1
        if (latchFault) {
            _armingState.value = ArmingState.FAULT_LATCHED
            coordinatorState = MockCoordinatorState.FAULT
            _events.emit(TransportEvent.ArmingChanged(ArmingState.FAULT_LATCHED, reason))
        } else {
            coordinatorState = if (_armingState.value == ArmingState.ARMED) {
                MockCoordinatorState.IDLE
            } else {
                MockCoordinatorState.DISARMED
            }
        }
        _events.emit(TransportEvent.PlanAborted(sessionId, planId, code, reason))
    }

    private suspend fun cancelActivePlanInternal(
        code: ProtocolErrorCode,
        reason: String,
        latchFault: Boolean
    ) {
        val cancelledId = activePlanId
        activePlanId = null
        pendingReadyDeferred?.cancel()
        pendingReadyDeferred = null
        expectedReadyStepIndex = -1
        activePlanJob?.cancel()
        activePlanJob = null
        if (cancelledId != null) {
            if (latchFault) {
                _armingState.value = ArmingState.FAULT_LATCHED
                coordinatorState = MockCoordinatorState.FAULT
            }
            _events.emit(TransportEvent.PlanAborted(currentSessionId, cancelledId, code, reason))
        }
    }
}
