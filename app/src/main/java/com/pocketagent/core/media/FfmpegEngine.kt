package com.pocketagent.core.media

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong

data class FfmpegExecResult(
    val returnCode: Int,
    val success: Boolean,
    val output: String,
    val durationMs: Long,
    val timedOut: Boolean = false
)

interface FfmpegEngine {
    suspend fun executeFfmpeg(
        args: List<String>,
        timeoutSec: Int,
        onProgress: (suspend (String) -> Unit)? = null
    ): FfmpegExecResult

    suspend fun executeFfprobe(
        args: List<String>,
        timeoutSec: Int
    ): FfmpegExecResult

    fun isAvailable(): Boolean = true
}

data class FfmpegIoAnalysis(
    val normalizedArgs: List<String>,
    val inputPaths: List<String>,
    val outputPaths: List<String>,
    val isReadOnly: Boolean
)

/**
 * Pure JVM helper for safe FFmpeg/FFprobe argument tokenization, shell-metacharacter rejection,
 * I/O path extraction/normalization, duration parsing, and progress hint formatting.
 */
object FfmpegCommandHelper {

    private val WINDOWS_ABS_REGEX = Regex("^[a-zA-Z]:[/\\\\]")
    private val LEADING_FFMPEG_REGEX = Regex("^\\s*(?:ffmpeg|ffprobe)(?:\\s|$)", RegexOption.IGNORE_CASE)
    private val DURATION_LINE_REGEX = Regex("Duration:\\s*(\\d{2}):(\\d{2}):(\\d{2}(?:\\.\\d+)?)")
    private val NUMERIC_SEC_REGEX = Regex("^\\s*(\\d+(?:\\.\\d+)?)\\s*$")

    private val INFO_ONLY_FLAGS = setOf(
        "-version", "-buildconf", "-formats", "-muxers", "-demuxers",
        "-devices", "-codecs", "-decoders", "-encoders", "-bsfs",
        "-protocols", "-filters", "-pix_fmts", "-layouts", "-sample_fmts",
        "-colors", "-h", "-help", "--help", "-L"
    )

    private val FFMPEG_OPTIONS_WITH_VALUE = setOf(
        "-f", "-c", "-codec", "-vcodec", "-acodec", "-scodec",
        "-b", "-q", "-qscale", "-r", "-s", "-aspect",
        "-vf", "-af", "-filter_complex", "-lavfi", "-filter",
        "-map", "-ss", "-t", "-to", "-sseof", "-itsoffset",
        "-ar", "-ac", "-ab", "-crf", "-preset", "-tune", "-pix_fmt",
        "-movflags", "-profile", "-level", "-threads", "-v", "-loglevel",
        "-metadata", "-disposition", "-frames", "-vframes", "-aframes", "-dframes",
        "-fs", "-maxrate", "-minrate", "-bufsize", "-g", "-bf", "-pass", "-passlogfile",
        "-tag", "-bsf", "-stream_loop", "-loop", "-hwaccel",
        "-color_primaries", "-color_trc", "-colorspace", "-sample_fmt",
        "-channel_layout", "-strict", "-vsync", "-async", "-fps_mode",
        "-filter_script", "-map_metadata", "-map_chapters",
        "-avoid_negative_ts", "-fflags", "-analyzeduration", "-probesize",
        "-start_number", "-segment_time", "-segment_format", "-hls_time",
        "-hls_list_size", "-x264-params", "-x265-params", "-compression_level",
        "-quality", "-max_muxing_queue_size", "-metadata:s:a", "-metadata:s:v"
    )

