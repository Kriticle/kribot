package com.kribot.companion.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.kribot.companion.domain.SoundPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

interface SoundPlayer {
    val isPlaying: StateFlow<Boolean>
    suspend fun prepare(preset: SoundPreset): Boolean
    fun playPrepared(
        sessionId: String,
        planId: String,
        stepIndex: Int,
        preset: SoundPreset,
        maxDurationMs: Int
    )
    fun cancelAll()
}

class AndroidAudioTrackPlayer(
    private val scope: CoroutineScope
) : SoundPlayer {
    private val _isPlaying = MutableStateFlow(false)
    override val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private var playJob: Job? = null
    private var activeTrack: AudioTrack? = null
    private val variantCounter = AtomicInteger(0)
    private val trackLock = Any()

    override suspend fun prepare(preset: SoundPreset): Boolean {
        if (preset != SoundPreset.NONE) {
            SoundSynthesizer.getOrSynthesize(preset, variantCounter.get() % 3)
        }
        return true
    }

    override fun playPrepared(
        sessionId: String,
        planId: String,
        stepIndex: Int,
        preset: SoundPreset,
        maxDurationMs: Int
    ) {
        cancelAll()
        if (preset == SoundPreset.NONE || maxDurationMs <= 0) {
            return
        }
        val variant = variantCounter.getAndIncrement() % 3
        val samples = SoundSynthesizer.getOrSynthesize(preset, variant)
        if (samples.isEmpty()) return

        playJob = scope.launch(Dispatchers.Default) {
            _isPlaying.value = true
            val track = buildStaticTrack(samples)
            if (track == null) {
                _isPlaying.value = false
                return@launch
            }
            synchronized(trackLock) {
                activeTrack = track
            }
            try {
                track.play()
                val audioDurationMs = (samples.size * 1000L) / SoundSynthesizer.SAMPLE_RATE
                val effectiveMs = minOf(audioDurationMs, maxDurationMs.toLong()).coerceAtLeast(40L)
                delay(effectiveMs)
            } finally {
                synchronized(trackLock) {
                    if (activeTrack === track) {
                        activeTrack = null
                    }
                }
                safeReleaseTrack(track)
                _isPlaying.value = false
            }
        }
    }

    override fun cancelAll() {
        playJob?.cancel()
        playJob = null
        val trackToRelease = synchronized(trackLock) {
            val t = activeTrack
            activeTrack = null
            t
        }
        if (trackToRelease != null) {
            safeReleaseTrack(trackToRelease)
        }
        _isPlaying.value = false
    }

    private fun buildStaticTrack(samples: ShortArray): AudioTrack? {
        return try {
            val bufferBytes = samples.size * 2
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SoundSynthesizer.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(bufferBytes)
                .build()
            track.write(samples, 0, samples.size)
            track
        } catch (_: Exception) {
            null
        }
    }

    private fun safeReleaseTrack(track: AudioTrack) {
        try {
            track.setVolume(0f)
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
            }
        } catch (_: Exception) {
        }
        try {
            track.release()
        } catch (_: Exception) {
        }
    }
}

class NoOpSoundPlayer(
    var prepareDelayMs: Long = 0L,
    var shouldFailPrepare: Boolean = false
) : SoundPlayer {
    private val _isPlaying = MutableStateFlow(false)
    override val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    val playedPresets = mutableListOf<SoundPreset>()
    var cancelCount = 0

    override suspend fun prepare(preset: SoundPreset): Boolean {
        if (prepareDelayMs > 0L) {
            delay(prepareDelayMs)
        }
        return !shouldFailPrepare
    }

    override fun playPrepared(
        sessionId: String,
        planId: String,
        stepIndex: Int,
        preset: SoundPreset,
        maxDurationMs: Int
    ) {
        if (preset != SoundPreset.NONE && maxDurationMs > 0) {
            playedPresets.add(preset)
            _isPlaying.value = true
        }
    }

    override fun cancelAll() {
        cancelCount++
        _isPlaying.value = false
    }
}
