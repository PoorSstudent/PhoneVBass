package com.phonevbass.audio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.phonevbass.model.DspConfig
import com.phonevbass.model.HealthStatus
import com.phonevbass.model.PresetStore
import com.phonevbass.model.ServiceUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Singleton state & control hub bridging Compose UI, `PresetStore`, `CaptureService`,
 * `SweepPlayer`, `ShizukuBridge`, and `OemAudioDetector`.
 */
object AudioEngineController {
    data class AppInfo(
        val packageName: String,
        val label: String
    )

    private val _config = MutableStateFlow(DspConfig())
    val config: StateFlow<DspConfig> = _config.asStateFlow()

    private val _uiState = MutableStateFlow(ServiceUiState())
    val uiState: StateFlow<ServiceUiState> = _uiState.asStateFlow()

    private val sweepPlayer = SweepPlayer()
    val sweepPlaying: StateFlow<Boolean> = sweepPlayer.isPlaying

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var initialized = false

    @Volatile
    private var exclusionRestartNeeded = false

    @Volatile
    private var lastErrorZh: String? = null

    @Volatile
    private var lastErrorEn: String? = null

    @Volatile
    private var lastExclusiveError: String? = null

    @Volatile
    private var pendingFallbackToMediaProjection: (() -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (initialized) {
            refreshDiagnostics(ctx)
            return
        }
        initialized = true

        _config.value = PresetStore.load(ctx)

        val coreVersion = if (NativeDsp.isLoaded) {
            try {
                NativeDsp.nativeGetVersion()
            } catch (_: Throwable) {
                "0.2.0-alpha (JNI err)"
            }
        } else {
            "0.2.0-alpha (core missing)"
        }
        _uiState.update { it.copy(coreVersion = coreVersion) }

        ShizukuBridge.init {
            appContext?.let { refreshDiagnostics(it) }
        }
        refreshDiagnostics(ctx)
    }

    fun updateConfig(transform: (DspConfig) -> DspConfig) {
        val updated = transform(_config.value).clamped()
        _config.value = updated
        appContext?.let { PresetStore.save(it, updated) }
        CaptureService.applyLiveConfig(updated)
        appContext?.let { refreshDiagnostics(it) }
    }

    fun resetDefaults() {
        val keepLang = _config.value.englishUi
        updateConfig { DspConfig(englishUi = keepLang) }
    }

    fun canStartExclusiveLoopback(): Boolean = ShizukuBridge.isPermissionGranted()

    fun startExclusiveLoopback(context: Context, onFallbackToMediaProjection: () -> Unit) {
        val ctx = context.applicationContext
        appContext = ctx
        lastErrorZh = null
        lastErrorEn = null
        lastExclusiveError = null
        pendingFallbackToMediaProjection = onFallbackToMediaProjection

        val serviceIntent = Intent(ctx, CaptureService::class.java).apply {
            action = CaptureService.ACTION_START_EXCLUSIVE
        }
        try {
            ContextCompat.startForegroundService(ctx, serviceIntent)
        } catch (_: Throwable) {
            triggerFallbackToMediaProjection()
        }
    }

    internal fun onExclusiveFallback(reason: String) {
        lastExclusiveError = reason
        _uiState.update { prev ->
            prev.copy(
                exclusiveLoopbackActive = false,
                statusReasonZh = "独占路由失败 ($reason)，已切换内录",
                statusReasonEn = "Exclusive failed ($reason); falling back"
            )
        }
    }

    internal fun triggerFallbackToMediaProjection() {
        val callback = pendingFallbackToMediaProjection
        pendingFallbackToMediaProjection = null
        if (callback != null) {
            mainHandler.post { callback() }
        }
    }

    fun startCapture(context: Context, resultCode: Int, resultData: Intent) {
        val ctx = context.applicationContext
        appContext = ctx
        lastErrorZh = null
        lastErrorEn = null
        pendingFallbackToMediaProjection = null

        val serviceIntent = Intent(ctx, CaptureService::class.java).apply {
            action = CaptureService.ACTION_START
            putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(CaptureService.EXTRA_RESULT_DATA, resultData)
        }
        try {
            ContextCompat.startForegroundService(ctx, serviceIntent)
        } catch (t: Throwable) {
            onServiceError(
                reasonZh = "无法启动后台服务：${t.javaClass.simpleName}",
                reasonEn = "Failed to start foreground service: ${t.javaClass.simpleName}"
            )
        }
    }

    fun stopCapture(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        pendingFallbackToMediaProjection = null
        CaptureService.releaseMutesNow()
        val stopIntent = Intent(ctx, CaptureService::class.java).apply {
            action = CaptureService.ACTION_STOP
        }
        try {
            ctx.startService(stopIntent)
        } catch (_: Throwable) {
            ctx.stopService(Intent(ctx, CaptureService::class.java))
        }
        exclusionRestartNeeded = false
        onServiceStateChanged(
            capturing = false,
            exclusionRestartNeeded = false,
            exclusiveLoopbackActive = false,
            overrideReasonZh = "未启动",
            overrideReasonEn = "Stopped"
        )
    }

