package com.pocketagent.tools.system

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.TurnPrivacyGrant
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.core.media.FfmpegCommandHelper
import com.pocketagent.core.python.PythonCodeGuard
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import java.io.InputStream

/**
 * Sandboxed local shell tool backed by Android's built-in `/system/bin/sh` (Toybox).
 * Strictly gated by ExecutionMode (disabled in Mode 1, sandbox-jailed in Mode 2 unless approved,
 * confirm-on-sensitive in Mode 3, zero-popup in Mode 4) and PrivacyShield.
 */
class LocalShellTool(
    private val pathValidator: PathSecurityValidator,
    private val privacyDirectoriesProvider: () -> Set<String> = { emptySet() },
    private val backendProvider: () -> ShellBackend = { LocalProcessShellBackend() },
    private val bridgeFactory: ((TurnPrivacyGrant) -> LoopbackToolBridge)? = null
) : AgentTool {

    override val name = "local_shell"
    override val description =
        "执行本机内置 /system/bin/sh（Toybox）命令行工具（如 ls/find/grep/sed/awk/sort/wc/tar/sha256sum/ping）。" +
            "支持通过本机回环命令 pa-tool <工具名> '<JSON参数>'（或 pa-tool --list）在脚本内直接回调已授权的端侧工具" +
            "（普通 Shell 与 Shizuku 均可用，适合循环/延时/条件编排，例如连续开关手电筒 N 次、定时轮询状态等）。" +
            "若用户已在设置中开启并授权 Shizuku，本工具将自动以 ADB Shell 特权运行（支持 pm/am/dumpsys/settings/cmd 等系统命令），否则使用普通本地终端。" +
            "在「2 档 · 沙箱执行」默认工作目录为沙箱目录（${pathValidator.sandboxRootCanonical}），" +
            "涉及沙箱外路径、pa-tool 回调或特权 Shizuku 命令会弹出人工确认；禁止访问系统根目录与 PocketAgent 私有数据。"

    override val riskLevel = RiskLevel.SAFE_WRITE

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("command") {
                put("type", "string")
                put("description", "要执行的 shell 命令")
            }
            putJsonObject("workingDir") {
                put("type", "string")
                put("description", "可选工作目录（沙箱档默认沙箱目录，其它档默认存储根目录）")
            }
            putJsonObject("timeoutSec") {
                put("type", "integer")
                put("description", "超时秒数（1~120，默认 15）")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("command")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val cmd = args["command"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
        val destructive = DESTRUCTIVE_KEYWORDS.any { it.containsMatchIn(cmd) }
        return if (destructive) RiskLevel.CONFIRM_REQUIRED else RiskLevel.SAFE_WRITE
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val cmd = args["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val wd = args["workingDir"]?.jsonPrimitive?.contentOrNull ?: pathValidator.sandboxRootCanonical
        return listOf(DiffPreview("sh_1", "SHELL", cmd.take(180), wd))
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认执行本机 Shell 命令"

    fun isSandboxOnlyArgs(args: JsonObject): Boolean {
        if (backendProvider().isPrivileged) return false
        val cmd = args["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val wd = args["workingDir"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val resolvedWd = if (wd.isEmpty()) pathValidator.sandboxRootCanonical else pathValidator.expandShortcut(wd)
        return isSandboxOnlyCommand(cmd, resolvedWd, pathValidator.sandboxRootCanonical)
    }

    override fun executionTimeoutMs(args: JsonObject, defaultTimeoutMs: Long): Long {
        val timeoutSec = (args["timeoutSec"]?.jsonPrimitive?.intOrNull ?: 15).coerceIn(1, 120)
        return maxOf(defaultTimeoutMs, timeoutSec * 1_000L + 10_000L)
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val command = args["command"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (command.isEmpty()) return@withContext ToolResult(false, "缺少参数 command")

            if (!LoopbackToolBridge.needsToolBridge(command) &&
                FfmpegCommandHelper.looksLikeFfmpegShellCommand(command)
            ) {
                return@withContext ToolResult(
                    false,
                    "本机已内置原生 FFmpeg/FFprobe（16KB 对齐，无需 Shell 或联网下载）。请直接改用 run_ffmpeg 工具执行该命令。"
                )
            }

            if (!LoopbackToolBridge.needsToolBridge(command) &&
                PythonCodeGuard.looksLikePythonShellCommand(command)
            ) {
                return@withContext ToolResult(
                    false,
                    "本机已内置原生 Python 3.12 环境（预装 Pillow / numpy / openpyxl / beautifulsoup4 / requests / pypdf，无需 Shell 或联网安装）。请直接改用 run_python 工具执行 Python 代码。"
                )
            }

            val grant = currentPrivacyGrant()
            val rawWd = args["workingDir"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val effectiveWd = when {
                rawWd.isNotEmpty() -> pathValidator.expandShortcut(rawWd)
                grant.mode == ExecutionMode.SANDBOX_ASK_OUTSIDE -> pathValidator.sandboxRootCanonical
                else -> pathValidator.allowedRootCanonical
            }

            val validationError = validateShellCommand(
                command = command,
                workingDir = effectiveWd,
                sandboxCanonical = pathValidator.sandboxRootCanonical,
                privacyDirs = privacyDirectoriesProvider(),
                grant = grant
            )
            if (validationError != null) {
                return@withContext ToolResult(false, validationError)
            }

            val dirFile = File(effectiveWd)
            if (!dirFile.exists()) {
                if (PrivacyShield.isPathInsideSandbox(effectiveWd, pathValidator.sandboxRootCanonical)) {
                    dirFile.mkdirs()
                } else {
                    return@withContext ToolResult(false, "工作目录不存在：$effectiveWd")
                }
            }

            val timeoutSec = (args["timeoutSec"]?.jsonPrimitive?.intOrNull ?: 15).coerceIn(1, 120)

            var bridge: LoopbackToolBridge? = null
            try {
                val backend = backendProvider()
                val effectiveCommand = if (bridgeFactory != null && LoopbackToolBridge.needsToolBridge(command)) {
                    val created = bridgeFactory.invoke(grant)
                    bridge = created
                    LoopbackToolBridge.wrapCommandWithPrelude(command, created.port, created.token)
                } else {
                    command
                }
                val execResult = backend.execute(effectiveCommand, dirFile, timeoutSec)
                if (execResult.timedOut) {
                    return@withContext ToolResult(false, "命令执行超时（>${timeoutSec}s），已强制中止。")
                }

                val redacted = PrivacyShield.redactSensitiveText(execResult.output, grant)
                val suffix = if (redacted.redactedScopes.isNotEmpty()) {
                    "\n[隐私护盾已屏蔽输出中的：${redacted.redactedScopes.joinToString(" / ") { it.label }}]"
                } else ""
                val body = if (redacted.text.isEmpty()) "(无输出)" else redacted.text
                ToolResult(
                    success = execResult.exitCode == 0,
                    content = "exit=${execResult.exitCode} | backend=${backend.name} | cwd=$effectiveWd\n$body$suffix"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                ToolResult(false, "执行 Shell 异常：${err.message}")
            } finally {
                bridge?.close()
            }
        }

    companion object {
        internal fun readStreamBoundedSafely(
            input: InputStream,
            outputBuffer: StringBuilder,
            maxChars: Int = 16_000
        ) = LocalProcessShellBackend.readStreamBoundedSafely(input, outputBuffer, maxChars)

        private val DESTRUCTIVE_KEYWORDS = listOf(
            Regex("\\brm\\s+"),
            Regex("\\brmdir\\b"),
            Regex("\\bdd\\b"),
            Regex("\\bmkfs\\b"),
            Regex("\\bchmod\\b"),
            Regex("\\bchown\\b"),
            Regex("\\breboot\\b"),
            Regex("\\bformat\\b"),
            Regex("\\bpm\\s+(uninstall|disable|disable-user|clear|grant|revoke)\\b"),
            Regex("\\bsettings\\s+(put|delete)\\b"),
            Regex("\\bam\\s+(force-stop|kill)\\b")
        )

        private val SELF_PROTECTION_PATTERNS = listOf(
            Regex("(?i)/data/(?:data|user/\\d+|user_de/\\d+)/com\\.pocketagent\\b"),
            Regex("(?i)\\b(?:pocket_agent_settings|pocket_agent\\.db|pocket_agent_secure|shared_prefs)\\b"),
            Regex("(?i)\\brun-as\\s+com\\.pocketagent\\b"),
            Regex("(?i)\\b(?:pm|cmd\\s+package)\\s+(?:grant|revoke|clear|disable|disable-user|uninstall|hide)\\b[^\\n]*\\bcom\\.pocketagent\\b"),
            Regex("(?i)\\b(?:appops|cmd\\s+appops)\\s+set\\b[^\\n]*\\bcom\\.pocketagent\\b"),
            Regex("(?i)\\b(?:settings|cmd\\s+settings)\\s+(?:put|delete)\\b[^\\n]*enabled_accessibility_services\\b")
        )

        private val HARD_BLOCKED_PATTERNS = listOf(
            Regex("(^|[\\s'\";|&])/(system|data/data|data/user|proc|sys|dev|apex|vendor|root|sbin)(/|\\b)"),
            Regex("shared_prefs|pocket_agent\\.db|\\.trash", RegexOption.IGNORE_CASE),
            Regex("rm\\s+-[a-z]*r[a-z]*f[a-z]*\\s+(/|/storage/emulated/0\\s*$|\\*\\s*$)", RegexOption.IGNORE_CASE),
            Regex("\\b(su|sudo|reboot|halt|poweroff|mkfs)\\b", RegexOption.IGNORE_CASE)
        )

        private val SECRET_CMD_PATTERN = Regex(
            "(^|[/\\s'\";|&])(\\.env(\\.[a-z0-9_-]+)?|id_rsa|id_ed25519|[^\\s'\"]+\\.(pem|key|keystore|jks|kdbx|p12|pfx))([\\s'\";|&]|$)",
            RegexOption.IGNORE_CASE
        )

        private val ABSOLUTE_PATH_IN_CMD = Regex("(/[a-zA-Z0-9._-]+)+")

        fun validateShellCommand(
            command: String,
            workingDir: String,
            sandboxCanonical: String,
            privacyDirs: Set<String>,
            grant: TurnPrivacyGrant
        ): String? {
            val trimmed = command.trim()
            if (trimmed.isEmpty()) return "命令不能为空"
            for (pattern in SELF_PROTECTION_PATTERNS) {
                if (pattern.containsMatchIn(trimmed) || pattern.containsMatchIn(workingDir)) {
                    return "安全拦截：任何模式下均禁止通过 Shell 读写 PocketAgent 私有数据或修改自身应用/无障碍权限。"
                }
            }
            if (grant.mode == ExecutionMode.UNRESTRICTED) return null

            for (pattern in HARD_BLOCKED_PATTERNS) {
                if (pattern.containsMatchIn(trimmed)) {
                    return "安全拦截：Shell 命令包含受保护的系统或应用私有路径/危险操作。"
                }
            }
            for (pattern in HARD_BLOCKED_PATTERNS) {
                if (pattern.containsMatchIn(workingDir)) {
                    return "安全拦截：禁止将系统或应用私有目录作为工作目录。"
                }
            }

            if (SECRET_CMD_PATTERN.containsMatchIn(trimmed) &&
                !grant.isScopeUnblocked(PrivacyScope.SECRET_CREDENTIALS)
            ) {
                return "隐私护盾已屏蔽 Shell 命令中的【${PrivacyScope.SECRET_CREDENTIALS.label}】文件访问：如需执行，请切换到「4 档 · 无限制执行」并在提示词中明确点名「.env / 密钥」。"
            }

            if (privacyDirs.isNotEmpty() && !grant.isScopeUnblocked(PrivacyScope.PRIVACY_DIRECTORY)) {
                val lowerCmd = trimmed.replace('\\', '/').lowercase()
                val lowerWd = workingDir.replace('\\', '/').lowercase()
                val hit = privacyDirs.firstOrNull { dir ->
                    val norm = dir.replace('\\', '/').trim().trimEnd('/').lowercase()
                    norm.isNotEmpty() && (lowerWd.startsWith(norm) || lowerCmd.contains(norm))
                }
                if (hit != null) {
                    return "隐私护盾已屏蔽 Shell 访问隐私目录（$hit）：请在 4 档提示词中明确点名该隐私目录后重试。"
                }
            }
            return null
        }

        fun isSandboxOnlyCommand(
            command: String,
            workingDir: String,
            sandboxCanonical: String
        ): Boolean {
            if (!PrivacyShield.isPathInsideSandbox(workingDir, sandboxCanonical)) return false
            val trimmed = command.trim()
            if (trimmed.contains("..")) return false
            val absPaths = ABSOLUTE_PATH_IN_CMD.findAll(trimmed).map { it.value }.toList()
            for (p in absPaths) {
                // Allow harmless binary paths under /system/bin or /bin
                if (p.startsWith("/system/bin/") || p.startsWith("/bin/") || p == "/dev/null") continue
                if (!PrivacyShield.isPathInsideSandbox(p, sandboxCanonical)) return false
            }
            if (Regex("\\b(curl|wget|nc|ping|ssh|scp)\\b", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) {
                return false
            }
            if (Regex("\\bpa[-_]tool\\b").containsMatchIn(trimmed)) {
                return false
            }
            return true
        }
    }
}
