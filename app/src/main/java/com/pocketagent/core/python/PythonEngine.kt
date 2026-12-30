package com.pocketagent.core.python

import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.TurnPrivacyGrant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class PythonExecRequest(
    val code: String,
    val workingDir: String,
    val timeoutSec: Int = 30,
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap()
)

data class PythonExecResult(
    val exitCode: Int,
    val success: Boolean,
    val stdout: String,
    val stderr: String,
    val createdFiles: List<String> = emptyList(),
    val durationMs: Long = 0L,
    val timedOut: Boolean = false
)

interface PythonEngine {
    suspend fun execute(request: PythonExecRequest): PythonExecResult
    fun isAvailable(): Boolean = true
    fun runtimeSummary(): String = "Python 3.12 (Chaquopy)"
}

/**
 * Pure JVM static policy guard for embedded Python execution.
 * - Self-protection rules block Chaquopy Java/Android bridge and PocketAgent private data/settings
 *   in ALL execution modes including UNRESTRICTED.
 * - System paths, secret files, and privacy directories are enforced in Modes 1..3.
 */
object PythonCodeGuard {

    private val LEADING_PYTHON_CMD_REGEX = Regex(
        "^\\s*(?:python(?:3(?:\\.\\d+)?)?|pip3?)(?:\\s|$)",
        RegexOption.IGNORE_CASE
    )

    private val SELF_PROTECTION_PATTERNS = listOf(
        Regex("(?i)\\b(?:from|import)\\s+(?:java|android|com\\.pocketagent|com\\.chaquo|chaquopy)(?:\\.|\\b)"),
        Regex("(?i)\\b(?:jclass|jarray|dynamic_proxy|static_proxy|cast)\\s*\\("),
        Regex("(?i)(?:__import__|import_module)\\s*\\(\\s*['\"](?:java|android|com\\.pocketagent|com\\.chaquo|chaquopy)"),
        Regex("(?i)/data/(?:data|user/\\d+|user_de/\\d+)/com\\.pocketagent\\b"),
        Regex("(?i)\\b(?:pocket_agent_settings|pocket_agent\\.db|pocket_agent_secure|shared_prefs)\\b"),
        Regex("(?i)\\brun-as\\s+com\\.pocketagent\\b"),
        Regex("(?i)\\b(?:pm|cmd\\s+package)\\s+(?:grant|revoke|clear|disable|disable-user|uninstall|hide)\\b[^\\n]*\\bcom\\.pocketagent\\b"),
        Regex("(?i)\\b(?:appops|cmd\\s+appops)\\s+set\\b[^\\n]*\\bcom\\.pocketagent\\b"),
        Regex("(?i)\\b(?:settings|cmd\\s+settings)\\s+(?:put|delete)\\b[^\\n]*enabled_accessibility_services\\b")
    )

    private val NON_UNRESTRICTED_BLOCKED_PATTERNS = listOf(
        Regex("(^|[\\s'\";|&(,=])/(system|data/data|data/user|proc|sys|dev/(?!null\\b)|apex|vendor|root|sbin)(/|\\b)")
    )

    private val SECRET_FILE_PATTERN = Regex(
        "(^|[/\\s'\";|&(,=])(\\.env(\\.[a-z0-9_-]+)?|id_rsa|id_ed25519|[^\\s'\"]+\\.(pem|key|keystore|jks|kdbx|p12|pfx))([\\s'\";|&),]|$)",
        RegexOption.IGNORE_CASE
    )

    private val DESTRUCTIVE_OR_SHELL_PATTERNS = listOf(
        Regex("\\bshutil\\.rmtree\\b"),
        Regex("\\bos\\.(?:remove|unlink|rmdir|removedirs|system|popen|exec[a-z]*)\\b"),
        Regex("\\.unlink\\s*\\("),
        Regex("\\bsubprocess\\b")
    )

    private val NETWORK_IMPORT_PATTERNS = listOf(
        Regex("(?i)\\b(?:import|from)\\s+(?:requests|urllib|http\\.client|socket|ftplib|smtplib|aiohttp|httpx)\\b")
    )

    private val STORAGE_PATH_REGEX = Regex("""(?:/storage/emulated/0|/sdcard)(?:/[^\s'"`)\],;]+)*""")
    private val ABS_PATH_IN_CODE_REGEX = Regex("""(?<![a-zA-Z0-9_.:])(/[a-zA-Z0-9._-]+(?:/[a-zA-Z0-9._-]+)*)""")

