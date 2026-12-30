package com.pocketagent.tools.media

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.media.ImageSearchRequest
import com.pocketagent.core.media.ImageSearchService
import com.pocketagent.core.media.ImageUrlSanitizer
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.reportToolProgress
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Standalone, decoupled image search tool backed solely by [ImageSearchService].
 * Returns verified image URLs with ready-to-embed Markdown snippets for interleaved replies.
 */
class SearchImagesTool(
    private val imageSearchService: ImageSearchService
) : AgentTool {

    override val name: String = "search_images"

    override val description: String =
        "联网搜索真实图片并返回可直接内联展示的图片 URL 与 Markdown 引用（默认 auto 优先国内源：so360 → bing，找不到再兜底 wikipedia）。" +
            "当用户询问某事物的外观、想看示例图片/照片，或图文结合更利于理解时调用。" +
            "返回结果后建议采用「先简短引入 → 穿插 1~2 张与主题高度相关的图片 → 再展开特征/细节说明」的图文穿插排版（每张独占一行，相邻多张会自动合并为横向图集）；严禁编造未返回的图片 URL。"

    override val riskLevel: RiskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") {
                put("type", "string")
                put("description", "要搜索的图片关键词（建议使用简洁准确的主体词，如“夜鹭 成鸟”或“Nycticorax nycticorax”）")
            }
            putJsonObject("limit") {
                put("type", "integer")
                put("description", "返回图片数量，默认 3，范围 1~6")
            }
            putJsonObject("source") {
                put("type", "string")
                put(
                    "enum",
                    buildJsonArray {
                        listOf("auto", "bing", "so360", "wikipedia").forEach { add(JsonPrimitive(it)) }
                    }
                )
                put("description", "图源：auto（默认，国内优先 so360 → bing，兜底 wikipedia）/ so360 / bing / wikipedia")
            }
        }
        put(
            "required",
            buildJsonArray { add(JsonPrimitive("query")) }
        )
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolResult(false, "缺少 query 参数，请提供要搜索的图片关键词。")
        }
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val source = args["source"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifEmpty { "auto" } ?: "auto"

        reportToolProgress("正在联网搜索「${query.take(18)}」图片…")

        val response = imageSearchService.search(
            ImageSearchRequest(
                query = query,
                limit = limit,
                source = source
            )
        ).getOrElse { err ->
            return ToolResult(false, "搜图失败（关键词：$query）：${err.message ?: "未知错误"}")
        }

        val sb = StringBuilder()
        sb.appendLine("搜图关键词：$query（来源：${response.providerId}，共 ${response.items.size} 张）")
        sb.appendLine()
        response.items.forEachIndexed { idx, item ->
            val safeAlt = ImageUrlSanitizer.sanitizeMarkdownAlt(item.title.ifBlank { query })
            sb.appendLine("${idx + 1}. $safeAlt")
            sb.appendLine("   Markdown：![$safeAlt](${item.imageUrl})")
            if (item.width > 0 && item.height > 0) {
                sb.appendLine("   尺寸：${item.width}x${item.height}")
            }
            if (item.sourcePageUrl.isNotBlank()) {
                sb.appendLine("   来源页：${item.sourcePageUrl}")
            }
        }
        sb.appendLine()
        sb.append("提示：仅挑选标题与主题高度相关的图片；建议按「简短引入 → 穿插 `![图注](URL)`（单张独占一行，多张连续写自动渲染为横向图集） → 展开特征/细节说明」的自然图文穿插节奏排版，避免全文写完才在文末堆图。若结果均不相关请更换关键词重试，不要编造未返回的链接，也不要复制“Markdown：”前缀。")

        return ToolResult(
            success = true,
            content = sb.toString().trim()
        )
    }

    companion object {
        const val DEFAULT_LIMIT = 3
        const val MAX_LIMIT = 6
    }
}
