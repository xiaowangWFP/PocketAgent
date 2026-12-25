package com.pocketagent.core.plugin

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

private val pluginJson = Json { ignoreUnknownKeys = true }

private val DEFAULT_EMPTY_SCHEMA: JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject {})
}

/**
 * Built-in bridge tool for loading ON_DEMAND Markdown Skills on request to keep System Prompts small.
 */
class UseSkillTool(
    private val skillsProvider: () -> List<SkillPlugin>
) : AgentTool {

    override val name = "use_skill"
    override val description = "按需加载已启用的外接 Skill 规范文档正文。当用户任务匹配系统提示词中列出的 Skill 摘要时，先调用本工具获取完整操作指令。"
    override val riskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("name", buildJsonObject {
                    put("type", "string")
                    put("description", "目标 Skill 名称（与系统提示词中列出的名称一致）")
                })
            }
        )
        put("required", buildJsonArray { add(JsonPrimitive("name")) })
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val target = args["name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: return ToolResult(false, "缺少参数 name")
        val enabled = skillsProvider().filter { it.enabled }
        val match = enabled.firstOrNull {
            it.name.equals(target, ignoreCase = true) || it.id.equals(target, ignoreCase = true)
        } ?: enabled.firstOrNull {
            it.name.contains(target, ignoreCase = true)
        } ?: return ToolResult(
            false,
            "未找到已启用的 Skill：$target（可用：${enabled.joinToString(", ") { it.name }}）"
        )
        return ToolResult(
            true,
            "# Skill: ${match.name}\n\n${match.instructions}"
        )
    }
}

/**
 * Wraps a remote MCP server tool as a native [AgentTool] with configurable risk level.
 */
class McpBridgedTool(
    val server: McpServerPlugin,
    val toolSchema: McpToolSchema,
    override val name: String,
    private val client: McpHttpClient,
    private val authSecretProvider: () -> String?
) : AgentTool {

    override val description = "[MCP:${server.name}] ${toolSchema.description.ifBlank { toolSchema.name }}"
    override val riskLevel = server.riskLevel

    override val parametersSchema: JsonObject = runCatching {
        pluginJson.parseToJsonElement(toolSchema.inputSchemaJson).jsonObject
    }.getOrDefault(DEFAULT_EMPTY_SCHEMA)

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> = listOf(
        DiffPreview(
            id = "mcp_${server.id}",
            actionLabel = "MCP",
            source = "${server.name} · ${toolSchema.name}",
            target = args.toString().take(160).ifBlank { null }
        )
    )

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认调用 MCP 工具：${toolSchema.name}"

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        return client.callTool(
            server = server,
            authSecret = authSecretProvider(),
            toolName = toolSchema.name,
            arguments = args
        ).fold(
            onSuccess = { ToolResult(true, it.ifBlank { "(MCP 工具返回空内容)" }) },
            onFailure = { ToolResult(false, it.message ?: "MCP 工具调用失败") }
        )
    }
}

/**
 * Wraps a custom HTTP/Webhook service endpoint as a native [AgentTool].
 * Supports `{{param}}` path/template substitution, query params on GET, and JSON body on POST/PUT.
 */
