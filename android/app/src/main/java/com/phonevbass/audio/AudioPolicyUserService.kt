package com.phonevbass.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.annotation.Keep
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Pure-Kotlin Binder interface wire-compatible with Shizuku's UserService protocol
 * (`destroy()` at `IBinder.FIRST_CALL_TRANSACTION + 16777114`). Avoids `.aidl` compilation.
 *
 * Transfers raw captured PCM from the privileged `com.android.shell` (`UID 2000`) `AudioPolicy`
 * loopback sink to the host app's `CaptureService` over a kernel `ParcelFileDescriptor` pipe.
 * (No `AudioTrack` or `NativeDsp` runs inside `UID 2000`.)
 */
interface IAudioPolicyEngine : IInterface {
    fun startCapture(
        appUid: Int,
        excludedUids: IntArray,
        pipeWriteFd: ParcelFileDescriptor,
        deathToken: IBinder
    ): String

    fun setPolicyPaused(paused: Boolean): String
    fun stopCapture()
    fun destroy()

    abstract class Stub : Binder(), IAudioPolicyEngine {
        init {
            attachInterface(this, DESCRIPTOR)
        }

        override fun asBinder(): IBinder = this

        override fun onTransact(
            code: Int,
            data: Parcel,
            reply: Parcel?,
            flags: Int
        ): Boolean {
            return when (code) {
                INTERFACE_TRANSACTION -> {
                    reply?.writeString(DESCRIPTOR)
                    true
                }
                TRANSACTION_START_CAPTURE -> {
                    data.enforceInterface(DESCRIPTOR)
                    val appUid = data.readInt()
                    val excludedUids = data.createIntArray() ?: IntArray(0)
                    val hasFd = data.readInt() != 0
                    val pipeWriteFd = if (hasFd) {
                        ParcelFileDescriptor.CREATOR.createFromParcel(data)
                    } else {
                        null
                    }
                    val deathToken = data.readStrongBinder()
                    val result = if (pipeWriteFd == null) {
                        "ERR:null_pipe_fd"
                    } else {
                        startCapture(appUid, excludedUids, pipeWriteFd, deathToken)
                    }
                    reply?.writeNoException()
                    reply?.writeString(result)
                    true
                }
                TRANSACTION_SET_POLICY_PAUSED -> {
                    data.enforceInterface(DESCRIPTOR)
                    val paused = data.readInt() != 0
                    val result = setPolicyPaused(paused)
                    reply?.writeNoException()
                    reply?.writeString(result)
                    true
                }
                TRANSACTION_STOP_CAPTURE -> {
                    data.enforceInterface(DESCRIPTOR)
                    stopCapture()
                    reply?.writeNoException()
                    true
                }
                TRANSACTION_DESTROY -> {
                    data.enforceInterface(DESCRIPTOR)
                    destroy()
                    reply?.writeNoException()
                    true
                }
                else -> super.onTransact(code, data, reply, flags)
            }
        }

        private class Proxy(private val remote: IBinder) : IAudioPolicyEngine {
            override fun asBinder(): IBinder = remote

