package com.kribot.companion.domain

data class MoodState(
    val happiness: Float = 0.65f,
    val energy: Float = 0.70f,
    val curiosity: Float = 0.75f,
    val boredom: Float = 0.20f
)

data class PersonalityTraits(
    val playfulness: Float = 0.80f,
    val curiosity: Float = 0.85f,
    val affection: Float = 0.80f,
    val mischief: Float = 0.35f
)

enum class InteractionState {
    IDLE,
    LISTENING,
    THINKING,
    EXECUTING,
    SLEEP,
    FAULT
}

enum class ArmingState {
    DISARMED,
    ARMED,
    FAULT_LATCHED
}

enum class TransportMode {
    MOCK,
    BLE_REAL
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}

data class SensorSnapshot(
    val distanceCm: Int = 85,
    val cliffDetected: Boolean = false,
    val sensorValid: Boolean = true,
    val timestampMs: Long = 0L
)

enum class ApprovalStatus {
    PENDING,
    APPROVED,
    REJECTED
}

data class MemoryRecord(
    val id: Long,
    val type: MemoryType,
    val text: String,
    val timestampMs: Long,
    val provenance: String,
    val sensitive: Boolean,
    val approvalStatus: ApprovalStatus
)

data class LearnedRoutineRecord(
    val id: Long,
    val normalizedTrigger: String,
    val rawTrigger: String,
    val planJson: String,
    val protocolVersion: Int,
    val enabled: Boolean,
    val approvalStatus: ApprovalStatus,
    val timestampMs: Long
)

sealed interface PendingApproval {
    val id: Long
    val timestampMs: Long

    data class MemoryApproval(
        override val id: Long,
        override val timestampMs: Long,
        val memory: MemoryRecord
    ) : PendingApproval

    data class RoutineApproval(
        override val id: Long,
        override val timestampMs: Long,
        val routine: LearnedRoutineRecord
    ) : PendingApproval
}

data class InteractionEventRecord(
    val id: Long,
    val timestampMs: Long,
    val eventType: String,
    val summary: String,
    val planId: String?,
    val outcome: String
)

data class DebugLogEntry(
    val timestampMs: Long,
    val sessionId: String,
    val planId: String?,
    val tag: String,
    val message: String
)

data class QuotaSnapshot(
    val dayKey: String = "",
    val requestsToday: Int = 0,
    val maxPerDay: Int = 80,
    val requestsThisMinute: Int = 0,
    val maxPerMinute: Int = 6,
    val reservedForUserToday: Int = 15,
    val backoffRemainingMs: Long = 0L
)

data class RobotSettings(
    val useLiveGroq: Boolean = false,
    val cloudTranscriptConsent: Boolean = false,
    val autonomousConsultsEnabled: Boolean = false,
    val quietModeEnabled: Boolean = false,
    val quietStartHour: Int = 22,
    val quietEndHour: Int = 7,
    val microphoneEnabled: Boolean = true,
    val cameraEnabled: Boolean = false,
    val groqKeyConfigured: Boolean = false,
    val groqKeyHint: String? = null
)

data class BleDeviceSummary(
    val name: String,
    val address: String,
    val rssi: Int
)

data class RobotUiState(
    val transportMode: TransportMode = TransportMode.MOCK,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val armingState: ArmingState = ArmingState.DISARMED,
    val interactionState: InteractionState = InteractionState.IDLE,
    val sessionId: String = "s0",
    val activePlanId: String? = null,
    val currentExpression: Expression = Expression.NEUTRAL,
    val currentAction: MovementAction = MovementAction.STOP,
    val currentSound: SoundPreset = SoundPreset.NONE,
    val statusText: String = "Initializing in Mock Mode (disarmed)",
    val lastTranscript: String = "",
    val lastPlanJson: String = "",
    val lastPlannerSource: String = "LOCAL",
    val isListening: Boolean = false,
    val speechOnDevice: Boolean = true,
    val speechAvailable: Boolean = true,
    val speechStatusMessage: String = "Ready",
    val isAudioPlaying: Boolean = false,
    val capabilities: CapabilitySnapshot = CapabilitySnapshot.mockDefault(),
    val sensors: SensorSnapshot = SensorSnapshot(),
    val mood: MoodState = MoodState(),
    val traits: PersonalityTraits = PersonalityTraits(),
    val settings: RobotSettings = RobotSettings(),
    val quota: QuotaSnapshot = QuotaSnapshot(),
    val batteryPercent: Int = 100,
    val networkOnline: Boolean = false,
    val foregroundServiceRunning: Boolean = false,
    val discoveredBleDevices: List<BleDeviceSummary> = emptyList(),
    val selectedBleAddress: String? = null,
    val approvedMemories: List<MemoryRecord> = emptyList(),
    val approvedRoutines: List<LearnedRoutineRecord> = emptyList(),
    val pendingApprovals: List<PendingApproval> = emptyList(),
    val recentEvents: List<InteractionEventRecord> = emptyList(),
    val debugLogs: List<DebugLogEntry> = emptyList()
)
