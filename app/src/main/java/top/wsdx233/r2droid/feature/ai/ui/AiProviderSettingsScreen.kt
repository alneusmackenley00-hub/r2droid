package top.wsdx233.r2droid.feature.ai.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.wsdx233.r2droid.R
import top.wsdx233.r2droid.feature.ai.AiEvent
import top.wsdx233.r2droid.feature.ai.AiViewModel
import top.wsdx233.r2droid.feature.ai.data.AiProvider
import top.wsdx233.r2droid.feature.ai.data.AiSettingsManager
import top.wsdx233.r2droid.feature.ai.data.AiSkill
import top.wsdx233.r2droid.feature.ai.data.McpServerConfig
import java.util.UUID

/** A quick-fill preset for the provider editor. Custom leaves the form untouched. */
private data class ProviderPreset(
    val label: String,
    val name: String?,
    val baseUrl: String?,
    val models: String?,
    val apiType: String
)

private val PROVIDER_PRESETS = listOf(
    ProviderPreset(
        label = "OpenAI",
        name = "OpenAI",
        baseUrl = "https://api.openai.com/v1",
        models = "gpt-4o, gpt-4o-mini, gpt-4.1, gpt-4.1-mini, o3-mini",
        apiType = "openai"
    ),
    ProviderPreset(
        label = "DeepSeek",
        name = "DeepSeek",
        baseUrl = "https://api.deepseek.com/v1",
        models = "deepseek-chat, deepseek-reasoner",
        apiType = "openai"
    ),
    ProviderPreset(
        label = "OpenRouter",
        name = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        models = "openai/gpt-4o-mini, anthropic/claude-3.5-sonnet, google/gemini-2.0-flash-001, deepseek/deepseek-chat",
        apiType = "openai"
    ),
    ProviderPreset(
        label = "Gemini",
        name = "Gemini",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        models = "gemini-2.0-flash, gemini-2.5-flash, gemini-2.5-pro",
        apiType = "openai"
    ),
    ProviderPreset(
        label = "Custom",
        name = null,
        baseUrl = null,
        models = null,
        apiType = "openai"
    )
)

private enum class SettingsTab(val label: String) {
    Providers("Providers"),
    Mcp("MCP"),
    Skills("Skills")
}

@Composable
fun AiProviderSettingsScreen(viewModel: AiViewModel) {
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val tabs = SettingsTab.entries

    Column(modifier = Modifier.fillMaxSize()) {
        ScrollableTabRow(
            selectedTabIndex = tabIndex,
            edgePadding = 12.dp
        ) {
            tabs.forEachIndexed { index, tab ->
                Tab(
                    selected = tabIndex == index,
                    onClick = { tabIndex = index },
                    text = { Text(tab.label) }
                )
            }
        }
        when (tabs[tabIndex]) {
            SettingsTab.Providers -> ProvidersTab(viewModel)
            SettingsTab.Mcp -> McpServersTab()
            SettingsTab.Skills -> SkillsTab()
        }
    }
}

// region Providers

