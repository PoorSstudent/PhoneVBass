package com.phonevbass.audio

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import com.phonevbass.BuildConfig
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * Pure-JVM streaming extractor for `AudioPlaybackConfiguration` lines from `dumpsys audio`
 * or `IBinder.dump()`. Stops early right after the `PlaybackActivityMonitor` players block ends
 * to minimize latency and allocations.
 */
internal object AudioDumpExtractor {
    private val STOP_HEADERS = arrayOf(
        "Audio event log: playback activity",
        "Audio event log: recording",
        "RecordActivityMonitor",
        "Spatializer",
        "AudioDeviceBroker",
        "Audio modes",
        "AudioFocus",
        "MediaFocusControl",
        "Multi-audio focus",
        "Stream volumes",
        "Ringer mode",
        "Muted ",
        "Ducking"
    )

    fun readPlaybackConfigLines(reader: BufferedReader): String {
        val out = StringBuilder(2048)
        var inPlaybackMonitor = false
        var sawPlayersBlock = false
        var line = reader.readLine()
        while (line != null) {
            val trimmed = line.trim()
            if (trimmed.contains("PlaybackActivityMonitor")) {
                inPlaybackMonitor = true
            }
            if (line.contains("AudioPlaybackConfiguration")) {
                inPlaybackMonitor = true
                sawPlayersBlock = true
                out.append(line).append('\n')
            } else if (inPlaybackMonitor && !sawPlayersBlock && trimmed.startsWith("players:")) {
                sawPlayersBlock = true
            } else if (inPlaybackMonitor && sawPlayersBlock && isPostPlaybackHeader(trimmed)) {
                break
            }
            line = reader.readLine()
        }
        return out.toString()
    }

    private fun isPostPlaybackHeader(trimmed: String): Boolean {
        if (trimmed.isEmpty()) return false
        for (header in STOP_HEADERS) {
            if (trimmed.startsWith(header)) return true
        }
        return false
    }
}

internal object AudioBinderDumper {
    @Volatile
    private var directBinderBlocked = false

    @Volatile
    private var cachedGetService: Method? = null

    @Volatile
    private var lookupAttempted = false

    fun dumpPlaybackLinesDirect(): String? {
        if (directBinderBlocked) return null
        val binder = getAudioServiceBinder() ?: return null
        var pipe: Array<ParcelFileDescriptor>? = null
        return try {
            pipe = ParcelFileDescriptor.createPipe()
            val readEnd = pipe[0]
            val writeEnd = pipe[1]
            var result = ""
            val readerThread = Thread({
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
                        BufferedReader(InputStreamReader(input)).use { reader ->
                            result = AudioDumpExtractor.readPlaybackConfigLines(reader)
                        }
                    }
                } catch (_: Throwable) {
                }
            }, "PhoneVBass-BinderRead")
            readerThread.start()
            try {
                binder.dump(writeEnd.fileDescriptor, emptyArray())
            } finally {
                try {
                    writeEnd.close()
                } catch (_: Throwable) {
                }
            }
            readerThread.join(1500)
            result
        } catch (_: SecurityException) {
            directBinderBlocked = true
            try {
                pipe?.get(0)?.close()
            } catch (_: Throwable) {
            }
            try {
                pipe?.get(1)?.close()
            } catch (_: Throwable) {
            }
            null
        } catch (_: Throwable) {
            try {
                pipe?.get(0)?.close()
            } catch (_: Throwable) {
            }
            try {
                pipe?.get(1)?.close()
            } catch (_: Throwable) {
            }
            null
        }
    }

    fun dumpPlaybackLinesProcess(): String? {
        var process: Process? = null
        return try {
            process = ProcessBuilder("dumpsys", "audio")
                .redirectErrorStream(true)
                .start()
            val out = BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                AudioDumpExtractor.readPlaybackConfigLines(reader)
            }
            process.destroy()
            out
        } catch (_: Throwable) {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
            null
        }
    }

    private fun getAudioServiceBinder(): IBinder? {
        if (!lookupAttempted) {
            lookupAttempted = true
            cachedGetService = try {
                val cls = Class.forName("android.os.ServiceManager")
                cls.getMethod("getService", String::class.java)
            } catch (_: Throwable) {
                directBinderBlocked = true
                null
            }
        }
        val method = cachedGetService ?: return null
        return try {
            val binder = method.invoke(null, "audio") as? IBinder
            if (binder == null) {
                directBinderBlocked = true
            }
            binder
        } catch (_: Throwable) {
            directBinderBlocked = true
            null
        }
    }
}

/**
 * Pure-Kotlin Binder interface wire-compatible with Shizuku's UserService protocol
 * (`destroy()` at `FIRST_CALL_TRANSACTION + 16777114`). Avoids Windows `aidl.exe`
 * non-ASCII path encoding bugs while keeping identical IPC behavior.
 */
interface ISessionDumpService : IInterface {
    fun dumpAudio(): String
    fun destroy()

