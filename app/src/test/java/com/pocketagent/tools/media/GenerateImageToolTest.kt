package com.pocketagent.tools.media

import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.RemoteModelMetadata
import com.pocketagent.core.media.ImageGenCandidate
import com.pocketagent.core.media.ImageGenProtocol
import com.pocketagent.core.media.ImageGenRequest
import com.pocketagent.core.media.ImageGenRouteResolver
import com.pocketagent.core.media.ImageGenerationService
import com.pocketagent.tools.file.PathSecurityValidator
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class GenerateImageToolTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val client = OkHttpClient()
    private val samplePngBytes = byteArrayOf(
        0x89.toByte(), 0x50.toByte(), 0x4E.toByte(), 0x47.toByte(),
        0x0D.toByte(), 0x0A.toByte(), 0x1A.toByte(), 0x0A.toByte(),
        0x00, 0x00, 0x00, 0x0D
    )

    @Test
    fun routeResolver_discoversSiliconFlowZhipuDashScopeOpenAiAndCachedModels() {
        val sf = ModelProfile("p1", "SF", ProviderType.OPENAI_COMPATIBLE, "https://api.siliconflow.cn/v1", "k1", "deepseek-v3", isActive = false)
        val zhipu = ModelProfile("p2", "Zhipu", ProviderType.OPENAI_COMPATIBLE, "https://open.bigmodel.cn/api/paas/v4", "k2", "glm-4-flash", isActive = true)
        val dash = ModelProfile("p3", "Dash", ProviderType.OPENAI_COMPATIBLE, "https://dashscope.aliyuncs.com/compatible-mode/v1", "k3", "qwen-plus", isActive = false)
        val custom = ModelProfile("p4", "Relay", ProviderType.OPENAI_COMPATIBLE, "https://relay.example.com/v1", "k4", "gpt-5", isActive = false)

        val candidates = ImageGenRouteResolver.resolveCandidates(
            profiles = listOf(sf, zhipu, dash, custom),
            activeProfileId = zhipu.id,
            apiKeyLookup = { it.apiKeyRef },
            cachedModelsLookup = { url ->
                if (url == custom.baseUrl) listOf(RemoteModelMetadata("gemini-2.5-flash-image", supportsImageGeneration = true))
                else null
            }
        )

        // Cached metadata model comes first (step 2), then host defaults sorted with active profile first
        assertEquals("gemini-2.5-flash-image", candidates[0].modelId)
        assertEquals(ImageGenProtocol.GEMINI_CHAT_IMAGE, candidates[0].protocol)
        assertEquals("cogview-3-flash", candidates[1].modelId)
        assertEquals(ImageGenProtocol.OPENAI_IMAGES, candidates[1].protocol)
        assertTrue(candidates.any { it.modelId == "Kwai-Kolors/Kolors" && it.protocol == ImageGenProtocol.OPENAI_IMAGES })
        assertTrue(candidates.any { it.modelId == "wanx2.1-t2i-turbo" && it.protocol == ImageGenProtocol.DASHSCOPE_ASYNC })
    }

    @Test
    fun imageGenerationService_supportsOpenAiDashScopeGeminiAndNoCandidateError() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val base = server.url("/v1").toString().trimEnd('/')
            val b64 = Base64.getEncoder().encodeToString(samplePngBytes)

            // 1. OpenAI b64_json
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"data":[{"b64_json":"$b64","revised_prompt":"refined heron"}]}"""
                )
            )
            val openAiSvc = ImageGenerationService(client, candidateProvider = {
                listOf(ImageGenCandidate("p1", "OpenAI", base, "sk-test", "gpt-image-1", ImageGenProtocol.OPENAI_IMAGES))
            })
            val openAiRes = openAiSvc.generate(ImageGenRequest("夜鹭水彩画")).getOrThrow()
            assertEquals("png", openAiRes.extension)
            assertEquals("refined heron", openAiRes.revisedPrompt)
            assertTrue(openAiRes.bytes.contentEquals(samplePngBytes))

            // 2. OpenAI URL download
            val imgUrl = server.url("/img/out.png").toString()
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"url":"$imgUrl"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(samplePngBytes)))
            val urlRes = openAiSvc.generate(ImageGenRequest("小猫")).getOrThrow()
            assertTrue(urlRes.bytes.contentEquals(samplePngBytes))

            // 3. DashScope async submit -> poll -> download
            val dashBase = server.url("").toString().trimEnd('/')
            val dashImgUrl = server.url("/dash/out.png").toString()
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"task_123"}}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_status":"SUCCEEDED","results":[{"url":"$dashImgUrl"}]}}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(samplePngBytes)))
            val dashSvc = ImageGenerationService(
                httpClient = client,
                candidateProvider = {
                    listOf(ImageGenCandidate("p3", "DashScope", "$dashBase/v1", "sk-dash", "wanx2.1-t2i-turbo", ImageGenProtocol.DASHSCOPE_ASYNC))
                },
                dashscopeBaseUrl = dashBase,
                pollIntervalMs = 0L,
                maxPollAttempts = 3
            )
            val dashRes = dashSvc.generate(ImageGenRequest("山水画")).getOrThrow()
            assertTrue(dashRes.bytes.contentEquals(samplePngBytes))

            // 4. Gemini chat image output
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"content":"done","images":[{"image_url":{"url":"data:image/png;base64,$b64"}}]}}]}"""
                )
            )
            val geminiSvc = ImageGenerationService(client, candidateProvider = {
                listOf(ImageGenCandidate("p4", "Gemini", base, "sk-gem", "gemini-2.5-flash-image", ImageGenProtocol.GEMINI_CHAT_IMAGE))
            })
            val gemRes = geminiSvc.generate(ImageGenRequest("太空猫")).getOrThrow()
            assertTrue(gemRes.bytes.contentEquals(samplePngBytes))

            // 5. No candidates returns friendly error pointing to search_images
            val emptySvc = ImageGenerationService(client, candidateProvider = { emptyList() })
            val err = emptySvc.generate(ImageGenRequest("测试")).exceptionOrNull()?.message.orEmpty()
            assertTrue(err.contains("search_images"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun generateImageTool_savesToSandboxReturnsMarkdownAndBlocksInReadOnlyMode() = runTest {
        val server = MockWebServer()
        val b64 = Base64.getEncoder().encodeToString(samplePngBytes)
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"b64_json":"$b64"}]}"""))
        server.start()
        try {
            val root = tempFolder.newFolder("storage")
            val sandbox = File(root, "Documents/PocketAgent/Sandbox").apply { mkdirs() }
            val validator = PathSecurityValidator(root.absolutePath, sandboxRootPath = sandbox.absolutePath)
            val base = server.url("/v1").toString().trimEnd('/')
            val svc = ImageGenerationService(client, candidateProvider = {
                listOf(ImageGenCandidate("p1", "SF", base, "sk-sf", "Kwai-Kolors/Kolors", ImageGenProtocol.OPENAI_IMAGES))
            })
            val scanned = mutableListOf<File>()
            val tool = GenerateImageTool(svc, validator, onMediaFileCreated = { scanned += it })

            assertFalse(PrivacyShield.isToolExposedInMode(tool, ExecutionMode.CHAT_READ_ONLY, false))
            assertTrue(PrivacyShield.isSensitiveMutationWhenTainted(tool, buildJsonObject { put("prompt", "猫") }))

            val res = tool.execute(buildJsonObject {
                put("prompt", "夕阳下的夜鹭水彩画")
                put("fileName", "heron_watercolor")
            })
            assertTrue(res.success)
            val exported = res.uiMetadata["exportedPath"]!!
            val savedFile = File(exported)
            assertTrue(savedFile.exists())
            assertTrue(validator.isInsideSandbox(savedFile.absolutePath))
            assertTrue(res.content.contains("![夕阳下的夜鹭水彩画]($exported)"))
            assertEquals(1, scanned.size)
        } finally {
            server.shutdown()
        }
    }
}