            override fun startCapture(
                appUid: Int,
                excludedUids: IntArray,
                pipeWriteFd: ParcelFileDescriptor,
                deathToken: IBinder
            ): String {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                return try {
                    data.writeInterfaceToken(DESCRIPTOR)
                    data.writeInt(appUid)
                    data.writeIntArray(excludedUids)
                    data.writeInt(1)
                    pipeWriteFd.writeToParcel(data, 0)
                    data.writeStrongBinder(deathToken)
                    remote.transact(TRANSACTION_START_CAPTURE, data, reply, 0)
                    reply.readException()
                    reply.readString().orEmpty()
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            }

            override fun setPolicyPaused(paused: Boolean): String {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                return try {
                    data.writeInterfaceToken(DESCRIPTOR)
                    data.writeInt(if (paused) 1 else 0)
                    remote.transact(TRANSACTION_SET_POLICY_PAUSED, data, reply, 0)
                    reply.readException()
                    reply.readString().orEmpty()
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            }

            override fun stopCapture() {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(DESCRIPTOR)
                    remote.transact(TRANSACTION_STOP_CAPTURE, data, reply, 0)
                    reply.readException()
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            }

            override fun destroy() {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(DESCRIPTOR)
                    remote.transact(TRANSACTION_DESTROY, data, reply, 0)
                    reply.readException()
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            }
        }

        companion object {
            const val DESCRIPTOR = "com.phonevbass.audio.IAudioPolicyEngine"
            const val TRANSACTION_START_CAPTURE = IBinder.FIRST_CALL_TRANSACTION
            const val TRANSACTION_SET_POLICY_PAUSED = IBinder.FIRST_CALL_TRANSACTION + 1
            const val TRANSACTION_STOP_CAPTURE = IBinder.FIRST_CALL_TRANSACTION + 2
            const val TRANSACTION_DESTROY = IBinder.FIRST_CALL_TRANSACTION + 16777114

            fun asInterface(obj: IBinder?): IAudioPolicyEngine? {
                if (obj == null) return null
                val local = obj.queryLocalInterface(DESCRIPTOR)
                if (local is IAudioPolicyEngine) return local
                return Proxy(obj)
            }
        }
    }
}

/**
 * Privileged Shizuku UserService (`com.android.shell`, UID 2000) — capture-only pipe producer:
 * - Registers `AudioPolicy` with `ROUTE_FLAG_LOOP_BACK` (`0x2` ONLY, NO `ROUTE_FLAG_RENDER`)
 *   and `AudioFormat.CHANNEL_OUT_STEREO` (`0x0C`) for `MIX_TYPE_PLAYERS`.
 * - Strictly excludes `Process.myUid()` (`2000`), `appUid`, and user `excludedUids`.
 * - Pumps raw PCM blocks over a kernel `ParcelFileDescriptor` pipe to `CaptureService`, which
 *   runs local Rust DSP + local low-latency `AudioTrack` (`UID 10207`, allowed by Android 17!).
 * - Immediately unregisters `AudioPolicy` on pause, stop, pipe EOF/error, or host app death.
 */
class AudioPolicyUserService @Keep constructor(
    private val injectedContext: Context?
) : IAudioPolicyEngine.Stub() {

    @Keep
    constructor() : this(null)

    private val lock = Any()
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)

    private var shellContext: Context? = null
    private var audioManager: AudioManager? = null
    private var audioPolicyObj: Any? = null
    private var audioRecord: AudioRecord? = null
    private var usingPcm16 = false
    private var pipeFd: ParcelFileDescriptor? = null
    private var pipeOut: FileOutputStream? = null
    private var pumpThread: Thread? = null

    private var savedAppUid: Int = -1
    private var savedExcludedUids: IntArray = IntArray(0)
    private var linkedDeathToken: IBinder? = null

    private val deathRecipient = IBinder.DeathRecipient {
        Log.w(TAG, "Host app died; unregistering AudioPolicy immediately")
        try {
            stopCapture()
        } catch (_: Throwable) {
        }
        exitProcess(0)
    }

    override fun startCapture(
        appUid: Int,
        excludedUids: IntArray,
        pipeWriteFd: ParcelFileDescriptor,
        deathToken: IBinder
    ): String {
        val callerIdent = Binder.clearCallingIdentity()
        try {
            synchronized(lock) {
                stopCaptureLocked()
                ensureMainLooper()

                val ctx = resolveEffectiveShellContext() ?: run {
                    safeCloseFd(pipeWriteFd)
                    return "ERR:shell_context_null"
                }
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: run {
                    safeCloseFd(pipeWriteFd)
                    return "ERR:audio_manager_null"
                }
                Log.i(
                    TAG,
                    "Using context pkg=${ctx.packageName} opPkg=${safeOpPackageName(ctx)} attrPkg=${safeAttrPackageName(ctx)} attrUid=${safeAttrUid(ctx)} uid=${Process.myUid()} callingUid=${Binder.getCallingUid()} callingPid=${Binder.getCallingPid()} injected=${injectedContext != null}"
                )

                try {
                    deathToken.linkToDeath(deathRecipient, 0)
                    linkedDeathToken = deathToken
                } catch (t: Throwable) {
                    safeCloseFd(pipeWriteFd)
                    return "ERR:link_death:${t.javaClass.simpleName}:${t.message}"
                }

                shellContext = ctx
                audioManager = am
                savedAppUid = appUid
                savedExcludedUids = excludedUids.copyOf()
                pipeFd = pipeWriteFd
                pipeOut = FileOutputStream(pipeWriteFd.fileDescriptor)
                paused.set(false)

                val regResult = registerPolicyAndCreateSinkLocked(ctx, am, appUid, excludedUids)
                if (regResult != "OK") {
                    cleanupLocked()
                    return regResult
                }

                running.set(true)
                val t = Thread({ runPumpLoop() }, "PhoneVBass-PipePump")
                pumpThread = t
                t.start()

                val modeTag = if (usingPcm16) "OK:PCM16" else "OK:FLOAT"
                Log.i(
                    TAG,
                    "AudioPolicy capture started: $modeTag myUid=${Process.myUid()} appUid=$appUid excl=${excludedUids.size}"
                )
                return modeTag
            }
        } finally {
            Binder.restoreCallingIdentity(callerIdent)
        }
    }

