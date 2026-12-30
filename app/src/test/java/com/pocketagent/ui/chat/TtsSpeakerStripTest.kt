package com.pocketagent.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TtsSpeakerStripTest {

    @Test
    fun stripMarkdownForSpeech_removesImagesIncludingBalancedParens() {
        val cleaned = TtsSpeaker.stripMarkdownForSpeech(
            "夜鹭如下：![夜鹭成鸟](https://upload.wikimedia.org/Night_Heron_(adult).jpg) 更多细节见 [百科](https://example.com)"
        )
        assertFalse(cleaned.contains("!"))
        assertFalse(cleaned.contains("https://"))
        assertFalse(cleaned.contains(".jpg"))
        assertEquals("夜鹭如下： 更多细节见 百科", cleaned)
    }

    @Test
    fun stripMarkdownForSpeech_keepsLinkedMediaCardTitleWithoutUrls() {
        val cleaned = TtsSpeaker.stripMarkdownForSpeech(
            "推荐观看：[![上海citywalk攻略](https://i0.hdslb.com/bfs/a.jpg)](https://www.bilibili.com/video/BV1xx/)"
        )
        assertFalse(cleaned.contains("https://"))
        assertFalse(cleaned.contains("!"))
        assertEquals("推荐观看：上海citywalk攻略", cleaned)
    }
}
