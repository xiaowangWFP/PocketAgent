package com.pocketagent.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInputPolicyTest {

    @Test
    fun extractBestTranscript_prefersPrimaryThenUnstableAndSkipsBlank() {
        assertEquals("你好世界", VoiceInputPolicy.extractBestTranscript(listOf("  ", "你好世界"), listOf("草稿")))
        assertEquals("草稿内容", VoiceInputPolicy.extractBestTranscript(emptyList(), listOf("  草稿内容  ")))
        assertEquals("草稿内容", VoiceInputPolicy.extractBestTranscript(null, listOf("", "草稿内容")))
        assertNull(VoiceInputPolicy.extractBestTranscript(listOf("", "   "), listOf("")))
        assertNull(VoiceInputPolicy.extractBestTranscript(null, null))
    }

    @Test
    fun mergeInputText_handlesEmptyCjkAsciiAndTrailingSpace() {
        assertEquals("今天天气", VoiceInputPolicy.mergeInputText("", "今天天气"))
        assertEquals("帮我查一下今天天气", VoiceInputPolicy.mergeInputText("帮我查一下", "今天天气"))
        assertEquals("hello world", VoiceInputPolicy.mergeInputText("hello", "world"))
        assertEquals("hello world", VoiceInputPolicy.mergeInputText("hello ", "world"))
        assertEquals("查一下weather", VoiceInputPolicy.mergeInputText("查一下", "weather"))
        assertEquals("现有文字", VoiceInputPolicy.mergeInputText("现有文字", "   "))
    }

    @Test
    fun shouldFallbackToActivity_matchesServiceAndBindingErrorsOnly() {
        listOf(
            VoiceInputPolicy.ERROR_AUDIO,
            VoiceInputPolicy.ERROR_SERVER,
            VoiceInputPolicy.ERROR_CLIENT,
            VoiceInputPolicy.ERROR_RECOGNIZER_BUSY,
            VoiceInputPolicy.ERROR_INSUFFICIENT_PERMISSIONS,
            VoiceInputPolicy.ERROR_TOO_MANY_REQUESTS,
            VoiceInputPolicy.ERROR_SERVER_DISCONNECTED,
            VoiceInputPolicy.ERROR_LANGUAGE_NOT_SUPPORTED,
            VoiceInputPolicy.ERROR_LANGUAGE_UNAVAILABLE,
            VoiceInputPolicy.ERROR_CANNOT_CHECK_SUPPORT
        ).forEach { code ->
            assertTrue("Expected fallback for code=$code", VoiceInputPolicy.shouldFallbackToActivity(code))
        }

        listOf(
            VoiceInputPolicy.ERROR_NO_MATCH,
            VoiceInputPolicy.ERROR_SPEECH_TIMEOUT,
            VoiceInputPolicy.ERROR_NETWORK,
            VoiceInputPolicy.ERROR_NETWORK_TIMEOUT
        ).forEach { code ->
            assertFalse("Did not expect fallback for code=$code", VoiceInputPolicy.shouldFallbackToActivity(code))
        }
    }

    @Test
    fun shouldCommitPartialOnError_andFormatErrorMessage_coverAllCodes() {
        assertTrue(VoiceInputPolicy.shouldCommitPartialOnError(VoiceInputPolicy.ERROR_NO_MATCH))
        assertTrue(VoiceInputPolicy.shouldCommitPartialOnError(VoiceInputPolicy.ERROR_SPEECH_TIMEOUT))
        assertTrue(VoiceInputPolicy.shouldCommitPartialOnError(VoiceInputPolicy.ERROR_CLIENT))
        assertTrue(VoiceInputPolicy.shouldCommitPartialOnError(VoiceInputPolicy.ERROR_SERVER_DISCONNECTED))
        assertFalse(VoiceInputPolicy.shouldCommitPartialOnError(VoiceInputPolicy.ERROR_AUDIO))

        for (code in 1..14) {
            val msg = VoiceInputPolicy.formatErrorMessage(code)
            assertTrue("Empty message for code=$code", msg.isNotBlank())
            assertFalse("Expected specific message for code=$code, got $msg", msg.contains("code="))
        }
        assertTrue(VoiceInputPolicy.formatErrorMessage(99).contains("code=99"))
    }
}
