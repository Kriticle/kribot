package com.kribot.companion.audio

import com.kribot.companion.domain.SoundPreset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

object SoundSynthesizer {
    const val SAMPLE_RATE = 24_000
    private const val MAX_AMPLITUDE = 0.68
    private val cache = HashMap<Pair<SoundPreset, Int>, ShortArray>()

    @Synchronized
    fun getOrSynthesize(preset: SoundPreset, variantIndex: Int = 0): ShortArray {
        if (preset == SoundPreset.NONE) return ShortArray(0)
        val clampedVariant = variantIndex.coerceIn(0, 2)
        val key = preset to clampedVariant
        return cache.getOrPut(key) {
            synthesizeInternal(preset, clampedVariant)
        }
    }

    fun synthesizeInternal(preset: SoundPreset, variantIndex: Int): ShortArray {
        val rng = Random(preset.ordinal * 31 + variantIndex)
        val pitchShift = 1.0 + (variantIndex - 1) * 0.03 + (rng.nextDouble() - 0.5) * 0.01

        return when (preset) {
            SoundPreset.NONE -> ShortArray(0)
            SoundPreset.HAPPY_CHIRP -> concatSegments(
                sweep(520.0 * pitchShift, 980.0 * pitchShift, 130, 0.55, harmonicMix = 0.25),
                silence(45),
                sweep(780.0 * pitchShift, 1320.0 * pitchShift, 170, 0.65, harmonicMix = 0.30)
            )
            SoundPreset.QUESTION_CHIRP -> concatSegments(
                sweep(480.0 * pitchShift, 640.0 * pitchShift, 120, 0.45, harmonicMix = 0.15),
                sweep(640.0 * pitchShift, 1180.0 * pitchShift, 220, 0.60, harmonicMix = 0.20)
            )
            SoundPreset.CELEBRATION -> concatSegments(
                sweep(523.0 * pitchShift, 587.0 * pitchShift, 110, 0.55, harmonicMix = 0.35),
                silence(25),
                sweep(659.0 * pitchShift, 784.0 * pitchShift, 120, 0.60, harmonicMix = 0.35),
                silence(25),
                sweep(1046.0 * pitchShift, 1318.0 * pitchShift, 240, 0.68, harmonicMix = 0.40)
            )
            SoundPreset.PURR -> purrWaveform(durationMs = 950, baseFreq = 115.0 * pitchShift)
            SoundPreset.WHIMPER -> concatSegments(
                sweep(760.0 * pitchShift, 420.0 * pitchShift, 240, 0.48, harmonicMix = 0.15),
                silence(60),
                sweep(600.0 * pitchShift, 320.0 * pitchShift, 260, 0.42, harmonicMix = 0.10)
            )
            SoundPreset.GRUMBLE -> concatSegments(
                fmTone(baseFreq = 140.0 * pitchShift, modFreq = 26.0, modDepth = 22.0, durationMs = 260, gain = 0.52),
                silence(40),
                fmTone(baseFreq = 125.0 * pitchShift, modFreq = 22.0, modDepth = 18.0, durationMs = 280, gain = 0.48)
            )
            SoundPreset.SQUEAK -> concatSegments(
                sweep(1250.0 * pitchShift, 1850.0 * pitchShift, 95, 0.52, harmonicMix = 0.20),
                silence(35),
                sweep(1450.0 * pitchShift, 1980.0 * pitchShift, 85, 0.50, harmonicMix = 0.20)
            )
            SoundPreset.SOFT_HUM -> fmTone(
                baseFreq = 240.0 * pitchShift,
                modFreq = 4.5,
                modDepth = 8.0,
                durationMs = 620,
                gain = 0.36
            )
            SoundPreset.NERVOUS_CHIRP -> concatSegments(
                sweep(680.0 * pitchShift, 520.0 * pitchShift, 85, 0.45, harmonicMix = 0.20),
                silence(40),
                sweep(740.0 * pitchShift, 560.0 * pitchShift, 85, 0.48, harmonicMix = 0.20),
                silence(40),
                sweep(640.0 * pitchShift, 490.0 * pitchShift, 110, 0.42, harmonicMix = 0.15)
            )
            SoundPreset.REFUSAL_CHIRP -> concatSegments(
                sweep(560.0 * pitchShift, 390.0 * pitchShift, 140, 0.52, harmonicMix = 0.25),
                silence(50),
                sweep(430.0 * pitchShift, 290.0 * pitchShift, 190, 0.54, harmonicMix = 0.25)
            )
            SoundPreset.STARTLED_CHIRP -> concatSegments(
                sweep(900.0 * pitchShift, 1750.0 * pitchShift, 110, 0.64, harmonicMix = 0.35),
                silence(30),
                sweep(1150.0 * pitchShift, 750.0 * pitchShift, 140, 0.52, harmonicMix = 0.20)
            )
        }
    }

