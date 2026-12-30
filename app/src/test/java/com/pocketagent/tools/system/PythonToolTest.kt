package com.pocketagent.tools.system

import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.TurnPrivacyGrant
import com.pocketagent.core.python.PythonCodeGuard
import com.pocketagent.core.python.PythonEngine
import com.pocketagent.core.python.PythonExecRequest
import com.pocketagent.core.python.PythonExecResult
import com.pocketagent.tools.file.PathSecurityValidator
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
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

class PythonToolTest {

    @Test
    fun looksLikePythonShellCommand_detectsPythonAndPipOnly() {
        assertTrue(PythonCodeGuard.looksLikePythonShellCommand("python -c 'print(1)'"))
        assertTrue(PythonCodeGuard.looksLikePythonShellCommand("python3 script.py"))
        assertTrue(PythonCodeGuard.looksLikePythonShellCommand("python3.12 -m json.tool"))
        assertTrue(PythonCodeGuard.looksLikePythonShellCommand("pip install pillow"))
        assertTrue(PythonCodeGuard.looksLikePythonShellCommand("pip3 list"))
        assertFalse(PythonCodeGuard.looksLikePythonShellCommand("echo python"))
        assertFalse(PythonCodeGuard.looksLikePythonShellCommand("ls -la"))
    }

    @Test
    fun validate_blocksBridgeAndSelfTamperingEvenInMode4_andEnforcesPrivacyInMode3() {
        val sandbox = "/storage/emulated/0/Documents/PocketAgent/Sandbox"
        val privDirs = setOf("/storage/emulated/0/Documents/Private")
        val mode3 = TurnPrivacyGrant(ExecutionMode.AUTO_DECIDE, emptySet())
        val mode4 = TurnPrivacyGrant(ExecutionMode.UNRESTRICTED, emptySet())

        // Always blocked in ALL modes including UNRESTRICTED
        listOf(
            "import java",
            "from java import jclass",
            "from android.os import Build",
            "import com.pocketagent.data.prefs",
            "from chaquopy import foo",
            "__import__('java')",
            "open('/data/data/com.pocketagent/files/datastore/pocket_agent_settings.preferences_pb')",
            "print('pocket_agent_settings')",
            "print('pocket_agent.db')",
            "os.system('run-as com.pocketagent id')",
            "cmd = 'pm grant com.pocketagent android.permission.READ_SMS'",
            "cmd = 'settings put secure enabled_accessibility_services \"\"'"
        ).forEach { code ->
            assertNotNull("Mode 3 must block: $code", PythonCodeGuard.validate(code, sandbox, privDirs, mode3))
            assertNotNull("Mode 4 must block: $code", PythonCodeGuard.validate(code, sandbox, privDirs, mode4))
        }

        // Mode 3 blocks secrets, privacy dirs, system paths; Mode 4 permits business paths
        assertNotNull(PythonCodeGuard.validate("open('.env').read()", sandbox, privDirs, mode3))
        assertNull(PythonCodeGuard.validate("open('.env').read()", sandbox, privDirs, mode4))
        assertNotNull(PythonCodeGuard.validate("open('/storage/emulated/0/Documents/Private/a.txt')", sandbox, privDirs, mode3))
        assertNull(PythonCodeGuard.validate("open('/storage/emulated/0/Documents/Private/a.txt')", sandbox, privDirs, mode4))
        assertNotNull(PythonCodeGuard.validate("open('/system/build.prop')", sandbox, privDirs, mode3))
        assertNull(PythonCodeGuard.validate("open('/system/build.prop')", sandbox, privDirs, mode4))
        assertNull(PythonCodeGuard.validate("print(1 + 2)", sandbox, privDirs, mode3))
        assertNull(
            PythonCodeGuard.validate(
                "open('/storage/emulated/0/Documents/Private/a.txt')",
                sandbox,
                privDirs,
                TurnPrivacyGrant(ExecutionMode.UNRESTRICTED, setOf(PrivacyScope.PRIVACY_DIRECTORY))
            )
        )
    }

