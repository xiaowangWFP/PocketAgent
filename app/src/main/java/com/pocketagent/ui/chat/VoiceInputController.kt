package com.pocketagent.ui.chat

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Pure-JVM policy helpers for native voice input (unit-testable without Robolectric).
 * Uses canonical Android SpeechRecognizer error code integers.
 */
object VoiceInputPolicy {
    const val ERROR_NETWORK_TIMEOUT = 1
    const val ERROR_NETWORK = 2
    const val ERROR_AUDIO = 3
    const val ERROR_SERVER = 4
    const val ERROR_CLIENT = 5
    const val ERROR_SPEECH_TIMEOUT = 6
    const val ERROR_NO_MATCH = 7
    const val ERROR_RECOGNIZER_BUSY = 8
    const val ERROR_INSUFFICIENT_PERMISSIONS = 9
    const val ERROR_TOO_MANY_REQUESTS = 10
    const val ERROR_SERVER_DISCONNECTED = 11
    const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
    const val ERROR_LANGUAGE_UNAVAILABLE = 13
    const val ERROR_CANNOT_CHECK_SUPPORT = 14

    private val FALLBACK_ERROR_CODES = setOf(
        ERROR_AUDIO,
        ERROR_SERVER,
        ERROR_CLIENT,
        ERROR_RECOGNIZER_BUSY,
        ERROR_INSUFFICIENT_PERMISSIONS,
        ERROR_TOO_MANY_REQUESTS,
        ERROR_SERVER_DISCONNECTED,
        ERROR_LANGUAGE_NOT_SUPPORTED,
        ERROR_LANGUAGE_UNAVAILABLE,
        ERROR_CANNOT_CHECK_SUPPORT
    )

    private val COMMIT_PARTIAL_ERROR_CODES = setOf(
        ERROR_NO_MATCH,
        ERROR_SPEECH_TIMEOUT,
        ERROR_CLIENT,
        ERROR_SERVER_DISCONNECTED
    )

    fun extractBestTranscript(primary: List<String>?, unstable: List<String>? = null): String? {
        primary?.firstOrNull { it.isNotBlank() }?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        unstable?.firstOrNull { it.isNotBlank() }?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return null
    }

    fun mergeInputText(existing: String, spoken: String): String {
        val cleaned = spoken.trim()
        if (cleaned.isEmpty()) return existing
        if (existing.isBlank()) return cleaned
        val lastChar = existing.last()
        val firstChar = cleaned.first()
        val needsSpace = !lastChar.isWhitespace() &&
            !isCjk(lastChar) &&
            !isCjk(firstChar)
        return if (needsSpace) "$existing $cleaned" else "$existing$cleaned"
    }

    private fun isCjk(ch: Char): Boolean =
        ch in '\u4E00'..'\u9FFF' ||
            ch in '\u3400'..'\u4DBF' ||
            ch in '\u3000'..'\u303F' ||
            ch in '\uFF00'..'\uFFEF'

    fun shouldFallbackToActivity(errorCode: Int): Boolean =
        errorCode in FALLBACK_ERROR_CODES

    fun shouldCommitPartialOnError(errorCode: Int): Boolean =
        errorCode in COMMIT_PARTIAL_ERROR_CODES

    fun formatErrorMessage(errorCode: Int): String = when (errorCode) {
        ERROR_NETWORK_TIMEOUT -> "语音识别网络超时，请检查网络后重试"
        ERROR_NETWORK -> "语音识别网络异常，请检查网络后重试"
        ERROR_AUDIO -> "录音异常，请确认麦克风未被占用"
        ERROR_SERVER -> "系统语音识别服务异常"
        ERROR_CLIENT -> "语音识别客户端异常，请重试"
        ERROR_SPEECH_TIMEOUT -> "未检测到说话"
        ERROR_NO_MATCH -> "未识别到语音内容"
        ERROR_RECOGNIZER_BUSY -> "语音服务繁忙，请稍后再试"
        ERROR_INSUFFICIENT_PERMISSIONS -> "缺少录音权限或系统语音服务未授权"
        ERROR_TOO_MANY_REQUESTS -> "语音请求过于频繁，请稍后再试"
        ERROR_SERVER_DISCONNECTED -> "系统语音识别服务已断开，请重试"
        ERROR_LANGUAGE_NOT_SUPPORTED -> "系统语音引擎不支持当前语言"
        ERROR_LANGUAGE_UNAVAILABLE -> "当前语言语音包未就绪"
        ERROR_CANNOT_CHECK_SUPPORT -> "无法检查系统语音识别支持状态"
        else -> "语音识别失败（code=$errorCode）"
    }
}

