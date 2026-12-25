package com.pocketagent.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/**
 * Pure Android helpers for persisting chat images, creating camera capture URIs,
 * generating thumbnails, and encoding resized JPEG Base64 payloads for Vision APIs.
 */
object ImageAttachmentHelper {

    const val MAX_IMAGES_PER_MESSAGE = 4
    private const val CHAT_IMAGES_DIR = "chat_images"

    fun chatImagesDir(context: Context): File =
        File(context.filesDir, CHAT_IMAGES_DIR).apply { mkdirs() }

    fun copyUriToPersistentImage(context: Context, uri: Uri): File? {
        return runCatching {
            val rawName = queryDisplayName(context, uri)
            val ext = rawName?.substringAfterLast('.', "")
                ?.lowercase()
                ?.takeIf { it in setOf("jpg", "jpeg", "png", "webp", "heic") }
                ?: "jpg"
            val dest = File(chatImagesDir(context), "img_${System.currentTimeMillis()}_${(100..999).random()}.$ext")
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            if (!dest.exists() || dest.length() == 0L) {
                dest.delete()
                return null
            }
            dest
        }.getOrNull()
    }

    fun createCameraCaptureTarget(context: Context): Pair<File, Uri>? {
        return runCatching {
            val file = File(chatImagesDir(context), "cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            file to uri
        }.getOrNull()
    }

    fun encodeFileToBase64Jpeg(
        file: File,
        maxDimension: Int = 1_280,
        quality: Int = 80
    ): String? {
        if (!file.exists() || !file.isFile || file.length() == 0L) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            var inSampleSize = 1
            while (max(srcW, srcH) / inSampleSize > maxDimension * 2) {
                inSampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

            val rotated = applyExifOrientation(file, decoded)
            val scaled = scaleDownIfNeeded(rotated, maxDimension)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 95), out)
            if (scaled !== rotated) scaled.recycle()
            if (rotated !== decoded) rotated.recycle()
            decoded.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    fun decodeThumbnailBitmap(path: String, reqSizePx: Int = 220): Bitmap? {
        val file = File(path)
        if (!file.exists() || !file.isFile || file.length() == 0L) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            var inSampleSize = 1
            while (max(srcW, srcH) / inSampleSize > reqSizePx * 2) {
                inSampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
            val decoded = BitmapFactory.decodeFile(path, decodeOpts) ?: return null
            val rotated = applyExifOrientation(file, decoded)
            if (rotated !== decoded) decoded.recycle()
            rotated
        }.getOrNull()
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val maxSide = max(bitmap.width, bitmap.height)
        if (maxSide <= maxDimension) return bitmap
        val ratio = maxDimension.toFloat() / maxSide.toFloat()
        val targetW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private fun applyExifOrientation(file: File, bitmap: Bitmap): Bitmap {
        return runCatching {
            val exif = ExifInterface(file.absolutePath)
            val orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
            val degrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (degrees == 0f) {
                bitmap
            } else {
                val matrix = Matrix().apply { postRotate(degrees) }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            }
        }.getOrDefault(bitmap)
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}