    fun looksLikePythonShellCommand(command: String): Boolean =
        LEADING_PYTHON_CMD_REGEX.containsMatchIn(command.trim())

    fun validate(
        code: String,
        workingDir: String,
        privacyDirs: Set<String>,
        grant: TurnPrivacyGrant
    ): String? {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return "Python 代码不能为空"

        for (pattern in SELF_PROTECTION_PATTERNS) {
            if (pattern.containsMatchIn(trimmed) || pattern.containsMatchIn(workingDir)) {
                return "安全拦截：任何模式下均禁止 Python 访问 Java/Android 桥接、PocketAgent 私有数据或修改自身应用/无障碍权限。"
            }
        }
        if (grant.mode == ExecutionMode.UNRESTRICTED) return null

        for (pattern in NON_UNRESTRICTED_BLOCKED_PATTERNS) {
            if (pattern.containsMatchIn(trimmed) || pattern.containsMatchIn(workingDir)) {
                return "安全拦截：Python 脚本包含受保护的系统或应用私有路径。"
            }
        }

        if (SECRET_FILE_PATTERN.containsMatchIn(trimmed) &&
            !grant.isScopeUnblocked(PrivacyScope.SECRET_CREDENTIALS)
        ) {
            return "隐私护盾已屏蔽 Python 脚本中的【${PrivacyScope.SECRET_CREDENTIALS.label}】文件访问：如需执行，请切换到「4 档 · 无限制执行」并在提示词中明确点名「.env / 密钥」。"
        }

        if (privacyDirs.isNotEmpty() && !grant.isScopeUnblocked(PrivacyScope.PRIVACY_DIRECTORY)) {
            val lowerCode = trimmed.replace('\\', '/').lowercase()
            val lowerWd = workingDir.replace('\\', '/').lowercase()
            val hit = privacyDirs.firstOrNull { dir ->
                val norm = dir.replace('\\', '/').trim().trimEnd('/').lowercase()
                norm.isNotEmpty() && (lowerWd.startsWith(norm) || lowerCode.contains(norm))
            }
            if (hit != null) {
                return "隐私护盾已屏蔽 Python 访问隐私目录（$hit）：请在 4 档提示词中明确点名该隐私目录后重试。"
            }
        }
        return null
    }

    fun evaluateRiskLevel(code: String): RiskLevel {
        val destructive = DESTRUCTIVE_OR_SHELL_PATTERNS.any { it.containsMatchIn(code) }
        return if (destructive) RiskLevel.CONFIRM_REQUIRED else RiskLevel.SAFE_WRITE
    }

    fun isSandboxOnly(
        code: String,
        workingDir: String,
        sandboxCanonical: String
    ): Boolean {
        if (!PrivacyShield.isPathInsideSandbox(workingDir, sandboxCanonical)) return false
        if (code.contains("..")) return false
        if (DESTRUCTIVE_OR_SHELL_PATTERNS.any { it.containsMatchIn(code) }) return false
        if (NETWORK_IMPORT_PATTERNS.any { it.containsMatchIn(code) }) return false
        val absPaths = ABS_PATH_IN_CODE_REGEX.findAll(code).map { it.value }.toList()
        for (p in absPaths) {
            if (p == "/dev/null") continue
            if (p.startsWith("/storage/") || p.startsWith("/sdcard") || p.startsWith("/data/") || p.startsWith("/system/")) {
                if (!PrivacyShield.isPathInsideSandbox(p, sandboxCanonical)) return false
            }
        }
        return true
    }

    fun extractReferencedAbsolutePaths(code: String): List<String> =
        STORAGE_PATH_REGEX.findAll(code)
            .map { it.value.trimEnd('.', ',', ';', ':', '\'', '"') }
            .filter { it.length > 1 }
            .distinct()
            .toList()
}

@Serializable
private data class RunnerResponse(
    val exitCode: Int = 1,
    val stdout: String = "",
    val stderr: String = "",
    val createdFiles: List<String> = emptyList(),
    val timedOut: Boolean = false
)

