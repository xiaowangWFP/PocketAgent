package com.pocketagent.core.media

import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.OpenAiCompatibleProvider
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.RemoteModelMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.concurrent.TimeUnit

enum class ImageGenProtocol {
    OPENAI_IMAGES,
    DASHSCOPE_ASYNC,
    GEMINI_CHAT_IMAGE
}

data class ImageGenCandidate(
    val profileId: String,
    val profileName: String,
    val baseUrl: String,
    val apiKey: String?,
    val modelId: String,
    val protocol: ImageGenProtocol
)

data class ImageGenRequest(
    val prompt: String,
    val size: String = "1024x1024",
    val requestedModel: String? = null
)

data class GeneratedImageData(
    val bytes: ByteArray,
    val mimeType: String,
    val extension: String,
    val usedProfileName: String,
    val usedModel: String,
    val revisedPrompt: String? = null
)

/**
 * Pure JVM resolver that automatically discovers image-generation-capable endpoints
 * by reusing existing configured model profiles and API keys (zero extra settings required).
 */
object ImageGenRouteResolver {

    private data class HostDefault(
        val hostSuffix: String,
        val protocol: ImageGenProtocol,
        val defaultModel: String
    )

    private val HOST_DEFAULTS = listOf(
        HostDefault("siliconflow.cn", ImageGenProtocol.OPENAI_IMAGES, "Kwai-Kolors/Kolors"),
        HostDefault("siliconflow.com", ImageGenProtocol.OPENAI_IMAGES, "Kwai-Kolors/Kolors"),
        HostDefault("open.bigmodel.cn", ImageGenProtocol.OPENAI_IMAGES, "cogview-3-flash"),
        HostDefault("dashscope.aliyuncs.com", ImageGenProtocol.DASHSCOPE_ASYNC, "wanx2.1-t2i-turbo"),
        HostDefault("api.openai.com", ImageGenProtocol.OPENAI_IMAGES, "gpt-image-1")
    )

    fun resolveCandidates(
        profiles: List<ModelProfile>,
        activeProfileId: String?,
        apiKeyLookup: (ModelProfile) -> String?,
        cachedModelsLookup: (String?) -> List<RemoteModelMetadata>?,
        requestedModel: String? = null
    ): List<ImageGenCandidate> {
        val onlineProfiles = profiles
            .filter { it.type == ProviderType.OPENAI_COMPATIBLE && !it.baseUrl.isNullOrBlank() }
            .sortedByDescending { it.id == activeProfileId }

        val candidates = mutableListOf<ImageGenCandidate>()
        val seenKeys = LinkedHashSet<String>()
        val cleanRequested = requestedModel?.trim()?.takeIf { it.isNotEmpty() }

        fun addCandidate(profile: ModelProfile, modelId: String, protocol: ImageGenProtocol) {
            val base = profile.baseUrl?.trim()?.trimEnd('/') ?: return
            val key = apiKeyLookup(profile)?.trim()?.takeIf { it.isNotEmpty() }
            val dedupKey = "${profile.id}|${modelId.lowercase()}|${protocol.name}"
            if (!seenKeys.add(dedupKey)) return
            candidates += ImageGenCandidate(
                profileId = profile.id,
                profileName = profile.name,
                baseUrl = base,
                apiKey = key,
                modelId = modelId,
                protocol = protocol
            )
        }

        // 1. Explicit requestedModel matches cached model endpoint first, then active profile
        if (cleanRequested != null) {
            val cachedMatch = onlineProfiles.firstOrNull { profile ->
                cachedModelsLookup(profile.baseUrl)
                    ?.any { it.id.equals(cleanRequested, ignoreCase = true) } == true
            }
            val chosen = cachedMatch ?: onlineProfiles.firstOrNull()
            if (chosen != null) {
                addCandidate(chosen, cleanRequested, inferProtocol(chosen.baseUrl.orEmpty(), cleanRequested))
            }
        }

        // 2. Discovered remote metadata models marked supportsImageGeneration == true
        for (profile in onlineProfiles) {
            val cached = cachedModelsLookup(profile.baseUrl).orEmpty()
            cached
                .filter { it.supportsImageGeneration == true }
                .forEach { meta ->
                    addCandidate(profile, meta.id, inferProtocol(profile.baseUrl.orEmpty(), meta.id))
                }
        }

        // 3. Built-in host defaults & current profile modelId heuristics
        for (profile in onlineProfiles) {
            val baseUrl = profile.baseUrl.orEmpty()
            val host = runCatching { URI(baseUrl).host?.lowercase().orEmpty() }.getOrDefault("")
            val matchedDefault = HOST_DEFAULTS.firstOrNull {
                host == it.hostSuffix || host.endsWith(".${it.hostSuffix}")
            }
            if (matchedDefault != null) {
                addCandidate(profile, matchedDefault.defaultModel, matchedDefault.protocol)
            }
            if (OpenAiCompatibleProvider.isLikelyImageGenerationModel(profile.modelId)) {
                addCandidate(profile, profile.modelId, inferProtocol(baseUrl, profile.modelId))
            }
        }

        return candidates
    }