    fun refreshDiagnostics(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx

        val shizukuAvailable = ShizukuBridge.isAvailable()
        val shizukuGranted = ShizukuBridge.isPermissionGranted()
        val dumpGranted = ShizukuBridge.hasDumpPermission(ctx)
        val batteryUnrestricted = isIgnoringBatteryOptimizations(ctx)
        val oemDetected = OemAudioDetector.detect(ctx)

        _uiState.update { prev ->
            val (health, reasonZh, reasonEn) = evaluateHealth(
                cfg = _config.value,
                capturing = prev.capturing,
                exclusiveLoopbackActive = prev.exclusiveLoopbackActive,
                shizukuGranted = shizukuGranted,
                dumpGranted = dumpGranted,
                batteryUnrestricted = batteryUnrestricted,
                oemDetected = oemDetected,
                exclusionRestart = exclusionRestartNeeded,
                errorZh = lastErrorZh,
                errorEn = lastErrorEn
            )
            prev.copy(
                health = health,
                shizukuAvailable = shizukuAvailable,
                shizukuGranted = shizukuGranted,
                dumpGranted = dumpGranted,
                batteryUnrestricted = batteryUnrestricted,
                oemAudioDetected = oemDetected,
                statusReasonZh = reasonZh,
                statusReasonEn = reasonEn
            )
        }
    }

    fun requestShizukuPermission() {
        ShizukuBridge.requestPermission()
    }

    fun setUiVisible(visible: Boolean) {
        CaptureService.setUiVisible(visible)
        if (visible) {
            appContext?.let { refreshDiagnostics(it) }
        }
    }

    fun startCalibrationSweep(freqHz: Float) {
        sweepPlayer.start(freqHz)
    }

    fun playEarpieceTestTone(channel: Int) {
        sweepPlayer.playChannelTest(channel)
    }

    fun updateCalibrationFreq(freqHz: Float) {
        sweepPlayer.updateFrequency(freqHz)
    }

    fun stopCalibrationSweep() {
        sweepPlayer.stop()
    }

    fun getInstalledLaunchableApps(context: Context): List<AppInfo> {
        val ctx = context.applicationContext
        val pm = ctx.packageManager
        val ownPkg = ctx.packageName
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolves = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        } catch (_: Throwable) {
            emptyList()
        }

