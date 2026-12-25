package com.pocketagent.tools.system

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/**
 * Pure JVM zero-dependency calculator, ISO date arithmetic, and CSV aggregation tool
 * so the Agent never relies on mental arithmetic for invoices, dates, or tables.
 */
class CalculatorDataTool(
    private val validator: PathSecurityValidator? = null
) : AgentTool {

    override val name = "calculate_data"
    override val description =
        "精确计算与数据处理工具（零心算误差）：" +
            "eval（数学表达式，支持 + - * / % ^ () 与 sqrt/abs/round/floor/ceil/min/max/pow/sum/avg/ln/log10）、" +
            "date_math（ISO 日期差值/加减天数或月份/星期几）、" +
            "csv_stats（读取本地 CSV 文件或 csvText 做精确求和/均值/最值/分组统计）。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("enum", buildJsonArray {
                    listOf("eval", "date_math", "csv_stats").forEach { add(JsonPrimitive(it)) }
                })
            }
            putJsonObject("expression") {
                put("type", "string")
                put("description", "action=eval 时的表达式，如 sum(12.5, 38.9, 100) * 1.06")
            }
            putJsonObject("op") {
                put("type", "string")
                put("enum", buildJsonArray {
                    listOf("diff_days", "add_days", "add_months", "weekday").forEach { add(JsonPrimitive(it)) }
                })
                put("description", "action=date_math 时的日期操作")
            }
            putJsonObject("date") {
                put("type", "string")
                put("description", "ISO 日期（如 2026-12-25）")
            }
            putJsonObject("date2") {
                put("type", "string")
                put("description", "diff_days 时的第二个日期")
            }
            putJsonObject("amount") {
                put("type", "integer")
                put("description", "add_days / add_months 的增减数量（支持负数）")
            }
            putJsonObject("path") {
                put("type", "string")
                put("description", "csv_stats 的本地 CSV 文件路径")
            }
            putJsonObject("csvText") {
                put("type", "string")
                put("description", "csv_stats 的内联 CSV 文本")
            }
            putJsonObject("valueColumn") {
                put("type", "string")
                put("description", "可选：要统计的数值列名（留空则自动统计所有数值列）")
            }
            putJsonObject("groupBy") {
                put("type", "string")
                put("description", "可选：按某列分组汇总（如 类别 / 部门）")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
        val raw = args["path"]?.jsonPrimitive?.contentOrNull?.trim()
        return if (action == "csv_stats" && !raw.isNullOrEmpty() && validator != null) {
            listOf(validator.expandShortcut(raw))
        } else emptyList()
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        return when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "eval" -> runEval(args)
            "date_math" -> runDateMath(args)
            "csv_stats" -> runCsvStats(args)
            else -> ToolResult(false, "不支持的 calculate_data action")
        }
    }

    private fun runEval(args: JsonObject): ToolResult {
        val expr = args["expression"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (expr.isEmpty()) return ToolResult(false, "缺少 expression 参数")
        return runCatching {
            val result = ExpressionEvaluator(expr).parse()
            if (result.isNaN() || result.isInfinite()) {
                ToolResult(false, "计算结果无效（NaN/Infinity）：$expr")
            } else {
                ToolResult(true, "$expr = ${formatNumber(result)}")
            }
        }.getOrElse { err ->
            ToolResult(false, "表达式解析失败：${err.message}")
        }
    }

    private fun runDateMath(args: JsonObject): ToolResult {
        val op = args["op"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim().orEmpty()
        val dateStr = args["date"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val d1 = runCatching { LocalDate.parse(dateStr) }.getOrNull()
            ?: return ToolResult(false, "无法解析日期 date：$dateStr（需 YYYY-MM-DD）")
        return when (op) {
            "diff_days" -> {
                val date2Str = args["date2"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val d2 = runCatching { LocalDate.parse(date2Str) }.getOrNull()
                    ?: return ToolResult(false, "无法解析日期 date2：$date2Str（需 YYYY-MM-DD）")
                val days = ChronoUnit.DAYS.between(d1, d2)
                ToolResult(true, "$d1 到 $d2 相差 $days 天")
            }
            "add_days" -> {
                val amount = args["amount"]?.jsonPrimitive?.intOrNull ?: 0
                val res = d1.plusDays(amount.toLong())
                ToolResult(true, "$d1 + ($amount 天) = $res（${weekdayZh(res)}）")
            }
            "add_months" -> {
                val amount = args["amount"]?.jsonPrimitive?.intOrNull ?: 0
                val res = d1.plusMonths(amount.toLong())
                ToolResult(true, "$d1 + ($amount 个月) = $res（${weekdayZh(res)}）")
            }
            "weekday" -> ToolResult(true, "$d1 是 ${weekdayZh(d1)}")
            else -> ToolResult(false, "不支持的日期操作 op：$op")
        }
    }

    private fun runCsvStats(args: JsonObject): ToolResult {
        val rawPath = args["path"]?.jsonPrimitive?.contentOrNull?.trim()
        val inlineCsv = args["csvText"]?.jsonPrimitive?.contentOrNull
        val csvContent = when {
            !inlineCsv.isNullOrBlank() -> inlineCsv
            !rawPath.isNullOrBlank() -> {
                val file = if (validator != null) {
                    validator.validateReadPath(rawPath).getOrElse {
                        return ToolResult(false, it.message ?: "路径校验失败")
                    }
                } else {
                    File(rawPath)
                }
                if (!file.exists() || !file.isFile) return ToolResult(false, "CSV 文件不存在：${file.absolutePath}")
                if (file.length() > 5L * 1024L * 1024L) return ToolResult(false, "CSV 文件超过 5MB 限制")
                file.readText(Charsets.UTF_8)
            }
            else -> return ToolResult(false, "请提供 path 或 csvText")
        }

        val rows = parseCsv(csvContent)
        if (rows.size < 2) return ToolResult(false, "CSV 至少需要表头和 1 行数据。")
        val header = rows.first()
        val dataRows = rows.drop(1).filter { r -> r.any { it.isNotBlank() } }
        if (dataRows.isEmpty()) return ToolResult(false, "CSV 没有有效数据行。")

        val valueColName = args["valueColumn"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val groupByName = args["groupBy"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        val targetCols = if (valueColName != null) {
            val idx = header.indexOfFirst { it.equals(valueColName, ignoreCase = true) }
            if (idx < 0) return ToolResult(false, "未找到列「$valueColName」，可选列：${header.joinToString(", ")}")
            listOf(idx)
        } else {
            header.indices.filter { colIdx ->
                dataRows.any { r -> parseDoubleOrNull(r.getOrNull(colIdx)) != null }
            }
        }
        if (targetCols.isEmpty()) {
            return ToolResult(false, "未检测到任何数值列。表头：${header.joinToString(", ")}")
        }

        val sb = StringBuilder()
        sb.appendLine("CSV 统计（共 ${dataRows.size} 行，列：${header.joinToString(" | ")}）：")
        for (colIdx in targetCols) {
            val nums = dataRows.mapNotNull { r -> parseDoubleOrNull(r.getOrNull(colIdx)) }
            if (nums.isEmpty()) continue
            val sum = nums.sum()
            val avg = sum / nums.size
            sb.appendLine(
                "- ${header[colIdx]}：count=${nums.size}, sum=${formatNumber(sum)}, avg=${formatNumber(avg)}, " +
                    "min=${formatNumber(nums.min())}, max=${formatNumber(nums.max())}"
            )
        }

        if (groupByName != null) {
            val gIdx = header.indexOfFirst { it.equals(groupByName, ignoreCase = true) }
            if (gIdx < 0) {
                sb.appendLine("（未找到分组列「$groupByName」）")
            } else {
                val primaryValIdx = targetCols.first()
                val groups = linkedMapOf<String, MutableList<Double>>()
                for (r in dataRows) {
                    val key = r.getOrNull(gIdx)?.trim().orEmpty().ifBlank { "(空)" }
                    val num = parseDoubleOrNull(r.getOrNull(primaryValIdx)) ?: continue
                    groups.getOrPut(key) { mutableListOf() } += num
                }
                sb.appendLine()
                sb.appendLine("按「${header[gIdx]}」分组汇总「${header[primaryValIdx]}」：")
                for ((k, vals) in groups.entries.sortedByDescending { it.value.sum() }.take(30)) {
                    sb.appendLine("- $k：count=${vals.size}, sum=${formatNumber(vals.sum())}, avg=${formatNumber(vals.average())}")
                }
            }
        }
        return ToolResult(true, sb.toString().trim())
    }

    private fun parseDoubleOrNull(raw: String?): Double? {
        val cleaned = raw?.trim()?.replace(",", "")?.removePrefix("¥")?.removePrefix("$") ?: return null
        if (cleaned.isEmpty()) return null
        return cleaned.toDoubleOrNull()
    }

    private fun weekdayZh(date: LocalDate): String = when (date.dayOfWeek.value) {
        1 -> "星期一"; 2 -> "星期二"; 3 -> "星期三"; 4 -> "星期四"; 5 -> "星期五"; 6 -> "星期六"; else -> "星期日"
    }

    private fun formatNumber(v: Double): String {
        val roundedLong = v.toLong()
        return if (v == roundedLong.toDouble() && abs(v) < 1e15) {
            roundedLong.toString()
        } else {
            String.format(Locale.US, "%.6f", v).trimEnd('0').trimEnd('.')
        }
    }

    internal fun parseCsv(raw: String): List<List<String>> {
        val text = raw.removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    currentRow += field.toString().trim()
                    field.clear()
                }
                (ch == '\n' || ch == '\r') && !inQuotes -> {
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    currentRow += field.toString().trim()
                    field.clear()
                    if (currentRow.any { it.isNotEmpty() }) rows += currentRow.toList()
                    currentRow.clear()
                }
                else -> field.append(ch)
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += field.toString().trim()
            if (currentRow.any { it.isNotEmpty() }) rows += currentRow.toList()
        }
        return rows
    }

    private class ExpressionEvaluator(private val input: String) {
        private var pos = 0

        fun parse(): Double {
            val v = parseExpr()
            skipWs()
            if (pos < input.length) error("意外字符 '${input[pos]}' (位置 $pos)")
            return v
        }

        private fun skipWs() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun eat(ch: Char): Boolean {
            skipWs()
            if (pos < input.length && input[pos] == ch) {
                pos++
                return true
            }
            return false
        }

        private fun parseExpr(): Double {
            var v = parseTerm()
            while (true) {
                v = when {
                    eat('+') -> v + parseTerm()
                    eat('-') -> v - parseTerm()
                    else -> return v
                }
            }
        }

        private fun parseTerm(): Double {
            var v = parsePower()
            while (true) {
                v = when {
                    eat('*') -> v * parsePower()
                    eat('/') -> v / parsePower()
                    eat('%') -> v % parsePower()
                    else -> return v
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            return if (eat('^')) base.pow(parsePower()) else base
        }

        private fun parseUnary(): Double = when {
            eat('+') -> parseUnary()
            eat('-') -> -parseUnary()
            else -> parsePrimary()
        }

        private fun parsePrimary(): Double {
            skipWs()
            if (eat('(')) {
                val v = parseExpr()
                if (!eat(')')) error("缺少右括号 ')'")
                return v
            }
            if (pos < input.length && (input[pos].isLetter() || input[pos] == '_')) {
                val start = pos
                while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == '_')) pos++
                val name = input.substring(start, pos).lowercase()
                if (name == "pi") return Math.PI
                if (name == "e") return Math.E
                if (!eat('(')) error("函数 $name 后缺少 '('")
                val args = mutableListOf<Double>()
                if (!eat(')')) {
                    do {
                        args += parseExpr()
                    } while (eat(','))
                    if (!eat(')')) error("函数 $name 缺少 ')'")
                }
                return applyFn(name, args)
            }
            val start = pos
            while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
            if (start == pos) error("无法解析位置 $pos 处的内容")
            return input.substring(start, pos).toDouble()
        }

        private fun applyFn(name: String, args: List<Double>): Double = when (name) {
            "sqrt" -> sqrt(args.firstOrNull() ?: error("sqrt 需要 1 个参数"))
            "abs" -> abs(args.firstOrNull() ?: error("abs 需要 1 个参数"))
            "round" -> {
                val v = args.firstOrNull() ?: error("round 需要至少 1 个参数")
                val digits = args.getOrNull(1)?.toInt() ?: 0
                val factor = 10.0.pow(digits)
                round(v * factor) / factor
            }
            "floor" -> floor(args.firstOrNull() ?: error("floor 需要 1 个参数"))
            "ceil" -> ceil(args.firstOrNull() ?: error("ceil 需要 1 个参数"))
            "ln" -> ln(args.firstOrNull() ?: error("ln 需要 1 个参数"))
            "log10" -> log10(args.firstOrNull() ?: error("log10 需要 1 个参数"))
            "pow" -> {
                if (args.size < 2) error("pow 需要 2 个参数")
                args[0].pow(args[1])
            }
            "min" -> args.minOrNull() ?: error("min 需要至少 1 个参数")
            "max" -> args.maxOrNull() ?: error("max 需要至少 1 个参数")
            "sum" -> args.sum()
            "avg" -> if (args.isEmpty()) error("avg 需要至少 1 个参数") else args.average()
            else -> error("不支持的函数：$name")
        }
    }
}
