package com.pocketagent.ui.chat

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

/**
 * Zero-dependency native Android TextToSpeech speaker for assistant messages and tool-triggered readout.
 */
class TtsSpeaker(private val appContext: Context) {

    private val _speakingId = MutableStateFlow<String?>(null)
    val speakingId: StateFlow<String?> = _speakingId.asStateFlow()

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready: Boolean = false

    @Volatile
    private var pendingSpeak: Pair<String, String>? = null

    fun speak(messageId: String, rawText: String) {
        val cleaned = stripMarkdownForSpeech(rawText)
        if (cleaned.isEmpty()) return

        if (tts == null) {
            pendingSpeak = messageId to cleaned
            _speakingId.value = messageId
            runCatching {
                tts = TextToSpeech(appContext) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        val engine = tts
                        if (engine != null) {
                            val zhRes = engine.setLanguage(Locale.CHINA)
                            if (zhRes == TextToSpeech.LANG_MISSING_DATA || zhRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                                engine.language = Locale.getDefault()
                            }
                            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {
                                    _speakingId.value = utteranceId
                                }

                                override fun onDone(utteranceId: String?) {
                                    if (_speakingId.value == utteranceId) _speakingId.value = null
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    if (_speakingId.value == utteranceId) _speakingId.value = null
                                }
                            })
                            ready = true
                            val pending = pendingSpeak
                            pendingSpeak = null
                            if (pending != null) {
                                enqueueSpeech(engine, pending.first, pending.second)
                            }
                        }
                    } else {
                        _speakingId.value = null
                        pendingSpeak = null
                    }
                }
            }.onFailure {
                _speakingId.value = null
                pendingSpeak = null
            }
            return
        }

        if (!ready) {
            pendingSpeak = messageId to cleaned
            _speakingId.value = messageId
            return
        }
        val engine = tts ?: return
        enqueueSpeech(engine, messageId, cleaned)
    }

    fun toggle(messageId: String, rawText: String) {
        if (_speakingId.value == messageId) {
            stop()
        } else {
            speak(messageId, rawText)
        }
    }

    fun stop() {
        pendingSpeak = null
        _speakingId.value = null
        runCatching { tts?.stop() }
    }

    fun speakStandalone(rawText: String) {
        speak("tts_${UUID.randomUUID().toString().take(6)}", rawText)
    }

    private fun enqueueSpeech(engine: TextToSpeech, id: String, text: String) {
        _speakingId.value = id
        runCatching {
            engine.speak(text.take(3_500), TextToSpeech.QUEUE_FLUSH, null, id)
        }.onFailure {
            _speakingId.value = null
        }
    }

    companion object {
        fun stripMarkdownForSpeech(raw: String): String =
            raw.replace(Regex("```[\\s\\S]*?```"), "（代码块略）")
                .replace(
                    Regex("\\[!\\[([^]]*)]\\((?:<[^>]+>|[^()\\n]*(?:\\([^()\\n]*\\)[^()\\n]*)*)\\)]\\((?:<[^>]+>|[^()\\n]*(?:\\([^()\\n]*\\)[^()\\n]*)*)\\)"),
                    "$1"
                )
                .replace(Regex("!\\[([^]]*)]\\((?:<[^>]+>|[^()\\n]*(?:\\([^()\\n]*\\)[^()\\n]*)*)\\)"), "")
                .replace(Regex("`([^`]+)`"), "$1")
                .replace(Regex("\\[([^]]+)]\\([^)]+\\)"), "$1")
                .replace(Regex("^[#>\\-*+]+\\s*", RegexOption.MULTILINE), "")
                .replace(Regex("[*_~]+"), "")
                .replace(Regex("\\n{2,}"), "。")
                .replace(Regex("\\s+"), " ")
                .trim()
    }
}
