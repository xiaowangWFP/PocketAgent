package com.pocketagent.tools.browser

import com.pocketagent.core.media.ImageUrlSanitizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

enum class SearchEngine(val key: String, val label: String) {
    BING("bing", "必应 Bing"),
    BAIDU("baidu", "百度 Baidu"),
    DUCKDUCKGO("duckduckgo", "DuckDuckGo"),
    GOOGLE("google", "Google"),
    SOGOU("sogou", "搜狗 Sogou");

    companion object {
        fun fromKey(raw: String?): SearchEngine {
            val cleaned = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.key == cleaned } ?: BING
        }
    }
}

data class SearchResultItem(
    val index: Int,
    val title: String,
    val url: String,
    val snippet: String
)

data class InteractiveWebElement(
    val id: Int,
    val tag: String,
    val label: String,
    val href: String = "",
    val inputType: String = ""
)

data class ExtractedMediaCard(
    val title: String,
    val url: String,
    val coverUrl: String = "",
    val duration: String = ""
)

data class ExtractedWebPage(
    val url: String,
    val title: String,
    val scrollY: Int = 0,
    val scrollHeight: Int = 0,
    val viewportHeight: Int = 0,
    val results: List<SearchResultItem> = emptyList(),
    val elements: List<InteractiveWebElement> = emptyList(),
    val text: String = "",
    val mediaCards: List<ExtractedMediaCard> = emptyList()
)

/**
 * Pure JVM helper for URL validation, search URL building, DOM JSON parsing,
 * anti-bot detection, and low-token page formatting for the embedded mini browser.
 */
object WebContentExtractor {
    private val json = Json { ignoreUnknownKeys = true }

    private val BLOCKED_SCHEMES = listOf(
        "file:", "content:", "javascript:", "data:", "vbscript:",
        "intent:", "market:", "tel:", "sms:", "mailto:", "about:"
    )

    private val BARE_DOMAIN_REGEX = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(:\\d+)?(/.*)?$")

    const val DEFAULT_MAX_CHARS = 3_500
    const val MAX_ALLOWED_CHARS = 8_000

