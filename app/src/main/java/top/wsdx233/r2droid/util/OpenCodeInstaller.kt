package top.wsdx233.r2droid.util

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Installs OpenCode inside the Ubuntu (proot) rootfs.
 *
 * The binary is placed straight into <rootfs>/usr/local/bin, so no proot, no curl and no
 * package manager is involved: the app downloads and unpacks it with its own code.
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
    private const val RELEASE_REPO = "sst/opencode"
    private const val LATEST_API = "https://api.github.com/repos/$RELEASE_REPO/releases/latest"
    // glibc build: the Ubuntu rootfs provides glibc, the musl one would need a loader Android lacks.
    private const val ASSET_NAME = "opencode-linux-arm64.tar.gz"
    private const val BINARY_NAME = "opencode"

    private val installMutex = Mutex()

    private val _state = MutableStateFlow(OpenCodeInstallState())
    val state = _state.asStateFlow()

    fun isUbuntuReady(context: Context): Boolean = ProotInstaller.isEnvironmentReady(context)

    private fun guestBinDir(context: Context): File =
        File(ProotInstaller.getRootfsDir(context), "usr/local/bin")

    private fun guestBinary(context: Context): File = File(guestBinDir(context), BINARY_NAME)

    fun isInstalled(context: Context): Boolean =
        isUbuntuReady(context) && guestBinary(context).let { it.isFile && it.canExecute() }

    fun resetState() {
        _state.value = OpenCodeInstallState()
    }

    suspend fun install(context: Context) = installMutex.withLock {
        if (!isUbuntuReady(context)) {
            _state.value = OpenCodeInstallState(
                OpenCodeInstallState.Status.ERROR, 0f,
                "Install Ubuntu first: Features > Install Ubuntu (proot)."
            )
            return@withLock
        }
        _state.value = OpenCodeInstallState(OpenCodeInstallState.Status.FETCHING, 0f, "Looking up the latest release…")
        runCatching { withContext(Dispatchers.IO) { downloadAndInstall(context) } }
            .onSuccess { version ->
                _state.value = OpenCodeInstallState(
                    OpenCodeInstallState.Status.DONE, 1f, "OpenCode $version installed in Ubuntu.", version
                )
            }
            .onFailure { error ->
                Log.w(TAG, "OpenCode install failed", error)
                _state.value = OpenCodeInstallState(
                    OpenCodeInstallState.Status.ERROR, 0f, error.message ?: "Install failed."
                )
            }
    }

    /** Opens the Ubuntu terminal straight into the OpenCode interface. */
    fun launch(context: Context) {
        TerminalLauncher.startInUbuntu(context, startupCommand = "opencode")
    }

    private fun downloadAndInstall(context: Context): String {
        val release = fetchLatestRelease()
        val tag = release.optString("tag_name").ifBlank { "latest" }
        val url = release.optJSONArray("assets")?.let { assets ->
            (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name") == ASSET_NAME }
                ?.optString("browser_download_url")
        }?.takeIf { it.isNotBlank() } ?: error("No $ASSET_NAME asset in the latest $RELEASE_REPO release.")

        _state.value = OpenCodeInstallState(
            OpenCodeInstallState.Status.DOWNLOADING, 0f, "Downloading $ASSET_NAME…", tag
        )
        val cache = File(context.cacheDir, "opencode").apply { mkdirs() }
        val archive = File(cache, ASSET_NAME)
        try {
            download(url, archive)
            _state.value = OpenCodeInstallState(
                OpenCodeInstallState.Status.EXTRACTING, 1f, "Extracting into the Ubuntu rootfs…", tag
            )
            extractInto(archive, context)
            return tag
        } finally {
            archive.delete()
        }
    }

    private fun fetchLatestRelease(): JSONObject {
        val connection = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "r2droid")
        }
        return try {
            val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (connection.responseCode !in 200..299) error("GitHub returned HTTP ${connection.responseCode}.")
            JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun download(url: String, target: File) {
        var current = URL(url)
        var connection: HttpURLConnection
        var redirects = 0
        while (true) {
            connection = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "r2droid")
            }
            val code = connection.responseCode
            if (code in 300..399 && redirects < 5) {
                val location = connection.getHeaderField("Location") ?: break
                connection.disconnect()
                current = URL(current, location)
                redirects++
                continue
            }
            if (code !in 200..299) {
                connection.disconnect()
                error("Download failed with HTTP $code.")
            }
            break
        }
        val total = connection.contentLengthLong
        connection.inputStream.use { input ->
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(64 * 1024)
                var written = 0L
                var last = -1
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    written += read
                    if (total > 0) {
                        val percent = ((written * 100) / total).toInt()
                        if (percent != last) {
                            last = percent
                            _state.value = _state.value.copy(
                                status = OpenCodeInstallState.Status.DOWNLOADING,
                                progress = written.toFloat() / total.toFloat(),
                                message = "Downloading… $percent% (${written / 1024 / 1024} / ${total / 1024 / 1024} MB)"
                            )
                        }
                    }
                }
            }
        }
        connection.disconnect()
    }

    private fun extractInto(archive: File, context: Context) {
        val dir = guestBinDir(context).apply { mkdirs() }
        val target = File(dir, BINARY_NAME)
        val temporary = File(dir, "$BINARY_NAME.download")
        archive.inputStream().use { fileInput ->
            TarArchiveInputStream(GzipCompressorInputStream(fileInput)).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    if (entry.isDirectory) continue
                    if (entry.name.substringAfterLast('/') != BINARY_NAME) continue
                    FileOutputStream(temporary).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = tar.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                    break
                }
            }
        }
        if (!temporary.isFile) error("The archive did not contain an $BINARY_NAME binary.")
        if (target.exists()) target.delete()
        if (!temporary.renameTo(target)) error("Could not move the binary into place.")
        target.setExecutable(true, false)
    }
}