    abstract class Stub : Binder(), ISessionDumpService {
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
                TRANSACTION_DUMP_AUDIO -> {
                    data.enforceInterface(DESCRIPTOR)
                    val result = dumpAudio()
                    reply?.writeNoException()
                    reply?.writeString(result)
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

        private class Proxy(private val remote: IBinder) : ISessionDumpService {
            override fun asBinder(): IBinder = remote

            override fun dumpAudio(): String {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                return try {
                    data.writeInterfaceToken(DESCRIPTOR)
                    remote.transact(TRANSACTION_DUMP_AUDIO, data, reply, 0)
                    reply.readException()
                    reply.readString().orEmpty()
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
            const val DESCRIPTOR = "com.phonevbass.audio.ISessionDumpService"
            const val TRANSACTION_DUMP_AUDIO = IBinder.FIRST_CALL_TRANSACTION
            const val TRANSACTION_DESTROY = IBinder.FIRST_CALL_TRANSACTION + 16777114

            fun asInterface(obj: IBinder?): ISessionDumpService? {
                if (obj == null) return null
                val local = obj.queryLocalInterface(DESCRIPTOR)
                if (local is ISessionDumpService) return local
                return Proxy(obj)
            }
        }
    }
}

/**
 * Privileged Shizuku UserService running under shell/root UID to read `dumpsys audio`
 * so active third-party audio session IDs can be discovered without root.
 */
class SessionDumpUserService : ISessionDumpService.Stub() {
    override fun destroy() {
        exitProcess(0)
    }

    override fun dumpAudio(): String {
        val direct = AudioBinderDumper.dumpPlaybackLinesDirect()
        if (direct != null) {
            return "SRC:shizuku-binder\n$direct"
        }
        val streamed = AudioBinderDumper.dumpPlaybackLinesProcess()
        if (streamed != null) {
            return "SRC:shizuku-proc\n$streamed"
        }
        return "ERROR:Unavailable"
    }
}

/**
 * Manages Shizuku binder lifecycle, permission requests, UserService binding,
 * and ADB-granted DUMP permission fallback for discovering active playback sessions.
 */
object ShizukuBridge {
    data class DumpResult(val text: String?, val source: String)

    const val REQUEST_CODE_SHIZUKU = 4107
    const val ADB_DUMP_COMMAND = "adb shell pm grant com.phonevbass android.permission.DUMP"

    @Volatile
    private var initialized = false

    @Volatile
    private var dumpService: ISessionDumpService? = null

    @Volatile
    private var policyService: IAudioPolicyEngine? = null

    @Volatile
    private var bindingInProgress = false

    @Volatile
    private var policyBindingInProgress = false

    @Volatile
    private var onStateChanged: (() -> Unit)? = null

    @Volatile
    private var pendingPolicyCallbacks = ArrayList<(IAudioPolicyEngine?) -> Unit>()

    private var userServiceArgs: Shizuku.UserServiceArgs? = null
    private var policyUserServiceArgs: Shizuku.UserServiceArgs? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val policyBindTimeoutRunnable = Runnable {
        val callbacks = synchronized(pendingPolicyCallbacks) {
            policyBindingInProgress = false
            val copy = pendingPolicyCallbacks.toList()
            pendingPolicyCallbacks.clear()
            copy
        }
        callbacks.forEach { it(null) }
    }

    private val policyServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            mainHandler.removeCallbacks(policyBindTimeoutRunnable)
            val bound = if (service != null && service.pingBinder()) {
                IAudioPolicyEngine.Stub.asInterface(service)
            } else {
                null
            }
            policyService = bound
            val callbacks = synchronized(pendingPolicyCallbacks) {
                policyBindingInProgress = false
                val copy = pendingPolicyCallbacks.toList()
                pendingPolicyCallbacks.clear()
                copy
            }
            callbacks.forEach { it(bound) }
            onStateChanged?.invoke()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mainHandler.removeCallbacks(policyBindTimeoutRunnable)
            policyService = null
            policyBindingInProgress = false
            onStateChanged?.invoke()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bindingInProgress = false
            dumpService = if (service != null && service.pingBinder()) {
                ISessionDumpService.Stub.asInterface(service)
            } else {
                null
            }
            onStateChanged?.invoke()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindingInProgress = false
            dumpService = null
            onStateChanged?.invoke()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        onStateChanged?.invoke()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        dumpService = null
        policyService = null
        bindingInProgress = false
        policyBindingInProgress = false
        onStateChanged?.invoke()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == REQUEST_CODE_SHIZUKU) {
                onStateChanged?.invoke()
            }
        }

    fun init(onChanged: () -> Unit) {
        onStateChanged = onChanged
        if (initialized) return
        initialized = true
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {
            // Shizuku runtime unavailable on this device.
        }
    }

    fun isAvailable(): Boolean {
        return try {
            Shizuku.pingBinder() && !Shizuku.isPreV11()
        } catch (_: Throwable) {
            false
        }
    }

