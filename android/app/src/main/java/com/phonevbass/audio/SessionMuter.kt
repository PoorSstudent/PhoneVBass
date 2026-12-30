package com.phonevbass.audio

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.DynamicsProcessing
import android.os.Handler
import android.os.Process
import android.util.Log
import java.lang.reflect.Method

/**
 * Event-driven session muter for rootless global audio capture (Android 10-17):
 * - Subscribes to `AudioManager.registerAudioPlaybackCallback` for `< 10 ms` attach response.
 * - Pre-attaches & holds `DynamicsProcessing` across `started` and `paused` states so audio
 *   resume NEVER leaks dry unmuted playback.
 * - Parses `channelMask` (`0x2d63f` -> 12 ch etc.) and attaches matching `2..12 ch`
 *   `DynamicsProcessing` with BOTH `-100 dB` input gain AND `-100 dB` per-channel limiter
 *   so multichannel (5.1 / 7.1.4) streams cannot leak channels `2..11`.
 * - Reflection-first discovery avoids shell exec & ART GC churn; falls back to `dumpsys audio`
 *   ONLY on playback callback events when reflection cannot obtain `sessionId` or `channelMask`.
 */
class SessionMuter(private val context: Context) {

    data class SyncResult(
        val activeSessionsCount: Int,
        val mutedSessionsCount: Int,
        val multichannelActive: Boolean = false
    )

    internal data class DiscoveredSession(
        val uid: Int,
        val sessionId: Int,
        val usageName: String,
        val channelCount: Int = 2,
        val isStarted: Boolean = true,
        val preAttach: Boolean = true
    )

    private class MuteHook(
        val uid: Int,
        val effect: DynamicsProcessing,
        val attachedChannels: Int,
        val hasLimiter: Boolean,
        var missedPolls: Int = 0
    )

    private val lock = Any()
    private val appContext = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val myUid = Process.myUid()

    private val hooks = HashMap<Int, MuteHook>()

    @Volatile
    private var muteEnabled: Boolean = true

    @Volatile
    private var excludedPackages: Set<String> = emptySet()

    @Volatile
    private var lastActiveCount: Int = 0

    @Volatile
    private var lastMutedCount: Int = 0

    @Volatile
    private var lastMultichannelActive: Boolean = false

    @Volatile
    private var callbackRegistered = false

    @Volatile
    private var syncHandler: Handler? = null

    @Volatile
    private var syncListener: ((SyncResult) -> Unit)? = null

    @Volatile
    private var mediaStartedListener: (() -> Unit)? = null

    @Volatile
    private var lastDumpsysSummary: String = ""

    @Volatile
    private var lastSyncSummary: String = ""

    @Volatile
    private var pendingConfigs: List<AudioPlaybackConfiguration>? = null

