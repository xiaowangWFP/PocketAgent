package com.pocketagent.tools.system

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanToolTest {

    @Test
    fun managePlan_returnsProgressSummaryAndPlanJsonMeta() = runTest {
        val tool = PlanTool()
        val res = tool.execute(buildJsonObject {
            put("goal", "整理报销发票")
            put(
                "steps",
                buildJsonArray {
                    add(buildJsonObject { put("id", "1"); put("title", "搜索下载目录"); put("status", "done") })
                    add(buildJsonObject { put("id", "2"); put("title", "OCR 识别金额"); put("status", "in_progress") })
                    add(buildJsonObject { put("id", "3"); put("title", "生成汇总表格"); put("status", "pending") })
                }
            )
        })
        assertTrue(res.success)
        assertTrue(res.content.contains("1/3 完成"))
        val metaJson = res.uiMetadata["taskPlanJson"].orEmpty()
        assertTrue(metaJson.contains("整理报销发票"))
        assertTrue(metaJson.contains("in_progress"))
    }
}
