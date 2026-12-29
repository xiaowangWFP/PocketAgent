package com.pocketagent.tools.browser

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebBrowserToolTest {

    private class FakeBrowserBackend : MiniBrowserBackend {
        val calls = mutableListOf<String>()

        override suspend fun search(query: String, engine: String?, maxChars: Int): ToolResult {
            calls += "search:$query:${engine ?: "bing"}:$maxChars"
            return ToolResult(true, "search_ok", mapOf("browserUrl" to "https://cn.bing.com/search?q=$query"))
        }

        override suspend fun open(url: String, maxChars: Int): ToolResult {
            calls += "open:$url:$maxChars"
            return ToolResult(true, "open_ok")
        }

        override suspend fun readPage(startOffset: Int, maxChars: Int): ToolResult {
            calls += "read_page:$startOffset:$maxChars"
            return ToolResult(true, "read_ok")
        }

        override suspend fun click(elementId: Int, maxChars: Int): ToolResult {
            calls += "click:$elementId:$maxChars"
            return ToolResult(true, "click_ok")
        }

        override suspend fun type(elementId: Int, text: String, submit: Boolean, maxChars: Int): ToolResult {
            calls += "type:$elementId:$text:$submit:$maxChars"
            return ToolResult(true, "type_ok")
        }

        override suspend fun scroll(direction: String, maxChars: Int): ToolResult {
            calls += "scroll:$direction"
            return ToolResult(true, "scroll_ok")
        }

        override suspend fun goBack(maxChars: Int): ToolResult = ToolResult(true, "back_ok")
        override suspend fun goForward(maxChars: Int): ToolResult = ToolResult(true, "forward_ok")
        override suspend fun reload(maxChars: Int): ToolResult = ToolResult(true, "reload_ok")
        override suspend fun show(url: String?): ToolResult {
            calls += "show:${url ?: ""}"
            return ToolResult(true, "show_ok")
        }
        override suspend fun hide(): ToolResult = ToolResult(true, "hide_ok")
        override suspend fun status(): ToolResult = ToolResult(true, "{}")
        override suspend fun download(
            url: String,
            fileName: String?,
            waitForCompletion: Boolean,
            waitSec: Int
        ): ToolResult {
            calls += "download:$url:${fileName ?: ""}:$waitForCompletion:$waitSec"
            return ToolResult(true, "dl_ok")
        }
        override suspend fun downloadStatus(downloadId: Long, waitSec: Int): ToolResult {
            calls += "download_status:$downloadId:$waitSec"
            return ToolResult(true, "status_ok")
        }
        override suspend fun screenshotVision(prompt: String?): ToolResult {
            calls += "shot:${prompt ?: ""}"
            return ToolResult(true, "shot_ok")
        }
    }

    @Test
    fun webBrowserTool_dispatchesActions_blocksBadUrls_andSetsRiskLevels() = runTest {
        val backend = FakeBrowserBackend()
        val tool = WebBrowserTool(backend)

        assertEquals(RiskLevel.READ_ONLY, tool.evaluateRiskLevel(buildJsonObject { put("action", "search") }))
        assertEquals(RiskLevel.READ_ONLY, tool.evaluateRiskLevel(buildJsonObject { put("action", "open") }))
        assertEquals(RiskLevel.SAFE_WRITE, tool.evaluateRiskLevel(buildJsonObject { put("action", "click") }))
        assertEquals(RiskLevel.SAFE_WRITE, tool.evaluateRiskLevel(buildJsonObject { put("action", "type") }))

        val searchRes = tool.execute(buildJsonObject {
            put("action", "search")
            put("query", "DeepSeek")
        })
        assertTrue(searchRes.success)
        assertTrue(backend.calls.contains("search:DeepSeek:bing:3500"))

        val badOpen = tool.execute(buildJsonObject {
            put("action", "open")
            put("url", "file:///storage/emulated/0/Download/a.txt")
        })
        assertFalse(badOpen.success)
        assertTrue(backend.calls.none { it.startsWith("open:") })

        val goodOpen = tool.execute(buildJsonObject {
            put("action", "open")
            put("url", "example.com")
            put("maxChars", 99_999)
        })
        assertTrue(goodOpen.success)
        assertTrue(backend.calls.contains("open:https://example.com:8000"))

        val typeRes = tool.execute(buildJsonObject {
            put("action", "type")
            put("elementId", 2)
            put("text", "hello")
            put("submit", true)
        })
        assertTrue(typeRes.success)
        assertTrue(backend.calls.contains("type:2:hello:true:3500"))

        val dlDefaultArgs = buildJsonObject {
            put("action", "download")
            put("url", "https://example.com/app.apk")
            put("fileName", "app.apk")
        }
        assertEquals(135_000L, tool.executionTimeoutMs(dlDefaultArgs, 30_000L))
        val dlDefault = tool.execute(dlDefaultArgs)
        assertTrue(dlDefault.success)
        assertTrue(backend.calls.contains("download:https://example.com/app.apk:app.apk:true:120"))

        val dlNoWaitArgs = buildJsonObject {
            put("action", "download")
            put("url", "https://example.com/app.apk")
            put("waitForCompletion", false)
        }
        assertEquals(30_000L, tool.executionTimeoutMs(dlNoWaitArgs, 30_000L))
        assertTrue(tool.execute(dlNoWaitArgs).success)
        assertTrue(backend.calls.contains("download:https://example.com/app.apk::false:120"))

        val statusBad = tool.execute(buildJsonObject {
            put("action", "download_status")
            put("downloadId", 0)
        })
        assertFalse(statusBad.success)

        val statusWaitArgs = buildJsonObject {
            put("action", "download_status")
            put("downloadId", 745)
            put("waitSec", 60)
        }
        assertEquals(RiskLevel.READ_ONLY, tool.evaluateRiskLevel(statusWaitArgs))
        assertEquals(75_000L, tool.executionTimeoutMs(statusWaitArgs, 30_000L))
        assertEquals(30_000L, tool.executionTimeoutMs(buildJsonObject { put("action", "download_status"); put("downloadId", 745) }, 30_000L))
        assertTrue(tool.execute(statusWaitArgs).success)
        assertTrue(backend.calls.contains("download_status:745:60"))
    }

    @Test
    fun downloadStatusFormatter_formatsProgressHintsAndResultsAcrossStatuses() {
        val running = DownloadProgressSnapshot(
            downloadId = 101L,
            status = DownloadTaskStatus.RUNNING,
            bytesDownloaded = 21_500_000L,
            totalBytes = 50_000_000L,
            title = "cmfa.apk"
        )
        val hint = DownloadStatusFormatter.formatProgressHint("cmfa.apk", running)
        assertTrue(hint.contains("43%"))
        assertTrue(hint.contains("cmfa.apk"))

        val runningRes = DownloadStatusFormatter.formatToolResult(running, "cmfa.apk")
        assertTrue(runningRes.success)
        assertTrue(runningRes.content.contains("download_status"))
        assertTrue(runningRes.content.contains("101"))

        val success = running.copy(
            status = DownloadTaskStatus.SUCCESSFUL,
            bytesDownloaded = 50_000_000L,
            localPath = "/storage/emulated/0/Download/cmfa.apk"
        )
        val okRes = DownloadStatusFormatter.formatToolResult(success, "cmfa.apk")
        assertTrue(okRes.success)
        assertTrue(okRes.content.contains("SUCCESSFUL"))
        assertTrue(okRes.content.contains("/storage/emulated/0/Download/cmfa.apk"))

        val failed = DownloadProgressSnapshot(
            downloadId = 102L,
            status = DownloadTaskStatus.FAILED,
            reasonText = "服务器返回 HTTP 404"
        )
        val failRes = DownloadStatusFormatter.formatToolResult(failed, "missing.apk")
        assertFalse(failRes.success)
        assertTrue(failRes.content.contains("HTTP 404"))

        val paused = DownloadProgressSnapshot(
            downloadId = 103L,
            status = DownloadTaskStatus.PAUSED,
            bytesDownloaded = 0L,
            reasonText = "等待网络恢复"
        )
        val pausedNormal = DownloadStatusFormatter.formatToolResult(paused, "a.apk", stalledPaused = false)
        assertTrue(pausedNormal.success)
        assertTrue(pausedNormal.content.contains("download_status"))
        val pausedStalled = DownloadStatusFormatter.formatToolResult(paused, "a.apk", stalledPaused = true)
        assertFalse(pausedStalled.success)
        assertTrue(pausedStalled.content.contains("暂停状态"))

        val notFound = DownloadProgressSnapshot(downloadId = 999L, status = DownloadTaskStatus.NOT_FOUND)
        assertFalse(DownloadStatusFormatter.formatToolResult(notFound, "gone.apk").success)
    }
}