    fun normalizeAndValidateUrl(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("URL 不能为空"))
        }
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return Result.failure(IllegalArgumentException("URL 不能包含空格或控制字符：$trimmed"))
        }
        val lower = trimmed.lowercase()
        if (BLOCKED_SCHEMES.any { lower.startsWith(it) }) {
            return Result.failure(SecurityException("出于安全原因，禁止访问该协议链接：$trimmed"))
        }
        val candidate = when {
            lower.startsWith("http://") || lower.startsWith("https://") -> trimmed
            BARE_DOMAIN_REGEX.matches(trimmed) -> "https://$trimmed"
            else -> return Result.failure(IllegalArgumentException("仅支持合法的 http/https 网址：$trimmed"))
        }
        val uri = runCatching { URI(candidate) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("无法解析网址：$candidate"))
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return Result.failure(SecurityException("仅允许 http/https 协议：$candidate"))
        }
        if (uri.host.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("网址缺少有效域名：$candidate"))
        }
        return Result.success(candidate)
    }

    fun buildSearchUrl(query: String, engineKey: String? = null): String {
        val q = query.trim()
        val encoded = URLEncoder.encode(q, StandardCharsets.UTF_8.name())
        return when (SearchEngine.fromKey(engineKey)) {
            SearchEngine.BING -> "https://cn.bing.com/search?q=$encoded"
            SearchEngine.BAIDU -> "https://www.baidu.com/s?wd=$encoded"
            SearchEngine.DUCKDUCKGO -> "https://html.duckduckgo.com/html/?q=$encoded"
            SearchEngine.GOOGLE -> "https://www.google.com/search?q=$encoded"
            SearchEngine.SOGOU -> "https://www.sogou.com/web?query=$encoded"
        }
    }

    fun resolveUserBarInput(raw: String, engineKey: String? = null): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return normalizeAndValidateUrl(trimmed).getOrElse {
            buildSearchUrl(trimmed, engineKey)
        }
    }

    fun detectBotChallenge(title: String, bodyText: String, url: String): String? {
        val sample = "${title}\n${url}\n${bodyText.take(1_500)}".lowercase()
        val patterns = listOf(
            "verify you are human",
            "just a moment...",
            "checking your browser",
            "cf-challenge",
            "cloudflare turnstile",
            "g-recaptcha",
            "hcaptcha",
            "are you a robot",
            "安全验证",
            "人机验证",
            "请输入验证码",
            "拖动滑块完成拼图",
            "访问验证"
        )
        val matched = patterns.firstOrNull { sample.contains(it) } ?: return null
        return "检测到页面可能存在反爬/人机验证（命中：$matched）。已停止自动操作，请提示用户点击卡片「打开浏览」或调用 web_browser(action=\"show\") 在内置浏览器中手动完成验证。"
    }

    fun decodeJavascriptJsonString(rawJsResult: String?): String? {
        val raw = rawJsResult?.trim() ?: return null
        if (raw.isEmpty() || raw == "null" || raw == "undefined") return null
        return runCatching {
            val elem = json.parseToJsonElement(raw)
            if (elem is JsonPrimitive && elem.isString) {
                elem.content
            } else {
                raw
            }
        }.getOrNull() ?: raw
    }

    fun parseExtractedPage(jsonString: String): ExtractedWebPage? {
        val root = runCatching { json.parseToJsonElement(jsonString).jsonObject }.getOrNull()
            ?: return null
        val url = root["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val title = cleanWhitespace(root["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
        val scrollY = root["scrollY"]?.jsonPrimitive?.intOrNull ?: 0
        val scrollHeight = root["scrollHeight"]?.jsonPrimitive?.intOrNull ?: 0
        val viewportHeight = root["viewportHeight"]?.jsonPrimitive?.intOrNull ?: 0

        val results = root["results"]?.jsonArray?.mapIndexedNotNull { idx, elem ->
            val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
            val rTitle = cleanWhitespace(obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
            val rUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val rSnippet = cleanWhitespace(obj["snippet"]?.jsonPrimitive?.contentOrNull.orEmpty())
            if (rTitle.isEmpty() && rUrl.isEmpty()) return@mapIndexedNotNull null
            SearchResultItem(idx + 1, rTitle.ifEmpty { rUrl }, rUrl, rSnippet.take(220))
        } ?: emptyList()

        val elements = root["elements"]?.jsonArray?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            val tag = obj["tag"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val label = cleanWhitespace(obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()).take(90)
            val href = obj["href"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val inputType = obj["inputType"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            if (inputType == "password") return@mapNotNull null
            InteractiveWebElement(id, tag, label, href, inputType)
        } ?: emptyList()

        val mediaCards = root["mediaCards"]?.jsonArray?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val mTitle = cleanWhitespace(obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()).take(100)
            val mUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val mCover = obj["coverUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val mDur = cleanWhitespace(obj["duration"]?.jsonPrimitive?.contentOrNull.orEmpty()).take(16)
            if (!ImageUrlSanitizer.isSafeHttpUrl(mUrl)) return@mapNotNull null
            val safeCover = mCover.takeIf { ImageUrlSanitizer.isSafeRemoteImageUrl(it) }.orEmpty()
            if (mTitle.isEmpty() && safeCover.isEmpty()) return@mapNotNull null
            ExtractedMediaCard(
                title = mTitle.ifEmpty { "查看详情" },
                url = mUrl,
                coverUrl = safeCover,
                duration = mDur
            )
        }?.distinctBy { it.url }?.take(10) ?: emptyList()

        val text = cleanMultilineText(root["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
        return ExtractedWebPage(
            url = url,
            title = title,
            scrollY = scrollY,
            scrollHeight = scrollHeight,
            viewportHeight = viewportHeight,
            results = results,
            elements = elements,
            text = text,
            mediaCards = mediaCards
        )
    }

    fun formatExtractedPage(
        page: ExtractedWebPage,
        startOffset: Int = 0,
        maxChars: Int = DEFAULT_MAX_CHARS
    ): String {
        val safeMax = maxChars.coerceIn(400, MAX_ALLOWED_CHARS)
        val safeOffset = startOffset.coerceAtLeast(0)
        val sb = StringBuilder()

        sb.appendLine("标题：${page.title.ifBlank { "(无标题)" }}")
        sb.appendLine("URL：${page.url}")
        if (page.scrollHeight > 0 && page.viewportHeight > 0) {
            val pct = (((page.scrollY + page.viewportHeight).toFloat() / page.scrollHeight.toFloat()) * 100f)
                .toInt().coerceIn(0, 100)
            sb.appendLine("滚动进度：约 $pct% (${page.scrollY}/${page.scrollHeight})")
        }

        val challenge = detectBotChallenge(page.title, page.text, page.url)
        if (challenge != null) {
            sb.appendLine()
            sb.appendLine("⚠️ $challenge")
        }

        if (page.results.isNotEmpty() && safeOffset == 0) {
            sb.appendLine()
            sb.appendLine("搜索结果（共 ${page.results.size} 条）：")
            for (r in page.results.take(12)) {
                sb.append("${r.index}. ${r.title}\n")
                if (r.url.isNotBlank()) sb.append("   URL: ${r.url}\n")
                if (r.snippet.isNotBlank()) sb.append("   ${r.snippet}\n")
            }
        }

        if (page.mediaCards.isNotEmpty() && safeOffset == 0) {
            sb.appendLine()
            sb.appendLine("富媒体/视频卡片（共 ${page.mediaCards.size} 条，推荐直接用 [![标题](封面URL)](直达链接) 输出预览卡）：")
            for ((idx, card) in page.mediaCards.take(8).withIndex()) {
                val durPart = if (card.duration.isNotBlank()) "（${card.duration}）" else ""
                val safeAlt = ImageUrlSanitizer.sanitizeMarkdownAlt(card.title, maxLen = 48)
                sb.append("${idx + 1}. $safeAlt$durPart\n")
                if (card.coverUrl.isNotBlank()) {
                    sb.append("   卡片：[![$safeAlt](${card.coverUrl})](${card.url})\n")
                } else {
                    sb.append("   直达：${card.url}\n")
                }
            }
        }

        val remainingBudget = (safeMax - sb.length).coerceAtLeast(300)
        if (page.text.isNotBlank()) {
            val bodyBudget = if (page.elements.isNotEmpty() && page.results.isEmpty()) {
                (remainingBudget * 0.72).toInt().coerceAtLeast(250)
            } else {
                (remainingBudget * 0.85).toInt().coerceAtLeast(250)
            }
            if (safeOffset < page.text.length) {
                val slice = page.text.substring(safeOffset, (safeOffset + bodyBudget).coerceAtMost(page.text.length))
                sb.appendLine()
                sb.appendLine(if (safeOffset == 0) "正文摘要：" else "正文（offset=$safeOffset）：")
                sb.appendLine(slice)
                val nextOffset = safeOffset + slice.length
                if (nextOffset < page.text.length) {
                    sb.appendLine("...[后续还有 ${page.text.length - nextOffset} 字，可调用 read_page(startOffset=$nextOffset) 继续读取]")
                }
            }
        } else if (page.results.isEmpty()) {
            sb.appendLine()
            sb.appendLine("（当前页面暂无可提取正文，可能是动态加载中或为空白页。）")
        }

        if (page.elements.isNotEmpty() && sb.length < safeMax - 120) {
            sb.appendLine()
            sb.appendLine("可交互元素（用于 click / type 的 elementId）：")
            for (el in page.elements) {
                val line = buildString {
                    append("[${el.id}] ${el.tag}")
                    if (el.inputType.isNotBlank()) append("(${el.inputType})")
                    if (el.label.isNotBlank()) append(" \"${el.label}\"")
                    if (el.href.isNotBlank() && el.href != page.url) {
                        append(" -> ${el.href.take(90)}")
                    }
                }
                if (sb.length + line.length + 2 > safeMax) break
                sb.appendLine(line)
            }
        }

        return sb.toString().trim()
    }

    fun cleanWhitespace(raw: String): String =
        raw.replace(Regex("\\s+"), " ").trim()

    fun cleanMultilineText(raw: String): String =
        raw.lines()
            .map { it.replace(Regex("[ \\t\\r]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .replace(Regex("\\n{3,}"), "\n\n")

    private fun jsQuote(value: String): String =
        JsonPrimitive(value).toString()

    val EXTRACT_PAGE_JS: String = """
        (function() {
            try {
                function clean(s) {
                    return (s || '').replace(/\s+/g, ' ').trim();
                }
                function isVisible(el) {
                    if (!el || !el.getBoundingClientRect) return false;
                    var style = window.getComputedStyle(el);
                    if (!style || style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') === 0) return false;
                    var r = el.getBoundingClientRect();
                    return r.width > 2 && r.height > 2;
                }
                var results = [];
                var host = (location.hostname || '').toLowerCase();
                function pushRes(title, url, snippet) {
                    title = clean(title);
                    url = clean(url);
                    snippet = clean(snippet);
                    if (!title && !url) return;
                    if (url && !/^https?:/i.test(url)) return;
                    if (results.length < 15) results.push({title: title, url: url, snippet: snippet});
                }
                if (host.indexOf('bing.com') >= 0) {
                    document.querySelectorAll('li.b_algo').forEach(function(item) {
                        var a = item.querySelector('h2 a, a');
                        var p = item.querySelector('.b_caption p, p, .b_algoSlug');
                        if (a) pushRes(a.innerText, a.href, p ? p.innerText : '');
                    });
                } else if (host.indexOf('baidu.com') >= 0) {
                    document.querySelectorAll('div.result, div.c-container').forEach(function(item) {
                        var a = item.querySelector('h3 a, a.c-title-text, a');
                        var p = item.querySelector('.content-right_8Zs40, .c-abstract, .c-span-last, p');
                        if (a) pushRes(a.innerText, a.href, p ? p.innerText : '');
                    });
                } else if (host.indexOf('duckduckgo.com') >= 0) {
                    document.querySelectorAll('.result').forEach(function(item) {
                        var a = item.querySelector('a.result__a, h2 a');
                        var p = item.querySelector('.result__snippet');
                        if (a) pushRes(a.innerText, a.href, p ? p.innerText : '');
                    });
                } else if (host.indexOf('google.') >= 0) {
                    document.querySelectorAll('div.g').forEach(function(item) {
                        var a = item.querySelector('a');
                        var h = item.querySelector('h3');
                        var p = item.querySelector('div[data-sncf], .VwiC3b');
                        if (a && h) pushRes(h.innerText, a.href, p ? p.innerText : '');
                    });
                } else if (host.indexOf('sogou.com') >= 0) {
                    document.querySelectorAll('.vrwrap, .rb').forEach(function(item) {
                        var a = item.querySelector('h3 a, a');
                        var p = item.querySelector('.space-txt, .str-text-info, p');
                        if (a) pushRes(a.innerText, a.href, p ? p.innerText : '');
                    });
                }

                document.querySelectorAll('[data-pa-id]').forEach(function(el) { el.removeAttribute('data-pa-id'); });
                var elements = [];
                var nextId = 1;
                var candidates = document.querySelectorAll('a[href], button, input, textarea, select, [role="button"], [role="link"]');
                for (var i = 0; i < candidates.length && elements.length < 40; i++) {
                    var el = candidates[i];
                    if (!isVisible(el)) continue;
                    var tag = (el.tagName || '').toLowerCase();
                    var inputType = (el.getAttribute('type') || '').toLowerCase();
                    if (tag === 'input' && (inputType === 'password' || inputType === 'hidden')) continue;
                    var label = clean(el.innerText || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('title') || el.value || '');
                    var href = tag === 'a' ? (el.href || '') : '';
                    if (href && !/^https?:/i.test(href)) href = '';
                    if (!label && tag !== 'input' && tag !== 'textarea') continue;
                    el.setAttribute('data-pa-id', String(nextId));
                    elements.push({
                        id: nextId,
                        tag: tag,
                        label: label.slice(0, 90),
                        href: href.slice(0, 180),
                        inputType: inputType
                    });
                    nextId++;
                }

                var mediaCards = [];
                var seenMedia = {};
                function absUrl(raw) {
                    if (!raw) return '';
                    var s = String(raw).trim();
                    if (!s || /^data:/i.test(s) || /^javascript:/i.test(s)) return '';
                    if (s.indexOf('//') === 0) s = 'https:' + s;
                    try {
                        var u = new URL(s, location.href);
                        if (u.protocol !== 'http:' && u.protocol !== 'https:') return '';
                        return u.href;
                    } catch (e) {
                        return '';
                    }
                }
                function pickCover(container) {
                    if (!container || !container.querySelectorAll) return '';
                    var imgs = container.querySelectorAll('img');
                    for (var k = 0; k < imgs.length; k++) {
                        var im = imgs[k];
                        var rawSrc = im.currentSrc || im.getAttribute('src') || im.getAttribute('data-src') || im.getAttribute('data-original') || im.getAttribute('data-lazy-src') || '';
                        var src = absUrl(rawSrc);
                        if (!src) continue;
                        var rect = im.getBoundingClientRect ? im.getBoundingClientRect() : { width: 0, height: 0 };
                        var w = Math.max(im.naturalWidth || 0, rect.width || 0);
                        var h = Math.max(im.naturalHeight || 0, rect.height || 0);
                        if ((w > 0 && w < 48) || (h > 0 && h < 48)) continue;
                        return src;
                    }
                    return '';
                }
                var durationRe = /\b\d{1,2}:\d{2}(?::\d{2})?\b/;
                var videoPathRe = /(\/video\/BV[0-9A-Za-z]+|\/video\/av\d+|watch\?v=|\/mv\/|\/x\/cover\/)/i;
                var anchors = document.querySelectorAll('a[href]');
                for (var j = 0; j < anchors.length && mediaCards.length < 10; j++) {
                    var a = anchors[j];
                    var aHref = absUrl(a.getAttribute('href') || a.href || '');
                    if (!aHref || seenMedia[aHref]) continue;
                    var isVideoLink = videoPathRe.test(aHref);
                    var cover = pickCover(a);
                    var cardBox = a;
                    if (!cover && isVideoLink && a.parentElement) {
                        cover = pickCover(a.parentElement);
                        if (cover) cardBox = a.parentElement;
                    }
                    if (!cover && !isVideoLink) continue;
                    if (!isVideoLink && a.getBoundingClientRect) {
                        var ar = a.getBoundingClientRect();
                        if (ar.width < 90 && ar.height < 60) continue;
                    }
                    var titleEl = cardBox.querySelector ? cardBox.querySelector('h1, h2, h3, h4, .title, .bili-video-card__info--tit, [class*="title"]') : null;
                    var imgEl = cardBox.querySelector ? cardBox.querySelector('img[alt]') : null;
                    var rawTitle = clean((titleEl && titleEl.innerText) || (imgEl && imgEl.getAttribute('alt')) || a.getAttribute('title') || a.innerText || '');
                    if (!rawTitle && !cover) continue;
                    var rawText = clean(cardBox.innerText || a.innerText || '');
                    var dm = durationRe.exec(rawText);
                    var duration = dm ? dm[0] : '';
                    seenMedia[aHref] = true;
                    mediaCards.push({
                        title: rawTitle.slice(0, 100),
                        url: aHref,
                        coverUrl: cover,
                        duration: duration
                    });
                }

                var root = document.querySelector('main, article, [role="main"]') || document.body;
                var text = '';
                if (root) {
                    var clone = root.cloneNode(true);
                    clone.querySelectorAll('script, style, noscript, svg, template, iframe, nav, footer, header').forEach(function(n) { n.remove(); });
                    text = (clone.innerText || clone.textContent || '').trim();
                }

                return JSON.stringify({
                    url: location.href || '',
                    title: document.title || '',
                    scrollY: Math.round(window.scrollY || 0),
                    scrollHeight: Math.round((document.documentElement && document.documentElement.scrollHeight) || 0),
                    viewportHeight: Math.round(window.innerHeight || 0),
                    results: results,
                    elements: elements,
                    mediaCards: mediaCards,
                    text: text.slice(0, 20000)
                });
            } catch (e) {
                return JSON.stringify({ url: location.href || '', title: document.title || '', results: [], elements: [], text: '提取页面失败: ' + (e && e.message ? e.message : String(e)) });
            }
        })();
    """.trimIndent()

    fun buildClickElementJs(elementId: Int): String = """
        (function() {
            var el = document.querySelector('[data-pa-id="$elementId"]');
            if (!el) return JSON.stringify({ ok: false, error: '未找到元素 [$elementId]，请先调用 read_page 刷新元素列表。' });
            var tag = (el.tagName || '').toLowerCase();
            var type = (el.getAttribute('type') || '').toLowerCase();
            if (tag === 'input' && type === 'password') {
                return JSON.stringify({ ok: false, error: 'PASSWORD_FIELD_BLOCKED: 出于安全原因，禁止自动操作密码框。' });
            }
            if (el.scrollIntoView) el.scrollIntoView({ behavior: 'instant', block: 'center' });
            el.click();
            return JSON.stringify({ ok: true, label: (el.innerText || el.getAttribute('aria-label') || el.value || tag).trim().slice(0, 60) });
        })();
    """.trimIndent()

    fun buildTypeElementJs(elementId: Int, text: String, submit: Boolean, allowPassword: Boolean = false): String {
        val quotedText = jsQuote(text)
        val pwdCheck = if (allowPassword) "" else """
                if (type === 'password') {
                    return JSON.stringify({ ok: false, error: 'PASSWORD_FIELD_BLOCKED: 隐私护盾已屏蔽密码框，请在 4 档无限制模式提示词中明确提及「密码」。' });
                }
        """.trimIndent()
        return """
            (function() {
                var el = document.querySelector('[data-pa-id="$elementId"]');
                if (!el) return JSON.stringify({ ok: false, error: '未找到输入框 [$elementId]，请先调用 read_page 刷新元素列表。' });
                var type = (el.getAttribute('type') || '').toLowerCase();
                $pwdCheck
                if (el.scrollIntoView) el.scrollIntoView({ behavior: 'instant', block: 'center' });
                el.focus();
                var valueSetter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
                var textAreaSetter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value');
                var tag = (el.tagName || '').toLowerCase();
                var val = $quotedText;
                if (tag === 'input' && valueSetter && valueSetter.set) {
                    valueSetter.set.call(el, val);
                } else if (tag === 'textarea' && textAreaSetter && textAreaSetter.set) {
                    textAreaSetter.set.call(el, val);
                } else {
                    el.value = val;
                }
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
                if (${if (submit) "true" else "false"}) {
                    el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    el.dispatchEvent(new KeyboardEvent('keypress', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    if (el.form && el.form.submit) {
                        el.form.submit();
                    }
                }
                return JSON.stringify({ ok: true, submitted: ${if (submit) "true" else "false"} });
            })();
        """.trimIndent()
    }

    fun buildScrollJs(direction: String): String = when (direction.trim().lowercase()) {
        "up" -> "window.scrollBy(0, -Math.round(window.innerHeight * 0.8));"
        "top" -> "window.scrollTo(0, 0);"
        "bottom" -> "window.scrollTo(0, document.documentElement.scrollHeight);"
        else -> "window.scrollBy(0, Math.round(window.innerHeight * 0.8));"
    }

    fun isBrowserErrorPage(loadError: String?, page: ExtractedWebPage?): Boolean {
        if (!loadError.isNullOrBlank()) return true
        val url = page?.url?.trim()?.lowercase().orEmpty()
        if (url.startsWith("chrome-error://") || url.startsWith("about:neterror")) return true
        val text = page?.text.orEmpty()
        if (url.isEmpty() && text.contains("net::ERR_", ignoreCase = true)) return true
        return false
    }
}
