package com.kribot.companion.vision

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VisionObservation(
    val facePresent: Boolean = false,
    val normalizedX: Float = 0.5f,
    val normalizedY: Float = 0.5f,
    val timestampMs: Long = 0L
)

/**
 * M7 boundary for CameraX + ML Kit on-device face detection.
 * Disabled by default; never sends raw images to cloud models.
 */
interface VisionSource {
    val enabled: StateFlow<Boolean>
    val observation: StateFlow<VisionObservation>
    fun setEnabled(enable: Boolean)
}

class DisabledVisionSource : VisionSource {
    private val _enabled = MutableStateFlow(false)
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _observation = MutableStateFlow(VisionObservation())
    override val observation: StateFlow<VisionObservation> = _observation.asStateFlow()

    override fun setEnabled(enable: Boolean) {
        _enabled.value = false
        _observation.value = VisionObservation()
    }
}
