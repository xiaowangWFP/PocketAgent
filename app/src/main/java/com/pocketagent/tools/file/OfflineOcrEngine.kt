package com.pocketagent.tools.file

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.abs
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
            recognizeBitmap(bitmap)
        }

    suspend fun recognizeJpegBase64(base64Jpeg: String): Result<String> =
        withContext(Dispatchers.Default) {
            val bitmap = runCatching {
                val bytes = Base64.decode(base64Jpeg, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull() ?: return@withContext Result.failure(IllegalStateException("无法解码内存图片数据"))
            recognizeBitmap(bitmap)
        }

    private suspend fun recognizeBitmap(bitmap: Bitmap): Result<String> =
        suspendCancellableCoroutine { cont ->
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { result ->
                    val text = formatTextResult(result)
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

    private fun formatTextResult(result: Text): String {
        val lineBoxes = result.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val rect = line.boundingBox ?: return@mapNotNull null
                val txt = line.text.trim()
                if (txt.isEmpty()) return@mapNotNull null
                OcrLineBox(txt, rect.left, rect.top, rect.bottom)
            }
        }
        return formatLinesInReadingOrder(lineBoxes, result.text.orEmpty())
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

    data class OcrLineBox(
        val text: String,
        val left: Int,
        val top: Int,
        val bottom: Int
    )

    companion object {
        internal fun formatLinesInReadingOrder(lines: List<OcrLineBox>, fallbackText: String): String {
            val clean = lines.filter { it.text.isNotBlank() && it.bottom > it.top }
            if (clean.isEmpty()) return fallbackText.trim()
            val sortedByTop = clean.sortedWith(compareBy<OcrLineBox> { it.top }.thenBy { it.left })
            val rows = mutableListOf<MutableList<OcrLineBox>>()
            for (line in sortedByTop) {
                val centerY = (line.top + line.bottom) / 2
                val targetRow = rows.lastOrNull { row ->
                    val ref = row.first()
                    val rowTop = row.minOf { it.top }
                    val rowBottom = row.maxOf { it.bottom }
                    val rowCenterY = (rowTop + rowBottom) / 2
                    val threshold = max(line.bottom - line.top, ref.bottom - ref.top) * 0.6f
                    abs(centerY - rowCenterY) <= threshold
                }
                if (targetRow != null) {
                    targetRow += line
                } else {
                    rows += mutableListOf(line)
                }
            }
            return rows.joinToString("\n") { row ->
                row.sortedBy { it.left }.joinToString("  ") { it.text.trim() }
            }.trim().ifEmpty { fallbackText.trim() }
        }
    }
}
