package com.pocketagent.core.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

enum class ModelHubSource(val label: String, val shortLabel: String) {
    MODELSCOPE("魔搭 ModelScope（国内直连）", "魔搭 ModelScope"),
    HUGGINGFACE("HuggingFace（国际）", "HuggingFace")
}

data class RemoteModelRepo(
    val repoId: String,
    val displayName: String,
    val downloads: Long,
    val gated: Boolean,
    val source: ModelHubSource
)

enum class ModelFileTag(val label: String) {
    RECOMMENDED("通用推荐"),
    CHIP_SPECIFIC("特定芯片专用"),
    TOO_LARGE("体积过大(易OOM)")
}

data class RemoteModelFile(
    val fileName: String,
    val repoPath: String,
    val sizeBytes: Long,
    val downloadUrl: String,
    val tag: ModelFileTag,
    val tagReason: String
)

data class CuratedLocalModelPreset(
    val id: String,
    val name: String,
    val fileName: String,
    val sizeHint: String,
    val repoId: String,
    val description: String
) {
    fun downloadUrlFor(source: ModelHubSource): String = when (source) {
        ModelHubSource.MODELSCOPE -> LocalModelCatalog.buildModelScopeDownloadUrl(repoId, fileName)
        ModelHubSource.HUGGINGFACE -> LocalModelCatalog.buildHuggingFaceDownloadUrl(repoId, fileName)
    }
}

/**
 * Pure OkHttp client querying public ModelScope and HuggingFace APIs filtered by the `litert-lm` tag.
 * Zero backend, zero LLM tokens.
 */
