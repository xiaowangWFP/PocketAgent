package com.pocketagent.core.agent

import com.pocketagent.data.db.UserMemoryEntity
import com.pocketagent.tools.system.MemoryStore
import com.pocketagent.tools.system.SaveMemoryTool
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryRetrieverTest {

    @Test
    fun selectRelevant_limitsToMaxCountAndRanksMatchingTopicFirst() {
        val memories = (1..20).map { i ->
            UserMemoryEntity(
                id = "m$i",
                category = "fact",
                content = if (i == 3) "用户的车牌号是京A88888，喜欢停在地下二层" else "无关事实记录编号_$i",
                updatedAt = i.toLong()
            )
        }
        val selected = MemoryRetriever.selectRelevant(memories, "我停车的车牌是多少", maxCount = 8)
        assertEquals(8, selected.size)
        assertTrue(selected.any { it.id == "m3" })
    }

    @Test
    fun saveMemoryTool_mergesNearDuplicatesAndSupportsSearch() = runTest {
        val rows = mutableListOf<UserMemoryEntity>()
        val store = object : MemoryStore {
            override suspend fun getAll(): List<UserMemoryEntity> = rows.toList()
            override suspend fun upsert(entity: UserMemoryEntity) {
                rows.removeAll { it.id == entity.id }
                rows += entity
            }
            override suspend fun deleteById(id: String) {
                rows.removeAll { it.id == id }
            }
        }
        val tool = SaveMemoryTool(store)
        tool.execute(buildJsonObject {
            put("action", "SAVE")
            put("category", "folder_rule")
            put("content", "所有电子发票统一保存到 Documents/发票 目录")
        })
        tool.execute(buildJsonObject {
            put("action", "SAVE")
            put("category", "folder_rule")
            put("content", "所有电子发票统一保存到 Documents/发票 目录。")
        })
        assertEquals(1, rows.size)

        assertEquals(RiskLevel.READ_ONLY, tool.evaluateRiskLevel(buildJsonObject { put("action", "SEARCH") }))
        val searchRes = tool.execute(buildJsonObject {
            put("action", "SEARCH")
            put("content", "电子发票")
        })
        assertTrue(searchRes.success)
        assertTrue(searchRes.content.contains("Documents/发票"))
    }
}
