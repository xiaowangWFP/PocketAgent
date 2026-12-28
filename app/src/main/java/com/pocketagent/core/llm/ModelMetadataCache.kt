package com.pocketagent.core.llm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class ModelMetadataStore(
    val endpoints: Map<String, Map<String, RemoteModelMetadata>> = emptyMap()
)

/**
 * Atomic JSON file cache persisting remote model metadata (context length, reasoning efforts,
 * vision/tool hints) keyed by normalized baseUrl -> modelId without touching Room schema.
 */
class ModelMetadataCache(
    private val cacheFile: File?
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val _cacheFlow = MutableStateFlow(loadFromDisk())
    val cacheFlow: StateFlow<Map<String, Map<String, RemoteModelMetadata>>> = _cacheFlow.asStateFlow()

    fun putEndpointModels(baseUrl: String?, models: List<RemoteModelMetadata>) {
        val key = normalizeEndpointKey(baseUrl)
        if (key.isEmpty() || models.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val current = _cacheFlow.value.toMutableMap()
            val updatedMap = linkedMapOf<String, RemoteModelMetadata>()
            val existing = current[key].orEmpty()
            for (model in models) {
                val id = model.id.trim()
                if (id.isEmpty()) continue
                val prev = existing[id]
                updatedMap[id] = RemoteModelMetadata(
                    id = id,
                    contextLength = model.contextLength ?: prev?.contextLength,
                    supportsReasoning = model.supportsReasoning ?: prev?.supportsReasoning,
                    supportedReasoningEfforts = model.supportedReasoningEfforts ?: prev?.supportedReasoningEfforts,
                    supportsVision = model.supportsVision ?: prev?.supportsVision,
                    supportsImageGeneration = model.supportsImageGeneration ?: prev?.supportsImageGeneration,
                    supportsToolCalling = model.supportsToolCalling ?: prev?.supportsToolCalling,
                    fetchedAt = if (model.fetchedAt > 0L) model.fetchedAt else now
                )
            }
            current[key] = updatedMap
            val snapshot = current.toMap()
            _cacheFlow.value = snapshot
            saveToDiskLocked(snapshot)
        }
    }

    fun getModel(baseUrl: String?, modelId: String): RemoteModelMetadata? {
        val key = normalizeEndpointKey(baseUrl)
        val cleanId = modelId.trim()
        if (key.isEmpty() || cleanId.isEmpty()) return null
        val endpointMap = _cacheFlow.value[key] ?: return null
        endpointMap[cleanId]?.let { return it }
        return endpointMap.entries.firstOrNull { it.key.equals(cleanId, ignoreCase = true) }?.value
    }

    fun getEndpointModels(baseUrl: String?): List<RemoteModelMetadata>? {
        val key = normalizeEndpointKey(baseUrl)
        if (key.isEmpty()) return null
        return _cacheFlow.value[key]?.values?.toList()?.takeIf { it.isNotEmpty() }
    }

    private fun loadFromDisk(): Map<String, Map<String, RemoteModelMetadata>> {
        val file = cacheFile ?: return emptyMap()
        if (!file.exists() || !file.isFile) return emptyMap()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            json.decodeFromString<ModelMetadataStore>(raw).endpoints
        }.getOrDefault(emptyMap())
    }

    private fun saveToDiskLocked(endpoints: Map<String, Map<String, RemoteModelMetadata>>) {
        val file = cacheFile ?: return
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val temp = File(parent, "${file.name}.tmp")
            val serialized = json.encodeToString(ModelMetadataStore(endpoints))
            temp.writeText(serialized, Charsets.UTF_8)
            if (file.exists() && !temp.renameTo(file)) {
                file.writeText(serialized, Charsets.UTF_8)
                temp.delete()
            } else if (!file.exists()) {
                if (!temp.renameTo(file)) {
                    file.writeText(serialized, Charsets.UTF_8)
                    temp.delete()
                }
            }
        }
    }

    companion object {
        fun normalizeEndpointKey(baseUrl: String?): String =
            baseUrl?.trim()?.trimEnd('/')?.lowercase().orEmpty()
    }
}