@Composable
private fun ProvidersTab(viewModel: AiViewModel) {
    val config by AiSettingsManager.configFlow.collectAsState()
    var showAddDialog by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<AiProvider?>(null) }
    var deletingProvider by remember { mutableStateOf<AiProvider?>(null) }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.ai_provider_add))
            }
        }
    ) { padding ->
        if (config.providers.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = stringResource(R.string.ai_no_provider),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.ai_no_provider_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(config.providers, key = { it.id }) { provider ->
                    val isActive = provider.id == config.activeProviderId
                    ProviderCard(
                        provider = provider,
                        isActive = isActive,
                        activeModel = if (isActive) config.activeModelName else null,
                        onActivate = { model ->
                            viewModel.onEvent(AiEvent.SetProvider(provider.id, model))
                        },
                        onEdit = { editingProvider = provider },
                        onDelete = { deletingProvider = provider }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        ProviderEditDialog(
            provider = null,
            onFetchModels = viewModel::fetchModels,
            onDismiss = { showAddDialog = false },
            onSave = { provider ->
                AiSettingsManager.addProvider(provider)
                showAddDialog = false
            }
        )
    }

    editingProvider?.let { provider ->
        ProviderEditDialog(
            provider = provider,
            onFetchModels = viewModel::fetchModels,
            onDismiss = { editingProvider = null },
            onSave = { updated ->
                AiSettingsManager.updateProvider(updated)
                editingProvider = null
            }
        )
    }

    deletingProvider?.let { provider ->
        AlertDialog(
            onDismissRequest = { deletingProvider = null },
            title = { Text(stringResource(R.string.ai_provider_delete_title)) },
            text = { Text(stringResource(R.string.ai_provider_delete_message, provider.name)) },
            confirmButton = {
                TextButton(onClick = {
                    AiSettingsManager.deleteProvider(provider.id)
                    deletingProvider = null
                }) {
                    Text(stringResource(R.string.ai_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingProvider = null }) {
                    Text(stringResource(R.string.ai_cancel))
                }
            }
        )
    }
}

@Composable
private fun ProviderCard(
    provider: AiProvider,
    isActive: Boolean,
    activeModel: String?,
    onActivate: (String) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = provider.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = provider.baseUrl,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val keyCount = provider.effectiveApiKeys().size
                    val apiModeLabel = if (provider.useResponsesApi) {
                        stringResource(R.string.ai_provider_response_api_on)
                    } else {
                        stringResource(R.string.ai_provider_response_api_off)
                    }
                    Text(
                        text = if (keyCount > 1) "$apiModeLabel · $keyCount keys (rotating)" else apiModeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isActive) {
                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.ai_edit))
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.ai_delete))
                }
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.ai_provider_models),
                style = MaterialTheme.typography.labelMedium,
                color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                provider.models.forEach { model ->
                    val isModelActive = isActive && model == activeModel
                    FilterChip(
                        selected = isModelActive,
                        onClick = { onActivate(model) },
                        label = { Text(model, style = MaterialTheme.typography.labelSmall) },
                        leadingIcon = if (isModelActive) {
                            { Icon(Icons.Default.Check, null, Modifier.height(16.dp)) }
                        } else null
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderEditDialog(
    provider: AiProvider?,
    onFetchModels: suspend (String, String) -> List<String>,
    onDismiss: () -> Unit,
    onSave: (AiProvider) -> Unit
) {
    var name by remember { mutableStateOf(provider?.name ?: "") }
    var baseUrl by remember { mutableStateOf(provider?.baseUrl ?: "https://api.openai.com/v1") }
    var apiKeysText by remember {
        mutableStateOf(provider?.effectiveApiKeys()?.joinToString("\n") ?: "")
    }
    var apiKeyVisible by remember { mutableStateOf(false) }
    var modelsText by remember { mutableStateOf(provider?.models?.joinToString(", ") ?: "") }
    var useResponsesApi by remember { mutableStateOf(provider?.useResponsesApi ?: false) }
    var apiType by remember { mutableStateOf(provider?.apiType ?: "openai") }

    var showModelSelector by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>?>(null) }
    var isFetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun parsedKeys(): List<String> = apiKeysText
        .split('\n', ',', ';', ' ')
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()

    val isEdit = provider != null
    val title = if (isEdit) stringResource(R.string.ai_provider_edit)
    else stringResource(R.string.ai_provider_add)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .focusable()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Quick presets
                Text(
                    text = "Quick setup",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PROVIDER_PRESETS.forEach { preset ->
                        AssistChip(
                            onClick = {
                                preset.name?.let { name = it }
                                preset.baseUrl?.let { baseUrl = it }
                                preset.models?.let { modelsText = it }
                                apiType = preset.apiType
                                if (preset.label == "Custom") {
                                    if (name.isBlank() && baseUrl.startsWith("https://api.openai.com")) {
                                        baseUrl = ""
                                    }
                                }
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.ai_provider_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text(stringResource(R.string.ai_provider_base_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("https://api.openai.com/v1") }
                )
                OutlinedTextField(
                    value = apiKeysText,
                    onValueChange = { apiKeysText = it },
                    label = { Text("API keys (one per line)") },
                    visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                            Icon(
                                imageVector = if (apiKeyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5,
                    placeholder = { Text("sk-...\nsk-... (rotated on rate limit)") }
                )
                val keyCount = parsedKeys().size
                Text(
                    text = if (keyCount > 1) {
                        "$keyCount keys — rotated automatically when a request fails with 401/429"
                    } else {
                        stringResource(R.string.ai_provider_api_key)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.ai_provider_response_api),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = stringResource(R.string.ai_provider_response_api_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = useResponsesApi,
                        onCheckedChange = { useResponsesApi = it },
                        thumbContent = if (useResponsesApi) {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize),
                                )
                            }
                        } else {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize),
                                )
                            }
                        }
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = modelsText,
                        onValueChange = { modelsText = it },
                        label = { Text(stringResource(R.string.ai_provider_models_hint)) },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("gpt-4o, gpt-4o-mini, ...") },
                        minLines = 2
                    )
                    Spacer(Modifier.width(4.dp))
                    IconButton(
                        onClick = {
                            val firstKey = parsedKeys().firstOrNull()
                            if (baseUrl.isBlank() || firstKey == null) return@IconButton
                            fetchError = null
                            isFetching = true
                            scope.launch {
                                try {
                                    val models = onFetchModels(baseUrl.trim(), firstKey)
                                    fetchedModels = models
                                    isFetching = false
                                    if (models.isNotEmpty()) {
                                        showModelSelector = true
                                    } else {
                                        fetchError = "empty"
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (e: Exception) {
                                    isFetching = false
                                    fetchError = e.message ?: "Unknown error"
                                }
                            }
                        },
                        enabled = !isFetching && baseUrl.isNotBlank() && parsedKeys().isNotEmpty()
                    ) {
                        if (isFetching) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.ai_provider_fetch_models))
                        }
                    }
                }
                if (fetchError != null) {
                    Text(
                        text = if (fetchError == "empty") stringResource(R.string.ai_provider_no_models_found)
                        else stringResource(R.string.ai_provider_fetch_error, fetchError!!),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val models = modelsText.split(",", "\n")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                    val keys = parsedKeys()
                    if (name.isNotBlank() && baseUrl.isNotBlank() && models.isNotEmpty()) {
                        onSave(
                            AiProvider(
                                id = provider?.id ?: UUID.randomUUID().toString(),
                                name = name.trim(),
                                baseUrl = baseUrl.trim(),
                                apiKey = keys.firstOrNull() ?: "",
                                models = models,
                                useResponsesApi = useResponsesApi,
                                apiKeys = keys.drop(1),
                                apiType = apiType
                            )
                        )
                    }
                },
                enabled = name.isNotBlank() && baseUrl.isNotBlank() && modelsText.isNotBlank()
            ) {
                Text(stringResource(R.string.ai_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.ai_cancel))
            }
        }
    )

    if (showModelSelector && fetchedModels != null) {
        ModelSelectionDialog(
            availableModels = fetchedModels!!,
            currentModels = modelsText.split(",", "\n").map { it.trim() }.filter { it.isNotBlank() },
            onDismiss = { showModelSelector = false },
            onConfirm = { selected ->
                val existing = modelsText.split(",", "\n").map { it.trim() }.filter { it.isNotBlank() }
                val merged = (existing + selected).distinct()
                modelsText = merged.joinToString(", ")
                showModelSelector = false
            }
        )
    }
}

