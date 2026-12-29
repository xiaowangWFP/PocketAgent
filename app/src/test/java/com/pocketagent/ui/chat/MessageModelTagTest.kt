package com.pocketagent.ui.chat

import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.displayModelName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageModelTagTest {

    @Test
    fun formatMessageModelTag_formatsAllKnownAndFallbackEfforts() {
        assertEquals(
            "使用了 gpt-5 模型，思考强度 Off",
            formatMessageModelTag("gpt-5", "none")
        )
        assertEquals(
            "使用了 gpt-5 模型，思考强度 Low",
            formatMessageModelTag("gpt-5", "low")
        )
        assertEquals(
            "使用了 gpt-5 模型，思考强度 Medium",
            formatMessageModelTag("gpt-5", "medium")
        )
        assertEquals(
            "使用了 gpt-5 模型，思考强度 High",
            formatMessageModelTag("gpt-5", "high")
        )
        assertEquals(
            "使用了 gpt-5 模型，思考强度 Extra High",
            formatMessageModelTag("gpt-5", "xhigh")
        )
        assertEquals(
            "使用了 deepseek-chat 模型，思考强度 Off",
            formatMessageModelTag("deepseek-chat", null)
        )
        assertEquals(
            "使用了 custom-model 模型，思考强度 minimal",
            formatMessageModelTag("custom-model", "minimal")
        )
        assertNull(formatMessageModelTag(null, "high"))
        assertNull(formatMessageModelTag("   ", "high"))
    }

    @Test
    fun displayModelName_prefersModelIdForOnlineAndNameForLocal() {
        val online = ModelProfile(
            id = "o1",
            name = "OpenAI",
            type = ProviderType.OPENAI_COMPATIBLE,
            modelId = "gpt-5"
        )
        assertEquals("gpt-5", online.displayModelName())

        val onlineFallback = online.copy(modelId = "")
        assertEquals("OpenAI", onlineFallback.displayModelName())

        val local = ModelProfile(
            id = "l1",
            name = "Gemma 端侧",
            type = ProviderType.LOCAL_ON_DEVICE,
            modelId = "gemma-2b"
        )
        assertEquals("Gemma 端侧", local.displayModelName())

        val localFallback = local.copy(name = "")
        assertEquals("gemma-2b", localFallback.displayModelName())
    }
}
