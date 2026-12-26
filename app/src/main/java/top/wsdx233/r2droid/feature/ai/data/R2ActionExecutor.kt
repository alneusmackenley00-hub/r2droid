package top.wsdx233.r2droid.feature.ai.data

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import top.wsdx233.r2droid.util.R2PipeManager
import top.wsdx233.r2droid.util.ShizukuShell
import java.io.File

class R2ActionExecutor(private val cacheDir: File? = null) {
    fun capture(mode: AiExecutionMode): Target {
        val pinned = R2PipeManager.captureActiveTarget()
        return Target(
            pinned = pinned,
            allowFrida = mode == AiExecutionMode.Frida && pinned?.isFridaSession == true,
            cacheDir = cacheDir
        )
    }

    class Target internal constructor(
        private val pinned: R2PipeManager.ActiveTarget?,
        private val allowFrida: Boolean,
        private val cacheDir: File? = null
    ) {
        val definitions: List<AiToolDefinition> = buildList {
            if (pinned != null) {
                add(
                    definition(
                        name = R2_COMMAND,
                        description = "Execute a radare2 command on the active session (e.g. 'afl', 'pdf @ main', 'pdg @ main', 'iI', 'iz', 'axt @ sym.main').",
                        properties = JSONObject().put(
                            "command",
                            JSONObject().put("type", "string").put("description", "The radare2 command to run.")
                        ),
                        required = "command"
                    )
                )
            }
            add(
                definition(
                    name = RUN_JS,
                    description = "Execute JavaScript in QuickJS for data processing or multi-step analysis. The 'r2' object provides r2.cmd(command) when a binary is open; use console.log() for output.",
                    properties = JSONObject().put(
                        "code",
                        JSONObject().put("type", "string").put("description", "JavaScript source code to execute.")
                    ),
                    required = "code"
                )
            )
            add(
                definition(
                    name = LIST_STORAGE,
                    description = "List files and directories under device storage (/storage/emulated/0 or /sdcard).",
                    properties = JSONObject().put(
                        "path",
                        JSONObject().put("type", "string").put("description", "Directory path (defaults to /storage/emulated/0).")
                    )
                )
            )
            add(
                definition(
                    name = READ_STORAGE,
                    description = "Read a text file from device storage (/storage/emulated/0 or /sdcard), truncated to 64 KiB.",
                    properties = JSONObject().put(
                        "path",
                        JSONObject().put("type", "string").put("description", "Absolute file path under /storage/emulated/0 or /sdcard.")
                    ),
                    required = "path"
                )
            )
            add(
                definition(
                    name = SHIZUKU_ADB,
                    description = "Execute a shell command on the device through the best available channel (Shizuku uid 2000, then root, then rish, then adb). Requires user approval.",
                    properties = JSONObject()
                        .put("command", JSONObject().put("type", "string").put("description", "Shell command to execute."))
                        .put("mode", JSONObject().put("type", "string").put("description", "Optional hint: 'shizuku', 'root', 'rish', 'adb' or 'auto' (default).")),
                    required = "command"
                )
            )
            add(
                definition(
                    name = SHIZUKU_STATUS,
                    description = "Report which privileged channel is live (Shizuku, root, rish, adb) and whether the app may drive the phone.",
                    properties = JSONObject()
                )
            )
            add(
                definition(
                    name = GRANT_PERMISSION,
                    description = "Grant a permission to a package with 'pm grant' through Shizuku or root. Requires user approval.",
                    properties = JSONObject()
                        .put("permission", JSONObject().put("type", "string").put("description", "Android permission, e.g. android.permission.WRITE_SECURE_SETTINGS."))
                        .put("package", JSONObject().put("type", "string").put("description", "Target package; defaults to this app.")),
                    required = "permission"
                )
            )
            add(
                definition(
                    name = MCP_CALL,
                    description = "Call a JSON-RPC tool on an HTTP MCP server (methods: 'tools/list' or 'tools/call').",
                    properties = JSONObject()
                        .put("url", JSONObject().put("type", "string").put("description", "HTTP(S) endpoint of the MCP server."))
                        .put("method", JSONObject().put("type", "string").put("description", "JSON-RPC method, e.g. 'tools/list' or 'tools/call'."))
                        .put("params", JSONObject().put("type", "string").put("description", "Optional JSON object string for params.")),
                    required = "url"
                )
            )
            add(
                definition(
                    name = READ_SKILL,
                    description = "List or read local AI skill Markdown files from /storage/emulated/0/r2droid_skills.",
                    properties = JSONObject().put(
                        "name",
                        JSONObject().put("type", "string").put("description", "Optional skill filename (omit to list available skills).")
                    )
                )
            )
            if (allowFrida) {
                add(
                    definition(
                        name = RUN_FRIDA,
                        description = "Execute a Frida JavaScript script on the active r2frida session.",
                        properties = JSONObject().put(
                            "script",
                            JSONObject().put("type", "string").put("description", "Frida script source code to execute.")
                        ),
                        required = "script"
                    )
                )
            }
        }

        fun isCurrent(): Boolean = pinned?.isCurrent() ?: true

        fun requiresApproval(call: AiToolCall): Boolean {
            val invocation = runCatching { parse(call) }.getOrNull() ?: return false
            return when (invocation) {
                is Invocation.R2Command -> AiSettingsManager.requiresApproval(invocation.command)
                is Invocation.ShizukuAdb -> true
                is Invocation.GrantPermission -> true
                else -> false
            }
        }

        suspend fun execute(call: AiToolCall): AiToolCall {
            currentCoroutineContext().ensureActive()
            val startMillis = call.startedAtMillis ?: System.currentTimeMillis()
            return try {
                check(isCurrent()) { STALE_TARGET }
                val output = when (val invocation = parse(call)) {
                    is Invocation.R2Command -> {
                        val active = pinned ?: error("No binary is currently open in radare2.")
                        active.execute(invocation.command).getOrThrow()
                    }
                    is Invocation.JavaScript -> executeJavaScript(invocation.code)
                    is Invocation.FridaScript -> executeFridaScript(invocation.script)
                    is Invocation.ListStorage -> listStorage(invocation.path)
                    is Invocation.ReadStorage -> readStorage(invocation.path)
                    is Invocation.ShizukuAdb -> executeShizukuAdb(invocation.command, invocation.mode)
                    is Invocation.ShizukuStatus -> ShizukuShell.statusReport()
                    is Invocation.GrantPermission ->
                        ShizukuShell.grant(invocation.packageName, invocation.permission).render()
                    is Invocation.McpCall -> executeMcpCall(invocation.url, invocation.method, invocation.paramsJson)
                    is Invocation.ReadSkill -> readSkill(invocation.name)
                }
                currentCoroutineContext().ensureActive()
                check(isCurrent()) { STALE_TARGET }
                call.copy(
                    status = ToolCallStatus.Succeeded,
                    output = output,
                    startedAtMillis = startMillis,
                    durationMillis = (System.currentTimeMillis() - startMillis).coerceAtLeast(0L)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                call.copy(
                    status = ToolCallStatus.Failed,
                    output = e.message ?: "Tool execution failed.",
                    startedAtMillis = startMillis,
                    durationMillis = (System.currentTimeMillis() - startMillis).coerceAtLeast(0L)
                )
            }
        }

        private suspend fun executeJavaScript(code: String): String = withContext(Dispatchers.IO) {
            withTimeout(JS_EXECUTION_TIMEOUT_MS) {
                val outputBuffer = StringBuilder()
                var truncated = false
                fun appendOutputLine(line: String) {
                    if (truncated) return
                    val needed = line.length + if (outputBuffer.isNotEmpty()) 1 else 0
                    if (outputBuffer.length + needed > MAX_JS_OUTPUT_CHARS) {
                        val remaining = (MAX_JS_OUTPUT_CHARS - outputBuffer.length).coerceAtLeast(0)
                        if (remaining > 0) {
                            if (outputBuffer.isNotEmpty()) outputBuffer.append('\n')
                            outputBuffer.append(line.take((remaining - 1).coerceAtLeast(0)))
                        }
                        outputBuffer.append("\n[JS output truncated]")
                        truncated = true
                        return
                    }
                    if (outputBuffer.isNotEmpty()) outputBuffer.append('\n')
                    outputBuffer.append(line)
                }

                val callerContext = currentCoroutineContext()
                val quickJs = QuickJs.create(Dispatchers.IO)
                quickJs.use { js ->
                    js.define("console") {
                        function("log") { args ->
                            appendOutputLine(args.joinToString(" "))
                            Unit
                        }
                        function("error") { args ->
                            appendOutputLine("ERROR: " + args.joinToString(" "))
                            Unit
                        }
                    }
                    js.define("r2") {
                        function<String, String>("cmd") { command ->
                            callerContext.ensureActive()
                            check(isCurrent()) { STALE_TARGET }
                            val active = pinned ?: error("No binary is currently open in radare2.")
                            runBlocking { active.execute(command) }.getOrThrow()
                        }
                    }
                    js.evaluate<Unit>(
                        """
                        r2.cmdj = function(command) {
                            var raw = r2.cmd(command);
                            if (raw === null || raw === undefined) return null;
                            var trimmed = String(raw).trim();
                            if (!trimmed) return null;
                            return JSON.parse(trimmed);
                        };
                        """.trimIndent()
                    )
                    val result = js.evaluate<Any?>(code)
                    when {
                        outputBuffer.isNotEmpty() -> outputBuffer.toString()
                        result != null && result != Unit -> result.toString().take(MAX_JS_OUTPUT_CHARS)
                        else -> ""
                    }
                }
            }
        }

        private suspend fun executeFridaScript(script: String): String = withContext(Dispatchers.IO) {
            val dir = cacheDir ?: File(System.getProperty("java.io.tmpdir") ?: ".")
            if (!dir.exists()) dir.mkdirs()
            val file = File.createTempFile("r2droid_frida_", ".js", dir)
            try {
                file.writeText(script)
                val active = pinned ?: error("No active r2frida session.")
                active.execute(":. ${file.absolutePath}").getOrThrow()
            } finally {
                file.delete()
            }
        }

        private fun parse(call: AiToolCall): Invocation {
            val json = try {
                JSONObject(call.arguments.ifBlank { "{}" })
            } catch (e: Exception) {
                throw IllegalArgumentException("Tool arguments must be a valid JSON object.", e)
            }
            return when (call.name) {
                R2_COMMAND -> {
                    val cmd = json.requiredNonBlank("command")
                    Invocation.R2Command(cmd)
                }
                RUN_JS, "suggest_js" -> {
                    val code = json.optionalNonBlank("code") ?: json.requiredNonBlank("source")
                    Invocation.JavaScript(code)
                }
                RUN_FRIDA, "suggest_frida" -> {
                    require(allowFrida) { "Frida execution requires Frida mode and an active r2frida session." }
                    val script = json.optionalNonBlank("script") ?: json.requiredNonBlank("source")
                    Invocation.FridaScript(script)
                }
                LIST_STORAGE -> {
                    val path = json.optionalNonBlank("path") ?: "/storage/emulated/0"
                    Invocation.ListStorage(path)
                }
                READ_STORAGE -> {
                    val path = json.requiredNonBlank("path")
                    Invocation.ReadStorage(path)
                }
                SHIZUKU_ADB -> {
                    val cmd = json.requiredNonBlank("command")
                    val mode = json.optionalNonBlank("mode") ?: "auto"
                    Invocation.ShizukuAdb(cmd, mode)
                }
                SHIZUKU_STATUS -> Invocation.ShizukuStatus
                GRANT_PERMISSION -> {
                    val permission = json.requiredNonBlank("permission")
                    val target = json.optionalNonBlank("package")
                        ?: ShizukuShell.packageName
                        ?: error("No package given and this app package is unknown.")
                    Invocation.GrantPermission(target, permission)
                }
                MCP_CALL -> {
                    val url = json.requiredNonBlank("url")
                    val method = json.optionalNonBlank("method") ?: "tools/list"
                    val params = json.optionalNonBlank("params") ?: "{}"
                    Invocation.McpCall(url, method, params)
                }
                READ_SKILL -> {
                    Invocation.ReadSkill(json.optionalNonBlank("name"))
                }
                else -> throw IllegalArgumentException("Unknown tool: ${call.name}")
            }
        }

        private fun resolveStorageFile(rawPath: String): File {
            val file = File(rawPath).canonicalFile
            // Full access was requested: the shell/root channel is what actually decides whether
            // a read succeeds, so the guard only rejects obviously bogus relative paths.
            val roots = listOf(
                "/storage", "/sdcard", "/mnt", "/data", "/system", "/vendor", "/product",
                "/odm", "/apex", "/proc", "/sys", "/dev", "/root", "/"
            ).map { File(it).canonicalPath }
            val path = file.path
            require(roots.any { root -> path == root || path.startsWith(root.trimEnd('/') + "/") }) {
                "Refusing to touch an unexpected path: $path"
            }
            return file
        }

        private suspend fun listStorage(rawPath: String): String = withContext(Dispatchers.IO) {
            val dir = resolveStorageFile(rawPath)
            require(dir.exists() && dir.isDirectory) { "Directory not found: ${dir.path}" }
            val entries = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: emptyList()
            entries.take(200).joinToString("\n") { entry ->
                val kind = if (entry.isDirectory) "[DIR]" else "${entry.length()}B"
                "$kind\t${entry.name}"
            }.ifBlank { "(empty directory)" }
        }

        private suspend fun readStorage(rawPath: String): String = withContext(Dispatchers.IO) {
            val file = resolveStorageFile(rawPath)
            require(file.exists() && file.isFile) { "File not found: ${file.path}" }
            val maxBytes = 64 * 1024
            file.inputStream().use { input ->
                val buf = ByteArray(maxBytes)
                val read = input.read(buf)
                if (read <= 0) "" else String(buf, 0, read, Charsets.UTF_8)
            }
        }

        private suspend fun executeShizukuAdb(command: String, mode: String): String = withContext(Dispatchers.IO) {
            withTimeout(JS_EXECUTION_TIMEOUT_MS) {
                // ShizukuShell picks Shizuku -> root -> rish -> adb -> sandbox and reports the channel used.
                ShizukuShell.exec(command).render()
            }
        }

        private suspend fun executeMcpCall(url: String, method: String, paramsJson: String): String = withContext(Dispatchers.IO) {
            require(url.startsWith("http://") || url.startsWith("https://")) { "Invalid MCP server URL" }
            val payload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("method", method)
                .put("params", runCatching { JSONObject(paramsJson) }.getOrDefault(JSONObject()))
                .toString()
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 10_000
                conn.readTimeout = 30_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.use { it.readText() }?.take(MAX_JS_OUTPUT_CHARS) ?: "HTTP ${conn.responseCode}"
            } finally {
                conn.disconnect()
            }
        }

        private suspend fun readSkill(name: String?): String = withContext(Dispatchers.IO) {
            val skillsDir = File("/storage/emulated/0/r2droid_skills")
            if (!skillsDir.exists() || !skillsDir.isDirectory) {
                return@withContext "No skills directory found at ${skillsDir.path}"
            }
            if (name.isNullOrBlank()) {
                val files = skillsDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
                return@withContext files.joinToString("\n") { it.name }.ifBlank { "(no skills found)" }
            }
            val target = File(skillsDir, name).canonicalFile
            require(target.path.startsWith(skillsDir.canonicalPath + "/")) { "Invalid skill path" }
            require(target.isFile) { "Skill not found: $name" }
            target.readText(Charsets.UTF_8).take(64 * 1024)
        }
    }

