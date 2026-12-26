package top.wsdx233.r2droid.util

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Installs the OpenCode CLI inside the Ubuntu (proot) rootfs.
 *
 * The GitHub binaries are linked against /lib/ld-musl-aarch64.so.1, which Android does not have,
 * so they cannot run in the app sandbox. Inside the proot Ubuntu rootfs the official install
 * script resolves everything and `opencode` ends up on PATH.
 */
data class OpenCodeInstallState(
    val status: Status = Status.IDLE,
    val progress: Float = 0f,
    val message: String = "",
    val version: String = ""
) {
    enum class Status { IDLE, FETCHING, DOWNLOADING, EXTRACTING, DONE, ERROR }
}

object OpenCodeInstaller {
    private const val TAG = "OpenCodeInstaller"
    private const val MARKER_NAME = "opencode.installed"
    private const val INSTALL_SCRIPT =
        "curl -fsSL https://opencode.ai/install | bash; " +
            "command -v opencode >/dev/null 2>&1 || \"\$HOME/.opencode/bin/opencode\" --version"

    private val installMutex = Mutex()

    private val _state = MutableStateFlow(OpenCodeInstallState())
    val state = _state.asStateFlow()

    fun getMarker(context: Context): File = File(File(context.filesDir, "opencode"), MARKER_NAME)

    fun isUbuntuReady(context: Context): Boolean = ProotInstaller.isEnvironmentReady(context)

    fun isInstalled(context: Context): Boolean = getMarker(context).isFile && isUbuntuReady(context)

    fun resetState() {
        _state.value = OpenCodeInstallState()
    }

    suspend fun install(context: Context) = installMutex.withLock {
        if (!isUbuntuReady(context)) {
            _state.value = OpenCodeInstallState(
                OpenCodeInstallState.Status.ERROR,
                0f,
                "Install Ubuntu first: Features > Install Ubuntu (proot)."
            )
            return@withLock
        }
        _state.value = OpenCodeInstallState(
            OpenCodeInstallState.Status.DOWNLOADING, 0.2f, "Running the official installer inside Ubuntu…"
        )
        runCatching { withContext(Dispatchers.IO) { runInstaller(context) } }
            .onSuccess { output ->
                val marker = getMarker(context)
                marker.parentFile?.mkdirs()
                marker.writeText(output)
                _state.value = OpenCodeInstallState(
                    OpenCodeInstallState.Status.DONE, 1f, "OpenCode installed in Ubuntu."
                )
            }
            .onFailure { error ->
                Log.w(TAG, "OpenCode install failed", error)
                _state.value = OpenCodeInstallState(
                    OpenCodeInstallState.Status.ERROR,
                    0f,
                    error.message ?: "Install failed."
                )
            }
    }

    /** Opens the Ubuntu terminal straight into the OpenCode interface. */
    fun launch(context: Context) {
        TerminalLauncher.startInUbuntu(context, startupCommand = "opencode")
    }

    private fun runInstaller(context: Context): String {
        val spec = R2Runtime.buildProotShellSpec(
            context = context,
            shellCommand = INSTALL_SCRIPT,
            term = "xterm-256color",
            extraBindPaths = emptySet()
        )
        val builder = ProcessBuilder(spec.command)
            .directory(spec.workingDirectory)
            .redirectErrorStream(true)
        // proot refuses to start without TMPDIR/PROOT_TMP_DIR: they come from the LaunchSpec.
        spec.environment.forEach { (key, value) -> builder.environment()[key] = value }
        val process = builder.start()
        val finished = process.waitFor(15, TimeUnit.MINUTES)
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (!finished) {
            process.destroy()
            error("Installer timed out.\n${output.takeLast(400)}")
        }
        if (process.exitValue() != 0) {
            error("Installer exited with ${process.exitValue()}.\n${output.takeLast(800)}")
        }
        return output
    }
}
