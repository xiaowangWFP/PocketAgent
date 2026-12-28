package com.pocketagent.tools.file

import com.pocketagent.data.db.FileIndexMetaEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchFilesToolTest {

    private fun entry(path: String, name: String) = FileIndexMetaEntity(
        path = path,
        fileName = name,
        mimeType = "image/png",
        sizeBytes = 1024L,
        lastModified = 1000L,
        extractedText = "ocr text",
        indexedAt = 1000L
    )

    @Test
    fun filterAndPruneStaleIndexHits_dropsMissingFilesPrunesThemAndRespectsLimit() = runTest {
        val hits = listOf(
            entry("/storage/emulated/0/DCIM/Screenshots/deleted1.png", "deleted1.png"),
            entry("/storage/emulated/0/DCIM/Screenshots/exists1.png", "exists1.png"),
            entry("/storage/emulated/0/DCIM/Screenshots/deleted2.png", "deleted2.png"),
            entry("/storage/emulated/0/DCIM/Screenshots/exists2.png", "exists2.png"),
            entry("/storage/emulated/0/DCIM/Screenshots/exists3.png", "exists3.png")
        )
        val existing = setOf(
            "/storage/emulated/0/DCIM/Screenshots/exists1.png",
            "/storage/emulated/0/DCIM/Screenshots/exists2.png",
            "/storage/emulated/0/DCIM/Screenshots/exists3.png"
        )
        val pruned = mutableListOf<String>()

        val kept = SearchFilesTool.filterAndPruneStaleIndexHits(
            hits = hits,
            limit = 2,
            existsCheck = { it in existing },
            onPrune = { pruned += it }
        )

        assertEquals(
            listOf(
                "/storage/emulated/0/DCIM/Screenshots/exists1.png",
                "/storage/emulated/0/DCIM/Screenshots/exists2.png"
            ),
            kept.map { it.path }
        )
        assertEquals(
            listOf(
                "/storage/emulated/0/DCIM/Screenshots/deleted1.png",
                "/storage/emulated/0/DCIM/Screenshots/deleted2.png"
            ),
            pruned
        )
    }
}
