package com.pocketagent.tools.media

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.media.ImageGenRequest
import com.pocketagent.core.media.ImageGenerationService
import com.pocketagent.core.media.ImageUrlSanitizer
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.reportToolProgress
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.Locale

/**
 * Zero-extra-config image generation tool that automatically reuses API keys and endpoints
 * from existing configured model profiles (SiliconFlow / Zhipu / DashScope / OpenAI / Gemini).
 * Saves generated images into the sandbox so they render inline via `![alt](absolutePath)`.
 */
class GenerateImageTool(
    private val imageGenerationService: ImageGenerationService,
    private val pathValidator: PathSecurityValidator,
    private val onMediaFileCreated: ((File) -> Unit)? = null
) : AgentTool {

    override val name: String = "generate_image"

    override val description: String =
        "根据文字提示词生成原创图片/插画/示意图/海报（自动复用已配置模型渠道的 API Key，兼容硅基流动/智谱/百炼/OpenAI/Gemini，无需额外配置）。" +
            "图片将保存到沙箱目录并刷新媒体库，返回可直接内联展示的 ![图注](本地绝对路径) 引用。" +
            "注意：若用户需要真实世界人物/动物/地标照片，应优先调用 search_images。"

    override val riskLevel: RiskLevel = RiskLevel.SAFE_WRITE

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("prompt") {
                put("type", "string")
                put("description", "画面描述提示词（建议具体描述主体、风格、构图与光影）")
            }
            putJsonObject("size") {
                put("type", "string")
                put("description", "可选尺寸，默认 1024x1024（例如 1024x1024、768x1024、1280x720）")
            }
            putJsonObject("model") {
                put("type", "string")
                put("description", "可选指定生图模型 ID；留空则自动挑选已有渠道支持的生图模型")
            }
            putJsonObject("fileName") {
                put("type", "string")
                put("description", "可选保存文件名（不含目录与非法字符，默认自动生成）")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("prompt")) })
    }

    override fun extractPaths(args: JsonObject): List<String> =
        listOf(defaultOutputDir().absolutePath)

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return listOf(DiffPreview("img_gen_1", "GENERATE_IMAGE", prompt.take(160), defaultOutputDir().absolutePath))
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认调用在线渠道生成图片"

    override fun executionTimeoutMs(args: JsonObject, defaultTimeoutMs: Long): Long =
        maxOf(defaultTimeoutMs, 90_000L)

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (prompt.isEmpty()) {
            return ToolResult(false, "缺少 prompt 参数，请提供画面描述。")
        }
        val size = args["size"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { "1024x1024" } ?: "1024x1024"
        val requestedModel = args["model"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val customFileName = args["fileName"]?.jsonPrimitive?.contentOrNull?.trim()

        val generated = imageGenerationService.generate(
            request = ImageGenRequest(prompt = prompt, size = size, requestedModel = requestedModel),
            onProgress = { hint -> reportToolProgress(hint) }
        ).getOrElse { err ->
            return ToolResult(false, "生成图片失败：${err.message ?: "未知错误"}")
        }

        val targetDir = defaultOutputDir()
        val stem = sanitizeFileStem(customFileName ?: prompt)
        val rawTarget = File(targetDir, "${stem}_${System.currentTimeMillis()}.${generated.extension}")
        val validatedFile = pathValidator.validateWritePath(rawTarget.absolutePath).getOrElse { err ->
            return ToolResult(false, err.message ?: "无法保存生成图片：路径校验失败")
        }
        validatedFile.parentFile?.mkdirs()
        runCatching { validatedFile.writeBytes(generated.bytes) }.getOrElse { err ->
            return ToolResult(false, "写入生成图片失败：${err.message}")
        }
        runCatching { onMediaFileCreated?.invoke(validatedFile) }

        val safeAlt = ImageUrlSanitizer.sanitizeMarkdownAlt(prompt)
        val sb = StringBuilder()
        sb.appendLine("图片已生成并保存：")
        sb.appendLine("- 渠道与模型：${generated.usedProfileName} / ${generated.usedModel}")
        sb.appendLine("- 本地路径：${validatedFile.absolutePath}（${formatBytes(validatedFile.length())}）")
        if (!generated.revisedPrompt.isNullOrBlank()) {
            sb.appendLine("- 修订提示词：${generated.revisedPrompt.take(180)}")
        }
        sb.appendLine("- Markdown：![$safeAlt](${validatedFile.absolutePath})")
        sb.append("提示：请在最终回复中直接使用 `![$safeAlt](${validatedFile.absolutePath})` 与文字穿插展示（勿复制“- Markdown：”前缀）。")

        return ToolResult(
            success = true,
            content = sb.toString().trim(),
            uiMetadata = mapOf("exportedPath" to validatedFile.absolutePath)
        )
    }

    private fun defaultOutputDir(): File =
        File(pathValidator.sandboxRootCanonical, "generated_images")

    private fun sanitizeFileStem(raw: String): String =
        raw.substringBeforeLast('.')
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .trim('_')
            .take(32)
            .ifEmpty { "generated" }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
