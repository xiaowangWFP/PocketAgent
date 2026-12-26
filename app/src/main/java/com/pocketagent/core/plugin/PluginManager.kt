package com.pocketagent.core.plugin

import android.content.Context
import android.os.Environment
import com.pocketagent.data.prefs.SecurePrefs
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID

/**
 * Persists and manages external plugins:
 * - Markdown Skills (ON_DEMAND via `use_skill` or ALWAYS injected at prompt tail)
 * - Remote MCP Servers (Streamable HTTP / SSE)
 * - Generic HTTP/Webhook Service Tools
 *
 * Config JSON is stored in `filesDir/plugins/plugins_config.json`; secrets are stored
 * encrypted via [SecurePrefs]. No Room schema migration is required.
 */
class PluginManager(
    private val context: Context,
    private val securePrefs: SecurePrefs,
    private val httpClient: OkHttpClient,
    private val mcpClient: McpHttpClient
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val storageFile: File by lazy {
        File(context.filesDir, "plugins/plugins_config.json").apply {
            parentFile?.mkdirs()
        }
    }

    private val lock = Any()

    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<PluginRegistryState> = _state.asStateFlow()

    val externalSkillsDir: File
        get() = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            "PocketAgent/skills"
        )

    private fun loadFromDisk(): PluginRegistryState {
        if (!storageFile.exists()) return PluginRegistryState()
        return runCatching {
            json.decodeFromString<PluginRegistryState>(storageFile.readText(Charsets.UTF_8))
        }.getOrDefault(PluginRegistryState())
    }

    private fun saveToDiskLocked(newState: PluginRegistryState) {
        runCatching {
            storageFile.parentFile?.mkdirs()
            val serialized = json.encodeToString(newState)
            val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmp.writeText(serialized, Charsets.UTF_8)
            if (storageFile.exists() && !tmp.renameTo(storageFile)) {
                storageFile.writeText(serialized, Charsets.UTF_8)
                tmp.delete()
            } else if (!storageFile.exists() && !tmp.renameTo(storageFile)) {
                storageFile.writeText(serialized, Charsets.UTF_8)
                tmp.delete()
            }
        }
        _state.value = newState
    }

    // --- Skills ---

    fun saveSkill(skill: SkillPlugin) = synchronized(lock) {
        val current = _state.value
        val updated = current.skills.filterNot { it.id == skill.id } + skill.copy(updatedAt = System.currentTimeMillis())
        saveToDiskLocked(current.copy(skills = updated.sortedBy { it.name.lowercase() }))
    }

    fun toggleSkill(skillId: String, enabled: Boolean) = synchronized(lock) {
        val current = _state.value
        val updated = current.skills.map { if (it.id == skillId) it.copy(enabled = enabled) else it }
        saveToDiskLocked(current.copy(skills = updated))
    }

    fun deleteSkill(skillId: String) = synchronized(lock) {
        val current = _state.value
        saveToDiskLocked(current.copy(skills = current.skills.filterNot { it.id == skillId }))
    }

    fun importSkillFromMarkdown(
        rawMarkdown: String,
        fallbackName: String,
        sourcePath: String? = null
    ): SkillPlugin {
        val parsed = SkillMarkdownParser.parse(rawMarkdown, fallbackName)
        val existing = _state.value.skills.firstOrNull {
            (sourcePath != null && it.sourcePath == sourcePath) ||
                it.name.equals(parsed.name, ignoreCase = true)
        }
        val skill = SkillPlugin(
            id = existing?.id ?: "skill_${UUID.randomUUID().toString().take(8)}",
            name = parsed.name,
            description = parsed.description,
            instructions = parsed.instructions,
            activationMode = parsed.activationMode,
            enabled = existing?.enabled ?: true,
            sourcePath = sourcePath ?: existing?.sourcePath,
            updatedAt = System.currentTimeMillis()
        )
        saveSkill(skill)
        return skill
    }

    suspend fun scanExternalSkillsDir(dir: File = externalSkillsDir): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (!dir.exists()) {
                    dir.mkdirs()
                    return@runCatching 0
                }
                val candidates = mutableListOf<File>()
                dir.listFiles()?.forEach { entry ->
                    when {
                        entry.isFile && entry.extension.equals("md", ignoreCase = true) -> {
                            candidates += entry
                        }
                        entry.isDirectory -> {
                            val skillMd = File(entry, "SKILL.md")
                            if (skillMd.exists() && skillMd.isFile) {
                                candidates += skillMd
                            }
                        }
                    }
                }
                var imported = 0
                for (file in candidates) {
                    val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
                    if (content.isBlank()) continue
                    val fallback = if (file.name.equals("SKILL.md", ignoreCase = true)) {
                        file.parentFile?.name ?: file.name
                    } else {
                        file.nameWithoutExtension
                    }
                    importSkillFromMarkdown(content, fallback, file.absolutePath)
                    imported++
                }
                imported
            }
        }

    fun enabledSkills(): List<SkillPlugin> =
        _state.value.skills
            .filter { it.enabled }
            .sortedBy { it.id }

    // --- MCP Servers ---

    fun saveMcpServer(server: McpServerPlugin, newAuthSecret: String?) = synchronized(lock) {
        val secretRef = server.authSecretRef?.takeIf { it.isNotBlank() } ?: "plugin_mcp_${server.id}"
        if (newAuthSecret != null) {
            if (newAuthSecret.isBlank()) {
                securePrefs.removeSecret(secretRef)
            } else {
                securePrefs.putSecret(secretRef, newAuthSecret.trim())
            }
        }
        val storedRef = if (securePrefs.hasSecret(secretRef)) secretRef else null
        val current = _state.value
        val updated = current.mcpServers.filterNot { it.id == server.id } + server.copy(authSecretRef = storedRef)
        saveToDiskLocked(current.copy(mcpServers = updated.sortedBy { it.name.lowercase() }))
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) = synchronized(lock) {
        val current = _state.value
        val updated = current.mcpServers.map { if (it.id == serverId) it.copy(enabled = enabled) else it }
        saveToDiskLocked(current.copy(mcpServers = updated))
    }

    fun deleteMcpServer(serverId: String) = synchronized(lock) {
        val current = _state.value
        val target = current.mcpServers.firstOrNull { it.id == serverId }
        if (target?.authSecretRef != null) {
            securePrefs.removeSecret(target.authSecretRef)
        }
        saveToDiskLocked(current.copy(mcpServers = current.mcpServers.filterNot { it.id == serverId }))
    }

    suspend fun syncMcpServer(serverId: String): Result<List<McpToolSchema>> {
        val target = _state.value.mcpServers.firstOrNull { it.id == serverId }
            ?: return Result.failure(IllegalArgumentException("未找到该 MCP 服务"))
        return syncMcpServerDirect(target, authSecretOverride = null, persistResult = true)
    }

    suspend fun syncMcpServerDirect(
        server: McpServerPlugin,
        authSecretOverride: String?,
        persistResult: Boolean = false
    ): Result<List<McpToolSchema>> {
        val secret = if (!authSecretOverride.isNullOrBlank()) {
            authSecretOverride.trim()
        } else {
            securePrefs.getSecret(server.authSecretRef)
        }
        val res = mcpClient.listTools(server, secret)
        if (persistResult) {
            synchronized(lock) {
                val current = _state.value
                val updated = current.mcpServers.map { existing ->
                    if (existing.id == server.id) {
                        res.fold(
                            onSuccess = { tools ->
                                existing.copy(
                                    cachedTools = tools,
                                    lastSyncAt = System.currentTimeMillis(),
                                    lastError = null
                                )
                            },
                            onFailure = { err ->
                                existing.copy(lastError = err.message ?: "同步失败")
                            }
                        )
                    } else existing
                }
                saveToDiskLocked(current.copy(mcpServers = updated))
            }
        }
        return res
    }

    // --- HTTP Services ---

    fun saveHttpService(service: HttpServicePlugin, newAuthSecret: String?) = synchronized(lock) {
        val secretRef = service.authSecretRef?.takeIf { it.isNotBlank() } ?: "plugin_http_${service.id}"
        if (newAuthSecret != null) {
            if (newAuthSecret.isBlank()) {
                securePrefs.removeSecret(secretRef)
            } else {
                securePrefs.putSecret(secretRef, newAuthSecret.trim())
            }
        }
        val storedRef = if (securePrefs.hasSecret(secretRef)) secretRef else null
        val slug = SkillMarkdownParser.sanitizeToolName("", service.toolSlug.ifBlank { service.name })
        val current = _state.value
        val updated = current.httpServices.filterNot { it.id == service.id } + service.copy(
            toolSlug = slug,
            authSecretRef = storedRef
        )
        saveToDiskLocked(current.copy(httpServices = updated.sortedBy { it.name.lowercase() }))
    }

    fun toggleHttpService(serviceId: String, enabled: Boolean) = synchronized(lock) {
        val current = _state.value
        val updated = current.httpServices.map { if (it.id == serviceId) it.copy(enabled = enabled) else it }
        saveToDiskLocked(current.copy(httpServices = updated))
    }

    fun deleteHttpService(serviceId: String) = synchronized(lock) {
        val current = _state.value
        val target = current.httpServices.firstOrNull { it.id == serviceId }
        if (target?.authSecretRef != null) {
            securePrefs.removeSecret(target.authSecretRef)
        }
        saveToDiskLocked(current.copy(httpServices = current.httpServices.filterNot { it.id == serviceId }))
    }

    suspend fun testHttpServiceDirect(
        service: HttpServicePlugin,
        authSecretOverride: String?,
        sampleArgs: JsonObject
    ): ToolResult {
        val secret = if (!authSecretOverride.isNullOrBlank()) {
            authSecretOverride.trim()
        } else {
            securePrefs.getSecret(service.authSecretRef)
        }
        val tool = HttpServiceBridgedTool(
            service = service,
            name = SkillMarkdownParser.sanitizeToolName("ext", service.toolSlug.ifBlank { service.name }),
            httpClient = httpClient,
            authSecretProvider = { secret }
        )
        return tool.execute(sampleArgs, approvedSelection = null)
    }

    fun hasSecret(secretRef: String?): Boolean = securePrefs.hasSecret(secretRef)

    /**
     * Deterministically builds all enabled dynamic plugin tools in stable order for KV-cache friendliness.
     */
    fun buildDynamicTools(): List<AgentTool> {
        val snapshot = _state.value
        val result = mutableListOf<AgentTool>()
        val usedNames = mutableSetOf<String>()

        fun allocateUniqueName(base: String): String {
            if (usedNames.add(base)) return base
            var idx = 2
            while (true) {
                val suffix = "_$idx"
                val candidate = (base.take(64 - suffix.length).trimEnd('_', '-')) + suffix
                if (usedNames.add(candidate)) return candidate
                idx++
            }
        }

        // Only expose use_skill when at least 1 ON_DEMAND skill is enabled (0 token overhead otherwise)
        val hasOnDemandSkills = snapshot.skills.any { it.enabled && it.activationMode == SkillActivationMode.ON_DEMAND }
        if (hasOnDemandSkills) {
            usedNames += "use_skill"
            result += UseSkillTool { enabledSkills() }
        }

        for (server in snapshot.mcpServers.filter { it.enabled }.sortedBy { it.id }) {
            for (schema in server.cachedTools.sortedBy { it.name }) {
                val rawName = SkillMarkdownParser.sanitizeToolName("mcp", server.name, schema.name)
                val finalName = allocateUniqueName(rawName)
                result += McpBridgedTool(
                    server = server,
                    toolSchema = schema,
                    name = finalName,
                    client = mcpClient,
                    authSecretProvider = { securePrefs.getSecret(server.authSecretRef) }
                )
            }
        }

        for (service in snapshot.httpServices.filter { it.enabled }.sortedBy { it.id }) {
            val rawName = SkillMarkdownParser.sanitizeToolName("ext", service.toolSlug.ifBlank { service.name })
            val finalName = allocateUniqueName(rawName)
            result += HttpServiceBridgedTool(
                service = service,
                name = finalName,
                httpClient = httpClient,
                authSecretProvider = { securePrefs.getSecret(service.authSecretRef) }
            )
        }

        return result
    }
}
