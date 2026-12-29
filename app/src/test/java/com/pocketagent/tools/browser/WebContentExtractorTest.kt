package com.pocketagent.tools.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebContentExtractorTest {

    @Test
    fun normalizeAndValidateUrl_allowsHttpHttpsAndBareDomains_blocksDangerousSchemes() {
        assertEquals("https://example.com/a", WebContentExtractor.normalizeAndValidateUrl("https://example.com/a").getOrNull())
        assertEquals("http://192.168.1.5:8080/test", WebContentExtractor.normalizeAndValidateUrl("http://192.168.1.5:8080/test").getOrNull())
        assertEquals("https://kotlinlang.org/docs", WebContentExtractor.normalizeAndValidateUrl("kotlinlang.org/docs").getOrNull())

        assertTrue(WebContentExtractor.normalizeAndValidateUrl("file:///etc/passwd").isFailure)
        assertTrue(WebContentExtractor.normalizeAndValidateUrl("content://com.android.providers/1").isFailure)
        assertTrue(WebContentExtractor.normalizeAndValidateUrl("javascript:alert(1)").isFailure)
        assertTrue(WebContentExtractor.normalizeAndValidateUrl("data:text/html,hi").isFailure)
        assertTrue(WebContentExtractor.normalizeAndValidateUrl("not a url").isFailure)
    }

    @Test
    fun buildSearchUrl_encodesQueryAcrossEngines() {
        val bing = WebContentExtractor.buildSearchUrl("Kotlin 协程", "bing")
        assertTrue(bing.startsWith("https://cn.bing.com/search?q="))
        assertTrue(bing.contains("Kotlin+"))

        val baidu = WebContentExtractor.buildSearchUrl("天气", "baidu")
        assertTrue(baidu.startsWith("https://www.baidu.com/s?wd="))

        val ddg = WebContentExtractor.buildSearchUrl("android", "duckduckgo")
        assertTrue(ddg.startsWith("https://html.duckduckgo.com/html/?q=android"))

        val fallback = WebContentExtractor.buildSearchUrl("test", "unknown_engine")
        assertTrue(fallback.startsWith("https://cn.bing.com/search?q=test"))
    }

    @Test
    fun parseAndFormatExtractedPage_handlesSearchResultsElementsPasswordFilterAndBotDetection() {
        val rawJson = """
            {
              "url": "https://cn.bing.com/search?q=test",
              "title": "test - 搜索",
              "scrollY": 0,
              "scrollHeight": 2000,
              "viewportHeight": 800,
              "results": [
                {"title": "Example Result", "url": "https://example.com", "snippet": "A concise snippet."}
              ],
              "elements": [
                {"id": 1, "tag": "input", "label": "密码", "inputType": "password"},
                {"id": 2, "tag": "input", "label": "搜索框", "inputType": "search"},
                {"id": 3, "tag": "a", "label": "Example Result", "href": "https://example.com"}
              ],
              "text": "这里是正文摘要内容。"
            }
        """.trimIndent()

        val page = WebContentExtractor.parseExtractedPage(rawJson)
        assertNotNull(page)
        assertEquals(1, page!!.results.size)
        // Password input must be stripped at parse time too
        assertEquals(listOf(2, 3), page.elements.map { it.id })

        val formatted = WebContentExtractor.formatExtractedPage(page)
        assertTrue(formatted.contains("Example Result"))
        assertTrue(formatted.contains("https://example.com"))
        assertTrue(formatted.contains("[2] input(search)"))
        assertTrue(!formatted.contains("password"))

        assertNull(WebContentExtractor.detectBotChallenge("正常标题", "正常正文", "https://example.com"))
        assertNotNull(WebContentExtractor.detectBotChallenge("安全验证", "请拖动滑块完成拼图", "https://example.com"))
    }

    @Test
    fun isBrowserErrorPage_detectsLoadErrorsAndErrorUrls() {
        val normalPage = ExtractedWebPage(
            url = "https://example.com/article",
            title = "Normal Page",
            text = "正文内容"
        )
        assertFalse(WebContentExtractor.isBrowserErrorPage(null, normalPage))
        assertTrue(WebContentExtractor.isBrowserErrorPage("net::ERR_CONNECTION_RESET", normalPage))

        val chromeErrPage = ExtractedWebPage(
            url = "chrome-error://chromewebdata/",
            title = "网页无法打开",
            text = "net::ERR_CONNECTION_RESET"
        )
        assertTrue(WebContentExtractor.isBrowserErrorPage(null, chromeErrPage))

        val blankErrPage = ExtractedWebPage(
            url = "",
            title = "",
            text = "net::ERR_NAME_NOT_RESOLVED"
        )
        assertTrue(WebContentExtractor.isBrowserErrorPage(null, blankErrPage))
    }
}