/**
 * Zero-bloat native voice input wrapper over Android SpeechRecognizer.
 * Handles Main-Looper execution, live partial transcripts, OEM service hang watchdogs,
 * clean destroy/recreate after errors, and automatic ACTION_RECOGNIZE_SPEECH fallback.
 */
class VoiceInputController(
    private val context: Context,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onFallbackLaunchIntent: (Intent) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var hasReceivedReadyOrSpeech = false
    private var lastPartialTranscript = ""
    private var stopRequested = false
    private var fallbackAttemptedInTurn = false
    private var needsRecreate = false

    private val startupWatchdogRunnable = Runnable {
        if (!_isListening.value || stopRequested || hasReceivedReadyOrSpeech || lastPartialTranscript.isNotBlank()) {
            return@Runnable
        }
        destroyRecognizerOnly()
        _isListening.value = false
        _partialText.value = ""
        launchFallbackActivity(originMessage = "系统语音服务无响应")
    }

    private val stopFinalizeRunnable = Runnable {
        if (!_isListening.value && lastPartialTranscript.isBlank()) return@Runnable
        val committed = lastPartialTranscript
        resetTurnState(clearWatchdogs = true)
        destroyRecognizerOnly()
        if (committed.isNotBlank()) {
            onResult(committed)
        } else {
            onError("未识别到语音内容")
        }
    }

    fun createRecognizerIntent(forActivityFallback: Boolean): Intent {
        val langTag = resolveLanguageTag()
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (forActivityFallback) {
                putExtra(RecognizerIntent.EXTRA_PROMPT, "请说话…")
            } else {
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
        }
    }

    fun createFallbackIntent(): Intent = createRecognizerIntent(forActivityFallback = true)

    fun startListening() {
        runOnMain {
            cancelWatchdogs()
            lastPartialTranscript = ""
            _partialText.value = ""
            hasReceivedReadyOrSpeech = false
            stopRequested = false
            fallbackAttemptedInTurn = false

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                launchFallbackActivity(originMessage = "当前设备未检测到应用内语音识别服务")
                return@runOnMain
            }

            if (needsRecreate) {
                destroyRecognizerOnly()
            }

            val sr = recognizer ?: runCatching {
                SpeechRecognizer.createSpeechRecognizer(context).also { instance ->
                    instance.setRecognitionListener(listener)
                }
            }.getOrElse {
                launchFallbackActivity(originMessage = "无法初始化应用内语音识别")
                return@runOnMain
            }
            recognizer = sr

            val intent = createRecognizerIntent(forActivityFallback = false)
            runCatching {
                _isListening.value = true
                sr.startListening(intent)
                mainHandler.postDelayed(startupWatchdogRunnable, STARTUP_WATCHDOG_MS)
            }.onFailure { err ->
                destroyRecognizerOnly()
                _isListening.value = false
                launchFallbackActivity(originMessage = "启动语音识别失败：${err.message}")
            }
        }
    }

    fun stopListening() {
        runOnMain {
            mainHandler.removeCallbacks(startupWatchdogRunnable)
            if (!_isListening.value) return@runOnMain
            stopRequested = true
            runCatching { recognizer?.stopListening() }
            mainHandler.removeCallbacks(stopFinalizeRunnable)
            mainHandler.postDelayed(stopFinalizeRunnable, STOP_FINALIZE_MS)
        }
    }

    fun destroy() {
        runOnMain {
            resetTurnState(clearWatchdogs = true)
            destroyRecognizerOnly()
        }
    }

    private fun launchFallbackActivity(originError: Int? = null, originMessage: String? = null) {
        if (fallbackAttemptedInTurn) {
            onError(originMessage ?: originError?.let(VoiceInputPolicy::formatErrorMessage) ?: "语音识别不可用")
            return
        }
        fallbackAttemptedInTurn = true
        val fallbackIntent = createFallbackIntent()
        val canResolve = runCatching {
            fallbackIntent.resolveActivity(context.packageManager) != null
        }.getOrDefault(false)
        if (!canResolve) {
            val detail = originMessage ?: originError?.let(VoiceInputPolicy::formatErrorMessage)
            onError(
                if (!detail.isNullOrBlank()) "$detail（且未找到系统语音弹窗）"
                else "当前设备未找到可用的系统语音识别界面"
            )
            return
        }
        runCatching {
            onFallbackLaunchIntent(fallbackIntent)
        }.onFailure {
            val detail = originMessage ?: originError?.let(VoiceInputPolicy::formatErrorMessage)
            onError(detail ?: "无法调起系统语音识别界面")
        }
    }

    private fun destroyRecognizerOnly() {
        val sr = recognizer
        recognizer = null
        needsRecreate = false
        if (sr != null) {
            runCatching { sr.cancel() }
            runCatching { sr.destroy() }
        }
    }

    private fun resetTurnState(clearWatchdogs: Boolean) {
        if (clearWatchdogs) cancelWatchdogs()
        _isListening.value = false
        _partialText.value = ""
        lastPartialTranscript = ""
        hasReceivedReadyOrSpeech = false
        stopRequested = false
    }

    private fun cancelWatchdogs() {
        mainHandler.removeCallbacks(startupWatchdogRunnable)
        mainHandler.removeCallbacks(stopFinalizeRunnable)
    }

    private fun resolveLanguageTag(): String {
        val tag = Locale.getDefault().toLanguageTag()
        return if (tag.startsWith("zh", ignoreCase = true) || tag.startsWith("en", ignoreCase = true)) {
            tag
        } else {
            "zh-CN"
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            hasReceivedReadyOrSpeech = true
            mainHandler.removeCallbacks(startupWatchdogRunnable)
            _isListening.value = true
        }

        override fun onBeginningOfSpeech() {
            hasReceivedReadyOrSpeech = true
            mainHandler.removeCallbacks(startupWatchdogRunnable)
            _isListening.value = true
        }

        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            mainHandler.removeCallbacks(startupWatchdogRunnable)
            if (_isListening.value) {
                mainHandler.removeCallbacks(stopFinalizeRunnable)
                mainHandler.postDelayed(stopFinalizeRunnable, STOP_FINALIZE_MS)
            }
        }

        override fun onError(error: Int) {
            cancelWatchdogs()
            val capturedPartial = lastPartialTranscript
            val wasStopped = stopRequested
            resetTurnState(clearWatchdogs = false)
            needsRecreate = true
            destroyRecognizerOnly()

            if (capturedPartial.isNotBlank() &&
                (wasStopped || VoiceInputPolicy.shouldCommitPartialOnError(error))
            ) {
                onResult(capturedPartial)
                return
            }
            if (!fallbackAttemptedInTurn && !wasStopped && VoiceInputPolicy.shouldFallbackToActivity(error)) {
                launchFallbackActivity(originError = error)
                return
            }
            onError(VoiceInputPolicy.formatErrorMessage(error))
        }

        override fun onResults(results: Bundle?) {
            cancelWatchdogs()
            val capturedPartial = lastPartialTranscript
            resetTurnState(clearWatchdogs = false)
            val finalText = VoiceInputPolicy.extractBestTranscript(
                primary = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION),
                unstable = results?.getStringArrayList(EXTRA_UNSTABLE_TEXT)
            ) ?: capturedPartial.takeIf { it.isNotBlank() }

            if (!finalText.isNullOrEmpty()) {
                onResult(finalText)
            } else {
                onError("未识别到语音内容")
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            hasReceivedReadyOrSpeech = true
            mainHandler.removeCallbacks(startupWatchdogRunnable)
            val partial = VoiceInputPolicy.extractBestTranscript(
                primary = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION),
                unstable = partialResults?.getStringArrayList(EXTRA_UNSTABLE_TEXT)
            )
            if (!partial.isNullOrEmpty()) {
                lastPartialTranscript = partial
                _partialText.value = partial
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        private const val EXTRA_UNSTABLE_TEXT = "android.speech.extra.UNSTABLE_TEXT"
        private const val STARTUP_WATCHDOG_MS = 2_500L
        private const val STOP_FINALIZE_MS = 1_500L
    }
}
