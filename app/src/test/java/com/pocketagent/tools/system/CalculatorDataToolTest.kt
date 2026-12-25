package com.pocketagent.tools.system

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test

class CalculatorDataToolTest {

    @Test
    fun eval_dateMath_andCsvStats_returnExactResults() = runTest {
        val tool = CalculatorDataTool()

        val mathRes = tool.execute(buildJsonObject {
            put("action", "eval")
            put("expression", "sum(12.5, 37.5, 50) * 1.06 + sqrt(16)")
        })
        assertTrue(mathRes.success)
        assertTrue(mathRes.content.contains("= 110"))

        val dateRes = tool.execute(buildJsonObject {
            put("action", "date_math")
            put("op", "diff_days")
            put("date", "2026-12-25")
            put("date2", "2027-01-01")
        })
        assertTrue(dateRes.success)
        assertTrue(dateRes.content.contains("相差 7 天"))

        val csv = """
            类别,金额,备注
            餐饮,45.5,"午餐,加班"
            交通,20,地铁
            餐饮,54.5,晚餐
        """.trimIndent()
        val csvRes = tool.execute(buildJsonObject {
            put("action", "csv_stats")
            put("csvText", csv)
            put("valueColumn", "金额")
            put("groupBy", "类别")
        })
        assertTrue(csvRes.success)
        assertTrue(csvRes.content.contains("sum=120"))
        assertTrue(csvRes.content.contains("avg=40"))
        assertTrue(csvRes.content.contains("餐饮：count=2, sum=100"))
    }
}
