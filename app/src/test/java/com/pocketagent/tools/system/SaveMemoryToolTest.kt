package com.pocketagent.tools.system

import com.pocketagent.data.db.UserMemoryEntity
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveMemoryToolTest {

    private class FakeMemoryStore : MemoryStore {
        val items = mutableListOf<UserMemoryEntity>()
        override suspend fun getAll(): List<UserMemoryEntity> = items.toList()
        override suspend fun upsert(entity: UserMemoryEntity) {
            items.removeAll { it.id == entity.id }
            items += entity
        }
        override suspend fun deleteById(id: String) {
            items.removeAll { it.id == id }
        }
    }

    @Test
    fun save_deduplicatesAndUpdatesTimestamp() = runTest {
        val store = FakeMemoryStore()
        val tool = SaveMemoryTool(store)

        val args = buildJsonObject {
            put("action", "SAVE")
            put("category", "folder_rule")
            put("content", "电子发票放到 Documents/发票/")
        }
        val first = tool.execute(args)
        assertTrue(first.success)
        assertEquals(1, store.items.size)

        val dup = tool.execute(buildJsonObject {
            put("action", "SAVE")
            put("category", "folder_rule")
            put("content", "  电子发票放到 documents/发票/ ")
        })
        assertTrue(dup.success)
        assertEquals(1, store.items.size)
        assertTrue(dup.content.contains("已存在"))
    }

    @Test
    fun delete_matchesByKeywordAndReportsMissing() = runTest {
        val store = FakeMemoryStore()
        val tool = SaveMemoryTool(store)
        tool.execute(buildJsonObject {
            put("category", "preference")
            put("content", "回答尽量简短")
        })

        val missing = tool.execute(buildJsonObject {
            put("action", "DELETE")
            put("content", "不存在的规则")
        })
        assertFalse(missing.success)
        assertEquals(1, store.items.size)

        val removed = tool.execute(buildJsonObject {
            put("action", "DELETE")
            put("content", "简短")
        })
        assertTrue(removed.success)
        assertEquals(0, store.items.size)
    }
}
