package com.pocketagent.tools.system

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.core.media.InlineMediaType
import com.pocketagent.core.media.MediaSourceClassifier
import com.pocketagent.core.python.PythonCodeGuard
import com.pocketagent.core.python.PythonEngine
import com.pocketagent.core.python.PythonExecRequest
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.reportToolProgress
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.Locale

/**
 * Built-in offline Python 3.12 execution tool backed by Chaquopy (16KB aligned).
 * Enforces static + runtime anti-self-tampering sandboxing in all execution modes.
 */
class PythonTool(
    private val engine: PythonEngine,
    private val pathValidator: PathSecurityValidator,
    private val privacyDirectoriesProvider: () -> Set<String> = { emptySet() },
    private val onMediaFileCreated: ((File) -> Unit)? = null
) : AgentTool {

    override val name: String = "run_python"

    override val description: String =
        "调用内置离线 Python 3.12 运行时（无需 Shizuku、无需联网安装），已预装 Pillow (PIL)、numpy、openpyxl、" +
            "beautifulsoup4、requests、pypdf 及完整标准库（json/csv/sqlite3/zipfile/re/math/statistics/datetime/html/xml）。" +
            "适合数据分析、Excel/PDF/HTML/JSON 处理、批量图片拼图/缩略图总览/裁剪缩放、绘制图表或示意图。" +
            "默认工作目录为沙箱目录（${pathValidator.sandboxRootCanonical}）。" +
            "严禁访问 Java/Android 桥接与 PocketAgent 内部数据。" +
            "脚本生成图片/图表/音频/视频后，请用 ![简短说明](本地绝对路径) 直接内联展示。"

    override val riskLevel: RiskLevel = RiskLevel.SAFE_WRITE

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("code") {
                put("type", "string")
                put("description", "要执行的 Python 3.12 源代码")
            }
            putJsonObject("workingDir") {
                put("type", "string")
                put("description", "可选工作目录（默认沙箱目录）")
            }
            putJsonObject("args") {
                put("type", "array")
                putJsonObject("items") { put("type", "string") }
                put("description", "可选 sys.argv 参数列表")
            }
            putJsonObject("timeoutSec") {
                put("type", "integer")
                put("description", "超时秒数（1~180，默认 30）")
            }
        }
        put("required", JsonArray(listOf(JsonPrimitive("code"))))
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val code = args["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return PythonCodeGuard.evaluateRiskLevel(code)
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val result = mutableListOf<String>()
        val rawWd = args["workingDir"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawWd.isNotEmpty()) {
            result += pathValidator.expandShortcut(rawWd)
        }
        val code = args["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
        result += PythonCodeGuard.extractReferencedAbsolutePaths(code)
        return result.distinct()
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val code = args["code"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val wd = args["workingDir"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: pathValidator.sandboxRootCanonical
        return listOf(DiffPreview("py_1", "PYTHON", code.take(200), wd))
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认执行内置 Python 脚本"

    fun isSandboxOnlyArgs(args: JsonObject): Boolean {
        val code = args["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val rawWd = args["workingDir"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val resolvedWd = if (rawWd.isEmpty()) pathValidator.sandboxRootCanonical else pathValidator.expandShortcut(rawWd)
        return PythonCodeGuard.isSandboxOnly(code, resolvedWd, pathValidator.sandboxRootCanonical)
    }

    override fun executionTimeoutMs(args: JsonObject, defaultTimeoutMs: Long): Long {
        val timeoutSec = (args["timeoutSec"]?.jsonPrimitive?.intOrNull ?: DEFAULT_TIMEOUT_SEC).coerceIn(1, 180)
        return maxOf(defaultTimeoutMs, timeoutSec * 1_000L + 10_000L)
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val code = args["code"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (code.isEmpty()) return ToolResult(false, "缺少参数 code")

        val grant = currentPrivacyGrant()
        val rawWd = args["workingDir"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val effectiveWd = if (rawWd.isNotEmpty()) {
            pathValidator.expandShortcut(rawWd)
        } else {
            pathValidator.sandboxRootCanonical
        }

        val privacyDirs = privacyDirectoriesProvider()
        val guardError = PythonCodeGuard.validate(code, effectiveWd, privacyDirs, grant)
        if (guardError != null) {
            return ToolResult(false, guardError)
        }

        val pathPrivacyError = PrivacyShield.checkPathPrivacy(
            paths = listOf(effectiveWd) + PythonCodeGuard.extractReferencedAbsolutePaths(code),
            privacyDirectories = privacyDirs,
            grant = grant
        )
        if (pathPrivacyError != null) {
            return ToolResult(false, pathPrivacyError)
        }

        val wdFile = if (PrivacyShield.isPathInsideSandbox(effectiveWd, pathValidator.sandboxRootCanonical)) {
            File(effectiveWd).also { if (!it.exists()) it.mkdirs() }
        } else {
            pathValidator.validateReadPath(effectiveWd).getOrElse { err ->
                return ToolResult(false, err.message ?: "工作目录不合法：$effectiveWd")
            }
        }
        if (!wdFile.exists() || !wdFile.isDirectory) {
            return ToolResult(false, "工作目录不存在：${wdFile.absolutePath}")
        }

        val scriptArgs = runCatching {
            args["args"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        }.getOrDefault(emptyList())
        val timeoutSec = (args["timeoutSec"]?.jsonPrimitive?.intOrNull ?: DEFAULT_TIMEOUT_SEC).coerceIn(1, 180)

        reportToolProgress("正在执行内置 Python 脚本…")
        val execResult = engine.execute(
            PythonExecRequest(
                code = code,
                workingDir = wdFile.absolutePath,
                timeoutSec = timeoutSec,
                args = scriptArgs
            )
        )

        val redactedStdout = PrivacyShield.redactSensitiveText(execResult.stdout.trimEnd(), grant)
        val redactedStderr = PrivacyShield.redactSensitiveText(execResult.stderr.trimEnd(), grant)
        val redactedScopes = redactedStdout.redactedScopes + redactedStderr.redactedScopes

        val createdFiles = execResult.createdFiles.map { File(it) }.filter { it.exists() && it.isFile }
        val meta = linkedMapOf<String, String>()
        var firstImagePath: String? = null
        var firstAudioPath: String? = null
        var firstVideoPath: String? = null

        for (file in createdFiles) {
            if ("exportedPath" !in meta) meta["exportedPath"] = file.absolutePath
            when (MediaSourceClassifier.classify(file.absolutePath)) {
                InlineMediaType.IMAGE -> {
                    if (file.extension.lowercase() in IMAGE_EXTENSIONS) {
                        runCatching { onMediaFileCreated?.invoke(file) }
                        if (firstImagePath == null) firstImagePath = file.absolutePath
                    }
                }
                InlineMediaType.AUDIO -> {
                    runCatching { onMediaFileCreated?.invoke(file) }
                    if (firstAudioPath == null) firstAudioPath = file.absolutePath
                }
                InlineMediaType.VIDEO -> {
                    runCatching { onMediaFileCreated?.invoke(file) }
                    if (firstVideoPath == null) firstVideoPath = file.absolutePath
                }
            }
        }
        if (firstImagePath != null) meta["inlineImagePath"] = firstImagePath
        if (firstAudioPath != null) meta["inlineAudioPath"] = firstAudioPath
        if (firstVideoPath != null) meta["inlineVideoPath"] = firstVideoPath

        val sb = StringBuilder()
        val header = if (execResult.timedOut) {
            "Python 执行超时（>${timeoutSec}s，exit=${execResult.exitCode}，耗时 ${formatDuration(execResult.durationMs)}）"
        } else {
            "exit=${execResult.exitCode} | runtime=python-3.12 | cwd=${wdFile.absolutePath} | 耗时 ${formatDuration(execResult.durationMs)}"
        }
        sb.appendLine(header)

        if (redactedStdout.text.isNotEmpty()) {
            sb.appendLine(redactedStdout.text)
        }
        if (redactedStderr.text.isNotEmpty()) {
            sb.appendLine("[stderr]")
            sb.appendLine(redactedStderr.text)
        }
        if (redactedStdout.text.isEmpty() && redactedStderr.text.isEmpty() && createdFiles.isEmpty()) {
            sb.appendLine("(无输出)")
        }
        if (createdFiles.isNotEmpty()) {
            sb.appendLine("生成/更新文件（${createdFiles.size}）：")
            createdFiles.forEach { f ->
                sb.appendLine("- ${f.absolutePath}（${formatBytes(f.length())}）")
            }
        }
        if (firstImagePath != null) {
            sb.appendLine("提示：可直接用 `![简短说明]($firstImagePath)` 在回复中内联展示图片/图表。")
        }
        if (firstAudioPath != null) {
            sb.appendLine("提示：可直接用 `![音频说明]($firstAudioPath)` 在回复中内联嵌入音频播放器。")
        }
        if (firstVideoPath != null) {
            sb.appendLine("提示：可直接用 `![视频说明]($firstVideoPath)` 在回复中内联嵌入视频卡片。")
        }
        if (redactedScopes.isNotEmpty()) {
            sb.appendLine("[隐私护盾已屏蔽输出中的：${redactedScopes.joinToString(" / ") { it.label }}]")
        }

        return ToolResult(
            success = execResult.success,
            content = sb.toString().trim(),
            uiMetadata = meta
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
        private const val DEFAULT_TIMEOUT_SEC = 30
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
    }
}
