package com.pocketagent.tools.browser

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.net.http.SslError
import android.os.Environment
import android.view.ViewGroup
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.core.llm.ModelRouter
import com.pocketagent.core.llm.OpenAiCompatibleProvider
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.media.ImageLoadHint
import com.pocketagent.core.media.ImageLoadHintStore
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.OfflineOcrEngine
import com.pocketagent.tools.reportToolProgress
import com.pocketagent.ui.chat.ImageAttachmentHelper
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.coroutines.resume

data class MiniBrowserState(
    val isVisible: Boolean = false,
    val url: String = "",
    val title: String = "",
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Single reusable embedded WebView engine owned by AppContainer.
 * Stays alive across overlay open/close so cookies, history, and DOM persist for the Agent.
 */
class MiniBrowserEngine(
    private val appContext: Context,
    private val modelRouter: ModelRouter? = null,
    private val offlineOcrEngine: OfflineOcrEngine? = null,
    private val imageLoadHintStore: ImageLoadHintStore? = null
) : MiniBrowserBackend {

    private val json = Json { ignoreUnknownKeys = true }
    private val opMutex = Mutex()

    private val _state = MutableStateFlow(MiniBrowserState())
    val state: StateFlow<MiniBrowserState> = _state.asStateFlow()

    private var webView: WebView? = null

    @Volatile
    private var loadDeferred: CompletableDeferred<String?>? = null

    @Volatile
    private var pendingOverlayUrl: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun getOrCreateWebView(): WebView = withContext(Dispatchers.Main) {
        webView?.let { return@withContext it }

        val wv = WebView(appContext).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                // Security hardening: never let remote pages access local files/content providers
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
            }

            setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                if (!url.isNullOrBlank() && (url.startsWith("http://") || url.startsWith("https://"))) {
                    enqueueSystemDownload(url, URLUtil.guessFileName(url, contentDisposition, mimeType))
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    _state.value = _state.value.copy(progress = newProgress.coerceIn(0, 100))
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val cleaned = title?.trim().orEmpty()
                    if (cleaned.isNotEmpty()) {
                        _state.value = _state.value.copy(title = cleaned)
                    }
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                    return scheme != "http" && scheme != "https"
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    _state.value = _state.value.copy(
                        url = url.orEmpty(),
                        isLoading = true,
                        errorMessage = null,
                        canGoBack = view?.canGoBack() ?: false,
                        canGoForward = view?.canGoForward() ?: false
                    )
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    _state.value = _state.value.copy(
                        url = url ?: view?.url.orEmpty(),
                        title = view?.title?.takeIf { it.isNotBlank() } ?: _state.value.title,
                        isLoading = false,
                        progress = 100,
                        canGoBack = view?.canGoBack() ?: false,
                        canGoForward = view?.canGoForward() ?: false
                    )
                    loadDeferred?.complete(null)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        val desc = error?.description?.toString()?.ifBlank { "页面加载失败" } ?: "页面加载失败"
                        _state.value = _state.value.copy(
                            isLoading = false,
                            errorMessage = desc
                        )
                        loadDeferred?.complete(desc)
                    }
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    // Never bypass TLS certificate errors
                    handler?.cancel()
                    val msg = "SSL 证书校验失败，已阻止加载"
                    _state.value = _state.value.copy(isLoading = false, errorMessage = msg)
                    loadDeferred?.complete(msg)
                }
            }
        }
        webView = wv
        val initialUrl = pendingOverlayUrl
        pendingOverlayUrl = null
        if (!initialUrl.isNullOrBlank()) {
            wv.loadUrl(initialUrl)
        }
        wv
    }

    fun attachToContainer(container: ViewGroup, wv: WebView) {
        val parent = wv.parent as? ViewGroup
        if (parent === container) return
        parent?.removeView(wv)
        container.removeAllViews()
        container.addView(
            wv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    fun onTrimMemory() {
        webView?.let { wv ->
            wv.post { runCatching { wv.clearCache(false) } }
        }
    }

    fun showOverlay(url: String? = null) {
        val resolved = url?.takeIf { it.isNotBlank() }?.let { WebContentExtractor.resolveUserBarInput(it) }.orEmpty()
        if (resolved.isNotEmpty()) {
            val wv = webView
            if (wv == null) {
                pendingOverlayUrl = resolved
                _state.value = _state.value.copy(isVisible = true, url = resolved, isLoading = true, errorMessage = null)
            } else {
                _state.value = _state.value.copy(isVisible = true, errorMessage = null)
                wv.post {
                    if (wv.url != resolved) {
                        _state.value = _state.value.copy(url = resolved, isLoading = true, errorMessage = null)
                        wv.loadUrl(resolved)
                    }
                }
            }
        } else {
            _state.value = _state.value.copy(isVisible = true)
        }
    }

    fun hideOverlay() {
        _state.value = _state.value.copy(isVisible = false)
    }

    fun navigateFromUserBar(input: String, engineKey: String? = null) {
        val resolved = WebContentExtractor.resolveUserBarInput(input, engineKey)
        if (resolved.isEmpty()) return
        webView?.post {
            _state.value = _state.value.copy(url = resolved, errorMessage = null, isLoading = true)
            webView?.loadUrl(resolved)
        }
    }

    fun userGoBack() {
        webView?.post { if (webView?.canGoBack() == true) webView?.goBack() }
    }

    fun userGoForward() {
        webView?.post { if (webView?.canGoForward() == true) webView?.goForward() }
    }

    fun userReloadOrStop() {
        webView?.post {
            val wv = webView ?: return@post
            if (_state.value.isLoading) wv.stopLoading() else wv.reload()
        }
    }

    override suspend fun search(query: String, engine: String?, maxChars: Int): ToolResult = opMutex.withLock {
        val searchUrl = WebContentExtractor.buildSearchUrl(query, engine)
        val engineLabel = SearchEngine.fromKey(engine).label
        val loadErr = loadUrlAndWait(searchUrl)
        val extracted = extractCurrentPage()
        if (WebContentExtractor.isBrowserErrorPage(loadErr, extracted)) {
            val detail = loadErr ?: extracted?.title?.ifBlank { "页面无法加载" } ?: "页面无法加载"
            return@withLock ToolResult(false, "搜索失败（$engineLabel）：$detail")
        }
        if (extracted == null) {
            return@withLock ToolResult(false, "搜索页面已请求（$engineLabel），但未能读取页面内容。")
        }
        val formatted = WebContentExtractor.formatExtractedPage(extracted, 0, maxChars)
        ToolResult(
            success = true,
            content = "[搜索引擎：$engineLabel | 关键词：$query]\n$formatted",
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun open(url: String, maxChars: Int): ToolResult = opMutex.withLock {
        val loadErr = loadUrlAndWait(url)
        val extracted = extractCurrentPage()
        if (WebContentExtractor.isBrowserErrorPage(loadErr, extracted)) {
            val detail = loadErr ?: extracted?.title?.ifBlank { "页面无法加载" } ?: "页面无法加载"
            return@withLock ToolResult(false, "打开网页失败（$url）：$detail")
        }
        if (extracted == null) {
            return@withLock ToolResult(false, "网页已请求（$url），但未能读取页面内容。")
        }
        val formatted = WebContentExtractor.formatExtractedPage(extracted, 0, maxChars)
        ToolResult(
            success = true,
            content = formatted,
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun readPage(startOffset: Int, maxChars: Int): ToolResult = opMutex.withLock {
        if (webView == null || _state.value.url.isBlank()) {
            return@withLock ToolResult(false, "内置浏览器当前没有已打开的页面，请先调用 search 或 open。")
        }
        val extracted = extractCurrentPage()
            ?: return@withLock ToolResult(false, "未能读取当前网页内容，请尝试 reload。")
        ToolResult(
            success = true,
            content = WebContentExtractor.formatExtractedPage(extracted, startOffset, maxChars),
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun click(elementId: Int, maxChars: Int): ToolResult = opMutex.withLock {
        if (webView == null || _state.value.url.isBlank()) {
            return@withLock ToolResult(false, "内置浏览器当前没有已打开的页面，请先调用 search 或 open。")
        }
        val deferred = CompletableDeferred<String?>()
        loadDeferred = deferred
        val rawResp = evaluateJs(WebContentExtractor.buildClickElementJs(elementId))
        val parsed = rawResp?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
        val ok = parsed?.get("ok")?.jsonPrimitive?.booleanOrNull == true
        if (!ok) {
            loadDeferred = null
            val err = parsed?.get("error")?.jsonPrimitive?.contentOrNull ?: "点击元素 [$elementId] 失败。"
            return@withLock ToolResult(false, err)
        }
        val clickedLabel = parsed?.get("label")?.jsonPrimitive?.contentOrNull.orEmpty()
        withTimeoutOrNull(8_000L) {
            delay(500L)
            if (_state.value.isLoading) deferred.await()
        }
        loadDeferred = null
        delay(350L)
        val extracted = extractCurrentPage()
            ?: return@withLock ToolResult(true, "已点击 [$elementId] $clickedLabel。")
        if (WebContentExtractor.isBrowserErrorPage(null, extracted)) {
            return@withLock ToolResult(false, "页面加载失败：${extracted.title.ifBlank { "网页无法打开" }}")
        }
        ToolResult(
            success = true,
            content = "已点击 [$elementId] $clickedLabel\n\n" +
                WebContentExtractor.formatExtractedPage(extracted, 0, maxChars),
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun type(elementId: Int, text: String, submit: Boolean, maxChars: Int): ToolResult = opMutex.withLock {
        if (webView == null || _state.value.url.isBlank()) {
            return@withLock ToolResult(false, "内置浏览器当前没有已打开的页面，请先调用 search 或 open。")
        }
        val deferred = if (submit) CompletableDeferred<String?>() else null
        if (deferred != null) loadDeferred = deferred
        val allowPassword = currentPrivacyGrant().isScopeUnblocked(PrivacyScope.PASSWORD_AUTH)
        val rawResp = evaluateJs(WebContentExtractor.buildTypeElementJs(elementId, text, submit, allowPassword))
        val parsed = rawResp?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
        val ok = parsed?.get("ok")?.jsonPrimitive?.booleanOrNull == true
        if (!ok) {
            loadDeferred = null
            val err = parsed?.get("error")?.jsonPrimitive?.contentOrNull ?: "输入元素 [$elementId] 失败。"
            return@withLock ToolResult(false, err)
        }
        if (deferred != null) {
            withTimeoutOrNull(8_000L) {
                delay(500L)
                if (_state.value.isLoading) deferred.await()
            }
            loadDeferred = null
            delay(350L)
        } else {
            delay(200L)
        }
        val extracted = extractCurrentPage()
            ?: return@withLock ToolResult(true, "已在 [$elementId] 输入文本${if (submit) "并提交" else ""}。")
        if (WebContentExtractor.isBrowserErrorPage(null, extracted)) {
            return@withLock ToolResult(false, "页面加载失败：${extracted.title.ifBlank { "网页无法打开" }}")
        }
        ToolResult(
            success = true,
            content = "已在 [$elementId] 输入文本${if (submit) "并提交" else ""}\n\n" +
                WebContentExtractor.formatExtractedPage(extracted, 0, maxChars),
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun scroll(direction: String, maxChars: Int): ToolResult = opMutex.withLock {
        if (webView == null || _state.value.url.isBlank()) {
            return@withLock ToolResult(false, "内置浏览器当前没有已打开的页面，请先调用 search 或 open。")
        }
        evaluateJs(WebContentExtractor.buildScrollJs(direction))
        delay(250L)
        val extracted = extractCurrentPage()
            ?: return@withLock ToolResult(true, "已向 $direction 滚动页面。")
        ToolResult(
            success = true,
            content = "已滚动（$direction）\n\n" +
                WebContentExtractor.formatExtractedPage(extracted, 0, maxChars),
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun goBack(maxChars: Int): ToolResult = opMutex.withLock {
        val wv = webView ?: return@withLock ToolResult(false, "内置浏览器尚未打开页面。")
        val can = withContext(Dispatchers.Main) { wv.canGoBack() }
        if (!can) return@withLock ToolResult(false, "没有可返回的上一页。")
        val deferred = CompletableDeferred<String?>()
        loadDeferred = deferred
        withContext(Dispatchers.Main) { wv.goBack() }
        withTimeoutOrNull(8_000L) { deferred.await() }
        loadDeferred = null
        delay(300L)
        val extracted = extractCurrentPage()
            ?: return@withLock ToolResult(true, "已返回上一页。")
        if (WebContentExtractor.isBrowserErrorPage(null, extracted)) {
            return@withLock ToolResult(false, "页面加载失败：${extracted.title.ifBlank { "网页无法打开" }}")
        }
        ToolResult(
            success = true,
            content = "已返回上一页\n\n" + WebContentExtractor.formatExtractedPage(extracted, 0, maxChars),
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun goForward(maxChars: Int): ToolResult = opMutex.withLock {
        val wv = webView ?: return@withLock ToolResult(false, "内置浏览器尚未打开页面。")
        val can = withContext(Dispatchers.Main) { wv.canGoForward() }
        if (!can) return@withLock ToolResult(false, "没有可前进的下一页。")
        val deferred = CompletableDeferred<String?>()
        loadDeferred = deferred
        withContext(Dispatchers.Main) { wv.goForward() }
        withTimeoutOrNull(8_000L) { deferred.await() }
        loadDeferred = null
        delay(300L)
        val extracted = extractCurrentPage()
            ?: return@withLock ToolResult(true, "已前进至下一页。")
        if (WebContentExtractor.isBrowserErrorPage(null, extracted)) {
            return@withLock ToolResult(false, "页面加载失败：${extracted.title.ifBlank { "网页无法打开" }}")
        }
        ToolResult(
            success = true,
            content = "已前进至下一页\n\n" + WebContentExtractor.formatExtractedPage(extracted, 0, maxChars),
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun reload(maxChars: Int): ToolResult = opMutex.withLock {
        val wv = webView ?: return@withLock ToolResult(false, "内置浏览器尚未打开页面。")
        val deferred = CompletableDeferred<String?>()
        loadDeferred = deferred
        withContext(Dispatchers.Main) { wv.reload() }
        withTimeoutOrNull(15_000L) { deferred.await() }
        loadDeferred = null
        delay(400L)
        val extracted = extractCurrentPage()
            ?: return@withLock ToolResult(true, "已刷新当前页面。")
        if (WebContentExtractor.isBrowserErrorPage(null, extracted)) {
            return@withLock ToolResult(false, "页面加载失败：${extracted.title.ifBlank { "网页无法打开" }}")
        }
        ToolResult(
            success = true,
            content = "已刷新页面\n\n" + WebContentExtractor.formatExtractedPage(extracted, 0, maxChars),
            uiMetadata = buildBrowserMeta(extracted.url, extracted.title)
        )
    }

    override suspend fun show(url: String?): ToolResult {
        withContext(Dispatchers.Main) {
            getOrCreateWebView()
            _state.value = _state.value.copy(isVisible = true)
        }
        return if (!url.isNullOrBlank()) {
            open(url, WebContentExtractor.DEFAULT_MAX_CHARS)
        } else {
            val s = _state.value
            ToolResult(
                success = true,
                content = "已在应用内展开微型浏览器窗口。当前 URL：${s.url.ifBlank { "(空白)" }}",
                uiMetadata = emptyMap()
            )
        }
    }

    override suspend fun hide(): ToolResult {
        _state.value = _state.value.copy(isVisible = false)
        return ToolResult(true, "已收起内置浏览器窗口（会话与历史记录已保留）。")
    }

    override suspend fun status(): ToolResult {
        val s = _state.value
        val obj = buildJsonObject {
            put("visible", s.isVisible)
            put("url", s.url)
            put("title", s.title)
            put("isLoading", s.isLoading)
            put("progress", s.progress)
            put("canGoBack", s.canGoBack)
            put("canGoForward", s.canGoForward)
            if (s.errorMessage != null) put("error", s.errorMessage)
        }
        return ToolResult(
            success = true,
            content = obj.toString(),
            uiMetadata = emptyMap()
        )
    }

    override suspend fun download(
        url: String,
        fileName: String?,
        waitForCompletion: Boolean,
        waitSec: Int
    ): ToolResult {
        val guessed = fileName?.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            ?: URLUtil.guessFileName(url, null, null).ifBlank { "download_${System.currentTimeMillis()}" }
        val res = withContext(Dispatchers.IO) { enqueueSystemDownload(url, guessed) }
        val id = res.getOrElse { err ->
            return ToolResult(false, "启动系统下载失败：${err.message}")
        }
        if (!waitForCompletion) {
            val snap = withContext(Dispatchers.IO) { queryDownloadSnapshot(id, guessed) }
            return DownloadStatusFormatter.formatToolResult(snap, guessed)
        }
        val (finalSnap, stalledPaused) = awaitDownloadCompletion(id, guessed, waitSec.coerceIn(1, 180))
        return DownloadStatusFormatter.formatToolResult(finalSnap, guessed, stalledPaused)
    }

    override suspend fun downloadStatus(downloadId: Long, waitSec: Int): ToolResult {
        if (waitSec <= 0) {
            val snap = withContext(Dispatchers.IO) { queryDownloadSnapshot(downloadId, null) }
            val fallbackName = snap.title ?: "下载任务 #$downloadId"
            return DownloadStatusFormatter.formatToolResult(snap, fallbackName)
        }
        val fallbackName = "下载任务 #$downloadId"
        val (finalSnap, stalledPaused) = awaitDownloadCompletion(downloadId, fallbackName, waitSec.coerceIn(1, 180))
        return DownloadStatusFormatter.formatToolResult(finalSnap, fallbackName, stalledPaused)
    }

    private suspend fun awaitDownloadCompletion(
        downloadId: Long,
        fallbackName: String,
        waitSec: Int
    ): Pair<DownloadProgressSnapshot, Boolean> {
        val completedSignal = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
                if (id == downloadId) {
                    completedSignal.complete(Unit)
                }
            }
        }
        var registered = false
        try {
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    receiver,
                    IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                    ContextCompat.RECEIVER_EXPORTED
                )
                registered = true
            }
            val deadlineMs = System.currentTimeMillis() + waitSec * 1_000L
            var pausedZeroBytesSinceMs: Long? = null
            while (true) {
                val snap = withContext(Dispatchers.IO) { queryDownloadSnapshot(downloadId, fallbackName) }
                when (snap.status) {
                    DownloadTaskStatus.SUCCESSFUL,
                    DownloadTaskStatus.FAILED,
                    DownloadTaskStatus.NOT_FOUND -> return snap to false
                    else -> Unit
                }
                reportToolProgress(
                    DownloadStatusFormatter.formatProgressHint(snap.title ?: fallbackName, snap)
                )
                if (snap.status == DownloadTaskStatus.PAUSED && snap.bytesDownloaded <= 0L) {
                    val now = System.currentTimeMillis()
                    val started = pausedZeroBytesSinceMs ?: now.also { pausedZeroBytesSinceMs = it }
                    if (now - started >= 20_000L) {
                        return snap to true
                    }
                } else {
                    pausedZeroBytesSinceMs = null
                }
                val remainingMs = deadlineMs - System.currentTimeMillis()
                if (remainingMs <= 0L) {
                    return snap to false
                }
                val wokeByBroadcast = withTimeoutOrNull(minOf(1_500L, remainingMs)) {
                    completedSignal.await()
                    true
                } == true
                if (wokeByBroadcast) {
                    val finalSnap = withContext(Dispatchers.IO) { queryDownloadSnapshot(downloadId, fallbackName) }
                    return finalSnap to false
                }
            }
        } finally {
            if (registered) {
                runCatching { appContext.unregisterReceiver(receiver) }
            }
        }
    }

    private fun queryDownloadSnapshot(
        downloadId: Long,
        fallbackFileName: String?
    ): DownloadProgressSnapshot {
        val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: return DownloadProgressSnapshot(
                downloadId = downloadId,
                status = DownloadTaskStatus.FAILED,
                reasonText = "无法获取系统下载服务（DownloadManager）"
            )
        val query = DownloadManager.Query().setFilterById(downloadId)
        dm.query(query)?.use { cursor ->
            if (!cursor.moveToFirst()) {
                return DownloadProgressSnapshot(
                    downloadId = downloadId,
                    status = DownloadTaskStatus.NOT_FOUND
                )
            }
            val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val reasonIdx = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)
            val dlIdx = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val totalIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val titleIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
            val uriIdx = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)

            val rawStatus = if (statusIdx >= 0) cursor.getInt(statusIdx) else DownloadManager.STATUS_PENDING
            val rawReason = if (reasonIdx >= 0) cursor.getInt(reasonIdx) else 0
            val downloaded = if (dlIdx >= 0) cursor.getLong(dlIdx).coerceAtLeast(0L) else 0L
            var total = if (totalIdx >= 0) cursor.getLong(totalIdx) else -1L
            val title = if (titleIdx >= 0) cursor.getString(titleIdx)?.takeIf { it.isNotBlank() } else fallbackFileName
            val localUri = if (uriIdx >= 0) cursor.getString(uriIdx) else null

            val resolvedPath = localUri?.let { raw ->
                val parsed = runCatching { Uri.parse(raw) }.getOrNull()
                if (parsed?.scheme == "file") parsed.path else null
            } ?: fallbackFileName?.takeIf { it.isNotBlank() }?.let {
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), it).absolutePath
            }

            val status = when (rawStatus) {
                DownloadManager.STATUS_PENDING -> DownloadTaskStatus.PENDING
                DownloadManager.STATUS_RUNNING -> DownloadTaskStatus.RUNNING
                DownloadManager.STATUS_PAUSED -> DownloadTaskStatus.PAUSED
                DownloadManager.STATUS_SUCCESSFUL -> DownloadTaskStatus.SUCCESSFUL
                DownloadManager.STATUS_FAILED -> DownloadTaskStatus.FAILED
                else -> DownloadTaskStatus.PENDING
            }
            if (status == DownloadTaskStatus.SUCCESSFUL && total <= 0L && resolvedPath != null) {
                val f = File(resolvedPath)
                if (f.exists() && f.isFile) {
                    total = f.length()
                }
            }
            val reasonText = when (status) {
                DownloadTaskStatus.PAUSED -> mapDownloadPauseReason(rawReason)
                DownloadTaskStatus.FAILED -> mapDownloadErrorReason(rawReason)
                else -> null
            }
            return DownloadProgressSnapshot(
                downloadId = downloadId,
                status = status,
                bytesDownloaded = downloaded,
                totalBytes = total,
                localPath = resolvedPath,
                title = title,
                reasonText = reasonText
            )
        }
        return DownloadProgressSnapshot(
            downloadId = downloadId,
            status = DownloadTaskStatus.NOT_FOUND
        )
    }

    private fun mapDownloadPauseReason(reason: Int): String = when (reason) {
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "等待网络恢复"
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "等待 Wi-Fi 连接"
        DownloadManager.PAUSED_WAITING_TO_RETRY -> "网络波动，等待系统自动重试"
        else -> "系统已暂停（code=$reason）"
    }

    private fun mapDownloadErrorReason(reason: Int): String = when (reason) {
        in 400..599 -> "服务器返回 HTTP $reason"
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "手机存储空间不足"
        DownloadManager.ERROR_HTTP_DATA_ERROR -> "HTTP 数据传输错误"
        DownloadManager.ERROR_CANNOT_RESUME -> "服务器不支持断点续传"
        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "目标文件已存在"
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "存储设备不可用"
        DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "重定向次数过多"
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "无法处理的 HTTP 响应"
        else -> "下载失败（code=$reason）"
    }

    override suspend fun screenshotVision(prompt: String?): ToolResult = opMutex.withLock {
        val wv = webView ?: return@withLock ToolResult(false, "内置浏览器尚未打开页面，请先调用 search 或 open。")
        val savedFile = withContext(Dispatchers.Main) {
            runCatching {
                val w = wv.width.takeIf { it > 100 } ?: 1080
                val h = wv.height.takeIf { it > 100 } ?: 1920
                if (wv.width <= 0 || wv.height <= 0) {
                    wv.measure(
                        android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY)
                    )
                    wv.layout(0, 0, w, h)
                }
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                wv.draw(canvas)
                val file = File(ImageAttachmentHelper.chatImagesDir(appContext), "webshot_${System.currentTimeMillis()}.jpg")
                file.outputStream().use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                }
                bmp.recycle()
                file
            }.getOrNull()
        } ?: return@withLock ToolResult(false, "截取网页画面失败（页面可能尚未完成渲染）。")

        val question = prompt?.ifBlank { null } ?: "请描述当前网页画面中的关键内容、图表数据或界面提示。"
        val router = modelRouter
        val profile = router?.getActiveProfile()
        if (router != null &&
            profile != null &&
            profile.type == ProviderType.OPENAI_COMPATIBLE &&
            router.resolveCapabilities(profile).supportsVision
        ) {
            val b64 = withContext(Dispatchers.IO) { ImageAttachmentHelper.encodeFileToBase64Jpeg(savedFile) }
            if (b64 != null) {
                if (prompt.isNullOrBlank()) {
                    return@withLock ToolResult(
                        success = true,
                        content = "已截取当前网页画面（${savedFile.name}），请直接查看附带图片内容。",
                        uiMetadata = emptyMap(),
                        attachedImagesBase64 = listOf(b64)
                    )
                }
                val descRes = router.createProvider(profile).describeImage(b64, question)
                if (descRes.isSuccess) {
                    return@withLock ToolResult(
                        success = true,
                        content = "网页截屏视觉识别（${savedFile.name}）：\n\n${descRes.getOrNull().orEmpty()}",
                        uiMetadata = emptyMap()
                    )
                }
            }
        }

        val ocrText = offlineOcrEngine?.let { engine ->
            withContext(Dispatchers.IO) { engine.recognizeFile(savedFile).getOrNull().orEmpty().trim() }
        }.orEmpty()
        val body = if (ocrText.isNotEmpty()) {
            "已截取网页画面并完成离线 OCR 识别（${savedFile.absolutePath}）：\n\n${ocrText.take(3_000)}"
        } else {
            "已截取网页画面并保存至 ${savedFile.absolutePath}（当前模型未开启视觉，未能直接看图解析）。"
        }
        ToolResult(true, body, emptyMap())
    }

    private fun enqueueSystemDownload(url: String, fileName: String): Result<Long> = runCatching {
        val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(fileName)
            .setDescription("PocketAgent 内置浏览器下载")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        dm.enqueue(request)
    }

    private suspend fun loadUrlAndWait(url: String): String? {
        val wv = getOrCreateWebView()
        val deferred = CompletableDeferred<String?>()
        loadDeferred = deferred
        withContext(Dispatchers.Main) {
            _state.value = _state.value.copy(
                url = url,
                isLoading = true,
                progress = 5,
                errorMessage = null
            )
            wv.loadUrl(url)
        }
        val err = withTimeoutOrNull(15_000L) { deferred.await() }
        loadDeferred = null
        // Allow short settle window for dynamic JS rendering
        delay(450L)
        return err
    }

    private suspend fun extractCurrentPage(): ExtractedWebPage? {
        val raw = evaluateJs(WebContentExtractor.EXTRACT_PAGE_JS) ?: return null
        val page = WebContentExtractor.parseExtractedPage(raw) ?: return null
        if (page.mediaCards.isNotEmpty() && imageLoadHintStore != null) {
            val pageRef = page.url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            for (card in page.mediaCards) {
                if (card.coverUrl.isNotBlank()) {
                    imageLoadHintStore.put(
                        primaryUrl = card.coverUrl,
                        hint = ImageLoadHint(
                            fallbackUrl = null,
                            referer = pageRef,
                            fallbackReferer = pageRef
                        )
                    )
                }
            }
        }
        _state.value = _state.value.copy(
            url = page.url.ifBlank { _state.value.url },
            title = page.title.ifBlank { _state.value.title }
        )
        return page
    }

    private suspend fun evaluateJs(script: String): String? = withContext(Dispatchers.Main) {
        val wv = webView ?: return@withContext null
        suspendCancellableCoroutine { cont ->
            runCatching {
                wv.evaluateJavascript(script) { value ->
                    if (cont.isActive) {
                        cont.resume(WebContentExtractor.decodeJavascriptJsonString(value))
                    }
                }
            }.onFailure {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun buildBrowserMeta(url: String, title: String): Map<String, String> =
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            emptyMap()
        } else {
            mapOf(
                "browserUrl" to url,
                "browserTitle" to title.ifBlank { url }
            )
        }
}