class HttpServiceBridgedTool(
    val service: HttpServicePlugin,
    override val name: String,
    private val httpClient: OkHttpClient,
    private val authSecretProvider: () -> String?
) : AgentTool {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override val description = "[HTTP:${service.name}] ${service.description.ifBlank { service.name }}"
    override val riskLevel = service.riskLevel

    override val parametersSchema: JsonObject = runCatching {
        pluginJson.parseToJsonElement(service.parametersSchemaJson).jsonObject
    }.getOrDefault(DEFAULT_EMPTY_SCHEMA)

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val (resolvedUrl, _) = resolveUrlTemplate(service.urlTemplate, args)
        return listOf(
            DiffPreview(
                id = "http_${service.id}",
                actionLabel = service.method.uppercase(),
                source = "${service.name} · $resolvedUrl",
                target = args.toString().take(160).ifBlank { null }
            )
        )
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认调用外部接口：${service.name}"

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val method = service.method.uppercase().trim().ifEmpty { "POST" }
            val (substitutedUrl, usedKeys) = resolveUrlTemplate(service.urlTemplate.trim(), args)
            val lowerUrl = substitutedUrl.lowercase()
            if (!lowerUrl.startsWith("http://") && !lowerUrl.startsWith("https://")) {
                return@withContext ToolResult(false, "HTTP 接口地址必须以 http:// 或 https:// 开头")
            }

            val secret = authSecretProvider()?.trim()
            val reqBuilder = Request.Builder()

            if (service.extraHeadersJson.isNotBlank()) {
                val extraObj = runCatching {
                    pluginJson.parseToJsonElement(service.extraHeadersJson).jsonObject
                }.getOrNull()
                extraObj?.forEach { (k, v) ->
                    val value = v.jsonPrimitive.contentOrNull
                    if (k.isNotBlank() && !value.isNullOrBlank()) {
                        reqBuilder.header(k.trim(), value.trim())
                    }
                }
            }

            if (!secret.isNullOrEmpty()) {
                val headerName = service.authHeaderName.trim().ifEmpty { "Authorization" }
                val headerVal = if (headerName.equals("Authorization", ignoreCase = true) && !secret.contains(' ')) {
                    "Bearer $secret"
                } else {
                    secret
                }
                reqBuilder.header(headerName, headerVal)
            }

            when (method) {
                "GET", "DELETE" -> {
                    val baseHttpUrl = substitutedUrl.toHttpUrlOrNull()
                        ?: return@withContext ToolResult(false, "无效的 URL：$substitutedUrl")
                    val urlBuilder = baseHttpUrl.newBuilder()
                    for ((k, v) in args) {
                        if (k in usedKeys) continue
                        val rawVal = if (v is JsonPrimitive) v.content else v.toString()
                        urlBuilder.addQueryParameter(k, rawVal)
                    }
                    reqBuilder.url(urlBuilder.build())
                    if (method == "DELETE") reqBuilder.delete() else reqBuilder.get()
                }
                "PUT" -> {
                    reqBuilder.url(substitutedUrl)
                    reqBuilder.put(args.toString().toRequestBody(jsonMediaType))
                }
                else -> {
                    reqBuilder.url(substitutedUrl)
                    reqBuilder.post(args.toString().toRequestBody(jsonMediaType))
                }
            }

            try {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val bodyText = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        ToolResult(true, bodyText.ifBlank { "(HTTP ${resp.code} 空响应)" })
                    } else {
                        ToolResult(false, sanitize("HTTP ${resp.code}: ${bodyText.take(500)}", secret))
                    }
                }
            } catch (e: Exception) {
                ToolResult(false, sanitize("请求失败：${e.message ?: e::class.simpleName}", secret))
            }
        }

    internal fun resolveUrlTemplate(template: String, args: JsonObject): Pair<String, Set<String>> {
        val used = mutableSetOf<String>()
        val regex = Regex("(?:\\{\\{|%7[Bb]%7[Bb])\\s*([a-zA-Z0-9_.-]+)\\s*(?:}}|%7[Dd]%7[Dd])")
        val resolved = regex.replace(template) { match ->
            val key = match.groupValues[1]
            val valueEl = args[key]
            if (valueEl != null) {
                used += key
                val raw = if (valueEl is JsonPrimitive) valueEl.content else valueEl.toString()
                URLEncoder.encode(raw, "UTF-8").replace("+", "%20")
            } else {
                match.value
            }
        }
        return resolved to used
    }

    private fun sanitize(raw: String, secret: String?): String {
        val s = secret?.takeIf { it.length >= 6 } ?: return raw
        return raw.replace(s, "***")
    }
}
