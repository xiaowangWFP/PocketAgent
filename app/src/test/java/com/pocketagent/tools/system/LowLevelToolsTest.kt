package com.pocketagent.tools.system

import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.TurnPrivacyGrant
import com.pocketagent.tools.file.PathSecurityValidator
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LowLevelToolsTest {

    @Test
    fun localShell_blocksProtectedTargetsSecretsAndDetectsSandboxBoundary() {
        val sandbox = "/tmp/pa_sandbox"
        val privDirs = setOf("/tmp/secret_docs")
        val mode3 = TurnPrivacyGrant(ExecutionMode.AUTO_DECIDE, emptySet())
        val mode4 = TurnPrivacyGrant(ExecutionMode.UNRESTRICTED, emptySet())

        assertNotNull(LocalShellTool.validateShellCommand("cat /system/build.prop", sandbox, sandbox, privDirs, mode3))
        assertNotNull(LocalShellTool.validateShellCommand("ls /data/data/com.pocketagent", sandbox, sandbox, privDirs, mode3))
        assertNotNull(LocalShellTool.validateShellCommand("cat shared_prefs/foo.xml", sandbox, sandbox, privDirs, mode3))
        assertNotNull(LocalShellTool.validateShellCommand("cat .env", sandbox, sandbox, privDirs, mode3))
        assertNotNull(LocalShellTool.validateShellCommand("ls /tmp/secret_docs", sandbox, sandbox, privDirs, mode3))

        assertNull(LocalShellTool.validateShellCommand("cat /system/build.prop", sandbox, sandbox, privDirs, mode4))
        assertNotNull(LocalShellTool.validateShellCommand("ls /data/data/com.pocketagent", sandbox, sandbox, privDirs, mode4))
        assertNotNull(LocalShellTool.validateShellCommand("cat shared_prefs/foo.xml", sandbox, sandbox, privDirs, mode4))
        assertNotNull(LocalShellTool.validateShellCommand("cat pocket_agent_settings.preferences_pb", sandbox, sandbox, privDirs, mode4))
        assertNotNull(LocalShellTool.validateShellCommand("sqlite3 pocket_agent.db", sandbox, sandbox, privDirs, mode4))
        assertNotNull(LocalShellTool.validateShellCommand("run-as com.pocketagent id", sandbox, sandbox, privDirs, mode4))
        assertNotNull(LocalShellTool.validateShellCommand("pm grant com.pocketagent android.permission.READ_SMS", sandbox, sandbox, privDirs, mode4))
        assertNotNull(LocalShellTool.validateShellCommand("settings put secure enabled_accessibility_services ''", sandbox, sandbox, privDirs, mode4))
        assertNull(LocalShellTool.validateShellCommand("cat .env", sandbox, sandbox, privDirs, mode4))
        assertNull(LocalShellTool.validateShellCommand("ls /tmp/secret_docs", sandbox, sandbox, privDirs, mode4))

        assertTrue(LocalShellTool.isSandboxOnlyCommand("ls -la && echo hello > a.txt", sandbox, sandbox))
        assertFalse(LocalShellTool.isSandboxOnlyCommand("cat ../outside.txt", sandbox, sandbox))
        assertFalse(LocalShellTool.isSandboxOnlyCommand("ls /sdcard/Download", sandbox, sandbox))
        assertFalse(LocalShellTool.isSandboxOnlyCommand("ping -c 1 1.1.1.1", sandbox, sandbox))
    }

    @Test
    fun deviceControl_helperCalculationsAreAccurate() {
        assertEquals(0, DeviceControlTool.computeTargetVolume(5, 15, 0, null))
        assertEquals(8, DeviceControlTool.computeTargetVolume(5, 15, 50, null))
        assertEquals(15, DeviceControlTool.computeTargetVolume(5, 15, 120, null))
        assertEquals(7, DeviceControlTool.computeTargetVolume(5, 15, null, 2))
        assertEquals(0, DeviceControlTool.computeTargetVolume(1, 15, null, -5))

        assertEquals(1, DeviceControlTool.clampBrightness(0))
        assertEquals(128, DeviceControlTool.clampBrightness(50))
        assertEquals(255, DeviceControlTool.clampBrightness(100))

        assertEquals(15_000, DeviceControlTool.clampTimeoutMs(5))
        assertEquals(60_000, DeviceControlTool.clampTimeoutMs(60))
        assertEquals(1_800_000, DeviceControlTool.clampTimeoutMs(9999))
    }

    @Test
    fun androidIntent_buildMapUriFormatsAllProviders() {
        assertTrue(AndroidIntentTool.buildMapUri("天安门", "transit", "amap").startsWith("amapuri://route/plan/?dname="))
        assertTrue(AndroidIntentTool.buildMapUri("天安门", "transit", "amap").contains("t=1"))
        assertTrue(AndroidIntentTool.buildMapUri("西湖", "walking", "baidu").startsWith("baidumap://map/direction?destination="))
        assertTrue(AndroidIntentTool.buildMapUri("西湖", "walking", "baidu").contains("mode=walking"))
        assertTrue(AndroidIntentTool.buildMapUri("上海虹桥", "driving", "geo").startsWith("geo:0,0?q="))
    }

    @Test
    fun localShell_delegatesToInjectedShellBackendWithRedactionTimeoutAndExitCode() = runTest {
        val tempDir = Files.createTempDirectory("pa_shell_test").toFile()
        try {
            val validator = PathSecurityValidator(
                allowedRootPath = tempDir.absolutePath,
                sandboxRootPath = tempDir.absolutePath
            )
            var lastCmd: String? = null
            var lastDir: File? = null
            var lastTimeout = -1
            var scripted = ShellExecutionResult(exitCode = 0, output = "api_key=sk-1234567890abcdef1234 ok")

            val fakeBackend = object : ShellBackend {
                override val name = "fake_shizuku"
                override val isPrivileged = true
                override suspend fun execute(command: String, workingDir: File, timeoutSec: Int): ShellExecutionResult {
                    lastCmd = command
                    lastDir = workingDir
                    lastTimeout = timeoutSec
                    return scripted
                }
            }
            val tool = LocalShellTool(
                pathValidator = validator,
                backendProvider = { fakeBackend }
            )

            // Success + PrivacyShield redaction
            val resOk = tool.execute(buildJsonObject {
                put("command", "echo test")
                put("timeoutSec", 7)
            })
            assertTrue(resOk.success)
            assertEquals("echo test", lastCmd)
            assertEquals(tempDir.canonicalPath, lastDir?.canonicalPath)
            assertEquals(7, lastTimeout)
            assertTrue(resOk.content.contains("backend=fake_shizuku"))
            assertFalse(resOk.content.contains("sk-1234567890abcdef1234"))
            assertTrue(resOk.content.contains("隐私护盾已屏蔽"))
            assertFalse(tool.isSandboxOnlyArgs(buildJsonObject { put("command", "ls") }))

            // Privileged command risk classification
            assertEquals(
                RiskLevel.CONFIRM_REQUIRED,
                tool.evaluateRiskLevel(buildJsonObject { put("command", "pm uninstall com.example.app") })
            )
            assertEquals(
                RiskLevel.CONFIRM_REQUIRED,
                tool.evaluateRiskLevel(buildJsonObject { put("command", "settings put global animator_duration_scale 0") })
            )
            assertEquals(
                RiskLevel.CONFIRM_REQUIRED,
                tool.evaluateRiskLevel(buildJsonObject { put("command", "am force-stop com.example.app") })
            )
            assertEquals(
                RiskLevel.SAFE_WRITE,
                tool.evaluateRiskLevel(buildJsonObject { put("command", "pm list packages") })
            )

            // Non-zero exit code
            scripted = ShellExecutionResult(exitCode = 2, output = "file missing")
            val resFail = tool.execute(buildJsonObject { put("command", "ls missing") })
            assertFalse(resFail.success)
            assertTrue(resFail.content.contains("exit=2"))
            assertTrue(resFail.content.contains("file missing"))

            // Timeout
            scripted = ShellExecutionResult(exitCode = -1, output = "partial", timedOut = true)
            val resTimeout = tool.execute(buildJsonObject {
                put("command", "sleep 20")
                put("timeoutSec", 3)
            })
            assertFalse(resTimeout.success)
            assertTrue(resTimeout.content.contains("超时"))

            // Per-tool executionTimeoutMs honors timeoutSec up to 120s
            assertEquals(100_000L, tool.executionTimeoutMs(buildJsonObject { put("timeoutSec", 90) }, 30_000L))
            assertEquals(130_000L, tool.executionTimeoutMs(buildJsonObject { put("timeoutSec", 300) }, 30_000L))
            assertEquals(30_000L, tool.executionTimeoutMs(buildJsonObject { put("timeoutSec", 5) }, 30_000L))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun localShell_readerSwallowsInterruptedIoExceptionWithoutUncaughtCrash() {
        val stream = object : java.io.InputStream() {
            private var reads = 0
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (reads == 0) {
                    reads++
                    val bytes = "hello\n".toByteArray(Charsets.UTF_8)
                    val count = minOf(len, bytes.size)
                    System.arraycopy(bytes, 0, b, off, count)
                    return count
                }
                throw java.io.InterruptedIOException("read interrupted by close() on another thread")
            }
        }
        val outputBuffer = StringBuilder()
        var uncaught: Throwable? = null
        val thread = Thread {
            LocalShellTool.readStreamBoundedSafely(stream, outputBuffer)
        }.apply {
            isDaemon = true
            setUncaughtExceptionHandler { _, e -> uncaught = e }
            start()
        }
        thread.join(2_000L)
        assertFalse(thread.isAlive)
        assertNull(uncaught)
        assertEquals("hello\n", outputBuffer.toString())
    }

    @Test
    fun shizukuShellUserService_wireFormatRoundTripsAndHandlesMalformedInput() {
        val okEncoded = ShizukuShellUserService.encodeExecWireFormat(0, false, "uid=2000(shell)\nline2")
        val okDecoded = ShizukuShellUserService.decodeExecWireFormat(okEncoded)
        assertEquals(0, okDecoded.exitCode)
        assertFalse(okDecoded.timedOut)
        assertEquals("uid=2000(shell)\nline2", okDecoded.output)

        val errEncoded = ShizukuShellUserService.encodeExecWireFormat(127, false, "not found")
        val errDecoded = ShizukuShellUserService.decodeExecWireFormat(errEncoded)
        assertEquals(127, errDecoded.exitCode)
        assertFalse(errDecoded.timedOut)
        assertEquals("not found", errDecoded.output)

        val timeoutEncoded = ShizukuShellUserService.encodeExecWireFormat(-1, true, "partial")
        val timeoutDecoded = ShizukuShellUserService.decodeExecWireFormat(timeoutEncoded)
        assertEquals(-1, timeoutDecoded.exitCode)
        assertTrue(timeoutDecoded.timedOut)
        assertEquals("partial", timeoutDecoded.output)

        val malformed1 = ShizukuShellUserService.decodeExecWireFormat("oops")
        assertEquals(-1, malformed1.exitCode)
        assertEquals("oops", malformed1.output)

        val malformed2 = ShizukuShellUserService.decodeExecWireFormat("abc\n0\nhello")
        assertEquals(-1, malformed2.exitCode)

        val malformed3 = ShizukuShellUserService.decodeExecWireFormat("0\n9\nhello")
        assertEquals(-1, malformed3.exitCode)
    }

    @Test
    fun localShell_loopbackBridgeInjection_worksMidExecutionAndClosesAfterwards() = runTest {
        val sandbox = "/tmp/pa_sandbox"
        assertTrue(LoopbackToolBridge.needsToolBridge("""pa-tool device_control '{"action":"set_torch"}'"""))
        assertTrue(LoopbackToolBridge.needsToolBridge("""pa_tool --list"""))
        assertFalse(LoopbackToolBridge.needsToolBridge("ls -la"))
        assertFalse(LocalShellTool.isSandboxOnlyCommand("""pa-tool device_control '{}'""", sandbox, sandbox))

        val tempDir = Files.createTempDirectory("pa_bridge_shell_test").toFile()
        try {
            val validator = PathSecurityValidator(
                allowedRootPath = tempDir.absolutePath,
                sandboxRootPath = tempDir.absolutePath
            )
            val torchTool = object : com.pocketagent.tools.AgentTool {
                override val name = "device_control"
                override val description = "torch"
                override val parametersSchema = buildJsonObject { put("type", "object") }
                override val riskLevel = RiskLevel.SAFE_WRITE
                override suspend fun execute(
                    args: kotlinx.serialization.json.JsonObject,
                    approvedSelection: Set<String>?
                ) = com.pocketagent.tools.ToolResult(true, "torch_ok")
            }
            var capturedPort = -1
            var capturedToken = ""
            val fakeBackend = object : ShellBackend {
                override val name = "fake_shizuku"
                override val isPrivileged = true
                override suspend fun execute(command: String, workingDir: File, timeoutSec: Int): ShellExecutionResult {
                    capturedPort = Regex("PA_BRIDGE_PORT='(\\d+)'").find(command)?.groupValues?.get(1)?.toInt() ?: -1
                    capturedToken = Regex("PA_BRIDGE_TOKEN='([a-f0-9]+)'").find(command)?.groupValues?.get(1).orEmpty()
                    assertTrue(capturedPort > 0)
                    assertEquals(64, capturedToken.length)
                    val conn = (java.net.URL("http://127.0.0.1:$capturedPort/tool").openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "POST"
                        doOutput = true
                        setRequestProperty("X-PA-Token", capturedToken)
                        setRequestProperty("X-PA-Tool", "device_control")
                        setRequestProperty("Content-Type", "application/json")
                    }
                    conn.outputStream.use { it.write("""{"action":"set_torch","enabled":true}""".toByteArray(Charsets.UTF_8)) }
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val code = conn.responseCode
                    conn.disconnect()
                    return ShellExecutionResult(exitCode = if (code == 200) 0 else 1, output = body)
                }
            }

            val tool = LocalShellTool(
                pathValidator = validator,
                backendProvider = { fakeBackend },
                bridgeFactory = { grant ->
                    LoopbackToolBridge(
                        DefaultToolBridgeDispatcher(
                            toolLookup = { if (it == "device_control") torchTool else null },
                            listToolNames = { listOf("device_control") },
                            grant = grant,
                            privacyDirectories = emptySet(),
                            phoneUseEnabled = false
                        )
                    )
                }
            )
            val res = tool.execute(buildJsonObject {
                put("command", """pa-tool device_control '{"action":"set_torch","enabled":true}'""")
            })
            assertTrue(res.success)
            assertTrue(res.content.contains("torch_ok"))

            // Bridge must be closed after execute() returns
            var closed = false
            try {
                java.net.URL("http://127.0.0.1:$capturedPort/tools").openConnection().apply {
                    connectTimeout = 1_000
                    readTimeout = 1_000
                    setRequestProperty("X-PA-Token", capturedToken)
                }.getInputStream().close()
            } catch (_: java.io.IOException) {
                closed = true
            }
            assertTrue(closed)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