    fun inferProtocol(baseUrl: String, modelId: String): ImageGenProtocol {
        val host = runCatching { URI(baseUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        val lowerModel = modelId.trim().lowercase()
        return when {
            host == "dashscope.aliyuncs.com" || host.endsWith(".dashscope.aliyuncs.com") ->
                ImageGenProtocol.DASHSCOPE_ASYNC
            lowerModel.startsWith("gemini-") ->
                ImageGenProtocol.GEMINI_CHAT_IMAGE
            else -> ImageGenProtocol.OPENAI_IMAGES
        }
    }
}

/**
 * Decoupled multi-protocol image generation client supporting:
 * - OpenAI-compatible `/images/generations` (SiliconFlow / Zhipu / OpenAI / relays)
 * - Alibaba DashScope async text2image API
 * - Gemini-compatible `/chat/completions` image output
 */
class ImageGenerationService(
    httpClient: OkHttpClient,
    private val candidateProvider: suspend (requestedModel: String?) -> List<ImageGenCandidate>,
    private val dashscopeBaseUrl: String? = null,
    private val pollIntervalMs: Long = 1_500L,
    private val maxPollAttempts: Int = 40
) {
    private val client: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val dataImageRegex = Regex("data:(image/[a-zA-Z0-9+.-]+);base64,([A-Za-z0-9+/=\\s]+)")

    suspend fun generate(
        request: ImageGenRequest,
        onProgress: (suspend (String) -> Unit)? = null
    ): Result<GeneratedImageData> = withContext(Dispatchers.IO) {
        val prompt = request.prompt.trim()
        if (prompt.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("生图提示词 prompt 不能为空。"))
        }
        val candidates = candidateProvider(request.requestedModel)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException(
                    "未检测到可用的生图渠道（已自动检查现有模型配置）。可在设置中添加硅基流动、智谱、百炼或 OpenAI 兼容生图模型；若需要真实实物照片，请改用 search_images。"
                )
            )
        }

        val errors = mutableListOf<String>()
        for (candidate in candidates) {
            onProgress?.invoke("正在通过 ${candidate.profileName} (${candidate.modelId}) 生成图片…")
            val res = when (candidate.protocol) {
                ImageGenProtocol.OPENAI_IMAGES -> executeOpenAiImages(candidate, prompt, request.size)
                ImageGenProtocol.DASHSCOPE_ASYNC -> executeDashScopeAsync(candidate, prompt, request.size)
                ImageGenProtocol.GEMINI_CHAT_IMAGE -> executeGeminiChatImage(candidate, prompt)
            }
            if (res.isSuccess) return@withContext res
            errors += "${candidate.profileName}/${candidate.modelId}: ${res.exceptionOrNull()?.message ?: "失败"}"
        }

