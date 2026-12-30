package com.pocketagent.ui.chat

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.llm.ModelCapabilityCatalog
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.ResolvedModelCapabilities
import com.pocketagent.core.llm.ToolStepRecord
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.tools.system.TaskPlanPayload
import com.pocketagent.ui.browser.MiniBrowserOverlay
import com.pocketagent.ui.common.MarkdownText
import com.pocketagent.ui.common.ModelPickerDialog
import com.pocketagent.ui.common.PocketCatLogo
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketAgentTheme
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalTime
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val colors = PocketTheme.colors
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val modelMetadataCache by viewModel.modelMetadataCache.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val pendingApproval by viewModel.pendingApproval.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val miniBrowserState by viewModel.miniBrowserState.collectAsStateWithLifecycle()
    val speakingMessageId by viewModel.speakingMessageId.collectAsStateWithLifecycle()

    var activePopover by remember { mutableStateOf(ComposerPopover.NONE) }
    var composerHeightPx by remember { mutableIntStateOf(0) }
    var pickerProfile by remember { mutableStateOf<ModelProfile?>(null) }
    var pickerModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var pickerLoading by remember { mutableStateOf(false) }
    var pickerError by remember { mutableStateOf<String?>(null) }
    val currentExecutionMode = ExecutionMode.fromKey(settings.executionMode)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.attachDocumentUri(context, uri)
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.attachImageUris(context, uris)
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (success && file != null) {
            viewModel.attachCapturedImageFile(file)
        } else {
            file?.delete()
        }
    }

    var voiceHint by remember { mutableStateOf<String?>(null) }

    val speechActivityFallback = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = VoiceInputPolicy.extractBestTranscript(
                primary = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            )
            if (!spoken.isNullOrEmpty()) {
                viewModel.appendInputText(spoken)
                voiceHint = null
            } else {
                voiceHint = "未识别到语音内容"
            }
        }
    }

    val voiceController = remember(context) {
        VoiceInputController(
            context = context,
            onResult = { spoken ->
                viewModel.appendInputText(spoken)
                voiceHint = null
            },
            onError = { err -> voiceHint = err },
            onFallbackLaunchIntent = { intent ->
                runCatching { speechActivityFallback.launch(intent) }
                    .onFailure { voiceHint = "当前设备不支持语音识别" }
            }
        )
    }
    val isListeningVoice by voiceController.isListening.collectAsStateWithLifecycle()
    val partialVoiceText by voiceController.partialText.collectAsStateWithLifecycle()

    DisposableEffect(voiceController) {
        onDispose { voiceController.destroy() }
    }

    val recordAudioPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voiceHint = null
            voiceController.startListening()
        } else {
            voiceHint = "未授予录音权限，无法使用语音输入"
        }
    }

    LaunchedEffect(voiceHint) {
        if (voiceHint != null) {
            delay(4_000L)
            voiceHint = null
        }
    }

    val hasContent = state.messages.isNotEmpty() || pendingApproval != null
    val currentSessionTitle = remember(sessions, state.currentSessionId) {
        sessions.firstOrNull { it.id == state.currentSessionId }?.title
    }
    val profileCapabilities = remember(profiles, modelMetadataCache) {
        profiles.associate { prof -> prof.id to viewModel.resolveCapabilities(prof) }
    }
    val activeCapabilities = remember(activeProfile, profileCapabilities, modelMetadataCache) {
        activeProfile?.let { prof ->
            profileCapabilities[prof.id] ?: viewModel.resolveCapabilities(prof)
        }
    }
    val effectiveEffort = remember(settings.reasoningEffort, activeCapabilities, activeProfile) {
        val supported = activeCapabilities?.supportedReasoningEfforts
            ?: if (activeProfile?.type == ProviderType.LOCAL_ON_DEVICE) emptyList()
            else ModelCapabilityCatalog.ALL_EFFORTS
        ModelCapabilityCatalog.resolveEffectiveReasoningEffort(
            requested = settings.reasoningEffort,
            supportedEfforts = supported
        )
    }
    val resolvedModelMaxContext = activeCapabilities?.maxContextTokens
        ?: activeProfile?.capabilities?.maxContextTokens
        ?: 32_000
    val effectiveContextLimit = if (settings.contextLimitTokens > 0) {
        settings.contextLimitTokens.coerceIn(AppSettingsPrefs.MIN_CONTEXT_LIMIT_TOKENS, resolvedModelMaxContext)
    } else {
        resolvedModelMaxContext
    }
    val latestUsageMsg = remember(state.messages) {
        state.messages.lastOrNull { msg ->
            msg.role == "assistant" && (msg.uiMeta["usagePromptTokens"]?.toIntOrNull() ?: 0) > 0
        }
    }
    val usedContextTokens = remember(latestUsageMsg) {
        val meta = latestUsageMsg?.uiMeta ?: return@remember 0
        val last = meta["usageLastPromptTokens"]?.toIntOrNull() ?: 0
        if (last > 0) {
            last
        } else {
            val total = meta["usagePromptTokens"]?.toIntOrNull() ?: 0
            val calls = (meta["usageCalls"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
            if (total > 0) total / calls else 0
        }
    }
    val contextUsageFraction = if (effectiveContextLimit > 0 && usedContextTokens > 0) {
        (usedContextTokens.toFloat() / effectiveContextLimit.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val contextUsagePct = (contextUsageFraction * 100f).roundToInt()
    val latestCacheHitPct = remember(latestUsageMsg) {
        val meta = latestUsageMsg?.uiMeta ?: return@remember null
        val hit = meta["usageCacheHitTokens"]?.toIntOrNull() ?: -1
        if (hit < 0) return@remember null
        val miss = meta["usageCacheMissTokens"]?.toIntOrNull() ?: -1
        val prompt = meta["usagePromptTokens"]?.toIntOrNull() ?: 0
        val total = if (miss >= 0) hit + miss else prompt
        if (total > 0) ((hit * 100.0) / total).toInt().coerceIn(0, 100) else null
    }
    val openModelPicker: (ModelProfile, Boolean) -> Unit = { profile, forceRefresh ->
        pickerProfile = profile
        pickerModels = emptyList()
        pickerError = null
        pickerLoading = true
        scope.launch {
            val res = viewModel.fetchModelsForProfile(profile, forceRefresh = forceRefresh)
            res.fold(
                onSuccess = { pickerModels = it },
                onFailure = { pickerError = it.message ?: "拉取模型列表失败" }
            )
            pickerLoading = false
        }
    }

    val userItemHeights = remember(state.currentSessionId) { mutableStateMapOf<String, Int>() }
    var autoFollowBottom by remember(state.currentSessionId) { mutableStateOf(true) }
    val isNearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
            val total = info.totalItemsCount
            if (total == 0) return@derivedStateOf true
            lastVisible.index >= total - 1 &&
                (lastVisible.offset + lastVisible.size) <= (info.viewportEndOffset + 160)
        }
    }

    LaunchedEffect(listState, state.currentSessionId) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> autoFollowBottom = false
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    if (isNearBottom) autoFollowBottom = true
                }
            }
        }
    }

    val stickyPrompt by remember(state.messages, pendingApproval) {
        derivedStateOf {
            val msgs = state.messages
            if (msgs.isEmpty()) return@derivedStateOf null
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty()) return@derivedStateOf null
            val firstVisible = visible.first()
            val viewportHeight = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
            val maxMsgIdx = (firstVisible.index).coerceAtMost(msgs.lastIndex)
            val activeUserIdx = (maxMsgIdx downTo 0).firstOrNull { msgs[it].role == "user" }
                ?: return@derivedStateOf null
            val userMsg = msgs[activeUserIdx]
            if (userMsg.content.isBlank()) return@derivedStateOf null

            val userHeight = userItemHeights[userMsg.id]
                ?: visible.firstOrNull { it.index == activeUserIdx }?.size
                ?: 120
            val userScrolledPastTop = when {
                firstVisible.index > activeUserIdx -> true
                firstVisible.index == activeUserIdx -> (-firstVisible.offset) > (userHeight * 0.7f)
                else -> false
            }
            if (!userScrolledPastTop) return@derivedStateOf null

            val nextUserIdx = ((activeUserIdx + 1)..msgs.lastIndex).firstOrNull { msgs[it].role == "user" }
                ?: msgs.size
            val nextUserNearTop = visible.firstOrNull { it.index == nextUserIdx }?.let { item ->
                item.offset <= info.viewportStartOffset + (viewportHeight * 0.30f).toInt()
            } ?: false
            if (nextUserNearTop) return@derivedStateOf null

            val turnVisibleNonUser = visible.filter { it.index in (activeUserIdx + 1) until nextUserIdx }
            val turnHeight = userHeight + turnVisibleNonUser.sumOf { it.size }
            val exceedsViewport = turnHeight > viewportHeight ||
                (firstVisible.index in (activeUserIdx + 1) until nextUserIdx &&
                    (turnVisibleNonUser.lastOrNull()?.let { it.offset + it.size > info.viewportEndOffset } == true ||
                        nextUserIdx > activeUserIdx + 2))
            if (!exceedsViewport) return@derivedStateOf null

            StickyPromptState(index = activeUserIdx, text = userMsg.content)
        }
    }

    LaunchedEffect(state.messages.size) {
        if (!autoFollowBottom) return@LaunchedEffect
        val totalItems = state.messages.size
        if (totalItems > 0) {
            runCatching { listState.animateScrollToItem(totalItems - 1) }
        }
    }

    LaunchedEffect(state.messages.lastOrNull()?.content?.length, state.messages.lastOrNull()?.thinkingTrace?.size) {
        if (!autoFollowBottom || !state.isRunning) return@LaunchedEffect
        val totalItems = state.messages.size
        if (totalItems > 0) {
            runCatching { listState.scrollToItem(totalItems - 1, scrollOffset = Int.MAX_VALUE / 2) }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Minimal Top Bar (model switcher moved exclusively to Composer pill)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bg)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = onOpenDrawer,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.MenuLines,
                            contentDescription = "打开导航抽屉",
                            tint = colors.text,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Text(
                        text = if (hasContent) currentSessionTitle?.takeIf { it.isNotBlank() } ?: "新对话" else "",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp)
                    )

                    IconButton(
                        onClick = {
                            activePopover = ComposerPopover.NONE
                            viewModel.createNewSession()
                        },
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Compose,
                            contentDescription = "新建对话",
                            tint = colors.text,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                if (hasContent) {
                    HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)
                }
            }

        // Transient status banner
        AnimatedVisibility(visible = state.statusBanner != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
                color = colors.successSoft,
                border = BorderStroke(1.dp, colors.borderSoft)
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.statusBanner.orEmpty(),
                        fontSize = 12.sp,
                        color = colors.success,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { viewModel.dismissBanner() }, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            modifier = Modifier.size(15.dp),
                            tint = colors.success
                        )
                    }
                }
            }
        }

        // Message stream or Screen 1 Welcome
        if (!hasContent) {
            EmptyChatWelcome(modifier = Modifier.weight(1f))
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(state.messages, key = { _, m -> m.id }) { idx, msg ->
                        if (msg.role == "user") {
                            UserBubble(
                                text = msg.content,
                                imagePaths = msg.imagePaths,
                                modifier = Modifier.onSizeChanged { size ->
                                    if (size.height > 0) {
                                        userItemHeights[msg.id] = size.height
                                    }
                                }
                            )
                        } else if (msg.uiMeta["isCompactionSummary"] == "true") {
                            CompactionSummaryCard(msg = msg)
                        } else {
                            val precedingUserText = remember(state.messages, idx) {
                                (idx - 1 downTo 0)
                                    .firstOrNull { state.messages[it].role == "user" }
                                    ?.let { state.messages[it].content }
                            }
                            AssistantBlock(
                                msg = msg,
                                activeHint = if (msg.isStreaming) state.activeToolHint else null,
                                isSpeaking = speakingMessageId == msg.id,
                                onRevertBatch = { batchId -> viewModel.revertBatch(msg.id, batchId) },
                                onOpenFile = { path -> viewModel.openExportedFile(context, path) },
                                onShareFile = { path -> viewModel.shareExportedFile(context, path) },
                                onOpenBrowserUrl = { url -> viewModel.openMiniBrowser(url) },
                                onToggleSpeak = { viewModel.toggleSpeakMessage(msg.id, msg.content) },
                                onRetry = if (!state.isRunning && !precedingUserText.isNullOrBlank()) {
                                    {
                                        autoFollowBottom = true
                                        viewModel.sendMessage(precedingUserText)
                                    }
                                } else null,
                                onContinue = if (!state.isRunning &&
                                    idx == state.messages.lastIndex &&
                                    msg.uiMeta["stopReason"] in setOf("MAX_STEPS", "LOOP_BREAKER")
                                ) {
                                    {
                                        autoFollowBottom = true
                                        viewModel.sendMessage("请基于上面的进度继续完成任务。")
                                    }
                                } else null
                            )
                        }
                    }
                }

                // Sticky user prompt bar when a turn or expanded thinking process exceeds screen height
                androidx.compose.animation.AnimatedVisibility(
                    visible = stickyPrompt != null,
                    enter = fadeIn() + slideInVertically(initialOffsetY = { -it / 2 }),
                    exit = fadeOut() + slideOutVertically(targetOffsetY = { -it / 2 }),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    stickyPrompt?.let { current ->
                        StickyUserPromptBar(
                            text = current.text,
                            onClick = {
                                autoFollowBottom = false
                                scope.launch {
                                    runCatching {
                                        listState.animateScrollToItem(current.index, scrollOffset = 0)
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }

        // Permission banner anchored above composer (matching Screen 1)
        if (!state.hasAllFilesAccess) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                shape = RoundedCornerShape(14.dp),
                color = colors.surface2,
                border = BorderStroke(1.dp, colors.border)
            ) {
                Row(
                    modifier = Modifier.padding(start = 11.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = AppIcons.Shield,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "开启「所有文件访问」以解锁完整文件能力",
                        fontSize = 12.sp,
                        color = colors.text2,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "去授权",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accentStrong,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    runCatching { context.startActivity(intent) }.onFailure {
                                        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                    }
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Voice status hint
        AnimatedVisibility(visible = voiceHint != null || isListeningVoice) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
                color = if (isListeningVoice) colors.dangerSoft else colors.surface2
            ) {
                Text(
                    text = if (isListeningVoice) {
                        if (partialVoiceText.isNotBlank()) "正在聆听：$partialVoiceText"
                        else "正在聆听…（再次点击麦克风结束）"
                    } else {
                        voiceHint.orEmpty()
                    },
                    fontSize = 12.sp,
                    color = if (isListeningVoice) colors.danger else colors.text2,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // External-jump & general approval popup anchored directly above ComposerCard
        AnimatedVisibility(
            visible = pendingApproval != null,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 2 })
        ) {
            pendingApproval?.let { approval ->
                ApprovalCard(
                    approval = approval,
                    onDecision = { viewModel.submitApproval(approval.approvalId, it) },
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

            // Claude-style Composer Card with unified Model + Reasoning pill & Context Ring
            ComposerCard(
                text = state.inputText,
                pendingImages = state.pendingImages,
                isRunning = state.isRunning || state.isCompacting,
                isListeningVoice = isListeningVoice,
                activeProfile = activeProfile,
                reasoningEffort = effectiveEffort,
                contextLimitTokens = settings.contextLimitTokens,
                usedContextTokens = usedContextTokens,
                contextUsageFraction = contextUsageFraction,
                contextUsagePct = contextUsagePct,
                executionMode = currentExecutionMode,
                popover = activePopover,
                onMeasureHeight = { composerHeightPx = it },
                onTextChange = { viewModel.onInputChange(it) },
                onRemovePendingImage = { viewModel.removePendingImage(it) },
                onAttach = {
                    focusManager.clearFocus()
                    activePopover = if (activePopover == ComposerPopover.ATTACH_MENU) {
                        ComposerPopover.NONE
                    } else {
                        ComposerPopover.ATTACH_MENU
                    }
                },
                onModelPillClick = {
                    focusManager.clearFocus()
                    activePopover = if (activePopover == ComposerPopover.MODEL_AND_REASONING) {
                        ComposerPopover.NONE
                    } else {
                        ComposerPopover.MODEL_AND_REASONING
                    }
                },
                onContextPillClick = {
                    focusManager.clearFocus()
                    activePopover = if (activePopover == ComposerPopover.CONTEXT_WINDOW) {
                        ComposerPopover.NONE
                    } else {
                        ComposerPopover.CONTEXT_WINDOW
                    }
                },
                onModePillClick = {
                    focusManager.clearFocus()
                    activePopover = if (activePopover == ComposerPopover.EXECUTION_MODE) {
                        ComposerPopover.NONE
                    } else {
                        ComposerPopover.EXECUTION_MODE
                    }
                },
                onMicClick = {
                    activePopover = ComposerPopover.NONE
                    if (isListeningVoice) {
                        voiceController.stopListening()
                    } else {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            voiceHint = null
                            voiceController.startListening()
                        } else {
                            recordAudioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                },
                onSend = {
                    if (isListeningVoice) {
                        voiceController.stopListening()
                    }
                    activePopover = ComposerPopover.NONE
                    autoFollowBottom = true
                    viewModel.sendMessage()
                },
                onStop = { viewModel.stopRunning() }
            )
        }

        // Floating anchored popover directly above the ComposerCard
        val composerHeightDp = with(density) { composerHeightPx.toDp() }
        ComposerControlsPopoverOverlay(
            popover = activePopover,
            composerHeightDp = composerHeightDp,
            profiles = profiles,
            activeProfile = activeProfile,
            activeCapabilities = activeCapabilities,
            profileCapabilities = profileCapabilities,
            currentEffort = effectiveEffort ?: settings.reasoningEffort,
            currentContextLimit = settings.contextLimitTokens,
            usedContextTokens = usedContextTokens,
            effectiveContextLimit = effectiveContextLimit,
            latestCacheHitPct = latestCacheHitPct,
            autoCompactThresholdPct = settings.autoCompactThresholdPct,
            isRunning = state.isRunning,
            isCompacting = state.isCompacting,
            messageCount = state.messages.size,
            executionMode = currentExecutionMode,
            sandboxPath = viewModel.sandboxPath,
            onDismiss = {
                activePopover = ComposerPopover.NONE
            },
            onSelectProfile = { profile ->
                viewModel.switchProfile(profile.id)
            },
            onPickModel = { profile ->
                openModelPicker(profile, false)
            },
            onRefreshActiveModels = {
                activeProfile?.let { prof ->
                    if (prof.type != ProviderType.LOCAL_ON_DEVICE) {
                        openModelPicker(prof, true)
                    }
                }
            },
            onSelectEffort = { effort ->
                viewModel.setReasoningEffort(effort)
            },
            onSelectContextLimit = { tokens ->
                viewModel.setContextLimitTokens(tokens)
            },
            onSelectAutoCompactThreshold = { pct ->
                viewModel.setAutoCompactThresholdPct(pct)
            },
            onSelectExecutionMode = { mode ->
                viewModel.setExecutionMode(mode)
                activePopover = ComposerPopover.NONE
            },
            onCompactNow = {
                activePopover = ComposerPopover.NONE
                viewModel.compactCurrentSession(manual = true)
            },
            onPickImages = {
                activePopover = ComposerPopover.NONE
                imagePicker.launch("image/*")
            },
            onTakePhoto = {
                activePopover = ComposerPopover.NONE
                val target = ImageAttachmentHelper.createCameraCaptureTarget(context)
                if (target != null) {
                    pendingCameraFile = target.first
                    runCatching { cameraLauncher.launch(target.second) }.onFailure {
                        pendingCameraFile = null
                        target.first.delete()
                    }
                }
            },
            onPickFile = {
                activePopover = ComposerPopover.NONE
                docPicker.launch(arrayOf("*/*"))
            }
        )

        // Embedded interactive mini browser overlay (stays alive across hide/show)
        MiniBrowserOverlay(
            state = miniBrowserState,
            engine = viewModel.miniBrowserEngine,
            onClose = { viewModel.hideMiniBrowser() }
        )
    }

    pickerProfile?.let { targetProfile ->
        val pickerCapabilities = remember(pickerModels, targetProfile, modelMetadataCache) {
            pickerModels.associateWith { id ->
                viewModel.resolveCapabilitiesForModel(targetProfile, id)
            }
        }
        ModelPickerDialog(
            title = "选择模型 · ${targetProfile.name}",
            currentModelId = targetProfile.modelId,
            models = pickerModels,
            isLoading = pickerLoading,
            errorMessage = pickerError,
            modelCapabilities = pickerCapabilities,
            onRefresh = {
                pickerLoading = true
                pickerError = null
                scope.launch {
                    val res = viewModel.fetchModelsForProfile(targetProfile, forceRefresh = true)
                    res.fold(
                        onSuccess = { pickerModels = it },
                        onFailure = { pickerError = it.message ?: "拉取模型列表失败" }
                    )
                    pickerLoading = false
                }
            },
            onSelect = { selected ->
                viewModel.updateProfileModel(targetProfile.id, selected)
                pickerProfile = null
            },
            onDismiss = { pickerProfile = null }
        )
    }
}

@Composable
private fun EmptyChatWelcome(
    modifier: Modifier = Modifier
) {
    val colors = PocketTheme.colors
    val greeting = remember {
        val h = LocalTime.now().hour
        when {
            h < 5 || h >= 22 -> "夜深了，有什么要我做的？"
            h < 12 -> "早上好，今天想先处理什么？"
            h < 14 -> "中午好，有什么要交给我？"
            h < 18 -> "下午好，随时可以开始"
            else -> "晚上好，需要我整理些什么？"
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            PocketCatLogo(size = 52.dp)
            Text(
                text = greeting,
                fontFamily = FontFamily.Serif,
                fontSize = 26.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 35.sp,
                color = colors.text,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ComposerCard(
    text: String,
    pendingImages: List<String>,
    isRunning: Boolean,
    isListeningVoice: Boolean,
    activeProfile: ModelProfile?,
    reasoningEffort: String?,
    contextLimitTokens: Int,
    usedContextTokens: Int,
    contextUsageFraction: Float,
    contextUsagePct: Int,
    executionMode: ExecutionMode,
    popover: ComposerPopover,
    onMeasureHeight: (Int) -> Unit,
    onTextChange: (String) -> Unit,
    onRemovePendingImage: (String) -> Unit,
    onAttach: () -> Unit,
    onModelPillClick: () -> Unit,
    onContextPillClick: () -> Unit,
    onModePillClick: () -> Unit,
    onMicClick: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    val colors = PocketTheme.colors
    var isFocused by remember { mutableStateOf(false) }
    val canSend = text.isNotBlank() || pendingImages.isNotEmpty()
    val modelPopoverOpen = popover == ComposerPopover.MODEL_AND_REASONING
    val contextPopoverOpen = popover == ComposerPopover.CONTEXT_WINDOW
    val chevronRotation by animateFloatAsState(
        targetValue = if (modelPopoverOpen) 180f else 0f,
        label = "composer_model_chevron"
    )

    val topBarBg = if (colors.isDark) Color(0xFF262624) else colors.surface2

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { onMeasureHeight(it.height) }
            .background(colors.bg)
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, if (isFocused) colors.accent else colors.border)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Top control bar (slightly darker same-tone strip for model switcher & context ring)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(topBarBg)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Unified [ Model · 推理等级 ⌄ ] pill
                    val isLocal = activeProfile?.type == ProviderType.LOCAL_ON_DEVICE
                    val isLan = activeProfile != null && !isLocal && (
                        activeProfile.baseUrl?.contains("127.0.0.1") == true ||
                            activeProfile.baseUrl?.contains("192.168.") == true ||
                            activeProfile.baseUrl?.contains("localhost") == true
                        )
                    val isDeepSeek = activeProfile?.let {
                        it.name.contains("deepseek", ignoreCase = true) ||
                            it.modelId.contains("deepseek", ignoreCase = true)
                    } == true
                    val dotColor = when {
                        isLocal -> colors.localFg
                        isLan -> colors.olFg
                        isDeepSeek -> colors.dsFg
                        activeProfile != null -> colors.oaiFg
                        else -> colors.text3
                    }
                    val pillModelLabel = when {
                        activeProfile == null -> "未配置"
                        isLocal -> activeProfile.name
                        else -> activeProfile.modelId.ifBlank { activeProfile.name }
                    }
                    val effortLabel = reasoningEffort?.let { reasoningShortLabel(it) }
                    val effortTint = reasoningEffort?.let { reasoningTintColor(it, colors.isDark) }
                    val pillBg = when {
                        modelPopoverOpen && colors.isDark -> Color(0xFF34333C)
                        else -> colors.surface
                    }
                    val pillBorder = when {
                        modelPopoverOpen && colors.isDark -> Color(0xFF5D577A)
                        modelPopoverOpen -> colors.accent.copy(alpha = 0.55f)
                        else -> colors.border
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .height(30.dp)
                            .clip(CircleShape)
                            .background(pillBg)
                            .border(1.dp, pillBorder, CircleShape)
                            .clickable(onClick = onModelPillClick)
                            .padding(horizontal = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Text(
                            text = pillModelLabel,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (effortLabel != null && effortTint != null) {
                            Text(
                                text = effortLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = effortTint,
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = AppIcons.ChevronDown,
                            contentDescription = "切换模型与推理等级",
                            tint = colors.text3,
                            modifier = Modifier
                                .size(12.dp)
                                .rotate(chevronRotation)
                        )
                    }

                    // Compact [ ◔ XX% ] context ring pill
                    val isContextCustom = contextLimitTokens > 0
                    val ringPillLabel = when {
                        usedContextTokens > 0 -> "${contextUsagePct}%"
                        isContextCustom -> formatWindowLimit(contextLimitTokens)
                        else -> "窗口"
                    }
                    val ringBg = when {
                        contextPopoverOpen && colors.isDark -> Color(0xFF2B2B33)
                        contextPopoverOpen -> colors.surface2
                        isContextCustom -> colors.accentSoft.copy(alpha = if (colors.isDark) 0.55f else 0.7f)
                        else -> colors.surface.copy(alpha = if (colors.isDark) 0.72f else 0.85f)
                    }
                    val ringBorder = when {
                        contextPopoverOpen -> colors.accent.copy(alpha = 0.55f)
                        isContextCustom -> colors.accent.copy(alpha = 0.45f)
                        else -> colors.border
                    }
                    Row(
                        modifier = Modifier
                            .height(30.dp)
                            .clip(CircleShape)
                            .background(ringBg)
                            .border(1.dp, ringBorder, CircleShape)
                            .clickable(onClick = onContextPillClick)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ContextUsageRing(
                            fraction = contextUsageFraction,
                            size = 14.dp,
                            highlightAccent = isContextCustom
                        )
                        Text(
                            text = ringPillLabel,
                            fontSize = 11.sp,
                            fontWeight = if (isContextCustom || usedContextTokens > 0) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isContextCustom && usedContextTokens <= 0) colors.accentStrong else colors.text2,
                            maxLines = 1
                        )
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 11.dp, top = 11.dp, bottom = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (pendingImages.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pendingImages.forEach { path ->
                                Box(modifier = Modifier.size(56.dp)) {
                                    AsyncThumbnailImage(
                                        path = path,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(RoundedCornerShape(10.dp))
                                            .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(2.dp)
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.65f))
                                            .clickable { onRemovePendingImage(path) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "移除图片",
                                            tint = Color.White,
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .padding(horizontal = 2.dp)
                    ) {
                        if (text.isEmpty()) {
                            Text(
                                text = if (isRunning) "补充指令或随时打断…" else "给 PocketAgent 发消息…",
                                fontSize = 15.sp,
                                color = colors.text3
                            )
                        }
                        BasicTextField(
                            value = text,
                            onValueChange = onTextChange,
                            maxLines = 5,
                            textStyle = TextStyle(
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                color = colors.text
                            ),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .onFocusChanged { isFocused = it.isFocused }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // Attach (+)
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .border(1.dp, colors.border, CircleShape)
                                .clickable(enabled = !isRunning, onClick = onAttach),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = AppIcons.Plus,
                                contentDescription = "添加附件",
                                tint = colors.text2,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        // Compact [ 🛡 自动 ] execution mode shield pill
                        val modePopoverOpen = popover == ComposerPopover.EXECUTION_MODE
                        val isUnrestricted = executionMode == ExecutionMode.UNRESTRICTED
                        val modeTint = when {
                            isUnrestricted -> colors.danger
                            executionMode == ExecutionMode.CHAT_READ_ONLY -> colors.text2
                            executionMode == ExecutionMode.SANDBOX_ASK_OUTSIDE -> colors.accentStrong
                            else -> colors.text2
                        }
                        val modeBg = when {
                            isUnrestricted -> colors.dangerSoft.copy(alpha = if (colors.isDark) 0.72f else 0.85f)
                            modePopoverOpen -> colors.surface2
                            executionMode == ExecutionMode.SANDBOX_ASK_OUTSIDE -> colors.accentSoft.copy(alpha = 0.55f)
                            else -> Color.Transparent
                        }
                        val modeBorder = when {
                            isUnrestricted -> colors.danger.copy(alpha = 0.55f)
                            modePopoverOpen -> colors.accent.copy(alpha = 0.55f)
                            else -> colors.border
                        }
                        Row(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(CircleShape)
                                .background(modeBg)
                                .border(1.dp, modeBorder, CircleShape)
                                .clickable(onClick = onModePillClick)
                                .padding(horizontal = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.Shield,
                                contentDescription = "执行权限档位",
                                tint = modeTint,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = executionMode.shortLabel,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = modeTint,
                                maxLines = 1
                            )
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        // Mic
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(if (isListeningVoice) colors.dangerSoft else Color.Transparent)
                                .clickable(enabled = !isRunning, onClick = onMicClick),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = AppIcons.Mic,
                                contentDescription = if (isListeningVoice) "停止录音" else "语音输入",
                                tint = if (isListeningVoice) colors.danger else colors.text2,
                                modifier = Modifier.size(17.dp)
                            )
                        }

                        // Send / Stop
                        val btnBg = when {
                            isRunning -> colors.text
                            canSend -> colors.accent
                            else -> colors.sendDisabled
                        }
                        val btnFg = when {
                            isRunning -> colors.bg
                            canSend -> Color.White
                            else -> colors.sendDisabledFg
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(btnBg)
                                .clickable(enabled = isRunning || canSend) {
                                    if (isRunning) onStop() else onSend()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isRunning) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(RoundedCornerShape(2.5.dp))
                                        .background(btnFg)
                                )
                            } else {
                                Icon(
                                    imageVector = AppIcons.ArrowUp,
                                    contentDescription = "发送",
                                    tint = btnFg,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AsyncThumbnailImage(
    path: String,
    modifier: Modifier = Modifier
) {
    val colors = PocketTheme.colors
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = path) {
        value = withContext(Dispatchers.IO) {
            ImageAttachmentHelper.decodeThumbnailBitmap(path)
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "附件图片",
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(colors.surface2),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = AppIcons.Document,
                contentDescription = null,
                tint = colors.text3,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun UserBubble(
    text: String,
    imagePaths: List<String> = emptyList(),
    modifier: Modifier = Modifier
) {
    val colors = PocketTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (imagePaths.isNotEmpty()) {
            val thumbSize = if (imagePaths.size == 1) 140.dp else 88.dp
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                imagePaths.forEach { path ->
                    AsyncThumbnailImage(
                        path = path,
                        modifier = Modifier
                            .size(thumbSize)
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, colors.borderSoft, RoundedCornerShape(14.dp))
                    )
                }
            }
        }
        Surface(
            color = colors.userBubble,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, colors.borderSoft),
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            SelectionContainer {
                Text(
                    text = text,
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    color = colors.text,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                )
            }
        }
    }
}

private data class StickyPromptState(
    val index: Int,
    val text: String
)

@Composable
private fun StickyUserPromptBar(
    text: String,
    onClick: () -> Unit
) {
    val colors = PocketTheme.colors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = colors.surface.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, colors.border),
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(22.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(colors.accent)
            )
            Text(
                text = text,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
                color = colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(colors.surface2),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.ArrowUp,
                    contentDescription = "回到提问",
                    tint = colors.accentStrong,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

@Composable
private fun CompactionSummaryCard(msg: ChatUiMessage) {
    val colors = PocketTheme.colors
    var expanded by remember(msg.id) { mutableStateOf(false) }
    val count = msg.uiMeta["compactedCount"]?.toIntOrNull() ?: 0
    val saved = msg.uiMeta["savedTokens"]?.toIntOrNull() ?: 0
    val headerLabel = buildString {
        append("上下文已压缩")
        if (count > 0) append(" · 合并 $count 条")
        if (saved > 0) append(" · 省约 ${formatCompactTokens(saved)} Tokens")
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(12.dp),
        color = colors.surface2.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, colors.borderSoft)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = AppIcons.History,
                    contentDescription = null,
                    tint = colors.accentStrong,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = headerLabel,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.text2,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (expanded) "收起" else "查看摘要",
                    fontSize = 11.sp,
                    color = colors.accentStrong
                )
            }
            AnimatedVisibility(visible = expanded) {
                MarkdownText(
                    text = msg.content,
                    color = colors.text2,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun AssistantBlock(
    msg: ChatUiMessage,
    activeHint: String?,
    isSpeaking: Boolean,
    onRevertBatch: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onShareFile: (String) -> Unit,
    onOpenBrowserUrl: (String) -> Unit,
    onToggleSpeak: () -> Unit,
    onRetry: (() -> Unit)?,
    onContinue: (() -> Unit)? = null
) {
    val colors = PocketTheme.colors
    val clipboard = LocalClipboardManager.current
    var copiedMsg by remember(msg.id) { mutableStateOf(false) }
    LaunchedEffect(copiedMsg) {
        if (copiedMsg) {
            delay(1_500L)
            copiedMsg = false
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Unified collapsible thinking process (interleaving thoughts & tool calls in arrival order)
        val displayTrace = remember(msg.thinkingTrace, msg.reasoning, msg.toolSteps) {
            if (msg.thinkingTrace.isNotEmpty()) {
                msg.thinkingTrace
            } else {
                buildFallbackThinkingTrace(msg.reasoning, msg.toolSteps)
            }
        }
        if (displayTrace.isNotEmpty()) {
            ThinkingProcessBlock(
                trace = displayTrace,
                isStreaming = msg.isStreaming,
                activeHint = if (msg.isStreaming) activeHint else null,
                workDurationMs = msg.uiMeta["workDurationMs"]?.toLongOrNull()
            )
        }

        // Explicit Task Plan / Checklist Card
        val planJson = msg.uiMeta["taskPlanJson"]
        if (!planJson.isNullOrBlank()) {
            TaskPlanCard(planJson = planJson)
        }

        // Bubble-less Markdown Prose directly on warm paper canvas
        if (msg.content.isNotBlank()) {
            MarkdownText(
                text = msg.content,
                color = colors.text,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Exported File Card
        val exportedPath = msg.uiMeta["exportedPath"]
        if (!msg.isStreaming && exportedPath != null) {
            ExportedFileCard(
                path = exportedPath,
                onOpen = { onOpenFile(exportedPath) },
                onShare = { onShareFile(exportedPath) }
            )
        }

        // Embedded Mini Browser Card
        val browserUrl = msg.uiMeta["browserUrl"]
        if (!msg.isStreaming && !browserUrl.isNullOrBlank()) {
            MiniBrowserLinkCard(
                title = msg.uiMeta["browserTitle"] ?: browserUrl,
                url = browserUrl,
                onOpen = { onOpenBrowserUrl(browserUrl) }
            )
        }

        // Undo Batch pill
        val batchId = msg.uiMeta["undoBatchId"]
        val reverted = msg.uiMeta["undoReverted"] == "true"
        if (!msg.isStreaming && batchId != null) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .border(1.dp, colors.border, RoundedCornerShape(9.dp))
                    .background(if (reverted) Color.Transparent else colors.surface)
                    .clickable(enabled = !reverted) { onRevertBatch(batchId) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = AppIcons.Undo,
                    contentDescription = null,
                    tint = if (reverted) colors.text3 else colors.accentStrong,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = if (reverted) "已撤销本次整理" else "一键撤销本次整理",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (reverted) colors.text3 else colors.text
                )
            }
        }

        // Graceful stop status & continue pill
        val stopReason = msg.uiMeta["stopReason"]
        if (!msg.isStreaming && (stopReason == "MAX_STEPS" || stopReason == "LOOP_BREAKER")) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .border(1.dp, colors.border, RoundedCornerShape(9.dp))
                    .background(colors.surface)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (stopReason == "MAX_STEPS") {
                        "已达本轮步数上限，进度已保留"
                    } else {
                        "已自动暂停防循环，进度已保留"
                    },
                    fontSize = 11.5.sp,
                    color = colors.text2
                )
                if (onContinue != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(colors.accentSoft)
                            .clickable(onClick = onContinue)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "继续执行",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.accentStrong
                        )
                    }
                }
            }
        }

        // Streaming indicator
        if (msg.isStreaming) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 2.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 2.dp,
                    color = colors.accent
                )
                Text(
                    text = activeHint ?: "生成中…",
                    fontSize = 12.5.sp,
                    color = colors.text2
                )
            }
        }

        // Quiet action icons + token/cache usage caption
        if (!msg.isStreaming) {
            val canCopy = msg.content.isNotBlank()
            if (canCopy || onRetry != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (canCopy) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .clickable(onClick = onToggleSpeak),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isSpeaking) AppIcons.Stop else AppIcons.Volume,
                                contentDescription = if (isSpeaking) "停止朗读" else "语音朗读",
                                tint = if (isSpeaking) colors.accentStrong else colors.text3,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .clickable {
                                    clipboard.setText(AnnotatedString(msg.content))
                                    copiedMsg = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (copiedMsg) AppIcons.Check else AppIcons.Copy,
                                contentDescription = if (copiedMsg) "已复制" else "复制",
                                tint = if (copiedMsg) colors.success else colors.text3,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    if (onRetry != null) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .clickable(onClick = onRetry),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = AppIcons.Retry,
                                contentDescription = "重试",
                                tint = colors.text3,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            val usagePrompt = msg.uiMeta["usagePromptTokens"]?.toIntOrNull() ?: 0
            val usageCompletion = msg.uiMeta["usageCompletionTokens"]?.toIntOrNull() ?: 0
            val usageCalls = msg.uiMeta["usageCalls"]?.toIntOrNull() ?: 1
            val usageCacheHit = msg.uiMeta["usageCacheHitTokens"]?.toIntOrNull() ?: -1
            val usageCacheMiss = msg.uiMeta["usageCacheMissTokens"]?.toIntOrNull() ?: -1
            val usageText = if (usagePrompt > 0) {
                val cacheTotal = if (usageCacheHit >= 0) {
                    if (usageCacheMiss >= 0) usageCacheHit + usageCacheMiss else usagePrompt
                } else 0
                val callsSuffix = if (usageCalls > 1) " · ${usageCalls}次" else ""
                if (usageCacheHit >= 0 && cacheTotal > 0) {
                    val pct = ((usageCacheHit * 100.0) / cacheTotal).toInt().coerceIn(0, 100)
                    "输入 ${formatCompactTokens(usagePrompt)} · 缓存命中 $pct% (${formatCompactTokens(usageCacheHit)}/${formatCompactTokens(cacheTotal)}) · 输出 ${formatCompactTokens(usageCompletion)}$callsSuffix"
                } else {
                    "输入 ${formatCompactTokens(usagePrompt)} · 输出 ${formatCompactTokens(usageCompletion)}$callsSuffix"
                }
            } else {
                null
            }
            val modelName = msg.uiMeta["modelName"]?.trim()?.takeIf { it.isNotEmpty() }
            val rawEffort = msg.uiMeta["reasoningEffort"]?.trim()?.lowercase()
            val modelTagText = formatMessageModelTag(modelName, rawEffort)
            if (usageText != null || modelTagText != null) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (usageText != null) {
                        Text(
                            text = usageText,
                            fontSize = 11.sp,
                            color = colors.text3,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                    }
                    if (modelTagText != null && modelName != null) {
                        val thinkLabel = formatReasoningEffortLabel(rawEffort)
                        val thinkTint = reasoningTintColor(rawEffort.orEmpty(), colors.isDark)
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterVertically)
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.surface2)
                                .border(0.8.dp, colors.borderSoft, RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = buildAnnotatedString {
                                    withStyle(SpanStyle(color = colors.text3)) { append("使用了 ") }
                                    withStyle(SpanStyle(color = colors.text2, fontWeight = FontWeight.Medium)) { append(modelName) }
                                    withStyle(SpanStyle(color = colors.text3)) { append(" 模型，思考强度 ") }
                                    withStyle(SpanStyle(color = thinkTint, fontWeight = FontWeight.Medium)) { append(thinkLabel) }
                                },
                                fontSize = 10.5.sp,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThinkingProcessBlock(
    trace: List<ThinkingTraceItem>,
    isStreaming: Boolean,
    activeHint: String?,
    workDurationMs: Long? = null
) {
    val colors = PocketTheme.colors
    var expanded by remember { mutableStateOf(false) }
    var detailsExpanded by remember { mutableStateOf(true) }
    var expandedThoughtIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedToolCallIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        label = "thinking_process_chevron"
    )
    val categoryChevronRotation by animateFloatAsState(
        targetValue = if (detailsExpanded) 90f else 0f,
        label = "thinking_category_chevron"
    )
    val toolCalls = remember(trace) {
        trace.filterIsInstance<ThinkingTraceItem.ToolCall>()
    }
    val runningTool = remember(toolCalls) {
        toolCalls.lastOrNull { it.isRunning }
    }
    val categorySummary = remember(toolCalls) {
        summarizeToolCategories(toolCalls)
    }
    val headerText = remember(trace.size, isStreaming, activeHint, toolCalls.size, runningTool?.callId, workDurationMs) {
        when {
            isStreaming && runningTool != null -> {
                val rd = formatToolRowDisplay(runningTool, isRunning = true)
                listOfNotNull(rd.verb, rd.badge, rd.subject.takeIf { it.isNotBlank() }).joinToString(" ") + "…"
            }
            isStreaming && !activeHint.isNullOrBlank() -> activeHint
            isStreaming -> "思考中…"
            workDurationMs != null && workDurationMs > 0L -> "已工作 ${formatWorkDuration(workDurationMs)}"
            toolCalls.isNotEmpty() -> "思考过程 · ${toolCalls.size} 步"
            else -> "思考过程"
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // Level 1: Total work duration / live status header
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 2.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (isStreaming) {
                CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 1.6.dp,
                    color = colors.accent
                )
            } else {
                Icon(
                    imageVector = AppIcons.Sparkle,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = headerText,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = colors.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Icon(
                imageVector = AppIcons.ChevronRight,
                contentDescription = null,
                tint = colors.text3,
                modifier = Modifier
                    .size(13.dp)
                    .rotate(chevronRotation)
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, top = 2.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                // Level 2: Category intent summary row
                if (categorySummary.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { detailsExpanded = !detailsExpanded }
                            .padding(horizontal = 4.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = categorySummary,
                            fontSize = 11.5.sp,
                            color = colors.text3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Icon(
                            imageVector = AppIcons.ChevronRight,
                            contentDescription = null,
                            tint = colors.text3,
                            modifier = Modifier
                                .size(12.dp)
                                .rotate(categoryChevronRotation)
                        )
                    }
                }

                // Level 3: Borderless progressive-disclosure timeline items
                AnimatedVisibility(visible = categorySummary.isBlank() || detailsExpanded) {
                    val railColor = colors.borderSoft
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, top = 2.dp)
                            .drawBehind {
                                drawRect(
                                    color = railColor,
                                    topLeft = Offset.Zero,
                                    size = Size(1.5.dp.toPx(), size.height)
                                )
                            }
                            .padding(start = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        trace.forEachIndexed { idx, item ->
                            when (item) {
                                is ThinkingTraceItem.Thought -> {
                                    if (item.text.isNotBlank()) {
                                        val isActiveThought = isStreaming && idx == trace.lastIndex
                                        val thoughtOpen = item.id in expandedThoughtIds
                                        val durText = formatThoughtDuration(item.durationMs)
                                        val thoughtLabel = when {
                                            isActiveThought -> "思考中…"
                                            durText.isNotEmpty() -> "思考了 $durText"
                                            else -> "思考片段"
                                        }
                                        val thoughtChevron by animateFloatAsState(
                                            targetValue = if (thoughtOpen) 90f else 0f,
                                            label = "thought_chevron_${item.id}"
                                        )
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            Row(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        expandedThoughtIds = if (thoughtOpen) {
                                                            expandedThoughtIds - item.id
                                                        } else {
                                                            expandedThoughtIds + item.id
                                                        }
                                                    }
                                                    .padding(horizontal = 2.dp, vertical = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Icon(
                                                    imageVector = AppIcons.Sparkle,
                                                    contentDescription = null,
                                                    tint = colors.accent,
                                                    modifier = Modifier.size(11.dp)
                                                )
                                                Text(
                                                    text = thoughtLabel,
                                                    fontSize = 12.sp,
                                                    color = colors.text2,
                                                    maxLines = 1
                                                )
                                                Icon(
                                                    imageVector = AppIcons.ChevronRight,
                                                    contentDescription = null,
                                                    tint = colors.text3,
                                                    modifier = Modifier
                                                        .size(11.dp)
                                                        .rotate(thoughtChevron)
                                                )
                                            }
                                            AnimatedVisibility(visible = thoughtOpen) {
                                                val thoughtRail = colors.border
                                                SelectionContainer {
                                                    Text(
                                                        text = item.text,
                                                        fontSize = 12.sp,
                                                        lineHeight = 18.sp,
                                                        fontStyle = FontStyle.Italic,
                                                        color = colors.text2,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(start = 6.dp, top = 2.dp, bottom = 4.dp)
                                                            .drawBehind {
                                                                drawRect(
                                                                    color = thoughtRail,
                                                                    topLeft = Offset.Zero,
                                                                    size = Size(2.dp.toPx(), size.height)
                                                                )
                                                            }
                                                            .padding(start = 10.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                is ThinkingTraceItem.ToolCall -> {
                                    val itemRunning = isStreaming && item.isRunning
                                    val rowOpen = item.callId in expandedToolCallIds
                                    val display = remember(item.toolName, item.argumentsJson, item.summary, itemRunning) {
                                        formatToolRowDisplay(item, itemRunning)
                                    }
                                    val toolChevron by animateFloatAsState(
                                        targetValue = if (rowOpen) 90f else 0f,
                                        label = "tool_chevron_${item.callId}"
                                    )
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable {
                                                    expandedToolCallIds = if (rowOpen) {
                                                        expandedToolCallIds - item.callId
                                                    } else {
                                                        expandedToolCallIds + item.callId
                                                    }
                                                }
                                                .padding(horizontal = 2.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Text(
                                                text = display.verb,
                                                fontSize = 12.sp,
                                                color = colors.text3,
                                                maxLines = 1
                                            )
                                            if (!display.badge.isNullOrBlank()) {
                                                Text(
                                                    text = display.badge,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = colors.text,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(5.dp))
                                                        .background(colors.surface2)
                                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                            if (display.subject.isNotBlank()) {
                                                Text(
                                                    text = display.subject,
                                                    fontSize = 12.sp,
                                                    color = colors.text2,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                            }
                                            when {
                                                itemRunning -> CircularProgressIndicator(
                                                    modifier = Modifier.size(11.dp),
                                                    strokeWidth = 1.5.dp,
                                                    color = colors.accent
                                                )
                                                !item.success -> Icon(
                                                    imageVector = Icons.Rounded.Close,
                                                    contentDescription = "失败",
                                                    tint = colors.danger,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                            }
                                            Icon(
                                                imageVector = AppIcons.ChevronRight,
                                                contentDescription = null,
                                                tint = colors.text3,
                                                modifier = Modifier
                                                    .size(11.dp)
                                                    .rotate(toolChevron)
                                            )
                                        }
                                        AnimatedVisibility(visible = rowOpen) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(start = 6.dp, top = 2.dp, bottom = 5.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(colors.codeBg)
                                                    .padding(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = item.toolName,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.text2
                                                    )
                                                    if (!itemRunning && item.durationMs > 0L) {
                                                        Text(
                                                            text = "${item.durationMs}ms",
                                                            fontFamily = FontFamily.Monospace,
                                                            fontSize = 9.5.sp,
                                                            color = colors.text3
                                                        )
                                                    }
                                                }
                                                if (item.argumentsJson.isNotBlank()) {
                                                    Text(
                                                        text = "参数",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.text3
                                                    )
                                                    SelectionContainer {
                                                        Text(
                                                            text = item.argumentsJson,
                                                            fontFamily = FontFamily.Monospace,
                                                            fontSize = 10.sp,
                                                            lineHeight = 14.5.sp,
                                                            color = colors.text2,
                                                            maxLines = 6,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                                if (item.outputPreview.isNotBlank()) {
                                                    Text(
                                                        text = "结果",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.text3
                                                    )
                                                    SelectionContainer {
                                                        Text(
                                                            text = item.outputPreview,
                                                            fontFamily = FontFamily.Monospace,
                                                            fontSize = 10.sp,
                                                            lineHeight = 14.5.sp,
                                                            color = colors.text2,
                                                            maxLines = 8,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportedFileCard(
    path: String,
    onOpen: () -> Unit,
    onShare: () -> Unit
) {
    val colors = PocketTheme.colors
    val file = remember(path) { File(path) }
    val sizeLabel = remember(path) {
        if (file.exists()) {
            val kb = (file.length() / 1024.0).coerceAtLeast(0.1)
            if (kb >= 1024.0) String.format(Locale.US, "%.1f MB · 已导出", kb / 1024.0)
            else String.format(Locale.US, "%.0f KB · 已导出", kb)
        } else {
            "已导出"
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(13.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.successSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.Document,
                    contentDescription = null,
                    tint = colors.success,
                    modifier = Modifier.size(17.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.name,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = sizeLabel,
                    fontSize = 11.sp,
                    color = colors.text3
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                        .background(colors.bg)
                        .clickable(onClick = onOpen)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text("打开", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.text)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                        .background(colors.bg)
                        .clickable(onClick = onShare)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text("分享", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.text)
                }
            }
        }
    }
}

@Composable
private fun MiniBrowserLinkCard(
    title: String,
    url: String,
    onOpen: () -> Unit
) {
    val colors = PocketTheme.colors
    val domain = remember(url) {
        runCatching { Uri.parse(url).host.orEmpty() }
            .getOrDefault("")
            .ifBlank { url }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(13.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.Globe,
                    contentDescription = null,
                    tint = colors.accentStrong,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$domain · 内置浏览器",
                    fontSize = 11.sp,
                    color = colors.text3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                    .background(colors.bg)
                    .clickable(onClick = onOpen)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text("打开浏览", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.text)
            }
        }
    }
}

@Composable
private fun TaskPlanCard(planJson: String) {
    val colors = PocketTheme.colors
    val payload = remember(planJson) {
        runCatching {
            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                .decodeFromString<TaskPlanPayload>(planJson)
        }.getOrNull()
    } ?: return
    var expanded by remember(planJson) { mutableStateOf(true) }
    val doneCount = payload.steps.count { it.status == "done" }
    val totalCount = payload.steps.size.coerceAtLeast(1)
    val fraction = doneCount.toFloat() / totalCount.toFloat()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(13.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = payload.goal,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "$doneCount/$totalCount",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accentStrong
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(colors.surface2)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(99.dp))
                        .background(colors.accent)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 2.dp)) {
                    payload.steps.forEach { step ->
                        val (mark, tint) = when (step.status) {
                            "done" -> "✓" to colors.success
                            "in_progress" -> "●" to colors.accentStrong
                            "failed" -> "!" to colors.danger
                            else -> "○" to colors.text3
                        }
                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(mark, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = tint)
                            Text(
                                text = step.title,
                                fontSize = 12.sp,
                                color = if (step.status == "done") colors.text2 else colors.text
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview(name = "Welcome Light", showBackground = true, widthDp = 390, heightDp = 760)
@Preview(
    name = "Welcome Dark",
    showBackground = true,
    widthDp = 390,
    heightDp = 760,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Composable
fun ChatWelcomeAndComposerPreview() {
    PocketAgentTheme {
        Surface(color = PocketTheme.colors.bg) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 12.dp)
            ) {
                EmptyChatWelcome(modifier = Modifier.weight(1f))
                ComposerCard(
                    text = "",
                    pendingImages = emptyList(),
                    isRunning = false,
                    isListeningVoice = false,
                    activeProfile = ModelProfile(
                        id = "preview",
                        name = "DeepSeek-R1",
                        type = ProviderType.OPENAI_COMPATIBLE,
                        modelId = "deepseek-reasoner"
                    ),
                    reasoningEffort = null,
                    contextLimitTokens = 64_000,
                    usedContextTokens = 4_800,
                    contextUsageFraction = 0.075f,
                    contextUsagePct = 8,
                    executionMode = ExecutionMode.CHAT_READ_ONLY,
                    popover = ComposerPopover.NONE,
                    onMeasureHeight = {},
                    onTextChange = {},
                    onRemovePendingImage = {},
                    onAttach = {},
                    onModelPillClick = {},
                    onContextPillClick = {},
                    onModePillClick = {},
                    onMicClick = {},
                    onSend = {},
                    onStop = {}
                )
            }
        }
    }
}

@Preview(name = "Chat Light", showBackground = true, widthDp = 390, heightDp = 760)
@Composable
fun ChatConversationPreview() {
    PocketAgentTheme(darkTheme = false) {
        Surface(color = PocketTheme.colors.bg) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                UserBubble(text = "帮我整理一下今天的待办清单")
                AssistantBlock(
                    msg = ChatUiMessage(
                        id = "preview_assistant_1",
                        role = "assistant",
                        content = "好的，今天可以按以下顺序推进：\n\n- **上午**：完成方案评审并确认接口字段\n- **下午**：整理周会纪要，跟进测试反馈\n- **傍晚**：备份重要文档并检查明天日程",
                        isStreaming = false
                    ),
                    activeHint = null,
                    isSpeaking = false,
                    onRevertBatch = {},
                    onOpenFile = {},
                    onShareFile = {},
                    onOpenBrowserUrl = {},
                    onToggleSpeak = {},
                    onRetry = {}
                )
                Spacer(modifier = Modifier.weight(1f))
                ComposerCard(
                    text = "继续补充下午会议提醒",
                    pendingImages = emptyList(),
                    isRunning = false,
                    isListeningVoice = false,
                    activeProfile = ModelProfile(
                        id = "preview",
                        name = "DeepSeek-R1",
                        type = ProviderType.OPENAI_COMPATIBLE,
                        modelId = "deepseek-reasoner"
                    ),
                    reasoningEffort = null,
                    contextLimitTokens = 64_000,
                    usedContextTokens = 12_800,
                    contextUsageFraction = 0.2f,
                    contextUsagePct = 20,
                    executionMode = ExecutionMode.CHAT_READ_ONLY,
                    popover = ComposerPopover.NONE,
                    onMeasureHeight = {},
                    onTextChange = {},
                    onRemovePendingImage = {},
                    onAttach = {},
                    onModelPillClick = {},
                    onContextPillClick = {},
                    onModePillClick = {},
                    onMicClick = {},
                    onSend = {},
                    onStop = {}
                )
            }
        }
    }
}
