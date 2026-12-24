package com.pocketagent.core.undo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UndoManagerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class InMemoryUndoStore : UndoLogStore {
        private val batches = mutableMapOf<String, List<UndoLogEntry>>()
        private val reverted = mutableSetOf<String>()

        override suspend fun saveBatch(batchId: String, entries: List<UndoLogEntry>, createdAt: Long) {
            batches[batchId] = entries
        }

        override suspend fun getBatch(batchId: String): List<UndoLogEntry> = batches[batchId].orEmpty()

        override suspend fun isBatchReverted(batchId: String): Boolean = batchId in reverted

        override suspend fun markBatchReverted(batchId: String) {
            reverted += batchId
        }
    }

    @Test
    fun revertBatch_restoresTrashRenameMoveMkdirAndHandlesConflict() = runTest {
        val trashRoot = temp.newFolder(".trash")
        val docs = temp.newFolder("Documents")
        val store = InMemoryUndoStore()
        val manager = UndoManager(trashRoot, store)

        val fileTrash = File(docs, "code.png").apply { writeText("verify-1234") }
        val fileRename = File(docs, "raw.txt").apply { writeText("invoice-data") }
        val newFolder = File(docs, "Archive").apply { mkdir() }
        val movedTarget = File(newFolder, "invoice_2026.txt")

        // Perform operations
        val trashedFile = manager.moveToTrash(fileTrash, "b1", "op1")
        manager.moveFileSafely(fileRename, movedTarget)
        assertFalse(fileTrash.exists())
        assertTrue(trashedFile.exists())
        assertTrue(movedTarget.exists())

        // Create a conflicting file at fileTrash's original path before undo
        fileTrash.writeText("new-content")

        manager.recordBatch(
            "b1",
            listOf(
                UndoLogEntry("MKDIR", newFolder.absolutePath, newFolder.absolutePath),
                UndoLogEntry("TRASH", fileTrash.absolutePath, trashedFile.absolutePath),
                UndoLogEntry("MOVE", fileRename.absolutePath, movedTarget.absolutePath)
            )
        )

        val result = manager.revertBatch("b1")
        assertTrue(result.allSucceeded)
        assertEquals(3, result.restoredCount)

        // Move reverted back cleanly
        assertTrue(fileRename.exists())
        assertEquals("invoice-data", fileRename.readText())
        // Empty created folder removed
        assertFalse(newFolder.exists())
        // Conflict preserved original + restored with _restored suffix
        assertEquals("new-content", fileTrash.readText())
        val restoredConflict = File(docs, "code_restored.png")
        assertTrue(restoredConflict.exists())
        assertEquals("verify-1234", restoredConflict.readText())
    }

    @Test
    fun cleanupExpiredTrash_deletesOnlyOlderThanMaxAge() = runTest {
        val trashRoot = temp.newFolder(".trash_cleanup")
        val manager = UndoManager(trashRoot, InMemoryUndoStore())
        val now = 1_000_000_000_000L

        val oldBatch = File(trashRoot, "old_batch").apply {
            mkdirs()
            File(this, "a.jpg").writeText("old")
            setLastModified(now - UndoManager.SEVEN_DAYS_MS - 60_000L)
        }
        val freshBatch = File(trashRoot, "fresh_batch").apply {
            mkdirs()
            File(this, "b.jpg").writeText("fresh")
            setLastModified(now - 60_000L)
        }

        val removed = manager.cleanupExpiredTrash(maxAgeMs = UndoManager.SEVEN_DAYS_MS, nowMs = now)
        assertEquals(1, removed)
        assertFalse(oldBatch.exists())
        assertTrue(freshBatch.exists())
    }
}
