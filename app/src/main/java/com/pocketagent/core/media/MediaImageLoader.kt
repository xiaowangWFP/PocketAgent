package com.pocketagent.core.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.max

sealed interface MediaImageLoadResult {
    data class Success(
        val bitmap: Bitmap,
        val resolvedSource: String,
        val cachedFile: File? = null,
        val isAnimated: Boolean = false
    ) : MediaImageLoadResult

    data class Failure(val message: String) : MediaImageLoadResult
}

interface MediaImageLoader {
    suspend fun load(
        source: String,
        maxDimensionPx: Int = 1_440,
        pixelScale: Float = 1.0f
    ): MediaImageLoadResult
    suspend fun saveToGallery(source: String, suggestedName: String? = null): Result<String>
    fun evictMemoryCache()
}

private const val LOADER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

private const val MAX_DISK_FILE_BYTES = 15L * 1024L * 1024L
private const val MAX_DISK_CACHE_BYTES = 50L * 1024L * 1024L

/**
 * Reusable two-tier (memory LRU + disk) image loader with Referer/fallback handling,
 * in-flight request deduplication, safe local/content URI decoding, and MediaStore saving.
 * Never recycles Bitmaps placed into the memory cache.
 */
class DefaultMediaImageLoader(
    private val appContext: Context,
    httpClient: OkHttpClient,
    private val hintStore: ImageLoadHintStore? = null
) : MediaImageLoader {

    private val downloadClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val diskCacheDir: File = File(appContext.cacheDir, "media_images").apply { mkdirs() }

    private val memoryCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        computeMemoryCacheBytes()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<MediaImageLoadResult>>()
    private val animatedFlags = ConcurrentHashMap<String, Boolean>()

    override suspend fun load(
        source: String,
        maxDimensionPx: Int,
        pixelScale: Float
    ): MediaImageLoadResult {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return MediaImageLoadResult.Failure("图片地址为空")
        val safeMax = maxDimensionPx.coerceIn(256, 2_560)
        val safeScale = pixelScale.coerceIn(0.25f, 1.0f)
        val memKey = "$trimmed#$safeMax#${(safeScale * 100).toInt()}"

        memoryCache.get(memKey)?.let { cached ->
            if (!cached.isRecycled) {
                val diskFile = if (ImageUrlSanitizer.isSafeRemoteImageUrl(trimmed)) {
                    cacheFileFor(trimmed).takeIf { it.exists() && it.length() > 0L }
                } else {
                    resolveSafeLocalFile(trimmed)
                }
                val isAnim = animatedFlags[trimmed]
                    ?: diskFile?.let(::sniffAnimatedFile)
                    ?: false
                return MediaImageLoadResult.Success(cached, trimmed, diskFile, isAnim)
            }
        }

        val deferred = CompletableDeferred<MediaImageLoadResult>()
        val existing = inFlight.putIfAbsent(memKey, deferred)
        if (existing != null) {
            return existing.await()
        }

        return try {
            val result = withContext(Dispatchers.IO) {
                when {
                    ImageUrlSanitizer.isSafeRemoteImageUrl(trimmed) -> loadRemote(trimmed, safeMax, safeScale)
                    ImageUrlSanitizer.isSafeLocalImageSource(trimmed) -> loadLocal(trimmed, safeMax, safeScale)
                    ImageUrlSanitizer.isLocalImageSource(trimmed) -> MediaImageLoadResult.Failure("安全拦截：不允许访问该本地图片路径")
                    else -> MediaImageLoadResult.Failure("不支持的图片地址：$trimmed")
                }
            }
            if (result is MediaImageLoadResult.Success && !result.bitmap.isRecycled) {
                memoryCache.put(memKey, result.bitmap)
                animatedFlags[trimmed] = result.isAnimated
            }
            deferred.complete(result)
            result
        } catch (t: Throwable) {
            val fail = MediaImageLoadResult.Failure(t.message ?: "图片加载失败")
            deferred.complete(fail)
            fail
        } finally {
            inFlight.remove(memKey)
        }
    }

    override suspend fun saveToGallery(source: String, suggestedName: String?): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmed = source.trim()
                if (trimmed.isEmpty()) throw IllegalArgumentException("图片地址为空")
                val (bytes, mimeType, ext) = resolveImageBytesForSave(trimmed)
                val baseName = sanitizeFileStem(suggestedName)
                val displayName = "${baseName}_${System.currentTimeMillis()}.$ext"

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                        put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PocketAgent")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val resolver = appContext.contentResolver
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IOException("无法创建相册条目")
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            out.write(bytes)
                        } ?: throw IOException("无法写入相册文件")
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                    "Pictures/PocketAgent/$displayName"
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                        "PocketAgent"
                    ).apply { mkdirs() }
                    val outFile = File(dir, displayName)
                    outFile.writeBytes(bytes)
                    MediaScannerConnection.scanFile(
                        appContext,
                        arrayOf(outFile.absolutePath),
                        arrayOf(mimeType),
                        null
                    )
                    outFile.absolutePath
                }
            }
        }

    override fun evictMemoryCache() {
        memoryCache.evictAll()
        animatedFlags.clear()
    }

    private fun loadRemote(primaryUrl: String, maxDimensionPx: Int, pixelScale: Float): MediaImageLoadResult {
        val cacheFile = cacheFileFor(primaryUrl)
        if (cacheFile.exists() && cacheFile.isFile && cacheFile.length() > 0L) {
            val decoded = decodeSampledFile(cacheFile, maxDimensionPx, pixelScale)
            if (decoded != null) {
                return MediaImageLoadResult.Success(
                    bitmap = decoded,
                    resolvedSource = primaryUrl,
                    cachedFile = cacheFile,
                    isAnimated = sniffAnimatedFile(cacheFile)
                )
            } else {
                cacheFile.delete()
            }
        }

        val hint = hintStore?.get(primaryUrl)
        val primaryReferers = ImageRefererStrategy.buildCandidates(
            url = primaryUrl,
            preferredReferer = hint?.referer,
            fallbackReferer = hint?.fallbackReferer,
            preferNoRefererFirst = false
        )
        val primaryAttempt = fetchAndDecode(
            url = primaryUrl,
            refererCandidates = primaryReferers,
            maxDimensionPx = maxDimensionPx,
            pixelScale = pixelScale
        )
        if (primaryAttempt is FetchOutcome.Ok) {
            writeDiskCache(cacheFile, primaryAttempt.bytes)
            return MediaImageLoadResult.Success(
                bitmap = primaryAttempt.bitmap,
                resolvedSource = primaryUrl,
                cachedFile = cacheFile.takeIf { it.exists() },
                isAnimated = MediaSourceClassifier.isAnimatedImageBytes(primaryAttempt.bytes)
            )
        }

        val fallbackUrl = hint?.fallbackUrl
            ?.takeIf { it != primaryUrl && ImageUrlSanitizer.isSafeRemoteImageUrl(it) }
        if (fallbackUrl != null) {
            val fallbackReferers = ImageRefererStrategy.buildCandidates(
                url = fallbackUrl,
                preferredReferer = hint.referer,
                fallbackReferer = hint.fallbackReferer,
                preferNoRefererFirst = true
            )
            val fallbackAttempt = fetchAndDecode(
                url = fallbackUrl,
                refererCandidates = fallbackReferers,
                maxDimensionPx = maxDimensionPx,
                pixelScale = pixelScale
            )
            if (fallbackAttempt is FetchOutcome.Ok) {
                // Store under primaryUrl key so subsequent opens (and 100% lightbox) hit disk cache directly
                writeDiskCache(cacheFile, fallbackAttempt.bytes)
                return MediaImageLoadResult.Success(
                    bitmap = fallbackAttempt.bitmap,
                    resolvedSource = fallbackUrl,
                    cachedFile = cacheFile.takeIf { it.exists() },
                    isAnimated = MediaSourceClassifier.isAnimatedImageBytes(fallbackAttempt.bytes)
                )
            }
        }

        val reason = (primaryAttempt as? FetchOutcome.Err)?.message ?: "网络图片加载失败"
        return MediaImageLoadResult.Failure(reason)
    }

    private sealed interface FetchOutcome {
        data class Ok(val bytes: ByteArray, val bitmap: Bitmap) : FetchOutcome
        data class Err(val message: String) : FetchOutcome
    }

    private fun fetchAndDecode(
        url: String,
        refererCandidates: List<String?>,
        maxDimensionPx: Int,
        pixelScale: Float
    ): FetchOutcome {
        val bytes = executeImageRequestWithReferers(url, refererCandidates)
            .getOrElse { err ->
                return FetchOutcome.Err(err.message ?: "图片下载失败")
            }
        val decoded = decodeSampledBytes(bytes, maxDimensionPx, pixelScale)
            ?: return FetchOutcome.Err("无法解码图片数据")
        return FetchOutcome.Ok(bytes, decoded)
    }

    private fun executeImageRequestWithReferers(
        url: String,
        refererCandidates: List<String?>
    ): Result<ByteArray> {
        val candidates = if (refererCandidates.isEmpty()) listOf(null) else refererCandidates
        var lastError: Throwable? = null
        for (referer in candidates) {
            val res = executeImageRequest(url, referer)
            if (res.isSuccess) return res
            val err = res.exceptionOrNull()
            lastError = err
            if (err !is ForbiddenHttpException) {
                return Result.failure(err ?: IOException("图片下载失败"))
            }
        }
        return Result.failure(lastError ?: IOException("图片访问被拒绝（HTTP 403）"))
    }

    private class ForbiddenHttpException(message: String) : IOException(message)

    private fun executeImageRequest(url: String, referer: String?): Result<ByteArray> = runCatching {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", LOADER_USER_AGENT)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        if (!referer.isNullOrBlank()) {
            reqBuilder.header("Referer", referer)
        }
        downloadClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw ForbiddenHttpException("图片服务器拒绝访问（HTTP ${resp.code}）")
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val contentType = resp.header("Content-Type")?.lowercase().orEmpty()
            if (contentType.startsWith("text/html") || contentType.startsWith("application/json")) {
                throw IOException("返回了非图片内容（$contentType）")
            }
            val body = resp.body ?: throw IOException("响应体为空")
            val contentLength = body.contentLength()
            if (contentLength > MAX_DISK_FILE_BYTES) {
                throw IOException("图片体积超过限制（>${MAX_DISK_FILE_BYTES / (1024 * 1024)}MB）")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_DISK_FILE_BYTES) {
                        throw IOException("图片体积超过限制（>${MAX_DISK_FILE_BYTES / (1024 * 1024)}MB）")
                    }
                    out.write(buf, 0, read)
                }
            }
            val result = out.toByteArray()
            if (result.isEmpty()) throw IOException("图片内容为空")
            result
        }
    }

    private fun loadLocal(source: String, maxDimensionPx: Int, pixelScale: Float): MediaImageLoadResult {
        if (!ImageUrlSanitizer.isSafeLocalImageSource(source)) {
            return MediaImageLoadResult.Failure("安全拦截：不允许访问该本地图片路径")
        }
        val lower = source.lowercase()
        return when {
            lower.startsWith("content://") -> {
                val uri = Uri.parse(source)
                val bytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                    readBoundedStream(input, MAX_DISK_FILE_BYTES)
                } ?: return MediaImageLoadResult.Failure("无法读取本地图片 URI")
                val decoded = decodeSampledBytes(bytes, maxDimensionPx, pixelScale)
                    ?: return MediaImageLoadResult.Failure("无法解码本地图片")
                MediaImageLoadResult.Success(
                    bitmap = decoded,
                    resolvedSource = source,
                    cachedFile = null,
                    isAnimated = MediaSourceClassifier.isAnimatedImageBytes(bytes)
                )
            }
            else -> {
                val file = resolveSafeLocalFile(source)
                    ?: return MediaImageLoadResult.Failure("本地图片不存在或路径受限")
                val decoded = decodeSampledFile(file, maxDimensionPx, pixelScale)
                    ?: return MediaImageLoadResult.Failure("无法解码本地图片")
                MediaImageLoadResult.Success(
                    bitmap = decoded,
                    resolvedSource = file.absolutePath,
                    cachedFile = file,
                    isAnimated = sniffAnimatedFile(file)
                )
            }
        }
    }

    private fun sniffAnimatedFile(file: File): Boolean = runCatching {
        val header = ByteArray(256)
        val count = file.inputStream().use { it.read(header) }
        if (count <= 0) false
        else MediaSourceClassifier.isAnimatedImageBytes(if (count == header.size) header else header.copyOf(count))
    }.getOrDefault(false)

    private fun resolveSafeLocalFile(source: String): File? {
        val externalRoot = runCatching {
            Environment.getExternalStorageDirectory().absolutePath
        }.getOrDefault("/storage/emulated/0")
        val primaryPath = ImageUrlSanitizer.normalizeLocalFilePath(source, externalRoot) ?: return null
        val primaryFile = File(primaryPath)
        if (primaryFile.exists() && primaryFile.isFile && primaryFile.length() > 0L) {
            return primaryFile
        }
        if (primaryPath.contains('%')) {
            val decodedPath = runCatching {
                URLDecoder.decode(primaryPath, StandardCharsets.UTF_8.name())
            }.getOrNull()
            if (!decodedPath.isNullOrBlank() && ImageUrlSanitizer.isSafeLocalImageSource(decodedPath)) {
                val decodedFile = File(decodedPath)
                if (decodedFile.exists() && decodedFile.isFile && decodedFile.length() > 0L) {
                    return decodedFile
                }
            }
        }
        return null
    }

    private fun resolveImageBytesForSave(source: String): Triple<ByteArray, String, String> {
        val bytes: ByteArray = when {
            ImageUrlSanitizer.isSafeRemoteImageUrl(source) -> {
                val cached = cacheFileFor(source)
                if (cached.exists() && cached.isFile && cached.length() > 0L) {
                    cached.readBytes()
                } else {
                    val hint = hintStore?.get(source)
                    val primaryReferers = ImageRefererStrategy.buildCandidates(
                        url = source,
                        preferredReferer = hint?.referer,
                        fallbackReferer = hint?.fallbackReferer,
                        preferNoRefererFirst = false
                    )
                    val primary = executeImageRequestWithReferers(source, primaryReferers)
                    primary.getOrElse {
                        val fb = hint?.fallbackUrl
                            ?.takeIf { it != source && ImageUrlSanitizer.isSafeRemoteImageUrl(it) }
                            ?: throw it
                        val fallbackReferers = ImageRefererStrategy.buildCandidates(
                            url = fb,
                            preferredReferer = hint.referer,
                            fallbackReferer = hint.fallbackReferer,
                            preferNoRefererFirst = true
                        )
                        executeImageRequestWithReferers(fb, fallbackReferers).getOrThrow()
                    }.also { writeDiskCache(cached, it) }
                }
            }
            source.lowercase().startsWith("content://") -> {
                if (!ImageUrlSanitizer.isSafeLocalImageSource(source)) {
                    throw SecurityException("安全拦截：不允许访问该本地图片路径")
                }
                val uri = Uri.parse(source)
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    readBoundedStream(input, MAX_DISK_FILE_BYTES)
                } ?: throw IOException("无法读取本地图片")
            }
            else -> {
                if (!ImageUrlSanitizer.isSafeLocalImageSource(source)) {
                    throw SecurityException("安全拦截：不允许访问该本地图片路径")
                }
                val file = resolveSafeLocalFile(source) ?: throw IOException("本地图片不存在")
                file.readBytes()
            }
        }
        val (mime, ext) = detectImageFormat(bytes)
        return Triple(bytes, mime, ext)
    }

    private fun decodeSampledFile(
        file: File,
        maxDimensionPx: Int,
        pixelScale: Float
    ): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val degrees = readExifRotationDegrees(file)
        val swapped = degrees == 90f || degrees == 270f
        val orientedSrcW = if (swapped) rawH else rawW
        val orientedSrcH = if (swapped) rawW else rawH
        val target = ImageDecodeSizing.computeTargetSize(
            srcWidth = orientedSrcW,
            srcHeight = orientedSrcH,
            pixelScale = pixelScale,
            maxDimensionPx = maxDimensionPx
        )

        val opts = BitmapFactory.Options().apply {
            inSampleSize = target.inSampleSize
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val rotated = rotateBitmapIfNeeded(decoded, degrees)
        if (rotated !== decoded) decoded.recycle()
        scaleToExactTarget(rotated, target.width, target.height)
    }.getOrNull()

    private fun decodeSampledBytes(
        bytes: ByteArray,
        maxDimensionPx: Int,
        pixelScale: Float
    ): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        val target = ImageDecodeSizing.computeTargetSize(
            srcWidth = srcW,
            srcHeight = srcH,
            pixelScale = pixelScale,
            maxDimensionPx = maxDimensionPx
        )
        val opts = BitmapFactory.Options().apply {
            inSampleSize = target.inSampleSize
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        scaleToExactTarget(decoded, target.width, target.height)
    }.getOrNull()

    private fun scaleToExactTarget(bitmap: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (bitmap.width <= targetW && bitmap.height <= targetH) return bitmap
        val safeW = targetW.coerceAtLeast(1).coerceAtMost(bitmap.width)
        val safeH = targetH.coerceAtLeast(1).coerceAtMost(bitmap.height)
        if (safeW == bitmap.width && safeH == bitmap.height) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, safeW, safeH, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private fun readExifRotationDegrees(file: File): Float = runCatching {
        val exif = ExifInterface(file.absolutePath)
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    }.getOrDefault(0f)

    private fun rotateBitmapIfNeeded(bitmap: Bitmap, degrees: Float): Bitmap =
        if (degrees == 0f) bitmap else runCatching {
            val matrix = Matrix().apply { postRotate(degrees) }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)

    private fun cacheFileFor(url: String): File = File(diskCacheDir, sha256Hex(url))

    private fun writeDiskCache(target: File, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size > MAX_DISK_FILE_BYTES) return
        runCatching {
            diskCacheDir.mkdirs()
            val tmp = File(diskCacheDir, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (target.exists() && !tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            } else if (!target.exists()) {
                tmp.renameTo(target)
            }
            trimDiskCacheIfNeeded()
        }
    }

    private fun trimDiskCacheIfNeeded() {
        val files = diskCacheDir.listFiles()
            ?.filter { it.isFile && it.name != "hints.json" && !it.name.endsWith(".tmp") }
            ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK_CACHE_BYTES) return
        val sorted = files.sortedBy { it.lastModified() }
        for (file in sorted) {
            if (total <= MAX_DISK_CACHE_BYTES * 0.8) break
            val len = file.length()
            if (file.delete()) total -= len
        }
    }

    private fun readBoundedStream(input: java.io.InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) throw IOException("图片体积超过限制")
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun detectImageFormat(bytes: ByteArray): Pair<String, String> {
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) return "image/png" to "png"
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()
        ) return "image/gif" to "gif"
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) return "image/webp" to "webp"
        return "image/jpeg" to "jpg"
    }

    private fun sanitizeFileStem(raw: String?): String {
        val cleaned = raw.orEmpty()
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .trim('_')
            .take(36)
        return cleaned.ifEmpty { "pocket_img" }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun computeMemoryCacheBytes(): Int {
        val maxMem = Runtime.getRuntime().maxMemory().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val eighth = maxMem / 8
        return eighth.coerceIn(4 * 1024 * 1024, 24 * 1024 * 1024)
    }
}