    @Test
    fun evaluateRiskLevel_andIsSandboxOnly_classifyAccurately() {
        val sandbox = "/tmp/pa_py_sandbox"
        assertEquals(RiskLevel.SAFE_WRITE, PythonCodeGuard.evaluateRiskLevel("import numpy as np\nprint(np.mean([1,2,3]))"))
        assertEquals(RiskLevel.CONFIRM_REQUIRED, PythonCodeGuard.evaluateRiskLevel("import shutil\nshutil.rmtree('a')"))
        assertEquals(RiskLevel.CONFIRM_REQUIRED, PythonCodeGuard.evaluateRiskLevel("import os\nos.remove('a.txt')"))
        assertEquals(RiskLevel.CONFIRM_REQUIRED, PythonCodeGuard.evaluateRiskLevel("import subprocess\nsubprocess.run(['ls'])"))

        assertTrue(PythonCodeGuard.isSandboxOnly("print('hi')\nopen('out.txt', 'w').write('ok')", sandbox, sandbox))
        assertFalse(PythonCodeGuard.isSandboxOnly("open('../outside.txt')", sandbox, sandbox))
        assertFalse(PythonCodeGuard.isSandboxOnly("open('/storage/emulated/0/Download/a.pdf')", sandbox, sandbox))
        assertFalse(PythonCodeGuard.isSandboxOnly("import requests\nrequests.get('https://example.com')", sandbox, sandbox))
        assertFalse(PythonCodeGuard.isSandboxOnly("from urllib.request import urlopen", sandbox, sandbox))
        assertFalse(PythonCodeGuard.isSandboxOnly("import os\nos.remove('a.txt')", sandbox, sandbox))
    }

    @Test
    fun execute_redactsOutput_registersMedia_andHandlesTimeout() = runTest {
        val tempDir = Files.createTempDirectory("pa_python_tool_test").toFile()
        try {
            val validator = PathSecurityValidator(
                allowedRootPath = tempDir.absolutePath,
                sandboxRootPath = tempDir.absolutePath
            )
            val createdImg = File(tempDir, "chart.png").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val scanned = mutableListOf<File>()
            var lastReq: PythonExecRequest? = null
            var scripted = PythonExecResult(
                exitCode = 0,
                success = true,
                stdout = "api_key=sk-1234567890abcdef1234 done",
                stderr = "",
                createdFiles = listOf(createdImg.absolutePath),
                durationMs = 240L
            )
            val fakeEngine = object : PythonEngine {
                override suspend fun execute(request: PythonExecRequest): PythonExecResult {
                    lastReq = request
                    return scripted
                }
            }
            val tool = PythonTool(
                engine = fakeEngine,
                pathValidator = validator,
                onMediaFileCreated = { scanned += it }
            )

            val okRes = tool.execute(buildJsonObject {
                put("code", "print('hello')")
                put("args", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("--fast")) })
                put("timeoutSec", 45)
            })
            assertTrue(okRes.success)
            assertEquals(listOf("--fast"), lastReq?.args)
            assertEquals(45, lastReq?.timeoutSec)
            assertFalse(okRes.content.contains("sk-1234567890abcdef1234"))
            assertTrue(okRes.content.contains("隐私护盾已屏蔽"))
            assertTrue(okRes.content.contains("![简短说明](${createdImg.absolutePath})"))
            assertEquals(createdImg.absolutePath, okRes.uiMetadata["inlineImagePath"])
            assertEquals(createdImg.absolutePath, okRes.uiMetadata["exportedPath"])
            assertEquals(listOf(createdImg), scanned)

            scripted = PythonExecResult(
                exitCode = 124,
                success = false,
                stdout = "",
                stderr = "脚本执行超时，已强制中断。",
                durationMs = 30_000L,
                timedOut = true
            )
            val timeoutRes = tool.execute(buildJsonObject {
                put("code", "while True: pass")
            })
            assertFalse(timeoutRes.success)
            assertTrue(timeoutRes.content.contains("超时"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
