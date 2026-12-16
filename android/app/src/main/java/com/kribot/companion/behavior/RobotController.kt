package com.kribot.companion.behavior

import com.kribot.companion.audio.SoundPlayer
import com.kribot.companion.brain.ApiKeyStore
import com.kribot.companion.brain.BehaviorPlanner
import com.kribot.companion.brain.FakeBehaviorPlanner
import com.kribot.companion.brain.GroqBehaviorPlanner
import com.kribot.companion.brain.PlannerContext
import com.kribot.companion.brain.PlannerResult
import com.kribot.companion.brain.QuotaTracker
import com.kribot.companion.domain.ArmingState
import com.kribot.companion.domain.BleDeviceSummary
import com.kribot.companion.domain.ConnectionState
import com.kribot.companion.domain.DebugLogEntry
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.InteractionState
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.ProtocolErrorCode
import com.kribot.companion.domain.RobotSettings
import com.kribot.companion.domain.RobotUiState
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.TimeProvider
import com.kribot.companion.domain.TransportMode
import com.kribot.companion.domain.ValidatedBehaviorPlan
import com.kribot.companion.domain.ValidatedBehaviorStep
import com.kribot.companion.hardware.BleRobotTransport
import com.kribot.companion.hardware.MockRobotTransport
import com.kribot.companion.hardware.RobotTransport
import com.kribot.companion.hardware.TransportEvent
import com.kribot.companion.memory.RobotRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class RobotController(
    private val scope: CoroutineScope,
    private val clock: TimeProvider,
    private val repository: RobotRepository,
    private val mockTransport: MockRobotTransport,
    private val bleTransport: BleRobotTransport?,
    private val soundPlayer: SoundPlayer,
    private val keyStore: ApiKeyStore,
    private val quotaTracker: QuotaTracker,
    private val livePlannerFactory: () -> BehaviorPlanner,
    private val fakePlanner: BehaviorPlanner = FakeBehaviorPlanner(),
    private val localEngine: LocalBehaviorEngine = LocalBehaviorEngine(),
    enableIdleLoop: Boolean = true
) {
    private sealed interface Action {
        data object Initialize : Action
        data class SubmitText(val text: String) : Action
        data class EmergencyStop(val reason: String) : Action
        data object Arm : Action
        data class Disarm(val reason: String) : Action
        data class SwitchTransportMode(val mode: TransportMode) : Action
        data class TriggerManualAction(val action: MovementAction, val durationMs: Int) : Action
        data class PreviewExpression(val expression: Expression) : Action
        data class PreviewSound(val sound: SoundPreset) : Action
        data class UpdateSimulatedSensors(val distanceCm: Int, val cliff: Boolean, val valid: Boolean) : Action
        data class OnTransportEvent(val event: TransportEvent) : Action
        data class UpdateSettings(val transform: (RobotSettings) -> RobotSettings) : Action
        data class SaveApiKey(val key: String) : Action
        data object ClearApiKey : Action
        data class ApproveMemory(val id: Long) : Action
        data class RejectMemory(val id: Long) : Action
        data class DeleteMemory(val id: Long) : Action
        data object ClearAllMemories : Action
        data class ApproveRoutine(val id: Long) : Action
        data class RejectRoutine(val id: Long) : Action
        data class ToggleRoutineEnabled(val id: Long, val enabled: Boolean) : Action
        data class DeleteRoutine(val id: Long) : Action
        data class PlannerCompleted(val token: Long, val transcript: String, val result: PlannerResult) : Action
        data object IdleTick : Action
    }

    private val actionChannel = Channel<Action>(Channel.UNLIMITED)
    private val _uiState = MutableStateFlow(
        RobotUiState(
            settings = RobotSettings(
                useLiveGroq = keyStore.hasKey(),
                groqKeyConfigured = keyStore.hasKey(),
                groqKeyHint = keyStore.maskedHint()
            )
        )
    )
    val uiState: StateFlow<RobotUiState> = _uiState.asStateFlow()

    private var activeTransport: RobotTransport = mockTransport
    private var transportCollectorJobs = mutableListOf<Job>()
    private var plannerJob: Job? = null
    private var generationToken = 0L
    private var planCounter = 0L
    private var isSleeping = false
    private var lastAutonomousMs = 0L

    init {
        scope.launch {
            for (action in actionChannel) {
                processAction(action)
            }
        }
        observeRepository()
        observeAudioState()
        actionChannel.trySend(Action.Initialize)
        if (enableIdleLoop) {
            startIdleLoop()
        }
    }

    fun submitUserInput(text: String) {
        actionChannel.trySend(Action.SubmitText(text))
    }

    fun emergencyStop(reason: String = "USER_STOP") {
        // Cancel audio and increment generation token immediately on caller thread as well
        soundPlayer.cancelAll()
        actionChannel.trySend(Action.EmergencyStop(reason))
    }

    fun arm() {
        actionChannel.trySend(Action.Arm)
    }

    fun disarm(reason: String = "USER_DISARM") {
        actionChannel.trySend(Action.Disarm(reason))
    }

    fun switchTransportMode(mode: TransportMode) {
        actionChannel.trySend(Action.SwitchTransportMode(mode))
    }

    fun triggerManualAction(action: MovementAction, durationMs: Int? = null) {
        val defaultMs = when (action) {
            MovementAction.STOP -> 600
            MovementAction.FORWARD, MovementAction.BACKWARD, MovementAction.TURN_LEFT, MovementAction.TURN_RIGHT -> 350
            MovementAction.RESET_HEAD -> 500
            else -> 900
        }.coerceIn(action.minMs, action.maxMs)
        actionChannel.trySend(Action.TriggerManualAction(action, durationMs ?: defaultMs))
    }

    fun previewExpression(expression: Expression) {
        actionChannel.trySend(Action.PreviewExpression(expression))
    }

    fun previewSound(sound: SoundPreset) {
        actionChannel.trySend(Action.PreviewSound(sound))
    }

    fun updateSimulatedSensors(distanceCm: Int, cliff: Boolean, valid: Boolean) {
        actionChannel.trySend(Action.UpdateSimulatedSensors(distanceCm, cliff, valid))
    }

    fun injectDropNextAck() {
        mockTransport.injectDropNextAck()
        appendLog("FAULT_INJECT", "Next simulated Arduino ACK will be dropped")
    }

    fun injectDropNextDone() {
        mockTransport.injectDropNextDone()
        appendLog("FAULT_INJECT", "Next simulated Arduino DONE will be dropped")
    }

    fun injectSimulatedDisconnect() {
        scope.launch {
            mockTransport.injectDisconnect()
        }
    }

    fun reconnectCurrentTransport() {
        scope.launch {
            activeTransport.connect()
        }
    }

    fun startBleScan() {
        bleTransport?.startScan()
    }

    fun stopBleScan() {
        bleTransport?.stopScan()
    }

    fun selectBleDevice(address: String) {
        bleTransport?.selectDevice(address)
        _uiState.update { it.copy(selectedBleAddress = address) }
    }

    fun updateSettings(transform: (RobotSettings) -> RobotSettings) {
        actionChannel.trySend(Action.UpdateSettings(transform))
    }

    fun saveGroqApiKey(rawKey: String) {
        actionChannel.trySend(Action.SaveApiKey(rawKey))
    }

    fun clearGroqApiKey() {
        actionChannel.trySend(Action.ClearApiKey)
    }

    suspend fun testGroqConnection(keyOverride: String? = null): Result<String> {
        val planner = livePlannerFactory()
        return if (planner is GroqBehaviorPlanner) {
            planner.testConnection(keyOverride)
        } else {
            Result.success("Fake planner active (offline)")
        }
    }

    fun approveMemory(id: Long) = actionChannel.trySend(Action.ApproveMemory(id))
    fun rejectMemory(id: Long) = actionChannel.trySend(Action.RejectMemory(id))
    fun deleteMemory(id: Long) = actionChannel.trySend(Action.DeleteMemory(id))
    fun clearAllMemories() = actionChannel.trySend(Action.ClearAllMemories)
    fun approveRoutine(id: Long) = actionChannel.trySend(Action.ApproveRoutine(id))
    fun rejectRoutine(id: Long) = actionChannel.trySend(Action.RejectRoutine(id))
    fun setRoutineEnabled(id: Long, enabled: Boolean) = actionChannel.trySend(Action.ToggleRoutineEnabled(id, enabled))
    fun deleteRoutine(id: Long) = actionChannel.trySend(Action.DeleteRoutine(id))

    fun updateListeningState(listening: Boolean, onDevice: Boolean, available: Boolean, statusMsg: String) {
        _uiState.update {
            it.copy(
                isListening = listening,
                speechOnDevice = onDevice,
                speechAvailable = available,
                speechStatusMessage = statusMsg,
                interactionState = if (listening) InteractionState.LISTENING else if (it.interactionState == InteractionState.LISTENING) InteractionState.IDLE else it.interactionState,
                currentExpression = if (listening) Expression.LISTENING else it.currentExpression
            )
        }
    }

    fun updateBatteryAndNetwork(batteryPercent: Int, networkOnline: Boolean) {
        _uiState.update {
            it.copy(batteryPercent = batteryPercent.coerceIn(0, 100), networkOnline = networkOnline)
        }
    }

    fun updateForegroundServiceRunning(running: Boolean) {
        _uiState.update { it.copy(foregroundServiceRunning = running) }
    }

    fun stepIdleForTest() {
        actionChannel.trySend(Action.IdleTick)
    }

    private suspend fun processAction(action: Action) {
        when (action) {
            Action.Initialize -> {
                val loadedMood = repository.loadMoodState()
                val quota = quotaTracker.snapshot()
                _uiState.update {
                    it.copy(
                        mood = loadedMood,
                        quota = quota,
                        settings = it.settings.copy(
                            useLiveGroq = keyStore.hasKey(),
                            groqKeyConfigured = keyStore.hasKey(),
                            groqKeyHint = keyStore.maskedHint()
                        )
                    )
                }
                bindTransport(mockTransport)
                mockTransport.connect()
            }

            is Action.SubmitText -> handleUserText(action.text)

            is Action.EmergencyStop -> {
                generationToken++
                plannerJob?.cancel()
                plannerJob = null
                soundPlayer.cancelAll()
                activeTransport.sendUrgentStop(action.reason)
                val updatedMood = PersonalityEngine.onUserStop(_uiState.value.mood)
                repository.saveMoodState(updatedMood, clock.epochMillis())
                repository.recordEvent(clock.epochMillis(), "STOP", action.reason, _uiState.value.activePlanId, "STOPPED")
                isSleeping = false
                _uiState.update {
                    it.copy(
                        interactionState = InteractionState.IDLE,
                        activePlanId = null,
                        currentAction = MovementAction.STOP,
                        currentExpression = Expression.NEUTRAL,
                        currentSound = SoundPreset.NONE,
                        mood = updatedMood,
                        statusText = "STOPPED (${action.reason})"
                    )
                }
                appendLog("STOP", "Immediate stop executed (${action.reason}); genToken=$generationToken")
            }

            Action.Arm -> {
                val ok = activeTransport.arm()
                appendLog("ARM", if (ok) "Actuators armed" else "Arm rejected or pending")
            }

            is Action.Disarm -> {
                soundPlayer.cancelAll()
                activeTransport.disarm(action.reason)
                appendLog("DISARM", action.reason)
            }

            is Action.SwitchTransportMode -> {
                if (action.mode == _uiState.value.transportMode) return
                generationToken++
                plannerJob?.cancel()
                plannerJob = null
                soundPlayer.cancelAll()
                activeTransport.sendUrgentStop("MODE_SWITCH")
                activeTransport.disconnect("MODE_SWITCH")

                val target = if (action.mode == TransportMode.BLE_REAL && bleTransport != null) {
                    bleTransport
                } else {
                    mockTransport
                }
                bindTransport(target)
                _uiState.update {
                    it.copy(
                        transportMode = target.mode,
                        armingState = ArmingState.DISARMED,
                        interactionState = InteractionState.IDLE,
                        activePlanId = null,
                        statusText = "Switched to ${target.mode.name} (disarmed)"
                    )
                }
                target.connect()
                appendLog("TRANSPORT", "Switched mode to ${target.mode.name}")
            }

            is Action.TriggerManualAction -> {
                val caps = _uiState.value.capabilities
                if (!caps.enabledActions.contains(action.action)) {
                    _uiState.update { it.copy(statusText = "${action.action.name} disabled in current capabilities") }
                    return
                }
                val isArmed = _uiState.value.armingState == ArmingState.ARMED
                if (action.action != MovementAction.STOP && !isArmed) {
                    _uiState.update { it.copy(statusText = "Disarmed: arm first to run ${action.action.name}") }
                    return
                }
                val step = ValidatedBehaviorStep(
                    action = action.action,
                    expression = if (action.action == MovementAction.STOP) Expression.NEUTRAL else Expression.EXCITED,
                    sound = if (action.action == MovementAction.STOP) SoundPreset.NONE else SoundPreset.HAPPY_CHIRP,
                    durationMs = action.durationMs.coerceIn(action.action.minMs, action.action.maxMs)
                )
                executeValidatedPlan(
                    sourceLabel = "MANUAL",
                    transcript = "manual:${action.action.name}",
                    plan = ValidatedBehaviorPlan(sequence = listOf(step), moodDelta = com.kribot.companion.domain.MoodDelta())
                )
            }

            is Action.PreviewExpression -> {
                _uiState.update {
                    it.copy(
                        currentExpression = action.expression,
                        statusText = "Previewing expression ${action.expression.name}"
                    )
                }
            }

            is Action.PreviewSound -> {
                scope.launch {
                    soundPlayer.prepare(action.sound)
                    soundPlayer.playPrepared(
                        sessionId = _uiState.value.sessionId,
                        planId = "preview",
                        stepIndex = 0,
                        preset = action.sound,
                        maxDurationMs = 1500
                    )
                }
                _uiState.update {
                    it.copy(
                        currentSound = action.sound,
                        statusText = "Previewing sound ${action.sound.name}"
                    )
                }
            }

            is Action.UpdateSimulatedSensors -> {
                mockTransport.setSimulatedSensors(action.distanceCm, action.cliff, action.valid)
                _uiState.update {
                    it.copy(
                        statusText = "Sensors: dist=${action.distanceCm}cm cliff=${action.cliff} valid=${action.valid}"
                    )
                }
            }

            is Action.OnTransportEvent -> handleTransportEvent(action.event)

            is Action.UpdateSettings -> {
                _uiState.update { state ->
                    state.copy(settings = action.transform(state.settings))
                }
            }

            is Action.SaveApiKey -> {
                keyStore.saveKey(action.key)
                _uiState.update {
                    it.copy(
                        settings = it.settings.copy(
                            useLiveGroq = keyStore.hasKey(),
                            groqKeyConfigured = keyStore.hasKey(),
                            groqKeyHint = keyStore.maskedHint()
                        ),
                        statusText = if (keyStore.hasKey()) {
                            "Groq API key saved — Live Groq (openai/gpt-oss-20b) enabled"
                        } else {
                            "Groq API key cleared"
                        }
                    )
                }
                appendLog("KEYSTORE", "Updated Groq API key (configured=${keyStore.hasKey()})")
            }

            Action.ClearApiKey -> {
                keyStore.clearKey()
                _uiState.update {
                    it.copy(
                        settings = it.settings.copy(
                            useLiveGroq = false,
                            groqKeyConfigured = false,
                            groqKeyHint = null
                        ),
                        statusText = "Groq API key cleared"
                    )
                }
                appendLog("KEYSTORE", "Cleared Groq API key")
            }

            is Action.ApproveMemory -> {
                repository.approveMemory(action.id)
                appendLog("MEMORY", "Approved memory #$action.id")
            }

            is Action.RejectMemory -> {
                repository.rejectMemory(action.id)
                appendLog("MEMORY", "Rejected memory #$action.id")
            }

            is Action.DeleteMemory -> {
                repository.deleteMemory(action.id)
                appendLog("MEMORY", "Deleted memory #$action.id")
            }

            Action.ClearAllMemories -> {
                repository.clearMemories()
                appendLog("MEMORY", "Cleared all memories")
            }

            is Action.ApproveRoutine -> {
                repository.approveRoutine(action.id)
                appendLog("ROUTINE", "Approved routine #${action.id}")
            }

            is Action.RejectRoutine -> {
                repository.rejectRoutine(action.id)
                appendLog("ROUTINE", "Rejected routine #${action.id}")
            }

            is Action.ToggleRoutineEnabled -> {
                repository.setRoutineEnabled(action.id, action.enabled)
                appendLog("ROUTINE", "Routine #${action.id} enabled=${action.enabled}")
            }

            is Action.DeleteRoutine -> {
                repository.deleteRoutine(action.id)
                appendLog("ROUTINE", "Deleted routine #${action.id}")
            }

            is Action.PlannerCompleted -> handlePlannerResult(action.token, action.transcript, action.result)

            Action.IdleTick -> handleIdleTick()
        }
    }

    private suspend fun handleUserText(rawText: String) {
        val trimmed = rawText.trim()
        val isArmed = _uiState.value.armingState == ArmingState.ARMED
        val approvedRoutines = repository.getApprovedRoutines()
        val resolution = localEngine.resolveUserText(
            rawText = trimmed,
            approvedRoutines = approvedRoutines,
            capabilities = _uiState.value.capabilities,
            isArmed = isArmed
        )

        isSleeping = false
        _uiState.update { it.copy(lastTranscript = trimmed) }

        when (resolution) {
            is LocalResolution.ImmediateStop -> {
                processAction(Action.EmergencyStop(resolution.reason))
            }
            is LocalResolution.MatchedRoutine -> {
                appendLog("LOCAL", "Matched approved routine '${resolution.routine.rawTrigger}'")
                executeValidatedPlan("ROUTINE:${resolution.routine.rawTrigger}", trimmed, resolution.plan)
            }
            is LocalResolution.FamiliarReaction -> {
                if (resolution.label == "sleep") {
                    isSleeping = true
                }
                appendLog("LOCAL", "Familiar local reaction '${resolution.label}'")
                executeValidatedPlan("LOCAL:${resolution.label}", trimmed, resolution.plan)
            }
            LocalResolution.NeedsPlanner -> {
                launchPlannerForTranscript(trimmed, isAutonomous = false)
            }
        }
    }

    private suspend fun launchPlannerForTranscript(transcript: String, isAutonomous: Boolean) {
        generationToken++
        val token = generationToken
        plannerJob?.cancel()

        val settings = _uiState.value.settings
        val useLive = settings.useLiveGroq && keyStore.hasKey() && (!isAutonomous || settings.cloudTranscriptConsent)
        val planner = if (useLive) livePlannerFactory() else fakePlanner

        _uiState.update {
            it.copy(
                interactionState = InteractionState.THINKING,
                currentExpression = Expression.THINKING,
                statusText = "Planning via ${planner.name}..."
            )
        }

        val relevantMemories = repository.retrieveRelevantApprovedMemories(transcript, limit = 5)
        val recentEvents = repository.getRecentEvents(limit = 5)
        val quiet = settings.quietModeEnabled ||
            PersonalityEngine.isQuietHour(clock.localHourOfDay(), settings.quietStartHour, settings.quietEndHour)

        val context = PlannerContext(
            eventType = if (isAutonomous) "AUTONOMOUS_TICK" else "USER_SPEECH",
            transcript = transcript,
            mood = _uiState.value.mood,
            traits = _uiState.value.traits,
            recentEvents = recentEvents,
            relevantMemories = relevantMemories,
            capabilities = _uiState.value.capabilities,
            sensors = _uiState.value.sensors,
            quietMode = quiet,
            isArmed = _uiState.value.armingState == ArmingState.ARMED,
            isAutonomous = isAutonomous
        )

        plannerJob = scope.launch {
            val result = planner.plan(context)
            actionChannel.trySend(Action.PlannerCompleted(token, transcript, result))
        }
    }

    private suspend fun handlePlannerResult(
        token: Long,
        transcript: String,
        result: PlannerResult
    ) {
        if (token != generationToken) {
            appendLog("PLANNER", "Discarded stale planner response (token=$token < current=$generationToken)")
            return
        }

        _uiState.update { it.copy(quota = quotaTracker.snapshot()) }

        when (result) {
            is PlannerResult.Success -> {
                val now = clock.epochMillis()
                result.plan.memoryCandidate?.let { mem ->
                    repository.addPendingMemory(mem, provenance = "planner:${result.plannerName}", timestampMs = now)
                    appendLog("LEARN", "Queued memory candidate for user approval (${mem.type.name})")
                }
                result.plan.learnedRoutineCandidate?.let { routine ->
                    repository.addPendingRoutine(routine, timestampMs = now)
                    appendLog("LEARN", "Queued routine candidate '${routine.normalizedTrigger}' for user approval")
                }

                // If disarmed, coerce any physical movement actions cleanly when user only asked conversational query?
                // Wait: if user asked to act like a cat while disarmed, keep plan validated and let transport reject
                // non-STOP actions OR execute stationary steps safely! Better: let's keep plan intact if armed,
                // or replace actuator actions with STOP if disarmed so expressions & audio still work cleanly in mock preview,
                // UNLESS the user explicitly requested a movement test. Wait: spec says mock mode starts disarmed,
                // and demo says: type "act like a cat", show generated plan, animate eyes, synthesize purr/chirps, log virtual movement.
                // To log virtual movement in mock mode or show armed behavior, if disarmed we execute stationary or inform user.
                // Let's submit the plan as-is; if disarmed, show clear prompt or execute stationary preview if transport rejects DISARMED!
                _uiState.update {
                    it.copy(
                        lastPlanJson = result.rawJson,
                        lastPlannerSource = "${result.plannerName} (${result.latencyMs}ms)"
                    )
                }
                executeValidatedPlan(result.plannerName, transcript, result.plan)
            }

            is PlannerResult.RateLimited -> {
                val fallback = localEngine.offlineFallback("rate limit")
                appendLog("RATE_LIMIT", result.reason)
                _uiState.update {
                    it.copy(
                        lastPlannerSource = "FALLBACK(RATE_LIMIT)",
                        statusText = "Rate limited: ${result.reason}"
                    )
                }
                executeValidatedPlan("FALLBACK_RATE_LIMIT", transcript, fallback)
            }

            is PlannerResult.Offline -> {
                val fallback = localEngine.offlineFallback("offline")
                appendLog("OFFLINE", result.reason)
                _uiState.update {
                    it.copy(
                        lastPlannerSource = "FALLBACK(OFFLINE)",
                        statusText = "Offline fallback: ${result.reason}"
                    )
                }
                executeValidatedPlan("FALLBACK_OFFLINE", transcript, fallback)
            }

            is PlannerResult.RefusedOrInvalid -> {
                val fallback = PlanValidator.safeStationaryFallback()
                appendLog("INVALID_PLAN", result.reason)
                _uiState.update {
                    it.copy(
                        lastPlannerSource = "FALLBACK(INVALID)",
                        lastPlanJson = result.rawSnippet ?: "",
                        statusText = "Rejected invalid planner output"
                    )
                }
                executeValidatedPlan("FALLBACK_INVALID", transcript, fallback)
            }

            is PlannerResult.Error -> {
                val fallback = localEngine.offlineFallback(result.reason)
                appendLog("PLANNER_ERR", result.reason)
                _uiState.update {
                    it.copy(
                        lastPlannerSource = "FALLBACK(ERROR)",
                        statusText = result.reason
                    )
                }
                executeValidatedPlan("FALLBACK_ERROR", transcript, fallback)
            }
        }
    }

    private suspend fun executeValidatedPlan(
        sourceLabel: String,
        transcript: String,
        plan: ValidatedBehaviorPlan
    ) {
        val requiresActuator = plan.sequence.any { it.action != MovementAction.STOP }
        val armed = _uiState.value.armingState == ArmingState.ARMED

        // If disarmed and plan contains actuators, downgrade to stationary preview ONLY if not fault-latched?
        // Wait: spec says "Verify no movement after fault or until explicit rearm" and "Mock mode starts disarmed".
        // So submitting a movement plan while disarmed MUST NOT move virtual wheels/servo; instead transport
        // rejects with DISARMED or we convert to stationary expression-only preview?
        // Wait: test requirement says: "Verify no movement after fault or until explicit rearm".
        // Submitting directly to transport enforces that DISARMED rejects non-STOP plans cleanly!
        planCounter++
        val planId = "p$planCounter"

        val updatedMood = PersonalityEngine.applyDelta(_uiState.value.mood, plan.moodDelta)
        repository.saveMoodState(updatedMood, clock.epochMillis())
        _uiState.update {
            it.copy(
                mood = updatedMood,
                activePlanId = planId,
                lastPlanJson = PlanValidator.serializePlan(plan),
                interactionState = InteractionState.EXECUTING,
                statusText = if (requiresActuator && !armed) {
                    "Submitting $planId while disarmed (expect DISARMED guard)"
                } else {
                    "Executing $planId ($sourceLabel)"
                }
            )
        }

        val accepted = activeTransport.submitPlan(planId, plan)
        repository.recordEvent(
            timestampMs = clock.epochMillis(),
            eventType = sourceLabel,
            summary = transcript.take(80),
            planId = planId,
            outcome = if (accepted) "SUBMITTED" else "REJECTED"
        )
        appendLog("PLAN", "Submitted $planId (${plan.sequence.size} steps, accepted=$accepted)", planId)
    }

    private suspend fun handleTransportEvent(event: TransportEvent) {
        when (event) {
            is TransportEvent.Connected -> {
                _uiState.update {
                    it.copy(
                        sessionId = event.sessionId,
                        connectionState = ConnectionState.CONNECTED,
                        capabilities = event.capabilities,
                        statusText = "Connected (${event.sessionId}, disarmed)"
                    )
                }
                appendLog("CONN", "Connected session ${event.sessionId}, actions=${event.capabilities.enabledActions.size}")
            }

            is TransportEvent.Disconnected -> {
                soundPlayer.cancelAll()
                _uiState.update {
                    it.copy(
                        connectionState = ConnectionState.DISCONNECTED,
                        armingState = ArmingState.DISARMED,
                        interactionState = InteractionState.IDLE,
                        activePlanId = null,
                        currentAction = MovementAction.STOP,
                        currentExpression = Expression.SLEEPY,
                        statusText = "Disconnected (${event.reason})"
                    )
                }
                appendLog("DISCONN", event.reason)
            }

            is TransportEvent.ArmingChanged -> {
                _uiState.update {
                    it.copy(
                        armingState = event.armingState,
                        statusText = "${event.armingState.name}: ${event.reason}"
                    )
                }
                appendLog("ARM_STATE", "${event.armingState.name}: ${event.reason}")
            }

            is TransportEvent.PlanAccepted -> {
                appendLog("SCHED", "Plan accepted by coordinator", event.planId)
            }

            is TransportEvent.StepPrepare -> {
                val tokenAtPrepare = generationToken
                scope.launch {
                    val ready = soundPlayer.prepare(event.sound)
                    if (ready && tokenAtPrepare == generationToken) {
                        activeTransport.notifyStepReady(event.sessionId, event.planId, event.stepIndex)
                    }
                }
            }

            is TransportEvent.StepStarted -> {
                soundPlayer.playPrepared(
                    sessionId = event.sessionId,
                    planId = event.planId,
                    stepIndex = event.stepIndex,
                    preset = event.sound,
                    maxDurationMs = event.durationMs
                )
                _uiState.update {
                    it.copy(
                        interactionState = InteractionState.EXECUTING,
                        currentAction = event.action,
                        currentExpression = event.expression,
                        currentSound = event.sound,
                        statusText = "Step ${event.stepIndex}: ${event.action.name} / ${event.expression.name} (${event.durationMs}ms)"
                    )
                }
                appendLog("STEP", "Started[${event.stepIndex}] ${event.action.name} + ${event.expression.name} + ${event.sound.name}", event.planId)
            }

            is TransportEvent.StepDone -> {
                soundPlayer.cancelAll()
                _uiState.update {
                    it.copy(
                        currentAction = MovementAction.STOP,
                        currentSound = SoundPreset.NONE
                    )
                }
            }

            is TransportEvent.PlanDone -> {
                soundPlayer.cancelAll()
                _uiState.update {
                    it.copy(
                        activePlanId = null,
                        interactionState = if (isSleeping) InteractionState.SLEEP else InteractionState.IDLE,
                        currentAction = MovementAction.STOP,
                        currentSound = SoundPreset.NONE,
                        statusText = "Ready"
                    )
                }
                appendLog("PLAN_DONE", "Completed ${event.planId}", event.planId)
            }

            is TransportEvent.PlanAborted -> {
                soundPlayer.cancelAll()
                val overrideExpr = when (event.code) {
                    ProtocolErrorCode.OBSTACLE, ProtocolErrorCode.CLIFF -> Expression.SURPRISED
                    ProtocolErrorCode.USER_STOP -> Expression.NEUTRAL
                    else -> Expression.WORRIED
                }
                val isSafetyFault = event.code != ProtocolErrorCode.USER_STOP && event.code != ProtocolErrorCode.DISARMED
                val updatedMood = if (isSafetyFault) {
                    PersonalityEngine.onFault(_uiState.value.mood).also {
                        repository.saveMoodState(it, clock.epochMillis())
                    }
                } else {
                    _uiState.value.mood
                }
                repository.recordEvent(clock.epochMillis(), "ABORT", event.reason, event.planId, event.code.name)
                _uiState.update {
                    it.copy(
                        activePlanId = null,
                        interactionState = if (isSafetyFault) InteractionState.FAULT else InteractionState.IDLE,
                        currentAction = MovementAction.STOP,
                        currentExpression = overrideExpr,
                        currentSound = SoundPreset.NONE,
                        mood = updatedMood,
                        statusText = "Aborted [${event.code.name}]: ${event.reason}"
                    )
                }
                appendLog("ABORT", "${event.code.name}: ${event.reason}", event.planId)
            }

            is TransportEvent.TransportError -> {
                _uiState.update { it.copy(statusText = "Transport ${event.code.name}: ${event.message}") }
                appendLog("ERR", "${event.code.name}: ${event.message}")
            }
        }
    }

    private suspend fun handleIdleTick() {
        val state = _uiState.value
        if (state.interactionState != InteractionState.IDLE && state.interactionState != InteractionState.SLEEP) {
            return
        }
        val quiet = state.settings.quietModeEnabled ||
            PersonalityEngine.isQuietHour(clock.localHourOfDay(), state.settings.quietStartHour, state.settings.quietEndHour)

        val decayed = PersonalityEngine.applyIdleDecay(state.mood, isSleeping)
        repository.saveMoodState(decayed, clock.epochMillis())
        _uiState.update { it.copy(mood = decayed) }

        if (quiet || state.connectionState != ConnectionState.CONNECTED) {
            return
        }

        // Autonomous LLM consult is strictly opt-in, stationary, and rate-limited (>= 60s cooldown)
        val nowMono = clock.monotonicMillis()
        if (state.settings.autonomousConsultsEnabled &&
            state.settings.useLiveGroq &&
            state.settings.cloudTranscriptConsent &&
            keyStore.hasKey() &&
            (nowMono - lastAutonomousMs) >= 60_000L &&
            decayed.boredom >= 0.72f
        ) {
            lastAutonomousMs = nowMono
            launchPlannerForTranscript("idle boredom check-in", isAutonomous = true)
            return
        }

        val idlePlan = localEngine.generateLocalIdleBehavior(decayed, quietMode = false) ?: return
        // Execute stationary idle expression locally without interrupting user actions
        if (state.activePlanId == null) {
            val step = idlePlan.sequence.first()
            _uiState.update {
                it.copy(currentExpression = step.expression)
            }
        }
    }

    private fun bindTransport(transport: RobotTransport) {
        transportCollectorJobs.forEach { it.cancel() }
        transportCollectorJobs.clear()
        activeTransport = transport

        transportCollectorJobs += scope.launch {
            transport.connectionState.collect { conn ->
                _uiState.update { it.copy(connectionState = conn) }
            }
        }
        transportCollectorJobs += scope.launch {
            transport.armingState.collect { arming ->
                _uiState.update { it.copy(armingState = arming) }
            }
        }
        transportCollectorJobs += scope.launch {
            transport.capabilities.collect { caps ->
                _uiState.update { it.copy(capabilities = caps) }
            }
        }
        transportCollectorJobs += scope.launch {
            transport.sensors.collect { sensor ->
                _uiState.update { it.copy(sensors = sensor) }
            }
        }
        transportCollectorJobs += scope.launch {
            transport.events.collect { event ->
                actionChannel.trySend(Action.OnTransportEvent(event))
            }
        }
        if (transport is BleRobotTransport) {
            transportCollectorJobs += scope.launch {
                transport.discoveredDevices.collect { list: List<BleDeviceSummary> ->
                    _uiState.update { it.copy(discoveredBleDevices = list) }
                }
            }
        }
    }

    private fun observeRepository() {
        scope.launch {
            repository.observeApprovedMemories().collect { mems ->
                _uiState.update { it.copy(approvedMemories = mems) }
            }
        }
        scope.launch {
            repository.observeApprovedRoutines().collect { routines ->
                _uiState.update { it.copy(approvedRoutines = routines) }
            }
        }
        scope.launch {
            repository.observePendingApprovals().collect { pending ->
                _uiState.update { it.copy(pendingApprovals = pending) }
            }
        }
        scope.launch {
            repository.observeRecentEvents(25).collect { events ->
                _uiState.update { it.copy(recentEvents = events) }
            }
        }
    }

    private fun observeAudioState() {
        scope.launch {
            soundPlayer.isPlaying.collect { playing ->
                _uiState.update { it.copy(isAudioPlaying = playing) }
            }
        }
    }

    private fun startIdleLoop() {
        scope.launch {
            while (isActive) {
                delay(3_000L)
                actionChannel.trySend(Action.IdleTick)
            }
        }
    }

    private fun appendLog(tag: String, message: String, planId: String? = _uiState.value.activePlanId) {
        val entry = DebugLogEntry(
            timestampMs = clock.epochMillis(),
            sessionId = _uiState.value.sessionId,
            planId = planId,
            tag = tag,
            message = message
        )
        _uiState.update { state ->
            state.copy(debugLogs = (listOf(entry) + state.debugLogs).take(120))
        }
    }
}
