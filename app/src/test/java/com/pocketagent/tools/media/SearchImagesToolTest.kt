package com.pocketagent.tools.media

import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.media.ImageSearchProvider
import com.pocketagent.core.media.ImageSearchRequest
import com.pocketagent.core.media.ImageSearchResult
import com.pocketagent.core.media.ImageSearchService
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchImagesToolTest {

    private class FakeImageProvider : ImageSearchProvider {
        override val id: String = "bing"
        override val displayName: String = "Bing"
        var lastRequest: ImageSearchRequest? = null

        override suspend fun search(request: ImageSearchRequest): Result<List<ImageSearchResult>> {
            lastRequest = request
            return Result.success(
                listOf(
                    ImageSearchResult(
                        title = "夜鹭 [成鸟]\n湿地",
                        imageUrl = "https://upload.wikimedia.org/Night_Heron_(adult).jpg",
                        sourcePageUrl = "https://zh.wikipedia.org/wiki/夜鹭",
                        width = 960,
                        height = 640,
                        providerId = "bing"
                    )
                )
            )
        }
    }

    @Test
    fun searchImagesTool_validatesArgsFormatsSafeMarkdownAndChecksPolicy() = runTest {
        val provider = FakeImageProvider()
        val tool = SearchImagesTool(ImageSearchService(listOf(provider)))

        assertEquals("search_images", tool.name)
        assertEquals(RiskLevel.READ_ONLY, tool.riskLevel)
        assertTrue(PrivacyShield.isToolExposedInMode(tool, ExecutionMode.CHAT_READ_ONLY, false))
        assertTrue(PrivacyShield.isToolActionAllowedInChatReadOnly(tool, buildJsonObject { put("query", "夜鹭") }))
        assertTrue(PrivacyShield.isUntrustedSourceTool(tool.name))

        val missing = tool.execute(buildJsonObject { put("query", "   ") })
        assertFalse(missing.success)

        val ok = tool.execute(
            buildJsonObject {
                put("query", "夜鹭")
                put("limit", 99)
                put("source", "auto")
            }
        )
        assertTrue(ok.success)
        assertEquals(6, provider.lastRequest?.limit)
        assertTrue(ok.content.contains("![夜鹭 成鸟 湿地](https://upload.wikimedia.org/Night_Heron_(adult).jpg)"))
        assertTrue(ok.content.contains("960x640"))
        assertTrue(ok.content.contains("来源：bing"))
    }
}