    private val FFPROBE_OPTIONS_WITH_VALUE = setOf(
        "-v", "-loglevel", "-print_format", "-of", "-show_entries",
        "-select_streams", "-read_intervals", "-unit", "-prefix",
        "-analyzeduration", "-probesize", "-f", "-i"
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun looksLikeFfmpegShellCommand(command: String): Boolean =
        LEADING_FFMPEG_REGEX.containsMatchIn(command.trim())

    fun tokenizeArgs(raw: String): Result<List<String>> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("参数 arguments 不能为空"))
        }
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inSingleQuote = false
        var inDoubleQuote = false
        var tokenStarted = false
        var i = 0

        while (i < trimmed.length) {
            val ch = trimmed[i]
            when {
                inSingleQuote -> {
                    if (ch == '\'') {
                        inSingleQuote = false
                    } else {
                        current.append(ch)
                    }
                    tokenStarted = true
                }
                inDoubleQuote -> {
                    if (ch == '\\' && i + 1 < trimmed.length) {
                        val next = trimmed[i + 1]
                        if (next == '"' || next == '\\' || next == '$' || next == '`') {
                            current.append(next)
                            i++
                        } else {
                            current.append(ch)
                        }
                    } else if (ch == '"') {
                        inDoubleQuote = false
                    } else {
                        current.append(ch)
                    }
                    tokenStarted = true
                }
                else -> {
                    when {
                        ch == '\\' && i + 1 < trimmed.length -> {
                            current.append(trimmed[i + 1])
                            i++
                            tokenStarted = true
                        }
                        ch == '\'' -> {
                            inSingleQuote = true
                            tokenStarted = true
                        }
                        ch == '"' -> {
                            inDoubleQuote = true
                            tokenStarted = true
                        }
                        ch.isWhitespace() -> {
                            if (tokenStarted) {
                                tokens += current.toString()
                                current.clear()
                                tokenStarted = false
                            }
                        }
                        ch == ';' || ch == '|' || ch == '`' || ch == '>' || ch == '<' || ch == '&' -> {
                            return Result.failure(
                                SecurityException("安全拦截：FFmpeg 参数中禁止包含 Shell 控制符 '$ch'，请直接传递单条 ffmpeg/ffprobe 参数。")
                            )
                        }
                        ch == '$' && i + 1 < trimmed.length && trimmed[i + 1] == '(' -> {
                            return Result.failure(
                                SecurityException("安全拦截：FFmpeg 参数中禁止包含命令替换 '$()'。")
                            )
                        }
                        else -> {
                            current.append(ch)
                            tokenStarted = true
                        }
                    }
                }
            }
            i++
        }

        if (inSingleQuote || inDoubleQuote) {
            return Result.failure(IllegalArgumentException("参数中存在未闭合的引号"))
        }
        if (tokenStarted) {
            tokens += current.toString()
        }

        if (tokens.isNotEmpty() && (tokens[0].equals("ffmpeg", ignoreCase = true) || tokens[0].equals("ffprobe", ignoreCase = true))) {
            tokens.removeAt(0)
        }
        if (tokens.isEmpty()) {
            return Result.failure(IllegalArgumentException("缺少有效的 ffmpeg/ffprobe 参数"))
        }
        return Result.success(tokens)
    }

    fun analyzeAndNormalize(
        mode: String,
        rawArgs: List<String>,
        defaultOutputDir: String,
        expandShortcut: (String) -> String = { it }
    ): FfmpegIoAnalysis {
        val normMode = mode.trim().lowercase()
        val inputs = mutableListOf<String>()
        val outputs = mutableListOf<String>()
        val normalized = rawArgs.toMutableList()
        val cleanDefaultOut = defaultOutputDir.replace('\\', '/').trimEnd('/')

        if (normMode == "ffprobe") {
            var i = 0
            while (i < normalized.size) {
                val tok = normalized[i]
                if (tok == "-i" && i + 1 < normalized.size) {
                    val rawPath = normalized[i + 1]
                    if (!isNonFileTarget(rawPath)) {
                        val expanded = expandShortcut(rawPath)
                        normalized[i + 1] = expanded
                        inputs += expanded
                    }
                    i += 2
                } else if (tok in FFPROBE_OPTIONS_WITH_VALUE || isColonOption(tok, FFPROBE_OPTIONS_WITH_VALUE)) {
                    i += 2
                } else if (tok.startsWith("-")) {
                    i++
                } else {
                    if (!isNonFileTarget(tok)) {
                        val expanded = expandShortcut(tok)
                        normalized[i] = expanded
                        inputs += expanded
                    }
                    i++
                }
            }
            return FfmpegIoAnalysis(
                normalizedArgs = normalized,
                inputPaths = inputs,
                outputPaths = emptyList(),
                isReadOnly = true
            )
        }

        var hasInfoOnlyFlag = false
        var i = 0
        while (i < normalized.size) {
            val tok = normalized[i]
            when {
                tok in INFO_ONLY_FLAGS -> {
                    hasInfoOnlyFlag = true
                    i++
                }
                tok == "-i" && i + 1 < normalized.size -> {
                    val rawPath = normalized[i + 1]
                    if (!isNonFileTarget(rawPath)) {
                        val expanded = expandShortcut(rawPath)
                        normalized[i + 1] = expanded
                        inputs += expanded
                    }
                    i += 2
                }
                tok in FFMPEG_OPTIONS_WITH_VALUE || isColonOption(tok, FFMPEG_OPTIONS_WITH_VALUE) -> {
                    i += 2
                }
                tok.startsWith("-") -> i++
                else -> {
                    if (!isNonFileTarget(tok)) {
                        val expanded = if (isAbsolutePath(tok)) {
                            tok
                        } else if (hasShortcutPrefix(tok)) {
                            expandShortcut(tok)
                        } else {
                            "$cleanDefaultOut/${tok.trimStart('/', '\\')}"
                        }
                        normalized[i] = expanded
                        outputs += expanded
                    }
                    i++
                }
            }
        }

        val isReadOnly = hasInfoOnlyFlag || outputs.isEmpty()
        return FfmpegIoAnalysis(
            normalizedArgs = normalized,
            inputPaths = inputs,
            outputPaths = outputs,
            isReadOnly = isReadOnly
        )
    }

    fun parseDurationMsFromFfprobe(output: String): Long? {
        val trimmed = output.trim()
        if (trimmed.isEmpty()) return null
        NUMERIC_SEC_REGEX.matchEntire(trimmed)?.let { m ->
            val sec = m.groupValues[1].toDoubleOrNull()
            if (sec != null && sec > 0.0) return (sec * 1_000.0).roundToLong()
        }
        runCatching {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            val formatDur = obj["format"]?.let { it as? kotlinx.serialization.json.JsonObject }
                ?.get("duration")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
            if (formatDur != null && formatDur > 0.0) return (formatDur * 1_000.0).roundToLong()
        }
        DURATION_LINE_REGEX.find(trimmed)?.let { m ->
            val h = m.groupValues[1].toLongOrNull() ?: 0L
            val min = m.groupValues[2].toLongOrNull() ?: 0L
            val sec = m.groupValues[3].toDoubleOrNull() ?: 0.0
            val ms = ((h * 3600L + min * 60L) * 1000.0 + sec * 1000.0).roundToLong()
            if (ms > 0L) return ms
        }
        return null
    }

    fun formatProgressHint(
        processedMs: Long,
        totalDurationMs: Long?,
        speed: Double?
    ): String {
        val safeProcessed = processedMs.coerceAtLeast(0L)
        val speedPart = if (speed != null && speed > 0.05) {
            String.format(Locale.US, " · %.1fx", speed)
        } else ""
        return if (totalDurationMs != null && totalDurationMs > 0L) {
            val pct = ((safeProcessed.toDouble() / totalDurationMs.toDouble()) * 100.0)
                .toInt()
                .coerceIn(0, 99)
            "正在处理音视频 · $pct% (${formatClock(safeProcessed)}/${formatClock(totalDurationMs)}$speedPart)…"
        } else {
            "正在处理音视频 · 已处理 ${formatClock(safeProcessed)}$speedPart…"
        }
    }

    private fun formatClock(ms: Long): String {
        val totalSec = (ms / 1_000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    private fun isColonOption(tok: String, baseSet: Set<String>): Boolean {
        val idx = tok.indexOf(':')
        return idx > 1 && tok.substring(0, idx) in baseSet
    }

    private fun isAbsolutePath(path: String): Boolean =
        path.startsWith("/") || WINDOWS_ABS_REGEX.containsMatchIn(path)

    private fun hasShortcutPrefix(path: String): Boolean {
        val lower = path.lowercase()
        return lower.startsWith("/sdcard/") ||
            lower.startsWith("~/") ||
            lower.startsWith("sandbox/")
    }

    private fun isNonFileTarget(raw: String): Boolean {
        val lower = raw.trim().lowercase()
        return lower == "-" ||
            lower == "/dev/null" ||
            lower == "nul" ||
            lower.startsWith("pipe:") ||
            lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("rtmp://") ||
            lower.startsWith("rtsp://")
    }
}

/**
 * Android implementation backed by the bundled 16KB-aligned FFmpegKit library.
 */
class FfmpegKitEngine : FfmpegEngine {

    override suspend fun executeFfmpeg(
        args: List<String>,
        timeoutSec: Int,
        onProgress: (suspend (String) -> Unit)?
    ): FfmpegExecResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val deferred = CompletableDeferred<FfmpegExecResult>()
        val lastProgressAt = AtomicLong(0L)
        val sessionIdRef = AtomicLong(0L)
        val totalDurationRef = AtomicLong(0L)

        // Probe single input duration quickly for percentage progress
        val singleInput = extractSingleInputPath(args)
        if (onProgress != null && singleInput != null) {
            runCatching {
                val probe = executeFfprobe(
                    listOf("-v", "error", "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1", singleInput),
                    timeoutSec = 5
                )
                if (probe.success) {
                    FfmpegCommandHelper.parseDurationMsFromFfprobe(probe.output)?.let { dur ->
                        totalDurationRef.set(dur)
                    }
                }
            }
        }

        val session = FFmpegKit.executeWithArgumentsAsync(
            args.toTypedArray(),
            { completedSession ->
                val rcObj = completedSession.returnCode
                val rc = rcObj?.value ?: -1
                val success = ReturnCode.isSuccess(rcObj)
                val rawOut = completedSession.allLogsAsString.orEmpty().trim()
                val tail = if (rawOut.length > MAX_LOG_CHARS) {
                    "...(已截断前 ${rawOut.length - MAX_LOG_CHARS} 字符)\n" + rawOut.takeLast(MAX_LOG_CHARS)
                } else {
                    rawOut
                }
                deferred.complete(
                    FfmpegExecResult(
                        returnCode = rc,
                        success = success,
                        output = tail,
                        durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                    )
                )
            },
            null,
            { stats ->
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    val prev = lastProgressAt.get()
                    if (now - prev >= 1_200L && lastProgressAt.compareAndSet(prev, now)) {
                        val timeMs = stats.time.toLong().coerceAtLeast(0L)
                        val totalDur = totalDurationRef.get().takeIf { it > 0L }
                        val hint = FfmpegCommandHelper.formatProgressHint(timeMs, totalDur, stats.speed)
                        runBlocking { onProgress(hint) }
                    }
                }
            }
        )
        sessionIdRef.set(session.sessionId)

        try {
            val result = withTimeoutOrNull(timeoutSec.coerceIn(5, 600) * 1_000L) {
                deferred.await()
            }
            if (result != null) {
                result
            } else {
                FFmpegKit.cancel(sessionIdRef.get())
                FfmpegExecResult(
                    returnCode = -1,
                    success = false,
                    output = "FFmpeg 执行超时（>${timeoutSec}s），已中止任务。",
                    durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                    timedOut = true
                )
            }
        } catch (t: kotlinx.coroutines.CancellationException) {
            FFmpegKit.cancel(sessionIdRef.get())
            throw t
        }
    }

    override suspend fun executeFfprobe(
        args: List<String>,
        timeoutSec: Int
    ): FfmpegExecResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val deferred = CompletableDeferred<FfmpegExecResult>()
        val sessionIdRef = AtomicLong(0L)

        val session = FFprobeKit.executeWithArgumentsAsync(
            args.toTypedArray(),
            { completedSession ->
                val rcObj = completedSession.returnCode
                val rc = rcObj?.value ?: -1
                val success = ReturnCode.isSuccess(rcObj)
                val outText = completedSession.output?.trim().takeIf { !it.isNullOrEmpty() }
                    ?: completedSession.allLogsAsString.orEmpty().trim()
                val tail = if (outText.length > MAX_LOG_CHARS) {
                    "...(已截断前 ${outText.length - MAX_LOG_CHARS} 字符)\n" + outText.takeLast(MAX_LOG_CHARS)
                } else {
                    outText
                }
                deferred.complete(
                    FfmpegExecResult(
                        returnCode = rc,
                        success = success,
                        output = tail,
                        durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                    )
                )
            }
        )
        sessionIdRef.set(session.sessionId)

        try {
            val result = withTimeoutOrNull(timeoutSec.coerceIn(5, 120) * 1_000L) {
                deferred.await()
            }
            if (result != null) {
                result
            } else {
                FFmpegKit.cancel(sessionIdRef.get())
                FfmpegExecResult(
                    returnCode = -1,
                    success = false,
                    output = "FFprobe 执行超时（>${timeoutSec}s），已中止任务。",
                    durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                    timedOut = true
                )
            }
        } catch (t: kotlinx.coroutines.CancellationException) {
            FFmpegKit.cancel(sessionIdRef.get())
            throw t
        }
    }

    private fun extractSingleInputPath(args: List<String>): String? {
        val inputs = mutableListOf<String>()
        var i = 0
        while (i < args.size - 1) {
            if (args[i] == "-i") {
                inputs += args[i + 1]
                i += 2
            } else {
                i++
            }
        }
        return inputs.singleOrNull()
    }

    companion object {
        private const val MAX_LOG_CHARS = 3_500
    }
}
