package top.wsdx233.r2droid.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.util.concurrent.TimeUnit

/**
 * Shell bridge with automatic channel selection.
 *
 * Order: Shizuku (uid 2000) -> root (su) -> rish -> adb -> app sandbox.
 *
 * Every Shizuku call goes through reflection so the module keeps compiling even if the
 * bundled artifact changes shape, and so a missing/denied Shizuku degrades to the next
 * channel instead of throwing.
 */
object ShizukuShell {

    private const val TAG = "ShizukuShell"
    const val PERMISSION_REQUEST_CODE = 0x5344 // "SD"
    private const val MAX_OUTPUT_CHARS = 64 * 1024
    private const val DEFAULT_TIMEOUT_MS = 30_000L

    enum class Channel(val label: String) {
        SHIZUKU("shizuku"),
        ROOT("root"),
        RISH("rish"),
        ADB("adb"),
        SANDBOX("sandbox")
    }

    data class ShellResult(val channel: Channel, val exitCode: Int, val output: String) {
        fun render(): String = "via=${channel.label} exit=$exitCode\n$output"
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var rootChecked = false

    @Volatile
    private var rootAvailable = false

    private val shizukuClass: Class<*>? =
        runCatching { Class.forName("rikka.shizuku.Shizuku") }.getOrNull()

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    val packageName: String?
        get() = appContext?.packageName

    // region Shizuku status

    private fun invokeStatic(name: String, vararg args: Any?): Any? = runCatching {
        val cls = shizukuClass ?: return null
        val method = cls.methods.firstOrNull { it.name == name && it.parameterCount == args.size }
            ?: return null
        method.invoke(null, *args)
    }.getOrNull()

    fun isShizukuApiBundled(): Boolean = shizukuClass != null

    fun isShizukuAlive(): Boolean = invokeStatic("pingBinder") as? Boolean ?: false

    fun isShizukuPreV11(): Boolean = invokeStatic("isPreV11") as? Boolean ?: true

    fun hasShizukuPermission(): Boolean {
        if (!isShizukuAlive()) return false
        val granted = invokeStatic("checkSelfPermission") as? Int ?: return false
        return granted == PackageManager.PERMISSION_GRANTED
    }

    fun requestShizukuPermission(): Boolean {
        if (!isShizukuAlive() || isShizukuPreV11()) return false
        return invokeStatic("requestPermission", PERMISSION_REQUEST_CODE) != null
    }

    fun hasRoot(): Boolean {
        if (rootChecked) return rootAvailable
        rootAvailable = runCatching {
            val process = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val finished = process.waitFor(4, TimeUnit.SECONDS)
            if (!finished) {
                process.destroy()
                false
            } else {
                process.exitValue() == 0 && process.inputStream.bufferedReader().use { it.readText() }
                    .contains("uid=0")
            }
        }.getOrDefault(false)
        rootChecked = true
        return rootAvailable
    }

    fun statusReport(): String {
        val lines = mutableListOf<String>()
        lines += "package=${packageName ?: "unknown"}"
        lines += "shizuku_api_bundled=${isShizukuApiBundled()}"
        lines += "shizuku_alive=${isShizukuAlive()}"
        lines += "shizuku_granted=${hasShizukuPermission()}"
        lines += "root=${hasRoot()}"
        lines += "rish=${commandExists("rish")}"
        lines += "adb=${commandExists("adb")}"
        val best = activeChannel()
        lines += "active_channel=${best.label}"
        lines += when (best) {
            Channel.SHIZUKU, Channel.ROOT ->
                "hint=full device access is available; shell commands run as the privileged user"
            Channel.RISH, Channel.ADB ->
                "hint=rish/adb wrapper found on PATH; commands run as the shell user"
            Channel.SANDBOX ->
                "hint=only app-sandbox shell available; start Shizuku and grant access, " +
                    "or root the device, to control the phone"
        }
        return lines.joinToString("\n")
    }

    private fun commandExists(name: String): Boolean = runCatching {
        ProcessBuilder("sh", "-c", "command -v $name").redirectErrorStream(true).start().let {
            val done = it.waitFor(3, TimeUnit.SECONDS)
            if (!done) {
                it.destroy()
                false
            } else {
                it.exitValue() == 0 && it.inputStream.bufferedReader().use { r -> r.readText().trim().isNotEmpty() }
            }
        }
    }.getOrDefault(false)

