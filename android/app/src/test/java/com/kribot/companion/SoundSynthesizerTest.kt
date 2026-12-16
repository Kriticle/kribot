package com.kribot.companion

import com.kribot.companion.audio.SoundSynthesizer
import com.kribot.companion.domain.SoundPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SoundSynthesizerTest {

    @Test
    fun allPresetsSynthesizeBoundedPcmWithoutClipping() {
        assertEquals(0, SoundSynthesizer.getOrSynthesize(SoundPreset.NONE).size)
        for (preset in SoundPreset.entries) {
            if (preset == SoundPreset.NONE) continue
            val samples = SoundSynthesizer.getOrSynthesize(preset, 0)
            assertTrue("Expected non-empty waveform for $preset", samples.isNotEmpty())
            val maxSample = samples.maxOf { abs(it.toInt()) }
            assertTrue("Expected non-silent waveform for $preset", maxSample > 500)
            assertTrue("Expected no clipping for $preset ($maxSample)", maxSample < 30_000)
        }
    }
}
