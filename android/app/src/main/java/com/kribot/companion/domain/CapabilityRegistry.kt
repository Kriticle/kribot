package com.kribot.companion.domain

import java.util.UUID

object ProtocolConstants {
    const val PROTOCOL_VERSION = 1
    const val MIN_STEPS = 1
    const val MAX_STEPS = 6
    const val MAX_STEP_DURATION_MS = 3000
    const val MAX_AGGREGATE_DURATION_MS = 8000
    const val MOOD_DELTA_MIN = -0.2f
    const val MOOD_DELTA_MAX = 0.2f
    const val MOOD_STATE_MIN = 0.0f
    const val MOOD_STATE_MAX = 1.0f
    const val MAX_MEMORY_CHARS = 160
    const val MAX_TRIGGER_CHARS = 64
    const val MAX_BLE_MESSAGE_BYTES = 4096
    const val MAX_UART_LINE_BYTES = 64
    const val DEFAULT_OBSTACLE_THRESHOLD_CM = 20
    const val SENSOR_FRESHNESS_LIMIT_MS = 150L
    const val HEARTBEAT_INTERVAL_MS = 200L
    const val AUDIO_READY_TIMEOUT_MS = 500L
    const val ARDUINO_ACK_TIMEOUT_MS = 250L
    const val ARDUINO_DONE_GRACE_MS = 300L
}

object BleUuids {
    val SERVICE_UUID: UUID = UUID.fromString("7a6b0001-4c9a-4f3b-9e12-6d8c5a1b0001")
    val RX_UUID: UUID = UUID.fromString("7a6b0002-4c9a-4f3b-9e12-6d8c5a1b0001")
    val TX_UUID: UUID = UUID.fromString("7a6b0003-4c9a-4f3b-9e12-6d8c5a1b0001")
    val URGENT_STOP_UUID: UUID = UUID.fromString("7a6b0004-4c9a-4f3b-9e12-6d8c5a1b0001")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}

enum class MovementAction(
    val minMs: Int,
    val maxMs: Int,
    val realEnabledDefault: Boolean,
    val usesWheels: Boolean,
    val usesServo: Boolean,
    val description: String
) {
    STOP(
        minMs = 0,
        maxMs = 3000,
        realEnabledDefault = true,
        usesWheels = false,
        usesServo = false,
        description = "Stop wheels immediately and hold stationary for the step duration."
    ),
    FORWARD(
        minMs = 100,
        maxMs = 500,
        realEnabledDefault = true,
        usesWheels = true,
        usesServo = false,
        description = "Move both wheels forward briefly while ultrasonic and cliff checks remain clear."
    ),
    BACKWARD(
        minMs = 100,
        maxMs = 500,
        realEnabledDefault = false,
        usesWheels = true,
        usesServo = false,
        description = "Move both wheels in reverse. Disabled in real mode until rear safety sensing is validated."
    ),
    TURN_LEFT(
        minMs = 100,
        maxMs = 500,
        realEnabledDefault = false,
        usesWheels = true,
        usesServo = false,
        description = "Rotate left with opposing wheel directions. Disabled in real mode until turning safety is validated."
    ),
    TURN_RIGHT(
        minMs = 100,
        maxMs = 500,
        realEnabledDefault = false,
        usesWheels = true,
        usesServo = false,
        description = "Rotate right with opposing wheel directions. Disabled in real mode until turning safety is validated."
    ),
    WIGGLE(
        minMs = 200,
        maxMs = 2000,
        realEnabledDefault = false,
        usesWheels = true,
        usesServo = false,
        description = "Short alternating turns with safe stop transitions."
    ),
    SHAKE(
        minMs = 200,
        maxMs = 2000,
        realEnabledDefault = false,
        usesWheels = true,
        usesServo = false,
        description = "Predefined short side-to-side body motion."
    ),
    DANCE(
        minMs = 200,
        maxMs = 3000,
        realEnabledDefault = false,
        usesWheels = true,
        usesServo = false,
        description = "Predefined timed expressive sequence with stop transitions."
    ),
    NOD(
        minMs = 200,
        maxMs = 3000,
        realEnabledDefault = true,
        usesWheels = false,
        usesServo = true,
        description = "Alternate head servo between calibrated safe tilt positions."
    ),
    LOOK_UP(
        minMs = 100,
        maxMs = 3000,
        realEnabledDefault = true,
        usesWheels = false,
        usesServo = true,
        description = "Move head servo to calibrated upward position and hold."
    ),
    LOOK_DOWN(
        minMs = 100,
        maxMs = 3000,
        realEnabledDefault = true,
        usesWheels = false,
        usesServo = true,
        description = "Move head servo to calibrated downward position and hold."
    ),
    RESET_HEAD(
        minMs = 100,
        maxMs = 1000,
        realEnabledDefault = true,
        usesWheels = false,
        usesServo = true,
        description = "Return head servo to calibrated neutral position (90 deg default)."
    );

    companion object {
        fun fromWireName(name: String): MovementAction? = entries.firstOrNull { it.name == name }
    }
}

enum class Expression {
    NEUTRAL,
    HAPPY,
    EXCITED,
    CURIOUS,
    SAD,
    ANGRY,
    CONFUSED,
    SLEEPY,
    SURPRISED,
    WORRIED,
    LISTENING,
    THINKING;

    companion object {
        fun fromWireName(name: String): Expression? = entries.firstOrNull { it.name == name }
    }
}

enum class SoundPreset {
    NONE,
    HAPPY_CHIRP,
    QUESTION_CHIRP,
    CELEBRATION,
    PURR,
    WHIMPER,
    GRUMBLE,
    SQUEAK,
    SOFT_HUM,
    NERVOUS_CHIRP,
    REFUSAL_CHIRP,
    STARTLED_CHIRP;

    companion object {
        fun fromWireName(name: String): SoundPreset? = entries.firstOrNull { it.name == name }
    }
}

data class CapabilitySnapshot(
    val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION,
    val firmwareVersion: String = "mock-1.0.0",
    val isMock: Boolean = true,
    val enabledActions: Set<MovementAction> = MovementAction.entries.toSet(),
    val expressions: Set<Expression> = Expression.entries.toSet(),
    val sounds: Set<SoundPreset> = SoundPreset.entries.toSet()
) {
    companion object {
        fun mockDefault(): CapabilitySnapshot = CapabilitySnapshot(
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            firmwareVersion = "mock-1.0.0",
            isMock = true,
            enabledActions = MovementAction.entries.toSet()
        )

        fun realDefault(firmwareVersion: String = "unknown"): CapabilitySnapshot = CapabilitySnapshot(
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            firmwareVersion = firmwareVersion,
            isMock = false,
            enabledActions = MovementAction.entries.filter { it.realEnabledDefault }.toSet()
        )
    }
}
