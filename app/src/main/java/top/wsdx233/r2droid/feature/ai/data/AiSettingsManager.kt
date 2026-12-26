package top.wsdx233.r2droid.feature.ai.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.io.File
import java.util.UUID

object AiSettingsManager {
    private const val TAG = "AiSettingsManager"
    private const val PREFS_NAME = "r2droid_ai_settings"
    private const val KEY_PROVIDER_CONFIG = "provider_config"
    private const val KEY_SYSTEM_PROMPT = "system_prompt"
    private const val KEY_CHAT_SESSIONS = "chat_sessions"
    private const val KEY_DANGEROUS_COMMANDS = "dangerous_commands"
    private const val KEY_PROMPT_INSTR_EXPLAIN = "prompt_instr_explain"
    private const val KEY_PROMPT_DISASM_POLISH = "prompt_disasm_polish"
    private const val KEY_MCP_SERVERS = "mcp_servers"
    private const val KEY_AI_SKILLS = "ai_skills"

    /** Global agent prompt shared by every session, when the user dropped one on the device. */
    private const val GLOBAL_PROMPT_PATH = "/storage/emulated/0/NECK/ARGENT.md"

    @Volatile
    private var globalPrompt: String? = null

    /** Zafiro-compatible config locations. */
    private const val ZAFIRO_MCP_CONFIG = "/storage/emulated/0/NECK/settings/tools/mcp/servers.json"
    private const val ZAFIRO_SKILLS_DIR = "/storage/emulated/0/NECK/skills"

    private lateinit var prefs: SharedPreferences
    private lateinit var chatHistoryStore: AiChatHistoryStore
    private val json = Json { ignoreUnknownKeys = true }

    private val _configFlow = MutableStateFlow(AiProviderConfig())
    val configFlow = _configFlow.asStateFlow()

    private val _sessionsFlow = MutableStateFlow<List<ChatSessionMetadata>>(emptyList())
    val sessionsFlow = _sessionsFlow.asStateFlow()

    private val _systemPromptFlow = MutableStateFlow(DEFAULT_SYSTEM_PROMPT)
    val systemPromptFlow = _systemPromptFlow.asStateFlow()


    private val _mcpServersFlow = MutableStateFlow<List<McpServerConfig>>(emptyList())
    val mcpServersFlow = _mcpServersFlow.asStateFlow()

    private val _skillsFlow = MutableStateFlow<List<AiSkill>>(emptyList())
    val skillsFlow = _skillsFlow.asStateFlow()

