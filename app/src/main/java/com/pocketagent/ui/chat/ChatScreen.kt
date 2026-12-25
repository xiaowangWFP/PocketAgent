package com.pocketagent.ui.chat

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.ToolStepRecord
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.tools.system.TaskPlanPayload
import com.pocketagent.ui.browser.MiniBrowserOverlay
import com.pocketagent.ui.common.DeviceAuthHelper
import com.pocketagent.ui.common.MarkdownText
import com.pocketagent.ui.common.ModelPickerDialog
import com.pocketagent.ui.theme.AppIcons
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
    var showUnrestrictedConfirmDialog by remember { mutableStateOf(false) }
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
    val appendVoiceText: (String) -> Unit = { spoken ->
        val cur = state.inputText
        val merged = if (cur.isBlank()) spoken else "$cur $spoken"
        viewModel.onInputChange(merged)
    }

    val speechActivityFallback = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
            if (!spoken.isNullOrEmpty()) {
                appendVoiceText(spoken)
            }
        }
    }

    val voiceController = remember(context) {
        VoiceInputController(
            context = context,
            onResult = { spoken ->
                appendVoiceText(spoken)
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
            delay(2_500L)
            voiceHint = null
        }
    }

    val hasContent = state.messages.isNotEmpty() || pendingApproval != null
    val currentSessionTitle = remember(sessions, state.currentSessionId) {
        sessions.firstOrNull { it.id == state.currentSessionId }?.title
    }
    val effectiveContextLimit = if (settings.contextLimitTokens > 0) {
        settings.contextLimitTokens.coerceAtLeast(AppSettingsPrefs.MIN_CONTEXT_LIMIT_TOKENS)
    } else {
        activeProfile?.capabilities?.maxContextTokens ?: 32_000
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

    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.content?.length, pendingApproval?.approvalId) {
        val totalItems = state.messages.size + if (pendingApproval != null) 1 else 0
        if (totalItems > 0) {
            runCatching { listState.animateScrollToItem(totalItems - 1) }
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
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                itemsIndexed(state.messages, key = { _, m -> m.id }) { idx, msg ->
                    if (msg.role == "user") {
                        UserBubble(text = msg.content, imagePaths = msg.imagePaths)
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
                                { viewModel.sendMessage(precedingUserText) }
                            } else null
                        )
                    }
                }

                pendingApproval?.let { approval ->
                    item(key = approval.approvalId) {
                        ApprovalCard(
                            approval = approval,
                            onDecision = { viewModel.submitApproval(approval.approvalId, it) }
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
                    text = if (isListeningVoice) "正在聆听…说完自动填入（再次点击麦克风停止）" else voiceHint.orEmpty(),
                    fontSize = 12.sp,
                    color = if (isListeningVoice) colors.danger else colors.text2,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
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
                reasoningEffort = settings.reasoningEffort,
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
                    activePopover = ComposerPopover.NONE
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
            currentEffort = settings.reasoningEffort,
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
                if (mode == ExecutionMode.UNRESTRICTED && currentExecutionMode != ExecutionMode.UNRESTRICTED) {
                    activePopover = ComposerPopover.NONE
                    DeviceAuthHelper.authenticateForUnrestricted(context) { result ->
                        when (result) {
                            DeviceAuthHelper.AuthResult.Verified -> viewModel.setExecutionMode(ExecutionMode.UNRESTRICTED)
                            DeviceAuthHelper.AuthResult.FallbackDialogRequired -> showUnrestrictedConfirmDialog = true
                            DeviceAuthHelper.AuthResult.Cancelled,
                            is DeviceAuthHelper.AuthResult.Error -> Unit
                        }
                    }
                } else {
                    viewModel.setExecutionMode(mode)
                    activePopover = ComposerPopover.NONE
                }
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

    if (showUnrestrictedConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showUnrestrictedConfirmDialog = false },
            containerColor = colors.surface,
            title = { Text("切换到「4 档 · 无限制执行」？", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.text) },
            text = {
                Text(
                    "开启后全机工具与后台自动化将免弹窗直接执行。隐私护盾仍默认屏蔽密码、验证码、金融账单、密钥/.env、身份证、隐私目录与定位；仅当你本轮提示词点名哪方面时才会精准解锁。",
                    fontSize = 13.sp,
                    color = colors.text2
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.setExecutionMode(ExecutionMode.UNRESTRICTED)
                        showUnrestrictedConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = Color.White),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("确认开启") }
            },
            dismissButton = {
                TextButton(onClick = { showUnrestrictedConfirmDialog = false }) {
                    Text("取消", color = colors.text2)
                }
            }
        )
    }

    pickerProfile?.let { targetProfile ->
        ModelPickerDialog(
            title = "选择模型 · ${targetProfile.name}",
            currentModelId = targetProfile.modelId,
            models = pickerModels,
            isLoading = pickerLoading,
            errorMessage = pickerError,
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

@Composable
private fun ComposerCard(
    text: String,
    pendingImages: List<String>,
    isRunning: Boolean,
    isListeningVoice: Boolean,
    activeProfile: ModelProfile?,
    reasoningEffort: String,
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
            Column(
                modifier = Modifier.padding(start = 14.dp, end = 11.dp, top = 11.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        maxLines = 4,
                        textStyle = TextStyle(
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            color = colors.text
                        ),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { isFocused = it.isFocused }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Left group takes remaining width so model pill truncates gracefully
                    // without ever clipping the context ring or mic/send buttons.
                    Row(
                        modifier = Modifier.weight(1f),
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
                        val effortLabel = reasoningShortLabel(reasoningEffort)
                        val effortTint = reasoningTintColor(reasoningEffort, colors.isDark)
                        val pillBg = when {
                            modelPopoverOpen && colors.isDark -> Color(0xFF2B2B33)
                            modelPopoverOpen -> colors.surface2
                            colors.isDark -> Color(0xFF26262A)
                            else -> colors.bg
                        }
                        val pillBorder = when {
                            modelPopoverOpen && colors.isDark -> Color(0xFF5D577A)
                            modelPopoverOpen -> colors.accent.copy(alpha = 0.55f)
                            else -> colors.border
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .height(32.dp)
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
                            Text(
                                text = effortLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = effortTint,
                                maxLines = 1
                            )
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
                            else -> Color.Transparent
                        }
                        val ringBorder = when {
                            contextPopoverOpen -> colors.accent.copy(alpha = 0.55f)
                            isContextCustom -> colors.accent.copy(alpha = 0.45f)
                            else -> colors.border
                        }
                        Row(
                            modifier = Modifier
                                .height(32.dp)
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
                    }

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
    imagePaths: List<String> = emptyList()
) {
    val colors = PocketTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth(),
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
    onRetry: (() -> Unit)?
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
        // Optional collapsible reasoning header
        if (msg.reasoning.isNotBlank()) {
            ReasoningHeader(reasoning = msg.reasoning)
        }

        // Tool Timeline Card
        if (msg.toolSteps.isNotEmpty()) {
            ToolTimelineCard(steps = msg.toolSteps)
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
            if (usagePrompt > 0) {
                val cacheTotal = if (usageCacheHit >= 0) {
                    if (usageCacheMiss >= 0) usageCacheHit + usageCacheMiss else usagePrompt
                } else 0
                val callsSuffix = if (usageCalls > 1) " · ${usageCalls}次" else ""
                val usageText = if (usageCacheHit >= 0 && cacheTotal > 0) {
                    val pct = ((usageCacheHit * 100.0) / cacheTotal).toInt().coerceIn(0, 100)
                    "输入 ${formatCompactTokens(usagePrompt)} · 缓存命中 $pct% (${formatCompactTokens(usageCacheHit)}/${formatCompactTokens(cacheTotal)}) · 输出 ${formatCompactTokens(usageCompletion)}$callsSuffix"
                } else {
                    "输入 ${formatCompactTokens(usagePrompt)} · 输出 ${formatCompactTokens(usageCompletion)}$callsSuffix"
                }
                Text(
                    text = usageText,
                    fontSize = 11.sp,
                    color = colors.text3
                )
            }
        }
    }
}

@Composable
private fun ReasoningHeader(reasoning: String) {
    val colors = PocketTheme.colors
    var expanded by remember { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        label = "reasoning_chevron"
    )

    Column {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "思考过程",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = colors.text2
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
            Row(
                modifier = Modifier
                    .padding(start = 10.dp, top = 4.dp, bottom = 2.dp)
                    .height(IntrinsicSize.Min)
            ) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(colors.border)
                )
                Text(
                    text = reasoning,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    fontStyle = FontStyle.Italic,
                    color = colors.text2,
                    modifier = Modifier.padding(start = 10.dp, top = 2.dp, bottom = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun ToolTimelineCard(steps: List<ToolStepRecord>) {
    val colors = PocketTheme.colors
    var expanded by remember { mutableStateOf(false) }
    var expandedStepId by remember { mutableStateOf<String?>(null) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "tool_card_chevron"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Wrench,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "使用了 ${steps.size} 个工具",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.text
                    )
                }
                Icon(
                    imageVector = AppIcons.ChevronDown,
                    contentDescription = null,
                    tint = colors.text3,
                    modifier = Modifier
                        .size(14.dp)
                        .rotate(chevronRotation)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column {
                    HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)
                    Column(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        steps.forEach { step ->
                            val rowOpen = expandedStepId == step.callId
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        expandedStepId = if (rowOpen) null else step.callId
                                    }
                                    .padding(vertical = 2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = step.toolName,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.5.sp,
                                        color = colors.text,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(colors.surface2)
                                            .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                    )
                                    Text(
                                        text = step.summary,
                                        fontSize = 11.5.sp,
                                        color = colors.text2,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (step.success) {
                                        Icon(
                                            imageVector = AppIcons.Check,
                                            contentDescription = "成功",
                                            tint = colors.success,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "失败",
                                            tint = colors.danger,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                                AnimatedVisibility(visible = rowOpen && step.outputPreview.isNotBlank()) {
                                    Text(
                                        text = step.outputPreview,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.5.sp,
                                        lineHeight = 15.sp,
                                        color = colors.text2,
                                        maxLines = 6,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 4.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(colors.codeBg)
                                            .padding(6.dp)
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
