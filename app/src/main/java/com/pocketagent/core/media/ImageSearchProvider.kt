package com.pocketagent.core.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

interface ImageSearchProvider {
    val id: String
    val displayName: String
    val defaultReferer: String? get() = null
    suspend fun search(request: ImageSearchRequest): Result<List<ImageSearchResult>>
}

private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

private const val WIKIPEDIA_USER_AGENT = "PocketAgent/0.2 (Android)"
private const val HTML_ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"

private val sharedJson = Json { ignoreUnknownKeys = true }

private fun OkHttpClient.forImageSearch(): OkHttpClient = newBuilder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(8, TimeUnit.SECONDS)
    .followRedirects(true)
    .build()

object BingImageSearchParser {
    private val mDoubleQuoteRegex = Regex("m=\"(\\{[^\"]+\\})\"")
    private val mSingleQuoteRegex = Regex("m='(\\{[^']+\\})'")

    fun parseHtml(html: String, limit: Int): List<ImageSearchResult> {
        if (html.isBlank() || limit <= 0) return emptyList()
        val matches = buildList {
            mDoubleQuoteRegex.findAll(html).forEach { add(it.groupValues[1]) }
            if (isEmpty()) {
                mSingleQuoteRegex.findAll(html).forEach { add(it.groupValues[1]) }
            }
        }
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<ImageSearchResult>()
        for (rawAttr in matches) {
            if (results.size >= limit) break
            val decoded = ImageUrlSanitizer.decodeHtmlEntities(rawAttr)
            val obj = runCatching { sharedJson.parseToJsonElement(decoded).jsonObject }.getOrNull() ?: continue
            val murl = obj["murl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val turl = obj["turl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val purl = obj["purl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val titleRaw = obj["t"]?.jsonPrimitive?.contentOrNull
                ?: obj["desc"]?.jsonPrimitive?.contentOrNull
                ?: ""

            val validPrimary = murl.takeIf { ImageUrlSanitizer.isSafeRemoteImageUrl(it) }
            val validThumb = turl.takeIf { ImageUrlSanitizer.isSafeRemoteImageUrl(it) }
            val imageUrl = validPrimary ?: validThumb ?: continue
            if (!seen.add(imageUrl)) continue
            val thumbnailUrl = if (validPrimary != null) validThumb.orEmpty() else ""

            results += ImageSearchResult(
                title = ImageUrlSanitizer.decodeHtmlEntities(titleRaw).replace(Regex("\\s+"), " ").trim(),
                imageUrl = imageUrl,
                thumbnailUrl = thumbnailUrl,
                sourcePageUrl = purl.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty(),
                providerId = "bing"
            )
        }
        return results
    }
}

class BingImageSearchProvider(
    httpClient: OkHttpClient,
    private val baseUrl: String = "https://cn.bing.com"
) : ImageSearchProvider {

    private val searchClient: OkHttpClient = httpClient.forImageSearch()

    override val id: String = "bing"
    override val displayName: String = "必应图片"

    override suspend fun search(request: ImageSearchRequest): Result<List<ImageSearchResult>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val encoded = URLEncoder.encode(request.query.trim(), StandardCharsets.UTF_8.name())
                val rootBase = baseUrl.trimEnd('/')
                val searchUrl = "$rootBase/images/search?q=$encoded&form=HDRSC2&first=1"
                val primaryResult = fetchBingHtml(searchUrl, request.limit)
                val primaryItems = primaryResult.getOrNull().orEmpty()
                if (primaryItems.isNotEmpty()) {
                    return@runCatching primaryItems
                }

                // Fallback to /images/async only when the standard search page fails or yields no results
                val fetchCount = (request.limit * 3).coerceIn(8, 24)
                val asyncUrl = "$rootBase/images/async?q=$encoded&first=0&count=$fetchCount&mmasync=1"
                val asyncResult = fetchBingHtml(asyncUrl, request.limit)
                asyncResult.getOrElse { asyncErr ->
                    throw primaryResult.exceptionOrNull() ?: asyncErr
                }
            }
        }

    private fun fetchBingHtml(url: String, limit: Int): Result<List<ImageSearchResult>> = runCatching {
        val httpReq = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept", HTML_ACCEPT)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .build()
        searchClient.newCall(httpReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Bing 图片搜索返回 HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            BingImageSearchParser.parseHtml(body, limit)
        }
    }
}

