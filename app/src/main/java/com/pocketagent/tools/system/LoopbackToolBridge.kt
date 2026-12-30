package com.pocketagent.tools.system

import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyGrantContextElement
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.SessionApprovalPolicy
import com.pocketagent.core.agent.TurnPrivacyGrant
import com.pocketagent.tools.AgentTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

data class BridgeToolCallResult(
    val httpStatus: Int,
    val body: String
)

interface ToolBridgeDispatcher {
    fun availableTools(): List<String>
    suspend fun dispatch(toolName: String, rawArgsJson: String): BridgeToolCallResult
}

/**
 * Policy-enforced dispatcher used by [LoopbackToolBridge] so shell scripts (both local
 * and Shizuku `uid=2000`) pass through the same [ExecutionMode] and [PrivacyShield] checks
 * as direct LLM tool calls.
 */
class DefaultToolBridgeDispatcher(
    private val toolLookup: (String) -> AgentTool?,
    private val listToolNames: () -> List<String>,
    private val grant: TurnPrivacyGrant,
    private val privacyDirectories: Set<String>,
    private val phoneUseEnabled: Boolean,
    private val privacyCheck: suspend (List<String>) -> String? = { null },
    private val sandboxChecker: (AgentTool, JsonObject) -> Boolean = { _, _ -> false },
    private val maxCalls: Int = 60,
    private val perCallTimeoutMs: Long = 20_000L,
    private val maxOutputChars: Int = 8_000,
    private val externalJumpPolicyProvider: () -> SessionApprovalPolicy = { SessionApprovalPolicy.ASK }
) : ToolBridgeDispatcher {

    private val callCount = AtomicInteger(0)

    override fun availableTools(): List<String> =
        listToolNames().filterNot { it in BLOCKED_BRIDGE_TOOLS }

    override suspend fun dispatch(toolName: String, rawArgsJson: String): BridgeToolCallResult {
        val currentCall = callCount.incrementAndGet()
        if (currentCall > maxCalls) {
            return BridgeToolCallResult(429, "单次脚本回调工具次数已达上限（$maxCalls）")
        }

        val cleanName = toolName.trim()
        if (cleanName.isEmpty()) {
            return BridgeToolCallResult(400, "缺少工具名（X-PA-Tool）")
        }
        if (cleanName in BLOCKED_BRIDGE_TOOLS) {
            return BridgeToolCallResult(403, "安全拦截：禁止通过脚本桥接递归或越权调用工具 $cleanName")
        }

        val tool = toolLookup(cleanName)
            ?: return BridgeToolCallResult(400, "未找到工具：$cleanName")

        val args = parseArgsObject(rawArgsJson).getOrElse {
            return BridgeToolCallResult(400, "参数 JSON 解析失败：${it.message}")
        }

        if (!PrivacyShield.isToolExposedInMode(tool, grant.mode, phoneUseEnabled)) {
            return BridgeToolCallResult(403, "当前执行档位或开关不允许调用工具：$cleanName")
        }

        val paths = runCatching { tool.extractPaths(args) }.getOrDefault(emptyList())
        val shieldError = PrivacyShield.checkPathPrivacy(paths, privacyDirectories, grant)
        if (shieldError != null) {
            return BridgeToolCallResult(403, shieldError)
        }
        if (!grant.isScopeUnblocked(PrivacyScope.PRIVACY_DIRECTORY)) {
            val extraPrivacyErr = privacyCheck(paths)
            if (extraPrivacyErr != null) {
                return BridgeToolCallResult(403, extraPrivacyErr)
            }
        }

        if (PrivacyShield.isExternalJumpAction(tool, args)) {
            when (externalJumpPolicyProvider()) {
                SessionApprovalPolicy.DENY_FOR_SESSION ->
                    return BridgeToolCallResult(403, "用户已设置本对话禁止跳转外部应用")
                SessionApprovalPolicy.ASK ->
                    return BridgeToolCallResult(
                        403,
                        "外部应用跳转需先在对话中获得用户确认，禁止通过脚本静默跳转，请直接调用工具 $cleanName"
                    )
                SessionApprovalPolicy.ALLOW_FOR_SESSION -> Unit
            }
        }

        val risk = runCatching { tool.evaluateRiskLevel(args) }.getOrDefault(RiskLevel.CONFIRM_REQUIRED)
        when (grant.mode) {
            ExecutionMode.CHAT_READ_ONLY -> {
                if (!PrivacyShield.isToolActionAllowedInChatReadOnly(tool, args)) {
                    return BridgeToolCallResult(403, "只读模式下脚本回调禁止执行写操作：$cleanName")
                }
            }
            ExecutionMode.SANDBOX_ASK_OUTSIDE -> {
                val allowedInSandbox = risk == RiskLevel.READ_ONLY ||
                    (risk == RiskLevel.SAFE_WRITE && sandboxChecker(tool, args))
                if (!allowedInSandbox) {
                    return BridgeToolCallResult(
                        403,
                        "沙箱模式下脚本回调仅允许只读或沙箱内写操作，其余操作请直接调用工具确认"
                    )
                }
            }
            ExecutionMode.AUTO_DECIDE -> {
                if (risk == RiskLevel.CONFIRM_REQUIRED) {
                    return BridgeToolCallResult(
                        403,
                        "高危操作需要人工确认，不可通过脚本静默执行，请直接调用工具 $cleanName"
                    )
                }
                if (grant.taintedByUntrustedSource && PrivacyShield.isSensitiveMutationWhenTainted(tool, args)) {
                    return BridgeToolCallResult(
                        403,
                        "本轮上下文包含外部不可信内容，敏感写操作需直接调用工具触发确认"
                    )
                }
            }
            ExecutionMode.UNRESTRICTED -> Unit
        }

        val toolResult = try {
            withTimeout(perCallTimeoutMs) {
                withContext(PrivacyGrantContextElement(grant)) {
                    tool.execute(args, null)
                }
            }
        } catch (_: TimeoutCancellationException) {
            return BridgeToolCallResult(500, "脚本回调工具 $cleanName 执行超时（>${perCallTimeoutMs / 1000}s）")
        } catch (t: Throwable) {
            return BridgeToolCallResult(500, "脚本回调工具 $cleanName 异常：${t.message ?: t::class.java.simpleName}")
        }

        val redacted = PrivacyShield.redactSensitiveText(toolResult.content, grant).text
        val bounded = if (redacted.length > maxOutputChars) {
            redacted.take(maxOutputChars) + "\n...(已截断，共 ${redacted.length} 字符)"
        } else {
            redacted
        }
        return BridgeToolCallResult(if (toolResult.success) 200 else 500, bounded)
    }

    private fun parseArgsObject(raw: String): Result<JsonObject> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.success(JsonObject(emptyMap()))
        return runCatching { json.parseToJsonElement(trimmed).jsonObject }
    }

    companion object {
        val BLOCKED_BRIDGE_TOOLS: Set<String> = setOf("local_shell", "run_python", "app_control")
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/**
 * Ephemeral `127.0.0.1:0` HTTP loopback server scoped to a single [LocalShellTool] execution.
 * Works identically for both [LocalProcessShellBackend] and [ShizukuShellBackend] (`uid=2000`)
 * with zero filesystem script staging and a per-call 256-bit random token.
 */
class LoopbackToolBridge(
    private val dispatcher: ToolBridgeDispatcher
) : Closeable {

    private val serverSocket: ServerSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port: Int = serverSocket.localPort
    val token: String = generateTokenHex()
    private val tokenBytes: ByteArray = token.toByteArray(Charsets.UTF_8)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            while (!serverSocket.isClosed) {
                val client = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Throwable) {
                    if (serverSocket.isClosed) break
                    continue
                }
                scope.launch {
                    handleClient(client)
                }
            }
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(sock.getInputStream())
                val output = sock.getOutputStream()

                val req = readHttpRequest(input) ?: run {
                    writeHttpResponse(output, 400, "Bad Request")
                    return
                }

                val providedToken = req.headers["x-pa-token"].orEmpty().toByteArray(Charsets.UTF_8)
                if (!MessageDigest.isEqual(providedToken, tokenBytes)) {
                    writeHttpResponse(output, 403, "Forbidden: invalid bridge token")
                    return
                }

                val path = req.target.substringBefore('?')
                when {
                    req.method == "GET" && path == "/tools" -> {
                        writeHttpResponse(output, 200, dispatcher.availableTools().joinToString("\n"))
                    }
                    req.method == "POST" && path == "/tool" -> {
                        val toolName = req.headers["x-pa-tool"].orEmpty()
                        val res = dispatcher.dispatch(toolName, req.bodyUtf8)
                        writeHttpResponse(output, res.httpStatus, res.body)
                    }
                    else -> {
                        writeHttpResponse(output, 404, "Not Found")
                    }
                }
            }
        }
    }

    override fun close() {
        runCatching { serverSocket.close() }
        scope.cancel()
    }

    private data class ParsedHttpRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
        val bodyUtf8: String
    )

    private fun readHttpRequest(input: BufferedInputStream): ParsedHttpRequest? {
        val headerBuf = ByteArrayOutputStream(512)
        var prev3 = -1
        var prev2 = -1
        var prev1 = -1
        while (true) {
            val b = input.read()
            if (b == -1) return null
            headerBuf.write(b)
            if (headerBuf.size() > MAX_HEADER_BYTES) return null
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                break
            }
            if (prev1 == '\n'.code && b == '\n'.code) {
                break
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }

        val headerText = headerBuf.toString(Charsets.ISO_8859_1.name())
        val lines = headerText.split("\r\n", "\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val requestLineParts = lines[0].trim().split(Regex("\\s+"))
        if (requestLineParts.size < 2) return null
        val method = requestLineParts[0].uppercase()
        val target = requestLineParts[1]

        val headers = LinkedHashMap<String, String>(lines.size)
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers[key] = value
        }

        val contentLengthRaw = headers["content-length"]
        val contentLength = if (contentLengthRaw.isNullOrEmpty()) {
            0
        } else {
            val parsed = contentLengthRaw.toIntOrNull() ?: return null
            if (parsed !in 0..MAX_BODY_BYTES) return null
            parsed
        }

        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val n = input.read(bodyBytes, offset, contentLength - offset)
            if (n <= 0) return null
            offset += n
        }
        return ParsedHttpRequest(method, target, headers, String(bodyBytes, Charsets.UTF_8))
    }

    private fun writeHttpResponse(output: OutputStream, statusCode: Int, body: String) {
        val reason = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            500 -> "Internal Server Error"
            else -> "Error"
        }
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        output.write(header)
        output.write(bodyBytes)
        output.flush()
    }

    companion object {
        private const val SOCKET_TIMEOUT_MS = 15_000
        private const val MAX_HEADER_BYTES = 16_384
        private const val MAX_BODY_BYTES = 262_144
        private val BRIDGE_REF_REGEX = Regex("\\b(pa[-_]tool|PA_BRIDGE_)")

        fun needsToolBridge(command: String): Boolean = BRIDGE_REF_REGEX.containsMatchIn(command)

        fun wrapCommandWithPrelude(command: String, port: Int, token: String): String {
            val prelude = """
                PA_BRIDGE_PORT='$port'
                PA_BRIDGE_TOKEN='$token'
                pa_tool() {
                  if [ "${'$'}1" = "--list" ]; then
                    if command -v curl >/dev/null 2>&1; then
                      _pa_resp="${'$'}(curl -sS --max-time 10 -w '\n%{http_code}' -H "X-PA-Token: ${'$'}PA_BRIDGE_TOKEN" "http://127.0.0.1:${'$'}PA_BRIDGE_PORT/tools")"
                      _pa_code="${'$'}(printf '%s' "${'$'}_pa_resp" | tail -n 1)"
                      printf '%s\n' "${'$'}_pa_resp" | sed '${'$'}d'
                      [ "${'$'}_pa_code" = "200" ]
                      return ${'$'}?
                    else
                      _pa_raw="${'$'}(printf 'GET /tools HTTP/1.1\r\nHost: 127.0.0.1\r\nX-PA-Token: %s\r\nConnection: close\r\n\r\n' "${'$'}PA_BRIDGE_TOKEN" | nc 127.0.0.1 "${'$'}PA_BRIDGE_PORT" | tr -d '\r')"
                      _pa_status="${'$'}(printf '%s\n' "${'$'}_pa_raw" | head -n 1)"
                      printf '%s\n' "${'$'}_pa_raw" | sed '1,/^${'$'}/d'
                      case "${'$'}_pa_status" in *" 200 "*) return 0 ;; *) return 1 ;; esac
                    fi
                  fi
                  _pa_name="${'$'}1"
                  _pa_args="${'$'}{2:-{}}"
                  if [ -z "${'$'}_pa_name" ]; then
                    echo "usage: pa-tool <tool_name> '<json_args>' | pa-tool --list" >&2
                    return 1
                  fi
                  if command -v curl >/dev/null 2>&1; then
                    _pa_resp="${'$'}(printf '%s' "${'$'}_pa_args" | curl -sS --max-time 25 -w '\n%{http_code}' -X POST -H "X-PA-Token: ${'$'}PA_BRIDGE_TOKEN" -H "X-PA-Tool: ${'$'}_pa_name" -H "Content-Type: application/json" --data-binary @- "http://127.0.0.1:${'$'}PA_BRIDGE_PORT/tool")"
                    _pa_code="${'$'}(printf '%s' "${'$'}_pa_resp" | tail -n 1)"
                    printf '%s\n' "${'$'}_pa_resp" | sed '${'$'}d'
                    [ "${'$'}_pa_code" = "200" ]
                    return ${'$'}?
                  else
                    _pa_len="${'$'}(printf '%s' "${'$'}_pa_args" | wc -c | tr -d ' ')"
                    _pa_raw="${'$'}({ printf 'POST /tool HTTP/1.1\r\nHost: 127.0.0.1\r\nX-PA-Token: %s\r\nX-PA-Tool: %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n' "${'$'}PA_BRIDGE_TOKEN" "${'$'}_pa_name" "${'$'}_pa_len"; printf '%s' "${'$'}_pa_args"; } | nc 127.0.0.1 "${'$'}PA_BRIDGE_PORT" | tr -d '\r')"
                    _pa_status="${'$'}(printf '%s\n' "${'$'}_pa_raw" | head -n 1)"
                    printf '%s\n' "${'$'}_pa_raw" | sed '1,/^${'$'}/d'
                    case "${'$'}_pa_status" in *" 200 "*) return 0 ;; *) return 1 ;; esac
                  fi
                }
                eval 'pa-tool() { pa_tool "${'$'}@"; }' 2>/dev/null || true
            """.trimIndent()
            return "$prelude\n$command"
        }

        private fun generateTokenHex(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format("%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }
    }
}
