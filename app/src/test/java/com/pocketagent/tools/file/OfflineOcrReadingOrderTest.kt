package com.pocketagent.tools.file

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineOcrReadingOrderTest {

    @Test
    fun formatLinesInReadingOrder_groupsSameRowLeftToRightAcrossColumns() {
        val boxes = listOf(
            OfflineOcrEngine.OcrLineBox("左侧项 A", left = 40, top = 100, bottom = 140),
            OfflineOcrEngine.OcrLineBox("左侧项 B", left = 40, top = 220, bottom = 260),
            OfflineOcrEngine.OcrLineBox("右侧值 A", left = 800, top = 104, bottom = 142),
            OfflineOcrEngine.OcrLineBox("右侧值 B", left = 800, top = 224, bottom = 262)
        )
        val formatted = OfflineOcrEngine.formatLinesInReadingOrder(boxes, fallbackText = "fallback")
        assertEquals("左侧项 A  右侧值 A\n左侧项 B  右侧值 B", formatted)
    }

    @Test
    fun formatLinesInReadingOrder_fallsBackWhenBoxesAreEmpty() {
        assertEquals("raw text", OfflineOcrEngine.formatLinesInReadingOrder(emptyList(), fallbackText = "  raw text  "))
    }
}