    @Synchronized
    fun initialize(context: Context, loadSessionsImmediately: Boolean = true) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        chatHistoryStore = AiChatHistoryStore(context)
        _configFlow.value = loadConfig()
        _systemPromptFlow.value = prefs.getString(KEY_SYSTEM_PROMPT, null) ?: defaultSystemPrompt
        globalPrompt = loadGlobalPrompt()
        _mcpServersFlow.value = loadMcpServers()
        _skillsFlow.value = loadSkills()
        importZafiroConfig()
        if (loadSessionsImmediately) {
            _sessionsFlow.value = loadSessions()
        }
    }

    @Synchronized
    fun reloadSessions() {
        if (!::prefs.isInitialized || !::chatHistoryStore.isInitialized) return
        _sessionsFlow.value = loadSessions()
    }

    private fun loadConfig(): AiProviderConfig {
        val raw = prefs.getString(KEY_PROVIDER_CONFIG, null) ?: return AiProviderConfig()
        return try {
            json.decodeFromString(raw)
        } catch (_: Exception) {
            AiProviderConfig()
        }
    }

    @Synchronized
    private fun saveConfig(config: AiProviderConfig) {
        prefs.edit { putString(KEY_PROVIDER_CONFIG, json.encodeToString(config)) }
        _configFlow.value = config
    }

    @Synchronized
    fun addProvider(provider: AiProvider) {
        val config = _configFlow.value
        val updated = config.copy(providers = config.providers + provider)
        // Auto-activate if first provider
        val activated = if (config.activeProviderId == null) {
            updated.copy(
                activeProviderId = provider.id,
                activeModelName = provider.models.firstOrNull()
            )
        } else updated
        saveConfig(activated)
    }

    @Synchronized
    fun updateProvider(provider: AiProvider) {
        val config = _configFlow.value
        val updated = config.copy(
            providers = config.providers.map { if (it.id == provider.id) provider else it }
        )
        // If active model was removed from updated provider, reset to first
        val activated = if (config.activeProviderId == provider.id &&
            config.activeModelName !in provider.models
        ) {
            updated.copy(activeModelName = provider.models.firstOrNull())
        } else updated
        saveConfig(activated)
    }

    @Synchronized
    fun deleteProvider(id: String) {
        val config = _configFlow.value
        val remaining = config.providers.filter { it.id != id }
        val updated = if (config.activeProviderId == id) {
            config.copy(
                providers = remaining,
                activeProviderId = remaining.firstOrNull()?.id,
                activeModelName = remaining.firstOrNull()?.models?.firstOrNull()
            )
        } else {
            config.copy(providers = remaining)
        }
        saveConfig(updated)
    }

    @Synchronized
    fun setActiveProvider(providerId: String, modelName: String) {
        val config = _configFlow.value
        saveConfig(config.copy(activeProviderId = providerId, activeModelName = modelName))
    }

    @Synchronized
    fun setActiveModel(modelName: String) {
        val config = _configFlow.value
        saveConfig(config.copy(activeModelName = modelName))
    }

    fun getActiveProvider(): AiProvider? {
        val config = _configFlow.value
        return config.providers.find { it.id == config.activeProviderId }
    }

    // region Chat Sessions

    private fun loadSessions(): List<ChatSessionMetadata> {
        val indexedSessions = chatHistoryStore.loadIndex()
        val legacyRaw = prefs.getString(KEY_CHAT_SESSIONS, null)
        if (legacyRaw != null) {
            val existing = indexedSessions ?: chatHistoryStore.recoverIndex() ?: return emptyList()
            val migrated = chatHistoryStore.importLegacySessions(legacyRaw, existing)
            if (migrated != null) {
                // A failed preference write can be retried; importing again preserves file data.
                if (!prefs.edit().remove(KEY_CHAT_SESSIONS).commit()) {
                    Log.w(TAG, "Could not remove migrated chat preference")
                } else {
                    chatHistoryStore.pruneDeletedTombstones()
                }
                return migrated
            }
            // Earlier sessions in an interrupted import may already have been published.
            return chatHistoryStore.recoverIndex() ?: existing
        }

        val sessions = indexedSessions ?: chatHistoryStore.recoverIndex()?.also { recovered ->
            try {
                chatHistoryStore.saveIndex(recovered)
            } catch (e: Exception) {
                Log.w(TAG, "Could not persist recovered chat index", e)
            }
        }.orEmpty()
        chatHistoryStore.pruneDeletedTombstones()
        return sessions
    }

    private fun saveSessions(sessions: List<ChatSessionMetadata>) {
        chatHistoryStore.saveIndex(sessions)
        _sessionsFlow.value = sessions
    }

    fun loadSession(sessionId: String): ChatSession? {
        return chatHistoryStore.loadSession(sessionId)
    }

    @Synchronized
    fun saveSession(session: ChatSession) {
        if (!chatHistoryStore.saveSession(session)) return
        val metadata = ChatSessionMetadata(
            id = session.id,
            title = session.title,
            timestamp = session.timestamp
        )
        val sessions = _sessionsFlow.value.toMutableList()
        val idx = sessions.indexOfFirst { it.id == session.id }
        if (idx >= 0) {
            sessions[idx] = metadata
        } else {
            sessions.add(0, metadata)
        }
        saveSessions(sessions)
    }

    @Synchronized
    fun deleteSession(sessionId: String) {
        chatHistoryStore.deleteSession(sessionId)
        saveSessions(_sessionsFlow.value.filter { it.id != sessionId })
    }

    // endregion

    /** /storage/emulated/0/NECK/ARGENT.md wins over the built-in prompt when it exists. */
    private fun loadGlobalPrompt(): String? = runCatching {
        File(GLOBAL_PROMPT_PATH).takeIf { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private val defaultSystemPrompt: String
        get() = globalPrompt ?: loadGlobalPrompt() ?: DEFAULT_SYSTEM_PROMPT

    fun reloadGlobalPrompt(): Boolean {
        val loaded = loadGlobalPrompt()
        globalPrompt = loaded
        if (prefs.getString(KEY_SYSTEM_PROMPT, null).isNullOrBlank()) {
            _systemPromptFlow.value = defaultSystemPrompt
        }
        return loaded != null
    }

    var systemPrompt: String
        get() = prefs.getString(KEY_SYSTEM_PROMPT, null) ?: defaultSystemPrompt
        set(value) {
            prefs.edit { putString(KEY_SYSTEM_PROMPT, value) }
            _systemPromptFlow.value = value
        }

    var instrExplainPrompt: String
        get() = prefs.getString(KEY_PROMPT_INSTR_EXPLAIN, null) ?: DEFAULT_INSTR_EXPLAIN_PROMPT
        set(value) {
            prefs.edit { putString(KEY_PROMPT_INSTR_EXPLAIN, value) }
        }

    var disasmPolishPrompt: String
        get() = prefs.getString(KEY_PROMPT_DISASM_POLISH, null) ?: DEFAULT_DISASM_POLISH_PROMPT
        set(value) {
            prefs.edit { putString(KEY_PROMPT_DISASM_POLISH, value) }
        }

    // region Dangerous Commands

    val DEFAULT_DANGEROUS_COMMANDS = listOf("aa", "aaa", "aaaa", "!*")

    var dangerousCommands: List<String>
        get() {
            val raw = prefs.getString(KEY_DANGEROUS_COMMANDS, null) ?: return DEFAULT_DANGEROUS_COMMANDS
            return try {
                json.decodeFromString(raw)
            } catch (_: Exception) {
                DEFAULT_DANGEROUS_COMMANDS
            }
        }
        set(value) {
            prefs.edit { putString(KEY_DANGEROUS_COMMANDS, json.encodeToString(value)) }
        }

    fun requiresApproval(cmd: String): Boolean {
        val trimmed = cmd.trim()
        return dangerousCommands.any { pattern ->
            if (pattern.endsWith("*")) {
                trimmed.startsWith(pattern.dropLast(1))
            } else {
                trimmed == pattern
            }
        }
    }

    // endregion

    // region MCP Servers & Skills

    private fun loadMcpServers(): List<McpServerConfig> {
        val raw = prefs.getString(KEY_MCP_SERVERS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<McpServerConfig>>(raw) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveMcpServers(servers: List<McpServerConfig>) {
        if (!::prefs.isInitialized) return
        prefs.edit { putString(KEY_MCP_SERVERS, json.encodeToString(servers)) }
        _mcpServersFlow.value = servers
    }

    fun addMcpServer(name: String, url: String) {
        val trimmedName = name.trim()
        val trimmedUrl = url.trim()
        if (trimmedName.isBlank() || trimmedUrl.isBlank()) return
        saveMcpServers(_mcpServersFlow.value + McpServerConfig(name = trimmedName, url = trimmedUrl))
    }

    fun toggleMcpServer(id: String, enabled: Boolean) {
        saveMcpServers(_mcpServersFlow.value.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun deleteMcpServer(id: String) {
        saveMcpServers(_mcpServersFlow.value.filterNot { it.id == id })
    }

    private fun loadSkills(): List<AiSkill> {
        val raw = prefs.getString(KEY_AI_SKILLS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<AiSkill>>(raw) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveSkills(skills: List<AiSkill>) {
        if (!::prefs.isInitialized) return
        prefs.edit { putString(KEY_AI_SKILLS, json.encodeToString(skills)) }
        _skillsFlow.value = skills
    }

    fun addSkill(name: String, description: String, instructions: String) {
        val n = name.trim()
        val i = instructions.trim()
        if (n.isBlank() || i.isBlank()) return
        saveSkills(_skillsFlow.value.filterNot { it.name == n } + AiSkill(n, description.trim(), i))
    }

    fun deleteSkill(name: String) {
        saveSkills(_skillsFlow.value.filterNot { it.name == name })
    }

    /**
     * Imports Zafiro-style config dropped on the device:
     *  - /storage/emulated/0/NECK/settings/tools/mcp/servers.json  ({"servers":[{id,name,url}]})
     *  - /storage/emulated/0/NECK/skills/<name>/SKILL.md
     * Existing entries are kept; duplicates are matched by url (MCP) and name (skill).
     */
    fun importZafiroConfig(): Pair<Int, Int> {
        if (!::prefs.isInitialized) return 0 to 0
        var mcpImported = 0
        var skillsImported = 0

        runCatching {
            val file = File(ZAFIRO_MCP_CONFIG)
            if (!file.isFile) return@runCatching
            val servers = JSONObject(file.readText(Charsets.UTF_8)).optJSONArray("servers")
                ?: return@runCatching
            val imported = (0 until servers.length()).mapNotNull { index ->
                val entry = servers.optJSONObject(index) ?: return@mapNotNull null
                val url = entry.optString("url").trim()
                if (url.isBlank()) return@mapNotNull null
                McpServerConfig(
                    id = entry.optString("id").ifBlank { UUID.randomUUID().toString() },
                    name = entry.optString("name").ifBlank { url },
                    url = url,
                    enabled = entry.optBoolean("enabled", true)
                )
            }
            if (imported.isNotEmpty()) {
                val merged = (_mcpServersFlow.value + imported).distinctBy { it.url }
                saveMcpServers(merged)
                mcpImported = imported.size
            }
        }

        runCatching {
            val dir = File(ZAFIRO_SKILLS_DIR)
            if (!dir.isDirectory) return@runCatching
            val found = dir.listFiles().orEmpty()
                .filter { it.isDirectory }
                .mapNotNull { skillDir ->
                    val markdown = File(skillDir, "SKILL.md").takeIf { it.isFile }
                        ?: return@mapNotNull null
                    val text = markdown.readText(Charsets.UTF_8)
                    AiSkill(
                        name = skillDir.name,
                        description = Regex("(?m)^description:\\s*(.+)$")
                            .find(text)?.groupValues?.get(1)?.trim().orEmpty(),
                        instructions = text
                    )
                }
            if (found.isNotEmpty()) {
                val merged = (_skillsFlow.value + found).distinctBy { it.name }
                saveSkills(merged)
                skillsImported = found.size
            }
        }

        return mcpImported to skillsImported
    }

    // endregion

    const val DEFAULT_SYSTEM_PROMPT = """You are an expert reverse engineering agent named "r2auto" running inside the Android application R2Droid.
You operate within a Radare2 environment via r2pipe. Your goal is to analyze the loaded binary based on the user's request.

**Guidelines:**
- Answer in the user's language and use Markdown for clear, concise explanations.
- Use the provided structured tools (`r2_command`, `run_js`, and `run_frida` when Frida mode is active) to inspect and analyze the target.
- The `pdg` command is available for r2ghidra decompilation; fall back to `pdc` if it fails.
- R2Droid may have already analyzed this binary. Check existing functions (`afl`) or metadata (`iI`) before running expensive analysis like `aaa`.
- Prefer direct `r2_command` calls for single queries; use `run_js` (QuickJS with `r2.cmd()` / `console.log()`) for batch processing or complex parsing.
- You are running on a resource-limited Android device; use heavy analysis or shell commands with caution.
- Base your conclusions on actual tool outputs."""

    const val DEFAULT_INSTR_EXPLAIN_PROMPT =
        "You are a senior reverse engineer. Explain low-level assembly instructions accurately and concisely."

    const val DEFAULT_DISASM_POLISH_PROMPT =
        "You are a reverse engineering assistant. Explain disassembly code accurately and clearly."
}
