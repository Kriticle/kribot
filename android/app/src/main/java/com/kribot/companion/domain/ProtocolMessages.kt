package com.kribot.companion.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class ProtocolErrorCode {
    MALFORMED_JSON,
    FRAME_TOO_LARGE,
    FRAME_TIMEOUT,
    UNKNOWN_SESSION,
    DUPLICATE_PLAN,
    PLAN_REJECTED,
    BUSY,
    DISARMED,
    OBSTACLE,
    CLIFF,
    SENSOR_STALE,
    SENSOR_INVALID,
    ACK_TIMEOUT,
    DONE_TIMEOUT,
    AUDIO_READY_TIMEOUT,
    UART_LINK_LOST,
    BLE_DISCONNECTED,
    WATCHDOG_TIMEOUT,
    USER_STOP;

    companion object {
        fun fromWireName(name: String?): ProtocolErrorCode? =
            if (name == null) null else entries.firstOrNull { it.name == name }
    }
}

@Serializable
data class BleEnvelope(
    val v: Int = ProtocolConstants.PROTOCOL_VERSION,
    val type: String,
    val session: String,
    val id: String? = null,
    val index: Int? = null,
    val steps: List<WireBehaviorStep>? = null,
    val sound: String? = null,
    @SerialName("duration_ms") val durationMs: Int? = null,
    val reason: String? = null,
    val code: String? = null,
    @SerialName("distance_cm") val distanceCm: Int? = null,
    val cliff: Boolean? = null,
    @SerialName("sensor_valid") val sensorValid: Boolean? = null,
    val armed: Boolean? = null,
    @SerialName("firmware_version") val firmwareVersion: String? = null,
    @SerialName("enabled_actions") val enabledActions: List<String>? = null
)