class ChaquopyPythonEngine(
    private val appContext: Context
) : PythonEngine {

    private val json = Json { ignoreUnknownKeys = true }
    private val initMutex = Mutex()
    private val execMutex = Mutex()
    private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PocketAgent-PythonWorker").apply { isDaemon = true }
    }

    @Volatile
    private var runnerModule: PyObject? = null

    private suspend fun ensureStarted(): PyObject {
        runnerModule?.let { return it }
        return initMutex.withLock {
            runnerModule?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(appContext))
                }
                val mod = Python.getInstance().getModule("pa_runner")
                runnerModule = mod
                mod
            }
        }
    }

    override fun runtimeSummary(): String =
        "Python 3.12 (Chaquopy, Pillow/numpy/openpyxl/beautifulsoup4/requests/pypdf)"

    override suspend fun execute(request: PythonExecRequest): PythonExecResult =
        withContext(Dispatchers.IO) {
            val startedAt = System.currentTimeMillis()
            val mod = try {
                ensureStarted()
            } catch (t: Throwable) {
                return@withContext PythonExecResult(
                    exitCode = 1,
                    success = false,
                    stdout = "",
                    stderr = "初始化内置 Python 运行时失败：${t.message ?: t::class.java.simpleName}",
                    durationMs = System.currentTimeMillis() - startedAt
                )
            }

            execMutex.withLock {
                val wd = File(request.workingDir)
                if (!wd.exists()) {
                    runCatching { wd.mkdirs() }
                }
                val argsJson = json.encodeToString(request.args)
                val envJson = json.encodeToString(request.env)
                val prevRunId = runCatching { mod.callAttr("get_active_run_id").toLong() }.getOrDefault(-1L)
                val deferred = CompletableDeferred<Result<String>>()

                workerExecutor.execute {
                    val outcome = runCatching {
                        mod.callAttr("run_code", request.code, request.workingDir, argsJson, envJson).toString()
                    }
                    deferred.complete(outcome)
                }

                val timeoutMs = request.timeoutSec.coerceIn(1, 180) * 1_000L
                val awaited = withTimeoutOrNull(timeoutMs) {
                    deferred.await()
                }

                val rawResult = if (awaited != null) {
                    awaited
                } else {
                    val expectedRunId = if (prevRunId >= 0L) prevRunId + 1L else null
                    runCatching {
                        if (expectedRunId != null) {
                            mod.callAttr("cancel_active_thread", expectedRunId)
                        } else {
                            mod.callAttr("cancel_active_thread")
                        }
                    }
                    val unwound = withTimeoutOrNull(CANCEL_GRACE_MS) { deferred.await() }
                    if (unwound != null) {
                        unwound
                    } else {
                        return@withLock PythonExecResult(
                            exitCode = 124,
                            success = false,
                            stdout = "",
                            stderr = "Python 脚本执行超时（>${request.timeoutSec}s），已发送中断信号。",
                            durationMs = System.currentTimeMillis() - startedAt,
                            timedOut = true
                        )
                    }
                }

                rawResult.fold(
                    onSuccess = { jsonStr ->
                        val parsed = runCatching { json.decodeFromString<RunnerResponse>(jsonStr) }
                            .getOrElse { err ->
                                return@withLock PythonExecResult(
                                    exitCode = 1,
                                    success = false,
                                    stdout = "",
                                    stderr = "解析 Python 返回结果失败：${err.message}\nraw=$jsonStr",
                                    durationMs = System.currentTimeMillis() - startedAt
                                )
                            }
                        PythonExecResult(
                            exitCode = parsed.exitCode,
                            success = parsed.exitCode == 0 && !parsed.timedOut,
                            stdout = parsed.stdout,
                            stderr = parsed.stderr,
                            createdFiles = parsed.createdFiles,
                            durationMs = System.currentTimeMillis() - startedAt,
                            timedOut = parsed.timedOut
                        )
                    },
                    onFailure = { err ->
                        PythonExecResult(
                            exitCode = 1,
                            success = false,
                            stdout = "",
                            stderr = "执行 Python 异常：${err.message ?: err::class.java.simpleName}",
                            durationMs = System.currentTimeMillis() - startedAt
                        )
                    }
                )
            }
        }

    fun shutdown() {
        workerExecutor.shutdownNow()
        runCatching { workerExecutor.awaitTermination(500L, TimeUnit.MILLISECONDS) }
    }

    companion object {
        private const val CANCEL_GRACE_MS = 1_500L
    }
}