@Composable
private fun ModelSelectionDialog(
    availableModels: List<String>,
    currentModels: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit
) {
    val selectedModels = remember {
        availableModels.map { it in currentModels }.toMutableStateList()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_provider_select_models)) },
        text = {
            if (availableModels.isEmpty()) {
                Text(stringResource(R.string.ai_provider_no_models_found))
            } else {
                LazyColumn {
                    item {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                        ) {
                            Checkbox(
                                checked = selectedModels.all { it },
                                onCheckedChange = { checked ->
                                    selectedModels.indices.forEach { index ->
                                        selectedModels[index] = checked
                                    }
                                }
                            )
                            Text(
                                text = stringResource(R.string.ai_provider_select_all),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    items(availableModels.size) { index ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                        ) {
                            Checkbox(
                                checked = selectedModels[index],
                                onCheckedChange = { selectedModels[index] = it }
                            )
                            Text(
                                text = availableModels[index],
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val selected = availableModels.filterIndexed { i, _ -> selectedModels[i] }
                    onConfirm(selected)
                }
            ) {
                Text(stringResource(R.string.ai_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.ai_cancel))
            }
        }
    )
}

// endregion

// region MCP servers

@Composable
private fun McpServersTab() {
    val servers by AiSettingsManager.mcpServersFlow.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<McpServerConfig?>(null) }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add MCP server")
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(
                    text = "MCP servers expose extra tools (web search, files, …) to the assistant. " +
                        "HTTP endpoints are called with JSON-RPC 2.0 (tools/list, tools/call).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (servers.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("No MCP server yet", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Tap + to register one, then enable it here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            items(servers, key = { it.id }) { server ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(server.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                server.url,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = server.enabled,
                            onCheckedChange = { AiSettingsManager.toggleMcpServer(server.id, it) }
                        )
                        IconButton(onClick = { deleting = server }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.ai_delete))
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        McpServerDialog(
            onDismiss = { showAdd = false },
            onSave = { name, url ->
                AiSettingsManager.addMcpServer(name, url)
                showAdd = false
            }
        )
    }

    deleting?.let { server ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Remove MCP server?") },
            text = { Text("${server.name} — ${server.url}") },
            confirmButton = {
                TextButton(onClick = {
                    AiSettingsManager.deleteMcpServer(server.id)
                    deleting = null
                }) {
                    Text(stringResource(R.string.ai_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text(stringResource(R.string.ai_cancel))
                }
            }
        )
    }
}

