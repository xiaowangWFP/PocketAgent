package com.pocketagent.core.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class LinkPreviewMetadata(
    val coverUrl: String? = null,
    val resolvedAtMs: Long = 0L
)

interface LinkPreviewResolver {
    suspend fun resolveCoverUrl(targetUrl: String): String?
}

private const val PREVIEW_MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

private const val MAX_PREVIEW_HTML_BYTES = 96 * 1024
private const val MAX_PREVIEW_CACHE_ENTRIES = 300

/**
 * Decoupled asynchronous cover-image resolver for rich video detail links (`[title](videoUrl)`).
 * Reads only the first 96 KB of HTML to extract `og:image`/`twitter:image`, derives YouTube covers
 * directly with zero network calls, caches hits on disk, and deduplicates concurrent requests.
 */
class DefaultLinkPreviewResolver(
    httpClient: OkHttpClient,
    private val cacheFile: File?,
    private val hintStore: ImageLoadHintStore? = null,
    private val maxEntries: Int = MAX_PREVIEW_CACHE_ENTRIES
) : LinkPreviewResolver {

    private val client: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, LinkPreviewMetadata>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LinkPreviewMetadata>?): Boolean =
            size > maxEntries.coerceAtLeast(1)
    }
    private val negativeMemoryCache = ConcurrentHashMap.newKeySet<String>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<String?>>()

    init {
        loadFromDisk()
    }

    override suspend fun resolveCoverUrl(targetUrl: String): String? {
        val cleaned = targetUrl.trim()
        if (!ImageUrlSanitizer.isSafeHttpUrl(cleaned)) return null

        // 1. Check in-memory / disk positive cache & negative memory cache
        synchronized(lock) {
            cache[cleaned]?.coverUrl?.let { return it }
        }
        if (cleaned in negativeMemoryCache) return null

        // 2. Zero-network derivation for YouTube video links
        MediaSourceClassifier.extractYouTubeVideoId(cleaned)?.let { videoId ->
            val ytCover = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            savePositive(cleaned, ytCover, "https://www.youtube.com/")
            return ytCover
        }

        // 3. Deduplicate concurrent fetches for the same URL
        val deferred = CompletableDeferred<String?>()
        val existing = inFlight.putIfAbsent(cleaned, deferred)
        if (existing != null) {
            return existing.await()
        }

        return try {
            val resolved = withContext(Dispatchers.IO) {
                fetchCoverFromHtml(cleaned)
            }
            if (!resolved.isNullOrBlank()) {
                savePositive(cleaned, resolved, cleaned)
            } else {
                negativeMemoryCache += cleaned
            }
            deferred.complete(resolved)
            resolved
        } catch (_: Throwable) {
            negativeMemoryCache += cleaned
            deferred.complete(null)
            null
        } finally {
            inFlight.remove(cleaned)
        }
    }

    private fun fetchCoverFromHtml(targetUrl: String): String? {
        val fetchUrl = normalizeFetchUrl(targetUrl)
        val req = Request.Builder()
            .url(fetchUrl)
            .header("User-Agent", PREVIEW_MOBILE_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val ct = resp.header("Content-Type")?.lowercase().orEmpty()
            if (ct.isNotEmpty() && !ct.contains("html") && !ct.contains("xml")) return@use null
            val body = resp.body ?: return@use null
            val htmlHead = readBoundedHead(body.byteStream(), MAX_PREVIEW_HTML_BYTES)
            MediaSourceClassifier.extractMetaCoverUrl(htmlHead)
        }
    }

    private fun normalizeFetchUrl(targetUrl: String): String {
        val uri = runCatching { URI(targetUrl) }.getOrNull() ?: return targetUrl
        val host = uri.host?.lowercase().orEmpty()
        return if (host == "www.bilibili.com" || host == "bilibili.com") {
            targetUrl.replaceFirst(Regex("^https?://(?:www\\.)?bilibili\\.com", RegexOption.IGNORE_CASE), "https://m.bilibili.com")
        } else {
            targetUrl
        }
    }

    private fun readBoundedHead(input: java.io.InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        val buf = ByteArray(4 * 1024)
        var total = 0
        input.use { stream ->
            while (total < maxBytes) {
                val read = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun savePositive(targetUrl: String, coverUrl: String, referer: String?) {
        hintStore?.put(
            primaryUrl = coverUrl,
            hint = ImageLoadHint(
                fallbackUrl = null,
                referer = referer,
                fallbackReferer = referer
            )
        )
        synchronized(lock) {
            cache[targetUrl] = LinkPreviewMetadata(coverUrl = coverUrl, resolvedAtMs = System.currentTimeMillis())
            saveToDiskLocked()
        }
    }

    private fun loadFromDisk() {
        val file = cacheFile ?: return
        if (!file.exists() || !file.isFile || file.length() == 0L) return
        runCatching {
            val root = json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
            synchronized(lock) {
                for ((key, value) in root) {
                    val obj = value as? JsonObject ?: continue
                    val cover = obj["coverUrl"]?.jsonPrimitive?.contentOrNull?.takeIf {
                        ImageUrlSanitizer.isSafeRemoteImageUrl(it)
                    } ?: continue
                    val ts = obj["resolvedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L
                    cache[key] = LinkPreviewMetadata(coverUrl = cover, resolvedAtMs = ts)
                }
            }
        }
    }

    private fun saveToDiskLocked() {
        val file = cacheFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val obj = buildJsonObject {
                for ((key, meta) in cache) {
                    val cover = meta.coverUrl ?: continue
                    put(
                        key,
                        buildJsonObject {
                            put("coverUrl", cover)
                            put("resolvedAtMs", meta.resolvedAtMs)
                        }
                    )
                }
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(obj.toString(), Charsets.UTF_8)
            if (file.exists() && !tmp.renameTo(file)) {
                file.writeText(obj.toString(), Charsets.UTF_8)
                tmp.delete()
            } else if (!file.exists()) {
                tmp.renameTo(file)
            }
        }
    }
}
