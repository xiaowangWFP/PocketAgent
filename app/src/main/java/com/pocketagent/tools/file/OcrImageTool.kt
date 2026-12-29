package com.pocketagent.tools.file

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.llm.ModelRouter
import com.pocketagent.data.db.FileIndexDao
import com.pocketagent.data.db.FileIndexMetaEntity
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/**
 * Pipeline per image:
 * 1. Local FTS cache hit (path + lastModified match) -> instant 0ms return.
 * 2. Bundled offline ML Kit Chinese OCR (0 API cost, works without Google Play Services).
 * 3. Optional fallback to active Vision-capable LlmProvider when ML Kit returns blank/error.
 */
class OcrImageTool(
    private val validator: PathSecurityValidator,
    private val fileIndexDao: FileIndexDao,
    private val modelRouter: ModelRouter,
    private val offlineOcrEngine: OfflineOcrEngine
) : AgentTool {

    override val name = "ocr_image"
    override val description = "使用内置 ML Kit 纯离线中文 OCR 识别图片/截图中的文字并缓存至本地索引（单次最多 10 张，0 Token 费用，不依赖 Google 服务）。若结果为空且当前模型支持 Vision，会自动回退多模态识别。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("paths", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string") })
                    put("description", "待识别图片路径列表（最多 10 张）")
                })
            }
        )
        put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("paths")) })
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val arr = args["paths"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { runCatching { validator.expandShortcut(it.jsonPrimitive.content) }.getOrNull() }
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val rawPaths = (args["paths"] as? JsonArray)
                ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                ?.take(10)
                .orEmpty()

            if (rawPaths.isEmpty()) {
                return@withContext ToolResult(false, "参数 paths 不能为空")
            }

            val activeProfile = modelRouter.getActiveProfile()
            val provider = activeProfile?.let { modelRouter.createProvider(it) }
            val results = mutableListOf<JsonObject>()

            for (raw in rawPaths) {
                val validated = validator.validateReadPath(raw)
                if (validated.isFailure) {
                    results += buildJsonObject {
                        put("path", raw)
                        put("success", false)
                        put("error", validated.exceptionOrNull()?.message ?: "路径校验失败")
                    }
                    continue
                }
                val file = validated.getOrThrow()
                if (!file.exists() || !file.isFile) {
                    results += buildJsonObject {
                        put("path", file.absolutePath)
                        put("success", false)
                        put("error", "图片不存在")
                    }
                    continue
                }

                // 1. Local cache check (path + lastModified exact match)
                val cached = fileIndexDao.getByPath(file.absolutePath)
                if (cached != null &&
                    cached.lastModified == file.lastModified() &&
                    cached.extractedText != null
                ) {
                    results += buildJsonObject {
                        put("path", file.absolutePath)
                        put("success", true)
                        put("source", "cache")
                        put("text", cached.extractedText)
                    }
                    continue
                }

                // 2. Bundled ML Kit offline Chinese OCR (0 token cost)
                val mlKitRes = offlineOcrEngine.recognizeFile(file)
                val mlKitText = mlKitRes.getOrNull()?.trim().orEmpty()
                if (mlKitRes.isSuccess && mlKitText.isNotEmpty()) {
                    cacheOcrResult(file, mlKitText)
                    results += buildJsonObject {
                        put("path", file.absolutePath)
                        put("success", true)
                        put("source", "mlkit_offline")
                        put("text", mlKitText)
                    }
                    continue
                }

                // 3. Optional Vision API fallback when ML Kit returned blank/failed
                val supportsVision = activeProfile?.let { modelRouter.resolveCapabilities(it).supportsVision } == true
                if (activeProfile != null && supportsVision && provider != null) {
                    val b64 = encodeResizedJpegBase64(file)
                    if (b64 != null) {
                        val ocrRes = provider.describeImage(
                            imageBase64Jpeg = b64,
                            prompt = "请准确提取这张图片中的所有文字内容（保留金额、日期、商家、关键编号等原始文本），只输出识别结果，不要额外评论。"
                        )
                        val visionText = ocrRes.getOrNull()?.trim()
                        if (ocrRes.isSuccess && visionText != null) {
                            cacheOcrResult(file, visionText)
                            results += buildJsonObject {
                                put("path", file.absolutePath)
                                put("success", true)
                                put("source", "vision_api")
                                put("text", visionText)
                            }
                            continue
                        }
                    }
                }

                // 4. Report ML Kit empty/failure cleanly; cache empty text on pure non-text images
                if (mlKitRes.isSuccess) {
                    cacheOcrResult(file, "")
                    results += buildJsonObject {
                        put("path", file.absolutePath)
                        put("success", true)
                        put("source", "mlkit_offline")
                        put("text", "")
                        put("note", "未检测到明显文字内容")
                    }
                } else {
                    results += buildJsonObject {
                        put("path", file.absolutePath)
                        put("success", false)
                        put("error", "离线 OCR 识别失败：${mlKitRes.exceptionOrNull()?.message ?: "未知错误"}")
                    }
                }
            }

            val resultsArray = buildJsonArray { results.forEach { add(it) } }
            ToolResult(true, resultsArray.toString())
        }

    private suspend fun cacheOcrResult(file: File, text: String) {
        fileIndexDao.upsert(
            FileIndexMetaEntity(
                path = file.absolutePath,
                fileName = file.name,
                mimeType = "image/${file.extension.lowercase().ifBlank { "jpeg" }}",
                sizeBytes = file.length(),
                lastModified = file.lastModified(),
                extractedText = text.take(4_000),
                indexedAt = System.currentTimeMillis()
            )
        )
    }

    private fun encodeResizedJpegBase64(file: File, maxLongEdge: Int = 1280, quality: Int = 80): String? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        val longest = max(boundsOpts.outWidth, boundsOpts.outHeight)
        while (longest / sampleSize > maxLongEdge * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        val scale = max(decoded.width, decoded.height).let { cur ->
            if (cur > maxLongEdge) maxLongEdge.toFloat() / cur else 1f
        }
        val resized = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true
            ).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }

        return try {
            ByteArrayOutputStream().use { baos ->
                resized.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            resized.recycle()
        }
    }
}
