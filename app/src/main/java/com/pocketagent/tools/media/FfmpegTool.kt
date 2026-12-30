package com.pocketagent.tools.media

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.core.media.FfmpegCommandHelper
import com.pocketagent.core.media.FfmpegEngine
import com.pocketagent.core.media.InlineMediaType
import com.pocketagent.core.media.MediaSourceClassifier
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.reportToolProgress
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.Locale

/**
 * In-process native FFmpeg / FFprobe tool (16KB page-size aligned, zero Shizuku required).
 * Validates all input/output paths with [PathSecurityValidator] and [PrivacyShield].
 */
class FfmpegTool(
    private val engine: FfmpegEngine,
    private val pathValidator: PathSecurityValidator,
    private val privacyDirectoriesProvider: () -> Set<String> = { emptySet() },
    private val onMediaFileCreated: ((File) -> Unit)? = null
) : AgentTool {

    override val name: String = "run_ffmpeg"

    override val description: String =
        "调用内置原生 arm64 FFmpeg / FFprobe 处理音视频与图片媒体（无需 Shizuku、无需联网下载工具）。" +
            "支持音视频转码、提取音频（如 MP4 转 MP3：-i \"输入.mp4\" -vn -c:a libmp3lame -q:a 2 \"输出.mp3\"）、" +
            "剪辑、压缩、合并、抽帧、切动图及探测媒体元数据（mode=\"ffprobe\"）。" +
            "内置编码器提示：视频 H.264 编码请直接用 -c:v libopenh264（不含 libx264），MP3 用 -c:a libmp3lame，AAC 用 -c:a aac。" +
            "相对输出文件名默认保存到沙箱目录（${pathValidator.sandboxRootCanonical}），处理完成后自动刷新系统媒体库。"

    override val riskLevel: RiskLevel = RiskLevel.SAFE_WRITE

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("mode") {
                put("type", "string")
                put(
                    "enum",
                    buildJsonArray {
                        add(JsonPrimitive("ffmpeg"))
                        add(JsonPrimitive("ffprobe"))
                    }
                )
                put("description", "执行模式：ffmpeg（默认，转码/剪辑/抽帧）/ ffprobe（仅查看媒体信息）")
            }
            putJsonObject("arguments") {
                put("type", "string")
                put("description", "命令行参数（不含或含前导 ffmpeg/ffprobe 均可，含空格路径请加双引号，禁止管道/分号）")
            }
            putJsonObject("timeoutSec") {
                put("type", "integer")
                put("description", "超时秒数（5~600，默认 120）")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("arguments")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val analysis = analyzeArgs(args) ?: return RiskLevel.SAFE_WRITE
        return if (analysis.isReadOnly) RiskLevel.READ_ONLY else RiskLevel.SAFE_WRITE
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val analysis = analyzeArgs(args) ?: return emptyList()
        return analysis.inputPaths + analysis.outputPaths
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val mode = args["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifEmpty { "ffmpeg" } ?: "ffmpeg"
        val rawArgs = args["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val analysis = analyzeArgs(args)
        val detail = analysis?.outputPaths?.joinToString(", ")?.takeIf { it.isNotBlank() } ?: "默认沙箱目录"
        return listOf(DiffPreview("ff_1", mode.uppercase(Locale.US), rawArgs.take(180), detail))
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认执行内置 FFmpeg 媒体处理"

    override fun executionTimeoutMs(args: JsonObject, defaultTimeoutMs: Long): Long {
        val timeoutSec = (args["timeoutSec"]?.jsonPrimitive?.intOrNull ?: DEFAULT_TIMEOUT_SEC).coerceIn(5, 600)
        return maxOf(defaultTimeoutMs, timeoutSec * 1_000L + 15_000L)
    }

    fun isOutputOnlyInsideSandbox(args: JsonObject): Boolean {
        val analysis = analyzeArgs(args) ?: return false
        if (analysis.isReadOnly || analysis.outputPaths.isEmpty()) return false
        return analysis.outputPaths.all { pathValidator.isInsideSandbox(it) }
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val mode = args["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifEmpty { "ffmpeg" } ?: "ffmpeg"
        if (mode != "ffmpeg" && mode != "ffprobe") {
            return ToolResult(false, "不支持的 mode：$mode（仅支持 ffmpeg / ffprobe）")
        }
        val rawArgs = args["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val tokenized = FfmpegCommandHelper.tokenizeArgs(rawArgs).getOrElse { err ->
            return ToolResult(false, err.message ?: "参数解析失败")
        }
        val analysis = FfmpegCommandHelper.analyzeAndNormalize(
            mode = mode,
            rawArgs = tokenized,
            defaultOutputDir = pathValidator.sandboxRootCanonical,
            expandShortcut = pathValidator::expandShortcut
        )

        val grant = currentPrivacyGrant()
        val privacyError = PrivacyShield.checkPathPrivacy(
            paths = analysis.inputPaths + analysis.outputPaths,
            privacyDirectories = privacyDirectoriesProvider(),
            grant = grant
        )
        if (privacyError != null) {
            return ToolResult(false, privacyError)
        }

        // Validate all input paths exist and are allowed
        for (input in analysis.inputPaths) {
            val file = pathValidator.validateReadPath(input).getOrElse { err ->
                return ToolResult(false, err.message ?: "输入路径不合法：$input")
            }
            if (!file.exists() || !file.isFile) {
                return ToolResult(false, "输入文件不存在：${file.absolutePath}")
            }
        }

        // Validate all output paths and ensure sandbox parent dirs exist
        val validatedOutputs = mutableListOf<File>()
        for (output in analysis.outputPaths) {
            val file = pathValidator.validateWritePath(output).getOrElse { err ->
                return ToolResult(false, err.message ?: "输出路径不合法：$output")
            }
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                if (pathValidator.isInsideSandbox(file.absolutePath) || parent.mkdirs()) {
                    parent.mkdirs()
                } else {
                    return ToolResult(false, "输出目录不存在且无法创建：${parent.absolutePath}")
                }
            }
            validatedOutputs += file
        }

        val timeoutSec = (args["timeoutSec"]?.jsonPrimitive?.intOrNull ?: DEFAULT_TIMEOUT_SEC).coerceIn(5, 600)
        reportToolProgress(if (mode == "ffprobe") "正在探测媒体信息…" else "正在准备音视频处理…")

        val execResult = if (mode == "ffprobe") {
            engine.executeFfprobe(analysis.normalizedArgs, timeoutSec.coerceAtMost(120))
        } else {
            engine.executeFfmpeg(analysis.normalizedArgs, timeoutSec) { hint ->
                reportToolProgress(hint)
            }
        }

        if (!execResult.success) {
            val detail = execResult.output.ifBlank { "returnCode=${execResult.returnCode}" }
            return ToolResult(
                success = false,
                content = "${mode.uppercase(Locale.US)} 执行失败（exit=${execResult.returnCode}）：\n$detail"
            )
        }

        if (mode == "ffprobe" || validatedOutputs.isEmpty()) {
            val out = execResult.output.ifBlank { "(无输出)" }
            return ToolResult(true, out)
        }

        val existingOutputs = validatedOutputs.filter { it.exists() && it.isFile }
        val sb = StringBuilder()
        sb.appendLine("FFmpeg 处理完成（耗时 ${formatDuration(execResult.durationMs)}）：")
        var primaryExported: String? = null
        var firstImagePath: String? = null
        var firstAudioPath: String? = null
        var firstVideoPath: String? = null

        for (file in existingOutputs) {
            runCatching { onMediaFileCreated?.invoke(file) }
            if (primaryExported == null) primaryExported = file.absolutePath
            when (MediaSourceClassifier.classify(file.absolutePath)) {
                InlineMediaType.AUDIO -> if (firstAudioPath == null) firstAudioPath = file.absolutePath
                InlineMediaType.VIDEO -> if (firstVideoPath == null) firstVideoPath = file.absolutePath
                InlineMediaType.IMAGE -> {
                    if (firstImagePath == null && file.extension.lowercase() in IMAGE_EXTENSIONS) {
                        firstImagePath = file.absolutePath
                    }
                }
            }
            sb.appendLine("- 输出文件：${file.absolutePath}（${formatBytes(file.length())}）")
        }
        if (existingOutputs.isEmpty()) {
            sb.appendLine("- 提示：命令返回成功，但未在预期路径检测到新文件。")
        }
        if (firstAudioPath != null) {
            sb.appendLine("提示：请在回复中直接使用 `![音频说明]($firstAudioPath)` 内联嵌入音频播放器（卡片自带播放/分享，勿再附多余的本地下载链接）。")
        }
        if (firstVideoPath != null) {
            sb.appendLine("提示：请在回复中直接使用 `![视频说明]($firstVideoPath)` 内联嵌入视频卡片（卡片自带播放/分享/存相册，勿再附多余的本地下载链接）。")
        }
        if (firstImagePath != null) {
            sb.appendLine("提示：可直接用 `![画面预览]($firstImagePath)` 在回复中内联展示图片/动图（卡片自带放大/存相册，勿再附多余的本地下载链接）。")
        }

        val meta = if (primaryExported != null) {
            mapOf("exportedPath" to primaryExported)
        } else {
            emptyMap()
        }
        return ToolResult(
            success = true,
            content = sb.toString().trim(),
            uiMetadata = meta
        )
    }

    private fun analyzeArgs(args: JsonObject) =
        args["arguments"]?.jsonPrimitive?.contentOrNull?.let { raw ->
            val tokens = FfmpegCommandHelper.tokenizeArgs(raw).getOrNull() ?: return@let null
            val mode = args["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifEmpty { "ffmpeg" } ?: "ffmpeg"
            FfmpegCommandHelper.analyzeAndNormalize(
                mode = mode,
                rawArgs = tokens,
                defaultOutputDir = pathValidator.sandboxRootCanonical,
                expandShortcut = pathValidator::expandShortcut
            )
        }

    private fun formatDuration(ms: Long): String =
        if (ms < 1_000L) "${ms}ms" else String.format(Locale.US, "%.1fs", ms / 1_000.0)

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }

    companion object {
        private const val DEFAULT_TIMEOUT_SEC = 120
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
    }
}
