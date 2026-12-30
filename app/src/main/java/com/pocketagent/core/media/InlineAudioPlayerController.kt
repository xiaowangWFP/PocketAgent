package com.pocketagent.core.media

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class AudioPlaybackState(
    val activeSource: String? = null,
    val isPlaying: Boolean = false,
    val isPreparing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null
)

interface InlineAudioPlayerController {
    val state: StateFlow<AudioPlaybackState>
    fun togglePlayPause(source: String)
    fun seekTo(source: String, positionMs: Long)
    fun stop()
    fun release()
}

/**
 * Global singleton audio controller backed by native Android [MediaPlayer] (+0 MB dependencies).
 * Ensures at most one audio clip plays at any moment, keeping LazyColumn bubbles lightweight.
 */
class AndroidInlineAudioPlayerController(
    private val appContext: Context
) : InlineAudioPlayerController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(AudioPlaybackState())
    override val state: StateFlow<AudioPlaybackState> = _state.asStateFlow()

    private var player: MediaPlayer? = null
    private var progressJob: Job? = null
    private var currentSource: String? = null
    private var prepared = false

    override fun togglePlayPause(source: String) {
        val cleaned = source.trim()
        if (cleaned.isEmpty()) return

        val existing = player
        if (currentSource == cleaned && existing != null) {
            if (_state.value.isPreparing) return
            if (prepared) {
                runCatching {
                    if (existing.isPlaying) {
                        existing.pause()
                        stopProgressLoop()
                        _state.value = _state.value.copy(isPlaying = false, positionMs = existing.currentPosition.toLong())
                    } else {
                        existing.start()
                        _state.value = _state.value.copy(isPlaying = true, errorMessage = null)
                        startProgressLoop()
                    }
                }.onFailure { err ->
                    resetWithError(cleaned, err.message ?: "音频播放失败")
                }
                return
            }
        }

        startNewSource(cleaned)
    }

    override fun seekTo(source: String, positionMs: Long) {
        val cleaned = source.trim()
        val existing = player ?: return
        if (currentSource != cleaned || !prepared) return
        val clamped = positionMs.coerceIn(0L, _state.value.durationMs.coerceAtLeast(0L))
        runCatching {
            existing.seekTo(clamped.toInt())
            _state.value = _state.value.copy(positionMs = clamped)
        }
    }

    override fun stop() {
        stopProgressLoop()
        runCatching {
            player?.let { mp ->
                if (prepared && mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        }
        player = null
        prepared = false
        currentSource = null
        _state.value = AudioPlaybackState()
    }

    override fun release() {
        stop()
    }

    private fun startNewSource(source: String) {
        stop()
        val isRemote = ImageUrlSanitizer.isSafeRemoteImageUrl(source)
        val isSafeLocal = ImageUrlSanitizer.isSafeLocalImageSource(source)
        if (!isRemote && !isSafeLocal) {
            _state.value = AudioPlaybackState(
                activeSource = source,
                errorMessage = "不支持或受限的音频地址"
            )
            return
        }

        currentSource = source
        prepared = false
        _state.value = AudioPlaybackState(
            activeSource = source,
            isPreparing = true,
            errorMessage = null
        )

        val mp = MediaPlayer()
        player = mp
        runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            mp.setOnPreparedListener { readyPlayer ->
                if (player !== readyPlayer) return@setOnPreparedListener
                prepared = true
                val dur = readyPlayer.duration.toLong().coerceAtLeast(0L)
                runCatching { readyPlayer.start() }
                _state.value = AudioPlaybackState(
                    activeSource = source,
                    isPlaying = true,
                    isPreparing = false,
                    positionMs = 0L,
                    durationMs = dur,
                    errorMessage = null
                )
                startProgressLoop()
            }
            mp.setOnCompletionListener { completedPlayer ->
                if (player !== completedPlayer) return@setOnCompletionListener
                stopProgressLoop()
                _state.value = _state.value.copy(isPlaying = false, positionMs = 0L)
                runCatching { completedPlayer.seekTo(0) }
            }
            mp.setOnErrorListener { erroredPlayer, what, extra ->
                if (player === erroredPlayer) {
                    resetWithError(source, "无法播放音频（错误码 $what/$extra）")
                }
                true
            }

            when {
                isRemote -> mp.setDataSource(source)
                source.lowercase().startsWith("content://") -> mp.setDataSource(appContext, Uri.parse(source))
                else -> {
                    val file = resolveSafeLocalFile(source)
                        ?: throw IllegalStateException("本地音频文件不存在或路径受限")
                    mp.setDataSource(file.absolutePath)
                }
            }
            mp.prepareAsync()
        }.onFailure { err ->
            resetWithError(source, err.message ?: "音频加载失败")
        }
    }

    private fun startProgressLoop() {
        stopProgressLoop()
        progressJob = scope.launch {
            while (isActive) {
                val mp = player
                if (mp != null && prepared) {
                    val playing = runCatching { mp.isPlaying }.getOrDefault(false)
                    val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(_state.value.positionMs)
                    val dur = runCatching { mp.duration.toLong() }.getOrDefault(_state.value.durationMs)
                    _state.value = _state.value.copy(
                        isPlaying = playing,
                        positionMs = pos.coerceAtLeast(0L),
                        durationMs = dur.coerceAtLeast(0L)
                    )
                    if (!playing) break
                } else {
                    break
                }
                delay(250L)
            }
        }
    }

    private fun stopProgressLoop() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun resetWithError(source: String, msg: String) {
        stopProgressLoop()
        runCatching {
            player?.reset()
            player?.release()
        }
        player = null
        prepared = false
        currentSource = null
        _state.value = AudioPlaybackState(
            activeSource = source,
            isPlaying = false,
            isPreparing = false,
            errorMessage = msg
        )
    }

    private fun resolveSafeLocalFile(source: String): File? {
        val externalRoot = runCatching {
            Environment.getExternalStorageDirectory().absolutePath
        }.getOrDefault("/storage/emulated/0")
        val primaryPath = ImageUrlSanitizer.normalizeLocalFilePath(source, externalRoot) ?: return null
        val primaryFile = File(primaryPath)
        if (primaryFile.exists() && primaryFile.isFile && primaryFile.length() > 0L) {
            return primaryFile
        }
        if (primaryPath.contains('%')) {
            val decoded = runCatching {
                URLDecoder.decode(primaryPath, StandardCharsets.UTF_8.name())
            }.getOrNull()
            if (!decoded.isNullOrBlank() && ImageUrlSanitizer.isSafeLocalImageSource(decoded)) {
                val decodedFile = File(decoded)
                if (decodedFile.exists() && decodedFile.isFile && decodedFile.length() > 0L) {
                    return decodedFile
                }
            }
        }
        return null
    }
}
