package com.pocketagent.core.media

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ImageSearchProvidersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val client = OkHttpClient()

    @Test
    fun imageUrlSanitizer_validatesSchemesExtensionsAltAndEntities() {
        assertTrue(ImageUrlSanitizer.isSafeRemoteImageUrl("https://example.com/a/bird.jpg"))
        assertTrue(ImageUrlSanitizer.isSafeRemoteImageUrl("http://example.com/a_(adult).png?x=1"))
        assertFalse(ImageUrlSanitizer.isSafeRemoteImageUrl("https://example.com/icon.svg"))
        assertFalse(ImageUrlSanitizer.isSafeRemoteImageUrl("https://example.com/favicon.ico?v=2"))
        assertFalse(ImageUrlSanitizer.isSafeRemoteImageUrl("data:image/png;base64,AAAA"))
        assertFalse(ImageUrlSanitizer.isSafeRemoteImageUrl("javascript:alert(1)"))
        assertFalse(ImageUrlSanitizer.isSafeRemoteImageUrl("file:///sdcard/a.jpg"))
        assertFalse(ImageUrlSanitizer.isSafeRemoteImageUrl("https://example.com/with space.jpg"))

        assertTrue(ImageUrlSanitizer.isLocalImageSource("/storage/emulated/0/DCIM/a.jpg"))
        assertTrue(ImageUrlSanitizer.isLocalImageSource("file:///sdcard/a.jpg"))
        assertTrue(ImageUrlSanitizer.isLocalImageSource("content://media/external/images/media/1"))
        assertFalse(ImageUrlSanitizer.isLocalImageSource("https://example.com/a.jpg"))

        assertTrue(ImageUrlSanitizer.isSafeLocalImageSource("/storage/emulated/0/Download/my photo 1.jpg"))
        assertTrue(ImageUrlSanitizer.isSafeLocalImageSource("file:///sdcard/DCIM/a.png"))
        assertTrue(ImageUrlSanitizer.isSafeLocalImageSource("content://media/external/images/media/42"))
        assertFalse(ImageUrlSanitizer.isSafeLocalImageSource("/system/media/wall.png"))
        assertFalse(ImageUrlSanitizer.isSafeLocalImageSource("/data/data/com.pocketagent/shared_prefs/a.png"))
        assertFalse(ImageUrlSanitizer.isSafeLocalImageSource("/storage/emulated/0/Download/../Android/data/x.jpg"))
        assertFalse(ImageUrlSanitizer.isSafeLocalImageSource("/storage/emulated/0/databases/x.png"))
        assertEquals(
            "/storage/emulated/0/DCIM/Camera/a.jpg",
            ImageUrlSanitizer.normalizeLocalFilePath("file:///sdcard/DCIM/Camera/a.jpg")
        )
        assertEquals(
            "/storage/emulated/0/Download/my photo.jpg",
            ImageUrlSanitizer.normalizeLocalFilePath("/sdcard/Download/my photo.jpg")
        )
        assertNull(ImageUrlSanitizer.normalizeLocalFilePath("content://media/external/images/media/1"))

        assertEquals(
            "夜鹭（成鸟） 摄影",
            ImageUrlSanitizer.sanitizeMarkdownAlt("夜鹭[(成鸟)]\n 摄影")
        )
        assertEquals(
            """{"a":"b&c","x":"'y'"}""",
            ImageUrlSanitizer.decodeHtmlEntities("""{&quot;a&quot;:&quot;b&amp;c&quot;,&quot;x&quot;:&quot;&#x27;y&#39;&quot;}""")
        )
        assertEquals("中文", ImageUrlSanitizer.decodeHtmlEntities("&#20013;&#x6587;"))
    }

    @Test
    fun bingProvider_parsesEntitiesDeduplicatesAndFallsBackToThumb() = runTest {
        val server = MockWebServer()
        val html = """
            <div m="{&quot;murl&quot;:&quot;https://pic.example.com/heron1.jpg&quot;,&quot;turl&quot;:&quot;https://ts1.mm.bing.net/th?id=1&amp;pid=15.1&quot;,&quot;purl&quot;:&quot;https://page.example.com/1&quot;,&quot;t&quot;:&quot;夜鹭成鸟 &amp; 栖息&quot;}"></div>
            <div m="{&quot;murl&quot;:&quot;https://pic.example.com/heron1.jpg&quot;,&quot;turl&quot;:&quot;https://ts1.mm.bing.net/dup&quot;,&quot;t&quot;:&quot;重复&quot;}"></div>
            <div m="{&quot;murl&quot;:&quot;https://pic.example.com/vector.svg&quot;,&quot;turl&quot;:&quot;https://ts2.mm.bing.net/th?id=2&amp;pid=15.1&quot;,&quot;t&quot;:&quot;SVG降级缩略图&quot;}"></div>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(html))
        server.start()
        try {
            val provider = BingImageSearchProvider(client, baseUrl = server.url("").toString())
            val items = provider.search(ImageSearchRequest("夜鹭", limit = 4)).getOrThrow()
            assertEquals(2, items.size)
            assertEquals("https://pic.example.com/heron1.jpg", items[0].imageUrl)
            assertEquals("https://ts1.mm.bing.net/th?id=1&pid=15.1", items[0].thumbnailUrl)
            assertEquals("夜鹭成鸟 & 栖息", items[0].title)
            assertEquals("https://page.example.com/1", items[0].sourcePageUrl)
            // .svg murl skipped -> falls back to valid turl
            assertEquals("https://ts2.mm.bing.net/th?id=2&pid=15.1", items[1].imageUrl)
            assertEquals("", items[1].thumbnailUrl)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun so360Provider_parsesJsonAndPrefersHttpsThumbFallback() = runTest {
        val server = MockWebServer()
        val jsonBody = """
            {
              "list": [
                {
                  "title": "<b>夜鹭</b>栖息",
                  "img": "http://p0.so.qhimg.com/heron.jpg",
                  "thumb": "http://p1.so.qhimg.com/heron_t.jpg",
                  "thumb_bak": "https://p1.ssl.qhimgs1.com/heron_t.jpg",
                  "width": "1344",
                  "height": "768",
                  "link": "https://pic.360.com/home"
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(jsonBody))
        server.start()
        try {
            val provider = So360ImageSearchProvider(client, baseUrl = server.url("").toString())
            val items = provider.search(ImageSearchRequest("夜鹭", limit = 3)).getOrThrow()
            assertEquals(1, items.size)
            assertEquals("夜鹭栖息", items[0].title)
            assertEquals("http://p0.so.qhimg.com/heron.jpg", items[0].imageUrl)
            assertEquals("https://p1.ssl.qhimgs1.com/heron_t.jpg", items[0].thumbnailUrl)
            assertEquals(1344, items[0].width)
            assertEquals(768, items[0].height)
            assertEquals("https://image.so.com/", server.takeRequest().getHeader("Referer"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun wikipediaProvider_routesCjkToZhAndLatinToEn() = runTest {
        val zhServer = MockWebServer()
        val enServer = MockWebServer()
        val zhBody = """
            {
              "query": {
                "pages": {
                  "22866": {
                    "index": 1,
                    "title": "夜鹭",
                    "fullurl": "https://zh.wikipedia.org/wiki/%E5%A4%9C%E9%B9%AD",
                    "thumbnail": { "source": "https://upload.wikimedia.org/zh_heron_960.jpg", "width": 960, "height": 640 },
                    "original": { "source": "https://upload.wikimedia.org/zh_heron_orig.jpg", "width": 6000, "height": 4000 }
                  }
                }
              }
            }
        """.trimIndent()
        val enBody = """
            {
              "query": {
                "pages": {
                  "100": {
                    "index": 1,
                    "title": "Black-crowned night heron",
                    "fullurl": "https://en.wikipedia.org/wiki/Black-crowned_night_heron",
                    "thumbnail": { "source": "https://upload.wikimedia.org/en_heron_960.jpg", "width": 960, "height": 600 }
                  }
                }
              }
            }
        """.trimIndent()
        zhServer.enqueue(MockResponse().setResponseCode(200).setBody(zhBody))
        enServer.enqueue(MockResponse().setResponseCode(200).setBody(enBody))
        zhServer.start()
        enServer.start()
        try {
            val provider = WikipediaImageSearchProvider(
                httpClient = client,
                zhBaseUrl = zhServer.url("").toString(),
                enBaseUrl = enServer.url("").toString()
            )
            val zhItems = provider.search(ImageSearchRequest("夜鹭", limit = 2)).getOrThrow()
            assertEquals("https://upload.wikimedia.org/zh_heron_960.jpg", zhItems[0].imageUrl)
            assertEquals("https://upload.wikimedia.org/zh_heron_orig.jpg", zhItems[0].thumbnailUrl)
            assertEquals(1, zhServer.requestCount)
            assertEquals(0, enServer.requestCount)

            val enItems = provider.search(ImageSearchRequest("Nycticorax", limit = 2)).getOrThrow()
            assertEquals("https://upload.wikimedia.org/en_heron_960.jpg", enItems[0].imageUrl)
            assertEquals(1, enServer.requestCount)
        } finally {
            zhServer.shutdown()
            enServer.shutdown()
        }
    }

    @Test
    fun imageSearchService_fallsBackOnErrorRegistersHintsAndSupportsExplicitSource() = runTest {
        val failingProvider = object : ImageSearchProvider {
            override val id = "bing"
            override val displayName = "Bing"
            override suspend fun search(request: ImageSearchRequest) =
                Result.failure<List<ImageSearchResult>>(RuntimeException("HTTP 500"))
        }
        val so360Provider = object : ImageSearchProvider {
            override val id = "so360"
            override val displayName = "360"
            override val defaultReferer = "https://image.so.com/"
            override suspend fun search(request: ImageSearchRequest) = Result.success(
                listOf(
                    ImageSearchResult(
                        title = "夜鹭1",
                        imageUrl = "https://img.example.com/1.jpg",
                        thumbnailUrl = "https://thumb.example.com/1.jpg",
                        providerId = "so360"
                    ),
                    ImageSearchResult(
                        title = "非法SVG",
                        imageUrl = "https://img.example.com/icon.svg",
                        providerId = "so360"
                    ),
                    ImageSearchResult(
                        title = "重复",
                        imageUrl = "https://img.example.com/1.jpg",
                        providerId = "so360"
                    )
                )
            )
        }
        val hintStore = PersistentImageLoadHintStore(storageFile = null)
        val service = ImageSearchService(listOf(failingProvider, so360Provider), hintStore)

        val autoResp = service.search(ImageSearchRequest("夜鹭", limit = 3, source = "auto")).getOrThrow()
        assertEquals("so360", autoResp.providerId)
        assertEquals(1, autoResp.items.size)
        val hint = hintStore.get("https://img.example.com/1.jpg")
        assertNotNull(hint)
        assertEquals("https://thumb.example.com/1.jpg", hint?.fallbackUrl)
        assertEquals("https://image.so.com/", hint?.referer)

        val explicitMissing = service.search(ImageSearchRequest("夜鹭", source = "unknown"))
        assertTrue(explicitMissing.isFailure)
        val explicitBing = service.search(ImageSearchRequest("夜鹭", source = "bing"))
        assertTrue(explicitBing.isFailure)
    }

    @Test
    fun persistentHintStore_persistsAcrossReloadAndEnforcesLruCap() {
        val file = File(tempFolder.root, "hints.json")
        val store1 = PersistentImageLoadHintStore(storageFile = file, maxEntries = 2)
        store1.put("https://a.com/1.jpg", ImageLoadHint("https://t.com/1.jpg", "https://a.com/"))
        store1.put("https://a.com/2.jpg", ImageLoadHint("https://t.com/2.jpg", null))
        // Access 1 so 2 becomes least recently used
        assertNotNull(store1.get("https://a.com/1.jpg"))
        store1.put("https://a.com/3.jpg", ImageLoadHint(null, "https://a.com/"))
        assertEquals(2, store1.size())
        assertNotNull(store1.get("https://a.com/1.jpg"))
        assertNull(store1.get("https://a.com/2.jpg"))
        assertNotNull(store1.get("https://a.com/3.jpg"))

        val reloaded = PersistentImageLoadHintStore(storageFile = file, maxEntries = 5)
        assertEquals("https://t.com/1.jpg", reloaded.get("https://a.com/1.jpg")?.fallbackUrl)
        assertEquals("https://a.com/", reloaded.get("https://a.com/3.jpg")?.referer)
        assertNull(reloaded.get("https://a.com/2.jpg"))

        // Verify fallbackReferer persistence and legacy JSON compatibility (without fallbackReferer)
        val legacyFile = File(tempFolder.root, "legacy_hints.json")
        legacyFile.writeText(
            """{"https://legacy.example/1.jpg":{"fallbackUrl":"https://cdn.example/1.jpg","referer":"https://legacy.example/"}}""",
            Charsets.UTF_8
        )
        val legacyStore = PersistentImageLoadHintStore(storageFile = legacyFile, maxEntries = 5)
        assertEquals("https://cdn.example/1.jpg", legacyStore.get("https://legacy.example/1.jpg")?.fallbackUrl)
        assertNull(legacyStore.get("https://legacy.example/1.jpg")?.fallbackReferer)
        legacyStore.put(
            "https://new.example/2.jpg",
            ImageLoadHint("https://p3.ssl.qhimgs1.com/t.jpg", "https://page.example/", "https://image.so.com/")
        )
        val reloadedNew = PersistentImageLoadHintStore(storageFile = legacyFile, maxEntries = 5)
        assertEquals("https://image.so.com/", reloadedNew.get("https://new.example/2.jpg")?.fallbackReferer)
    }

    @Test
    fun imageDecodeSizing_scalesPreviewTo75PercentAndLightboxTo100Percent() {
        val preview = ImageDecodeSizing.computeTargetSize(
            srcWidth = 1_000,
            srcHeight = 800,
            pixelScale = 0.75f,
            maxDimensionPx = 1_080
        )
        assertEquals(750, preview.width)
        assertEquals(600, preview.height)
        assertEquals(1, preview.inSampleSize)

        val clampedPreview = ImageDecodeSizing.computeTargetSize(
            srcWidth = 2_400,
            srcHeight = 1_600,
            pixelScale = 0.75f,
            maxDimensionPx = 1_080
        )
        assertEquals(1_080, clampedPreview.width)
        assertEquals(720, clampedPreview.height)
        assertEquals(2, clampedPreview.inSampleSize)

        val full = ImageDecodeSizing.computeTargetSize(
            srcWidth = 1_000,
            srcHeight = 800,
            pixelScale = 1.0f,
            maxDimensionPx = 2_560
        )
        assertEquals(1_000, full.width)
        assertEquals(800, full.height)
        assertEquals(1, full.inSampleSize)
    }

    @Test
    fun imageRefererStrategy_ordersFallbackNoRefererFirstAndPrimaryPreferredFirst() {
        val fallbackCandidates = ImageRefererStrategy.buildCandidates(
            url = "https://p3.ssl.qhimgs1.com/t0181b20275e44afc83.jpg",
            preferredReferer = "https://stock.tuchong.com/detail",
            fallbackReferer = "https://image.so.com/",
            preferNoRefererFirst = true
        )
        assertEquals(
            listOf(
                null,
                "https://image.so.com/",
                "https://stock.tuchong.com/detail",
                "https://p3.ssl.qhimgs1.com/"
            ),
            fallbackCandidates
        )

        val primaryCandidates = ImageRefererStrategy.buildCandidates(
            url = "https://pic.example.com/a.jpg",
            preferredReferer = "https://page.example.com/",
            fallbackReferer = "https://image.so.com/",
            preferNoRefererFirst = false
        )
        assertEquals("https://page.example.com/", primaryCandidates[0])
        assertNull(primaryCandidates[1])
        assertTrue("https://pic.example.com/" in primaryCandidates)
        assertEquals(primaryCandidates.size, primaryCandidates.toSet().size)
    }

    @Test
    fun bingProvider_prefersStandardSearchPageAndFallsBackToAsync() = runTest {
        val server = MockWebServer()
        val sampleHtml = """
            <div m="{&quot;murl&quot;:&quot;https://pic.example.com/heron.jpg&quot;,&quot;turl&quot;:&quot;https://ts1.mm.bing.net/th?id=1&quot;,&quot;t&quot;:&quot;夜鹭&quot;}"></div>
        """.trimIndent()
        // First call: /images/search returns empty -> falls back to /images/async
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>no results</html>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleHtml))
        server.start()
        try {
            val provider = BingImageSearchProvider(client, baseUrl = server.url("").toString())
            val items = provider.search(ImageSearchRequest("夜鹭", limit = 2)).getOrThrow()
            assertEquals(1, items.size)
            val req1 = server.takeRequest().path.orEmpty()
            val req2 = server.takeRequest().path.orEmpty()
            assertTrue(req1.startsWith("/images/search?q="))
            assertTrue(req1.contains("form=HDRSC2"))
            assertTrue(req2.startsWith("/images/async?q="))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun imageSearchService_followsDomesticFirstOrder_so360ThenBingThenWikipedia() = runTest {
        val order = mutableListOf<String>()
        fun stub(id: String, items: List<ImageSearchResult>) = object : ImageSearchProvider {
            override val id = id
            override val displayName = id
            override val defaultReferer = if (id == "so360") "https://image.so.com/" else null
            override suspend fun search(request: ImageSearchRequest): Result<List<ImageSearchResult>> {
                order += id
                return if (items.isEmpty()) Result.failure(RuntimeException("$id down")) else Result.success(items)
            }
        }
        val hintStore = PersistentImageLoadHintStore(storageFile = null)
        val service = ImageSearchService(
            listOf(
                stub("so360", emptyList()),
                stub("bing", emptyList()),
                stub("wikipedia", listOf(ImageSearchResult("夜鹭", "https://upload.wikimedia.org/a.jpg", "https://upload.wikimedia.org/orig.jpg", providerId = "wikipedia")))
            ),
            hintStore
        )
        val resp = service.search(ImageSearchRequest("夜鹭", limit = 2)).getOrThrow()
        assertEquals(listOf("so360", "bing", "wikipedia"), order)
        assertEquals("wikipedia", resp.providerId)

        // Verify fallbackReferer stored for domestic provider
        val so360HintStore = PersistentImageLoadHintStore(storageFile = null)
        val so360Svc = ImageSearchService(
            listOf(
                stub("so360", listOf(ImageSearchResult("夜鹭", "https://img.example.com/1.jpg", "https://p3.ssl.qhimgs1.com/t.jpg", "https://page.example.com/1", providerId = "so360"))),
                stub("bing", emptyList())
            ),
            so360HintStore
        )
        so360Svc.search(ImageSearchRequest("夜鹭", limit = 2)).getOrThrow()
        assertEquals("https://image.so.com/", so360HintStore.get("https://img.example.com/1.jpg")?.fallbackReferer)
    }

    @Test
    fun mediaSourceClassifier_routesAudioVideoImageDetectsAnimationAndFormatsClock() {
        assertEquals(InlineMediaType.AUDIO, MediaSourceClassifier.classify("/storage/emulated/0/Music/out.MP3"))
        assertEquals(InlineMediaType.AUDIO, MediaSourceClassifier.classify("https://cdn.example.com/voice.m4a?token=abc#t=1"))
        assertEquals(InlineMediaType.AUDIO, MediaSourceClassifier.classify("content://media/external/audio/1.opus"))
        assertEquals(InlineMediaType.VIDEO, MediaSourceClassifier.classify("/storage/emulated/0/DCIM/clip.mp4"))
        assertEquals(InlineMediaType.VIDEO, MediaSourceClassifier.classify("https://cdn.example.com/v.webm?sig=1"))
        assertEquals(InlineMediaType.IMAGE, MediaSourceClassifier.classify("/storage/emulated/0/DCIM/photo.jpg"))
        assertEquals(InlineMediaType.IMAGE, MediaSourceClassifier.classify("https://p3.ssl.qhimgs1.com/t0181b20275e44afc83"))

        assertTrue(MediaSourceClassifier.isAnimatedImageBytes("GIF89a\u0001\u0000".toByteArray(Charsets.US_ASCII)))
        assertTrue(MediaSourceClassifier.isAnimatedImageBytes("GIF87a\u0001\u0000".toByteArray(Charsets.US_ASCII)))
        val animWebp = byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            0, 0, 0, 0,
            'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(),
            'V'.code.toByte(), 'P'.code.toByte(), '8'.code.toByte(), 'X'.code.toByte(),
            0, 0, 0, 0, 0x02
        )
        assertTrue(MediaSourceClassifier.isAnimatedImageBytes(animWebp))
        val staticPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertFalse(MediaSourceClassifier.isAnimatedImageBytes(staticPng))

        assertEquals("00:00", MediaSourceClassifier.formatMediaClock(-500L))
        assertEquals("00:12", MediaSourceClassifier.formatMediaClock(12_400L))
        assertEquals("03:45", MediaSourceClassifier.formatMediaClock(225_000L))
        assertEquals("1:02:30", MediaSourceClassifier.formatMediaClock(3_750_000L))

        assertTrue(ImageUrlSanitizer.isSafeHttpUrl("https://www.bilibili.com/video/BV1xx411c7mD/"))
        assertTrue(ImageUrlSanitizer.isSafeHttpUrl("https://example.com/icon.svg"))
        assertFalse(ImageUrlSanitizer.isSafeHttpUrl("javascript:alert(1)"))

        assertEquals(MediaSourceClassifier.LinkPlatformInfo("B 站", true), MediaSourceClassifier.detectPlatform("https://m.bilibili.com/video/BV1xx"))
        assertEquals(MediaSourceClassifier.LinkPlatformInfo("YouTube", true), MediaSourceClassifier.detectPlatform("https://youtu.be/abc"))
        assertEquals(MediaSourceClassifier.LinkPlatformInfo("QQ 音乐", true), MediaSourceClassifier.detectPlatform("https://y.qq.com/n/yqq/mv/m/1.html"))
        assertEquals(MediaSourceClassifier.LinkPlatformInfo("抖音", true), MediaSourceClassifier.detectPlatform("https://www.douyin.com/video/123"))
        assertEquals(MediaSourceClassifier.LinkPlatformInfo("小红书", false), MediaSourceClassifier.detectPlatform("https://www.xiaohongshu.com/explore/123"))
        assertEquals(MediaSourceClassifier.LinkPlatformInfo("example.com", false), MediaSourceClassifier.detectPlatform("https://www.example.com/post/1"))

        // Video detail URL matching (must NOT match homepages or search pages)
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://www.bilibili.com/video/BV1Xs5szVEZ9/"))
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://m.bilibili.com/video/av123456"))
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://b23.tv/abcd123"))
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://www.youtube.com/shorts/abcdef123"))
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://www.douyin.com/video/7694568031825929701"))
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://y.qq.com/n/yqq/mv/m/014CbOjB1oMiSx.html"))
        assertTrue(MediaSourceClassifier.isRichVideoDetailUrl("https://v.qq.com/x/cover/mzc00200xyz/a001.html"))
        assertFalse(MediaSourceClassifier.isRichVideoDetailUrl("https://www.bilibili.com"))
        assertFalse(MediaSourceClassifier.isRichVideoDetailUrl("https://search.bilibili.com/all?keyword=shanghai"))
        assertFalse(MediaSourceClassifier.isRichVideoDetailUrl("https://www.youtube.com/"))
        assertFalse(MediaSourceClassifier.isRichVideoDetailUrl("https://example.com/video/123"))

        assertEquals("dQw4w9WgXcQ", MediaSourceClassifier.extractYouTubeVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", MediaSourceClassifier.extractYouTubeVideoId("https://youtu.be/dQw4w9WgXcQ"))
        assertNull(MediaSourceClassifier.extractYouTubeVideoId("https://www.bilibili.com/video/BV1Xs5szVEZ9/"))

        assertEquals(
            "https://i0.hdslb.com/bfs/archive/abc.jpg@1200w_630h",
            MediaSourceClassifier.extractMetaCoverUrl(
                """<head><meta property="og:image" content="//i0.hdslb.com/bfs/archive/abc.jpg@1200w_630h"></head>"""
            )
        )
        assertEquals(
            "https://cdn.example.com/cover.jpg?a=1&b=2",
            MediaSourceClassifier.extractMetaCoverUrl(
                """<head><meta content='http://cdn.example.com/cover.jpg?a=1&amp;b=2' name='twitter:image'></head>"""
            )
        )
    }

    @Test
    fun defaultLinkPreviewResolver_extractsOgImageCachesToDiskAndRegistersHint() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("""<html><head><meta property="og:image" content="https://i0.hdslb.com/bfs/archive/cover_ok.jpg"></head><body>ok</body></html>""")
        )
        server.start()
        try {
            val targetUrl = server.url("/video/BV1Xs5szVEZ9/").toString()
            val cacheFile = File(tempFolder.root, "previews.json")
            val hintStore = PersistentImageLoadHintStore(storageFile = null)
            val resolver = DefaultLinkPreviewResolver(client, cacheFile, hintStore)

            val first = resolver.resolveCoverUrl(targetUrl)
            assertEquals("https://i0.hdslb.com/bfs/archive/cover_ok.jpg", first)
            assertEquals(1, server.requestCount)
            assertEquals(targetUrl, hintStore.get("https://i0.hdslb.com/bfs/archive/cover_ok.jpg")?.referer)

            // Reloaded resolver hits disk cache with zero extra HTTP calls
            val reloaded = DefaultLinkPreviewResolver(client, cacheFile, hintStore)
            val second = reloaded.resolveCoverUrl(targetUrl)
            assertEquals("https://i0.hdslb.com/bfs/archive/cover_ok.jpg", second)
            assertEquals(1, server.requestCount)

            // YouTube video ID derives cover with zero HTTP calls
            val ytCover = reloaded.resolveCoverUrl("https://youtu.be/dQw4w9WgXcQ")
            assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", ytCover)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }
}
