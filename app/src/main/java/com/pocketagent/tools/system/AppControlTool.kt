package com.pocketagent.tools.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.llm.LocalDownloadState
import com.pocketagent.core.llm.LocalModelCatalog
import com.pocketagent.core.llm.LocalModelManager
import com.pocketagent.core.llm.LocalModelRuntimeManager
import com.pocketagent.core.llm.LocalRuntimeState
import com.pocketagent.core.llm.ModelCapabilities
import com.pocketagent.core.llm.ModelFileTag
import com.pocketagent.core.llm.ModelHubSource
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ModelRouter
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.RemoteModelRepo
import com.pocketagent.core.plugin.PluginManager
import com.pocketagent.core.undo.UndoManager
import com.pocketagent.data.db.FileIndexDao
import com.pocketagent.data.db.FileOperationLogDao
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.data.worker.ScreenshotIndexWorker
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.phoneuse.AgentAccessibilityService
import com.pocketagent.tools.phoneuse.AppLauncherHelper
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Abstraction enabling pure JVM unit testing of [AppControlTool] without Android runtime dependencies.
 */
interface AppControlDelegate {
    suspend fun getStatusJson(): String
    suspend fun switchModel(target: String): Result<String>
    suspend fun listRemoteModels(targetProfile: String?): Result<String>
    suspend fun updateModelId(modelId: String, targetProfile: String?): Result<String>
    suspend fun testModelConnection(targetProfile: String?): Result<String>
    suspend fun searchLocalModels(query: String, source: String?): Result<String>
    suspend fun listLocalModelFiles(repoId: String, source: String?): Result<String>
    suspend fun downloadLocalModel(url: String?, repoId: String?, fileName: String?, source: String?): Result<String>
    fun cancelLocalDownload(): String
    suspend fun deleteLocalModel(target: String): Result<String>
    fun releaseLocalModel(): String
    fun triggerOcrScan(): String
    suspend fun revertFileBatch(batchId: String?): Result<String>
    suspend fun addPrivacyDir(path: String): Result<String>
    suspend fun removePrivacyDir(path: String): Result<String>
    suspend fun addProtectedApp(packageOrName: String): Result<String>
    suspend fun removeProtectedApp(packageOrName: String): Result<String>
    suspend fun setPhoneUse(enabled: Boolean): String
    suspend fun setPrivacyOnlyLocal(enabled: Boolean): String
    suspend fun setAutoApproveSafeWrite(enabled: Boolean): String
    suspend fun setBackgroundOcr(enabled: Boolean): String
    suspend fun setSystemPrompt(useDefault: Boolean?, customPrompt: String?): String
    suspend fun setMaxAgentSteps(maxSteps: Int): Result<String>
    suspend fun clearOcrCache(): String
}

