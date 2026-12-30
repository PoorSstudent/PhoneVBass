package com.phonevbass.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Standalone real-time sine sweep player (`50..400 Hz`, `-14 dBFS`) and 0.8s L/R earpiece
 * test tone generator (`440 Hz`, `-16 dBFS`). Pre-fills 2 silent blocks before `track.play()`
 * to eliminate initial underruns, and enforces `ALLOW_CAPTURE_BY_NONE`.
 */
class SweepPlayer {
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val running = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)

    @Volatile
    private var targetFreqHz: Float = 130f

    @Volatile
    private var activeChannelMode: Int = 0 // 0=Stereo sweep, 1=Left test, 2=Right test

    @Volatile
    private var autoStopFramesRemaining: Int = -1

    @Volatile
    private var workerThread: Thread? = null

    fun start(freqHz: Float) {
        stop()
        targetFreqHz = sanitizeFreq(freqHz)
        activeChannelMode = 0
        autoStopFramesRemaining = -1
        launchWorker(threadName = "PhoneVBass-Sweep")
    }

    /** Plays a short click-free `440 Hz` (`-16 dBFS`, `0.8 s`) tone on Left (1) or Right (2). */
    fun playChannelTest(channel: Int) {
        stop()
        val ch = if (channel == 1 || channel == 2) channel else 0
        targetFreqHz = TEST_TONE_FREQ_HZ
        activeChannelMode = ch
        autoStopFramesRemaining = TEST_TONE_FRAMES
        launchWorker(threadName = "PhoneVBass-ChannelTest")
    }

    fun updateFrequency(freqHz: Float) {
        if (activeChannelMode == 0) {
            targetFreqHz = sanitizeFreq(freqHz)
        }
    }

    fun stop() {
        stopping.set(true)
        running.set(false)
        _isPlaying.value = false
        val t = workerThread
        workerThread = null
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun launchWorker(threadName: String) {
        stopping.set(false)
        running.set(true)
        _isPlaying.value = true
        val thread = Thread({ runLoop() }, threadName)
        workerThread = thread
        thread.start()
    }

    private fun runLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
        }

        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(BLOCK_FRAMES * CHANNELS * FLOAT_BYTES)

        val bufBytes = maxOf(minBuf, BLOCK_FRAMES * CHANNELS * FLOAT_BYTES * 4)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()

        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufBytes)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                return
            }

            val buffer = FloatArray(BLOCK_FRAMES * CHANNELS)
            // Pre-fill 2 silent blocks before play() to eliminate initial FastMixer warmup underrun.
            track.write(buffer, 0, buffer.size, AudioTrack.WRITE_NON_BLOCKING)
            track.write(buffer, 0, buffer.size, AudioTrack.WRITE_NON_BLOCKING)
            track.play()

            val channelMode = activeChannelMode
            val amplitude = if (channelMode == 0) SWEEP_AMPLITUDE else TEST_TONE_AMPLITUDE
            var currentFreq = targetFreqHz
            var phase = 0.0
            var env = 0f
            val fadeStep = 1f / (SAMPLE_RATE * 0.025f) // 25 ms click-free envelope
            var remaining = autoStopFramesRemaining

            while (running.get() || env > 0.0005f) {
                val target = targetFreqHz
                currentFreq += (target - currentFreq) * 0.20f

                phase = if (NativeDsp.isLoaded) {
                    try {
                        if (channelMode == 0) {
                            NativeDsp.nativeGenerateSweepTone(
                                currentFreq,
                                amplitude,
                                SAMPLE_RATE_F,
                                phase,
                                buffer,
                                BLOCK_FRAMES
                            )
                        } else {
                            NativeDsp.nativeGenerateChannelTestTone(
                                currentFreq,
                                amplitude,
                                SAMPLE_RATE_F,
                                channelMode,
                                phase,
                                buffer,
                                BLOCK_FRAMES
                            )
                        }
                    } catch (_: Throwable) {
                        generateFallbackSine(currentFreq, amplitude, channelMode, phase, buffer, BLOCK_FRAMES)
                    }
                } else {
                    generateFallbackSine(currentFreq, amplitude, channelMode, phase, buffer, BLOCK_FRAMES)
                }

                if (remaining >= 0) {
                    remaining -= BLOCK_FRAMES
                    if (remaining <= FADE_OUT_FRAMES) {
                        stopping.set(true)
                    }
                    if (remaining <= 0) {
                        running.set(false)
                    }
                }

                val targetEnv = if (stopping.get() || !running.get()) 0f else 1f
                for (i in 0 until BLOCK_FRAMES) {
                    env = if (env < targetEnv) {
                        (env + fadeStep).coerceAtMost(targetEnv)
                    } else {
                        (env - fadeStep).coerceAtLeast(targetEnv)
                    }
                    val idx = i * CHANNELS
                    buffer[idx] *= env
                    buffer[idx + 1] *= env
                }

                val written = track.write(buffer, 0, buffer.size, AudioTrack.WRITE_BLOCKING)
                if (written < 0) break
            }
        } catch (_: Throwable) {
            // Audio device lost or interrupted; exit cleanly.
        } finally {
            try {
                track?.pause()
                track?.flush()
            } catch (_: Throwable) {
            }
            try {
                track?.release()
            } catch (_: Throwable) {
            }
            running.set(false)
            stopping.set(false)
            _isPlaying.value = false
        }
    }

    private fun generateFallbackSine(
        freqHz: Float,
        amplitude: Float,
        channel: Int,
        phaseIn: Double,
        buffer: FloatArray,
        frames: Int
    ): Double {
        var phase = phaseIn
        val dPhase = 2.0 * PI * freqHz / SAMPLE_RATE.toDouble()
        val gainL = if (channel == 2) 0f else 1f
        val gainR = if (channel == 1) 0f else 1f
        for (i in 0 until frames) {
            val s = (sin(phase) * amplitude).toFloat()
            val idx = i * CHANNELS
            buffer[idx] = s * gainL
            buffer[idx + 1] = s * gainR
            phase += dPhase
            if (phase >= 2.0 * PI) phase -= 2.0 * PI
        }
        return phase
    }

    private fun sanitizeFreq(freqHz: Float): Float {
        if (!freqHz.isFinite()) return 130f
        return freqHz.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
    }

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val SAMPLE_RATE_F = 48000f
        private const val CHANNELS = 2
        private const val FLOAT_BYTES = 4
        private const val BLOCK_FRAMES = 256
        private const val MIN_FREQ_HZ = 50f
        private const val MAX_FREQ_HZ = 400f
        private const val TEST_TONE_FREQ_HZ = 440f
        private const val TEST_TONE_FRAMES = (SAMPLE_RATE * 0.8f).toInt()
        private const val FADE_OUT_FRAMES = (SAMPLE_RATE * 0.035f).toInt()
        // -14 dBFS sweep, -16 dBFS earpiece L/R test tone.
        private val SWEEP_AMPLITUDE = 10f.pow(-14f / 20f)
        private val TEST_TONE_AMPLITUDE = 10f.pow(-16f / 20f)
    }
}
