package com.pocketagent.core.llm

import com.pocketagent.data.db.ModelProfileDao
import com.pocketagent.data.db.ModelProfileEntity
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.data.prefs.SecurePrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import java.io.File
import java.net.URI

class ModelRouter(
    private val dao: ModelProfileDao,
    private val securePrefs: SecurePrefs,
    private val settingsPrefs: AppSettingsPrefs,
    private val httpClient: OkHttpClient,
    private val localBackend: LocalInferenceBackend,
    private val metadataCache: ModelMetadataCache = ModelMetadataCache(null)
) {
    val metadataCacheFlow: StateFlow<Map<String, Map<String, RemoteModelMetadata>>> =
        metadataCache.cacheFlow

    fun observeProfiles(): Flow<List<ModelProfile>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    fun observeActiveProfile(): Flow<ModelProfile?> =
        dao.observeActive().map { it?.toDomain() }

    suspend fun getActiveProfile(): ModelProfile? =
        dao.getActive()?.toDomain() ?: dao.getAllSync().firstOrNull()?.toDomain()

    suspend fun listAllProfiles(): List<ModelProfile> =
        dao.getAllSync().map { it.toDomain() }

    fun getApiKey(profile: ModelProfile): String? =
        securePrefs.getSecret(profile.apiKeyRef)

    fun getCachedEndpointModels(baseUrl: String?): List<RemoteModelMetadata>? =
        metadataCache.getEndpointModels(baseUrl)

    suspend fun seedDefaultsIfEmpty() {
        if (dao.count() > 0) return
        val deepSeek = ModelProfileEntity(
            id = "preset_deepseek",
            name = "DeepSeek (在线 API)",
            providerType = ProviderType.OPENAI_COMPATIBLE.name,
            baseUrl = "https://api.deepseek.com/v1",
            apiKeyRef = "key_preset_deepseek",
            modelId = "deepseek-chat",
            localModelPath = null,
            supportsToolCalling = true,
            supportsVision = false,
            maxContextTokens = 64_000,
            temperature = 0.2f,
            isActive = true
        )
        val ollama = ModelProfileEntity(
            id = "preset_ollama_usb",
            name = "本地 Ollama (USB/局域网)",
            providerType = ProviderType.OPENAI_COMPATIBLE.name,
            baseUrl = "http://127.0.0.1:11434/v1",
            apiKeyRef = null,
            modelId = "qwen2.5:7b",
            localModelPath = null,
            supportsToolCalling = true,
            supportsVision = false,
            maxContextTokens = 32_000,
            temperature = 0.2f,
            isActive = false
        )
        dao.upsert(deepSeek)
        dao.upsert(ollama)
    }

    suspend fun saveProfile(profile: ModelProfile, newApiKey: String?) {
        val keyRef = if (profile.type == ProviderType.OPENAI_COMPATIBLE) {
            profile.apiKeyRef?.takeIf { it.isNotBlank() } ?: "key_${profile.id}"
        } else {
            null
        }
        if (keyRef != null && newApiKey != null) {
            if (newApiKey.isBlank()) {
                securePrefs.removeSecret(keyRef)
            } else {
                securePrefs.putSecret(keyRef, newApiKey.trim())
            }
        }
        val willBeActive = profile.isActive || dao.getActive() == null
        dao.upsert(profile.copy(apiKeyRef = keyRef, isActive = willBeActive).toEntity())
        if (willBeActive) {
            dao.setActive(profile.id)
        }
    }

    suspend fun setActive(profileId: String) {
        dao.setActive(profileId)
    }

    suspend fun updateModelId(profileId: String, newModelId: String, activate: Boolean = true) {
        val cleaned = newModelId.trim()
        if (cleaned.isEmpty()) return
        val existing = dao.getAllSync().firstOrNull { it.id == profileId } ?: return
        val existingDomain = existing.toDomain()
        val resolved = resolveCapabilitiesForModel(
            baseUrl = existingDomain.baseUrl,
            modelId = cleaned,
            type = existingDomain.type,
            fallback = existingDomain.capabilities
        )
        val syncedContext = if (resolved.isKnownModel) {
            resolved.maxContextTokens
        } else {
            existing.maxContextTokens
        }
        val syncedVision = if (resolved.fromRemoteMetadata || resolved.isKnownModel) {
            resolved.supportsVision
        } else {
            existing.supportsVision
        }
        dao.upsert(
            existing.copy(
                modelId = cleaned,
                maxContextTokens = syncedContext,
                supportsVision = syncedVision,
                isActive = if (activate) true else existing.isActive
            )
        )
        if (activate) {
            dao.setActive(profileId)
        }
    }

    fun resolveCapabilities(profile: ModelProfile): ResolvedModelCapabilities =
        resolveCapabilitiesForModel(
            baseUrl = profile.baseUrl,
            modelId = profile.modelId,
            type = profile.type,
            fallback = profile.capabilities
        )

    fun resolveCapabilitiesForModel(
        baseUrl: String?,
        modelId: String,
        type: ProviderType = ProviderType.OPENAI_COMPATIBLE,
        fallback: ModelCapabilities = ModelCapabilities()
    ): ResolvedModelCapabilities {
        val remoteMeta = if (type == ProviderType.OPENAI_COMPATIBLE) {
            metadataCache.getModel(baseUrl, modelId)
        } else null
        return ModelCapabilityCatalog.resolve(
            modelId = modelId,
            providerType = type,
            fallbackCapabilities = fallback,
            remoteMeta = remoteMeta
        )
    }

    suspend fun fetchModels(
        profile: ModelProfile,
        plainKeyOverride: String? = null,
        forceRefresh: Boolean = false
    ): Result<List<String>> =
        fetchModelsWithMetadata(profile, plainKeyOverride, forceRefresh)
            .map { list -> list.map { it.id } }

    suspend fun fetchModelsWithMetadata(
        profile: ModelProfile,
        plainKeyOverride: String? = null,
        forceRefresh: Boolean = false
    ): Result<List<RemoteModelMetadata>> {
        if (!forceRefresh && plainKeyOverride.isNullOrBlank()) {
            metadataCache.getEndpointModels(profile.baseUrl)?.let { cached ->
                return Result.success(cached.sortedBy { it.id })
            }
        }
        val res = createProviderWithPlainKey(profile, plainKeyOverride).fetchAvailableModelsWithMetadata()
        res.onSuccess { list ->
            if (list.isNotEmpty()) {
                metadataCache.putEndpointModels(profile.baseUrl, list)
            }
        }
        return res
    }

    suspend fun deleteProfile(profileId: String) {
        val existing = dao.getAllSync().firstOrNull { it.id == profileId }
        if (existing != null) {
            securePrefs.removeSecret(existing.apiKeyRef)
        }
        dao.deleteById(profileId)
        if (dao.getActive() == null) {
            dao.getAllSync().firstOrNull()?.let { dao.setActive(it.id) }
        }
    }

    fun hasApiKey(profile: ModelProfile): Boolean = securePrefs.hasSecret(profile.apiKeyRef)

    fun createProvider(profile: ModelProfile): LlmProvider = when (profile.type) {
        ProviderType.OPENAI_COMPATIBLE -> {
            val apiKey = securePrefs.getSecret(profile.apiKeyRef)
            OpenAiCompatibleProvider(profile, apiKey, httpClient)
        }
        ProviderType.LOCAL_ON_DEVICE -> LocalOnDeviceProvider(profile, localBackend)
    }

    fun createProviderWithPlainKey(profile: ModelProfile, plainKey: String?): LlmProvider =
        when (profile.type) {
            ProviderType.OPENAI_COMPATIBLE -> {
                val effectiveKey = if (plainKey != null) {
                    plainKey.trim().takeIf { it.isNotEmpty() }
                } else {
                    securePrefs.getSecret(profile.apiKeyRef)
                }
                OpenAiCompatibleProvider(profile, effectiveKey, httpClient)
            }
            ProviderType.LOCAL_ON_DEVICE -> LocalOnDeviceProvider(profile, localBackend)
        }

    suspend fun findReadyLocalProfile(): ModelProfile? {
        val all = dao.getAllSync().map { it.toDomain() }
        val onDeviceReady = all.firstOrNull { profile ->
            profile.type == ProviderType.LOCAL_ON_DEVICE &&
                !profile.localModelPath.isNullOrBlank() &&
                File(profile.localModelPath).let { it.exists() && it.isFile && it.length() > 1_024L }
        }
        if (onDeviceReady != null) return onDeviceReady
        return all.firstOrNull { profile ->
            profile.type == ProviderType.OPENAI_COMPATIBLE && isLocalHost(profile.baseUrl)
        }
    }

    suspend fun resolveProfileForPrompt(
        userInput: String,
        activeProfile: ModelProfile
    ): Pair<ModelProfile, String?> {
        val settings = settingsPrefs.snapshot()
        if (!settings.privacyDirsOnlyLocal || settings.privacyDirectories.isEmpty()) {
            return activeProfile to null
        }
        if (activeProfile.type == ProviderType.LOCAL_ON_DEVICE || isLocalHost(activeProfile.baseUrl)) {
            return activeProfile to null
        }
        val matchedDir = matchPrivacyDirectoryInPrompt(userInput, settings.privacyDirectories)
            ?: return activeProfile to null
        val localProfile = findReadyLocalProfile() ?: return activeProfile to null
        return localProfile to "命中隐私目录「$matchedDir」，本轮已自动路由至本地模型：${localProfile.name}"
    }

    /**
     * Enforces privacy directory routing: if a path lies inside a user-configured privacy folder
     * and the active provider is a non-local cloud endpoint, block the tool call.
     */
    suspend fun checkPrivacyViolation(paths: List<String>, activeProfile: ModelProfile): String? {
        if (paths.isEmpty()) return null
        val settings = settingsPrefs.snapshot()
        if (!settings.privacyDirsOnlyLocal || settings.privacyDirectories.isEmpty()) return null
        if (activeProfile.type == ProviderType.LOCAL_ON_DEVICE) return null
        if (isLocalHost(activeProfile.baseUrl)) return null

        val normalizedPrivacyDirs = settings.privacyDirectories.mapNotNull { dir ->
            runCatching { File(dir).canonicalPath }.getOrNull()
        }
        for (raw in paths) {
            val canonical = runCatching { File(raw).canonicalPath }.getOrNull() ?: continue
            val hit = normalizedPrivacyDirs.firstOrNull { privDir ->
                canonical == privDir || canonical.startsWith("$privDir/")
            }
            if (hit != null) {
                val readyLocal = findReadyLocalProfile()
                val suggestion = if (readyLocal != null) {
                    "请切换至已就绪的本地模型「${readyLocal.name}」后重试。"
                } else {
                    "请切换至本地/局域网模型（或导入端侧离线模型）或关闭隐私目录限制。"
                }
                return "路径「$raw」位于隐私目录「$hit」内，当前激活模型为云端 API（${activeProfile.name}）。已阻止上传，$suggestion"
            }
        }
        return null
    }

    companion object {
        fun matchPrivacyDirectoryInPrompt(prompt: String, privacyDirs: Set<String>): String? {
            if (prompt.isBlank() || privacyDirs.isEmpty()) return null
            val normalizedPrompt = prompt.replace('\\', '/').lowercase()
            for (dir in privacyDirs) {
                val cleaned = dir.replace('\\', '/').trim().trimEnd('/')
                if (cleaned.isEmpty()) continue
                val lowerDir = cleaned.lowercase()
                val relativeSuffix = lowerDir.removePrefix("/storage/emulated/0/").trimStart('/')
                val leafName = cleaned.substringAfterLast('/').lowercase()
                if (normalizedPrompt.contains(lowerDir) ||
                    (relativeSuffix.isNotEmpty() && normalizedPrompt.contains(relativeSuffix)) ||
                    (leafName.length >= 2 && normalizedPrompt.contains(leafName))
                ) {
                    return cleaned
                }
            }
            return null
        }

        fun isLocalHost(baseUrl: String?): Boolean {
            if (baseUrl.isNullOrBlank()) return false
            val host = runCatching { URI(baseUrl).host?.lowercase() }.getOrNull() ?: return false
            return host == "localhost" ||
                host == "127.0.0.1" ||
                host == "10.0.2.2" ||
                host.startsWith("192.168.") ||
                host.startsWith("10.") ||
                Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\.").containsMatchIn(host)
        }
    }
}

private fun ModelProfileEntity.toDomain(): ModelProfile = ModelProfile(
    id = id,
    name = name,
    type = runCatching { ProviderType.valueOf(providerType) }.getOrDefault(ProviderType.OPENAI_COMPATIBLE),
    baseUrl = baseUrl,
    apiKeyRef = apiKeyRef,
    modelId = modelId,
    localModelPath = localModelPath,
    capabilities = ModelCapabilities(
        supportsToolCalling = supportsToolCalling,
        supportsVision = supportsVision,
        maxContextTokens = maxContextTokens
    ),
    temperature = temperature,
    isActive = isActive
)

private fun ModelProfile.toEntity(): ModelProfileEntity = ModelProfileEntity(
    id = id,
    name = name,
    providerType = type.name,
    baseUrl = baseUrl,
    apiKeyRef = apiKeyRef,
    modelId = modelId,
    localModelPath = localModelPath,
    supportsToolCalling = capabilities.supportsToolCalling,
    supportsVision = capabilities.supportsVision,
    maxContextTokens = capabilities.maxContextTokens,
    temperature = temperature,
    isActive = isActive
)
