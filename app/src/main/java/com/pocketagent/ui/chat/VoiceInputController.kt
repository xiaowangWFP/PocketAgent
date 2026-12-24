package com.pocketagent.ui.chat

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Zero-bloat native voice input wrapper over Android SpeechRecognizer.
 * Falls back cleanly to launching ACTION_RECOGNIZE_SPEECH activity when no in-app recognizer service exists.
 */
class VoiceInputController(
    private val context: Context,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onFallbackLaunchIntent: (Intent) -> Unit
) {
    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private var recognizer: SpeechRecognizer? = null

    fun createFallbackIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
        putExtra(RecognizerIntent.EXTRA_PROMPT, "请说话…")
    }

    fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            runCatching { onFallbackLaunchIntent(createFallbackIntent()) }
                .onFailure { onError("当前设备未安装系统语音识别服务") }
            return
        }

        val sr = recognizer ?: runCatching {
            SpeechRecognizer.createSpeechRecognizer(context).also { instance ->
                instance.setRecognitionListener(listener)
            }
        }.getOrElse {
            onFallbackLaunchIntent(createFallbackIntent())
            return
        }
        recognizer = sr

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching {
            _isListening.value = true
            sr.startListening(intent)
        }.onFailure {
            _isListening.value = false
            onError("启动语音识别失败：${it.message}")
        }
    }

    fun stopListening() {
        _isListening.value = false
        runCatching { recognizer?.stopListening() }
    }

    fun destroy() {
        _isListening.value = false
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _isListening.value = true
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            _isListening.value = false
        }

        override fun onError(error: Int) {
            _isListening.value = false
            val msg = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "录音异常"
                SpeechRecognizer.ERROR_NO_MATCH -> "未识别到语音内容"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未检测到说话"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "缺少录音权限"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别网络异常"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音服务繁忙，请稍后再试"
                else -> "语音识别失败（code=$error）"
            }
            onError(msg)
        }

        override fun onResults(results: Bundle?) {
            _isListening.value = false
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
            if (!text.isNullOrEmpty()) {
                onResult(text)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