    fun activeChannel(): Channel = when {
        hasShizukuPermission() -> Channel.SHIZUKU
        hasRoot() -> Channel.ROOT
        commandExists("rish") -> Channel.RISH
        commandExists("adb") -> Channel.ADB
        else -> Channel.SANDBOX
    }

    // endregion

    // region Execution

    fun exec(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ShellResult {
        val failures = StringBuilder()

        if (hasShizukuPermission()) {
            runCatching { execViaShizuku(command, timeoutMs) }
                .onSuccess { return it }
                .onFailure { failures.append("shizuku: ${it.message ?: it.javaClass.simpleName}\n") }
        }

        if (hasRoot()) {
            runCatching { execProcess(arrayOf("su", "-c", command), Channel.ROOT, timeoutMs) }
                .onSuccess { return it }
                .onFailure { failures.append("root: ${it.message ?: it.javaClass.simpleName}\n") }
        }

        runCatching { execProcess(arrayOf("rish", "-c", command), Channel.RISH, timeoutMs) }
            .onSuccess { return it }
            .onFailure { failures.append("rish: ${it.message ?: it.javaClass.simpleName}\n") }

        runCatching { execProcess(arrayOf("adb", "shell", command), Channel.ADB, timeoutMs) }
            .onSuccess { return it }
            .onFailure { failures.append("adb: ${it.message ?: it.javaClass.simpleName}\n") }

        return runCatching { execProcess(arrayOf("sh", "-c", command), Channel.SANDBOX, timeoutMs) }
            .getOrElse {
                ShellResult(
                    Channel.SANDBOX,
                    -1,
                    "no shell channel available\n${failures}${it.message ?: it.javaClass.simpleName}"
                )
            }
    }

    /** Grants a runtime/permission to a package using whichever privileged channel is live. */
    fun grant(packageName: String, permission: String): ShellResult =
        exec("pm grant $packageName $permission")

    private fun execProcess(
        commandLine: Array<String>,
        channel: Channel,
        timeoutMs: Long
    ): ShellResult {
        val process = ProcessBuilder(*commandLine).redirectErrorStream(true).start()
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (!finished) {
            process.destroy()
            return ShellResult(channel, -1, "${output.take(MAX_OUTPUT_CHARS)}\n[timed out after ${timeoutMs}ms]")
        }
        return ShellResult(channel, process.exitValue(), output.take(MAX_OUTPUT_CHARS))
    }

    private fun execViaShizuku(command: String, timeoutMs: Long): ShellResult {
        val cls = shizukuClass ?: error("Shizuku API artifact is not bundled")
        val newProcess = cls.methods.firstOrNull { it.name == "newProcess" && it.parameterCount == 3 }
            ?: error("Shizuku.newProcess(int) is not available")
        val remote = newProcess.invoke(null, arrayOf("sh", "-c", command), null, null)
            ?: error("Shizuku returned no process")
        val process = remote as? Process ?: wrapRemoteProcess(remote)
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (!finished) {
            process.destroy()
            return ShellResult(
                Channel.SHIZUKU,
                -1,
                "${output.take(MAX_OUTPUT_CHARS)}\n[timed out after ${timeoutMs}ms]"
            )
        }
        return ShellResult(Channel.SHIZUKU, process.exitValue(), output.take(MAX_OUTPUT_CHARS))
    }

    /**
     * Shizuku.newProcess hands back moe.shizuku.server.IRemoteProcess. The bundled
     * ShizukuRemoteProcess(Parcel) adapter turns it back into a java.lang.Process.
     */
    private fun wrapRemoteProcess(remote: Any): Process {
        val adapterClass = runCatching {
            Class.forName("rikka.shizuku.ShizukuRemoteProcess")
        }.getOrElse { error("ShizukuRemoteProcess is not bundled: ${it.message}") }
        val asBinder = remote.javaClass.methods.firstOrNull {
            it.name == "asBinder" && it.parameterCount == 0
        } ?: error("remote process is not an IInterface")
        val binder = asBinder.invoke(remote) as? IBinder ?: error("remote process has no binder")
        val parcel = Parcel.obtain()
        return try {
            parcel.writeStrongBinder(binder)
            parcel.setDataPosition(0)
            val ctor = adapterClass.getConstructor(Parcel::class.java)
            ctor.newInstance(parcel) as Process
        } finally {
            runCatching { parcel.recycle() }
                .onFailure { Log.w(TAG, "parcel recycle failed", it) }
        }
    }

    // endregion
}
