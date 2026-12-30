package com.phonevbass.audio

import java.nio.ByteBuffer

/**
 * Frozen JNI bridge to the zero-dependency Rust DSP shared library (`libphone_vbass.so`).
 * All native method signatures match `rust-core/src/lib.rs` verbatim.
 */
object NativeDsp {
    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    init {
        ensureLoaded()
    }

    @Synchronized
    fun ensureLoaded(explicitSoPath: String? = null): Boolean {
        if (isLoaded) return true
        return try {
            if (!explicitSoPath.isNullOrBlank()) {
                System.load(explicitSoPath)
            } else {
                System.loadLibrary("phone_vbass")
            }
            isLoaded = true
            loadError = null
            true
        } catch (t: UnsatisfiedLinkError) {
            isLoaded = false
            loadError = t.message ?: t.javaClass.simpleName
            false
        } catch (t: SecurityException) {
            isLoaded = false
            loadError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    @JvmStatic
    external fun nativeCreate(sampleRate: Float): Long

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    @JvmStatic
    external fun nativeReset(handle: Long)

    @JvmStatic
    external fun nativeGetVersion(): String

    @JvmStatic
    external fun nativeGetLatencySamples(handle: Long): Int

    @JvmStatic
    external fun nativeSetBypass(handle: Long, bypass: Boolean)

    @JvmStatic
    external fun nativeSetVbsEnabled(handle: Long, enabled: Boolean)

    @JvmStatic
    external fun nativeSetVbsParams(
        handle: Long,
        cutoffHz: Float,
        bassPct: Float,
        warmthPct: Float,
        isoAdptPct: Float,
        boxF0Hz: Float,
        protectDb: Float,
        ceilingDb: Float,
        asymMode: Int,
        asymHpfHz: Float
    )

    @JvmStatic
    external fun nativeSetToneMacro(
        handle: Long,
        bassDb: Float,
        midDb: Float,
        trebleDb: Float
    )

    @JvmStatic
    external fun nativeSetEq15(
        handle: Long,
        enabled: Boolean,
        preampDb: Float,
        gainsDb: FloatArray
    )

    @JvmStatic
    external fun nativeProcessInterleaved(
        handle: Long,
        buffer: FloatArray,
        frames: Int
    )

    @JvmStatic
    external fun nativeProcessDirectBuffer(
        handle: Long,
        directBuf: ByteBuffer,
        frames: Int,
        preGain: Float
    ): Float

    @JvmStatic
    external fun nativeGenerateSweepTone(
        freqHz: Float,
        amplitude: Float,
        sampleRate: Float,
        phaseIn: Double,
        buffer: FloatArray,
        frames: Int
    ): Double

    @JvmStatic
    external fun nativeGenerateChannelTestTone(
        freqHz: Float,
        amplitude: Float,
        sampleRate: Float,
        channel: Int,
        phaseIn: Double,
        buffer: FloatArray,
        frames: Int
    ): Double

    @JvmStatic
    external fun nativeGetTelemetry(
        handle: Long,
        out4: FloatArray
    )
}