@Composable
private fun McpServerDialog(
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add MCP server") },
        text = {
            Column(
                modifier = Modifier.focusable(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search") }
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("HTTP endpoint") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("https://example.com/mcp") }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, url) },
                enabled = name.isNotBlank() && url.isNotBlank()
            ) {
                Text(stringResource(R.string.ai_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.ai_cancel))
            }
        }
    )
}

// endregion

// region Skills

@Composable
private fun SkillsTab() {
    val skills by AiSettingsManager.skillsFlow.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<AiSkill?>(null) }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add skill")
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(
                    text = "Skills are reusable instruction blocks. The assistant can read them " +
                        "with read_skill when a task matches the description.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (skills.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("No skill yet", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Tap + to add a procedure the assistant can reuse.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            items(skills, key = { it.name }) { skill ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(skill.name, style = MaterialTheme.typography.titleSmall)
                            if (skill.description.isNotBlank()) {
                                Text(
                                    skill.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                skill.instructions,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                            )
                        }
                        IconButton(onClick = { deleting = skill }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.ai_delete))
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        SkillDialog(
            onDismiss = { showAdd = false },
            onSave = { name, description, instructions ->
                AiSettingsManager.addSkill(name, description, instructions)
                showAdd = false
            }
        )
    }

    deleting?.let { skill ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Remove skill?") },
            text = { Text(skill.name) },
            confirmButton = {
                TextButton(onClick = {
                    AiSettingsManager.deleteSkill(skill.name)
                    deleting = null
                }) {
                    Text(stringResource(R.string.ai_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text(stringResource(R.string.ai_cancel))
                }
            }
        )
    }
}

@Composable
private fun SkillDialog(
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var instructions by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add skill") },
        text = {
            Column(
                modifier = Modifier
                    .focusable()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("decompile-java") }
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (when to use)") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
                OutlinedTextField(
                    value = instructions,
                    onValueChange = { instructions = it },
                    label = { Text("Instructions") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 5,
                    maxLines = 12
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, description, instructions) },
                enabled = name.isNotBlank() && instructions.isNotBlank()
            ) {
                Text(stringResource(R.string.ai_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.ai_cancel))
            }
        }
    )
}

// endregion