        val byPackage = LinkedHashMap<String, AppInfo>()
        for (info in resolves) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == ownPkg || byPackage.containsKey(pkg)) continue
            val label = try {
                info.loadLabel(pm)?.toString()?.trim().orEmpty()
            } catch (_: Throwable) {
                ""
            }.ifEmpty { pkg }
            byPackage[pkg] = AppInfo(packageName = pkg, label = label)
        }
        return byPackage.values.sortedBy { it.label.lowercase() }
    }

    internal fun onServiceStateChanged(
        capturing: Boolean,
        exclusionRestartNeeded: Boolean,
        exclusiveLoopbackActive: Boolean = false,
        overrideReasonZh: String? = null,
        overrideReasonEn: String? = null
    ) {
        this.exclusionRestartNeeded = exclusionRestartNeeded
        if (capturing) {
            lastErrorZh = null
            lastErrorEn = null
            pendingFallbackToMediaProjection = null
        }
        _uiState.update { prev ->
            val nextActive = if (capturing) prev.activeSessionsCount else 0
            val nextMuted = if (capturing) prev.mutedSessionsCount else 0
            val nextIn = if (capturing) prev.inPeakDb else -96f
            val nextOut = if (capturing) prev.outPeakDb else -96f
            val nextGr = if (capturing) prev.gr4aDb else 0f
            val nextExclusive = if (capturing) exclusiveLoopbackActive else false
            val (health, zh, en) = evaluateHealth(
                cfg = _config.value,
                capturing = capturing,
                exclusiveLoopbackActive = nextExclusive,
                shizukuGranted = prev.shizukuGranted,
                dumpGranted = prev.dumpGranted,
                batteryUnrestricted = prev.batteryUnrestricted,
                oemDetected = prev.oemAudioDetected,
                exclusionRestart = exclusionRestartNeeded,
                errorZh = lastErrorZh,
                errorEn = lastErrorEn
            )
            prev.copy(
                health = health,
                capturing = capturing,
                exclusiveLoopbackActive = nextExclusive,
                activeSessionsCount = nextActive,
                mutedSessionsCount = nextMuted,
                inPeakDb = nextIn,
                outPeakDb = nextOut,
                gr4aDb = nextGr,
                statusReasonZh = overrideReasonZh ?: zh,
                statusReasonEn = overrideReasonEn ?: en
            )
        }
    }

    internal fun onTelemetryUpdated(
        activeSessionsCount: Int,
        mutedSessionsCount: Int,
        inPeakDb: Float,
        outPeakDb: Float,
        gr4aDb: Float,
        exclusionRestartNeeded: Boolean,
        exclusiveLoopbackActive: Boolean = _uiState.value.exclusiveLoopbackActive
    ) {
        this.exclusionRestartNeeded = exclusionRestartNeeded
        _uiState.update { prev ->
            val (health, zh, en) = evaluateHealth(
                cfg = _config.value,
                capturing = prev.capturing,
                exclusiveLoopbackActive = exclusiveLoopbackActive,
                shizukuGranted = prev.shizukuGranted,
                dumpGranted = prev.dumpGranted,
                batteryUnrestricted = prev.batteryUnrestricted,
                oemDetected = prev.oemAudioDetected,
                exclusionRestart = exclusionRestartNeeded,
                errorZh = lastErrorZh,
                errorEn = lastErrorEn
            )
            prev.copy(
                health = health,
                exclusiveLoopbackActive = if (prev.capturing) exclusiveLoopbackActive else false,
                activeSessionsCount = activeSessionsCount,
                mutedSessionsCount = mutedSessionsCount,
                inPeakDb = if (inPeakDb.isFinite()) inPeakDb else -96f,
                outPeakDb = if (outPeakDb.isFinite()) outPeakDb else -96f,
                gr4aDb = if (gr4aDb.isFinite()) gr4aDb else 0f,
                statusReasonZh = zh,
                statusReasonEn = en
            )
        }
    }

    internal fun onServiceError(reasonZh: String, reasonEn: String) {
        lastErrorZh = reasonZh
        lastErrorEn = reasonEn
        _uiState.update { prev ->
            prev.copy(
                health = HealthStatus.RED,
                capturing = false,
                exclusiveLoopbackActive = false,
                activeSessionsCount = 0,
                mutedSessionsCount = 0,
                statusReasonZh = reasonZh,
                statusReasonEn = reasonEn
            )
        }
    }

    private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Throwable) {
            false
        }
    }

    private fun evaluateHealth(
        cfg: DspConfig,
        capturing: Boolean,
        exclusiveLoopbackActive: Boolean,
        shizukuGranted: Boolean,
        dumpGranted: Boolean,
        batteryUnrestricted: Boolean,
        oemDetected: List<String>,
        exclusionRestart: Boolean,
        errorZh: String?,
        errorEn: String?
    ): Triple<HealthStatus, String, String> {
        if (!NativeDsp.isLoaded) {
            return Triple(
                HealthStatus.RED,
                "原生 DSP 核心未加载",
                "Native DSP core not loaded"
            )
        }
        if (!capturing) {
            return Triple(
                HealthStatus.RED,
                errorZh ?: "未启动",
                errorEn ?: "Stopped"
            )
        }
        if (!cfg.masterEnabled) {
            return Triple(
                HealthStatus.ORANGE,
                "已暂停（原声直通）",
                "Paused (bypass active)"
            )
        }
        if (exclusionRestart) {
            return Triple(
                HealthStatus.ORANGE,
                "排除名单已变更，请重开总开关生效",
                "Exclusion list changed; restart capture to apply"
            )
        }
        if (!exclusiveLoopbackActive && !shizukuGranted && !dumpGranted) {
            return Triple(
                HealthStatus.ORANGE,
                "缺少 Shizuku 或 DUMP 授权，原声可能双重叠加",
                "Missing Shizuku or DUMP; original audio may double"
            )
        }
        if (oemDetected.isNotEmpty() && !cfg.oemCompatMode) {
            return Triple(
                HealthStatus.ORANGE,
                "检测到系统音效组件，建议关闭或开启兼容模式",
                "OEM audio detected; disable it or enable Compat Mode"
            )
        }
        if (!batteryUnrestricted) {
            return Triple(
                HealthStatus.ORANGE,
                "未加入电池白名单，后台可能被系统暂停",
                "Battery optimization active; may pause in background"
            )
        }
        return when {
            exclusiveLoopbackActive && cfg.oemCompatMode && oemDetected.isNotEmpty() -> Triple(
                HealthStatus.GREEN,
                "独占路由运行中（兼容模式 -3.0 dBTP）",
                "Exclusive loopback (Compat -3.0 dBTP)"
            )
            exclusiveLoopbackActive -> Triple(
                HealthStatus.GREEN,
                "独占路由运行中 · 0 ms 延迟",
                "Exclusive loopback · 0 ms lag"
            )
            cfg.oemCompatMode && oemDetected.isNotEmpty() -> Triple(
                HealthStatus.GREEN,
                "正常运行（兼容模式 -3.0 dBTP）",
                "Running (Compat Mode -3.0 dBTP)"
            )
            else -> Triple(
                HealthStatus.GREEN,
                "正常运行",
                "Running"
            )
        }
    }
}
