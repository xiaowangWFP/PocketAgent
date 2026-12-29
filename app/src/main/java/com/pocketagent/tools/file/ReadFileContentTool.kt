package com.pocketagent.tools.file

import android.content.Context
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.data.db.FileIndexDao
import com.pocketagent.data.db.FileIndexMetaEntity
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class ReadFileContentTool(
    private val context: Context,
    private val validator: PathSecurityValidator,
    private val fileIndexDao: FileIndexDao
) : AgentTool {

    private val pdfBoxReady = AtomicBoolean(false)

    override val name = "read_file_content"
    override val description = "读取手机文件文本内容（自动支持 TXT/MD/CSV/JSON/LOG/XML、PDF、DOCX、XLSX、PPTX、ZIP/JAR/APK 列表或指定条目），支持 startOffset/maxChars 分页并自动缓存索引摘要。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("path", buildJsonObject {
                    put("type", "string")
                    put("description", "文件绝对路径")
                })
                put("zipEntry", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：读取 .zip/.jar/.apk 压缩包内的指定条目路径（留空则列出包内文件清单）")
                })
                put("startOffset", buildJsonObject {
                    put("type", "integer")
                    put("description", "起始字符偏移量，默认 0")
                })
                put("maxChars", buildJsonObject {
                    put("type", "integer")
                    put("description", "单次读取最大字符数，默认 4000，最大 12000")
                })
            }
        )
        put("required", kotlinx.serialization.json.buildJsonArray {
            add(kotlinx.serialization.json.JsonPrimitive("path"))
        })
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val raw = args["path"]?.jsonPrimitive?.contentOrNull ?: return emptyList()
        return listOf(validator.expandShortcut(raw))
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val rawPath = args["path"]?.jsonPrimitive?.contentOrNull
                ?: return@withContext ToolResult(false, "缺少参数 path")
            val startOffset = (args["startOffset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
            val maxChars = (args["maxChars"]?.jsonPrimitive?.intOrNull ?: 4_000).coerceIn(200, 12_000)

            val file = validator.validateReadPath(rawPath).getOrElse {
                return@withContext ToolResult(false, it.message ?: "路径校验失败")
            }
            if (!file.exists() || !file.isFile) {
                return@withContext ToolResult(false, "文件不存在：${file.absolutePath}")
            }

            val ext = file.extension.lowercase()
            val extraction = runCatching {
                when (ext) {
                    "pdf" -> readPdf(file, maxTotalChars = 120_000)
                    "docx" -> file.inputStream().use { OfficeXmlParser.extractDocxText(it, maxChars = 80_000) } to "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                    "xlsx" -> file.inputStream().use { OfficeXmlParser.extractXlsxText(it, maxChars = 80_000) } to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                    "pptx" -> file.inputStream().use { OfficeXmlParser.extractPptxText(it, maxChars = 80_000) } to "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                    "zip", "jar", "apk" -> {
                        val zipEntry = args["zipEntry"]?.jsonPrimitive?.contentOrNull?.trim()
                        if (!zipEntry.isNullOrEmpty()) {
                            val entryText = file.inputStream().use { OfficeXmlParser.extractZipEntryText(it, zipEntry, maxChars = 80_000) }
                                ?: return@withContext ToolResult(false, "压缩包中未找到条目或路径不安全：$zipEntry")
                            entryText to "application/zip"
                        } else {
                            val entries = file.inputStream().use { OfficeXmlParser.listZipEntries(it, maxEntries = 120) }
                            val label = ext.uppercase()
                            val listing = if (entries.isEmpty()) "（压缩包为空）" else "$label 内共 ${entries.size} 项（传入 zipEntry 可直接读取文本/Office 条目）：\n" + entries.joinToString("\n") { "- $it" }
                            listing to "application/zip"
                        }
                    }
                    "jpg", "jpeg", "png", "webp", "bmp", "heic" -> {
                        return@withContext ToolResult(false, "该文件是图片（.$ext），请改用 ocr_image 工具提取文字。")
                    }
                    else -> readTextFile(file, maxTotalChars = 120_000) to "text/plain"
                }
            }.getOrElse { err ->
                return@withContext ToolResult(false, "读取文件失败：${err.message ?: err::class.simpleName}")
            }

            val (fullText, mimeType) = extraction
            val totalChars = fullText.length
            val safeStart = startOffset.coerceAtMost(totalChars)
            val safeEnd = (safeStart + maxChars).coerceAtMost(totalChars)
            val chunk = fullText.substring(safeStart, safeEnd)
            val hasMore = safeEnd < totalChars

            // Cache summary in FTS5 index (best-effort)
            if (fullText.isNotBlank()) {
                runCatching {
                    fileIndexDao.upsert(
                        FileIndexMetaEntity(
                            path = file.absolutePath,
                            fileName = file.name,
                            mimeType = mimeType,
                            sizeBytes = file.length(),
                            lastModified = file.lastModified(),
                            extractedText = fullText.take(2_000),
                            indexedAt = System.currentTimeMillis()
                        )
                    )
                }
            }

            val payload = buildJsonObject {
                put("path", file.absolutePath)
                put("fileName", file.name)
                put("totalChars", totalChars)
                put("startOffset", safeStart)
                put("endOffset", safeEnd)
                put("hasMore", hasMore)
                put("content", chunk)
            }
            ToolResult(true, payload.toString())
        }

    private fun readTextFile(file: File, maxTotalChars: Int): String {
        val sb = StringBuilder()
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            val buf = CharArray(4096)
            while (sb.length < maxTotalChars) {
                val n = reader.read(buf, 0, minOf(buf.size, maxTotalChars - sb.length))
                if (n <= 0) break
                sb.append(buf, 0, n)
            }
        }
        return sb.toString()
    }

    private fun readPdf(file: File, maxTotalChars: Int): Pair<String, String> {
        if (pdfBoxReady.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
        PDDocument.load(file).use { doc ->
            val totalPages = doc.numberOfPages
            val stripper = PDFTextStripper()
            val sb = StringBuilder()
            val pageCap = minOf(totalPages, MAX_PDF_PAGES_PER_CALL)
            for (page in 1..pageCap) {
                if (sb.length >= maxTotalChars) break
                stripper.startPage = page
                stripper.endPage = page
                val pageText = stripper.getText(doc)
                sb.append("--- 第 ").append(page).append(" 页 ---\n")
                sb.append(pageText.trim()).append("\n\n")
            }
            if (totalPages > pageCap) {
                sb.append("\n[提示：PDF 共 $totalPages 页，为避免手机内存溢出，本次已解析前 $pageCap 页]")
            }
            return sb.toString().trim() to "application/pdf"
        }
    }

    companion object {
        private const val MAX_PDF_PAGES_PER_CALL = 30
    }
}
