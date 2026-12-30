package com.pocketagent.core.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.max

data class VideoPreviewInfo(
    val thumbnail: Bitmap?,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val resolvedFile: File?,
    val errorMessage: String? = null
)

interface VideoMetadataLoader {
    suspend fun loadPreview(source: String): VideoPreviewInfo
    suspend fun saveVideoToGallery(source: String, suggestedName: String? = null): Result<String>
    fun evictMemoryCache()
}

private const val MAX_VIDEO_THUMB_CACHE_BYTES = 20L * 1024L * 1024L
private const val MAX_VIDEO_THUMB_DIM = 720

/**
 * Lightweight video cover-frame and duration extractor using [MediaMetadataRetriever].
 * Keeps chat LazyColumn completely free of player instances; remote video links do not
 * auto-download full video payloads while scrolling.
 */
class DefaultVideoMetadataLoader(
    private val appContext: Context
) : VideoMetadataLoader {

    private val thumbCacheDir: File = File(appContext.cacheDir, "media_videos").apply { mkdirs() }

    private val memoryCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    override suspend fun loadPreview(source: String): VideoPreviewInfo = withContext(Dispatchers.IO) {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) {
            return@withContext VideoPreviewInfo(null, 0L, 0, 0, null, "视频地址为空")
        }
        if (ImageUrlSanitizer.isSafeRemoteImageUrl(trimmed)) {
            // Avoid downloading remote video streams just to paint a thumbnail in chat history
            return@withContext VideoPreviewInfo(null, 0L, 0, 0, null, null)
        }
        if (!ImageUrlSanitizer.isSafeLocalImageSource(trimmed)) {
            return@withContext VideoPreviewInfo(null, 0L, 0, 0, null, "安全拦截：不允许访问该视频路径")
        }

        val isContentUri = trimmed.lowercase().startsWith("content://")
        val resolvedFile = if (isContentUri) null else resolveSafeLocalFile(trimmed)
        if (!isContentUri && resolvedFile == null) {
            return@withContext VideoPreviewInfo(null, 0L, 0, 0, null, "本地视频文件不存在")
        }

        val cacheKey = if (resolvedFile != null) {
            "${resolvedFile.absolutePath}#${resolvedFile.lastModified()}#${resolvedFile.length()}"
        } else {
            trimmed
        }
        val thumbFile = File(thumbCacheDir, sha256Hex(cacheKey) + ".jpg")
        val cachedBmp = memoryCache.get(cacheKey)?.takeIf { !it.isRecycled }
            ?: thumbFile.takeIf { it.exists() && it.length() > 0L }?.let { file ->
                runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                    ?.also { memoryCache.put(cacheKey, it) }
            }

        var durationMs = 0L
        var width = 0
        var height = 0
        var finalThumb = cachedBmp

        val retriever = MediaMetadataRetriever()
        try {
            if (isContentUri) {
                retriever.setDataSource(appContext, Uri.parse(trimmed))
            } else {
                retriever.setDataSource(resolvedFile!!.absolutePath)
            }
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) {
                val tmp = width
                width = height
                height = tmp
            }

            if (finalThumb == null) {
                val rawFrame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(-1L)
                if (rawFrame != null) {
                    val scaled = scaleDownFrame(rawFrame, MAX_VIDEO_THUMB_DIM)
                    if (scaled !== rawFrame) rawFrame.recycle()
                    memoryCache.put(cacheKey, scaled)
                    saveThumbToDisk(thumbFile, scaled)
                    finalThumb = scaled
                }
            }
            VideoPreviewInfo(finalThumb, durationMs, width, height, resolvedFile, null)
        } catch (t: Throwable) {
            VideoPreviewInfo(finalThumb, durationMs, width, height, resolvedFile, t.message ?: "无法读取视频信息")
        } finally {
            runCatching { retriever.release() }
        }
    }

    override suspend fun saveVideoToGallery(source: String, suggestedName: String?): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmed = source.trim()
                if (!ImageUrlSanitizer.isSafeLocalImageSource(trimmed)) {
                    throw SecurityException("仅支持将本机视频保存到系统相册")
                }
                val isContentUri = trimmed.lowercase().startsWith("content://")
                val srcFile = if (isContentUri) null else {
                    resolveSafeLocalFile(trimmed) ?: throw IOException("本地视频不存在")
                }
                val ext = (srcFile?.extension ?: trimmed.substringBefore('?').substringAfterLast('.', ""))
                    .lowercase()
                    .takeIf { it in setOf("mp4", "mov", "mkv", "webm", "3gp", "m4v") }
                    ?: "mp4"
                val mimeType = when (ext) {
                    "mov" -> "video/quicktime"
                    "mkv" -> "video/x-matroska"
                    "webm" -> "video/webm"
                    "3gp" -> "video/3gpp"
                    else -> "video/mp4"
                }
                val stem = suggestedName.orEmpty()
                    .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
                    .trim('_')
                    .take(36)
                    .ifEmpty { "pocket_video" }
                val displayName = "${stem}_${System.currentTimeMillis()}.$ext"

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                        put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/PocketAgent")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    val resolver = appContext.contentResolver
                    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IOException("无法创建相册视频条目")
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            if (isContentUri) {
                                resolver.openInputStream(Uri.parse(trimmed))?.use { it.copyTo(out) }
                                    ?: throw IOException("无法读取源视频")
                            } else {
                                srcFile!!.inputStream().use { it.copyTo(out) }
                            }
                        } ?: throw IOException("无法写入相册视频")
                        values.clear()
                        values.put(MediaStore.Video.Media.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                    "Movies/PocketAgent/$displayName"
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                        "PocketAgent"
                    ).apply { mkdirs() }
                    val dest = File(dir, displayName)
                    if (isContentUri) {
                        appContext.contentResolver.openInputStream(Uri.parse(trimmed))?.use { input ->
                            dest.outputStream().use { out -> input.copyTo(out) }
                        } ?: throw IOException("无法读取源视频")
                    } else {
                        srcFile!!.copyTo(dest, overwrite = true)
                    }
                    MediaScannerConnection.scanFile(
                        appContext,
                        arrayOf(dest.absolutePath),
                        arrayOf(mimeType),
                        null
                    )
                    dest.absolutePath
                }
            }
        }

    override fun evictMemoryCache() {
        memoryCache.evictAll()
    }

    private fun scaleDownFrame(bitmap: Bitmap, maxDim: Int): Bitmap {
        val maxSide = max(bitmap.width, bitmap.height)
        if (maxSide <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val targetW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private fun saveThumbToDisk(target: File, bitmap: Bitmap) {
        runCatching {
            thumbCacheDir.mkdirs()
            val tmp = File(thumbCacheDir, "${target.name}.tmp")
            tmp.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
            if (target.exists() && !tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            } else if (!target.exists()) {
                tmp.renameTo(target)
            }
            val files = thumbCacheDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_VIDEO_THUMB_CACHE_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= MAX_VIDEO_THUMB_CACHE_BYTES * 0.8) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        }
    }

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
            val decoded = runCatching {
                URLDecoder.decode(primaryPath, StandardCharsets.UTF_8.name())
            }.getOrNull()
            if (!decoded.isNullOrBlank() && ImageUrlSanitizer.isSafeLocalImageSource(decoded)) {
                val decodedFile = File(decoded)
                if (decodedFile.exists() && decodedFile.isFile && decodedFile.length() > 0L) {
                    return decodedFile
                }
            }
        }
        return null
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