    private val coalescedSyncRunnable = Runnable {
        val configs = pendingConfigs
        pendingConfigs = null
        val result = syncSessions(configs)
        syncListener?.invoke(result)
    }

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            if (hasStartedCapturableSession(configs)) {
                mediaStartedListener?.invoke()
            }
            pendingConfigs = configs.toList()
            val h = syncHandler ?: return
            h.removeCallbacks(coalescedSyncRunnable)
            h.post(coalescedSyncRunnable)
        }
    }

    fun start(
        handler: Handler,
        onSyncComplete: (SyncResult) -> Unit,
        onMediaStarted: () -> Unit
    ) {
        syncHandler = handler
        syncListener = onSyncComplete
        mediaStartedListener = onMediaStarted
        if (!callbackRegistered) {
            try {
                audioManager.registerAudioPlaybackCallback(playbackCallback, handler)
                callbackRegistered = true
            } catch (_: Throwable) {
                callbackRegistered = false
            }
        }
        // Trigger one initial discovery immediately on start.
        handler.post {
            val initialConfigs = try {
                audioManager.activePlaybackConfigurations
            } catch (_: Throwable) {
                null
            }
            if (!initialConfigs.isNullOrEmpty() && hasStartedCapturableSession(initialConfigs)) {
                mediaStartedListener?.invoke()
            }
            val result = syncSessions(initialConfigs)
            syncListener?.invoke(result)
        }
    }

    fun stop() {
        val h = syncHandler
        h?.removeCallbacks(coalescedSyncRunnable)
        if (callbackRegistered) {
            try {
                audioManager.unregisterAudioPlaybackCallback(playbackCallback)
            } catch (_: Throwable) {
            }
            callbackRegistered = false
        }
        syncHandler = null
        syncListener = null
        mediaStartedListener = null
        pendingConfigs = null
        releaseAll()
    }

    fun setExcludedPackages(packages: Set<String>) {
        excludedPackages = packages
        val toRelease = ArrayList<MuteHook>()
        synchronized(lock) {
            val iter = hooks.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (isUidExcluded(entry.value.uid)) {
                    toRelease.add(entry.value)
                    iter.remove()
                }
            }
            lastMutedCount = hooks.size
        }
        toRelease.forEach { releaseHookSafely(it) }
    }

    fun setMuteEnabled(enabled: Boolean) {
        muteEnabled = enabled
        if (!enabled) {
            releaseAll()
        }
    }

    /**
     * Synchronizes mute hooks against the given `AudioPlaybackConfiguration` snapshot
     * (reflection first, falling back to event-triggered `dumpsys audio` only if needed).
     */
    fun syncSessions(configsSnapshot: List<AudioPlaybackConfiguration>? = null): SyncResult {
        val t0Ns = System.nanoTime()
        val (discovered, source) = discoverSessions(configsSnapshot)
        val eligible = discovered.filter { session ->
            session.uid != myUid &&
                session.sessionId > 0 &&
                !isUidExcluded(session.uid) &&
                isCapturableUsage(session.usageName)
        }

        val startedCount = eligible.count { it.isStarted }
        val multichannelActive = eligible.any { it.channelCount > 2 }

        if (startedCount > 0) {
            mediaStartedListener?.invoke()
        }

        if (!muteEnabled) {
            releaseAll()
            lastActiveCount = startedCount
            lastMultichannelActive = multichannelActive
            return SyncResult(
                activeSessionsCount = startedCount,
                mutedSessionsCount = 0,
                multichannelActive = multichannelActive
            )
        }

        val holdBySession = HashMap<Int, DiscoveredSession>(eligible.size)
        for (s in eligible) {
            val prev = holdBySession[s.sessionId]
            if (prev == null || s.channelCount > prev.channelCount || (s.isStarted && !prev.isStarted)) {
                holdBySession[s.sessionId] = s
            }
        }

        val toRelease = ArrayList<MuteHook>()
        val toAttach = ArrayList<DiscoveredSession>()

        synchronized(lock) {
            val iter = hooks.entries.iterator()
            while (iter.hasNext()) {
                val (sessionId, hook) = iter.next()
                val session = holdBySession[sessionId]
                if (isUidExcluded(hook.uid)) {
                    toRelease.add(hook)
                    iter.remove()
                } else if (session != null) {
                    hook.missedPolls = 0
                    // Upgrade hook if the stream switched from stereo to multichannel (e.g. 7.1.4).
                    if (session.channelCount > hook.attachedChannels) {
                        toRelease.add(hook)
                        iter.remove()
                        toAttach.add(session)
                    }
                } else {
                    hook.missedPolls += 1
                    if (hook.missedPolls >= MAX_MISSED_EVENTS) {
                        toRelease.add(hook)
                        iter.remove()
                    }
                }
            }

            for (session in holdBySession.values) {
                if (session.preAttach && !hooks.containsKey(session.sessionId)) {
                    toAttach.add(session)
                }
            }
        }

        toRelease.forEach { releaseHookSafely(it) }

        val newlyAttached = ArrayList<Pair<Int, MuteHook>>()
        val seenAttach = HashSet<Int>()
        for (session in toAttach) {
            if (!seenAttach.add(session.sessionId)) continue
            val hook = createMuteHook(session.uid, session.sessionId, session.channelCount)
            if (hook != null) {
                newlyAttached.add(session.sessionId to hook)
            }
        }

        val shouldDiscardAll = ArrayList<MuteHook>()
        val mutedCount: Int
        synchronized(lock) {
            if (!muteEnabled) {
                newlyAttached.forEach { shouldDiscardAll.add(it.second) }
                shouldDiscardAll.addAll(hooks.values)
                hooks.clear()
                mutedCount = 0
            } else {
                for ((sid, hook) in newlyAttached) {
                    if (isUidExcluded(hook.uid)) {
                        shouldDiscardAll.add(hook)
                    } else {
                        val existing = hooks.put(sid, hook)
                        if (existing != null) shouldDiscardAll.add(existing)
                    }
                }
                mutedCount = hooks.size
            }
            lastActiveCount = startedCount
            lastMutedCount = mutedCount
            lastMultichannelActive = multichannelActive
        }

        shouldDiscardAll.forEach { releaseHookSafely(it) }
        val elapsedMs = (System.nanoTime() - t0Ns) / 1_000_000L
        val syncSummary = "$startedCount:$mutedCount:$multichannelActive"
        if (syncSummary != lastSyncSummary || elapsedMs >= SLOW_SYNC_LOG_MS) {
            lastSyncSummary = syncSummary
            logInfo("Sync took ${elapsedMs} ms via $source, active=$startedCount, muted=$mutedCount, multiCh=$multichannelActive")
        }
        return SyncResult(
            activeSessionsCount = startedCount,
            mutedSessionsCount = mutedCount,
            multichannelActive = multichannelActive
        )
    }

    /** Immediately restores original gain, disables limiter, and releases every mute hook. */
    fun releaseAll() {
        val snapshot: List<MuteHook>
        synchronized(lock) {
            snapshot = hooks.values.toList()
            hooks.clear()
            lastMutedCount = 0
        }
        snapshot.forEach { releaseHookSafely(it) }
    }

    fun getLastCounts(): SyncResult = SyncResult(
        activeSessionsCount = lastActiveCount,
        mutedSessionsCount = lastMutedCount,
        multichannelActive = lastMultichannelActive
    )

    fun isMultichannelActive(): Boolean = lastMultichannelActive

    private fun hasStartedCapturableSession(configs: List<AudioPlaybackConfiguration>): Boolean {
        for (cfg in configs) {
            val usage = cfg.audioAttributes?.usage ?: AudioAttributes.USAGE_UNKNOWN
            if (usage != AudioAttributes.USAGE_MEDIA &&
                usage != AudioAttributes.USAGE_GAME &&
                usage != AudioAttributes.USAGE_UNKNOWN
            ) {
                continue
            }
            val uid = invokeInt(cfg, GET_CLIENT_UID_METHOD)
            if (uid != null && (uid == myUid || isUidExcluded(uid))) {
                continue
            }
            val state = invokeInt(cfg, GET_PLAYER_STATE_METHOD)
            if (state == null || state == PLAYER_STATE_STARTED || state == PLAYER_STATE_UNKNOWN) {
                return true
            }
        }
        return false
    }

    private fun discoverSessions(configsSnapshot: List<AudioPlaybackConfiguration>?): Pair<List<DiscoveredSession>, String> {
        val configs = configsSnapshot ?: try {
            audioManager.activePlaybackConfigurations
        } catch (_: Throwable) {
            emptyList()
        }

        val reflected = tryDiscoverViaReflection(configs)
        var usedSource = "reflection"
        val sessions = resolveSessionsWithFallback(reflected) {
            val res = ShizukuBridge.dumpAudioWithSource(appContext)
            usedSource = res.source
            if (res.text == null) {
                logWarn("dumpsys audio unavailable; cannot resolve anonymized playback sessions")
            }
            res.text
        }
        if (reflected == null) {
            val summary = "$usedSource:${sessions.size}:${sessions.count { it.isStarted }}:${sessions.joinToString(",") { "${it.sessionId}/${it.channelCount}" }}"
            if (summary != lastDumpsysSummary) {
                lastDumpsysSummary = summary
                logInfo("Discovered via $usedSource: ${sessions.size} session(s), started=${sessions.count { it.isStarted }}, maxCh=${sessions.maxOfOrNull { it.channelCount } ?: 0}")
            }
        }
        return sessions to usedSource
    }

    /**
     * Returns null when `configs` is empty OR Android anonymized `uid`/`sessionId`/`state`/`channelMask`
     * to `0`/`-1` for any capturable third-party config so `discoverSessions()` falls back to `dumpsys audio`.
     */
    private fun tryDiscoverViaReflection(configs: List<AudioPlaybackConfiguration>): List<DiscoveredSession>? {
        if (configs.isEmpty()) return null
        val result = ArrayList<DiscoveredSession>(configs.size)
        for (cfg in configs) {
            val usage = cfg.audioAttributes?.usage ?: AudioAttributes.USAGE_UNKNOWN
            val usageName = usageToName(usage)
            if (!isCapturableUsage(usageName)) continue

            val state = invokeInt(cfg, GET_PLAYER_STATE_METHOD)
            val uid = invokeInt(cfg, GET_CLIENT_UID_METHOD)
            val sessionId = invokeInt(cfg, GET_SESSION_ID_METHOD)
            val chMask = invokeChannelMask(cfg)

            if (!isReflectedSessionUsable(uid, sessionId, state, chMask)) {
                return null
            }
            val validState = state!!
            if (validState == PLAYER_STATE_STOPPED || validState == PLAYER_STATE_RELEASED) continue

            result.add(
                DiscoveredSession(
                    uid = uid!!,
                    sessionId = sessionId!!,
                    usageName = usageName,
                    channelCount = channelCountFromMask(chMask!!),
                    isStarted = validState == PLAYER_STATE_STARTED,
                    preAttach = validState == PLAYER_STATE_STARTED ||
                        validState == PLAYER_STATE_PAUSED ||
                        validState == PLAYER_STATE_IDLE
                )
            )
        }
        return result
    }

    private fun invokeChannelMask(cfg: AudioPlaybackConfiguration): Int? {
        val getFormatInfo = GET_FORMAT_INFO_METHOD ?: return null
        return try {
            val info = getFormatInfo.invoke(cfg) ?: return null
            val method = info.javaClass.getMethod("getChannelMask")
            (method.invoke(info) as? Int)
        } catch (_: Throwable) {
            null
        }
    }

    private fun createMuteHook(uid: Int, sessionId: Int, requestedChannels: Int): MuteHook? {
        val clampedCh = requestedChannels.coerceIn(2, MAX_CHANNEL_COUNT)
        val muteLimiter = DynamicsProcessing.Limiter(
            /* inUse = */ true,
            /* enabled = */ true,
            /* linkGroup = */ 0,
            /* attackTime = */ 0.1f,
            /* releaseTime = */ 100.0f,
            /* ratio = */ 100.0f,
            /* threshold = */ MUTE_GAIN_DB,
            /* postGain = */ MUTE_GAIN_DB
        )

        val attempts = ArrayList<Pair<Int, Boolean>>(4)
        attempts.add(clampedCh to true)
        attempts.add(clampedCh to false)
        if (clampedCh > 2) {
            attempts.add(2 to true)
            attempts.add(2 to false)
        }

        val priorities = intArrayOf(Int.MAX_VALUE, 0)
        for ((chCount, useLimiter) in attempts) {
            val builder = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
                chCount,
                false, 0,
                false, 0,
                false, 0,
                useLimiter
            ).setInputGainAllChannelsTo(MUTE_GAIN_DB)
            if (useLimiter) {
                builder.setLimiterAllChannelsTo(muteLimiter)
            }
            val config = builder.build()

            for (priority in priorities) {
                try {
                    val dp = DynamicsProcessing(priority, sessionId, config)
                    dp.setInputGainAllChannelsTo(MUTE_GAIN_DB)
                    if (useLimiter) {
                        dp.setLimiterAllChannelsTo(muteLimiter)
                    }
                    dp.enabled = true
                    logInfo("Attached DynamicsProcessing session=$sessionId uid=$uid ch=$chCount lim=$useLimiter prio=$priority")
                    return MuteHook(
                        uid = uid,
                        effect = dp,
                        attachedChannels = chCount,
                        hasLimiter = useLimiter
                    )
                } catch (t: Throwable) {
                    logWarn("Attach failed session=$sessionId ch=$chCount lim=$useLimiter prio=$priority: ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        }
        logWarn("Unable to mute session=$sessionId uid=$uid reqCh=$clampedCh")
        return null
    }

    private fun releaseHookSafely(hook: MuteHook) {
        logInfo("Released mute hook uid=${hook.uid} ch=${hook.attachedChannels} lim=${hook.hasLimiter}")
        try {
            hook.effect.setInputGainAllChannelsTo(0.0f)
        } catch (_: Throwable) {
        }
        if (hook.hasLimiter) {
            try {
                hook.effect.setLimiterAllChannelsTo(
                    DynamicsProcessing.Limiter(true, false, 0, 1.0f, 60.0f, 1.0f, 0.0f, 0.0f)
                )
            } catch (_: Throwable) {
            }
        }
        try {
            hook.effect.enabled = false
        } catch (_: Throwable) {
        }
        try {
            hook.effect.release()
        } catch (_: Throwable) {
        }
    }

    private fun isUidExcluded(uid: Int): Boolean {
        val excl = excludedPackages
        if (excl.isEmpty()) return false
        return try {
            val pkgs = pm.getPackagesForUid(uid) ?: return false
            pkgs.any { excl.contains(it) }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isCapturableUsage(usageName: String): Boolean {
        return usageName == "USAGE_MEDIA" ||
            usageName == "USAGE_GAME" ||
            usageName == "USAGE_UNKNOWN"
    }

    private fun usageToName(usage: Int): String = when (usage) {
        AudioAttributes.USAGE_MEDIA -> "USAGE_MEDIA"
        AudioAttributes.USAGE_GAME -> "USAGE_GAME"
        AudioAttributes.USAGE_UNKNOWN -> "USAGE_UNKNOWN"
        else -> "OTHER"
    }

    private fun invokeInt(target: Any, method: Method?): Int? {
        if (method == null) return null
        return try {
            (method.invoke(target) as? Int)
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val TAG = "SessionMuter"
        private const val MAX_CHANNEL_COUNT = 12
        private const val MUTE_GAIN_DB = -100.0f
        private const val MAX_MISSED_EVENTS = 3
        private const val SLOW_SYNC_LOG_MS = 50L
        private const val PLAYER_STATE_UNKNOWN = -1
        private const val PLAYER_STATE_IDLE = 1
        private const val PLAYER_STATE_STARTED = 2
        private const val PLAYER_STATE_PAUSED = 3
        private const val PLAYER_STATE_STOPPED = 4
        private const val PLAYER_STATE_RELEASED = 0

        private fun logInfo(msg: String) {
            try {
                Log.i(TAG, msg)
            } catch (_: Throwable) {
            }
        }

        private fun logWarn(msg: String) {
            try {
                Log.w(TAG, msg)
            } catch (_: Throwable) {
            }
        }

        internal fun isReflectedSessionUsable(
            uid: Int?,
            sessionId: Int?,
            state: Int?,
            channelMask: Int?
        ): Boolean {
            if (state == null || state == PLAYER_STATE_UNKNOWN) return false
            if (state == PLAYER_STATE_STOPPED || state == PLAYER_STATE_RELEASED) return true
            if (uid == null || uid <= 0) return false
            if (sessionId == null || sessionId <= 0) return false
            if (channelMask == null || channelMask <= 0) return false
            return true
        }

        internal fun resolveSessionsWithFallback(
            reflected: List<DiscoveredSession>?,
            dumpSupplier: () -> String?
        ): List<DiscoveredSession> {
            if (reflected != null) return reflected
            val dump = dumpSupplier()
            if (!dump.isNullOrEmpty()) {
                return parseDumpsysAudio(dump)
            }
            return emptyList()
        }

        private val PLAYBACK_CONFIG_REGEX = Regex(
            """AudioPlaybackConfiguration\s+piid:\d+.*?u(?:id)?/pid:(\d+)/\d+\s+state:([^\s]+).*?usage=([^\s,]+).*?sessionId:(-?\d+)"""
        )
        private val CHANNEL_MASK_REGEX = Regex("""channelMask=0x([0-9a-fA-F]+)""")

        private val GET_CLIENT_UID_METHOD: Method? = findMethod("getClientUid")
        private val GET_SESSION_ID_METHOD: Method? = findMethod("getSessionId")
        private val GET_PLAYER_STATE_METHOD: Method? = findMethod("getPlayerState")
        private val GET_FORMAT_INFO_METHOD: Method? = findMethod("getFormatInfo")

        private fun findMethod(name: String): Method? {
            return try {
                AudioPlaybackConfiguration::class.java.getMethod(name)
            } catch (_: Throwable) {
                null
            }
        }

        internal fun channelCountFromMask(channelMask: Int): Int {
            if (channelMask <= 0) return 2
            return Integer.bitCount(channelMask).coerceIn(2, MAX_CHANNEL_COUNT)
        }

        internal fun parseDumpsysAudio(dump: String): List<DiscoveredSession> {
            val sessionsById = LinkedHashMap<Int, DiscoveredSession>()
            for (line in dump.lineSequence()) {
                if (!line.contains("AudioPlaybackConfiguration")) continue
                val match = PLAYBACK_CONFIG_REGEX.find(line) ?: continue
                val uid = match.groupValues[1].toIntOrNull() ?: continue
                val state = match.groupValues[2]
                val usage = match.groupValues[3]
                val sessionId = match.groupValues[4].toIntOrNull() ?: continue
                if (sessionId <= 0) continue
                if (state != "started" && state != "paused" && state != "idle") continue

                val maskHex = CHANNEL_MASK_REGEX.find(line)?.groupValues?.get(1)
                val channelMask = maskHex?.toIntOrNull(16) ?: 0
                val chCount = channelCountFromMask(channelMask)
                val isStarted = state == "started"
                val preAttach = state == "started" || state == "paused" || state == "idle"

                val existing = sessionsById[sessionId]
                if (existing == null) {
                    sessionsById[sessionId] = DiscoveredSession(
                        uid = uid,
                        sessionId = sessionId,
                        usageName = usage,
                        channelCount = chCount,
                        isStarted = isStarted,
                        preAttach = preAttach
                    )
                } else {
                    sessionsById[sessionId] = existing.copy(
                        channelCount = maxOf(existing.channelCount, chCount),
                        isStarted = existing.isStarted || isStarted,
                        preAttach = existing.preAttach || preAttach
                    )
                }
            }
            return sessionsById.values.toList()
        }
    }
}