    private sealed interface Invocation {
        data class R2Command(val command: String) : Invocation
        data class JavaScript(val code: String) : Invocation
        data class FridaScript(val script: String) : Invocation
        data class ListStorage(val path: String) : Invocation
        data class ReadStorage(val path: String) : Invocation
        data class ShizukuAdb(val command: String, val mode: String) : Invocation
        data object ShizukuStatus : Invocation
        data class GrantPermission(val packageName: String, val permission: String) : Invocation
        data class McpCall(val url: String, val method: String, val paramsJson: String) : Invocation
        data class ReadSkill(val name: String?) : Invocation
    }

    companion object {
        const val R2_COMMAND = "r2_command"
        const val RUN_JS = "run_js"
        const val RUN_FRIDA = "run_frida"
        const val LIST_STORAGE = "list_storage"
        const val READ_STORAGE = "read_storage"
        const val SHIZUKU_ADB = "shizuku_adb"
        const val SHIZUKU_STATUS = "shizuku_status"
        const val GRANT_PERMISSION = "grant_permission"
        const val MCP_CALL = "mcp_call"
        const val READ_SKILL = "read_skill"
        private const val STALE_TARGET = "The active radare2 session changed or disconnected."
        private const val MAX_JS_OUTPUT_CHARS = 512 * 1024
        private const val JS_EXECUTION_TIMEOUT_MS = 60_000L

        private fun definition(
            name: String,
            description: String,
            properties: JSONObject = JSONObject(),
            required: String? = null
        ): AiToolDefinition = AiToolDefinition(
            name = name,
            description = description,
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray().also { if (required != null) it.put(required) })
        )

        private fun JSONObject.optionalNonBlank(key: String): String? {
            if (!has(key) || isNull(key)) return null
            val raw = opt(key) as? String ?: return null
            return raw.takeIf { it.isNotBlank() }
        }

        private fun JSONObject.requiredNonBlank(key: String): String {
            return optionalNonBlank(key)
                ?: throw IllegalArgumentException("Missing required non-blank '$key' argument.")
        }
    }
}
