package com.pocketagent.tools.media

import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.media.FfmpegCommandHelper
import com.pocketagent.core.media.FfmpegEngine
import com.pocketagent.core.media.FfmpegExecResult
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.system.LocalShellTool
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FfmpegToolTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeFfmpegEngine(
        private val createOutputOnRun: Boolean = true
    ) : FfmpegEngine {
        var lastMode: String? = null
        var lastArgs: List<String> = emptyList()

        override suspend fun executeFfmpeg(
            args: List<String>,
            timeoutSec: Int,
            onProgress: (suspend (String) -> Unit)?
        ): FfmpegExecResult {
            lastMode = "ffmpeg"
            lastArgs = args
            onProgress?.invoke("正在处理音视频 · 50% (00:05/00:10)…")
            if (createOutputOnRun && args.isNotEmpty()) {
                val out = File(args.last())
                out.parentFile?.mkdirs()
                out.writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03))
            }
            return FfmpegExecResult(0, true, "done", 320L)
        }

        override suspend fun executeFfprobe(args: List<String>, timeoutSec: Int): FfmpegExecResult {
            lastMode = "ffprobe"
            lastArgs = args
            return FfmpegExecResult(0, true, """{"format":{"duration":"12.5"}}""", 50L)
        }
    }

    @Test
    fun commandHelper_tokenizesSafelyBlocksShellMetaAndNormalizesPaths() {
        assertTrue(FfmpegCommandHelper.looksLikeFfmpegShellCommand("ffmpeg -i a.mp4 out.mp3"))
        assertTrue(FfmpegCommandHelper.looksLikeFfmpegShellCommand("  FFPROBE input.mp4"))
        assertFalse(FfmpegCommandHelper.looksLikeFfmpegShellCommand("pa-tool run_ffmpeg '{}'"))

        val tokens = FfmpegCommandHelper.tokenizeArgs(
            """ffmpeg -i "/sdcard/Download/my video.mp4" -vn -c:a libmp3lame -q:a 2 "out song.mp3""""
        ).getOrThrow()
        assertEquals("-i", tokens[0])
        assertEquals("/sdcard/Download/my video.mp4", tokens[1])
        assertEquals("out song.mp3", tokens.last())

        assertTrue(FfmpegCommandHelper.tokenizeArgs("-i a.mp4; rm -rf /").isFailure)
        assertTrue(FfmpegCommandHelper.tokenizeArgs("-i a.mp4 | grep foo").isFailure)
        assertTrue(FfmpegCommandHelper.tokenizeArgs("-i a.mp4 && echo hi").isFailure)
        assertTrue(FfmpegCommandHelper.tokenizeArgs("-i $(whoami).mp4 out.mp3").isFailure)
        assertTrue(FfmpegCommandHelper.tokenizeArgs("-i \"unclosed").isFailure)

        val analysis = FfmpegCommandHelper.analyzeAndNormalize(
            mode = "ffmpeg",
            rawArgs = tokens,
            defaultOutputDir = "/storage/emulated/0/Documents/PocketAgent/Sandbox",
            expandShortcut = { it.replace("/sdcard/", "/storage/emulated/0/") }
        )
        assertFalse(analysis.isReadOnly)
        assertEquals(listOf("/storage/emulated/0/Download/my video.mp4"), analysis.inputPaths)
        assertEquals(listOf("/storage/emulated/0/Documents/PocketAgent/Sandbox/out song.mp3"), analysis.outputPaths)

        val probeAnalysis = FfmpegCommandHelper.analyzeAndNormalize(
            mode = "ffprobe",
            rawArgs = listOf("-v", "error", "-show_format", "/storage/emulated/0/Download/a.mp4"),
            defaultOutputDir = "/storage/emulated/0/Documents/PocketAgent/Sandbox"
        )
        assertTrue(probeAnalysis.isReadOnly)
        assertEquals(listOf("/storage/emulated/0/Download/a.mp4"), probeAnalysis.inputPaths)
        assertTrue(probeAnalysis.outputPaths.isEmpty())

        val versionAnalysis = FfmpegCommandHelper.analyzeAndNormalize(
            mode = "ffmpeg",
            rawArgs = listOf("-version"),
            defaultOutputDir = "/storage/emulated/0/Documents/PocketAgent/Sandbox"
        )
        assertTrue(versionAnalysis.isReadOnly)

        assertEquals(12_500L, FfmpegCommandHelper.parseDurationMsFromFfprobe("12.5"))
        assertEquals(12_500L, FfmpegCommandHelper.parseDurationMsFromFfprobe("""{"format":{"duration":"12.5"}}"""))
        assertEquals(90_500L, FfmpegCommandHelper.parseDurationMsFromFfprobe("Duration: 00:01:30.50, start: 0.0"))
        assertTrue(FfmpegCommandHelper.formatProgressHint(38_000L, 90_000L, 4.2).contains("42%"))
        assertTrue(FfmpegCommandHelper.formatProgressHint(18_000L, null, null).contains("00:18"))
    }

    @Test
    fun ffmpegTool_validatesPathsTracksOutputsAndChecksPolicy() = runTest {
        val root = tempFolder.newFolder("storage")
        val sandbox = File(root, "Documents/PocketAgent/Sandbox").apply { mkdirs() }
        val inputFile = File(root, "Download/demo.mp4").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val validator = PathSecurityValidator(
            allowedRootPath = root.absolutePath,
            sandboxRootPath = sandbox.absolutePath
        )
        val engine = FakeFfmpegEngine()
        val createdFiles = mutableListOf<File>()
        val tool = FfmpegTool(
            engine = engine,
            pathValidator = validator,
            onMediaFileCreated = { createdFiles += it }
        )

        // Read-only ffprobe check
        val probeArgs = buildJsonObject {
            put("mode", "ffprobe")
            put("arguments", "-v error -show_format \"${inputFile.absolutePath}\"")
        }
        assertEquals(RiskLevel.READ_ONLY, tool.evaluateRiskLevel(probeArgs))
        assertTrue(PrivacyShield.isToolExposedInMode(tool, ExecutionMode.CHAT_READ_ONLY, false))
        assertTrue(PrivacyShield.isToolActionAllowedInChatReadOnly(tool, probeArgs))
        assertFalse(PrivacyShield.isSensitiveMutationWhenTainted(tool, probeArgs))
        val probeRes = tool.execute(probeArgs)
        assertTrue(probeRes.success)
        assertTrue(probeRes.content.contains("12.5"))

        // Missing input fails cleanly
        val missingRes = tool.execute(
            buildJsonObject {
                put("arguments", "-i \"${File(root, "Download/missing.mp4").absolutePath}\" out.mp3")
            }
        )
        assertFalse(missingRes.success)
        assertTrue(missingRes.content.contains("不存在"))

        // Transcode relative output -> lands in sandbox and fires media scanner callback
        val convertArgs = buildJsonObject {
            put("arguments", "-i \"${inputFile.absolutePath}\" -vn -c:a libmp3lame -q:a 2 \"converted.mp3\"")
            put("timeoutSec", 60)
        }
        assertEquals(RiskLevel.SAFE_WRITE, tool.evaluateRiskLevel(convertArgs))
        assertFalse(PrivacyShield.isToolActionAllowedInChatReadOnly(tool, convertArgs))
        assertTrue(PrivacyShield.isSensitiveMutationWhenTainted(tool, convertArgs))
        assertTrue(tool.description.contains("libopenh264"))
        assertTrue(tool.isOutputOnlyInsideSandbox(convertArgs))
        assertEquals(75_000L, tool.executionTimeoutMs(convertArgs, 30_000L))

        val convertRes = tool.execute(convertArgs)
        assertTrue(convertRes.success)
        val expectedOut = File(sandbox, "converted.mp3")
        assertTrue(expectedOut.exists())
        assertEquals(expectedOut.canonicalPath, File(convertRes.uiMetadata["exportedPath"]!!).canonicalPath)
        assertTrue(convertRes.content.contains("![音频说明](${expectedOut.absolutePath})"))
        assertEquals(1, createdFiles.size)

        // LocalShellTool redirects raw ffmpeg/ffprobe calls to run_ffmpeg
        val shellTool = LocalShellTool(pathValidator = validator)
        val redirect = shellTool.execute(buildJsonObject { put("command", "ffmpeg -i a.mp4 out.mp3") })
        assertFalse(redirect.success)
        assertTrue(redirect.content.contains("run_ffmpeg"))
        val redirectProbe = shellTool.execute(buildJsonObject { put("command", "ffprobe a.mp4") })
        assertFalse(redirectProbe.success)
        assertTrue(redirectProbe.content.contains("run_ffmpeg"))
    }
}
