package com.pocketagent.core.media

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import kotlin.math.max
import kotlin.math.roundToInt

data class ImageSearchResult(
    val title: String,
    val imageUrl: String,
    val thumbnailUrl: String = "",
    val sourcePageUrl: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val providerId: String = ""
)

data class ImageSearchRequest(
    val query: String,
    val limit: Int = 4,
    val source: String? = null
)

data class ImageSearchResponse(
    val query: String,
    val providerId: String,
    val items: List<ImageSearchResult>
)

data class ImageLoadHint(
    val fallbackUrl: String? = null,
    val referer: String? = null,
    val fallbackReferer: String? = null
)

interface ImageLoadHintStore {
    fun put(primaryUrl: String, hint: ImageLoadHint)
    fun get(primaryUrl: String): ImageLoadHint?
}

/**
 * Thread-safe LRU store for image fallback URLs and Referer headers.
 * Uses manual kotlinx.serialization JSON objects so R8 release builds need no reflection.
 */
class PersistentImageLoadHintStore(
    private val storageFile: File?,
    private val maxEntries: Int = 500
) : ImageLoadHintStore {

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, ImageLoadHint>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageLoadHint>?): Boolean {
            return size > maxEntries.coerceAtLeast(1)
        }
    }

    init {
        loadFromDisk()
    }

    override fun put(primaryUrl: String, hint: ImageLoadHint) {
        val key = primaryUrl.trim()
        if (key.isEmpty()) return
        val normalizedFallback = hint.fallbackUrl?.trim()?.takeIf { it.isNotEmpty() && it != key }
        val normalizedReferer = hint.referer?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedFallbackReferer = hint.fallbackReferer?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedFallback == null && normalizedReferer == null && normalizedFallbackReferer == null) return
        val normalized = ImageLoadHint(
            fallbackUrl = normalizedFallback,
            referer = normalizedReferer,
            fallbackReferer = normalizedFallbackReferer
        )
        synchronized(lock) {
            cache[key] = normalized
            saveToDiskLocked()
        }
    }

    override fun get(primaryUrl: String): ImageLoadHint? {
        val key = primaryUrl.trim()
        if (key.isEmpty()) return null
        return synchronized(lock) {
            cache[key]
        }
    }

    internal fun size(): Int = synchronized(lock) { cache.size }

    private fun loadFromDisk() {
        val file = storageFile ?: return
        if (!file.exists() || !file.isFile || file.length() == 0L) return
        runCatching {
            val text = file.readText(Charsets.UTF_8)
            val root = json.parseToJsonElement(text).jsonObject
            synchronized(lock) {
                for ((key, value) in root) {
                    val obj = value as? JsonObject ?: continue
                    val fallback = obj["fallbackUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    val referer = obj["referer"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    val fallbackReferer = obj["fallbackReferer"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    if (fallback != null || referer != null || fallbackReferer != null) {
                        cache[key] = ImageLoadHint(
                            fallbackUrl = fallback,
                            referer = referer,
                            fallbackReferer = fallbackReferer
                        )
                    }
                }
            }
        }
    }

    private fun saveToDiskLocked() {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val obj = buildJsonObject {
                for ((key, hint) in cache) {
                    put(
                        key,
                        buildJsonObject {
                            hint.fallbackUrl?.let { put("fallbackUrl", it) }
                            hint.referer?.let { put("referer", it) }
                            hint.fallbackReferer?.let { put("fallbackReferer", it) }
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

object ImageUrlSanitizer {

    private val BLOCKED_PREFIXES = listOf(
        "data:", "javascript:", "vbscript:", "file:", "content:", "intent:", "about:"
    )

    private val BLOCKED_EXTENSIONS = listOf(".svg", ".ico", ".svgz")

    private val BLOCKED_LOCAL_PREFIXES = listOf(
        "/system", "/proc", "/sys", "/dev", "/vendor", "/apex", "/odm", "/product", "/root", "/sbin"
    )

    private val BLOCKED_LOCAL_SEGMENTS = setOf("shared_prefs", "databases", ".trash")

    private val NUMERIC_HEX_ENTITY_REGEX = Regex("&#x([0-9a-fA-F]+);")
    private val NUMERIC_DEC_ENTITY_REGEX = Regex("&#(\\d+);")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun isSafeHttpUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
        val lower = trimmed.lowercase()
        if (BLOCKED_PREFIXES.any { lower.startsWith(it) }) return false
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        return !uri.host.isNullOrBlank()
    }

    fun isSafeRemoteImageUrl(raw: String): Boolean {
        if (!isSafeHttpUrl(raw)) return false
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return false
        val pathLower = uri.rawPath?.lowercase().orEmpty()
        if (BLOCKED_EXTENSIONS.any { pathLower.endsWith(it) }) return false
        return true
    }

    fun isLocalImageSource(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        return lower.startsWith("file://") ||
            lower.startsWith("content://") ||
            trimmed.startsWith("/")
    }

    fun isSafeLocalImageSource(raw: String): Boolean {
        val trimmed = raw.trim()
        if (!isLocalImageSource(trimmed)) return false
        if (trimmed.contains('\u0000')) return false
        val lower = trimmed.lowercase()
        if (lower.startsWith("content://")) {
            val remainder = trimmed.substring("content://".length)
            if (remainder.isBlank()) return false
            val segments = remainder.replace('\\', '/').split('/')
            return segments.none { it == ".." || it.lowercase() in BLOCKED_LOCAL_SEGMENTS }
        }
        val path = normalizeLocalFilePath(trimmed) ?: return false
        if (!path.startsWith("/")) return false
        val normalized = path.replace('\\', '/')
        val normLower = normalized.lowercase()
        if (BLOCKED_LOCAL_PREFIXES.any { normLower == it || normLower.startsWith("$it/") }) {
            return false
        }
        val segments = normalized.split('/')
        if (segments.any { it == ".." || it.lowercase() in BLOCKED_LOCAL_SEGMENTS }) {
            return false
        }
        return true
    }

    fun normalizeLocalFilePath(
        raw: String,
        externalStorageRoot: String = "/storage/emulated/0"
    ): String? {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase()
        if (lower.startsWith("content://")) return null
        val stripped = when {
            lower.startsWith("file://localhost/") -> trimmed.substring("file://localhost".length)
            lower.startsWith("file://") -> {
                val rest = trimmed.substring("file://".length)
                if (rest.startsWith("/")) rest else "/$rest"
            }
            trimmed.startsWith("/") -> trimmed
            else -> return null
        }
        val unified = stripped.replace('\\', '/')
        val cleanRoot = externalStorageRoot.replace('\\', '/').trimEnd('/')
        return when {
            unified == "/sdcard" -> cleanRoot
            unified.startsWith("/sdcard/") -> "$cleanRoot/${unified.removePrefix("/sdcard/")}"
            else -> unified
        }
    }

    fun originOf(rawUrl: String): String? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val portPart = if (uri.port > 0) ":${uri.port}" else ""
        return "$scheme://$host$portPart/"
    }

    fun sanitizeMarkdownAlt(raw: String, maxLen: Int = 60): String {
        val cleaned = raw
            .replace("\r", " ")
            .replace("\n", " ")
            .replace("[", "")
            .replace("]", "")
            .replace("(", "（")
            .replace(")", "）")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return "图片"
        return if (cleaned.length > maxLen) cleaned.take(maxLen).trimEnd() else cleaned
    }

    fun decodeHtmlEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        var out = raw
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
        out = NUMERIC_HEX_ENTITY_REGEX.replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(16)
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        out = NUMERIC_DEC_ENTITY_REGEX.replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(10)
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        // Decode &amp; last so double-encoded entities like &amp;quot; aren't corrupted on first pass
        return out.replace("&amp;", "&")
    }
}

data class TargetDecodeSize(
    val width: Int,
    val height: Int,
    val inSampleSize: Int
)

/**
 * Pure JVM calculator for two-stage image decoding (power-of-two subsampling followed by
 * exact pixel scaling). Allows inline previews to decode at 75% pixels and lightboxes at 100%.
 */
object ImageDecodeSizing {

    fun computeTargetSize(
        srcWidth: Int,
        srcHeight: Int,
        pixelScale: Float = 1.0f,
        maxDimensionPx: Int = 2_560
    ): TargetDecodeSize {
        val safeSrcW = srcWidth.coerceAtLeast(1)
        val safeSrcH = srcHeight.coerceAtLeast(1)
        val safeScale = pixelScale.coerceIn(0.25f, 1.0f)
        val safeMax = maxDimensionPx.coerceIn(128, 4_096)

        var targetW = (safeSrcW * safeScale).roundToInt().coerceAtLeast(1)
        var targetH = (safeSrcH * safeScale).roundToInt().coerceAtLeast(1)

        val maxTarget = max(targetW, targetH)
        if (maxTarget > safeMax) {
            val clampRatio = safeMax.toFloat() / maxTarget.toFloat()
            targetW = (targetW * clampRatio).roundToInt().coerceAtLeast(1)
            targetH = (targetH * clampRatio).roundToInt().coerceAtLeast(1)
        }

        var sample = 1
        while ((safeSrcW / (sample * 2)) >= targetW && (safeSrcH / (sample * 2)) >= targetH) {
            sample *= 2
        }
        return TargetDecodeSize(
            width = targetW,
            height = targetH,
            inSampleSize = sample
        )
    }
}

/**
 * Pure JVM strategy ordering Referer candidates to avoid anti-hotlink HTTP 401/403 responses
 * (especially on domestic image CDNs such as qhimgs1.com that reject self-origin Referer headers).
 */
object ImageRefererStrategy {

    fun buildCandidates(
        url: String,
        preferredReferer: String?,
        fallbackReferer: String? = null,
        preferNoRefererFirst: Boolean = false
    ): List<String?> {
        val origin = ImageUrlSanitizer.originOf(url)
        val rawOrder: List<String?> = if (preferNoRefererFirst) {
            listOf(
                null,
                fallbackReferer?.trim()?.takeIf { it.isNotEmpty() },
                preferredReferer?.trim()?.takeIf { it.isNotEmpty() },
                origin
            )
        } else {
            listOf(
                preferredReferer?.trim()?.takeIf { it.isNotEmpty() },
                null,
                fallbackReferer?.trim()?.takeIf { it.isNotEmpty() },
                origin
            )
        }
        val deduped = ArrayList<String?>(rawOrder.size)
        var addedNull = false
        for (item in rawOrder) {
            if (item == null) {
                if (!addedNull) {
                    deduped += null
                    addedNull = true
                }
            } else if (item !in deduped) {
                deduped += item
            }
        }
        return deduped
    }
}

enum class InlineMediaType {
    IMAGE,
    AUDIO,
    VIDEO
}

/**
 * Pure JVM classifier routing unified `![alt](src)` Markdown references to image, audio, or video
 * components, plus animated header sniffing (GIF / animated WebP) and media clock formatting.
 */
object MediaSourceClassifier {

    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "m4a", "wav", "aac", "ogg", "flac", "opus", "amr"
    )

    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mov", "mkv", "webm", "3gp", "m4v"
    )

    fun classify(source: String): InlineMediaType {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return InlineMediaType.IMAGE
        val withoutFragment = trimmed.substringBefore('#')
        val withoutQuery = withoutFragment.substringBefore('?')
        val lastSegment = withoutQuery.replace('\\', '/').substringAfterLast('/')
        val ext = lastSegment.substringAfterLast('.', "").lowercase()
        return when (ext) {
            in AUDIO_EXTENSIONS -> InlineMediaType.AUDIO
            in VIDEO_EXTENSIONS -> InlineMediaType.VIDEO
            else -> InlineMediaType.IMAGE
        }
    }

    fun isAnimatedImageBytes(bytes: ByteArray): Boolean {
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) {
            return true
        }
        if (bytes.size >= 16 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            // Check VP8X animation flag (bit 1 = 0x02 at offset 20)
            if (bytes.size >= 21 &&
                bytes[12] == 'V'.code.toByte() &&
                bytes[13] == 'P'.code.toByte() &&
                bytes[14] == '8'.code.toByte() &&
                bytes[15] == 'X'.code.toByte() &&
                (bytes[20].toInt() and 0x02) != 0
            ) {
                return true
            }
            // Fallback scan for ANIM chunk FourCC in the leading bytes
            val limit = (bytes.size - 4).coerceAtMost(256)
            for (i in 12..limit) {
                if (bytes[i] == 'A'.code.toByte() &&
                    bytes[i + 1] == 'N'.code.toByte() &&
                    bytes[i + 2] == 'I'.code.toByte() &&
                    bytes[i + 3] == 'M'.code.toByte()
                ) {
                    return true
                }
            }
        }
        return false
    }

    fun formatMediaClock(ms: Long): String {
        val totalSec = (ms / 1_000L).coerceAtLeast(0L)
        val hours = totalSec / 3_600L
        val mins = (totalSec % 3_600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, mins, secs)
        } else {
            "%02d:%02d".format(mins, secs)
        }
    }

    data class LinkPlatformInfo(
        val label: String,
        val isVideoPlatform: Boolean
    )

    fun detectPlatform(url: String): LinkPlatformInfo {
        val rawHost = runCatching { java.net.URI(url.trim()).host?.lowercase().orEmpty() }.getOrDefault("")
        val host = rawHost.removePrefix("www.").removePrefix("m.")
        return when {
            host == "bilibili.com" || host.endsWith(".bilibili.com") || host == "b23.tv" ->
                LinkPlatformInfo("B 站", true)
            host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be" ->
                LinkPlatformInfo("YouTube", true)
            host == "douyin.com" || host.endsWith(".douyin.com") || host == "iesdouyin.com" ->
                LinkPlatformInfo("抖音", true)
            host == "y.qq.com" || host.endsWith(".y.qq.com") ->
                LinkPlatformInfo("QQ 音乐", true)
            host == "v.qq.com" ->
                LinkPlatformInfo("腾讯视频", true)
            host == "iqiyi.com" || host.endsWith(".iqiyi.com") ->
                LinkPlatformInfo("爱奇艺", true)
            host == "youku.com" || host.endsWith(".youku.com") ->
                LinkPlatformInfo("优酷", true)
            host == "ixigua.com" || host.endsWith(".ixigua.com") ->
                LinkPlatformInfo("西瓜视频", true)
            host == "kuaishou.com" || host.endsWith(".kuaishou.com") ->
                LinkPlatformInfo("快手", true)
            host == "music.163.com" ->
                LinkPlatformInfo("网易云音乐", true)
            host == "xiaohongshu.com" || host.endsWith(".xiaohongshu.com") || host == "xhslink.com" ->
                LinkPlatformInfo("小红书", false)
            else -> LinkPlatformInfo(host.ifBlank { "网页" }, false)
        }
    }

    private val BILI_VIDEO_PATH_REGEX = Regex("/video/(?:BV[0-9A-Za-z]+|av\\d+)", RegexOption.IGNORE_CASE)
    private val YT_QUERY_V_REGEX = Regex("(?:^|&)v=([A-Za-z0-9_-]{6,})")
    private val YT_SHORTS_REGEX = Regex("^/shorts/([A-Za-z0-9_-]{6,})")
    private val YT_SHORT_HOST_REGEX = Regex("^/([A-Za-z0-9_-]{6,})")
    private val DOUYIN_VIDEO_REGEX = Regex("/video/\\d{6,}")
    private val IQIYI_VIDEO_REGEX = Regex("/v_[a-z0-9]+", RegexOption.IGNORE_CASE)
    private val IXIGUA_VIDEO_REGEX = Regex("/\\d{10,}")

    private val META_IMG_KEY_FIRST_REGEX = Regex(
        """<meta\b[^>]*\b(?:property|name|itemprop)\s*=\s*["'](og:image|twitter:image|image)["'][^>]*\bcontent\s*=\s*["']([^"']+)["']""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val META_IMG_CONTENT_FIRST_REGEX = Regex(
        """<meta\b[^>]*\bcontent\s*=\s*["']([^"']+)["'][^>]*\b(?:property|name|itemprop)\s*=\s*["'](og:image|twitter:image|image)["']""",
        setOf(RegexOption.IGNORE_CASE)
    )

    fun isRichVideoDetailUrl(url: String): Boolean {
        if (!ImageUrlSanitizer.isSafeHttpUrl(url)) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return false
        val path = uri.rawPath.orEmpty()
        val pathLower = path.lowercase()
        val query = uri.rawQuery.orEmpty()
        return when {
            host == "bilibili.com" || host.endsWith(".bilibili.com") ->
                BILI_VIDEO_PATH_REGEX.containsMatchIn(path)
            host == "b23.tv" ->
                path.trim('/').length >= 4
            host == "youtube.com" || host.endsWith(".youtube.com") ->
                (pathLower == "/watch" && YT_QUERY_V_REGEX.containsMatchIn(query)) ||
                    YT_SHORTS_REGEX.containsMatchIn(path)
            host == "youtu.be" ->
                YT_SHORT_HOST_REGEX.containsMatchIn(path)
            host == "douyin.com" || host.endsWith(".douyin.com") || host == "iesdouyin.com" ->
                DOUYIN_VIDEO_REGEX.containsMatchIn(path)
            host == "v.douyin.com" ->
                path.trim('/').length >= 4
            host == "y.qq.com" || host.endsWith(".y.qq.com") ->
                pathLower.contains("/mv/") && pathLower.trimEnd('/').substringAfterLast('/').length >= 3
            host == "v.qq.com" ->
                pathLower.contains("/x/cover/") || pathLower.contains("/x/page/")
            host == "iqiyi.com" || host.endsWith(".iqiyi.com") ->
                IQIYI_VIDEO_REGEX.containsMatchIn(path)
            host == "youku.com" || host.endsWith(".youku.com") ->
                pathLower.contains("/v_show/")
            host == "ixigua.com" || host.endsWith(".ixigua.com") ->
                IXIGUA_VIDEO_REGEX.containsMatchIn(path)
            host == "kuaishou.com" || host.endsWith(".kuaishou.com") ->
                pathLower.contains("/short-video/")
            else -> false
        }
    }

    fun extractYouTubeVideoId(url: String): String? {
        if (!ImageUrlSanitizer.isSafeHttpUrl(url)) return null
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery.orEmpty()
        return when {
            host == "youtu.be" -> YT_SHORT_HOST_REGEX.find(path)?.groupValues?.get(1)
            host == "youtube.com" || host.endsWith(".youtube.com") ->
                YT_QUERY_V_REGEX.find(query)?.groupValues?.get(1)
                    ?: YT_SHORTS_REGEX.find(path)?.groupValues?.get(1)
            else -> null
        }
    }

    fun extractMetaCoverUrl(html: String): String? {
        if (html.isBlank()) return null
        val priority = mapOf("og:image" to 0, "twitter:image" to 1, "image" to 2)
        val candidates = mutableListOf<Pair<Int, String>>()

        META_IMG_KEY_FIRST_REGEX.findAll(html).forEach { m ->
            val key = m.groupValues[1].lowercase()
            val rawUrl = m.groupValues[2]
            candidates += (priority[key] ?: 3) to rawUrl
        }
        META_IMG_CONTENT_FIRST_REGEX.findAll(html).forEach { m ->
            val rawUrl = m.groupValues[1]
            val key = m.groupValues[2].lowercase()
            candidates += (priority[key] ?: 3) to rawUrl
        }

        for ((_, raw) in candidates.sortedBy { it.first }) {
            val decoded = ImageUrlSanitizer.decodeHtmlEntities(raw).trim()
            val normalized = when {
                decoded.startsWith("//") -> "https:$decoded"
                decoded.startsWith("http://") -> "https://" + decoded.removePrefix("http://")
                else -> decoded
            }
            if (ImageUrlSanitizer.isSafeRemoteImageUrl(normalized)) {
                return normalized
            }
        }
        return null
    }
}
