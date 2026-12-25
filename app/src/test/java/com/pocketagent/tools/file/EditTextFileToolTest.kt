package com.pocketagent.tools.file

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.undo.UndoLogEntry
import com.pocketagent.core.undo.UndoLogStore
import com.pocketagent.core.undo.UndoManager
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EditTextFileToolTest {

    @Test
    fun appendAndReplace_createBackupAndRevertLosslessly() = runTest {
        val tempRoot = Files.createTempDirectory("pa_edit_test").toFile()
        try {
            val trashDir = File(tempRoot, ".trash")
            val batches = mutableMapOf<String, List<UndoLogEntry>>()
            val revertedSet = mutableSetOf<String>()
            val store = object : UndoLogStore {
                override suspend fun saveBatch(batchId: String, entries: List<UndoLogEntry>, createdAt: Long) {
                    batches[batchId] = entries
                }
                override suspend fun getBatch(batchId: String): List<UndoLogEntry> = batches[batchId].orEmpty()
                override suspend fun isBatchReverted(batchId: String): Boolean = batchId in revertedSet
                override suspend fun markBatchReverted(batchId: String) { revertedSet += batchId }
            }
            val undoManager = UndoManager(trashDir, store)
            val validator = PathSecurityValidator(tempRoot.absolutePath)
            val tool = EditTextFileTool(validator, undoManager)

            val note = File(tempRoot, "todo.md")
            note.writeText("- 买牛奶\n- 交电费", Charsets.UTF_8)

            assertEquals(RiskLevel.SAFE_WRITE, tool.evaluateRiskLevel(buildJsonObject { put("action", "append") }))
            assertEquals(RiskLevel.CONFIRM_REQUIRED, tool.evaluateRiskLevel(buildJsonObject { put("action", "replace") }))

            val appendRes = tool.execute(buildJsonObject {
                put("action", "append")
                put("path", note.absolutePath)
                put("content", "- 写周报")
            })
            assertTrue(appendRes.success)
            assertEquals("- 买牛奶\n- 交电费\n- 写周报", note.readText(Charsets.UTF_8))

            val batchId = appendRes.uiMetadata["undoBatchId"]!!
            val revertRes = undoManager.revertBatch(batchId)
            assertTrue(revertRes.allSucceeded)
            assertEquals("- 买牛奶\n- 交电费", note.readText(Charsets.UTF_8))

            val replaceRes = tool.execute(buildJsonObject {
                put("action", "replace")
                put("path", note.absolutePath)
                put("oldText", "交电费")
                put("newText", "交水电费")
            })
            assertTrue(replaceRes.success)
            assertTrue(note.readText(Charsets.UTF_8).contains("交水电费"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