    private fun sweep(
        startHz: Double,
        endHz: Double,
        durationMs: Int,
        gain: Double,
        harmonicMix: Double
    ): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        if (count <= 0) return ShortArray(0)
        val out = ShortArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / count
            val freq = startHz + (endHz - startHz) * t
            phase += 2.0 * PI * freq / SAMPLE_RATE
            val raw = sin(phase) + harmonicMix * sin(2.0 * phase)
            val norm = raw / (1.0 + harmonicMix)
            val env = raisedCosineEnvelope(i, count, fadeSamples = (SAMPLE_RATE * 12) / 1000)
            val sample = norm * env * gain.coerceAtMost(MAX_AMPLITUDE)
            out[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun fmTone(
        baseFreq: Double,
        modFreq: Double,
        modDepth: Double,
        durationMs: Int,
        gain: Double
    ): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        if (count <= 0) return ShortArray(0)
        val out = ShortArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            val timeSec = i.toDouble() / SAMPLE_RATE
            val instFreq = (baseFreq + modDepth * sin(2.0 * PI * modFreq * timeSec)).coerceAtLeast(40.0)
            phase += 2.0 * PI * instFreq / SAMPLE_RATE
            val env = raisedCosineEnvelope(i, count, fadeSamples = (SAMPLE_RATE * 20) / 1000)
            val sample = (0.75 * sin(phase) + 0.25 * sin(2.0 * phase)) * env * gain.coerceAtMost(MAX_AMPLITUDE)
            out[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun purrWaveform(durationMs: Int, baseFreq: Double): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        if (count <= 0) return ShortArray(0)
        val out = ShortArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            val timeSec = i.toDouble() / SAMPLE_RATE
            val pulseEnv = 0.45 + 0.55 * (0.5 + 0.5 * sin(2.0 * PI * 24.0 * timeSec))
            phase += 2.0 * PI * baseFreq / SAMPLE_RATE
            val env = raisedCosineEnvelope(i, count, fadeSamples = (SAMPLE_RATE * 35) / 1000)
            val tone = 0.70 * sin(phase) + 0.20 * sin(2.0 * phase) + 0.10 * sin(3.0 * phase)
            val sample = tone * pulseEnv * env * 0.46
            out[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun raisedCosineEnvelope(index: Int, total: Int, fadeSamples: Int): Double {
        val fade = fadeSamples.coerceAtMost(total / 3).coerceAtLeast(1)
        return when {
            index < fade -> 0.5 * (1.0 - cos(PI * index / fade))
            index >= total - fade -> 0.5 * (1.0 - cos(PI * (total - 1 - index) / fade))
            else -> 1.0
        }
    }

    private fun silence(durationMs: Int): ShortArray =
        ShortArray((SAMPLE_RATE * durationMs) / 1000)

    private fun concatSegments(vararg parts: ShortArray): ShortArray {
        val total = parts.sumOf { it.size }
        val result = ShortArray(total)
        var offset = 0
        for (part in parts) {
            part.copyInto(result, destinationOffset = offset)
            offset += part.size
        }
        return result
    }
}
