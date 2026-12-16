package com.kribot.companion.hardware

import com.kribot.companion.domain.ArmingState
import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.ConnectionState
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.ProtocolErrorCode
import com.kribot.companion.domain.SensorSnapshot
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.TransportMode
import com.kribot.companion.domain.ValidatedBehaviorPlan
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

sealed interface TransportEvent {
    data class Connected(val sessionId: String, val capabilities: CapabilitySnapshot) : TransportEvent
    data class Disconnected(val reason: String) : TransportEvent
    data class ArmingChanged(val armingState: ArmingState, val reason: String) : TransportEvent
    data class PlanAccepted(val sessionId: String, val planId: String) : TransportEvent
    data class StepPrepare(
        val sessionId: String,
        val planId: String,
        val stepIndex: Int,
        val sound: SoundPreset,
        val durationMs: Int
    ) : TransportEvent

    data class StepStarted(
        val sessionId: String,
        val planId: String,
        val stepIndex: Int,
        val action: MovementAction,
        val expression: Expression,
        val sound: SoundPreset,
        val durationMs: Int
    ) : TransportEvent

    data class StepDone(val sessionId: String, val planId: String, val stepIndex: Int) : TransportEvent
    data class PlanDone(val sessionId: String, val planId: String) : TransportEvent
    data class PlanAborted(
        val sessionId: String,
        val planId: String?,
        val code: ProtocolErrorCode,
        val reason: String
    ) : TransportEvent

    data class TransportError(
        val code: ProtocolErrorCode,
        val message: String
    ) : TransportEvent
}

interface RobotTransport {
    val mode: TransportMode
    val connectionState: StateFlow<ConnectionState>
    val armingState: StateFlow<ArmingState>
    val capabilities: StateFlow<CapabilitySnapshot>
    val sensors: StateFlow<SensorSnapshot>
    val events: SharedFlow<TransportEvent>
    val currentSessionId: String

    suspend fun connect()
    suspend fun disconnect(reason: String = "USER_DISCONNECT")
    suspend fun arm(): Boolean
    suspend fun disarm(reason: String = "USER_DISARM")
    suspend fun submitPlan(planId: String, plan: ValidatedBehaviorPlan): Boolean
    suspend fun notifyStepReady(sessionId: String, planId: String, stepIndex: Int)
    suspend fun sendUrgentStop(reason: String = "USER_STOP")
}
