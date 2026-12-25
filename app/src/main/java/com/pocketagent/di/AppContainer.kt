package com.pocketagent.di

import android.content.Context
import android.os.Environment
import com.pocketagent.core.agent.AgentRuntime
import com.pocketagent.core.agent.ContextCompactor
import com.pocketagent.core.agent.ContextTrimmer
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.SafetyGuard
import com.pocketagent.core.agent.SystemPromptBuilder
import com.pocketagent.core.agent.TurnPrivacyGrant
import com.pocketagent.core.automation.ScheduledTaskManager
import com.pocketagent.core.llm.LocalModelCatalog
import com.pocketagent.core.llm.LocalModelManager
import com.pocketagent.core.llm.LocalModelRuntimeManager
import com.pocketagent.core.llm.ModelRouter
import com.pocketagent.core.plugin.McpHttpClient
import com.pocketagent.core.plugin.PluginManager
import com.pocketagent.core.undo.RoomUndoLogStore
import com.pocketagent.core.undo.UndoManager
import com.pocketagent.data.db.AppDatabase
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.data.prefs.SecurePrefs
import com.pocketagent.service.FloatingOverlayManager
import com.pocketagent.tools.ToolRegistry
import com.pocketagent.tools.browser.MiniBrowserEngine
import com.pocketagent.tools.browser.WebBrowserTool
import com.pocketagent.tools.file.EditTextFileTool
import com.pocketagent.tools.file.ExportDocumentTool
import com.pocketagent.tools.file.FileOrganizeTool
import com.pocketagent.tools.file.ListDirectoryTool
import com.pocketagent.tools.file.MediaStoreTool
import com.pocketagent.tools.file.OcrImageTool
import com.pocketagent.tools.file.OfflineOcrEngine
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.file.ReadFileContentTool
import com.pocketagent.tools.file.SearchFilesTool
import com.pocketagent.tools.file.TranscribeAudioTool
import com.pocketagent.tools.phoneuse.AppLauncherHelper
import com.pocketagent.tools.phoneuse.PhoneActionTool
import com.pocketagent.tools.phoneuse.PhoneGetScreenTool
import com.pocketagent.tools.phoneuse.SensitiveScreenGuard
import com.pocketagent.tools.system.AndroidAppControlDelegate
import com.pocketagent.tools.system.AppControlTool
import com.pocketagent.tools.system.AppManagerTool
import com.pocketagent.tools.system.CalculatorDataTool
import com.pocketagent.tools.system.CalendarAlarmTool
import com.pocketagent.tools.system.ContactsTool
import com.pocketagent.tools.system.DeviceControlTool
import com.pocketagent.tools.system.LocalShellTool
import com.pocketagent.tools.system.NotificationSummaryTool
import com.pocketagent.tools.system.PlanTool
import com.pocketagent.tools.system.SaveMemoryTool
import com.pocketagent.tools.system.ScheduledTaskTool
import com.pocketagent.tools.system.SystemActionTool
import com.pocketagent.ui.chat.TtsSpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: AppDatabase = AppDatabase.getInstance(appContext)
    val securePrefs: SecurePrefs = SecurePrefs(appContext)
    val settingsPrefs: AppSettingsPrefs = AppSettingsPrefs(appContext)

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val localModelRuntimeManager: LocalModelRuntimeManager = LocalModelRuntimeManager(appContext)
    val localModelCatalog: LocalModelCatalog = LocalModelCatalog(httpClient)
    val localModelManager: LocalModelManager = LocalModelManager(
        context = appContext,
        runtimeManager = localModelRuntimeManager
    )
    val mcpHttpClient: McpHttpClient = McpHttpClient(httpClient)
    val pluginManager: PluginManager = PluginManager(
        context = appContext,
        securePrefs = securePrefs,
        httpClient = httpClient,
        mcpClient = mcpHttpClient
    )

    val modelRouter: ModelRouter = ModelRouter(
        dao = database.modelProfileDao(),
        securePrefs = securePrefs,
        settingsPrefs = settingsPrefs,
        httpClient = httpClient,
        localBackend = localModelRuntimeManager
    )

    val safetyGuard: SafetyGuard = SafetyGuard()
    val offlineOcrEngine: OfflineOcrEngine = OfflineOcrEngine()

    @Volatile
    var activeRunCanceller: (() -> Unit)? = null

    @Volatile
    private var cachedPhoneUseBlockedPackages: Set<String> = emptySet()

    @Volatile
    private var cachedExecutionMode: ExecutionMode = ExecutionMode.AUTO_DECIDE

    @Volatile
    private var cachedPrivacyDirectories: Set<String> = emptySet()

    @Volatile
    var activeTurnGrant: TurnPrivacyGrant = TurnPrivacyGrant()
        private set

    val floatingOverlayManager: FloatingOverlayManager = FloatingOverlayManager(
        context = appContext,
        onEmergencyStop = { activeRunCanceller?.invoke() },
        onApprovalDecision = { approvalId, decision ->
            safetyGuard.submitDecision(approvalId, decision)
        }
    )

    val appLauncherHelper: AppLauncherHelper = AppLauncherHelper(appContext)
    val sensitiveScreenGuard: SensitiveScreenGuard = SensitiveScreenGuard()
    val ttsSpeaker: TtsSpeaker = TtsSpeaker(appContext)
    val miniBrowserEngine: MiniBrowserEngine = MiniBrowserEngine(
        appContext = appContext,
        modelRouter = modelRouter,
        offlineOcrEngine = offlineOcrEngine
    )
    val scheduledTaskManager: ScheduledTaskManager = ScheduledTaskManager(appContext)

    private val externalRoot: String = runCatching {
        Environment.getExternalStorageDirectory().absolutePath
    }.getOrDefault("/storage/emulated/0")

    private val appExternalDocs: String? = appContext.getExternalFilesDir("Documents")?.absolutePath
    private val appCacheDir: String = appContext.cacheDir.absolutePath

    private val sandboxDir: File = File(externalRoot, "Documents/PocketAgent/Sandbox").also {
        runCatching { it.mkdirs() }
    }

    val pathValidator: PathSecurityValidator = PathSecurityValidator(
        allowedRootPath = externalRoot,
        additionalAllowedRoots = listOfNotNull(appExternalDocs, appCacheDir),
        sandboxRootPath = sandboxDir.absolutePath,
        allowHiddenDirsProvider = { cachedExecutionMode == ExecutionMode.UNRESTRICTED }
    )

    private val trashRoot: File = File(
        appContext.getExternalFilesDir(null) ?: appContext.filesDir,
        ".trash"
    )

    val undoManager: UndoManager = UndoManager(
        trashRoot = trashRoot,
        store = RoomUndoLogStore(database.fileOperationLogDao())
    )

    val appControlDelegate: AndroidAppControlDelegate = AndroidAppControlDelegate(
        context = appContext,
        modelRouter = modelRouter,
        settingsPrefs = settingsPrefs,
        localModelCatalog = localModelCatalog,
        localModelManager = localModelManager,
        localModelRuntimeManager = localModelRuntimeManager,
        undoManager = undoManager,
        fileIndexDao = database.fileIndexDao(),
        fileOperationLogDao = database.fileOperationLogDao(),
        pathValidator = pathValidator,
        appLauncherHelper = appLauncherHelper,
        pluginManager = pluginManager
    )

    val toolRegistry: ToolRegistry = ToolRegistry(
        listOf(
            ListDirectoryTool(pathValidator),
            SearchFilesTool(appContext, database, pathValidator),
            ReadFileContentTool(appContext, pathValidator, database.fileIndexDao()),
            OcrImageTool(pathValidator, database.fileIndexDao(), modelRouter, offlineOcrEngine),
            FileOrganizeTool(pathValidator, undoManager),
            EditTextFileTool(pathValidator, undoManager),
            ExportDocumentTool(appContext, pathValidator),
            TranscribeAudioTool(pathValidator, modelRouter, securePrefs, httpClient),
            MediaStoreTool(appContext, pathValidator),
            CalendarAlarmTool(appContext),
            ContactsTool(appContext),
            NotificationSummaryTool(appContext),
            SaveMemoryTool(database.userMemoryDao()),
            CalculatorDataTool(pathValidator),
            PlanTool(),
            SystemActionTool(appContext, pathValidator, appLauncherHelper, ttsSpeaker),
            DeviceControlTool(appContext),
            AppManagerTool(appContext, appLauncherHelper),
            LocalShellTool(pathValidator) { cachedPrivacyDirectories },
            WebBrowserTool(miniBrowserEngine),
            ScheduledTaskTool(scheduledTaskManager),
            AppControlTool(appControlDelegate),
            PhoneGetScreenTool(appLauncherHelper, modelRouter),
            PhoneActionTool(
                appLauncherHelper = appLauncherHelper,
                guard = sensitiveScreenGuard,
                overlayManager = floatingOverlayManager,
                blockedPackagesProvider = { cachedPhoneUseBlockedPackages }
            )
        )
    )

    val systemPromptBuilder: SystemPromptBuilder = SystemPromptBuilder()
    val contextTrimmer: ContextTrimmer = ContextTrimmer()
    val contextCompactor: ContextCompactor = ContextCompactor(contextTrimmer)

    val agentRuntime: AgentRuntime = AgentRuntime(
        toolRegistry = toolRegistry,
        safetyGuard = safetyGuard,
        contextTrimmer = contextTrimmer,
        privacyCheck = { paths ->
            val active = modelRouter.getActiveProfile()
            if (active != null) modelRouter.checkPrivacyViolation(paths, active) else null
        },
        autoApproveSafeWriteProvider = {
            settingsPrefs.snapshot().autoApproveSafeWrite
        },
        toolFilter = { tool ->
            if (tool.name.startsWith("phone_")) {
                settingsPrefs.snapshot().phoneUseEnabled
            } else {
                true
            }
        },
        maxStepsProvider = {
            settingsPrefs.snapshot().maxAgentSteps
        },
        reasoningEffortProvider = {
            settingsPrefs.snapshot().reasoningEffort
        },
        contextLimitProvider = {
            settingsPrefs.snapshot().contextLimitTokens
        },
        dynamicToolsProvider = {
            pluginManager.buildDynamicTools()
        },
        executionModeProvider = {
            ExecutionMode.fromKey(settingsPrefs.snapshot().executionMode)
        },
        privacyDirectoriesProvider = {
            settingsPrefs.snapshot().privacyDirectories
        },
        sandboxChecker = { tool, args ->
            when (tool.name) {
                "local_shell" -> (tool as? LocalShellTool)?.isSandboxOnlyArgs(args) == true
                "file_organize", "edit_text_file", "export_document" -> {
                    val paths = tool.extractPaths(args)
                    paths.isNotEmpty() && paths.all { pathValidator.isInsideSandbox(it) }
                }
                else -> false
            }
        },
        onTurnGrantChanged = { grant ->
            activeTurnGrant = grant
        }
    )

    init {
        containerScope.launch {
            settingsPrefs.settingsFlow.collect { snap ->
                cachedPhoneUseBlockedPackages = snap.phoneUseBlockedPackages
                cachedExecutionMode = ExecutionMode.fromKey(snap.executionMode)
                cachedPrivacyDirectories = snap.privacyDirectories
            }
        }
    }
}
