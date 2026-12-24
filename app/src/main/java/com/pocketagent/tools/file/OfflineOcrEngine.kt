package com.pocketagent.tools.file

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Bundled offline Chinese OCR powered by Google ML Kit (`text-recognition-chinese`).
 * Runs fully on-device without Google Play Services or API token consumption.
 */
class OfflineOcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    suspend fun recognizeFile(file: File, maxLongEdge: Int = 2048): Result<String> =
        withContext(Dispatchers.Default) {
            if (!file.exists() || !file.isFile) {
                return@withContext Result.failure(IllegalArgumentException("图片不存在：${file.absolutePath}"))
            }
            val bitmap = decodeSafely(file, maxLongEdge)
                ?: return@withContext Result.failure(IllegalStateException("无法解码图片：${file.name}"))

            suspendCancellableCoroutine { cont ->
                val inputImage = InputImage.fromBitmap(bitmap, 0)
                recognizer.process(inputImage)
                    .addOnSuccessListener { result ->
                        val text = result.text?.trim().orEmpty()
                        if (cont.isActive) cont.resume(Result.success(text))
                    }
                    .addOnFailureListener { err ->
                        if (cont.isActive) cont.resume(Result.failure(err))
                    }
                    .addOnCanceledListener {
                        if (cont.isActive) cont.cancel()
                    }
                    .addOnCompleteListener {
                        if (!bitmap.isRecycled) {
                            bitmap.recycle()
                        }
                    }
            }
        }

    private fun decodeSafely(file: File, maxLongEdge: Int): Bitmap? {
        return runCatching {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

            var sampleSize = 1
            val longest = max(boundsOpts.outWidth, boundsOpts.outHeight)
            while (longest / sampleSize > maxLongEdge * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
            val currentMax = max(decoded.width, decoded.height)
            if (currentMax <= maxLongEdge) return decoded

            val scale = maxLongEdge.toFloat() / currentMax
            val scaled = Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== decoded) decoded.recycle()
            scaled
        }.getOrNull()
    }
}
