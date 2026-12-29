package com.pocketagent.core.llm

import java.util.Locale

data class ContextWindowStop(
    val valueTokens: Int,
    val displayTokens: Int,
    val label: String,
    val isMax: Boolean
)

/**
 * Lightweight pure-JVM model capability rule table & resolver.
 * Priority: cached remote channel metadata > prefix/keyword rule table > profile fallback.
 * Unknown online models intentionally expose all reasoning efforts so the server remains authoritative.
 */
object ModelCapabilityCatalog {

    val ALL_EFFORTS: List<String> = listOf("none", "low", "medium", "high", "xhigh")
    val HYBRID_EFFORTS: List<String> = listOf("none", "low", "medium", "high")
    val ALWAYS_ON_EFFORTS: List<String> = listOf("low", "medium", "high")
    val ALWAYS_ON_XHIGH_EFFORTS: List<String> = listOf("low", "medium", "high", "xhigh")

    private const val CONTEXT_LIMIT_AUTO = 0

    private data class ModelRule(
        val match: (String) -> Boolean,
        val maxContextTokens: Int,
        val supportedReasoningEfforts: List<String>,
        val supportsVision: Boolean? = null
    )

    private val suffixRegex = Regex(":(free|extended|nitro|floor|online|beta|latest)$")

    private val rules: List<ModelRule> = listOf(
        // OpenAI GPT-5 & reasoning series
        ModelRule(
            match = { n ->
                n.startsWith("gpt-5.4") || n.startsWith("gpt-5.3") || n.startsWith("gpt-5.2") ||
                    n.startsWith("gpt-5.1-codex-max") || n.startsWith("gpt-5-codex")
            },
            maxContextTokens = 400_000,
            supportedReasoningEfforts = ALL_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gpt-5.1") || n.startsWith("gpt-5") },
            maxContextTokens = 400_000,
            supportedReasoningEfforts = HYBRID_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("o3-pro") },
            maxContextTokens = 200_000,
            supportedReasoningEfforts = ALWAYS_ON_XHIGH_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("o4-mini") || n.startsWith("o3") || n.startsWith("o1") },
            maxContextTokens = 200_000,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gpt-4.1") },
            maxContextTokens = 1_000_000,
            supportedReasoningEfforts = emptyList(),
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gpt-4o") || n.startsWith("gpt-4-turbo") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = emptyList(),
            supportsVision = true
        ),

        // Anthropic Claude series
        ModelRule(
            match = { n -> n.startsWith("claude-opus-4-6") || n.startsWith("claude-opus-4.6") },
            maxContextTokens = 200_000,
            supportedReasoningEfforts = ALL_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n ->
                n.startsWith("claude-sonnet-4-6") || n.startsWith("claude-sonnet-4.6") ||
                    n.startsWith("claude-4.5") || n.startsWith("claude-4-5") ||
                    n.startsWith("claude-sonnet-4") || n.startsWith("claude-opus-4") ||
                    n.startsWith("claude-haiku-4-5") || n.startsWith("claude-haiku-4.5") ||
                    n.startsWith("claude-3-7-sonnet") || n.startsWith("claude-3.7-sonnet")
            },
            maxContextTokens = 200_000,
            supportedReasoningEfforts = HYBRID_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("claude-3-5") || n.startsWith("claude-3.5") || n.startsWith("claude-3") },
            maxContextTokens = 200_000,
            supportedReasoningEfforts = emptyList(),
            supportsVision = true
        ),

        // Google Gemini series
        ModelRule(
            match = { n -> n.startsWith("gemini-3") && n.contains("pro") },
            maxContextTokens = 1_048_576,
            supportedReasoningEfforts = ALWAYS_ON_XHIGH_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gemini-3") },
            maxContextTokens = 1_048_576,
            supportedReasoningEfforts = ALL_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gemini-2.5-pro") },
            maxContextTokens = 1_048_576,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gemini-2.5-flash") },
            maxContextTokens = 1_048_576,
            supportedReasoningEfforts = HYBRID_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gemini-2.0-flash-thinking") },
            maxContextTokens = 1_048_576,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gemini-2.0-flash") },
            maxContextTokens = 1_048_576,
            supportedReasoningEfforts = emptyList(),
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gemini-1.5-pro") },
            maxContextTokens = 2_097_152,
            supportedReasoningEfforts = emptyList(),
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("gemini-1.5-flash") },
            maxContextTokens = 1_048_576,
            supportedReasoningEfforts = emptyList(),
            supportsVision = true
        ),

        // DeepSeek series
        ModelRule(
            match = { n -> n.startsWith("deepseek-reasoner") || n.startsWith("deepseek-r1") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("deepseek-v3") || n.startsWith("deepseek-chat") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = emptyList()
        ),

        // Qwen / QwQ / QvQ series
        ModelRule(
            match = { n -> n.startsWith("qwq") || n.startsWith("qvq") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("qwen3-coder") },
            maxContextTokens = 262_144,
            supportedReasoningEfforts = HYBRID_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("qwen3") && n.contains("-thinking") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("qwen3") && n.contains("-instruct") && !n.contains("thinking") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = emptyList()
        ),
        ModelRule(
            match = { n ->
                n.startsWith("qwen3") && (
                    n.contains("0.6b") || n.contains("1.7b") || n.contains("4b")
                    )
            },
            maxContextTokens = 32_768,
            supportedReasoningEfforts = HYBRID_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("qwen3") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = HYBRID_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("qwen-turbo") },
            maxContextTokens = 1_000_000,
            supportedReasoningEfforts = emptyList()
        ),
        ModelRule(
            match = { n ->
                (n.startsWith("qwen2.5") || n.startsWith("qwen-plus") || n.startsWith("qwen-max")) && (
                    n.contains(":0.5b") || n.contains(":1.5b") || n.contains(":3b") || n.contains(":7b") ||
                        n.contains("-0.5b") || n.contains("-1.5b") || n.contains("-3b") || n.contains("-7b")
                    )
            },
            maxContextTokens = 32_768,
            supportedReasoningEfforts = emptyList()
        ),
        ModelRule(
            match = { n -> n.startsWith("qwen-plus") || n.startsWith("qwen-max") || n.startsWith("qwen2.5") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = emptyList()
        ),

        // Zhipu GLM series
        ModelRule(
            match = { n -> n.startsWith("glm-5") },
            maxContextTokens = 200_000,
            supportedReasoningEfforts = HYBRID_EFFORTS,
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("glm-z1") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("glm-4.7") || n.startsWith("glm-4.6") || n.startsWith("glm-4.5") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = HYBRID_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("glm-4") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = emptyList()
        ),

        // Kimi / Moonshot series
        ModelRule(
            match = { n -> n.startsWith("kimi-k2-thinking") || n.startsWith("kimi-k2.5") },
            maxContextTokens = 262_144,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("kimi-k2") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = emptyList()
        ),
        ModelRule(
            match = { n -> n.startsWith("moonshot-v1-128k") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = emptyList()
        ),
        ModelRule(
            match = { n -> n.startsWith("moonshot-v1-32k") },
            maxContextTokens = 32_000,
            supportedReasoningEfforts = emptyList()
        ),
        ModelRule(
            match = { n -> n.startsWith("moonshot-v1-8k") },
            maxContextTokens = 8_000,
            supportedReasoningEfforts = emptyList()
        ),

        // xAI Grok series
        ModelRule(
            match = { n -> n.startsWith("grok-4") },
            maxContextTokens = 256_000,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("grok-3-mini") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("grok-3") || n.startsWith("grok-2") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = emptyList()
        ),

        // ByteDance Doubao / Seed
        ModelRule(
            match = { n -> n.startsWith("doubao-seed") || n.startsWith("doubao-1-5-thinking") || n.startsWith("doubao-1.5-thinking") },
            maxContextTokens = 256_000,
            supportedReasoningEfforts = HYBRID_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("doubao") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = emptyList()
        ),

        // MiniMax
        ModelRule(
            match = { n -> n.startsWith("minimax-m2") || n.startsWith("minimax-m1") },
            maxContextTokens = 200_000,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("minimax") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = emptyList()
        ),

        // Mistral / Magistral
        ModelRule(
            match = { n -> n.startsWith("magistral") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("mistral") || n.startsWith("codestral") || n.startsWith("pixtral") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = emptyList()
        ),

        // Meta Llama, Google Gemma, Microsoft Phi
        ModelRule(
            match = { n -> n.startsWith("llama-4") },
            maxContextTokens = 1_000_000,
            supportedReasoningEfforts = emptyList(),
            supportsVision = true
        ),
        ModelRule(
            match = { n -> n.startsWith("llama-3.3") || n.startsWith("llama-3.2") || n.startsWith("llama-3.1") },
            maxContextTokens = 131_072,
            supportedReasoningEfforts = emptyList()
        ),
        ModelRule(
            match = { n -> n.startsWith("gemma-3") },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = emptyList()
        ),
        ModelRule(
            match = { n -> n.startsWith("phi-4-reasoning") },
            maxContextTokens = 32_768,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        ),
        ModelRule(
            match = { n -> n.startsWith("phi-4") },
            maxContextTokens = 16_384,
            supportedReasoningEfforts = emptyList()
        ),

        // Generic reasoning keyword fallback
        ModelRule(
            match = { n ->
                n.contains("thinking") || n.contains("reasoner") || n.contains("-r1") || n.contains("_r1")
            },
            maxContextTokens = 128_000,
            supportedReasoningEfforts = ALWAYS_ON_EFFORTS
        )
    )

    fun normalizeModelName(raw: String): String {
        var name = raw.trim().lowercase().substringAfterLast('/')
        name = suffixRegex.replace(name, "")
        return name.trim()
    }

    fun normalizeEffort(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "off", "none", "disabled" -> "none"
        "minimal", "low" -> "low"
        "medium", "med" -> "medium"
        "high" -> "high"
        "xhigh", "extra_high", "extra-high", "extra high", "max" -> "xhigh"
        else -> null
    }

    fun normalizeEfforts(rawList: List<String>?): List<String>? {
        if (rawList == null) return null
        val set = rawList.mapNotNull { normalizeEffort(it) }.toSet()
        return ALL_EFFORTS.filter { it in set }
    }

    fun resolve(
        modelId: String,
        providerType: ProviderType = ProviderType.OPENAI_COMPATIBLE,
        fallbackCapabilities: ModelCapabilities = ModelCapabilities(),
        remoteMeta: RemoteModelMetadata? = null
    ): ResolvedModelCapabilities {
        if (providerType == ProviderType.LOCAL_ON_DEVICE || modelId.trim().lowercase().endsWith(".litertlm")) {
            return ResolvedModelCapabilities(
                maxContextTokens = fallbackCapabilities.maxContextTokens.coerceAtLeast(1_000),
                supportedReasoningEfforts = emptyList(),
                supportsVision = false,
                supportsToolCalling = fallbackCapabilities.supportsToolCalling,
                isKnownModel = true,
                fromRemoteMetadata = false,
                supportsImageGeneration = false
            )
        }

        val normalizedName = normalizeModelName(modelId)
        val matchedRule = rules.firstOrNull { it.match(normalizedName) }
        val remoteContext = remoteMeta?.contextLength?.takeIf { it >= 1_000 }
        val maxContextTokens = remoteContext
            ?: matchedRule?.maxContextTokens
            ?: fallbackCapabilities.maxContextTokens.coerceAtLeast(1_000)

        val remoteEfforts = normalizeEfforts(remoteMeta?.supportedReasoningEfforts)
        val supportedEfforts = when {
            remoteEfforts != null -> remoteEfforts
            remoteMeta?.supportsReasoning == false -> emptyList()
            remoteMeta?.supportsReasoning == true ->
                matchedRule?.supportedReasoningEfforts?.takeIf { it.isNotEmpty() } ?: ALL_EFFORTS
            matchedRule != null -> matchedRule.supportedReasoningEfforts
            else -> ALL_EFFORTS
        }

        val supportsVision = remoteMeta?.supportsVision
            ?: if (fallbackCapabilities.supportsVision) true
            else (matchedRule?.supportsVision ?: OpenAiCompatibleProvider.isLikelyVisionModel(modelId))

        val supportsImageGeneration = remoteMeta?.supportsImageGeneration
            ?: OpenAiCompatibleProvider.isLikelyImageGenerationModel(modelId)

        val supportsTools = remoteMeta?.supportsToolCalling ?: fallbackCapabilities.supportsToolCalling
        val fromRemote = remoteContext != null ||
            remoteEfforts != null ||
            remoteMeta?.supportsReasoning != null ||
            remoteMeta?.supportsVision != null ||
            remoteMeta?.supportsImageGeneration != null

        return ResolvedModelCapabilities(
            maxContextTokens = maxContextTokens,
            supportedReasoningEfforts = supportedEfforts,
            supportsVision = supportsVision,
            supportsToolCalling = supportsTools,
            isKnownModel = matchedRule != null || fromRemote,
            fromRemoteMetadata = fromRemote,
            supportsImageGeneration = supportsImageGeneration
        )
    }

    fun resolveEffectiveReasoningEffort(
        requested: String?,
        supportedEfforts: List<String>
    ): String? {
        if (supportedEfforts.isEmpty()) return null
        val ordered = ALL_EFFORTS.filter { it in supportedEfforts }
        if (ordered.isEmpty()) return null
        val norm = normalizeEffort(requested)
        if (norm != null && norm in ordered) return norm
        val reqIdx = ALL_EFFORTS.indexOf(norm ?: "medium").coerceAtLeast(0)
        // Prefer downward clamp when requested is above max (e.g. xhigh -> high),
        // upward clamp when requested is below min (e.g. none -> low).
        val minIdx = ALL_EFFORTS.indexOf(ordered.first())
        val maxIdx = ALL_EFFORTS.indexOf(ordered.last())
        return when {
            reqIdx <= minIdx -> ordered.first()
            reqIdx >= maxIdx -> ordered.last()
            else -> ordered.minByOrNull { eff ->
                val idx = ALL_EFFORTS.indexOf(eff)
                val dist = kotlin.math.abs(idx - reqIdx)
                dist * 2 + if (idx > reqIdx) 1 else 0
            } ?: ordered.first()
        }
    }

    fun buildContextWindowStops(maxContextTokens: Int): List<ContextWindowStop> {
        val safeMax = maxContextTokens.coerceAtLeast(2_000)
        val rawThird = safeMax / 3
        val rawTwoThird = (safeMax.toLong() * 2L / 3L).toInt()
        val first = floorStopTokens(rawThird, safeMax).coerceAtLeast(1_000)
        val second = floorStopTokens(rawTwoThird, safeMax).coerceAtLeast(first)
        return listOf(
            ContextWindowStop(
                valueTokens = first,
                displayTokens = first,
                label = formatContextLimitLabel(first),
                isMax = false
            ),
            ContextWindowStop(
                valueTokens = second,
                displayTokens = second,
                label = formatContextLimitLabel(second),
                isMax = false
            ),
            ContextWindowStop(
                valueTokens = CONTEXT_LIMIT_AUTO,
                displayTokens = safeMax,
                label = formatContextLimitLabel(safeMax),
                isMax = true
            )
        )
    }

    private fun floorStopTokens(raw: Int, safeMax: Int): Int {
        val step = when {
            safeMax >= 500_000 -> 100_000
            safeMax >= 10_000 -> 1_000
            else -> 500
        }
        return (raw / step) * step
    }

    fun formatContextLimitLabel(tokens: Int): String = when {
        tokens == 2_097_152 -> "2M"
        tokens == 1_048_576 -> "1M"
        tokens >= 1_000_000 -> {
            val m = tokens / 1_000_000.0
            if (tokens % 1_000_000 == 0) "${tokens / 1_000_000}M"
            else if (kotlin.math.abs(m - 1.0) < 0.05) "1M"
            else String.format(Locale.US, "%.1fM", m)
        }
        tokens == 262_144 -> "256K"
        tokens == 131_072 -> "128K"
        tokens == 65_536 -> "64K"
        tokens == 32_768 -> "32K"
        tokens == 16_384 -> "16K"
        tokens == 8_192 -> "8K"
        tokens == 4_096 -> "4K"
        tokens >= 1_000 && tokens % 1_000 == 0 -> "${tokens / 1_000}K"
        tokens >= 1_000 -> String.format(Locale.US, "%.1fK", tokens / 1_000.0)
        else -> tokens.toString()
    }
}