    override fun setPolicyPaused(paused: Boolean): String {
        val callerIdent = Binder.clearCallingIdentity()
        try {
            synchronized(lock) {
                if (!running.get()) return "ERR:not_running"
                val wasPaused = this.paused.getAndSet(paused)
                if (wasPaused == paused) return "OK"

                return if (paused) {
                    unregisterAndReleaseSinkLocked()
                    Log.i(TAG, "Policy paused: AudioPolicy unregistered")
                    "OK"
                } else {
                    val ctx = shellContext ?: return "ERR:shell_context_null"
                    val am = audioManager ?: return "ERR:audio_manager_null"
                    val rc = registerPolicyAndCreateSinkLocked(ctx, am, savedAppUid, savedExcludedUids)
                    Log.i(TAG, "Policy resumed: $rc")
                    rc
                }
            }
        } finally {
            Binder.restoreCallingIdentity(callerIdent)
        }
    }

    override fun stopCapture() {
        val callerIdent = Binder.clearCallingIdentity()
        try {
            synchronized(lock) {
                stopCaptureLocked()
            }
        } finally {
            Binder.restoreCallingIdentity(callerIdent)
        }
    }

    override fun destroy() {
        val callerIdent = Binder.clearCallingIdentity()
        try {
            stopCapture()
        } finally {
            Binder.restoreCallingIdentity(callerIdent)
        }
        exitProcess(0)
    }

    private fun runPumpLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
        }

        val floatDirect = ByteBuffer
            .allocateDirect(BLOCK_FRAMES * FRAME_BYTES_FLOAT)
            .order(ByteOrder.nativeOrder())
        val txFloatBytes = ByteArray(BLOCK_FRAMES * FRAME_BYTES_FLOAT)
        val txPcm16Bytes = ByteArray(BLOCK_FRAMES * FRAME_BYTES_PCM16)