class LocalModelCatalog(
    private val httpClient: OkHttpClient
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun searchRepos(
        source: ModelHubSource,
        query: String = "",
        limit: Int = 25
    ): Result<List<RemoteModelRepo>> = withContext(Dispatchers.IO) {
        runCatching {
            when (source) {
                ModelHubSource.MODELSCOPE -> searchModelScope(query, limit)
                ModelHubSource.HUGGINGFACE -> searchHuggingFace(query, limit)
            }
        }
    }

    suspend fun fetchRepoFiles(repo: RemoteModelRepo): Result<List<RemoteModelFile>> =
        withContext(Dispatchers.IO) {
            runCatching {
                when (repo.source) {
                    ModelHubSource.MODELSCOPE -> fetchModelScopeFiles(repo.repoId)
                    ModelHubSource.HUGGINGFACE -> fetchHuggingFaceFiles(repo.repoId)
                }
            }
        }

    private fun searchModelScope(query: String, limit: Int): List<RemoteModelRepo> {
        val body = buildJsonObject {
            put("PageSize", limit.coerceIn(1, 50))
            put("PageNumber", 1)
            val cleaned = query.trim()
            if (cleaned.isNotEmpty()) {
                put("Name", cleaned)
            }
            put(
                "Criterion",
                buildJsonArray {
                    add(buildJsonObject {
                        put("category", "tags")
                        put("predicate", "contains")
                        put("values", buildJsonArray { add(JsonPrimitive("litert-lm")) })
                    })
                }
            )
        }
        val req = Request.Builder()
            .url("https://modelscope.cn/api/v1/dolphin/models")
            .put(body.toString().toRequestBody(jsonMediaType))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("魔搭 API 请求失败（HTTP ${resp.code}）")
            return parseModelScopeSearch(raw)
        }
    }

    private fun fetchModelScopeFiles(repoId: String): List<RemoteModelFile> {
        val req = Request.Builder()
            .url("https://modelscope.cn/api/v1/models/$repoId/repo/files")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("获取魔搭仓库文件失败（HTTP ${resp.code}）")
            return parseModelScopeFiles(repoId, raw)
        }
    }

    private fun searchHuggingFace(query: String, limit: Int): List<RemoteModelRepo> {
        val encoded = query.trim().takeIf { it.isNotEmpty() }?.let {
            "&search=" + URLEncoder.encode(it, "UTF-8")
        }.orEmpty()
        val url = "https://huggingface.co/api/models?filter=litert-lm&sort=downloads&direction=-1&limit=${limit.coerceIn(1, 50)}$encoded"
        val req = Request.Builder().url(url).get().build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HuggingFace API 请求失败（HTTP ${resp.code}）")
            return parseHuggingFaceSearch(raw)
        }
    }

    private fun fetchHuggingFaceFiles(repoId: String): List<RemoteModelFile> {
        val req = Request.Builder()
            .url("https://huggingface.co/api/models/$repoId?blobs=true")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("获取 HuggingFace 文件失败（HTTP ${resp.code}）")
            return parseHuggingFaceFiles(repoId, raw)
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        private val chipTokens = listOf(
            "mt6989", "mt6991", "mt6993",
            "sm8550", "sm8650", "sm8750", "sm8850",
            "tensor_g", "mediatek", "qualcomm", "npu"
        )

        val vendorFilters: List<Pair<String, String>> = listOf(
            "全部热门" to "",
            "Qwen" to "Qwen",
            "Gemma" to "Gemma",
            "MiniCPM" to "MiniCPM",
            "DeepSeek" to "DeepSeek",
            "Phi" to "Phi"
        )

        val curatedPresets: List<CuratedLocalModelPreset> = listOf(
            CuratedLocalModelPreset(
                id = "qwen3_0_6b_int4",
                name = "Qwen3-0.6B 动态量化（轻量推荐）",
                fileName = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
                sizeHint = "约 328 MB",
                repoId = "litert-community/Qwen3-0.6B",
                description = "体积极小、加载快，适合端侧断网快速验证与轻量问答。"
            ),
            CuratedLocalModelPreset(
                id = "qwen3_0_6b",
                name = "Qwen3-0.6B 标准版",
                fileName = "Qwen3-0.6B.litertlm",
                sizeHint = "约 585 MB",
                repoId = "litert-community/Qwen3-0.6B",
                description = "平衡体积与生成质量。"
            ),
            CuratedLocalModelPreset(
                id = "qwen2_5_1_5b_q8",
                name = "Qwen2.5-1.5B-Instruct Q8（主力推荐）",
                fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
                sizeHint = "约 1.49 GB",
                repoId = "litert-community/Qwen2.5-1.5B-Instruct",
                description = "中文指令遵循更稳，适合隐私目录检索与日常摘要。"
            )
        )

        fun buildModelScopeDownloadUrl(repoId: String, filePath: String): String {
            val encodedPath = URLEncoder.encode(filePath, "UTF-8").replace("+", "%20")
            return "https://modelscope.cn/api/v1/models/$repoId/repo?Revision=master&FilePath=$encodedPath"
        }

        fun buildHuggingFaceDownloadUrl(repoId: String, filePath: String): String {
            val encodedSegments = filePath.split('/').joinToString("/") { seg ->
                URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
            }
            return "https://huggingface.co/$repoId/resolve/main/$encodedSegments"
        }

        fun classifyModelFile(fileName: String, sizeBytes: Long): Pair<ModelFileTag, String> {
            val lower = fileName.lowercase()
            return when {
                chipTokens.any { lower.contains(it) } -> ModelFileTag.CHIP_SPECIFIC to "特定芯片专用"
                lower.contains("_f32_") || sizeBytes > 4_500_000_000L -> ModelFileTag.TOO_LARGE to "体积过大(易OOM)"
                else -> ModelFileTag.RECOMMENDED to "通用推荐"
            }
        }

        fun sortModelFiles(files: List<RemoteModelFile>): List<RemoteModelFile> {
            return files.sortedWith(
                compareBy<RemoteModelFile> { it.tag.ordinal }
                    .thenBy { if (it.sizeBytes > 0L) it.sizeBytes else Long.MAX_VALUE }
                    .thenBy { it.fileName.lowercase() }
            )
        }

        fun parseModelScopeSearch(raw: String): List<RemoteModelRepo> {
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
            val models = root["Data"]?.jsonObject?.get("Model")?.jsonObject?.get("Models") as? JsonArray
                ?: return emptyList()
            return models.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val path = obj["Path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val name = obj["Name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (path.isEmpty() || name.isEmpty()) return@mapNotNull null
                val dl = obj["Downloads"]?.jsonPrimitive?.longOrNull ?: 0L
                RemoteModelRepo(
                    repoId = "$path/$name",
                    displayName = name,
                    downloads = dl,
                    gated = false,
                    source = ModelHubSource.MODELSCOPE
                )
            }
        }

        fun parseModelScopeFiles(repoId: String, raw: String): List<RemoteModelFile> {
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
            val files = root["Data"]?.jsonObject?.get("Files") as? JsonArray ?: return emptyList()
            val parsed = files.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val name = obj["Name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (!isSupportedModelFile(name)) return@mapNotNull null
                val path = obj["Path"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: name
                val size = obj["Size"]?.jsonPrimitive?.longOrNull ?: -1L
                val (tag, reason) = classifyModelFile(name, size)
                RemoteModelFile(
                    fileName = name,
                    repoPath = path,
                    sizeBytes = size,
                    downloadUrl = buildModelScopeDownloadUrl(repoId, path),
                    tag = tag,
                    tagReason = reason
                )
            }
            return sortModelFiles(parsed)
        }

        fun parseHuggingFaceSearch(raw: String): List<RemoteModelRepo> {
            val arr = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return emptyList()
            return arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (id.isEmpty()) return@mapNotNull null
                val dl = obj["downloads"]?.jsonPrimitive?.longOrNull ?: 0L
                val gatedEl = obj["gated"] as? JsonPrimitive
                val gated = when {
                    gatedEl == null -> false
                    gatedEl.booleanOrNull != null -> gatedEl.booleanOrNull == true
                    else -> {
                        val s = gatedEl.contentOrNull?.lowercase().orEmpty()
                        s.isNotEmpty() && s != "false"
                    }
                }
                RemoteModelRepo(
                    repoId = id,
                    displayName = id.substringAfterLast('/'),
                    downloads = dl,
                    gated = gated,
                    source = ModelHubSource.HUGGINGFACE
                )
            }
        }

        fun parseHuggingFaceFiles(repoId: String, raw: String): List<RemoteModelFile> {
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
            val siblings = root["siblings"] as? JsonArray ?: return emptyList()
            val parsed = siblings.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val name = obj["rfilename"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (!isSupportedModelFile(name)) return@mapNotNull null
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: -1L
                val (tag, reason) = classifyModelFile(name, size)
                RemoteModelFile(
                    fileName = name.substringAfterLast('/'),
                    repoPath = name,
                    sizeBytes = size,
                    downloadUrl = buildHuggingFaceDownloadUrl(repoId, name),
                    tag = tag,
                    tagReason = reason
                )
            }
            return sortModelFiles(parsed)
        }

        private fun isSupportedModelFile(name: String): Boolean {
            val lower = name.lowercase()
            return lower.endsWith(".litertlm") || lower.endsWith(".task")
        }
    }
}