class AndroidAppControlDelegate(
    private val context: Context,
    private val modelRouter: ModelRouter,
    private val settingsPrefs: AppSettingsPrefs,
    private val localModelCatalog: LocalModelCatalog,
    private val localModelManager: LocalModelManager,
    private val localModelRuntimeManager: LocalModelRuntimeManager,
    private val undoManager: UndoManager,
    private val fileIndexDao: FileIndexDao,
    private val fileOperationLogDao: FileOperationLogDao,
    private val pathValidator: PathSecurityValidator,
    private val appLauncherHelper: AppLauncherHelper,
    private val pluginManager: PluginManager? = null
) : AppControlDelegate {

    private val appAliases = mapOf(
        "微信" to "com.tencent.mm",
        "wechat" to "com.tencent.mm",
        "支付宝" to "com.eg.android.AlipayGphone",
        "alipay" to "com.eg.android.AlipayGphone",
        "淘宝" to "com.taobao.taobao",
        "抖音" to "com.ss.android.ugc.aweme",
        "美团" to "com.sankuai.meituan",
        "qq" to "com.tencent.mobileqq"
    )

    override suspend fun getStatusJson(): String {
        localModelManager.syncActiveSystemDownloads()
        val active = modelRouter.getActiveProfile()
        val profiles = modelRouter.observeProfiles().first()
        val settings = settingsPrefs.snapshot()
        val installedLocal = localModelManager.installedModels.value
        val dl = localModelManager.downloadState.value
        val runtime = when (val st = localModelRuntimeManager.runtimeState.value) {
            LocalRuntimeState.Idle -> "idle"
            is LocalRuntimeState.Loading -> "loading:${st.modelName}"
            is LocalRuntimeState.Ready -> "ready:${st.backendName}:${st.modelPath}"
            is LocalRuntimeState.Error -> "error:${st.message}"
        }
        val indexCount = fileIndexDao.count()
        val recentLogs = fileOperationLogDao.getRecentSync(50)
        val unRevertedBatches = recentLogs
            .filter { !it.reverted }
            .groupBy { it.batchId }
            .entries
            .take(5)

        val hasAllFilesAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else true
        val hasCalendarAccess =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val canDrawOverlays = Settings.canDrawOverlays(context)

        return buildJsonObject {
            if (active != null) {
                val activeCaps = modelRouter.resolveCapabilities(active)
                put("activeProfile", buildJsonObject {
                    put("id", active.id)
                    put("name", active.name)
                    put("type", active.type.name)
                    put("modelId", active.modelId)
                    put("capabilities", buildJsonObject {
                        put("supportsVision", activeCaps.supportsVision)
                        put("supportsImageGeneration", activeCaps.supportsImageGeneration)
                        put("supportsReasoning", activeCaps.supportsReasoning)
                        put("supportsToolCalling", activeCaps.supportsToolCalling)
                        put("maxContextTokens", activeCaps.maxContextTokens)
                    })
                })
            }
            put("profiles", buildJsonArray {
                profiles.forEach { p ->
                    add(buildJsonObject {
                        put("id", p.id)
                        put("name", p.name)
                        put("type", p.type.name)
                        put("modelId", p.modelId)
                        put("isActive", p.isActive)
                    })
                }
            })
            put("installedLocalModels", buildJsonArray {
                installedLocal.forEach { m ->
                    add(buildJsonObject {
                        put("name", m.name)
                        put("sizeBytes", m.sizeBytes)
                        put("source", m.sourceLabel)
                    })
                }
            })
            put("downloadState", when (dl) {
                LocalDownloadState.Idle -> buildJsonObject { put("state", "idle") }
                is LocalDownloadState.Downloading -> buildJsonObject {
                    put("state", "downloading")
                    put("fileName", dl.fileName)
                    put("downloadedBytes", dl.downloadedBytes)
                    put("totalBytes", dl.totalBytes)
                    put("statusText", dl.statusText)
                }
                is LocalDownloadState.Success -> buildJsonObject {
                    put("state", "success")
                    put("fileName", dl.fileName)
                    put("filePath", dl.filePath)
                }
                is LocalDownloadState.Error -> buildJsonObject {
                    put("state", "error")
                    put("message", dl.message)
                }
            })
            put("localRuntimeState", runtime)
            put("settings", buildJsonObject {
                put("useDefaultSystemPrompt", settings.useDefaultSystemPrompt)
                put("customPromptChars", settings.customSystemPrompt.length)
                if (settings.customSystemPrompt.isNotBlank()) {
                    put("customPromptPreview", settings.customSystemPrompt.take(200))
                }
                put("phoneUseEnabled", settings.phoneUseEnabled)
                put("accessibilityConnected", AgentAccessibilityService.isRunning())
                put("canDrawOverlays", canDrawOverlays)
                put("hasAllFilesAccess", hasAllFilesAccess)
                put("hasCalendarAccess", hasCalendarAccess)
                put("privacyDirsOnlyLocal", settings.privacyDirsOnlyLocal)
                put("privacyDirectories", buildJsonArray {
                    settings.privacyDirectories.sorted().forEach { add(JsonPrimitive(it)) }
                })
                put("phoneUseBlockedPackages", buildJsonArray {
                    settings.phoneUseBlockedPackages.sorted().forEach { add(JsonPrimitive(it)) }
                })
                put("backgroundOcrIndexEnabled", settings.backgroundOcrIndexEnabled)
                put("autoApproveSafeWrite", settings.autoApproveSafeWrite)
                put("maxAgentSteps", settings.maxAgentSteps)
                put("reasoningEffort", settings.reasoningEffort)
                put("contextLimitTokens", settings.contextLimitTokens)
                put("executionMode", settings.executionMode)
            })
            pluginManager?.state?.value?.let { pState ->
                put("plugins", buildJsonObject {
                    put("enabledSkills", buildJsonArray {
                        pState.skills.filter { it.enabled }.forEach { add(JsonPrimitive(it.name)) }
                    })
                    put("enabledMcpServers", buildJsonArray {
                        pState.mcpServers.filter { it.enabled }.forEach {
                            add(JsonPrimitive("${it.name}(${it.cachedTools.size}工具)"))
                        }
                    })
                    put("enabledHttpServices", buildJsonArray {
                        pState.httpServices.filter { it.enabled }.forEach { add(JsonPrimitive(it.name)) }
                    })
                })
            }
            put("ocrIndexCount", indexCount)
            put("recentUndoBatches", buildJsonArray {
                unRevertedBatches.forEach { (batchId, items) ->
                    add(buildJsonObject {
                        put("batchId", batchId)
                        put("count", items.size)
                    })
                }
            })
        }.toString()
    }

    override suspend fun switchModel(target: String): Result<String> {
        val cleaned = target.trim()
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("缺少参数 target"))
        val profiles = modelRouter.observeProfiles().first()
        val matched = findProfile(profiles, cleaned)
        if (matched != null) {
            modelRouter.setActive(matched.id)
            return Result.success("已切换激活模型为「${matched.name}」(${matched.modelId})，下一轮对话生效。")
        }

        localModelManager.refreshInstalledModels()
        val localMatch = localModelManager.installedModels.value.firstOrNull {
            it.name.contains(cleaned, ignoreCase = true) || it.path.contains(cleaned, ignoreCase = true)
        }
        if (localMatch != null) {
            val profileId = "local_${localMatch.name.hashCode().toUInt()}"
            val profile = ModelProfile(
                id = profileId,
                name = "端侧 · ${localMatch.name.substringBeforeLast('.').take(18)}",
                type = ProviderType.LOCAL_ON_DEVICE,
                baseUrl = null,
                apiKeyRef = null,
                modelId = localMatch.name,
                localModelPath = localMatch.path,
                capabilities = ModelCapabilities(
                    supportsToolCalling = false,
                    supportsVision = false,
                    maxContextTokens = 4_096
                ),
                temperature = 0.2f,
                isActive = true
            )
            modelRouter.saveProfile(profile, null)
            return Result.success("已自动创建并激活端侧离线模型「${profile.name}」，下一轮对话生效。")
        }

        return Result.failure(IllegalArgumentException("未找到匹配的模型配置或本地权重：$cleaned"))
    }

    override suspend fun listRemoteModels(targetProfile: String?): Result<String> {
        val profile = resolveProfileOrActive(targetProfile)
            ?: return Result.failure(IllegalStateException("未找到目标模型配置"))
        if (profile.type == ProviderType.LOCAL_ON_DEVICE) {
            return Result.failure(IllegalArgumentException("「${profile.name}」为端侧离线模型，请使用 search_local_models 或 get_status 查看。"))
        }
        return modelRouter.fetchModels(profile, forceRefresh = false).map { list ->
            buildJsonObject {
                put("profile", profile.name)
                put("totalCount", list.size)
                put("models", buildJsonArray {
                    list.take(60).forEach { add(JsonPrimitive(it)) }
                })
            }.toString()
        }
    }

    override suspend fun updateModelId(modelId: String, targetProfile: String?): Result<String> {
        val cleaned = modelId.trim()
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("缺少参数 modelId"))
        val profile = resolveProfileOrActive(targetProfile)
            ?: return Result.failure(IllegalStateException("未找到目标模型配置"))
        modelRouter.updateModelId(profile.id, cleaned, activate = true)
        return Result.success("已将配置「${profile.name}」的 Model ID 更新为 $cleaned 并设为当前激活，下一轮对话生效。")
    }

    override suspend fun testModelConnection(targetProfile: String?): Result<String> {
        val profile = resolveProfileOrActive(targetProfile)
            ?: return Result.failure(IllegalStateException("未找到目标模型配置"))
        val res = modelRouter.createProvider(profile).testConnection()
        val status = if (res.success) "成功" else "失败"
        return Result.success("模型「${profile.name}」连通性测试$status（${res.latencyMs}ms）：${res.message}")
    }

    override suspend fun searchLocalModels(query: String, source: String?): Result<String> {
        val hub = parseHubSource(source)
        return localModelCatalog.searchRepos(hub, query, limit = 15).map { repos ->
            buildJsonObject {
                put("source", hub.name.lowercase())
                put("query", query)
                put("repos", buildJsonArray {
                    repos.forEach { r ->
                        add(buildJsonObject {
                            put("repoId", r.repoId)
                            put("downloads", r.downloads)
                            put("gated", r.gated)
                        })
                    }
                })
                if (repos.isEmpty() || query.isBlank()) {
                    put("curatedPresets", buildJsonArray {
                        LocalModelCatalog.curatedPresets.forEach { p ->
                            add(buildJsonObject {
                                put("name", p.name)
                                put("repoId", p.repoId)
                                put("fileName", p.fileName)
                                put("sizeHint", p.sizeHint)
                            })
                        }
                    })
                }
            }.toString()
        }
    }

    override suspend fun listLocalModelFiles(repoId: String, source: String?): Result<String> {
        val cleaned = repoId.trim()
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("缺少参数 repoId"))
        val hub = parseHubSource(source)
        val repo = RemoteModelRepo(
            repoId = cleaned,
            displayName = cleaned.substringAfterLast('/'),
            downloads = 0L,
            gated = false,
            source = hub
        )
        return localModelCatalog.fetchRepoFiles(repo).map { files ->
            buildJsonObject {
                put("repoId", cleaned)
                put("source", hub.name.lowercase())
                put("files", buildJsonArray {
                    files.forEach { f ->
                        add(buildJsonObject {
                            put("fileName", f.fileName)
                            put("sizeBytes", f.sizeBytes)
                            put("tag", f.tag.name)
                            put("tagReason", f.tagReason)
                            put("downloadUrl", f.downloadUrl)
                        })
                    }
                })
            }.toString()
        }
    }

    override suspend fun downloadLocalModel(
        url: String?,
        repoId: String?,
        fileName: String?,
        source: String?
    ): Result<String> {
        val hub = parseHubSource(source)
        val cleanUrl = url?.trim().orEmpty()
        val cleanRepo = repoId?.trim().orEmpty()
        val cleanFile = fileName?.trim().orEmpty()

        val (targetUrl, chosenName) = when {
            cleanUrl.isNotEmpty() -> {
                val inferred = cleanFile.ifEmpty {
                    cleanUrl.substringAfterLast('/').substringBefore('?')
                        .ifBlank { "model_${System.currentTimeMillis()}.litertlm" }
                }
                cleanUrl to inferred
            }
            cleanRepo.isNotEmpty() && cleanFile.isNotEmpty() -> {
                val built = when (hub) {
                    ModelHubSource.MODELSCOPE -> LocalModelCatalog.buildModelScopeDownloadUrl(cleanRepo, cleanFile)
                    ModelHubSource.HUGGINGFACE -> LocalModelCatalog.buildHuggingFaceDownloadUrl(cleanRepo, cleanFile)
                }
                built to cleanFile
            }
            cleanRepo.isNotEmpty() -> {
                val filesRes = localModelCatalog.fetchRepoFiles(
                    RemoteModelRepo(cleanRepo, cleanRepo.substringAfterLast('/'), 0L, false, hub)
                )
                val files = filesRes.getOrElse { return Result.failure(it) }
                val picked = files.firstOrNull { it.tag == ModelFileTag.RECOMMENDED }
                    ?: return Result.failure(
                        IllegalStateException(
                            if (files.isEmpty()) {
                                "仓库 $cleanRepo 下暂无可直接运行的 .litertlm / .task 文件。"
                            } else {
                                "仓库 $cleanRepo 未找到通用推荐文件，请先调用 list_local_model_files 查看并指定 fileName：${files.joinToString(", ") { "${it.fileName}(${it.tagReason})" }}"
                            }
                        )
                    )
                picked.downloadUrl to picked.fileName
            }
            else -> return Result.failure(
                IllegalArgumentException("请提供 repoId（如 litert-community/Qwen3-0.6B）或直链 url")
            )
        }

        return localModelManager.startSystemDownload(targetUrl, chosenName).map {
            "已提交给手机自带系统下载服务：$chosenName（来源：${hub.shortLabel}，保存至 Download/PocketAgentModels/，可在通知栏查看进度与断点续传）。"
        }
    }

    override fun cancelLocalDownload(): String {
        localModelManager.cancelDownload()
        return "已取消当前端侧模型系统下载任务。"
    }

    override suspend fun deleteLocalModel(target: String): Result<String> {
        val cleaned = target.trim()
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("缺少参数 target"))
        localModelManager.refreshInstalledModels()
        val match = localModelManager.installedModels.value.firstOrNull {
            it.name.equals(cleaned, ignoreCase = true) ||
                it.path.equals(cleaned, ignoreCase = true)
        } ?: localModelManager.installedModels.value.firstOrNull {
            it.name.contains(cleaned, ignoreCase = true)
        } ?: return Result.failure(IllegalArgumentException("未找到本地模型文件：$cleaned"))
        val deleted = localModelManager.deleteModel(match.path)
        return if (deleted) {
            Result.success("已删除本地模型文件：${match.name}")
        } else {
            Result.failure(IllegalStateException("删除失败：${match.path}"))
        }
    }

    override fun releaseLocalModel(): String {
        localModelRuntimeManager.release("app_control")
        return "已释放端侧离线模型内存。"
    }

    override fun triggerOcrScan(): String {
        ScreenshotIndexWorker.enqueueImmediate(context)
        return "已触发后台离线截图 OCR 增量索引任务（0 API Token）。"
    }

    override suspend fun revertFileBatch(batchId: String?): Result<String> {
        val targetBatch = batchId?.trim()?.takeIf { it.isNotEmpty() }
            ?: fileOperationLogDao.getRecentSync(50)
                .firstOrNull { !it.reverted }
                ?.batchId
            ?: return Result.failure(IllegalStateException("没有可撤销的文件变更批次。"))
        val res = undoManager.revertBatch(targetBatch)
        return if (res.allSucceeded) {
            Result.success("已无损撤销批次 $targetBatch（共还原 ${res.restoredCount} 项）。")
        } else {
            Result.success("批次 $targetBatch 部分还原（${res.restoredCount} 项），提示：${res.failures.joinToString("; ")}")
        }
    }

    override suspend fun addPrivacyDir(path: String): Result<String> {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("缺少参数 path"))
        val expanded = pathValidator.expandShortcut(cleaned)
        settingsPrefs.addPrivacyDirectory(expanded)
        return Result.success("已将隐私目录加入保护列表：$expanded")
    }

    override suspend fun removePrivacyDir(path: String): Result<String> {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("缺少参数 path"))
        val existing = settingsPrefs.snapshot().privacyDirectories
        val matched = existing.firstOrNull { it == cleaned }
            ?: existing.firstOrNull { it.equals(pathValidator.expandShortcut(cleaned), ignoreCase = true) }
            ?: existing.firstOrNull { it.contains(cleaned, ignoreCase = true) }
            ?: return Result.failure(IllegalArgumentException("隐私目录列表中未找到：$cleaned"))
        settingsPrefs.removePrivacyDirectory(matched)
        return Result.success("已移除隐私目录保护：$matched")
    }

    override suspend fun addProtectedApp(packageOrName: String): Result<String> {
        val pkg = resolvePackage(packageOrName)
            ?: return Result.failure(IllegalArgumentException("缺少参数 packageName"))
        settingsPrefs.addPhoneUseBlockedPackage(pkg)
        return Result.success("已将应用加入 Phone Use 敏感保护名单：$pkg")
    }

    override suspend fun removeProtectedApp(packageOrName: String): Result<String> {
        val pkg = resolvePackage(packageOrName)
            ?: return Result.failure(IllegalArgumentException("缺少参数 packageName"))
        settingsPrefs.removePhoneUseBlockedPackage(pkg)
        return Result.success("已从 Phone Use 保护名单移除：$pkg")
    }

    override suspend fun setPhoneUse(enabled: Boolean): String {
        settingsPrefs.setPhoneUseEnabled(enabled)
        return if (enabled) "已开启 Phone Use 跨 App 操控（下一轮对话生效）。" else "已关闭 Phone Use 跨 App 操控（下一轮起 0 额外工具 Token）。"
    }

    override suspend fun setPrivacyOnlyLocal(enabled: Boolean): String {
        settingsPrefs.setPrivacyDirsOnlyLocal(enabled)
        return if (enabled) "已开启「隐私目录禁止上传云端 API」。" else "已关闭「隐私目录禁止上传云端 API」。"
    }

    override suspend fun setAutoApproveSafeWrite(enabled: Boolean): String {
        settingsPrefs.setAutoApproveSafeWrite(enabled)
        return if (enabled) "已开启自动放行 SAFE_WRITE 轻量写操作。" else "已关闭自动放行 SAFE_WRITE（恢复弹卡片确认）。"
    }

    override suspend fun setBackgroundOcr(enabled: Boolean): String {
        settingsPrefs.setBackgroundOcrIndexEnabled(enabled)
        if (enabled) {
            ScreenshotIndexWorker.schedulePeriodic(context)
        } else {
            ScreenshotIndexWorker.cancelPeriodic(context)
        }
        return if (enabled) "已开启后台定时截图离线 OCR 索引（每 6 小时）。" else "已关闭后台定时截图离线 OCR 索引。"
    }

    override suspend fun setSystemPrompt(useDefault: Boolean?, customPrompt: String?): String {
        val snap = settingsPrefs.snapshot()
        val newUseDefault = useDefault ?: snap.useDefaultSystemPrompt
        val newCustom = customPrompt ?: snap.customSystemPrompt
        settingsPrefs.updateSystemPromptConfig(newUseDefault, newCustom)
        return when {
            !newUseDefault && newCustom.isBlank() -> "已关闭内置默认词并清空自定义内容（下一轮 0 system Token）。"
            !newUseDefault -> "已关闭内置默认词，仅使用自定义系统提示词（${newCustom.trim().length} 字符）。"
            newCustom.isBlank() -> "已恢复使用内置默认系统提示词。"
            else -> "已启用内置默认词并更新自定义附加指令（${newCustom.trim().length} 字符）。"
        }
    }

    override suspend fun setMaxAgentSteps(maxSteps: Int): Result<String> {
        if (maxSteps < 1) {
            return Result.failure(IllegalArgumentException("maxSteps 必须是 ≥ 1 的正整数"))
        }
        settingsPrefs.setMaxAgentSteps(maxSteps)
        val note = if (maxSteps > 100) "（提醒：步数较高，请留意单轮 Token 消耗）" else ""
        return Result.success("已将单轮最大思考步数设为 $maxSteps 步（下一轮提问生效）$note。")
    }

    override suspend fun clearOcrCache(): String {
        fileIndexDao.clearAll()
        return "已清空本地全文与 OCR 索引缓存。"
    }

    private fun parseHubSource(raw: String?): ModelHubSource = when (raw?.trim()?.lowercase()) {
        "hf", "huggingface" -> ModelHubSource.HUGGINGFACE
        else -> ModelHubSource.MODELSCOPE
    }

    private suspend fun resolveProfileOrActive(target: String?): ModelProfile? {
        val cleaned = target?.trim().orEmpty()
        if (cleaned.isEmpty()) return modelRouter.getActiveProfile()
        return findProfile(modelRouter.observeProfiles().first(), cleaned)
    }

    private fun findProfile(profiles: List<ModelProfile>, cleaned: String): ModelProfile? =
        profiles.firstOrNull { it.id.equals(cleaned, ignoreCase = true) }
            ?: profiles.firstOrNull {
                it.name.equals(cleaned, ignoreCase = true) || it.modelId.equals(cleaned, ignoreCase = true)
            }
            ?: profiles.firstOrNull {
                it.name.contains(cleaned, ignoreCase = true) || it.modelId.contains(cleaned, ignoreCase = true)
            }

    private fun resolvePackage(raw: String): String? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.contains('.')) return cleaned
        appAliases[cleaned.lowercase()]?.let { return it }
        return appLauncherHelper.listInstalledApps(100)
            .firstOrNull { (label, _) ->
                label.equals(cleaned, ignoreCase = true) || label.contains(cleaned, ignoreCase = true)
            }?.second ?: cleaned
    }
}