object So360ImageSearchParser {
    fun parseJson(body: String, limit: Int): List<ImageSearchResult> {
        if (body.isBlank() || limit <= 0) return emptyList()
        val root = runCatching { sharedJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val list = root["list"] as? JsonArray ?: return emptyList()

        val seen = LinkedHashSet<String>()
        val results = mutableListOf<ImageSearchResult>()
        for (elem in list) {
            if (results.size >= limit) break
            val obj = elem as? JsonObject ?: continue
            val img = obj["img"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val thumb = obj["thumb"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val thumbBak = obj["thumb_bak"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val link = obj["link"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val titleRaw = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val width = obj["width"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: obj["width"]?.jsonPrimitive?.intOrNull ?: 0
            val height = obj["height"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: obj["height"]?.jsonPrimitive?.intOrNull ?: 0

            val validImg = img.takeIf { ImageUrlSanitizer.isSafeRemoteImageUrl(it) }
            val thumbCandidates = listOf(thumb, thumbBak).filter { ImageUrlSanitizer.isSafeRemoteImageUrl(it) }
            val bestThumb = thumbCandidates.firstOrNull { it.startsWith("https://") }
                ?: thumbCandidates.firstOrNull().orEmpty()

            val imageUrl = validImg ?: bestThumb.takeIf { it.isNotEmpty() } ?: continue
            if (!seen.add(imageUrl)) continue
            val fallbackThumb = if (validImg != null && bestThumb != imageUrl) bestThumb else ""

            results += ImageSearchResult(
                title = ImageUrlSanitizer.decodeHtmlEntities(titleRaw)
                    .replace(Regex("<[^>]+>"), "")
                    .replace(Regex("\\s+"), " ")
                    .trim(),
                imageUrl = imageUrl,
                thumbnailUrl = fallbackThumb,
                sourcePageUrl = link.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty(),
                width = width.coerceAtLeast(0),
                height = height.coerceAtLeast(0),
                providerId = "so360"
            )
        }
        return results
    }
}

class So360ImageSearchProvider(
    httpClient: OkHttpClient,
    private val baseUrl: String = "https://image.so.com"
) : ImageSearchProvider {

    private val searchClient: OkHttpClient = httpClient.forImageSearch()

    override val id: String = "so360"
    override val displayName: String = "360 图片"
    override val defaultReferer: String = "https://image.so.com/"

    override suspend fun search(request: ImageSearchRequest): Result<List<ImageSearchResult>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val encoded = URLEncoder.encode(request.query.trim(), StandardCharsets.UTF_8.name())
                val fetchCount = (request.limit * 3).coerceIn(8, 24)
                val url = "${baseUrl.trimEnd('/')}/j?q=$encoded&sn=0&pn=$fetchCount"
                val httpReq = Request.Builder()
                    .url(url)
                    .header("User-Agent", DESKTOP_USER_AGENT)
                    .header("Referer", defaultReferer)
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .build()
                searchClient.newCall(httpReq).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("360 图片搜索返回 HTTP ${resp.code}")
                    }
                    val body = resp.body?.string().orEmpty()
                    So360ImageSearchParser.parseJson(body, request.limit)
                }
            }
        }
}

object WikipediaImageSearchParser {
    fun parseJson(body: String, limit: Int): List<ImageSearchResult> {
        if (body.isBlank() || limit <= 0) return emptyList()
        val root = runCatching { sharedJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val pagesObj = root["query"]?.jsonObject?.get("pages") as? JsonObject ?: return emptyList()

        val sortedPages = pagesObj.values
            .mapNotNull { it as? JsonObject }
            .sortedBy { it["index"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE }

        val seen = LinkedHashSet<String>()
        val results = mutableListOf<ImageSearchResult>()
        for (page in sortedPages) {
            if (results.size >= limit) break
            val title = page["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val fullUrl = page["fullurl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val thumbObj = page["thumbnail"] as? JsonObject
            val origObj = page["original"] as? JsonObject

            val thumbSrc = thumbObj?.get("source")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val origSrc = origObj?.get("source")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

            val validThumb = thumbSrc.takeIf { ImageUrlSanitizer.isSafeRemoteImageUrl(it) }
            val validOrig = origSrc.takeIf { ImageUrlSanitizer.isSafeRemoteImageUrl(it) }

            val imageUrl = validThumb ?: validOrig ?: continue
            if (!seen.add(imageUrl)) continue
            val fallbackUrl = when {
                validThumb != null && validOrig != null && validOrig != validThumb -> validOrig
                else -> ""
            }
            val chosenObj = if (validThumb != null) thumbObj else origObj
            val width = chosenObj?.get("width")?.jsonPrimitive?.intOrNull ?: 0
            val height = chosenObj?.get("height")?.jsonPrimitive?.intOrNull ?: 0

            results += ImageSearchResult(
                title = title,
                imageUrl = imageUrl,
                thumbnailUrl = fallbackUrl,
                sourcePageUrl = fullUrl.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty(),
                width = width.coerceAtLeast(0),
                height = height.coerceAtLeast(0),
                providerId = "wikipedia"
            )
        }
        return results
    }
}

class WikipediaImageSearchProvider(
    httpClient: OkHttpClient,
    private val zhBaseUrl: String = "https://zh.wikipedia.org",
    private val enBaseUrl: String = "https://en.wikipedia.org"
) : ImageSearchProvider {

    private val searchClient: OkHttpClient = httpClient.forImageSearch()

    override val id: String = "wikipedia"
    override val displayName: String = "维基百科"

    override suspend fun search(request: ImageSearchRequest): Result<List<ImageSearchResult>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val query = request.query.trim()
                val hasCjk = query.any { ch -> ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' }
                val base = if (hasCjk) zhBaseUrl else enBaseUrl
                val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
                val fetchCount = (request.limit * 2).coerceIn(5, 12)
                val url = "${base.trimEnd('/')}/w/api.php?action=query&format=json&generator=prefixsearch" +
                    "&gpssearch=$encoded&gpslimit=$fetchCount&prop=pageimages|info&piprop=thumbnail|original" +
                    "&pithumbsize=960&inprop=url"
                val httpReq = Request.Builder()
                    .url(url)
                    .header("User-Agent", WIKIPEDIA_USER_AGENT)
                    .build()
                searchClient.newCall(httpReq).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("维基百科图片搜索返回 HTTP ${resp.code}")
                    }
                    val body = resp.body?.string().orEmpty()
                    WikipediaImageSearchParser.parseJson(body, request.limit)
                }
            }
        }
}

/**
 * Orchestrates pluggable [ImageSearchProvider] instances with automatic fallback,
 * URL deduplication, and load-hint registration for downstream image loaders.
 */
class ImageSearchService(
    private val providers: List<ImageSearchProvider>,
    private val hintStore: ImageLoadHintStore? = null
) {
    fun availableSources(): List<String> = providers.map { it.id }

    suspend fun search(request: ImageSearchRequest): Result<ImageSearchResponse> {
        val cleanedQuery = request.query.trim()
        if (cleanedQuery.isEmpty()) {
            return Result.failure(IllegalArgumentException("搜索关键词不能为空。"))
        }
        val safeLimit = request.limit.coerceIn(1, 8)
        val requestedSource = request.source?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "auto" }

        val candidates: List<ImageSearchProvider> = if (requestedSource != null) {
            val matched = providers.firstOrNull { it.id.equals(requestedSource, ignoreCase = true) }
                ?: return Result.failure(
                    IllegalArgumentException(
                        "不支持的图源：$requestedSource（可用：${availableSources().joinToString(", ")}）"
                    )
                )
            listOf(matched)
        } else {
            providers
        }

        if (candidates.isEmpty()) {
            return Result.failure(IllegalStateException("尚未配置任何可用的图片搜索源。"))
        }

        var lastError: Throwable? = null
        val normalizedReq = ImageSearchRequest(
            query = cleanedQuery,
            limit = safeLimit,
            source = requestedSource
        )

        for (provider in candidates) {
            val res = provider.search(normalizedReq)
            val items = res.getOrElse { err ->
                lastError = err
                continue
            }
            val deduped = items
                .asSequence()
                .filter { ImageUrlSanitizer.isSafeRemoteImageUrl(it.imageUrl) }
                .distinctBy { it.imageUrl }
                .take(safeLimit)
                .map { item ->
                    if (item.providerId.isBlank()) item.copy(providerId = provider.id) else item
                }
                .toList()

            if (deduped.isNotEmpty()) {
                hintStore?.let { store ->
                    for (item in deduped) {
                        store.put(
                            primaryUrl = item.imageUrl,
                            hint = ImageLoadHint(
                                fallbackUrl = item.thumbnailUrl.takeIf { it.isNotBlank() && it != item.imageUrl },
                                referer = item.sourcePageUrl.takeIf { it.isNotBlank() } ?: provider.defaultReferer,
                                fallbackReferer = provider.defaultReferer
                            )
                        )
                    }
                }
                return Result.success(
                    ImageSearchResponse(
                        query = cleanedQuery,
                        providerId = provider.id,
                        items = deduped
                    )
                )
            }
        }

        val errMsg = lastError?.message?.takeIf { it.isNotBlank() } ?: "未找到相关图片"
        return Result.failure(IOException("图片搜索未获取到结果：$errMsg"))
    }
}
