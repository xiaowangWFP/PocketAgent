package com.pocketagent.tools.file

import android.media.MediaMetadataRetriever
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.llm.ModelRouter
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.data.prefs.SecurePrefs
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.util.Locale

/**
 * Transcribes local audio/voice recording files via the active OpenAI-compatible
 * `/audio/transcriptions` endpoint (Whisper-compatible) with local metadata inspection.
 */
class TranscribeAudioTool(
    private val validator: PathSecurityValidator,
    private val modelRouter: ModelRouter,
    private val securePrefs: SecurePrefs,
    private val httpClient: OkHttpClient
) : AgentTool {

    private val json = Json { ignoreUnknownKeys = true }

    override val name = "transcribe_audio"
    override val description =
        "转写本地录音/音频文件（m4a/mp3/wav/ogg/flac/aac/webm，≤25MB）为文字。" +
            "复用当前 OpenAI 兼容 API 的 /audio/transcriptions 接口（默认模型 whisper-1）。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("path") {
                put("type", "string")
                put("description", "音频文件绝对路径")
            }
            putJsonObject("model") {
                put("type", "string")
                put("description", "可选转写模型名，默认 whisper-1")
            }
            putJsonObject("language") {
                put("type", "string")
                put("description", "可选语言代码，如 zh / en")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("path")) })
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val raw = args["path"]?.jsonPrimitive?.contentOrNull?.trim() ?: return emptyList()
        return listOf(validator.expandShortcut(raw))
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val rawPath = args["path"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: return@withContext ToolResult(false, "缺少 path 参数")
            val file = validator.validateReadPath(rawPath).getOrElse {
                return@withContext ToolResult(false, it.message ?: "路径校验失败")
            }
            if (!file.exists() || !file.isFile) {
                return@withContext ToolResult(false, "音频文件不存在：${file.absolutePath}")
            }
            val ext = file.extension.lowercase()
            if (ext !in ALLOWED_AUDIO_EXTS) {
                return@withContext ToolResult(false, "不支持的音频格式 .$ext（支持 ${ALLOWED_AUDIO_EXTS.joinToString("/")}）")
            }
            if (file.length() > MAX_AUDIO_BYTES) {
                return@withContext ToolResult(false, "音频文件超过 25MB 限制（当前 ${file.length() / 1024 / 1024}MB）。")
            }

            val durationSec = readDurationSeconds(file.absolutePath)
            val profile = modelRouter.getActiveProfile()
                ?: return@withContext ToolResult(false, "尚未配置可用模型服务（音频时长约 ${formatDuration(durationSec)}）。")
            if (profile.type != ProviderType.OPENAI_COMPATIBLE || profile.baseUrl.isNullOrBlank()) {
                return@withContext ToolResult(
                    false,
                    "当前激活模型是端侧离线模型，暂不支持音频文件转写；请切换至支持 /audio/transcriptions 的在线/自建兼容端点。（本地音频时长约 ${formatDuration(durationSec)}）"
                )
            }

            val baseUrl = profile.baseUrl.trim().trimEnd('/')
            val apiKey = securePrefs.getSecret(profile.apiKeyRef)
            val modelName = args["model"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "whisper-1"
            val language = args["language"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

            val mime = when (ext) {
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "ogg" -> "audio/ogg"
                "flac" -> "audio/flac"
                "aac" -> "audio/aac"
                "webm" -> "audio/webm"
                else -> "audio/mp4"
            }

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", file.name, file.asRequestBody(mime.toMediaTypeOrNull()))
                .addFormDataPart("model", modelName)
                .apply {
                    if (language != null) addFormDataPart("language", language)
                }
                .build()

            val reqBuilder = Request.Builder()
                .url("$baseUrl/audio/transcriptions")
                .post(multipart)
            if (!apiKey.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $apiKey")
            }

            runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val safeErr = if (!apiKey.isNullOrBlank() && apiKey.length >= 8) raw.replace(apiKey, "***") else raw
                        return@withContext ToolResult(
                            false,
                            "转写接口返回 HTTP ${resp.code}（当前服务端可能未开放 /audio/transcriptions，音频时长约 ${formatDuration(durationSec)}）：${safeErr.take(240)}"
                        )
                    }
                    val text = runCatching {
                        json.parseToJsonElement(raw).jsonObject["text"]?.jsonPrimitive?.contentOrNull
                    }.getOrNull() ?: raw.trim()
                    ToolResult(
                        true,
                        "音频转写完成（${file.name} · 时长 ${formatDuration(durationSec)} · 模型 $modelName）：\n\n$text"
                    )
                }
            }.getOrElse { err ->
                ToolResult(false, "音频转写请求失败：${err.message}")
            }
        }

    private fun readDurationSeconds(path: String): Long {
        val retriever = MediaMetadataRetriever()
        return runCatching {
            retriever.setDataSource(path)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            ms / 1_000L
        }.getOrDefault(0L).also {
            runCatching { retriever.release() }
        }
    }

    private fun formatDuration(sec: Long): String {
        if (sec <= 0L) return "未知"
        val m = sec / 60L
        val s = sec % 60L
        return if (m > 0) String.format(Locale.US, "%d分%02d秒", m, s) else "${s}秒"
    }

    companion object {
        private const val MAX_AUDIO_BYTES = 25L * 1024L * 1024L
        private val ALLOWED_AUDIO_EXTS = setOf("m4a", "mp3", "wav", "ogg", "flac", "aac", "webm")
    }
}
