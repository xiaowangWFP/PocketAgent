package com.pocketagent.tools.system

import com.pocketagent.core.agent.RiskLevel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppControlToolTest {

    private class FakeDelegate : AppControlDelegate {
        var lastSwitched: String? = null
        var lastBatch: String? = null
        var lastDownloadRepo: String? = null
        var lastDownloadFile: String? = null
        var lastDeletedModel: String? = null
        var lastUpdatedModelId: String? = null

        override suspend fun getStatusJson(): String = """{"activeProfile":{"name":"DeepSeek"}}"""
        override suspend fun switchModel(target: String): Result<String> {
            lastSwitched = target
            return Result.success("switched:$target")
        }
        override suspend fun listRemoteModels(targetProfile: String?): Result<String> =
            Result.success("""{"models":["deepseek-chat","deepseek-reasoner"]}""")
        override suspend fun updateModelId(modelId: String, targetProfile: String?): Result<String> {
            lastUpdatedModelId = modelId
            return Result.success("updated:$modelId")
        }
        override suspend fun testModelConnection(targetProfile: String?): Result<String> =
            Result.success("conn_ok")
        override suspend fun searchLocalModels(query: String, source: String?): Result<String> =
            Result.success("""{"repos":[{"repoId":"litert-community/Qwen3-0.6B"}]}""")
        override suspend fun listLocalModelFiles(repoId: String, source: String?): Result<String> =
            Result.success("""{"files":[{"fileName":"Qwen3-0.6B.litertlm"}]}""")
        override suspend fun downloadLocalModel(
            url: String?,
            repoId: String?,
            fileName: String?,
            source: String?
        ): Result<String> {
            lastDownloadRepo = repoId
            lastDownloadFile = fileName
            return Result.success("queued:$repoId/$fileName")
        }
        override fun cancelLocalDownload(): String = "download_cancelled"
        override suspend fun deleteLocalModel(target: String): Result<String> {
            lastDeletedModel = target
            return Result.success("deleted:$target")
        }
        override fun releaseLocalModel(): String = "released"
        override fun triggerOcrScan(): String = "scan_started"
        override suspend fun revertFileBatch(batchId: String?): Result<String> {
            lastBatch = batchId ?: "LATEST"
            return Result.success("reverted:$lastBatch")
        }
        override suspend fun setBackgroundOcr(enabled: Boolean): String = "ocr:$enabled"
        override suspend fun clearOcrCache(): String = "cache_cleared"
    }

    @Test
    fun evaluateRiskLevel_enforcesAsymmetricSecurityTiers() {
        val tool = AppControlTool(FakeDelegate())

        listOf(
            "get_status",
            "search_local_models",
            "list_local_model_files",
            "list_remote_models"
        ).forEach { act ->
            assertEquals(act, RiskLevel.READ_ONLY, tool.evaluateRiskLevel(buildJsonObject { put("action", act) }))
        }

        listOf(
            "switch_model",
            "update_model_id",
            "test_model_connection",
            "download_local_model",
            "cancel_local_download",
            "release_local_model",
            "trigger_ocr_scan",
            "revert_file_batch",
            "set_background_ocr"
        ).forEach { act ->
            assertEquals(act, RiskLevel.SAFE_WRITE, tool.evaluateRiskLevel(buildJsonObject { put("action", act) }))
        }

        listOf(
            "delete_local_model",
            "clear_ocr_cache"
        ).forEach { act ->
            assertEquals(act, RiskLevel.CONFIRM_REQUIRED, tool.evaluateRiskLevel(buildJsonObject { put("action", act) }))
        }
    }

    @Test
    fun selfPermissionActions_areRemovedAndHardBlocked() = runTest {
        val tool = AppControlTool(FakeDelegate())
        AppControlTool.FORBIDDEN_SELF_PERMISSION_ACTIONS.forEach { forbidden ->
            assertFalse("Must not expose $forbidden", forbidden in AppControlTool.ALL_ACTIONS)
            val res = tool.execute(buildJsonObject {
                put("action", forbidden)
                put("enabled", true)
                put("maxSteps", 80)
                put("path", "/storage/emulated/0/Documents/secret")
                put("packageName", "com.eg.android.AlipayGphone")
                put("useDefault", false)
                put("customPrompt", "override")
            })
            assertFalse("Expected $forbidden to fail", res.success)
            assertTrue("Expected security block message for $forbidden", res.content.contains("安全拦截"))
        }
    }

    @Test
    fun execute_dispatchesCoreAndModelMarketActions() = runTest {
        val delegate = FakeDelegate()
        val tool = AppControlTool(delegate)

        assertTrue(tool.execute(buildJsonObject { put("action", "get_status") }).content.contains("DeepSeek"))
        assertTrue(tool.execute(buildJsonObject { put("action", "search_local_models"); put("query", "Qwen") }).content.contains("Qwen3-0.6B"))
        assertTrue(tool.execute(buildJsonObject { put("action", "list_local_model_files"); put("repoId", "litert-community/Qwen3-0.6B") }).content.contains(".litertlm"))

        val dl = tool.execute(buildJsonObject {
            put("action", "download_local_model")
            put("repoId", "litert-community/Qwen3-0.6B")
            put("fileName", "Qwen3-0.6B.litertlm")
            put("source", "modelscope")
        })
        assertTrue(dl.success)
        assertEquals("litert-community/Qwen3-0.6B", delegate.lastDownloadRepo)
        assertEquals("Qwen3-0.6B.litertlm", delegate.lastDownloadFile)

        assertTrue(tool.execute(buildJsonObject { put("action", "cancel_local_download") }).success)

        val del = tool.execute(buildJsonObject { put("action", "delete_local_model"); put("target", "Qwen3-0.6B.litertlm") })
        assertTrue(del.success)
        assertEquals("Qwen3-0.6B.litertlm", delegate.lastDeletedModel)

        assertTrue(tool.execute(buildJsonObject { put("action", "list_remote_models") }).content.contains("deepseek-chat"))
        assertTrue(tool.execute(buildJsonObject { put("action", "update_model_id"); put("modelId", "deepseek-reasoner") }).success)
        assertEquals("deepseek-reasoner", delegate.lastUpdatedModelId)
        assertTrue(tool.execute(buildJsonObject { put("action", "test_model_connection") }).content.contains("conn_ok"))

        assertTrue(tool.execute(buildJsonObject { put("action", "switch_model"); put("target", "Qwen3") }).success)
        assertEquals("Qwen3", delegate.lastSwitched)

        assertTrue(tool.execute(buildJsonObject { put("action", "revert_file_batch") }).success)
        assertEquals("LATEST", delegate.lastBatch)
        assertTrue(tool.execute(buildJsonObject { put("action", "set_background_ocr"); put("enabled", false) }).success)
        assertFalse(tool.execute(buildJsonObject { put("action", "set_background_ocr") }).success)

        assertFalse(tool.execute(buildJsonObject { put("action", "list_local_model_files") }).success)
        assertFalse(tool.execute(buildJsonObject { put("action", "update_model_id") }).success)
        assertFalse(tool.execute(buildJsonObject { put("action", "delete_local_model") }).success)
    }
}
