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
        var lastUseDefault: Boolean? = null
        var lastCustomPrompt: String? = null
        var lastMaxSteps: Int? = null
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
        override suspend fun addPrivacyDir(path: String): Result<String> = Result.success("add:$path")
        override suspend fun removePrivacyDir(path: String): Result<String> = Result.success("rm:$path")
        override suspend fun addProtectedApp(packageOrName: String): Result<String> = Result.success("addApp:$packageOrName")
        override suspend fun removeProtectedApp(packageOrName: String): Result<String> = Result.success("rmApp:$packageOrName")
        override suspend fun setPhoneUse(enabled: Boolean): String = "phoneUse:$enabled"
        override suspend fun setPrivacyOnlyLocal(enabled: Boolean): String = "privacy:$enabled"
        override suspend fun setAutoApproveSafeWrite(enabled: Boolean): String = "auto:$enabled"
        override suspend fun setBackgroundOcr(enabled: Boolean): String = "ocr:$enabled"
        override suspend fun setSystemPrompt(useDefault: Boolean?, customPrompt: String?): String {
            lastUseDefault = useDefault
            lastCustomPrompt = customPrompt
            return "prompt_updated"
        }
        override suspend fun setMaxAgentSteps(maxSteps: Int): Result<String> {
            if (maxSteps < 1) return Result.failure(IllegalArgumentException("invalid"))
            lastMaxSteps = maxSteps
            return Result.success("max_steps:$maxSteps")
        }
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
            "add_privacy_dir",
            "add_protected_app",
            "set_background_ocr"
        ).forEach { act ->
            assertEquals(act, RiskLevel.SAFE_WRITE, tool.evaluateRiskLevel(buildJsonObject { put("action", act) }))
        }

        assertEquals(
            RiskLevel.SAFE_WRITE,
            tool.evaluateRiskLevel(buildJsonObject { put("action", "set_privacy_only_local"); put("enabled", true) })
        )
        assertEquals(
            RiskLevel.CONFIRM_REQUIRED,
            tool.evaluateRiskLevel(buildJsonObject { put("action", "set_privacy_only_local"); put("enabled", false) })
        )
        assertEquals(
            RiskLevel.SAFE_WRITE,
            tool.evaluateRiskLevel(buildJsonObject { put("action", "set_auto_approve_safe_write"); put("enabled", false) })
        )
        assertEquals(
            RiskLevel.CONFIRM_REQUIRED,
            tool.evaluateRiskLevel(buildJsonObject { put("action", "set_auto_approve_safe_write"); put("enabled", true) })
        )
        assertEquals(
            RiskLevel.SAFE_WRITE,
            tool.evaluateRiskLevel(buildJsonObject { put("action", "set_max_steps"); put("maxSteps", 20) })
        )
        assertEquals(
            RiskLevel.SAFE_WRITE,
            tool.evaluateRiskLevel(buildJsonObject { put("action", "set_max_steps"); put("maxSteps", 30) })
        )
        assertEquals(
            RiskLevel.CONFIRM_REQUIRED,
            tool.evaluateRiskLevel(buildJsonObject { put("action", "set_max_steps"); put("maxSteps", 31) })
        )

        listOf(
            "delete_local_model",
            "remove_privacy_dir",
            "remove_protected_app",
            "set_phone_use",
            "set_system_prompt",
            "clear_ocr_cache"
        ).forEach { act ->
            assertEquals(act, RiskLevel.CONFIRM_REQUIRED, tool.evaluateRiskLevel(buildJsonObject { put("action", act) }))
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

        assertTrue(tool.execute(buildJsonObject {
            put("action", "set_system_prompt")
            put("useDefault", false)
            put("customPrompt", "简短回答")
        }).success)
        assertEquals(false, delegate.lastUseDefault)
        assertEquals("简短回答", delegate.lastCustomPrompt)

        assertTrue(tool.execute(buildJsonObject { put("action", "revert_file_batch") }).success)
        assertEquals("LATEST", delegate.lastBatch)

        assertFalse(tool.execute(buildJsonObject { put("action", "list_local_model_files") }).success)
        assertFalse(tool.execute(buildJsonObject { put("action", "update_model_id") }).success)
        assertFalse(tool.execute(buildJsonObject { put("action", "delete_local_model") }).success)
        assertFalse(tool.execute(buildJsonObject { put("action", "set_system_prompt") }).success)

        val stepsOk = tool.execute(buildJsonObject { put("action", "set_max_steps"); put("maxSteps", 250) })
        assertTrue(stepsOk.success)
        assertEquals(250, delegate.lastMaxSteps)
        assertFalse(tool.execute(buildJsonObject { put("action", "set_max_steps"); put("maxSteps", 0) }).success)
        assertFalse(tool.execute(buildJsonObject { put("action", "set_max_steps") }).success)
    }
}
