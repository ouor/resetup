package com.ouor.resetup

import android.annotation.SuppressLint
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Runs inside the Shizuku process with shell (or root) rights. */
@Keep
class ShellService(private val context: Context) : IShell.Stub() {
    override fun destroy() = exitProcess(0)

    override fun exec(command: String, stdin: ParcelFileDescriptor?, timeoutSec: Int): String {
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        var timedOut = false
        thread(isDaemon = true) {
            if (!process.waitFor(timeoutSec.toLong(), TimeUnit.SECONDS)) {
                timedOut = true
                process.destroyForcibly()
            }
        }
        // Fed on its own thread so a chatty command cannot block on a full output pipe.
        thread(isDaemon = true) {
            runCatching {
                process.outputStream.use { out ->
                    stdin?.let { ParcelFileDescriptor.AutoCloseInputStream(it).use { input -> input.copyTo(out, 1 shl 17) } }
                }
            }
        }
        val output = runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("")
        val code = if (timedOut) TIMEOUT else process.waitFor()
        return "$code\n${output.takeLast(MAX_OUTPUT)}" // a binder reply is limited to about 1 MB
    }

    @SuppressLint("MissingPermission")
    override fun wallpaper(which: Int): ParcelFileDescriptor? = WallpaperManager.getInstance(context).getWallpaperFile(which)

    companion object {
        const val TIMEOUT = 124
        private const val MAX_OUTPUT = 200_000
    }
}

class Output(val code: Int, val text: String) {
    val ok get() = code == 0
}

class ShellLost : IOException("Shizuku 연결이 끊겼습니다")

object Shell {
    enum class State { NotInstalled, NotRunning, NoPermission, Connecting, Ready }

    val state = MutableStateFlow(State.NotRunning)
    @Volatile private var service: IShell? = null
    private lateinit var context: Context

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(context, ShellService::class.java))
            .daemon(false).processNameSuffix("shell").version(BuildConfig.VERSION_CODE)
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = IShell.Stub.asInterface(binder)
            state.value = State.Ready
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            state.value = State.Connecting
            // Shizuku drops the old connection right after this call, and a new bind made now would go with it.
            Handler(Looper.getMainLooper()).postDelayed(::refresh, 300)
        }
    }

    fun init(context: Context) {
        this.context = context
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { service = null; refresh() }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        state.value = when {
            !Shizuku.pingBinder() -> if (installed()) State.NotRunning else State.NotInstalled
            Shizuku.isPreV11() -> State.NotRunning
            runCatching { Shizuku.checkSelfPermission() }.getOrNull() != PackageManager.PERMISSION_GRANTED -> State.NoPermission
            service?.asBinder()?.pingBinder() == true -> State.Ready
            else -> State.Connecting.also { runCatching { Shizuku.bindUserService(args, connection) } }
        }
    }

    /** False when the user chose "don't ask again", so only the Shizuku app can grant it. */
    fun requestPermission(): Boolean = runCatching {
        if (Shizuku.shouldShowRequestPermissionRationale()) return false
        Shizuku.requestPermission(1)
        true
    }.getOrDefault(false)

    private fun installed() = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    /** Waits out a short reconnect instead of failing right away. */
    private suspend fun ready(): IShell {
        service?.takeIf { it.asBinder().pingBinder() }?.let { return it }
        withContext(Dispatchers.Main) { refresh() }
        withTimeoutOrNull(5_000) { state.first { it == State.Ready } }
        return service ?: throw ShellLost()
    }

    suspend fun run(command: String, timeoutSec: Int = 30): Output = withContext(Dispatchers.IO) { call(ready(), command, null, timeoutSec) }

    /** Streams [input] into the command. A pipe is used because shell may not read our files directly. */
    suspend fun feed(command: String, input: InputStream, timeoutSec: Int = 600): Output = withContext(Dispatchers.IO) {
        val shell = ready()
        coroutineScope {
            val (read, write) = ParcelFileDescriptor.createPipe()
            var readError: IOException? = null
            val pump = launch {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    val buffer = ByteArray(1 shl 17)
                    while (true) {
                        val n = try { input.read(buffer) } catch (e: IOException) { readError = e; break }
                        if (n < 0) break
                        try { out.write(buffer, 0, n) } catch (_: IOException) { break } // the command ended early; its output says why
                    }
                }
            }
            val result = read.use { call(shell, command, it, timeoutSec) }
            pump.join()
            readError?.let { throw it }
            result
        }
    }

    suspend fun wallpaper(which: Int): InputStream? = withContext(Dispatchers.IO) {
        try {
            ready().wallpaper(which)?.let { ParcelFileDescriptor.AutoCloseInputStream(it) }
        } catch (e: android.os.RemoteException) {
            throw ShellLost()
        }
    }

    private fun call(shell: IShell, command: String, stdin: ParcelFileDescriptor?, timeoutSec: Int): Output {
        val reply = try {
            shell.exec(command, stdin, timeoutSec)
        } catch (e: android.os.RemoteException) {
            throw ShellLost()
        }
        return Output(reply.substringBefore('\n').toInt(), reply.substringAfter('\n').trim())
    }

    const val PACKAGE = "moe.shizuku.privileged.api"
}

/** Quotes a value for sh. Everything read from a snapshot goes through this. */
fun q(value: String) = "'" + value.replace("'", "'\\''") + "'"
