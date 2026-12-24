package com.pocketagent.core.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelCatalogTest {

    @Test
    fun parseModelScopeSearch_extractsReposAndDownloads() {
        val sample = """
            {
              "Code": 200,
              "Data": {
                "Model": {
                  "TotalCount": 2,
                  "Models": [
                    {"Path": "litert-community", "Name": "Qwen3-0.6B", "Downloads": 349},
                    {"Path": "litert-community", "Name": "gemma-4-E2B-it-litert-lm", "Downloads": 205}
                  ]
                }
              }
            }
        """.trimIndent()
        val repos = LocalModelCatalog.parseModelScopeSearch(sample)
        assertEquals(2, repos.size)
        assertEquals("litert-community/Qwen3-0.6B", repos[0].repoId)
        assertEquals(349L, repos[0].downloads)
        assertFalse(repos[0].gated)
        assertEquals(ModelHubSource.MODELSCOPE, repos[0].source)
    }

    @Test
    fun parseModelScopeFiles_filtersLitertlmAndBuildsDirectUrl() {
        val sample = """
            {
              "Code": 200,
              "Data": {
                "Files": [
                  {"Name": "README.md", "Path": "README.md", "Size": 1000},
                  {"Name": "model.tflite", "Path": "model.tflite", "Size": 500000},
                  {"Name": "Qwen2.5-1.5B-Instruct_multi-prefill-seq_f32_ekv4096.litertlm", "Path": "Qwen2.5-1.5B-Instruct_multi-prefill-seq_f32_ekv4096.litertlm", "Size": 6182436864},
                  {"Name": "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm", "Path": "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm", "Size": 1597922856}
                ]
              }
            }
        """.trimIndent()
        val files = LocalModelCatalog.parseModelScopeFiles("litert-community/Qwen2.5-1.5B-Instruct", sample)
        assertEquals(2, files.size)
        assertEquals(ModelFileTag.RECOMMENDED, files[0].tag)
        assertTrue(files[0].downloadUrl.startsWith("https://modelscope.cn/api/v1/models/litert-community/Qwen2.5-1.5B-Instruct/repo?Revision=master&FilePath="))
        assertEquals(ModelFileTag.TOO_LARGE, files[1].tag)
    }

    @Test
    fun parseHuggingFaceSearch_andBlobsFiles_filtersAndClassifies() {
        val searchJson = """
            [
              {"id": "litert-community/Gemma3-1B-IT", "downloads": 999, "gated": "auto"},
              {"id": "litert-community/Qwen3-0.6B", "downloads": 770, "gated": false}
            ]
        """.trimIndent()
        val repos = LocalModelCatalog.parseHuggingFaceSearch(searchJson)
        assertEquals(2, repos.size)
        assertTrue(repos[0].gated)
        assertFalse(repos[1].gated)

        val detailJson = """
            {
              "siblings": [
                {"rfilename": "README.md", "size": 120},
                {"rfilename": "Qwen3-0.6B.mediatek.mt6993.litertlm", "size": 1202913280},
                {"rfilename": "Qwen3-0.6B.litertlm", "size": 613722264},
                {"rfilename": "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm", "size": 343490560}
              ]
            }
        """.trimIndent()
        val files = LocalModelCatalog.parseHuggingFaceFiles("litert-community/Qwen3-0.6B", detailJson)
        assertEquals(3, files.size)
        assertEquals("Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm", files[0].fileName)
        assertEquals(ModelFileTag.RECOMMENDED, files[0].tag)
        assertEquals("Qwen3-0.6B.litertlm", files[1].fileName)
        assertEquals(ModelFileTag.RECOMMENDED, files[1].tag)
        assertEquals("Qwen3-0.6B.mediatek.mt6993.litertlm", files[2].fileName)
        assertEquals(ModelFileTag.CHIP_SPECIFIC, files[2].tag)
    }

    @Test
    fun classifyModelFile_sortsRecommendedBeforeChipSpecificAndTooLarge() {
        val raw = listOf(
            RemoteModelFile("big_f32_.litertlm", "big_f32_.litertlm", 5_000_000_000L, "u1", ModelFileTag.TOO_LARGE, "太大"),
            RemoteModelFile("sm8750.litertlm", "sm8750.litertlm", 800_000_000L, "u2", ModelFileTag.CHIP_SPECIFIC, "芯片"),
            RemoteModelFile("ok_q8.litertlm", "ok_q8.litertlm", 1_500_000_000L, "u3", ModelFileTag.RECOMMENDED, "推荐"),
            RemoteModelFile("ok_q4.litertlm", "ok_q4.litertlm", 350_000_000L, "u4", ModelFileTag.RECOMMENDED, "推荐")
        )
        val sorted = LocalModelCatalog.sortModelFiles(raw)
        assertEquals(listOf("ok_q4.litertlm", "ok_q8.litertlm", "sm8750.litertlm", "big_f32_.litertlm"), sorted.map { it.fileName })
    }
}