        Result.failure(
            IOException("所有可用生图渠道均失败：${errors.joinToString("；")}")
        )
    }

    private fun executeOpenAiImages(
        candidate: ImageGenCandidate,
        prompt: String,
        size: String
    ): Result<GeneratedImageData> = runCatching {
        val url = "${candidate.baseUrl.trimEnd('/')}/images/generations"
        val payload = buildJsonObject {
            put("model", candidate.modelId)
            put("prompt", prompt)
            put("n", 1)
            if (size.isNotBlank()) put("size", size.trim())
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
        if (!candidate.apiKey.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer ${candidate.apiKey}")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}: ${bodyStr.take(240)}")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            val first = root["data"]?.jsonArray?.firstOrNull() as? JsonObject
                ?: throw IOException("响应缺少 data[0] 图片结果")
            val revised = first["revised_prompt"]?.jsonPrimitive?.contentOrNull
            val b64 = first["b64_json"]?.jsonPrimitive?.contentOrNull
            val imageUrl = first["url"]?.jsonPrimitive?.contentOrNull

            val bytes = when {
                !b64.isNullOrBlank() -> decodeBase64(b64)
                !imageUrl.isNullOrBlank() -> downloadImageBytes(imageUrl)
                else -> throw IOException("响应未包含 b64_json 或 url")
            }
            val (mime, ext) = detectImageFormat(bytes)
            GeneratedImageData(
                bytes = bytes,
                mimeType = mime,
                extension = ext,
                usedProfileName = candidate.profileName,
                usedModel = candidate.modelId,
                revisedPrompt = revised
            )
        }
    }

    private suspend fun executeDashScopeAsync(
        candidate: ImageGenCandidate,
        prompt: String,
        size: String
    ): Result<GeneratedImageData> = runCatching {
        val rootBase = (dashscopeBaseUrl ?: "https://dashscope.aliyuncs.com").trimEnd('/')
        val submitUrl = "$rootBase/api/v1/services/aigc/text2image/image-synthesis"
        val dashSize = size.trim().replace("x", "*")
        val payload = buildJsonObject {
            put("model", candidate.modelId)
            put("input", buildJsonObject { put("prompt", prompt) })
            put("parameters", buildJsonObject {
                put("n", 1)
                if (dashSize.isNotBlank()) put("size", dashSize)
            })
        }
        val submitReq = Request.Builder()
            .url(submitUrl)
            .header("X-DashScope-Async", "enable")
            .apply {
                if (!candidate.apiKey.isNullOrBlank()) {
                    header("Authorization", "Bearer ${candidate.apiKey}")
                }
            }
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        val taskId = client.newCall(submitReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("百炼提交任务失败 HTTP ${resp.code}: ${bodyStr.take(240)}")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            root["output"]?.jsonObject?.get("task_id")?.jsonPrimitive?.contentOrNull
                ?: throw IOException("百炼响应缺少 task_id")
        }

        val pollUrl = "$rootBase/api/v1/tasks/$taskId"
        for (attempt in 0 until maxPollAttempts.coerceAtLeast(1)) {
            if (pollIntervalMs > 0L) delay(pollIntervalMs)
            val pollReq = Request.Builder()
                .url(pollUrl)
                .get()
                .apply {
                    if (!candidate.apiKey.isNullOrBlank()) {
                        header("Authorization", "Bearer ${candidate.apiKey}")
                    }
                }
                .build()
            val (status, resultUrl, errMsg) = client.newCall(pollReq).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("百炼查询任务失败 HTTP ${resp.code}: ${bodyStr.take(240)}")
                }
                val output = json.parseToJsonElement(bodyStr).jsonObject["output"]?.jsonObject
                val st = output?.get("task_status")?.jsonPrimitive?.contentOrNull.orEmpty()
                val imgUrl = output?.get("results")?.jsonArray?.firstOrNull()
                    ?.let { it as? JsonObject }
                    ?.get("url")?.jsonPrimitive?.contentOrNull
                val msg = output?.get("message")?.jsonPrimitive?.contentOrNull
                Triple(st, imgUrl, msg)
            }
            when (status.uppercase()) {
                "SUCCEEDED" -> {
                    val finalUrl = resultUrl ?: throw IOException("百炼任务成功但未返回图片 URL")
                    val bytes = downloadImageBytes(finalUrl)
                    val (mime, ext) = detectImageFormat(bytes)
                    return@runCatching GeneratedImageData(
                        bytes = bytes,
                        mimeType = mime,
                        extension = ext,
                        usedProfileName = candidate.profileName,
                        usedModel = candidate.modelId
                    )
                }
                "FAILED", "CANCELED", "UNKNOWN" -> {
                    throw IOException("百炼生图任务状态 $status：${errMsg ?: "未知错误"}")
                }
            }
        }
        throw IOException("百炼生图任务轮询超时（task_id=$taskId）")
    }

    private fun executeGeminiChatImage(
        candidate: ImageGenCandidate,
        prompt: String
    ): Result<GeneratedImageData> = runCatching {
        val url = "${candidate.baseUrl.trimEnd('/')}/chat/completions"
        val payload = buildJsonObject {
            put("model", candidate.modelId)
            put("stream", false)
            put("modalities", buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("text"))
                add(kotlinx.serialization.json.JsonPrimitive("image"))
            })
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", prompt)
                })
            })
        }
        val req = Request.Builder()
            .url(url)
            .apply {
                if (!candidate.apiKey.isNullOrBlank()) {
                    header("Authorization", "Bearer ${candidate.apiKey}")
                }
            }
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}: ${bodyStr.take(240)}")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            val message = root["choices"]?.jsonArray?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.get("message")?.let { it as? JsonObject }
                ?: throw IOException("响应缺少 choices[0].message")

            val extracted = extractImageFromMessage(message)
                ?: throw IOException("响应未包含生成图片数据")
            val (mime, ext) = detectImageFormat(extracted)
            GeneratedImageData(
                bytes = extracted,
                mimeType = mime,
                extension = ext,
                usedProfileName = candidate.profileName,
                usedModel = candidate.modelId
            )
        }
    }

    private fun extractImageFromMessage(message: JsonObject): ByteArray? {
        // Check OpenRouter/Gemini-style `message.images` array
        val imagesArr = message["images"] as? JsonArray
        if (imagesArr != null) {
            for (elem in imagesArr) {
                val urlStr = when (elem) {
                    is JsonObject -> elem["image_url"]?.let { (it as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull }
                        ?: elem["url"]?.jsonPrimitive?.contentOrNull
                    else -> null
                } ?: continue
                decodeDataUriOrDownload(urlStr)?.let { return it }
            }
        }
        // Check `message.content` (array of parts or markdown/string data URI)
        val contentElem = message["content"]
        if (contentElem is JsonArray) {
            for (part in contentElem) {
                val obj = part as? JsonObject ?: continue
                val urlStr = obj["image_url"]?.let { (it as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull }
                    ?: obj["url"]?.jsonPrimitive?.contentOrNull
                if (!urlStr.isNullOrBlank()) {
                    decodeDataUriOrDownload(urlStr)?.let { return it }
                }
                val text = obj["text"]?.jsonPrimitive?.contentOrNull
                if (!text.isNullOrBlank()) {
                    extractDataUriBytes(text)?.let { return it }
                }
            }
        } else if (contentElem != null) {
            val text = contentElem.jsonPrimitive.contentOrNull.orEmpty()
            extractDataUriBytes(text)?.let { return it }
        }
        return null
    }

    private fun decodeDataUriOrDownload(raw: String): ByteArray? {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("data:image/", ignoreCase = true) -> extractDataUriBytes(trimmed)
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> downloadImageBytes(trimmed)
            else -> null
        }
    }

    private fun extractDataUriBytes(text: String): ByteArray? {
        val match = dataImageRegex.find(text) ?: return null
        return runCatching { decodeBase64(match.groupValues[2]) }.getOrNull()
    }

    private fun decodeBase64(raw: String): ByteArray =
        Base64.getDecoder().decode(raw.replace(Regex("\\s+"), ""))

    private fun downloadImageBytes(url: String): ByteArray {
        val req = Request.Builder().url(url).get().build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("下载生成图片失败 HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: throw IOException("生成图片响应体为空")
            if (bytes.isEmpty()) throw IOException("生成图片为空")
            bytes
        }
    }

    private fun detectImageFormat(bytes: ByteArray): Pair<String, String> {
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) return "image/png" to "png"
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) return "image/webp" to "webp"
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        ) return "image/jpeg" to "jpg"
        return "image/png" to "png"
    }
}
