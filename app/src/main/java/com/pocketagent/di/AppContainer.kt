package com.pocketagent.di

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import com.pocketagent.core.agent.AgentRuntime
import com.pocketagent.core.agent.ApprovalCategory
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
import com.pocketagent.core.llm.ModelCapabilityCatalog
import com.pocketagent.core.llm.ModelMetadataCache
import com.pocketagent.core.llm.ModelRouter
import com.pocketagent.core.media.AndroidInlineAudioPlayerController
import com.pocketagent.core.media.BingImageSearchProvider
import com.pocketagent.core.media.DefaultLinkPreviewResolver
import com.pocketagent.core.media.DefaultMediaImageLoader
import com.pocketagent.core.media.DefaultVideoMetadataLoader
import com.pocketagent.core.media.FfmpegEngine
import com.pocketagent.core.media.FfmpegKitEngine
import com.pocketagent.core.media.ImageGenRouteResolver
import com.pocketagent.core.media.ImageGenerationService
import com.pocketagent.core.media.ImageLoadHintStore
import com.pocketagent.core.media.ImageSearchService
import com.pocketagent.core.media.InlineAudioPlayerController
import com.pocketagent.core.media.LinkPreviewResolver
import com.pocketagent.core.media.MediaImageLoader
import com.pocketagent.core.media.PersistentImageLoadHintStore
import com.pocketagent.core.media.So360ImageSearchProvider
import com.pocketagent.core.media.VideoMetadataLoader
import com.pocketagent.core.media.WikipediaImageSearchProvider
import com.pocketagent.core.plugin.McpHttpClient
import com.pocketagent.core.plugin.PluginManager
import com.pocketagent.core.python.ChaquopyPythonEngine
import com.pocketagent.core.python.PythonEngine
import com.pocketagent.core.undo.RoomUndoLogStore
import com.pocketagent.core.undo.UndoManager
import com.pocketagent.data.db.AppDatabase
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.data.prefs.SecurePrefs
import com.pocketagent.service.FloatingOverlayManager
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolRegistry
import com.pocketagent.tools.browser.MiniBrowserEngine
import com.pocketagent.tools.browser.WebBrowserTool
import com.pocketagent.tools.file.EditTextFileTool
import com.pocketagent.tools.file.ExportDocumentTool
import com.pocketagent.tools.file.FileOrganizeTool
import com.pocketagent.tools.file.ListDirectoryTool
import com.pocketagent.tools.file.OcrImageTool
import com.pocketagent.tools.file.OfflineOcrEngine
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.file.ReadFileContentTool
import com.pocketagent.tools.file.SearchFilesTool
import com.pocketagent.tools.file.TranscribeAudioTool
import com.pocketagent.tools.media.FfmpegTool
import com.pocketagent.tools.media.GenerateImageTool
import com.pocketagent.tools.media.SearchImagesTool
import com.pocketagent.tools.phoneuse.AppLauncherHelper
import com.pocketagent.tools.phoneuse.PhoneActionTool
import com.pocketagent.tools.phoneuse.PhoneGetScreenTool
import com.pocketagent.tools.phoneuse.SensitiveScreenGuard
import com.pocketagent.tools.system.AndroidAppControlDelegate
import com.pocketagent.tools.system.AndroidIntentTool
import com.pocketagent.tools.system.AppControlTool
import com.pocketagent.tools.system.CalculatorDataTool
import com.pocketagent.tools.system.ContentProviderTool
import com.pocketagent.tools.system.DefaultToolBridgeDispatcher
import com.pocketagent.tools.system.DeviceControlTool
import com.pocketagent.tools.system.LocalProcessShellBackend
import com.pocketagent.tools.system.LocalShellTool
import com.pocketagent.tools.system.LoopbackToolBridge
import com.pocketagent.tools.system.NotificationSummaryTool
import com.pocketagent.tools.system.PlanTool
import com.pocketagent.tools.system.PythonTool
import com.pocketagent.tools.system.SaveMemoryTool
import com.pocketagent.tools.system.ScheduledTaskTool
import com.pocketagent.tools.system.ShizukuManager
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

    val imageLoadHintStore: ImageLoadHintStore = PersistentImageLoadHintStore(
        storageFile = File(appContext.cacheDir, "media_images/hints.json")
    )

    val imageSearchService: ImageSearchService = ImageSearchService(
        providers = listOf(
            So360ImageSearchProvider(httpClient),
            BingImageSearchProvider(httpClient),
            WikipediaImageSearchProvider(httpClient)
        ),
        hintStore = imageLoadHintStore
    )

    val mediaImageLoader: MediaImageLoader = DefaultMediaImageLoader(
        appContext = appContext,
        httpClient = httpClient,
        hintStore = imageLoadHintStore
    )

    val inlineAudioPlayer: InlineAudioPlayerController = AndroidInlineAudioPlayerController(appContext)

    val videoMetadataLoader: VideoMetadataLoader = DefaultVideoMetadataLoader(appContext)

    val linkPreviewResolver: LinkPreviewResolver = DefaultLinkPreviewResolver(
        httpClient = httpClient,
        cacheFile = File(appContext.cacheDir, "media_links/previews.json"),
        hintStore = imageLoadHintStore
    )

    val ffmpegEngine: FfmpegEngine = FfmpegKitEngine()
    val pythonEngine: PythonEngine = ChaquopyPythonEngine(appContext)

    val imageGenerationService: ImageGenerationService = ImageGenerationService(
        httpClient = httpClient,
        candidateProvider = { requestedModel ->
            val profiles = modelRouter.listAllProfiles()
            val activeId = modelRouter.getActiveProfile()?.id
            ImageGenRouteResolver.resolveCandidates(
                profiles = profiles,
                activeProfileId = activeId,
                apiKeyLookup = { p -> modelRouter.getApiKey(p) },
                cachedModelsLookup = { baseUrl -> modelRouter.getCachedEndpointModels(baseUrl) },
                requestedModel = requestedModel
            )
        }
    )

    private fun notifyMediaScanner(file: File) {
        runCatching {
            MediaScannerConnection.scanFile(
                appContext,
                arrayOf(file.absolutePath),
                null,
                null
            )
        }
    }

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

    val modelMetadataCache: ModelMetadataCache = ModelMetadataCache(
        cacheFile = File(appContext.filesDir, "model_cache/model_metadata_cache.json")
    )

    val modelRouter: ModelRouter = ModelRouter(
        dao = database.modelProfileDao(),
        securePrefs = securePrefs,
        settingsPrefs = settingsPrefs,
        httpClient = httpClient,
        localBackend = localModelRuntimeManager,
        metadataCache = modelMetadataCache
    )

    val safetyGuard: SafetyGuard = SafetyGuard()
    val offlineOcrEngine: OfflineOcrEngine = OfflineOcrEngine()

    @Volatile
    var activeRunCanceller: (() -> Unit)? = null

    @Volatile
    var activeSessionId: String? = null

    @Volatile
    var onOverlayPromptSubmit: ((String) -> Unit)? = null

    @Volatile
    var onOverlaySelectSession: ((String) -> Unit)? = null

    @Volatile
    var onOverlayNewSession: (() -> Unit)? = null

    @Volatile
    private var cachedPhoneUseBlockedPackages: Set<String> = emptySet()

    @Volatile
    private var cachedPhoneUseEnabled: Boolean = false

    @Volatile
    private var cachedExecutionMode: ExecutionMode = ExecutionMode.AUTO_DECIDE

    @Volatile
    private var cachedPrivacyDirectories: Set<String> = emptySet()

    @Volatile
    private var bridgeToolLookupRef: (String) -> AgentTool? = { null }

    @Volatile
    private var bridgeToolNamesRef: () -> List<String> = { emptyList() }

    @Volatile
    var activeTurnGrant: TurnPrivacyGrant = TurnPrivacyGrant()
        private set

    val floatingOverlayManager: FloatingOverlayManager = FloatingOverlayManager(
        context = appContext,
        onEmergencyStop = { activeRunCanceller?.invoke() },
        onApprovalDecision = { approvalId, decision ->
            safetyGuard.submitDecision(approvalId, decision)
        },
        onSubmitPrompt = { prompt ->
            onOverlayPromptSubmit?.invoke(prompt)
        },
        onSelectSession = { sessionId ->
            onOverlaySelectSession?.invoke(sessionId)
        },
        onCreateNewSession = {
            onOverlayNewSession?.invoke()
        }
    )

    val appLauncherHelper: AppLauncherHelper = AppLauncherHelper(appContext)
    val sensitiveScreenGuard: SensitiveScreenGuard = SensitiveScreenGuard()
    val shizukuManager: ShizukuManager = ShizukuManager(appContext)
    val ttsSpeaker: TtsSpeaker = TtsSpeaker(appContext)
    val miniBrowserEngine: MiniBrowserEngine = MiniBrowserEngine(
        appContext = appContext,
        modelRouter = modelRouter,
        offlineOcrEngine = offlineOcrEngine,
        imageLoadHintStore = imageLoadHintStore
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
            NotificationSummaryTool(appContext),
            SaveMemoryTool(database.userMemoryDao()),
            CalculatorDataTool(pathValidator),
            PlanTool(),
            AndroidIntentTool(appContext, pathValidator, appLauncherHelper),
            ContentProviderTool(appContext),
            DeviceControlTool(appContext, pathValidator, ttsSpeaker),
            LocalShellTool(
                pathValidator = pathValidator,
                privacyDirectoriesProvider = { cachedPrivacyDirectories },
                backendProvider = {
                    if (shizukuManager.isActiveAndReady()) {
                        shizukuManager.createBackend()
                    } else {
                        LocalProcessShellBackend()
                    }
                },
                bridgeFactory = { grant ->
                    LoopbackToolBridge(
                        DefaultToolBridgeDispatcher(
                            toolLookup = { name -> bridgeToolLookupRef(name) },
                            listToolNames = { bridgeToolNamesRef() },
                            grant = grant,
                            privacyDirectories = cachedPrivacyDirectories,
                            phoneUseEnabled = cachedPhoneUseEnabled,
                            privacyCheck = { paths ->
                                val active = modelRouter.getActiveProfile()
                                if (active != null) modelRouter.checkPrivacyViolation(paths, active) else null
                            },
                            sandboxChecker = { tool, args -> isToolArgsInsideSandbox(tool, args) },
                            externalJumpPolicyProvider = {
                                safetyGuard.getSessionPolicy(activeSessionId, ApprovalCategory.EXTERNAL_JUMP)
                            }
                        )
                    )
                }
            ),
            WebBrowserTool(miniBrowserEngine),
            SearchImagesTool(imageSearchService),
            FfmpegTool(
                engine = ffmpegEngine,
                pathValidator = pathValidator,
                privacyDirectoriesProvider = { cachedPrivacyDirectories },
                onMediaFileCreated = ::notifyMediaScanner
            ),
            GenerateImageTool(
                imageGenerationService = imageGenerationService,
                pathValidator = pathValidator,
                onMediaFileCreated = ::notifyMediaScanner
            ),
            PythonTool(
                engine = pythonEngine,
                pathValidator = pathValidator,
                privacyDirectoriesProvider = { cachedPrivacyDirectories },
                onMediaFileCreated = ::notifyMediaScanner
            ),
            ScheduledTaskTool(scheduledTaskManager),
            AppControlTool(appControlDelegate),
            PhoneGetScreenTool(appLauncherHelper, modelRouter, offlineOcrEngine),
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
        reasoningEffortProvider = { runProfile ->
            val requested = settingsPrefs.snapshot().reasoningEffort
            val resolved = modelRouter.resolveCapabilities(runProfile)
            ModelCapabilityCatalog.resolveEffectiveReasoningEffort(
                requested = requested,
                supportedEfforts = resolved.supportedReasoningEfforts
            )
        },
        contextLimitProvider = {
            val active = modelRouter.getActiveProfile()
            val configured = settingsPrefs.snapshot().contextLimitTokens
            if (active != null) {
                val modelMax = modelRouter.resolveCapabilities(active).maxContextTokens
                if (configured > 0) {
                    configured.coerceIn(com.pocketagent.data.prefs.AppSettingsPrefs.MIN_CONTEXT_LIMIT_TOKENS, modelMax)
                } else {
                    modelMax
                }
            } else {
                configured
            }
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
        sandboxChecker = { tool, args -> isToolArgsInsideSandbox(tool, args) },
        onTurnGrantChanged = { grant ->
            activeTurnGrant = grant
        }
    )

    private fun isToolArgsInsideSandbox(
        tool: AgentTool,
        args: kotlinx.serialization.json.JsonObject
    ): Boolean = when (tool.name) {
        "local_shell" -> (tool as? LocalShellTool)?.isSandboxOnlyArgs(args) == true
        "file_organize", "edit_text_file", "export_document", "generate_image" -> {
            val paths = tool.extractPaths(args)
            paths.isNotEmpty() && paths.all { pathValidator.isInsideSandbox(it) }
        }
        "run_ffmpeg" -> (tool as? FfmpegTool)?.isOutputOnlyInsideSandbox(args) == true
        "run_python" -> (tool as? PythonTool)?.isSandboxOnlyArgs(args) == true
        else -> false
    }

    init {
        bridgeToolLookupRef = { name ->
            toolRegistry.get(name) ?: pluginManager.buildDynamicTools().firstOrNull { it.name == name }
        }
        bridgeToolNamesRef = {
            val names = LinkedHashSet<String>()
            toolRegistry.all().forEach { names += it.name }
            pluginManager.buildDynamicTools().forEach { names += it.name }
            names.toList()
        }
        containerScope.launch {
            settingsPrefs.settingsFlow.collect { snap ->
                cachedPhoneUseBlockedPackages = snap.phoneUseBlockedPackages
                cachedPhoneUseEnabled = snap.phoneUseEnabled
                cachedExecutionMode = ExecutionMode.fromKey(snap.executionMode)
                cachedPrivacyDirectories = snap.privacyDirectories
                floatingOverlayManager.setPersistentMode(snap.persistentFloatingIcon)
                shizukuManager.setEnabled(snap.shizukuEnabled)
            }
        }
    }
}