    fun isPermissionGranted(): Boolean {
        return try {
            if (!isAvailable()) return false
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun hasDumpPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.DUMP
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun requestPermission(requestCode: Int = REQUEST_CODE_SHIZUKU): Boolean {
        return try {
            if (!isAvailable()) return false
            if (isPermissionGranted()) {
                onStateChanged?.invoke()
                return true
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                Shizuku.requestPermission(requestCode)
            } else {
                Shizuku.requestPermission(requestCode)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun ensureBound(context: Context) {
        if (!isPermissionGranted()) return
        val current = dumpService
        if (current != null && current.asBinder().pingBinder()) return
        if (bindingInProgress) return

        val appCtx = context.applicationContext
        val args = userServiceArgs ?: Shizuku.UserServiceArgs(
            ComponentName(appCtx.packageName, SessionDumpUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("session_dump")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
            .also { userServiceArgs = it }

        try {
            bindingInProgress = true
            Shizuku.bindUserService(args, serviceConnection)
        } catch (_: Throwable) {
            bindingInProgress = false
        }
    }

    fun bindAudioPolicyService(
        context: Context,
        onConnected: (IAudioPolicyEngine?) -> Unit
    ) {
        if (!isPermissionGranted()) {
            onConnected(null)
            return
        }
        val existing = policyService
        if (existing != null && existing.asBinder().pingBinder()) {
            onConnected(existing)
            return
        }

        val shouldBind = synchronized(pendingPolicyCallbacks) {
            pendingPolicyCallbacks.add(onConnected)
            if (policyBindingInProgress) {
                false
            } else {
                policyBindingInProgress = true
                true
            }
        }
        if (!shouldBind) return

        val appCtx = context.applicationContext
        val args = policyUserServiceArgs ?: Shizuku.UserServiceArgs(
            ComponentName(appCtx.packageName, AudioPolicyUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("audio_policy")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
            .also { policyUserServiceArgs = it }

        mainHandler.removeCallbacks(policyBindTimeoutRunnable)
        mainHandler.postDelayed(policyBindTimeoutRunnable, 4000L)
        try {
            Shizuku.bindUserService(args, policyServiceConnection)
        } catch (_: Throwable) {
            mainHandler.removeCallbacks(policyBindTimeoutRunnable)
            val callbacks = synchronized(pendingPolicyCallbacks) {
                policyBindingInProgress = false
                val copy = pendingPolicyCallbacks.toList()
                pendingPolicyCallbacks.clear()
                copy
            }
            callbacks.forEach { it(null) }
        }
    }

    fun unbindAudioPolicyService() {
        mainHandler.removeCallbacks(policyBindTimeoutRunnable)
        val args = policyUserServiceArgs
        policyService = null
        synchronized(pendingPolicyCallbacks) {
            policyBindingInProgress = false
            pendingPolicyCallbacks.clear()
        }
        if (args != null) {
            try {
                if (isAvailable()) {
                    Shizuku.unbindUserService(args, policyServiceConnection, true)
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun unbind() {
        val args = userServiceArgs
        dumpService = null
        bindingInProgress = false
        if (args != null) {
            try {
                if (isAvailable()) {
                    Shizuku.unbindUserService(args, serviceConnection, true)
                }
            } catch (_: Throwable) {
                // Ignore disconnect race during teardown.
            }
        }
    }

    /**
     * Queries `AudioPlaybackConfiguration` lines using direct in-process `IBinder.dump()`
     * first (zero fork/exec), falling back to streaming early-stop `dumpsys audio`.
     */
    fun dumpAudioWithSource(context: Context): DumpResult {
        if (isPermissionGranted()) {
            ensureBound(context)
            val svc = dumpService
            if (svc != null && svc.asBinder().pingBinder()) {
                try {
                    val out = svc.dumpAudio()
                    if (!out.isNullOrEmpty() && !out.startsWith("ERROR:")) {
                        return if (out.startsWith("SRC:")) {
                            val nl = out.indexOf('\n')
                            if (nl > 0) {
                                DumpResult(out.substring(nl + 1), out.substring(4, nl))
                            } else {
                                DumpResult("", out.substring(4))
                            }
                        } else {
                            DumpResult(out, "shizuku")
                        }
                    }
                } catch (_: Throwable) {
                    dumpService = null
                }
            }
        }

        if (hasDumpPermission(context)) {
            val direct = AudioBinderDumper.dumpPlaybackLinesDirect()
            if (direct != null) {
                return DumpResult(direct, "local-binder")
            }
            val streamed = AudioBinderDumper.dumpPlaybackLinesProcess()
            if (streamed != null) {
                return DumpResult(streamed, "local-proc")
            }
        }

        return DumpResult(null, "none")
    }

    fun dumpAudioBestEffort(context: Context): String? = dumpAudioWithSource(context).text
}
