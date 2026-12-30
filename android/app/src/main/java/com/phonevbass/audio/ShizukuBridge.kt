package com.phonevbass.audio

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import androidx.core.content.ContextCompat
import com.phonevbass.BuildConfig
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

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
        return try {
            val process = ProcessBuilder("dumpsys", "audio")
                .redirectErrorStream(true)
                .start()
            val out = StringBuilder(32768)
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    out.append(line).append('\n')
                    line = reader.readLine()
                }
            }
            process.waitFor()
            out.toString()
        } catch (t: Throwable) {
            "ERROR:${t.javaClass.simpleName}:${t.message.orEmpty()}"
        }
    }
}

/**
 * Manages Shizuku binder lifecycle, permission requests, UserService binding,
 * and ADB-granted DUMP permission fallback for discovering active playback sessions.
 */
object ShizukuBridge {
    const val REQUEST_CODE_SHIZUKU = 4107
    const val ADB_DUMP_COMMAND = "adb shell pm grant com.phonevbass android.permission.DUMP"

    @Volatile
    private var initialized = false

    @Volatile
    private var dumpService: ISessionDumpService? = null

    @Volatile
    private var bindingInProgress = false

    @Volatile
    private var onStateChanged: (() -> Unit)? = null

    private var userServiceArgs: Shizuku.UserServiceArgs? = null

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
        bindingInProgress = false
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
     * Queries `dumpsys audio` using Shizuku UserService first, then local process if DUMP
     * permission was granted via ADB. Returns null if neither privileged source is available.
     */
    fun dumpAudioBestEffort(context: Context): String? {
        if (isPermissionGranted()) {
            ensureBound(context)
            val svc = dumpService
            if (svc != null && svc.asBinder().pingBinder()) {
                try {
                    val out = svc.dumpAudio()
                    if (!out.isNullOrEmpty() && !out.startsWith("ERROR:")) {
                        return out
                    }
                } catch (_: Throwable) {
                    dumpService = null
                }
            }
        }

        if (hasDumpPermission(context)) {
            val local = dumpAudioViaLocalProcess()
            if (!local.isNullOrEmpty()) return local
        }

        return null
    }

    private fun dumpAudioViaLocalProcess(): String? {
        return try {
            val process = ProcessBuilder("dumpsys", "audio")
                .redirectErrorStream(true)
                .start()
            val out = StringBuilder(32768)
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    out.append(line).append('\n')
                    line = reader.readLine()
                }
            }
            val code = process.waitFor()
            if (code == 0 && out.isNotEmpty()) out.toString() else null
        } catch (_: Throwable) {
            null
        }
    }
}