/**
 * Self-management interface enabling the LLM to inspect and adjust PocketAgent directly
 * via native Kotlin APIs instead of slow UI clicking.
 * API keys and model profile deletion are permanently excluded for safety.
 */
class AppControlTool(
    private val delegate: AppControlDelegate
) : AgentTool {

    override val name = "app_control"
    override val description = "用于所有 PocketAgent 自身查看与操作（1 步直达，绝不暴露 API Key，严禁走 phone_action 模拟点击自家界面）：get_status(查状态/模型/下载进度/权限/最大步数/OCR计数/可撤销批次)、search_local_models(按 litert-lm 标签搜端侧模型)、list_local_model_files(查仓库 .litertlm 文件)、download_local_model(交给系统下载服务后台下载)、cancel_local_download、delete_local_model、list_remote_models(拉在线 /models)、switch_model、update_model_id、test_model_connection、release_local_model、trigger_ocr_scan、revert_file_batch、add_privacy_dir/remove_privacy_dir、add_protected_app/remove_protected_app、set_phone_use、set_privacy_only_local、set_auto_approve_safe_write、set_background_ocr、set_system_prompt、set_max_steps(调整单轮最大思考步数，≥1)、clear_ocr_cache。"
    override val riskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        ALL_ACTIONS.forEach { add(JsonPrimitive(it)) }
                    })
                })
                put("target", buildJsonObject {
                    put("type", "string")
                    put("description", "目标模型配置名/ID，或 delete_local_model / switch_model 的本地模型文件名关键词")
                })
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "search_local_models 搜索关键词（如 Qwen、Gemma、MiniCPM、DeepSeek，留空看热门）")
                })
                put("source", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("modelscope"))
                        add(JsonPrimitive("huggingface"))
                    })
                    put("description", "端侧模型市场来源，默认 modelscope（国内直连高速）")
                })
                put("repoId", buildJsonObject {
                    put("type", "string")
                    put("description", "模型仓库 ID（如 litert-community/Qwen3-0.6B）")
                })
                put("fileName", buildJsonObject {
                    put("type", "string")
                    put("description", "download_local_model 可选 .litertlm 文件名（留空时自动挑选通用推荐文件）")
                })
                put("url", buildJsonObject {
                    put("type", "string")
                    put("description", "download_local_model 直链 URL（可选，优先级高于 repoId）")
                })
                put("modelId", buildJsonObject {
                    put("type", "string")
                    put("description", "update_model_id 新的 Model ID")
                })
                put("batchId", buildJsonObject {
                    put("type", "string")
                    put("description", "revert_file_batch 批次 ID（可选，留空自动撤销最新未还原批次）")
                })
                put("path", buildJsonObject {
                    put("type", "string")
                    put("description", "add_privacy_dir / remove_privacy_dir 的目录路径")
                })
                put("packageName", buildJsonObject {
                    put("type", "string")
                    put("description", "add_protected_app / remove_protected_app 的应用名或包名")
                })
                put("enabled", buildJsonObject {
                    put("type", "boolean")
                    put("description", "开关类动作的目标布尔值")
                })
                put("useDefault", buildJsonObject {
                    put("type", "boolean")
                    put("description", "set_system_prompt：是否启用内置默认系统提示词（可选）")
                })
                put("customPrompt", buildJsonObject {
                    put("type", "string")
                    put("description", "set_system_prompt：自定义系统提示词正文（传空串可清空，可选）")
                })
                put("maxSteps", buildJsonObject {
                    put("type", "integer")
                    put("description", "set_max_steps：单轮最大思考步数（正整数 ≥ 1，不设硬上限；日常建议 10，跨 App 建议 20~30）")
                })
            }
        )
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
        val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
        return when (action) {
            "get_status",
            "search_local_models",
            "list_local_model_files",
            "list_remote_models" -> RiskLevel.READ_ONLY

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
            "set_background_ocr" -> RiskLevel.SAFE_WRITE

            "set_privacy_only_local" -> if (enabled == false) RiskLevel.CONFIRM_REQUIRED else RiskLevel.SAFE_WRITE
            "set_auto_approve_safe_write" -> if (enabled == true) RiskLevel.CONFIRM_REQUIRED else RiskLevel.SAFE_WRITE
            "set_max_steps" -> {
                val maxSteps = args["maxSteps"]?.jsonPrimitive?.intOrNull
                if (maxSteps != null && maxSteps > 30) RiskLevel.CONFIRM_REQUIRED else RiskLevel.SAFE_WRITE
            }

            "delete_local_model",
            "remove_privacy_dir",
            "remove_protected_app",
            "set_phone_use",
            "set_system_prompt",
            "clear_ocr_cache" -> RiskLevel.CONFIRM_REQUIRED

            else -> RiskLevel.READ_ONLY
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim().orEmpty()
        val detail = when (action) {
            "switch_model" -> "目标模型：${args["target"]?.jsonPrimitive?.contentOrNull.orEmpty()}"
            "update_model_id" -> "配置=${args["target"]?.jsonPrimitive?.contentOrNull ?: "当前激活"} → ${args["modelId"]?.jsonPrimitive?.contentOrNull.orEmpty()}"
            "test_model_connection" -> "测试配置：${args["target"]?.jsonPrimitive?.contentOrNull ?: "当前激活"}"
            "download_local_model" -> {
                val repo = args["repoId"]?.jsonPrimitive?.contentOrNull
                val file = args["fileName"]?.jsonPrimitive?.contentOrNull
                val url = args["url"]?.jsonPrimitive?.contentOrNull
                val src = args["source"]?.jsonPrimitive?.contentOrNull ?: "modelscope"
                when {
                    !url.isNullOrBlank() -> "直链：$url"
                    !repo.isNullOrBlank() -> "$repo / ${file ?: "自动选通用推荐"}（$src）"
                    else -> action
                }
            }
            "delete_local_model" -> "删除本地模型：${args["target"]?.jsonPrimitive?.contentOrNull.orEmpty()}"
            "cancel_local_download" -> "取消当前端侧模型系统下载任务"
            "revert_file_batch" -> "批次：${args["batchId"]?.jsonPrimitive?.contentOrNull ?: "最新未还原批次"}"
            "add_privacy_dir", "remove_privacy_dir" -> args["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            "add_protected_app", "remove_protected_app" -> args["packageName"]?.jsonPrimitive?.contentOrNull.orEmpty()
            "set_phone_use", "set_privacy_only_local", "set_auto_approve_safe_write", "set_background_ocr" ->
                "设置为：${args["enabled"]?.jsonPrimitive?.booleanOrNull}"
            "set_system_prompt" -> {
                val useDef = args["useDefault"]?.jsonPrimitive?.booleanOrNull
                val cp = args["customPrompt"]?.jsonPrimitive?.contentOrNull
                "默认词=${useDef ?: "保持不变"} · 自定义=${cp?.take(60) ?: "保持不变"}"
            }
            "set_max_steps" -> "最大思考步数：${args["maxSteps"]?.jsonPrimitive?.intOrNull ?: "未指定"} 步"
            else -> action
        }
        return listOf(
            DiffPreview(
                id = "app_ctrl_1",
                actionLabel = action.uppercase(),
                source = detail.ifBlank { action },
                target = null
            )
        )
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "download_local_model" -> "确认系统下载端侧模型"
            "delete_local_model" -> "确认删除本地模型文件"
            "cancel_local_download" -> "确认取消模型下载"
            "update_model_id" -> "确认修改 Model ID"
            "test_model_connection" -> "确认测试模型连通性"
            "set_system_prompt" -> "确认修改系统提示词"
            "set_max_steps" -> "确认调整单轮最大思考步数"
            "set_phone_use" -> "确认切换 Phone Use 开关"
            "set_privacy_only_local" -> "确认更改隐私目录限制"
            "set_auto_approve_safe_write" -> "确认更改自动放行策略"
            "clear_ocr_cache" -> "确认清空本地索引缓存"
            else -> "确认调整 PocketAgent 设置"
        }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
            ?: return ToolResult(false, "缺少参数 action")

        return when (action) {
            "get_status" -> ToolResult(true, delegate.getStatusJson())
            "switch_model" -> {
                val target = args["target"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 target")
                delegate.switchModel(target).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "切换模型失败") }
                )
            }
            "list_remote_models" -> delegate.listRemoteModels(args["target"]?.jsonPrimitive?.contentOrNull).fold(
                onSuccess = { ToolResult(true, it) },
                onFailure = { ToolResult(false, it.message ?: "拉取在线模型列表失败") }
            )
            "update_model_id" -> {
                val modelId = args["modelId"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 modelId")
                delegate.updateModelId(modelId, args["target"]?.jsonPrimitive?.contentOrNull).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "修改 Model ID 失败") }
                )
            }
            "test_model_connection" -> delegate.testModelConnection(args["target"]?.jsonPrimitive?.contentOrNull).fold(
                onSuccess = { ToolResult(true, it) },
                onFailure = { ToolResult(false, it.message ?: "连通性测试失败") }
            )
            "search_local_models" -> delegate.searchLocalModels(
                query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                source = args["source"]?.jsonPrimitive?.contentOrNull
            ).fold(
                onSuccess = { ToolResult(true, it) },
                onFailure = { ToolResult(false, it.message ?: "搜索端侧模型失败") }
            )
            "list_local_model_files" -> {
                val repoId = args["repoId"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 repoId")
                delegate.listLocalModelFiles(repoId, args["source"]?.jsonPrimitive?.contentOrNull).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "获取模型文件列表失败") }
                )
            }
            "download_local_model" -> delegate.downloadLocalModel(
                url = args["url"]?.jsonPrimitive?.contentOrNull,
                repoId = args["repoId"]?.jsonPrimitive?.contentOrNull,
                fileName = args["fileName"]?.jsonPrimitive?.contentOrNull,
                source = args["source"]?.jsonPrimitive?.contentOrNull
            ).fold(
                onSuccess = { ToolResult(true, it) },
                onFailure = { ToolResult(false, it.message ?: "提交模型下载失败") }
            )
            "cancel_local_download" -> ToolResult(true, delegate.cancelLocalDownload())
            "delete_local_model" -> {
                val target = args["target"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 target")
                delegate.deleteLocalModel(target).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "删除本地模型失败") }
                )
            }
            "release_local_model" -> ToolResult(true, delegate.releaseLocalModel())
            "trigger_ocr_scan" -> ToolResult(true, delegate.triggerOcrScan())
            "revert_file_batch" -> delegate.revertFileBatch(args["batchId"]?.jsonPrimitive?.contentOrNull).fold(
                onSuccess = { ToolResult(true, it) },
                onFailure = { ToolResult(false, it.message ?: "撤销失败") }
            )
            "add_privacy_dir" -> {
                val path = args["path"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 path")
                delegate.addPrivacyDir(path).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "添加失败") }
                )
            }
            "remove_privacy_dir" -> {
                val path = args["path"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 path")
                delegate.removePrivacyDir(path).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "移除失败") }
                )
            }
            "add_protected_app" -> {
                val pkg = args["packageName"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 packageName")
                delegate.addProtectedApp(pkg).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "添加失败") }
                )
            }
            "remove_protected_app" -> {
                val pkg = args["packageName"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 packageName")
                delegate.removeProtectedApp(pkg).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "移除失败") }
                )
            }
            "set_phone_use" -> {
                val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
                    ?: return ToolResult(false, "缺少布尔参数 enabled")
                ToolResult(true, delegate.setPhoneUse(enabled))
            }
            "set_privacy_only_local" -> {
                val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
                    ?: return ToolResult(false, "缺少布尔参数 enabled")
                ToolResult(true, delegate.setPrivacyOnlyLocal(enabled))
            }
            "set_auto_approve_safe_write" -> {
                val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
                    ?: return ToolResult(false, "缺少布尔参数 enabled")
                ToolResult(true, delegate.setAutoApproveSafeWrite(enabled))
            }
            "set_background_ocr" -> {
                val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
                    ?: return ToolResult(false, "缺少布尔参数 enabled")
                ToolResult(true, delegate.setBackgroundOcr(enabled))
            }
            "set_system_prompt" -> {
                val useDefault = args["useDefault"]?.jsonPrimitive?.booleanOrNull
                val customPrompt = args["customPrompt"]?.jsonPrimitive?.contentOrNull
                if (useDefault == null && customPrompt == null) {
                    return ToolResult(false, "请至少提供 useDefault 或 customPrompt 参数之一")
                }
                ToolResult(true, delegate.setSystemPrompt(useDefault, customPrompt))
            }
            "set_max_steps" -> {
                val maxSteps = args["maxSteps"]?.jsonPrimitive?.intOrNull
                    ?: return ToolResult(false, "缺少整数参数 maxSteps")
                delegate.setMaxAgentSteps(maxSteps).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "调整最大步数失败") }
                )
            }
            "clear_ocr_cache" -> ToolResult(true, delegate.clearOcrCache())
            else -> ToolResult(false, "不支持的 app_control action：$action")
        }
    }

    companion object {
        val ALL_ACTIONS = listOf(
            "get_status",
            "switch_model",
            "list_remote_models",
            "update_model_id",
            "test_model_connection",
            "search_local_models",
            "list_local_model_files",
            "download_local_model",
            "cancel_local_download",
            "delete_local_model",
            "release_local_model",
            "trigger_ocr_scan",
            "revert_file_batch",
            "add_privacy_dir",
            "remove_privacy_dir",
            "add_protected_app",
            "remove_protected_app",
            "set_phone_use",
            "set_privacy_only_local",
            "set_auto_approve_safe_write",
            "set_background_ocr",
            "set_system_prompt",
            "set_max_steps",
            "clear_ocr_cache"
        )
    }
}
