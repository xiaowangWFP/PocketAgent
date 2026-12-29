package com.pocketagent.tools.browser

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.Locale

enum class DownloadTaskStatus {
    PENDING,
    RUNNING,
    PAUSED,
    SUCCESSFUL,
    FAILED,
    NOT_FOUND
}

data class DownloadProgressSnapshot(
    val downloadId: Long,
    val status: DownloadTaskStatus,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
    val localPath: String? = null,
    val title: String? = null,
    val reasonText: String? = null
)

internal object DownloadStatusFormatter {

    fun formatBytes(bytes: Long): String = when {
        bytes < 0L -> "未知"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    fun formatProgressHint(fileName: String, snap: DownloadProgressSnapshot): String {
        val display = fileName.ifBlank { snap.title.orEmpty() }.ifBlank { "文件" }
        return when (snap.status) {
            DownloadTaskStatus.PENDING -> "等待下载 $display…"
            DownloadTaskStatus.PAUSED -> {
                val reason = snap.reasonText?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                "下载暂停 $display$reason…"
            }
            DownloadTaskStatus.RUNNING -> {
                if (snap.totalBytes > 0L) {
                    val pct = ((snap.bytesDownloaded * 100.0) / snap.totalBytes).toInt().coerceIn(0, 100)
                    "正在下载 $display · $pct% (${formatBytes(snap.bytesDownloaded)}/${formatBytes(snap.totalBytes)})…"
                } else if (snap.bytesDownloaded > 0L) {
                    "正在下载 $display · ${formatBytes(snap.bytesDownloaded)}…"
                } else {
                    "正在下载 $display…"
                }
            }
            DownloadTaskStatus.SUCCESSFUL -> "下载完成：$display"
            DownloadTaskStatus.FAILED -> "下载失败：$display"
            DownloadTaskStatus.NOT_FOUND -> "未找到下载任务 #$display"
        }
    }

    fun formatToolResult(
        snap: DownloadProgressSnapshot,
        requestedFileName: String,
        stalledPaused: Boolean = false
    ): ToolResult {
        val displayName = snap.title?.takeIf { it.isNotBlank() } ?: requestedFileName.ifBlank { "download_${snap.downloadId}" }
        val progressText = if (snap.totalBytes > 0L) {
            val pct = ((snap.bytesDownloaded * 100.0) / snap.totalBytes).toInt().coerceIn(0, 100)
            "${formatBytes(snap.bytesDownloaded)} / ${formatBytes(snap.totalBytes)} ($pct%)"
        } else {
            formatBytes(snap.bytesDownloaded)
        }
        return when (snap.status) {
            DownloadTaskStatus.SUCCESSFUL -> {
                val pathLine = snap.localPath?.takeIf { it.isNotBlank() } ?: "Download/$displayName"
                val finalSize = when {
                    snap.totalBytes > 0L -> formatBytes(snap.totalBytes)
                    snap.bytesDownloaded > 0L -> formatBytes(snap.bytesDownloaded)
                    else -> "未知"
                }
                ToolResult(
                    success = true,
                    content = "下载已完成：$displayName\n" +
                        "状态：SUCCESSFUL（文件已完整写入，可直接校验或打开）\n" +
                        "任务 ID：${snap.downloadId}\n" +
                        "本地路径：$pathLine\n" +
                        "文件大小：$finalSize"
                )
            }
            DownloadTaskStatus.FAILED -> {
                val reason = snap.reasonText?.takeIf { it.isNotBlank() } ?: "未知错误"
                ToolResult(
                    success = false,
                    content = "下载失败：$displayName（任务 ID：${snap.downloadId}）\n原因：$reason"
                )
            }
            DownloadTaskStatus.NOT_FOUND -> {
                ToolResult(
                    success = false,
                    content = "未找到下载任务（ID：${snap.downloadId}），可能已被系统清理或取消。"
                )
            }
            DownloadTaskStatus.PAUSED -> {
                val reason = snap.reasonText?.takeIf { it.isNotBlank() } ?: "等待网络恢复或系统重试"
                if (stalledPaused) {
                    ToolResult(
                        success = false,
                        content = "下载卡在暂停状态且长时间未收到数据：$displayName（任务 ID：${snap.downloadId}）\n" +
                            "已下载：$progressText\n" +
                            "原因：$reason（可能是当前网络无法访问该地址，请检查网络/代理或更换下载源）。"
                    )
                } else {
                    ToolResult(
                        success = true,
                        content = "下载当前处于暂停状态：$displayName（任务 ID：${snap.downloadId}）\n" +
                            "已下载：$progressText\n" +
                            "原因：$reason\n" +
                            "提示：系统下载器可能预分配文件大小，请勿用 shell 的 ls/sleep/sha256sum 轮询；如需继续等待可调用 web_browser(action=\"download_status\", downloadId=${snap.downloadId}, waitSec=60)。"
                    )
                }
            }
            DownloadTaskStatus.PENDING, DownloadTaskStatus.RUNNING -> {
                ToolResult(
                    success = true,
                    content = "下载仍在进行中：$displayName（任务 ID：${snap.downloadId}）\n" +
                        "状态：${snap.status.name}\n" +
                        "已下载：$progressText\n" +
                        "提示：系统下载器可能预分配文件大小，请勿用 shell 的 ls/sleep/sha256sum 轮询；如需继续挂起等待完成请调用 web_browser(action=\"download_status\", downloadId=${snap.downloadId}, waitSec=60)。"
                )
            }
        }
    }
}

interface MiniBrowserBackend {
    suspend fun search(query: String, engine: String?, maxChars: Int): ToolResult
    suspend fun open(url: String, maxChars: Int): ToolResult
    suspend fun readPage(startOffset: Int, maxChars: Int): ToolResult
    suspend fun click(elementId: Int, maxChars: Int): ToolResult
    suspend fun type(elementId: Int, text: String, submit: Boolean, maxChars: Int): ToolResult
    suspend fun scroll(direction: String, maxChars: Int): ToolResult
    suspend fun goBack(maxChars: Int): ToolResult
    suspend fun goForward(maxChars: Int): ToolResult
    suspend fun reload(maxChars: Int): ToolResult
    suspend fun show(url: String?): ToolResult
    suspend fun hide(): ToolResult
    suspend fun status(): ToolResult
    suspend fun download(
        url: String,
        fileName: String?,
        waitForCompletion: Boolean = true,
        waitSec: Int = 120
    ): ToolResult = ToolResult(false, "当前环境不支持网页下载")
    suspend fun downloadStatus(
        downloadId: Long,
        waitSec: Int = 0
    ): ToolResult = ToolResult(false, "当前环境不支持查询下载状态")
    suspend fun screenshotVision(prompt: String?): ToolResult = ToolResult(false, "当前环境不支持网页截屏看图")
}

/**
 * Built-in embedded WebView mini browser tool so the Agent can search the web,
 * open JS-rendered pages, read paginated text, and interact with links/forms
 * directly inside PocketAgent without falling back to cross-app Phone Use.
 */
class WebBrowserTool(
    private val backend: MiniBrowserBackend
) : AgentTool {

    override val name: String = "web_browser"

    override val description: String =
        "内置微型浏览器（支持 JS 渲染与可视化窗口）。用于网页搜索、打开链接、阅读正文和点击/输入网页元素。" +
            "常用动作：search（联网搜索，默认必应 bing，可选 baidu/duckduckgo/google/sogou）、" +
            "open（打开 http/https 网址）、read_page（分页续读当前页）、click（按 elementId 点击）、" +
            "type（按 elementId 输入，严禁密码框，可选 submit=true）、scroll（down/up/top/bottom）、" +
            "back/forward/reload、download（接系统 DownloadManager 下载 http/https 文件，默认挂起等待下载完成并返回真实路径与状态，等待期间不消耗步数）、" +
            "download_status（查询或继续挂起等待指定 downloadId 的下载状态，切勿用 shell sleep/ls/sha256sum 轮询）、" +
            "screenshot_vision（仅截取内置浏览器当前已打开网页画面交由视觉模型分析，非手机其他 App 屏幕）、" +
            "show/hide（向用户展示或隐藏内置浏览器窗口）、status。"

    override val riskLevel: RiskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put(
                    "enum",
                    buildJsonArray {
                        listOf(
                            "search", "open", "read_page", "click", "type",
                            "scroll", "back", "forward", "reload", "download", "download_status",
                            "screenshot_vision", "show", "hide", "status"
                        ).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    }
                )
                put("description", "浏览器动作")
            }
            putJsonObject("query") {
                put("type", "string")
                put("description", "action=search 时的搜索关键词")
            }
            putJsonObject("engine") {
                put("type", "string")
                put("description", "搜索引擎：bing（默认）/ baidu / duckduckgo / google / sogou")
            }
            putJsonObject("url") {
                put("type", "string")
                put("description", "action=open 或 show 时要访问的 http/https 网址")
            }
            putJsonObject("elementId") {
                put("type", "integer")
                put("description", "action=click/type 时使用的元素编号（来自上次返回的 [编号]）")
            }
            putJsonObject("text") {
                put("type", "string")
                put("description", "action=type 时要填入输入框的文本")
            }
            putJsonObject("submit") {
                put("type", "boolean")
                put("description", "action=type 后是否自动回车/提交表单，默认 false")
            }
            putJsonObject("direction") {
                put("type", "string")
                put("description", "action=scroll 方向：down（默认）/ up / top / bottom")
            }
            putJsonObject("startOffset") {
                put("type", "integer")
                put("description", "action=read_page 时的正文起始字符偏移")
            }
            putJsonObject("maxChars") {
                put("type", "integer")
                put("description", "返回最大字符数，默认 3500，上限 8000")
            }
            putJsonObject("fileName") {
                put("type", "string")
                put("description", "action=download 时的可选保存文件名")
            }
            putJsonObject("waitForCompletion") {
                put("type", "boolean")
                put("description", "action=download 时是否挂起等待下载完成，默认 true")
            }
            putJsonObject("waitSec") {
                put("type", "integer")
                put("description", "action=download/download_status 时的最长等待秒数（download 默认 120，上限 180；download_status 默认 0 表示立即查询）")
            }
            putJsonObject("downloadId") {
                put("type", "integer")
                put("description", "action=download_status 时要查询的下载任务 ID")
            }
            putJsonObject("prompt") {
                put("type", "string")
                put("description", "action=screenshot_vision 时的视觉提问提示词")
            }
        }
        put(
            "required",
            buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("action")) }
        )
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "click", "type", "download" -> RiskLevel.SAFE_WRITE
            else -> RiskLevel.READ_ONLY
        }
    }

    override fun executionTimeoutMs(args: JsonObject, defaultTimeoutMs: Long): Long {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "download" -> {
                val wait = args["waitForCompletion"]?.jsonPrimitive?.booleanOrNull ?: true
                if (!wait) {
                    defaultTimeoutMs
                } else {
                    val waitSec = (args["waitSec"]?.jsonPrimitive?.intOrNull ?: 120).coerceIn(1, 180)
                    waitSec * 1_000L + 15_000L
                }
            }
            "download_status" -> {
                val waitSec = (args["waitSec"]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(0, 180)
                if (waitSec > 0) waitSec * 1_000L + 15_000L else defaultTimeoutMs
            }
            else -> defaultTimeoutMs
        }
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val maxChars = (args["maxChars"]?.jsonPrimitive?.intOrNull ?: WebContentExtractor.DEFAULT_MAX_CHARS)
            .coerceIn(400, WebContentExtractor.MAX_ALLOWED_CHARS)

        return when (action) {
            "search" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (query.isEmpty()) {
                    ToolResult(false, "缺少 query 参数，请提供要搜索的关键词。")
                } else {
                    val engine = args["engine"]?.jsonPrimitive?.contentOrNull
                    backend.search(query, engine, maxChars)
                }
            }
            "open" -> {
                val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val validated = WebContentExtractor.normalizeAndValidateUrl(url)
                validated.fold(
                    onSuccess = { safeUrl -> backend.open(safeUrl, maxChars) },
                    onFailure = { err -> ToolResult(false, err.message ?: "无效的网址：$url") }
                )
            }
            "read_page" -> {
                val startOffset = (args["startOffset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
                backend.readPage(startOffset, maxChars)
            }
            "click" -> {
                val elementId = args["elementId"]?.jsonPrimitive?.intOrNull
                    ?: return ToolResult(false, "缺少 elementId 参数（请先查看页面返回的 [编号] 列表）。")
                if (elementId <= 0) return ToolResult(false, "无效的 elementId：$elementId")
                backend.click(elementId, maxChars)
            }
            "type" -> {
                val elementId = args["elementId"]?.jsonPrimitive?.intOrNull
                    ?: return ToolResult(false, "缺少 elementId 参数（请先查看页面返回的 [编号] 列表）。")
                val text = args["text"]?.jsonPrimitive?.contentOrNull ?: ""
                val submit = args["submit"]?.jsonPrimitive?.booleanOrNull ?: false
                if (elementId <= 0) return ToolResult(false, "无效的 elementId：$elementId")
                backend.type(elementId, text, submit, maxChars)
            }
            "scroll" -> {
                val direction = args["direction"]?.jsonPrimitive?.contentOrNull ?: "down"
                backend.scroll(direction, maxChars)
            }
            "back" -> backend.goBack(maxChars)
            "forward" -> backend.goForward(maxChars)
            "reload" -> backend.reload(maxChars)
            "download" -> {
                val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val validated = WebContentExtractor.normalizeAndValidateUrl(url)
                val fileName = args["fileName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val waitForCompletion = args["waitForCompletion"]?.jsonPrimitive?.booleanOrNull ?: true
                val waitSec = (args["waitSec"]?.jsonPrimitive?.intOrNull ?: 120).coerceIn(1, 180)
                validated.fold(
                    onSuccess = { safeUrl -> backend.download(safeUrl, fileName, waitForCompletion, waitSec) },
                    onFailure = { err -> ToolResult(false, err.message ?: "无效的下载链接：$url") }
                )
            }
            "download_status" -> {
                val downloadId = args["downloadId"]?.jsonPrimitive?.longOrNull
                    ?: return ToolResult(false, "缺少 downloadId 参数（请传入下载返回的数值任务 ID）。")
                if (downloadId <= 0L) return ToolResult(false, "无效的 downloadId：$downloadId")
                val waitSec = (args["waitSec"]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(0, 180)
                backend.downloadStatus(downloadId, waitSec)
            }
            "screenshot_vision" -> {
                val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                backend.screenshotVision(prompt)
            }
            "show" -> {
                val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                if (url != null) {
                    val validated = WebContentExtractor.normalizeAndValidateUrl(url)
                    validated.fold(
                        onSuccess = { safeUrl -> backend.show(safeUrl) },
                        onFailure = { err -> ToolResult(false, err.message ?: "无效的网址：$url") }
                    )
                } else {
                    backend.show(null)
                }
            }
            "hide" -> backend.hide()
            "status" -> backend.status()
            else -> ToolResult(false, "不支持的 web_browser action：$action")
        }
    }
}
