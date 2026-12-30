package com.phonevbass.audio

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.phonevbass.MainActivity
import com.phonevbass.model.DspConfig
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Pure-JVM audio buffering helpers (extracted for standalone JUnit verification without Android runtime).
 */
internal object AudioLoopMath {
    const val CHANNELS = 2
    const val BLOCK_FRAMES = 512 // 10.67 ms (93.75 wakeups/sec)
    const val PREFILL_TARGET_FRAMES = BLOCK_FRAMES * 3 // 1536 frames = 32 ms
    const val FADE_IN_FRAMES = 96 // 2 ms @ 48 kHz

    fun computePrefillFrames(trackBufferFrames: Int, blockFrames: Int): Int {
        val maxSafe = (trackBufferFrames - blockFrames).coerceAtLeast(blockFrames)
        return minOf(PREFILL_TARGET_FRAMES, maxSafe)
    }

    fun writeAllBytes(
        totalBytes: Int,
        writeStep: (remainingBytes: Int) -> Int
    ): Int {
        var writtenTotal = 0
        var zeroRetries = 0
        while (writtenTotal < totalBytes) {
            val n = writeStep(totalBytes - writtenTotal)
            if (n < 0) return n
            if (n == 0) {
                zeroRetries += 1
                if (zeroRetries > 20) return writtenTotal
                continue
            }
            zeroRetries = 0
            writtenTotal += n
        }
        return writtenTotal
    }

    fun applyFadeIn(
        floatView: FloatBuffer,
        frames: Int,
        fadeFrames: Int = FADE_IN_FRAMES
    ) {
        val count = minOf(frames, fadeFrames)
        if (count <= 0) return
        val denom = count.toFloat()
        for (i in 0 until count) {
            val g = i.toFloat() / denom
            val idx = i * CHANNELS
            floatView.put(idx, floatView.get(idx) * g)
            floatView.put(idx + 1, floatView.get(idx + 1) * g)
        }
    }
}

/**
 * Android 10-17 ultra-low-power rootless global audio processing foreground service:
 * - Zero-copy `DirectByteBuffer` + `512`-frame (`10.67 ms`) RT loop (`93.75` wakeups/sec).
 * - Event-driven `SessionMuter` via `AudioPlaybackCallback` (no `750 ms` shell polling,
 *   pre-attaches mute hooks across `paused`, handles `2..12 ch` multichannel).
 * - Deep hardware sleep after `1.5 s` of silence (`AudioTrack.pause() + flush()` releases
 *   FastMixer & Smart-PA; DSP skipped), with instant `0 ms` wake on either playback callback
 *   or the very first non-silent captured block.
 * - Foreground-only UI telemetry (zero background wakeups when UI is not visible).
 */
class CaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var sessionMuter: SessionMuter? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var usingPcm16Capture = false
    private var nativeHandle: Long = 0L

    private var exclusiveMode = false
    private var policyEngine: IAudioPolicyEngine? = null
    private var pipeReadFd: ParcelFileDescriptor? = null
    private var pipeReadStream: FileInputStream? = null
    private val appDeathToken = Binder()
    private val policyIpcExecutor = Executors.newSingleThreadExecutor()

    private val running = AtomicBoolean(false)
    private val cleanedUp = AtomicBoolean(false)
    private val audioAsleep = AtomicBoolean(false)
    private val wakeRequested = AtomicBoolean(false)
    private val trackPlaying = AtomicBoolean(false)

    @Volatile
    private var activeExcludedPackages: Set<String> = emptySet()

    @Volatile
    private var exclusionRestartRequired = false

    @Volatile
    private var masterBypassed = false

    @Volatile
    private var multichannelActive = false

    @Volatile
    private var lastNotifState: String = ""

    @Volatile
    private var lastNotifAtMs: Long = 0L

    private var rtThread: Thread? = null
    private var syncThread: HandlerThread? = null
    private var syncHandler: Handler? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val telemetryScratch = FloatArray(4)

    private val sanitySweepRunnable = object : Runnable {
        override fun run() {
            if (!running.get() || audioAsleep.get()) return
            val sync = sessionMuter?.syncSessions() ?: SessionMuter.SyncResult(0, 0, false)
            multichannelActive = sync.multichannelActive
            if (uiVisible.get()) {
                pushTelemetrySnapshot(sync)
            }
            syncHandler?.postDelayed(this, SANITY_SWEEP_INTERVAL_MS)
        }
    }

    private val telemetryRunnable = object : Runnable {
        override fun run() {
            if (!running.get() || !uiVisible.get()) return
            val sync = sessionMuter?.getLastCounts() ?: SessionMuter.SyncResult(0, 0, false)
            pushTelemetrySnapshot(sync)
            mainHandler.postDelayed(this, TELEMETRY_INTERVAL_MS)
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopLoopAndCleanup(reasonZh = "系统已停止音频捕获", reasonEn = "Capture stopped by system")
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureNotificationChannel()
        sessionMuter = SessionMuter(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopLoopAndCleanup(reasonZh = "已停止", reasonEn = "Stopped")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                AudioEngineController.updateConfig { it.copy(masterEnabled = !it.masterEnabled) }
                updateNotification(force = true)
                return START_NOT_STICKY
            }
            ACTION_START_EXCLUSIVE -> {
                // Uses mediaPlayback FGS type — NO MediaProjection prompt or screen-cast icon!
                startForegroundCompat(buildNotification(), useMediaProjection = false)
                if (running.get() && exclusiveMode) {
                    applyConfigInternal(AudioEngineController.config.value)
                    updateNotification(force = false)
                    return START_NOT_STICKY
                }
                cleanedUp.set(false)
                startExclusivePipeline()
                return START_NOT_STICKY
            }
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (intent != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            }
        } else {
            null
        }

        // Android 14+ STRICT ORDER: startForeground(mediaProjection) MUST run BEFORE getMediaProjection().
        startForegroundCompat(buildNotification(), useMediaProjection = true)

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            AudioEngineController.onServiceError(
                reasonZh = "未获得内录授权",
                reasonEn = "MediaProjection permission denied"
            )
            stopLoopAndCleanup("未获得内录授权", "MediaProjection permission denied")
            stopSelf()
            return START_NOT_STICKY
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            AudioEngineController.onServiceError(
                reasonZh = "缺少录音权限（用于内部音频捕获），请在应用权限中允许",
                reasonEn = "Missing RECORD_AUDIO permission required for playback capture"
            )
            stopLoopAndCleanup("缺少录音权限", "Missing RECORD_AUDIO permission")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!NativeDsp.isLoaded) {
            val detail = NativeDsp.loadError ?: "unknown"
            AudioEngineController.onServiceError(
                reasonZh = "原生 DSP 核心未加载：$detail",
                reasonEn = "Native DSP core failed to load: $detail"
            )
            stopLoopAndCleanup("DSP 核心未加载", "Native DSP unavailable")
            stopSelf()
            return START_NOT_STICKY
        }

        if (running.get()) {
            applyConfigInternal(AudioEngineController.config.value)
            updateNotification(force = false)
            return START_NOT_STICKY
        }

        cleanedUp.set(false)
        startPipeline(resultCode, resultData)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopLoopAndCleanup(reasonZh = "未启动", reasonEn = "Stopped")
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startExclusivePipeline() {
        val cfg = AudioEngineController.config.value.clamped()
        activeExcludedPackages = cfg.excludedPackages
        exclusionRestartRequired = false
        masterBypassed = !cfg.masterEnabled
        exclusiveMode = true
        audioAsleep.set(false)
        wakeRequested.set(false)
        trackPlaying.set(false)

        if (!NativeDsp.isLoaded) {
            fallbackToMediaProjection("ERR:native_dsp_missing")
            return
        }

        val handle = try {
            NativeDsp.nativeCreate(SAMPLE_RATE_F)
        } catch (t: Throwable) {
            fallbackToMediaProjection("ERR:native_create:${t.javaClass.simpleName}")
            return
        }
        if (handle == 0L) {
            fallbackToMediaProjection("ERR:native_handle_null")
            return
        }
        nativeHandle = handle
        pushConfigToNative(handle, cfg)

        val track = createAudioTrack()
        if (track == null) {
            fallbackToMediaProjection("ERR:app_audio_track_init")
            return
        }
        audioTrack = track

        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (t: Throwable) {
            fallbackToMediaProjection("ERR:create_pipe:${t.javaClass.simpleName}")
            return
        }
        val readFd = pipe[0]
        val writeFd = pipe[1]
        pipeReadFd = readFd
        pipeReadStream = FileInputStream(readFd.fileDescriptor)

        val appUid = Process.myUid()
        val excludedUids = resolveExcludedUids(cfg.excludedPackages).toIntArray()

        ShizukuBridge.bindAudioPolicyService(this) { engine ->
            if (cleanedUp.get()) {
                try {
                    writeFd.close()
                } catch (_: Throwable) {
                }
                return@bindAudioPolicyService
            }
            if (engine == null) {
                try {
                    writeFd.close()
                } catch (_: Throwable) {
                }
                Log.e(TAG, "Shizuku AudioPolicyUserService bind failed")
                fallbackToMediaProjection("ERR:bind_failed")
                return@bindAudioPolicyService
            }
            policyEngine = engine
            policyIpcExecutor.execute {
                val res = try {
                    engine.startCapture(appUid, excludedUids, writeFd, appDeathToken)
                } catch (t: Throwable) {
                    "ERR:${t.javaClass.simpleName}:${t.message.orEmpty()}"
                } finally {
                    // Close host copy of write end so EOF triggers immediately if UserService dies.
                    try {
                        writeFd.close()
                    } catch (_: Throwable) {
                    }
                }
                if (cleanedUp.get()) return@execute
                mainHandler.post {
                    if (cleanedUp.get()) return@post
                    if (res.startsWith("OK:")) {
                        usingPcm16Capture = (res == "OK:PCM16")
                        if (masterBypassed) {
                            policyIpcExecutor.execute {
                                try {
                                    engine.setPolicyPaused(true)
                                } catch (_: Throwable) {
                                }
                            }
                        }
                        running.set(true)
                        val prefillTarget = AudioLoopMath.computePrefillFrames(track.bufferSizeInFrames, BLOCK_FRAMES)
                        Log.i(
                            TAG,
                            "Exclusive pipe started: format=$res track(bufFrames=${track.bufferSizeInFrames}, perfMode=${track.performanceMode}, session=${track.audioSessionId}, prefill=$prefillTarget)"
                        )
                        AudioEngineController.onServiceStateChanged(
                            capturing = true,
                            exclusionRestartNeeded = false,
                            exclusiveLoopbackActive = true
                        )
                        updateNotification(force = true)
                        updateTelemetryTimer()

                        val rt = Thread({ runAudioLoop() }, "PhoneVBass-RT")
                        rtThread = rt
                        rt.start()
                    } else {
                        Log.e(TAG, "Exclusive AudioPolicy failed: $res")
                        fallbackToMediaProjection(res)
                    }
                }
            }
        }
    }

    private fun fallbackToMediaProjection(reason: String) {
        AudioEngineController.onExclusiveFallback(reason)
        stopLoopAndCleanup(
            reasonZh = "独占路由失败 ($reason)，已切换内录",
            reasonEn = "Exclusive failed ($reason); falling back"
        )
        AudioEngineController.triggerFallbackToMediaProjection()
        stopSelf()
    }

    private fun startPipeline(resultCode: Int, resultData: Intent) {
        exclusiveMode = false
        val cfg = AudioEngineController.config.value.clamped()
        activeExcludedPackages = cfg.excludedPackages
        exclusionRestartRequired = false
        masterBypassed = !cfg.masterEnabled
        audioAsleep.set(false)
        wakeRequested.set(false)
        trackPlaying.set(false)

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            mgr.getMediaProjection(resultCode, resultData)
        } catch (t: Throwable) {
            AudioEngineController.onServiceError(
                reasonZh = "无法启动内录：${t.javaClass.simpleName}",
                reasonEn = "Failed to acquire MediaProjection: ${t.javaClass.simpleName}"
            )
            stopLoopAndCleanup("无法启动内录", "MediaProjection failed")
            stopSelf()
            return
        }

        if (projection == null) {
            AudioEngineController.onServiceError("无法获取内录会话", "MediaProjection returned null")
            stopLoopAndCleanup("无法获取内录会话", "MediaProjection returned null")
            stopSelf()
            return
        }

        mediaProjection = projection
        projection.registerCallback(projectionCallback, mainHandler)

        val handle = try {
            NativeDsp.nativeCreate(SAMPLE_RATE_F)
        } catch (t: Throwable) {
            AudioEngineController.onServiceError(
                reasonZh = "DSP 初始化失败：${t.javaClass.simpleName}",
                reasonEn = "DSP init failed: ${t.javaClass.simpleName}"
            )
            stopLoopAndCleanup("DSP 初始化失败", "DSP init failed")
            stopSelf()
            return
        }
        if (handle == 0L) {
            AudioEngineController.onServiceError("DSP 句柄为空", "Native DSP returned null handle")
            stopLoopAndCleanup("DSP 句柄为空", "DSP init failed")
            stopSelf()
            return
        }
        nativeHandle = handle
        pushConfigToNative(handle, cfg)

        val recordPair = createAudioRecord(projection, cfg.excludedPackages)
        if (recordPair == null) {
            AudioEngineController.onServiceError(
                reasonZh = "创建内部音频捕获失败，请确认设备支持 AudioPlaybackCapture",
                reasonEn = "Failed to initialize AudioPlaybackCapture"
            )
            stopLoopAndCleanup("音频捕获初始化失败", "AudioRecord init failed")
            stopSelf()
            return
        }
        audioRecord = recordPair.first
        usingPcm16Capture = recordPair.second

        val track = createAudioTrack()
        if (track == null) {
            AudioEngineController.onServiceError(
                reasonZh = "创建低延迟音频输出失败",
                reasonEn = "Failed to initialize low-latency AudioTrack"
            )
            stopLoopAndCleanup("音频输出初始化失败", "AudioTrack init failed")
            stopSelf()
            return
        }
        audioTrack = track

        val ht = HandlerThread("PhoneVBass-SessionSync", Process.THREAD_PRIORITY_URGENT_AUDIO)
        ht.start()
        val handler = Handler(ht.looper)
        syncThread = ht
        syncHandler = handler

        val muter = sessionMuter
        muter?.setExcludedPackages(cfg.excludedPackages)
        muter?.setMuteEnabled(cfg.masterEnabled)
        muter?.start(
            handler = handler,
            onSyncComplete = { sync ->
                multichannelActive = sync.multichannelActive
                if (uiVisible.get()) {
                    mainHandler.post { pushTelemetrySnapshot(sync) }
                }
            },
            onMediaStarted = {
                // Pre-wake AudioTrack immediately before captured audio hits the RT loop.
                wakeRequested.set(true)
                scheduleSanitySweepIfAwake()
            }
        )

        try {
            audioRecord?.startRecording()
        } catch (t: Throwable) {
            AudioEngineController.onServiceError(
                reasonZh = "音频流启动失败：${t.javaClass.simpleName}",
                reasonEn = "Audio stream start failed: ${t.javaClass.simpleName}"
            )
            stopLoopAndCleanup("音频流启动失败", "Audio stream start failed")
            stopSelf()
            return
        }

        val rec = audioRecord!!
        val prefillTarget = AudioLoopMath.computePrefillFrames(track.bufferSizeInFrames, BLOCK_FRAMES)
        Log.i(
            TAG,
            "Pipeline started: record(enc=${if (usingPcm16Capture) "PCM_16" else "PCM_FLOAT"}, bufFrames=${rec.bufferSizeInFrames}, session=${rec.audioSessionId}, sr=${rec.sampleRate}) " +
                "track(bufFrames=${track.bufferSizeInFrames}, perfMode=${track.performanceMode}, session=${track.audioSessionId}, sr=${track.sampleRate}, prefill=$prefillTarget)"
        )

        running.set(true)
        AudioEngineController.onServiceStateChanged(capturing = true, exclusionRestartNeeded = false)
        updateNotification(force = true)
        scheduleSanitySweepIfAwake()
        updateTelemetryTimer()

        val rt = Thread({ runAudioLoop() }, "PhoneVBass-RT")
        rtThread = rt
        rt.start()
    }

    private fun createAudioRecord(
        projection: MediaProjection,
        excludedPackages: Set<String>
    ): Pair<AudioRecord, Boolean>? {
        val captureBuilder = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            // STRICT self-exclusion to guarantee zero audio feedback loops.
            .excludeUid(Process.myUid())

        for (uid in resolveExcludedUids(excludedPackages)) {
            if (uid != Process.myUid()) {
                captureBuilder.excludeUid(uid)
            }
        }
        val captureConfig = captureBuilder.build()

        val floatRecord = tryBuildRecord(captureConfig, AudioFormat.ENCODING_PCM_FLOAT, FLOAT_BYTES)
        if (floatRecord != null) return floatRecord to false

        val pcm16Record = tryBuildRecord(captureConfig, AudioFormat.ENCODING_PCM_16BIT, SHORT_BYTES)
        if (pcm16Record != null) return pcm16Record to true

        return null
    }

    private fun tryBuildRecord(
        captureConfig: AudioPlaybackCaptureConfiguration,
        encoding: Int,
        bytesPerSample: Int
    ): AudioRecord? {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                encoding
            ).coerceAtLeast(BLOCK_FRAMES * CHANNELS * bytesPerSample)
            val targetBuf = RECORD_BUFFER_FRAMES * CHANNELS * bytesPerSample
            val bufBytes = maxOf(minBuf, targetBuf)

            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .setEncoding(encoding)
                .build()

            val rec = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufBytes)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()

            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                rec
            } else {
                rec.release()
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun createAudioTrack(): AudioTrack? {
        return try {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(BLOCK_FRAMES * CHANNELS * FLOAT_BYTES)
            val targetBuf = TRACK_BUFFER_FRAMES * CHANNELS * FLOAT_BYTES
            val bufBytes = maxOf(minBuf, targetBuf)

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                // DOUBLE feedback-loop protection alongside excludeUid(myUid).
                .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
                .build()

            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufBytes)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            if (track.state == AudioTrack.STATE_INITIALIZED) {
                track
            } else {
                track.release()
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun runAudioLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
        }

        // Single pre-allocated zero-copy DirectByteBuffer (zero GC, zero array pinning).
        val directBuf = ByteBuffer
            .allocateDirect(BLOCK_FRAMES * CHANNELS * FLOAT_BYTES)
            .order(ByteOrder.nativeOrder())
        val silenceBuf = ByteBuffer
            .allocateDirect(BLOCK_FRAMES * CHANNELS * FLOAT_BYTES)
            .order(ByteOrder.nativeOrder())
        val floatView = directBuf.asFloatBuffer()
        val fadeBuf = ByteBuffer
            .allocateDirect(FADE_OUT_FRAMES * CHANNELS * FLOAT_BYTES)
            .order(ByteOrder.nativeOrder())
        val fadeView = fadeBuf.asFloatBuffer()
        val carryBytes = ByteArray(FRAME_BYTES_FLOAT)
        var carryCount = 0
        val pipeBytes = if (exclusiveMode) {
            ByteArray(BLOCK_FRAMES * if (usingPcm16Capture) FRAME_BYTES_PCM16 else FRAME_BYTES_FLOAT)
        } else {
            null
        }
        val pcm16Buf = if (usingPcm16Capture && !exclusiveMode) {
            ShortArray(BLOCK_FRAMES * CHANNELS)
        } else {
            null
        }

        var silentFrames = 0
        var lastOutL = 0f
        var lastOutR = 0f
        var needFadeIn = false
        var prefillSilencePending = true
        var lastUnderrunCount = safeUnderrunCount(audioTrack)
        var blocksSinceDiag = 0

        while (running.get()) {
            val trk = audioTrack ?: break
            val handle = nativeHandle

            val frames: Int
            var pcm16Peak = 0f

            if (exclusiveMode) {
                val stream = pipeReadStream ?: break
                val buf = pipeBytes ?: break
                val frameBytes = if (usingPcm16Capture) FRAME_BYTES_PCM16 else FRAME_BYTES_FLOAT
                val maxRead = buf.size - carryCount
                val readBytes = try {
                    stream.read(buf, carryCount, maxRead)
                } catch (_: Throwable) {
                    -1
                }
                if (readBytes < 0) {
                    if (running.get()) {
                        Log.w(TAG, "Exclusive pipe EOF; stopping CaptureService")
                    }
                    break
                }
                if (readBytes == 0) continue
                val totalBytes = carryCount + readBytes
                val rem = totalBytes % frameBytes
                if (rem != 0) {
                    val alignedBytes = totalBytes - rem
                    for (i in 0 until rem) {
                        carryBytes[i] = buf[alignedBytes + i]
                    }
                    carryCount = rem
                } else {
                    carryCount = 0
                }
                frames = totalBytes / frameBytes
                if (frames <= 0) continue
                if (!usingPcm16Capture) {
                    directBuf.clear()
                    directBuf.put(buf, 0, frames * FRAME_BYTES_FLOAT)
                } else {
                    val scale = 1.0f / 32768.0f
                    val totalSamples = frames * CHANNELS
                    for (i in 0 until totalSamples) {
                        val bi = i * 2
                        val lo = buf[bi].toInt() and 0xFF
                        val hi = buf[bi + 1].toInt()
                        val sample = ((hi shl 8) or lo).toShort()
                        val v = sample.toFloat() * scale
                        val av = abs(v)
                        if (av > pcm16Peak) pcm16Peak = av
                        floatView.put(i, v)
                    }
                }
                if (carryCount > 0) {
                    for (i in 0 until carryCount) {
                        buf[i] = carryBytes[i]
                    }
                }
            } else {
                val rec = audioRecord ?: break
                if (!usingPcm16Capture) {
                    directBuf.clear()
                    val maxReadBytes = directBuf.capacity() - carryCount
                    val readBytes = rec.read(directBuf, maxReadBytes, AudioRecord.READ_BLOCKING)
                    if (readBytes < 0) break
                    if (readBytes == 0) continue
                    if (carryCount > 0) {
                        // Android AudioRecord.read(ByteBuffer) writes at byte 0; shift right only on rare odd reads.
                        for (i in readBytes - 1 downTo 0) {
                            directBuf.put(carryCount + i, directBuf.get(i))
                        }
                        for (i in 0 until carryCount) {
                            directBuf.put(i, carryBytes[i])
                        }
                    }
                    val totalBytes = carryCount + readBytes
                    val rem = totalBytes % FRAME_BYTES_FLOAT
                    if (rem != 0) {
                        val alignedBytes = totalBytes - rem
                        Log.w(TAG, "Non-frame-aligned AudioRecord read: readBytes=$readBytes rem=$rem")
                        for (i in 0 until rem) {
                            carryBytes[i] = directBuf.get(alignedBytes + i)
                        }
                        carryCount = rem
                    } else {
                        carryCount = 0
                    }
                    frames = totalBytes / FRAME_BYTES_FLOAT
                } else {
                    val sBuf = pcm16Buf ?: break
                    val readSamples = rec.read(sBuf, 0, sBuf.size, AudioRecord.READ_BLOCKING)
                    if (readSamples < 0) break
                    if (readSamples == 0) continue
                    frames = readSamples / CHANNELS
                    if (frames <= 0) continue
                    val scale = 1.0f / 32768.0f
                    floatView.clear()
                    val totalSamples = frames * CHANNELS
                    for (i in 0 until totalSamples) {
                        val v = sBuf[i].toFloat() * scale
                        val av = abs(v)
                        if (av > pcm16Peak) pcm16Peak = av
                        floatView.put(i, v)
                    }
                }
            }

            if (frames <= 0) continue

            // When master switch is OFF, SessionMuter releases all mutes so dry audio plays direct.
            if (masterBypassed) {
                if (!audioAsleep.get()) {
                    enterDeepSleep(trk, handle, fadeBuf, fadeView, lastOutL, lastOutR)
                    lastOutL = 0f
                    lastOutR = 0f
                }
                continue
            }

            val wakeSignal = wakeRequested.compareAndSet(true, false)

            if (audioAsleep.get()) {
                val hasAudio = if (wakeSignal) {
                    true
                } else if (usingPcm16Capture) {
                    pcm16Peak >= SILENCE_THRESHOLD
                } else {
                    hasNonSilentSample(floatView, frames * CHANNELS)
                }
                if (!hasAudio) {
                    continue
                }
                // Wake with a 2 ms fade-in + pre-fill cushion before track.play().
                audioAsleep.set(false)
                silentFrames = 0
                needFadeIn = true
                prefillSilencePending = true
                if (!wakeSignal && !exclusiveMode) {
                    syncHandler?.post {
                        val sync = sessionMuter?.syncSessions() ?: SessionMuter.SyncResult(0, 0, false)
                        multichannelActive = sync.multichannelActive
                        if (uiVisible.get()) {
                            mainHandler.post { pushTelemetrySnapshot(sync) }
                        }
                    }
                }
                scheduleSanitySweepIfAwake()
            }

            val preGain = if (multichannelActive) PRE_GAIN_MULTICHANNEL else PRE_GAIN_STEREO
            val inputPeak = if (handle != 0L) {
                directBuf.position(0)
                directBuf.limit(frames * FRAME_BYTES_FLOAT)
                NativeDsp.nativeProcessDirectBuffer(handle, directBuf, frames, preGain)
            } else {
                0f
            }

            if (needFadeIn) {
                AudioLoopMath.applyFadeIn(floatView, frames, FADE_IN_FRAMES)
                needFadeIn = false
            }

            if (frames > 0) {
                val lastIdx = (frames - 1) * CHANNELS
                lastOutL = floatView.get(lastIdx)
                lastOutR = floatView.get(lastIdx + 1)
            }

            val byteCount = frames * FRAME_BYTES_FLOAT

            if (!trackPlaying.get()) {
                val prefillTarget = AudioLoopMath.computePrefillFrames(trk.bufferSizeInFrames, BLOCK_FRAMES)
                if (prefillSilencePending) {
                    val silenceFramesToPrime = (prefillTarget - frames).coerceAtLeast(0)
                    var primed = 0
                    while (primed < silenceFramesToPrime) {
                        val chunkFrames = minOf(BLOCK_FRAMES, silenceFramesToPrime - primed)
                        val chunkBytes = chunkFrames * FRAME_BYTES_FLOAT
                        silenceBuf.position(0)
                        silenceBuf.limit(chunkBytes)
                        val n = trk.write(silenceBuf, chunkBytes, AudioTrack.WRITE_NON_BLOCKING)
                        if (n <= 0) break
                        primed += n / FRAME_BYTES_FLOAT
                    }
                    prefillSilencePending = false
                }
                directBuf.position(0)
                directBuf.limit(byteCount)
                val wFirst = trk.write(directBuf, byteCount, AudioTrack.WRITE_NON_BLOCKING)
                try {
                    trk.play()
                    trackPlaying.set(true)
                } catch (_: Throwable) {
                    break
                }
                if (wFirst < 0) break
                if (wFirst < byteCount) {
                    val remWritten = writeDirectBufferAll(trk, directBuf, wFirst, byteCount)
                    if (remWritten < 0) break
                }
            } else {
                val written = writeDirectBufferAll(trk, directBuf, 0, byteCount)
                if (written < 0) break
            }

            blocksSinceDiag += 1
            if (blocksSinceDiag >= UNDERRUN_CHECK_EVERY_BLOCKS) {
                blocksSinceDiag = 0
                val curUnderruns = safeUnderrunCount(trk)
                if (curUnderruns > lastUnderrunCount) {
                    Log.w(
                        TAG,
                        "AudioTrack underrun +${curUnderruns - lastUnderrunCount} (total=$curUnderruns, bufFrames=${trk.bufferSizeInFrames}, multiCh=$multichannelActive)"
                    )
                    lastUnderrunCount = curUnderruns
                }
            }

            if (inputPeak >= SILENCE_THRESHOLD || wakeSignal) {
                silentFrames = 0
            } else {
                silentFrames += frames
                if (silentFrames >= SLEEP_AFTER_FRAMES) {
                    silentFrames = 0
                    enterDeepSleep(trk, handle, fadeBuf, fadeView, lastOutL, lastOutR)
                    lastOutL = 0f
                    lastOutR = 0f
                }
            }
        }
    }

    private fun writeDirectBufferAll(
        track: AudioTrack,
        buffer: ByteBuffer,
        startOffsetBytes: Int,
        totalBytes: Int
    ): Int {
        var offset = startOffsetBytes
        return AudioLoopMath.writeAllBytes(totalBytes - startOffsetBytes) { remaining ->
            buffer.position(offset)
            buffer.limit(totalBytes)
            val n = track.write(buffer, remaining, AudioTrack.WRITE_BLOCKING)
            if (n > 0) {
                offset += n
            }
            n
        }
    }

    private fun safeUnderrunCount(track: AudioTrack?): Int {
        if (track == null) return 0
        return try {
            track.underrunCount
        } catch (_: Throwable) {
            0
        }
    }

    private fun hasNonSilentSample(floatView: java.nio.FloatBuffer, sampleCount: Int): Boolean {
        for (i in 0 until sampleCount) {
            if (abs(floatView.get(i)) >= SILENCE_THRESHOLD) {
                return true
            }
        }
        return false
    }

    private fun enterDeepSleep(
        track: AudioTrack,
        handle: Long,
        fadeBuf: ByteBuffer,
        fadeView: java.nio.FloatBuffer,
        lastOutL: Float,
        lastOutR: Float
    ) {
        audioAsleep.set(true)
        syncHandler?.removeCallbacks(sanitySweepRunnable)
        if (trackPlaying.get() && (abs(lastOutL) >= 1e-6f || abs(lastOutR) >= 1e-6f)) {
            for (i in 0 until FADE_OUT_FRAMES) {
                val g = 1.0f - (i.toFloat() / FADE_OUT_FRAMES.toFloat())
                val idx = i * CHANNELS
                fadeView.put(idx, lastOutL * g)
                fadeView.put(idx + 1, lastOutR * g)
            }
            try {
                writeDirectBufferAll(track, fadeBuf, 0, FADE_OUT_FRAMES * FRAME_BYTES_FLOAT)
            } catch (_: Throwable) {
            }
        }
        trackPlaying.set(false)
        try {
            track.pause()
            track.flush()
        } catch (_: Throwable) {
        }
        if (handle != 0L && NativeDsp.isLoaded) {
            try {
                NativeDsp.nativeReset(handle)
            } catch (_: Throwable) {
            }
        }
    }

    private fun scheduleSanitySweepIfAwake() {
        val h = syncHandler ?: return
        if (!running.get() || audioAsleep.get()) return
        h.removeCallbacks(sanitySweepRunnable)
        h.postDelayed(sanitySweepRunnable, SANITY_SWEEP_INTERVAL_MS)
    }

    private fun updateTelemetryTimer() {
        mainHandler.removeCallbacks(telemetryRunnable)
        if (running.get() && uiVisible.get()) {
            mainHandler.post(telemetryRunnable)
        }
    }

    private fun pushTelemetrySnapshot(sync: SessionMuter.SyncResult) {
        val handle = nativeHandle
        if (handle != 0L && NativeDsp.isLoaded && !audioAsleep.get()) {
            try {
                NativeDsp.nativeGetTelemetry(handle, telemetryScratch)
            } catch (_: Throwable) {
            }
        } else {
            telemetryScratch[0] = -96f
            telemetryScratch[1] = -96f
            telemetryScratch[2] = 0f
            telemetryScratch[3] = 0f
        }
        AudioEngineController.onTelemetryUpdated(
            activeSessionsCount = if (exclusiveMode) 0 else sync.activeSessionsCount,
            mutedSessionsCount = if (exclusiveMode) 0 else sync.mutedSessionsCount,
            inPeakDb = telemetryScratch[0],
            outPeakDb = telemetryScratch[1],
            gr4aDb = telemetryScratch[2],
            exclusionRestartNeeded = exclusionRestartRequired,
            exclusiveLoopbackActive = exclusiveMode
        )
    }

    private fun applyConfigInternal(rawConfig: DspConfig) {
        val cfg = rawConfig.clamped()
        val wasBypassed = masterBypassed
        masterBypassed = !cfg.masterEnabled

        if (exclusiveMode) {
            val engine = policyEngine
            if (wasBypassed != masterBypassed && engine != null) {
                val nowPaused = masterBypassed
                policyIpcExecutor.execute {
                    try {
                        engine.setPolicyPaused(nowPaused)
                    } catch (_: Throwable) {
                    }
                }
                if (nowPaused) {
                    audioAsleep.set(true)
                    trackPlaying.set(false)
                    try {
                        audioTrack?.pause()
                        audioTrack?.flush()
                    } catch (_: Throwable) {
                    }
                    val h = nativeHandle
                    if (h != 0L && NativeDsp.isLoaded) {
                        try {
                            NativeDsp.nativeReset(h)
                        } catch (_: Throwable) {
                        }
                    }
                } else {
                    wakeRequested.set(true)
                }
            }
            if (cfg.excludedPackages != activeExcludedPackages && running.get()) {
                exclusionRestartRequired = true
            }
            val handle = nativeHandle
            if (handle != 0L && NativeDsp.isLoaded) {
                pushConfigToNative(handle, cfg)
            }
            updateNotification(force = false)
            return
        }

        val muter = sessionMuter
        muter?.setExcludedPackages(cfg.excludedPackages)
        muter?.setMuteEnabled(cfg.masterEnabled)

        if (wasBypassed && cfg.masterEnabled) {
            wakeRequested.set(true)
            syncHandler?.post {
                val sync = muter?.syncSessions() ?: SessionMuter.SyncResult(0, 0, false)
                multichannelActive = sync.multichannelActive
                if (uiVisible.get()) {
                    mainHandler.post { pushTelemetrySnapshot(sync) }
                }
            }
        }

        if (cfg.excludedPackages != activeExcludedPackages && running.get()) {
            exclusionRestartRequired = true
            AudioEngineController.onTelemetryUpdated(
                activeSessionsCount = muter?.getLastCounts()?.activeSessionsCount ?: 0,
                mutedSessionsCount = muter?.getLastCounts()?.mutedSessionsCount ?: 0,
                inPeakDb = AudioEngineController.uiState.value.inPeakDb,
                outPeakDb = AudioEngineController.uiState.value.outPeakDb,
                gr4aDb = AudioEngineController.uiState.value.gr4aDb,
                exclusionRestartNeeded = true
            )
        }

        val handle = nativeHandle
        if (handle != 0L && NativeDsp.isLoaded) {
            pushConfigToNative(handle, cfg)
        }
        updateNotification(force = false)
    }

    private fun pushConfigToNative(handle: Long, cfg: DspConfig) {
        try {
            NativeDsp.nativeSetBypass(handle, !cfg.masterEnabled)
            NativeDsp.nativeSetVbsEnabled(handle, cfg.vbassEnabled)
            NativeDsp.nativeSetVbsParams(
                handle = handle,
                cutoffHz = cfg.cutoffHz,
                bassPct = cfg.bassPct,
                warmthPct = cfg.warmthPct,
                isoAdptPct = cfg.isoAdptPct,
                boxF0Hz = cfg.boxF0Hz,
                protectDb = cfg.protectDb,
                ceilingDb = cfg.ceilingDb,
                asymMode = cfg.asymMode,
                asymHpfHz = cfg.asymHpfHz
            )
            NativeDsp.nativeSetToneMacro(
                handle = handle,
                bassDb = cfg.toneBassDb,
                midDb = cfg.toneMidDb,
                trebleDb = cfg.toneTrebleDb
            )
            val bands = FloatArray(DspConfig.EQ_BAND_COUNT) { idx ->
                cfg.eqBandsDb.getOrElse(idx) { 0f }
            }
            NativeDsp.nativeSetEq15(
                handle = handle,
                enabled = cfg.eqEnabled,
                preampDb = cfg.eqPreampDb,
                gainsDb = bands
            )
        } catch (_: Throwable) {
        }
    }

    private fun stopLoopAndCleanup(reasonZh: String, reasonEn: String) {
        if (!cleanedUp.compareAndSet(false, true)) return
        running.set(false)
        audioAsleep.set(false)
        trackPlaying.set(false)
        mainHandler.removeCallbacks(telemetryRunnable)
        syncHandler?.removeCallbacks(sanitySweepRunnable)

        // Release all DynamicsProcessing mute hooks FIRST to guarantee zero stuck silence.
        try {
            sessionMuter?.stop()
        } catch (_: Throwable) {
        }

        val rec = audioRecord
        val trk = audioTrack
        audioRecord = null
        audioTrack = null

        try {
            rec?.stop()
        } catch (_: Throwable) {
        }
        try {
            trk?.pause()
            trk?.flush()
            trk?.stop()
        } catch (_: Throwable) {
        }

        val rt = rtThread
        rtThread = null
        if (rt != null && rt !== Thread.currentThread()) {
            try {
                rt.join(1000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        val ht = syncThread
        syncThread = null
        syncHandler = null
        try {
            ht?.quitSafely()
        } catch (_: Throwable) {
        }

        try {
            rec?.release()
        } catch (_: Throwable) {
        }
        try {
            trk?.release()
        } catch (_: Throwable) {
        }

        val proj = mediaProjection
        mediaProjection = null
        if (proj != null) {
            try {
                proj.unregisterCallback(projectionCallback)
            } catch (_: Throwable) {
            }
            try {
                proj.stop()
            } catch (_: Throwable) {
            }
        }

        val handle = nativeHandle
        nativeHandle = 0L
        if (handle != 0L && NativeDsp.isLoaded) {
            try {
                NativeDsp.nativeDestroy(handle)
            } catch (_: Throwable) {
            }
        }

        try {
            ShizukuBridge.unbind()
        } catch (_: Throwable) {
        }

        val pe = policyEngine
        policyEngine = null
        if (pe != null) {
            try {
                pe.stopCapture()
            } catch (_: Throwable) {
            }
        }
        try {
            ShizukuBridge.unbindAudioPolicyService()
        } catch (_: Throwable) {
        }

        val rs = pipeReadStream
        pipeReadStream = null
        try {
            rs?.close()
        } catch (_: Throwable) {
        }
        val rfd = pipeReadFd
        pipeReadFd = null
        try {
            rfd?.close()
        } catch (_: Throwable) {
        }

        exclusiveMode = false
        exclusionRestartRequired = false
        lastNotifState = ""
        lastNotifAtMs = 0L
        AudioEngineController.onServiceStateChanged(
            capturing = false,
            exclusionRestartNeeded = false,
            exclusiveLoopbackActive = false,
            overrideReasonZh = reasonZh,
            overrideReasonEn = reasonEn
        )
    }

    private fun resolveExcludedUids(packages: Set<String>): Set<Int> {
        val uids = HashSet<Int>()
        val pm = packageManager
        for (pkg in packages) {
            try {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkg, 0)
                }
                uids.add(info.uid)
            } catch (_: Throwable) {
            }
        }
        return uids
    }

    private fun ensureNotificationChannel() {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "PhoneVBass Audio Processing",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps global virtual bass audio processing active"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    private fun startForegroundCompat(notification: Notification, useMediaProjection: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgsType = if (useMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(force: Boolean = false) {
        if (!running.get()) return
        val cfg = AudioEngineController.config.value
        val stateKey = "${running.get()}|$exclusiveMode|$masterBypassed|${audioAsleep.get()}|${cfg.vbassEnabled}|${cfg.englishUi}"
        val now = SystemClock.elapsedRealtime()
        if (!force && (stateKey == lastNotifState || now - lastNotifAtMs < NOTIF_MIN_INTERVAL_MS)) {
            return
        }
        lastNotifState = stateKey
        lastNotifAtMs = now
        try {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            mgr.notify(NOTIFICATION_ID, buildNotification())
        } catch (t: Throwable) {
            Log.w(TAG, "Notification update skipped: ${t.javaClass.simpleName}")
        }
    }

    private fun buildNotification(): Notification {
        val cfg = AudioEngineController.config.value
        val english = cfg.englishUi
        val paused = !cfg.masterEnabled

        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, CaptureService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, CaptureService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = if (english) "PhoneVBass" else "PhoneVBass 全局虚拟低音"
        val text = when {
            paused && english -> "Paused (original audio bypassed)"
            paused -> "已暂停（原声直通）"
            exclusiveMode && english -> "Exclusive loopback · 0 ms lag · ${cfg.cutoffHz.toInt()} Hz"
            exclusiveMode -> "独占路由 · 0 ms 延迟 · 下潜 ${cfg.cutoffHz.toInt()} Hz"
            english -> "Processing global audio · ${cfg.cutoffHz.toInt()} Hz"
            else -> "正在处理全局音频 · 下潜 ${cfg.cutoffHz.toInt()} Hz"
        }
        val toggleLabel = when {
            paused && english -> "Resume"
            paused -> "恢复"
            english -> "Pause"
            else -> "暂停"
        }
        val stopLabel = if (english) "Stop" else "停止"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, toggleLabel, toggleIntent)
            .addAction(0, stopLabel, stopIntent)
            .build()
    }

    companion object {
        const val ACTION_START = "com.phonevbass.action.START"
        const val ACTION_START_EXCLUSIVE = "com.phonevbass.action.START_EXCLUSIVE"
        const val ACTION_STOP = "com.phonevbass.action.STOP"
        const val ACTION_TOGGLE_PAUSE = "com.phonevbass.action.TOGGLE_PAUSE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val TAG = "CaptureService"
        private const val CHANNEL_ID = "phone_vbass_capture"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIF_MIN_INTERVAL_MS = 500L
        private const val SAMPLE_RATE = 48000
        private const val SAMPLE_RATE_F = 48000f
        private const val CHANNELS = AudioLoopMath.CHANNELS
        private const val FLOAT_BYTES = 4
        private const val FRAME_BYTES_FLOAT = CHANNELS * FLOAT_BYTES
        private const val SHORT_BYTES = 2
        private const val FRAME_BYTES_PCM16 = CHANNELS * SHORT_BYTES
        private const val BLOCK_FRAMES = AudioLoopMath.BLOCK_FRAMES // 10.67 ms (93.75 wakeups/sec)
        private const val RECORD_BUFFER_FRAMES = 4096 // 85.3 ms cushion
        private const val TRACK_BUFFER_FRAMES = 4096 // 85.3 ms FAST-eligible jitter cushion
        private const val FADE_IN_FRAMES = AudioLoopMath.FADE_IN_FRAMES // 2 ms @ 48 kHz
        private const val FADE_OUT_FRAMES = 240 // 5 ms @ 48 kHz
        private const val UNDERRUN_CHECK_EVERY_BLOCKS = 48 // ~0.5 s, logs only on increase
        private const val SILENCE_THRESHOLD = 1e-5f
        private const val SLEEP_AFTER_FRAMES = 96000 // 2.0 s @ 48 kHz
        private const val PRE_GAIN_STEREO = 0.8913f // -1.0 dB headroom
        private const val PRE_GAIN_MULTICHANNEL = 0.8414f // -1.5 dB downmix headroom
        private const val SANITY_SWEEP_INTERVAL_MS = 15_000L
        private const val TELEMETRY_INTERVAL_MS = 400L

        private val uiVisible = AtomicBoolean(true)

        @Volatile
        private var activeInstance: CaptureService? = null

        fun applyLiveConfig(config: DspConfig) {
            activeInstance?.applyConfigInternal(config)
        }

        fun setUiVisible(visible: Boolean) {
            uiVisible.set(visible)
            activeInstance?.updateTelemetryTimer()
        }

        fun releaseMutesNow() {
            try {
                activeInstance?.sessionMuter?.setMuteEnabled(false)
                activeInstance?.sessionMuter?.releaseAll()
            } catch (_: Throwable) {
            }
            try {
                val inst = activeInstance
                val pe = inst?.policyEngine
                if (inst != null && pe != null) {
                    inst.policyIpcExecutor.execute {
                        try {
                            pe.stopCapture()
                        } catch (_: Throwable) {
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }
}