        while (running.get()) {
            if (paused.get()) {
                try {
                    Thread.sleep(25)
                } catch (_: InterruptedException) {
                    continue
                }
                continue
            }

            val rec = audioRecord
            val out = pipeOut
            if (rec == null || out == null) {
                try {
                    Thread.sleep(15)
                } catch (_: InterruptedException) {
                    continue
                }
                continue
            }

            try {
                if (!usingPcm16) {
                    floatDirect.clear()
                    val readBytes = rec.read(floatDirect, floatDirect.capacity(), AudioRecord.READ_BLOCKING)
                    if (readBytes < 0) {
                        if (!running.get()) break
                        Thread.sleep(10)
                        continue
                    }
                    if (readBytes == 0) continue
                    floatDirect.position(0)
                    floatDirect.limit(readBytes)
                    floatDirect.get(txFloatBytes, 0, readBytes)
                    out.write(txFloatBytes, 0, readBytes)
                } else {
                    val readBytes = rec.read(txPcm16Bytes, 0, txPcm16Bytes.size, AudioRecord.READ_BLOCKING)
                    if (readBytes < 0) {
                        if (!running.get()) break
                        Thread.sleep(10)
                        continue
                    }
                    if (readBytes == 0) continue
                    out.write(txPcm16Bytes, 0, readBytes)
                }
            } catch (io: IOException) {
                if (running.get()) {
                    Log.w(TAG, "Pipe closed by host (${io.javaClass.simpleName}); unregistering AudioPolicy")
                }
                running.set(false)
                synchronized(lock) {
                    unregisterAndReleaseSinkLocked()
                    cleanupLocked()
                }
                break
            } catch (_: InterruptedException) {
                continue
            } catch (t: Throwable) {
                Log.w(TAG, "Pump error: ${t.javaClass.simpleName}: ${t.message}")
                if (!running.get()) break
            }
        }
    }

    private fun stopCaptureLocked() {
        running.set(false)
        paused.set(false)

        // Unregister AudioPolicy FIRST so no third-party audio stays routed to a dead sink.
        unregisterAndReleaseSinkLocked()

        val t = pumpThread
        pumpThread = null
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.interrupt()
                t.join(800)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        cleanupLocked()
    }

    private fun cleanupLocked() {
        unregisterAndReleaseSinkLocked()
        val out = pipeOut
        pipeOut = null
        try {
            out?.close()
        } catch (_: Throwable) {
        }
        val fd = pipeFd
        pipeFd = null
        safeCloseFd(fd)
        unlinkDeathTokenLocked()
        shellContext = null
        audioManager = null
    }

    private fun safeCloseFd(fd: ParcelFileDescriptor?) {
        if (fd != null) {
            try {
                fd.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun unlinkDeathTokenLocked() {
        val token = linkedDeathToken
        linkedDeathToken = null
        if (token != null) {
            try {
                token.unlinkToDeath(deathRecipient, 0)
            } catch (_: Throwable) {
            }
        }
    }

    private fun unregisterAndReleaseSinkLocked() {
        val rec = audioRecord
        audioRecord = null
        try {
            rec?.stop()
        } catch (_: Throwable) {
        }
        try {
            rec?.release()
        } catch (_: Throwable) {
        }

        val policy = audioPolicyObj
        val am = audioManager
        audioPolicyObj = null
        if (policy != null && am != null) {
            try {
                am.javaClass.getMethod("unregisterAudioPolicy", policy.javaClass).invoke(am, policy)
            } catch (t: Throwable) {
                try {
                    am.javaClass.getMethod("unregisterAudioPolicyAsync", policy.javaClass).invoke(am, policy)
                } catch (_: Throwable) {
                    Log.w(TAG, "unregisterAudioPolicy failed: ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        }
    }

    private fun registerPolicyAndCreateSinkLocked(
        ctx: Context,
        am: AudioManager,
        appUid: Int,
        excludedUids: IntArray
    ): String {
        unregisterAndReleaseSinkLocked()

        val encodings = intArrayOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)
        var lastError = "ERR:unknown"

        for (encoding in encodings) {
            val attempt = tryRegisterPolicy(ctx, am, appUid, excludedUids, encoding)
            if (attempt == "OK") {
                usingPcm16 = (encoding == AudioFormat.ENCODING_PCM_16BIT)
                return "OK"
            }
            lastError = attempt
            if (attempt.startsWith("ERR:self_exclude_failed")) {
                return attempt
            }
        }
        return lastError
    }

    @SuppressLint("PrivateApi")
    private fun tryRegisterPolicy(
        ctx: Context,
        am: AudioManager,
        appUid: Int,
        excludedUids: IntArray,
        encoding: Int
    ): String {
        var registeredPolicy: Any? = null
        return try {
            val mixingRuleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
            val mixingRuleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val audioMixClass = Class.forName("android.media.audiopolicy.AudioMix")
            val audioMixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val audioPolicyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
            val audioPolicyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")

            val ruleBuilder = mixingRuleBuilderClass.getDeclaredConstructor().newInstance()

            val usages = intArrayOf(
                AudioAttributes.USAGE_MEDIA,
                AudioAttributes.USAGE_GAME,
                AudioAttributes.USAGE_UNKNOWN
            )
            for (usage in usages) {
                val attrs = AudioAttributes.Builder().setUsage(usage).build()
                val err = invokeAddUsageRule(mixingRuleBuilderClass, ruleBuilder, attrs)
                if (err != null) {
                    return "ERR:add_usage_rule_failed:$err"
                }
            }

            // CRITICAL SELF-EXCLUSION: shell UID (2000) and host app UID MUST be excluded.
            val mandatoryExcludes = linkedSetOf(Process.myUid())
            if (appUid > 0) mandatoryExcludes.add(appUid)
            for (uid in mandatoryExcludes) {
                val err = invokeExcludeUidRule(mixingRuleBuilderClass, ruleBuilder, uid)
                if (err != null) {
                    return "ERR:self_exclude_failed:uid=$uid:$err"
                }
            }
            for (uid in excludedUids) {
                if (uid > 0 && !mandatoryExcludes.contains(uid)) {
                    val err = invokeExcludeUidRule(mixingRuleBuilderClass, ruleBuilder, uid)
                    if (err != null) {
                        Log.w(TAG, "Optional exclude uid=$uid failed: $err")
                    }
                }
            }

            val mixingRule = mixingRuleBuilderClass.getMethod("build").invoke(ruleBuilder)
            val mixBuilder = audioMixBuilderClass.getDeclaredConstructor(mixingRuleClass).newInstance(mixingRule)

            // MIX_TYPE_PLAYERS (RULE_MATCH_ATTRIBUTE_USAGE) REQUIRES CHANNEL_OUT_STEREO (0x0C).
            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(encoding)
                .build()
            audioMixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
            // Pure exclusive loopback: ROUTE_FLAG_LOOP_BACK (0x2) ONLY — NO ROUTE_FLAG_RENDER (0x1).
            audioMixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
                .invoke(mixBuilder, ROUTE_FLAG_LOOP_BACK)

            val audioMix = audioMixBuilderClass.getMethod("build").invoke(mixBuilder)

            val policyBuilder = audioPolicyBuilderClass.getDeclaredConstructor(Context::class.java)
                .newInstance(ctx)
            audioPolicyBuilderClass.getMethod("addMix", audioMixClass).invoke(policyBuilder, audioMix)
            try {
                Looper.getMainLooper()?.let { looper ->
                    audioPolicyBuilderClass.getMethod("setLooper", Looper::class.java)
                        .invoke(policyBuilder, looper)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "AudioPolicy.Builder.setLooper skipped: ${t.javaClass.simpleName}: ${t.message}")
            }

            val policy = audioPolicyBuilderClass.getMethod("build").invoke(policyBuilder)
            val regRc = am.javaClass.getMethod("registerAudioPolicy", audioPolicyClass)
                .invoke(am, policy) as? Int ?: -1
            if (regRc != 0) {
                Log.e(TAG, "registerAudioPolicy returned $regRc (enc=$encoding)")
                return "ERR:registerAudioPolicy=$regRc(enc=$encoding)"
            }
            registeredPolicy = policy

            var sink = try {
                audioPolicyClass.getMethod("createAudioRecordSink", audioMixClass)
                    .invoke(policy, audioMix) as? AudioRecord
            } catch (t: Throwable) {
                val c = t.cause ?: t
                Log.w(TAG, "createAudioRecordSink threw: ${c.javaClass.simpleName}: ${c.message}")
                null
            }
            if (sink == null || sink.state != AudioRecord.STATE_INITIALIZED) {
                val st = sink?.state ?: -1
                Log.w(TAG, "createAudioRecordSink invalid (state=$st, enc=$encoding); trying direct REMOTE_SUBMIX builder")
                try {
                    sink?.release()
                } catch (_: Throwable) {
                }
                sink = buildDirectSubmixRecord(ctx, audioMixClass, audioMix, encoding)
            }
            if (sink == null || sink.state != AudioRecord.STATE_INITIALIZED) {
                val st = sink?.state ?: -1
                Log.e(TAG, "Both createAudioRecordSink and direct submix builder failed (state=$st, enc=$encoding)")
                try {
                    sink?.release()
                } catch (_: Throwable) {
                }
                am.javaClass.getMethod("unregisterAudioPolicy", audioPolicyClass).invoke(am, policy)
                return "ERR:createAudioRecordSink_state=$st(enc=$encoding)"
            }

            sink.startRecording()
            audioPolicyObj = policy
            audioRecord = sink
            Log.i(
                TAG,
                "AudioPolicy registered & sink recording (enc=$encoding, bufFrames=${sink.bufferSizeInFrames}, session=${sink.audioSessionId})"
            )
            "OK"
        } catch (t: Throwable) {
            if (registeredPolicy != null) {
                try {
                    val audioPolicyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                    am.javaClass.getMethod("unregisterAudioPolicy", audioPolicyClass)
                        .invoke(am, registeredPolicy)
                } catch (_: Throwable) {
                }
            }
            val cause = t.cause ?: t
            val msg = "ERR:${cause.javaClass.simpleName}:${cause.message.orEmpty()}(enc=$encoding)"
            Log.e(TAG, "tryRegisterPolicy failed: $msg")
            msg
        }
    }

    private fun invokeAddUsageRule(
        builderClass: Class<*>,
        builder: Any,
        attrs: AudioAttributes
    ): String? {
        val errs = StringBuilder()
        try {
            builderClass.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
                .invoke(builder, attrs, RULE_MATCH_ATTRIBUTE_USAGE)
            return null
        } catch (t: Throwable) {
            val c = t.cause ?: t
            errs.append("addRule(${c.javaClass.simpleName}:${c.message});")
        }
        try {
            builderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
                .invoke(builder, RULE_MATCH_ATTRIBUTE_USAGE, attrs)
            return null
        } catch (t: Throwable) {
            val c = t.cause ?: t
            errs.append("addMixRule(${c.javaClass.simpleName}:${c.message});")
        }
        val avail = builderClass.methods.filter { it.name.contains("Rule", ignoreCase = true) }
            .joinToString(",") { "${it.name}(${it.parameterTypes.joinToString("|") { p -> p.simpleName }})" }
        Log.e(TAG, "invokeAddUsageRule failed: $errs avail=[$avail]")
        return errs.toString()
    }

    private fun invokeExcludeUidRule(
        builderClass: Class<*>,
        builder: Any,
        uid: Int
    ): String? {
        val errs = StringBuilder()
        try {
            builderClass.getMethod("excludeMixRule", Int::class.javaPrimitiveType, Any::class.java)
                .invoke(builder, RULE_MATCH_UID, Integer.valueOf(uid))
            return null
        } catch (t: Throwable) {
            val c = t.cause ?: t
            errs.append("excludeMixRule(${c.javaClass.simpleName}:${c.message});")
        }
        try {
            builderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
                .invoke(builder, RULE_EXCLUDE_UID, Integer.valueOf(uid))
            return null
        } catch (t: Throwable) {
            val c = t.cause ?: t
            errs.append("addMixRule(${c.javaClass.simpleName}:${c.message});")
        }
        try {
            builderClass.getMethod("excludeRule", Any::class.java, Int::class.javaPrimitiveType)
                .invoke(builder, Integer.valueOf(uid), RULE_MATCH_UID)
            return null
        } catch (t: Throwable) {
            val c = t.cause ?: t
            errs.append("excludeRule(${c.javaClass.simpleName}:${c.message});")
        }
        val avail = builderClass.methods.filter { it.name.contains("Rule", ignoreCase = true) }
            .joinToString(",") { "${it.name}(${it.parameterTypes.joinToString("|") { p -> p.simpleName }})" }
        Log.e(TAG, "invokeExcludeUidRule failed: $errs avail=[$avail]")
        return errs.toString()
    }

    private fun ensureMainLooper() {
        try {
            if (Looper.getMainLooper() == null) {
                @Suppress("DEPRECATION")
                Looper.prepareMainLooper()
            }
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("PrivateApi")
    private fun resolveEffectiveShellContext(): Context? {
        // Prefer system-parented com.android.shell context so mOpPackageName / mAttributionSource
        // are not inherited from the host app context.
        var ctx: Context? = resolveShellContextOnMainThread()
        if (ctx == null && injectedContext != null) {
            ctx = if (Process.myUid() == 2000 && injectedContext.packageName != "com.android.shell") {
                try {
                    injectedContext.createPackageContext(
                        "com.android.shell",
                        Context.CONTEXT_IGNORE_SECURITY
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "injected.createPackageContext(shell) failed: ${t.javaClass.simpleName}: ${t.message}")
                    injectedContext
                }
            } else {
                injectedContext
            }
        }
        if (ctx != null && Process.myUid() == 2000) {
            patchShellAttribution(ctx, "shellCtx")
            patchCurrentProcessShellAttribution()
        }
        return ctx
    }

    @SuppressLint("PrivateApi")
    private fun patchCurrentProcessShellAttribution() {
        try {
            val atCls = Class.forName("android.app.ActivityThread")
            val at = try {
                atCls.getMethod("currentActivityThread").invoke(null)
            } catch (_: Throwable) {
                null
            } ?: return

            val curApp = try {
                atCls.getMethod("currentApplication").invoke(null) as? Context
            } catch (_: Throwable) {
                null
            }
            if (curApp != null) {
                patchShellAttribution(curApp, "currentApplication")
            }

            try {
                val initField = atCls.getDeclaredField("mInitialApplication")
                initField.isAccessible = true
                val initApp = initField.get(at) as? Context
                if (initApp != null && initApp !== curApp) {
                    patchShellAttribution(initApp, "mInitialApplication")
                }
            } catch (_: Throwable) {
            }

            try {
                val boundField = atCls.getDeclaredField("mBoundApplication")
                boundField.isAccessible = true
                val boundApp = boundField.get(at)
                if (boundApp != null) {
                    val appInfoField = boundApp.javaClass.getDeclaredField("appInfo")
                    appInfoField.isAccessible = true
                    val appInfo = appInfoField.get(boundApp)
                    if (appInfo != null) {
                        setFieldRecursive(appInfo, "packageName", "com.android.shell")
                        setFieldRecursive(appInfo, "uid", Process.myUid())
                        Log.i(TAG, "Patched mBoundApplication.appInfo to com.android.shell uid=${Process.myUid()}")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "mBoundApplication patch skipped: ${t.javaClass.simpleName}: ${t.message}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "patchCurrentProcessShellAttribution failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    @SuppressLint("PrivateApi")
    private fun buildDirectSubmixRecord(
        ctx: Context,
        audioMixClass: Class<*>,
        audioMix: Any?,
        encoding: Int
    ): AudioRecord? {
        if (audioMix == null) return null
        return try {
            val reg = audioMixClass.getMethod("getRegistration").invoke(audioMix) as? String
            if (reg.isNullOrEmpty()) {
                Log.e(TAG, "audioMix.getRegistration() returned null/empty")
                return null
            }
            val attrsBuilder = AudioAttributes.Builder()
            attrsBuilder.javaClass.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType)
                .invoke(attrsBuilder, AUDIO_SOURCE_REMOTE_SUBMIX)
            attrsBuilder.javaClass.getMethod("addTag", String::class.java)
                .invoke(attrsBuilder, "addr=$reg")
            val attrs = attrsBuilder.build()

            val frameBytes = if (encoding == AudioFormat.ENCODING_PCM_16BIT) FRAME_BYTES_PCM16 else FRAME_BYTES_FLOAT
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                encoding
            ).coerceAtLeast(BLOCK_FRAMES * frameBytes)
            val bufBytes = maxOf(minBuf, BLOCK_FRAMES * frameBytes * 4)

            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .setEncoding(encoding)
                .build()

            val builder = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufBytes)
            builder.javaClass.getMethod("setAudioAttributes", AudioAttributes::class.java)
                .invoke(builder, attrs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setContext(ctx)
            }
            val rec = builder.build()
            Log.i(TAG, "Direct submix AudioRecord built: state=${rec.state} addr=$reg enc=$encoding bufBytes=$bufBytes")
            rec
        } catch (t: Throwable) {
            val c = t.cause ?: t
            Log.e(TAG, "buildDirectSubmixRecord failed: ${c.javaClass.simpleName}: ${c.message}")
            null
        }
    }

    @SuppressLint("PrivateApi")
    private fun patchShellAttribution(ctx: Context, label: String) {
        var target: Any? = ctx
        while (target is android.content.ContextWrapper) {
            target = target.baseContext
        }
        if (target == null) return

        setFieldRecursive(target, "mOpPackageName", "com.android.shell")
        setFieldRecursive(target, "mBasePackageName", "com.android.shell")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val builderCls = Class.forName("android.content.AttributionSource\$Builder")
                val builder = builderCls.getDeclaredConstructor(Int::class.javaPrimitiveType)
                    .newInstance(Process.myUid())
                builderCls.getMethod("setPackageName", String::class.java)
                    .invoke(builder, "com.android.shell")
                val shellAttr = builderCls.getMethod("build").invoke(builder)
                if (shellAttr != null) {
                    val patched = setFieldRecursive(target, "mAttributionSource", shellAttr)
                    Log.i(TAG, "Patched shell AttributionSource [$label] on ${target.javaClass.simpleName}: ok=$patched")
                }
            } catch (t: Throwable) {
                val c = t.cause ?: t
                Log.w(TAG, "patchShellAttribution [$label] failed: ${c.javaClass.simpleName}: ${c.message}")
            }
        }
    }

    private fun setFieldRecursive(target: Any, fieldName: String, value: Any): Boolean {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(fieldName)
                f.isAccessible = true
                f.set(target, value)
                return true
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            } catch (t: Throwable) {
                Log.w(TAG, "setField($fieldName) failed: ${t.javaClass.simpleName}: ${t.message}")
                return false
            }
        }
        return false
    }

    private fun safeOpPackageName(ctx: Context): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ctx.opPackageName
            } else {
                "n/a"
            }
        } catch (t: Throwable) {
            "err:${t.javaClass.simpleName}"
        }
    }

    private fun safeAttrPackageName(ctx: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return "n/a"
        return try {
            val attr = ctx.attributionSource
            attr.packageName ?: "null"
        } catch (t: Throwable) {
            "err:${t.javaClass.simpleName}"
        }
    }

    private fun safeAttrUid(ctx: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return -1
        return try {
            ctx.attributionSource.uid
        } catch (_: Throwable) {
            -1
        }
    }

    private fun resolveShellContextOnMainThread(): Context? {
        val mainLooper = Looper.getMainLooper()
        if (mainLooper == null || Looper.myLooper() === mainLooper) {
            return resolveShellContext()
        }
        var result: Context? = null
        val latch = CountDownLatch(1)
        Handler(mainLooper).post {
            result = resolveShellContext()
            latch.countDown()
        }
        try {
            latch.await(2000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return result
    }

    @SuppressLint("PrivateApi")
    private fun resolveShellContext(): Context? {
        return try {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            var activityThread = try {
                activityThreadClass.getMethod("currentActivityThread").invoke(null)
            } catch (_: Throwable) {
                null
            }
            if (activityThread == null) {
                activityThread = activityThreadClass.getDeclaredMethod("systemMain").invoke(null)
            }
            val systemContext = activityThreadClass.getMethod("getSystemContext")
                .invoke(activityThread) as? Context
            if (systemContext != null) {
                try {
                    return systemContext.createPackageContext(
                        "com.android.shell",
                        Context.CONTEXT_IGNORE_SECURITY
                    )
                } catch (_: Throwable) {
                    return systemContext
                }
            }
            activityThreadClass.getMethod("currentApplication").invoke(null) as? Context
        } catch (t: Throwable) {
            Log.w(TAG, "resolveShellContext failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    companion object {
        private const val TAG = "AudioPolicySvc"
        private const val RULE_MATCH_ATTRIBUTE_USAGE = 0x1
        private const val RULE_MATCH_UID = 0x4
        private const val RULE_EXCLUDE_UID = 0x8004
        private const val ROUTE_FLAG_LOOP_BACK = 0x2
        private const val AUDIO_SOURCE_REMOTE_SUBMIX = 8

        private const val SAMPLE_RATE = 48000
        private const val CHANNELS = AudioLoopMath.CHANNELS
        private const val FLOAT_BYTES = 4
        private const val SHORT_BYTES = 2
        private const val BLOCK_FRAMES = AudioLoopMath.BLOCK_FRAMES
        private const val FRAME_BYTES_FLOAT = CHANNELS * FLOAT_BYTES
        private const val FRAME_BYTES_PCM16 = CHANNELS * SHORT_BYTES
    }
}
