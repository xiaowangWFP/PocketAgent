package com.pocketagent.core.plugin

import com.pocketagent.core.agent.RiskLevel
import kotlinx.serialization.Serializable

@Serializable
enum class SkillActivationMode {
    ON_DEMAND,
    ALWAYS
}

@Serializable
enum class McpTransport {
    STREAMABLE_HTTP,
    SSE
}

@Serializable
data class SkillPlugin(
    val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val activationMode: SkillActivationMode = SkillActivationMode.ON_DEMAND,
    val enabled: Boolean = true,
    val sourcePath: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class McpToolSchema(
    val name: String,
    val description: String = "",
    val inputSchemaJson: String = """{"type":"object","properties":{}}"""
)

@Serializable
data class McpServerPlugin(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val transport: McpTransport = McpTransport.STREAMABLE_HTTP,
    val authHeaderName: String = "Authorization",
    val authSecretRef: String? = null,
    val extraHeadersJson: String = "{}",
    val riskLevel: RiskLevel = RiskLevel.CONFIRM_REQUIRED,
    val enabled: Boolean = true,
    val cachedTools: List<McpToolSchema> = emptyList(),
    val lastSyncAt: Long? = null,
    val lastError: String? = null
)

@Serializable
data class HttpServicePlugin(
    val id: String,
    val name: String,
    val toolSlug: String,
    val description: String,
    val method: String = "POST",
    val urlTemplate: String,
    val authHeaderName: String = "Authorization",
    val authSecretRef: String? = null,
    val extraHeadersJson: String = "{}",
    val parametersSchemaJson: String = """{"type":"object","properties":{"query":{"type":"string","description":"查询或参数内容"}}}""",
    val riskLevel: RiskLevel = RiskLevel.CONFIRM_REQUIRED,
    val enabled: Boolean = true
)

@Serializable
data class PluginRegistryState(
    val skills: List<SkillPlugin> = emptyList(),
    val mcpServers: List<McpServerPlugin> = emptyList(),
    val httpServices: List<HttpServicePlugin> = emptyList()
)

/**
 * Parses SKILL.md / Markdown skill files with optional YAML frontmatter:
 * ```
 * ---
 * name: my-skill
 * description: Short summary
 * activation: always   # optional
 * ---
 * Markdown instructions...
 * ```
 */
object SkillMarkdownParser {

    data class ParsedSkill(
        val name: String,
        val description: String,
        val instructions: String,
        val activationMode: SkillActivationMode = SkillActivationMode.ON_DEMAND
    )

    fun parse(rawMarkdown: String, fallbackName: String = "自定义 Skill"): ParsedSkill {
        val normalized = rawMarkdown.replace("\r\n", "\n").trimStart('\uFEFF').trim()
        var frontName: String? = null
        var frontDesc: String? = null
        var frontActivation: SkillActivationMode = SkillActivationMode.ON_DEMAND
        var body = normalized

        if (normalized.startsWith("---\n")) {
            val endMarker = normalized.indexOf("\n---", startIndex = 4)
            if (endMarker > 0) {
                val frontmatter = normalized.substring(4, endMarker)
                val after = normalized.indexOf('\n', startIndex = endMarker + 4)
                body = if (after >= 0) normalized.substring(after + 1).trim() else ""

                for (line in frontmatter.lines()) {
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                    val colon = trimmed.indexOf(':')
                    if (colon <= 0) continue
                    val key = trimmed.substring(0, colon).trim().lowercase()
                    val value = trimmed.substring(colon + 1).trim().trim('"', '\'')
                    when (key) {
                        "name", "title" -> if (value.isNotEmpty()) frontName = value
                        "description", "desc", "summary" -> if (value.isNotEmpty()) frontDesc = value
                        "activation", "mode", "activation_mode" -> {
                            if (value.equals("always", ignoreCase = true)) {
                                frontActivation = SkillActivationMode.ALWAYS
                            }
                        }
                    }
                }
            }
        }

        val headingName = body.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("# ") }
            ?.removePrefix("# ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val resolvedName = frontName ?: headingName ?: fallbackName.removeSuffix(".md").ifBlank { "自定义 Skill" }
        val resolvedDesc = frontDesc ?: body.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("```") }
            ?.take(100)
            ?: "导入的 Markdown 技能规范"

        return ParsedSkill(
            name = resolvedName,
            description = resolvedDesc,
            instructions = body.ifBlank { normalized },
            activationMode = frontActivation
        )
    }

    /**
     * Produces an OpenAI-compatible function name strictly matching `[a-zA-Z0-9_-]` (max 64 chars).
     */
    fun sanitizeToolName(prefix: String, vararg parts: String): String {
        val cleanedPrefix = prefix.lowercase().replace(Regex("[^a-z0-9_-]"), "_").trim('_')
        val cleanedParts = parts.mapNotNull { part ->
            part.lowercase()
                .replace(Regex("[^a-z0-9_-]+"), "_")
                .trim('_')
                .takeIf { it.isNotEmpty() }
        }
        val joined = if (cleanedParts.isEmpty()) {
            cleanedPrefix.ifEmpty { "plugin_tool" }
        } else {
            val base = (listOf(cleanedPrefix).filter { it.isNotEmpty() } + cleanedParts).joinToString("__")
            base.ifEmpty { "plugin_tool" }
        }
        return if (joined.length <= 64) joined else joined.take(64).trimEnd('_', '-')
    }
}
