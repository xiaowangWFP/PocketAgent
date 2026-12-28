package com.pocketagent.core.llm

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ModelCapabilityCatalogTest {

    @Test
    fun rules_resolveKnownModelsAccurately() {
        val dsReasoner = ModelCapabilityCatalog.resolve("deepseek-reasoner")
        assertEquals(128_000, dsReasoner.maxContextTokens)
        assertEquals(listOf("low", "medium", "high"), dsReasoner.supportedReasoningEfforts)
        assertTrue(dsReasoner.isKnownModel)

        val dsChat = ModelCapabilityCatalog.resolve("deepseek-chat")
        assertEquals(128_000, dsChat.maxContextTokens)
        assertEquals(emptyList<String>(), dsChat.supportedReasoningEfforts)

        val gpt52 = ModelCapabilityCatalog.resolve("openai/gpt-5.2:online")
        assertEquals(400_000, gpt52.maxContextTokens)
        assertEquals(listOf("none", "low", "medium", "high", "xhigh"), gpt52.supportedReasoningEfforts)

        val geminiFlash = ModelCapabilityCatalog.resolve("google/gemini-2.5-flash")
        assertEquals(1_048_576, geminiFlash.maxContextTokens)
        assertEquals(listOf("none", "low", "medium", "high"), geminiFlash.supportedReasoningEfforts)

        val geminiPro = ModelCapabilityCatalog.resolve("gemini-2.5-pro")
        assertEquals(1_048_576, geminiPro.maxContextTokens)
        assertEquals(listOf("low", "medium", "high"), geminiPro.supportedReasoningEfforts)

        val claudeOpus46 = ModelCapabilityCatalog.resolve("anthropic/claude-opus-4.6")
        assertEquals(200_000, claudeOpus46.maxContextTokens)
        assertEquals(listOf("none", "low", "medium", "high", "xhigh"), claudeOpus46.supportedReasoningEfforts)
    }

    @Test
    fun unknownModel_exposesAllReasoningEfforts() {
        val unknown = ModelCapabilityCatalog.resolve("my-custom-provider/mystery-model-v9")
        assertFalse(unknown.isKnownModel)
        assertEquals(ModelCapabilityCatalog.ALL_EFFORTS, unknown.supportedReasoningEfforts)
    }

    @Test
    fun remoteMetadata_takesPrecedenceOverRules() {
        val meta = RemoteModelMetadata(
            id = "deepseek-chat",
            contextLength = 256_000,
            supportsReasoning = true,
            supportedReasoningEfforts = listOf("low", "high", "xhigh")
        )
        val resolved = ModelCapabilityCatalog.resolve(
            modelId = "deepseek-chat",
            remoteMeta = meta
        )
        assertEquals(256_000, resolved.maxContextTokens)
        assertEquals(listOf("low", "high", "xhigh"), resolved.supportedReasoningEfforts)
        assertTrue(resolved.fromRemoteMetadata)

        val disableReasoningMeta = RemoteModelMetadata(
            id = "gemini-2.5-flash",
            contextLength = 512_000,
            supportsReasoning = false
        )
        val disabledResolved = ModelCapabilityCatalog.resolve(
            modelId = "gemini-2.5-flash",
            remoteMeta = disableReasoningMeta
        )
        assertEquals(512_000, disabledResolved.maxContextTokens)
        assertEquals(emptyList<String>(), disabledResolved.supportedReasoningEfforts)
    }

    @Test
    fun localOnDeviceModel_disablesReasoningAndKeepsProfileContext() {
        val local = ModelCapabilityCatalog.resolve(
            modelId = "Qwen3-0.6B.litertlm",
            providerType = ProviderType.LOCAL_ON_DEVICE,
            fallbackCapabilities = ModelCapabilities(maxContextTokens = 4_096, supportsToolCalling = false)
        )
        assertEquals(4_096, local.maxContextTokens)
        assertEquals(emptyList<String>(), local.supportedReasoningEfforts)
        assertFalse(local.supportsReasoning)
    }

    @Test
    fun resolveEffectiveReasoningEffort_clampsUnsupportedTiers() {
        assertNull(ModelCapabilityCatalog.resolveEffectiveReasoningEffort("high", emptyList()))
        assertEquals("high", ModelCapabilityCatalog.resolveEffectiveReasoningEffort("xhigh", listOf("low", "medium", "high")))
        assertEquals("low", ModelCapabilityCatalog.resolveEffectiveReasoningEffort("none", listOf("low", "medium", "high")))
        assertEquals("medium", ModelCapabilityCatalog.resolveEffectiveReasoningEffort("medium", listOf("none", "low", "medium", "high")))
        assertEquals("low", ModelCapabilityCatalog.resolveEffectiveReasoningEffort("medium", listOf("low", "high")))
    }

    @Test
    fun buildContextWindowStops_floorsMillionWindowsTo300KAnd600K() {
        val stops1m = ModelCapabilityCatalog.buildContextWindowStops(1_000_000)
        assertEquals(3, stops1m.size)
        assertEquals(300_000, stops1m[0].valueTokens)
        assertEquals("300K", stops1m[0].label)
        assertEquals(600_000, stops1m[1].valueTokens)
        assertEquals("600K", stops1m[1].label)
        assertEquals(0, stops1m[2].valueTokens)
        assertEquals("1M", stops1m[2].label)
        assertTrue(stops1m[2].isMax)

        val stops1048k = ModelCapabilityCatalog.buildContextWindowStops(1_048_576)
        assertEquals(listOf("300K", "600K", "1M"), stops1048k.map { it.label })

        val stops128k = ModelCapabilityCatalog.buildContextWindowStops(128_000)
        assertEquals(42_000, stops128k[0].valueTokens)
        assertEquals("42K", stops128k[0].label)
        assertEquals(85_000, stops128k[1].valueTokens)
        assertEquals("85K", stops128k[1].label)
        assertEquals(0, stops128k[2].valueTokens)
        assertEquals("128K", stops128k[2].label)

        val stops4k = ModelCapabilityCatalog.buildContextWindowStops(4_096)
        assertEquals(1_000, stops4k[0].valueTokens)
        assertEquals(2_500, stops4k[1].valueTokens)
        assertEquals("4K", stops4k[2].label)
    }

    @Test
    fun metadataCache_persistsToDiskAndReloads() {
        val tempDir = createTempDirectory("model_meta_test").toFile()
        try {
            val file = File(tempDir, "cache.json")
            val cache1 = ModelMetadataCache(file)
            cache1.putEndpointModels(
                "https://openrouter.ai/api/v1/",
                listOf(
                    RemoteModelMetadata(
                        id = "anthropic/claude-opus-4.6",
                        contextLength = 200_000,
                        supportsReasoning = true,
                        supportedReasoningEfforts = listOf("none", "low", "medium", "high", "xhigh")
                    )
                )
            )
            assertTrue(file.exists())

            val cache2 = ModelMetadataCache(file)
            val loaded = cache2.getModel("https://openrouter.ai/api/v1", "ANTHROPIC/CLAUDE-OPUS-4.6")
            assertEquals(200_000, loaded?.contextLength)
            assertEquals(true, loaded?.supportsReasoning)
            assertEquals(listOf("none", "low", "medium", "high", "xhigh"), loaded?.supportedReasoningEfforts)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun parseModelsMetadataAndResolve_detectsVisionAndImageGenerationModalities() {
        val provider = OpenAiCompatibleProvider(
            profile = ModelProfile(
                id = "test",
                name = "Test",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://example.com/v1",
                modelId = "test"
            ),
            apiKey = null,
            httpClient = OkHttpClient()
        )
        val raw = """
            {
              "data": [
                {
                  "id": "vendor/img-gen-output",
                  "architecture": { "output_modalities": ["image"], "input_modalities": ["text"] }
                },
                {
                  "id": "vendor/modality-arrow-gen",
                  "architecture": { "modality": "text->image" }
                },
                {
                  "id": "vendor/modality-arrow-vision",
                  "architecture": { "modality": "text+image->text" }
                },
                {
                  "id": "vendor/explicit-flag-gen",
                  "supports_image_generation": true,
                  "supports_vision": false
                },
                {
                  "id": "hunyuan-image-alpha"
                },
                {
                  "id": "deepseek-v4.1-flash"
                }
              ]
            }
        """.trimIndent()

        val parsed = provider.parseModelsMetadataResponse(raw).associateBy { it.id }

        val imgOut = ModelCapabilityCatalog.resolve("vendor/img-gen-output", remoteMeta = parsed["vendor/img-gen-output"])
        assertTrue(imgOut.supportsImageGeneration)
        assertFalse(imgOut.supportsVision)
        assertTrue(imgOut.fromRemoteMetadata)

        val arrowGen = ModelCapabilityCatalog.resolve("vendor/modality-arrow-gen", remoteMeta = parsed["vendor/modality-arrow-gen"])
        assertTrue(arrowGen.supportsImageGeneration)
        assertFalse(arrowGen.supportsVision)

        val arrowVision = ModelCapabilityCatalog.resolve("vendor/modality-arrow-vision", remoteMeta = parsed["vendor/modality-arrow-vision"])
        assertTrue(arrowVision.supportsVision)
        assertFalse(arrowVision.supportsImageGeneration)

        val explicitFlag = ModelCapabilityCatalog.resolve("vendor/explicit-flag-gen", remoteMeta = parsed["vendor/explicit-flag-gen"])
        assertTrue(explicitFlag.supportsImageGeneration)
        assertFalse(explicitFlag.supportsVision)

        assertTrue(OpenAiCompatibleProvider.isLikelyImageGenerationModel("hunyuan-image-alpha"))
        assertFalse(OpenAiCompatibleProvider.isLikelyImageGenerationModel("deepseek-v4.1-flash"))
        assertTrue(ModelCapabilityCatalog.resolve("hunyuan-image-alpha").supportsImageGeneration)
        assertFalse(ModelCapabilityCatalog.resolve("deepseek-v4.1-flash").supportsImageGeneration)
    }
}
