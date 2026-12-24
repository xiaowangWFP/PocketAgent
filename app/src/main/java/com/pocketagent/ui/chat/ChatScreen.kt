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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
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
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.ToolStepRecord
import com.pocketagent.ui.common.MarkdownText
import com.pocketagent.ui.common.ModelPickerDialog
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalTime
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = PocketTheme.colors
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val pendingApproval by viewModel.pendingApproval.collectAsStateWithLifecycle()

    var showModelSheet by remember { mutableStateOf(false) }
    var pickerProfile by remember { mutableStateOf<ModelProfile?>(null) }
    var pickerModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var pickerLoading by remember { mutableStateOf(false) }
    var pickerError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.attachDocumentUri(context, uri)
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

    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.content?.length, pendingApproval?.approvalId) {
        val totalItems = state.messages.size + if (pendingApproval != null) 1 else 0
        if (totalItems > 0) {
            runCatching { listState.animateScrollToItem(totalItems - 1) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        // Minimal Top Bar matching ui-preview.html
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

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showModelSheet = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = activeProfile?.name ?: "未配置模型",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = AppIcons.ChevronDown,
                        contentDescription = "切换模型",
                        tint = colors.text3,
                        modifier = Modifier.size(15.dp)
                    )
                }

                IconButton(
                    onClick = { viewModel.createNewSession() },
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
                        UserBubble(text = msg.content)
                    } else {
                        val precedingUserText = remember(state.messages, idx) {
                            (idx - 1 downTo 0)
                                .firstOrNull { state.messages[it].role == "user" }
                                ?.let { state.messages[it].content }
                        }
                        AssistantBlock(
                            msg = msg,
                            activeHint = if (msg.isStreaming) state.activeToolHint else null,
                            onRevertBatch = { batchId -> viewModel.revertBatch(msg.id, batchId) },
                            onOpenFile = { path -> viewModel.openExportedFile(context, path) },
                            onShareFile = { path -> viewModel.shareExportedFile(context, path) },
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

        // Claude-style Composer Card
        ComposerCard(
            text = state.inputText,
            isRunning = state.isRunning,
            isListeningVoice = isListeningVoice,
            onTextChange = { viewModel.onInputChange(it) },
            onAttach = { docPicker.launch(arrayOf("*/*")) },
            onMicClick = {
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
            onSend = { viewModel.sendMessage() },
            onStop = { viewModel.stopRunning() }
        )
    }

    // Screen 4 · Model Switcher Bottom Sheet
    if (showModelSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showModelSheet = false },
            sheetState = sheetState,
            containerColor = colors.surface,
            tonalElevation = 0.dp,
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 10.dp, bottom = 6.dp)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(colors.border)
                )
            }
        ) {
            ModelSwitcherSheet(
                profiles = profiles,
                onSelect = {
                    viewModel.switchProfile(it.id)
                    showModelSheet = false
                },
                onPickModel = { profile ->
                    pickerProfile = profile
                    pickerModels = emptyList()
                    pickerError = null
                    pickerLoading = true
                    scope.launch {
                        val res = viewModel.fetchModelsForProfile(profile, forceRefresh = false)
                        res.fold(
                            onSuccess = { pickerModels = it },
                            onFailure = { pickerError = it.message ?: "拉取模型列表失败" }
                        )
                        pickerLoading = false
                    }
                },
                onManage = {
                    showModelSheet = false
                    onOpenSettings()
                }
            )
        }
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
                showModelSheet = false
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
    isRunning: Boolean,
    isListeningVoice: Boolean,
    onTextChange: (String) -> Unit,
    onAttach: () -> Unit,
    onMicClick: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    val colors = PocketTheme.colors
    var isFocused by remember { mutableStateOf(false) }
    val canSend = text.isNotBlank()

    Box(
        modifier = Modifier
            .fillMaxWidth()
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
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

@Composable
private fun UserBubble(text: String) {
    val colors = PocketTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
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
private fun AssistantBlock(
    msg: ChatUiMessage,
    activeHint: String?,
    onRevertBatch: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onShareFile: (String) -> Unit,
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
private fun ModelSwitcherSheet(
    profiles: List<ModelProfile>,
    onSelect: (ModelProfile) -> Unit,
    onPickModel: (ModelProfile) -> Unit,
    onManage: () -> Unit
) {
    val colors = PocketTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "选择模型",
                fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.text
            )
            Text(
                text = "点击即可切换",
                fontSize = 12.sp,
                color = colors.text3
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            profiles.forEach { profile ->
                val isLocal = profile.type == ProviderType.LOCAL_ON_DEVICE
                val isLan = !isLocal && (
                    profile.baseUrl?.contains("127.0.0.1") == true ||
                        profile.baseUrl?.contains("192.168.") == true ||
                        profile.baseUrl?.contains("localhost") == true
                    )
                val isDeepSeek = profile.name.contains("deepseek", ignoreCase = true) ||
                    profile.modelId.contains("deepseek", ignoreCase = true)
                val isMissingLocal = isLocal && (
                    profile.localModelPath.isNullOrBlank() || !File(profile.localModelPath).exists()
                    )

                val (icoBg, icoFg, icoText) = when {
                    isLocal -> Triple(colors.localBg, colors.localFg, "端")
                    isLan -> Triple(colors.olBg, colors.olFg, "OL")
                    isDeepSeek -> Triple(colors.dsBg, colors.dsFg, "DS")
                    else -> Triple(colors.oaiBg, colors.oaiFg, "AI")
                }
                val (badgeBg, badgeFg, badgeText) = when {
                    isLocal -> Triple(colors.accentSoft, colors.accentStrong, "端侧")
                    isLan -> Triple(colors.successSoft, colors.success, "局域网")
                    else -> Triple(colors.surface2, colors.text2, "云端")
                }
                val hostLabel = remember(profile) {
                    if (isLocal) {
                        "LiteRT-LM"
                    } else {
                        runCatching { Uri.parse(profile.baseUrl.orEmpty()).host.orEmpty() }
                            .getOrDefault("")
                            .ifBlank { profile.baseUrl.orEmpty() }
                    }
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelect(profile) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (profile.isActive) colors.bg else Color.Transparent,
                    border = if (profile.isActive) BorderStroke(1.dp, colors.border) else null
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(icoBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = icoText,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = icoFg
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = profile.name,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(badgeBg)
                                        .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                ) {
                                    Text(
                                        text = badgeText,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = badgeFg
                                    )
                                }
                                if (isMissingLocal) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = "未下载",
                                            fontSize = 10.sp,
                                            color = colors.text3
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "${profile.modelId} · $hostLabel",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                color = colors.text3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }

                        if (!isLocal) {
                            Text(
                                text = "换模型",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.accentStrong,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onPickModel(profile) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }

                        if (profile.isActive) {
                            Icon(
                                imageVector = AppIcons.Check,
                                contentDescription = "当前激活",
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onManage),
            shape = RoundedCornerShape(14.dp),
            color = colors.bg,
            border = BorderStroke(1.dp, colors.border)
        ) {
            Row(
                modifier = Modifier.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "管理模型配置",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.text
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = AppIcons.ChevronRight,
                    contentDescription = null,
                    tint = colors.text2,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

private fun formatCompactTokens(tokens: Int): String =
    if (tokens >= 1_000) String.format(Locale.US, "%.1fk", tokens / 1_000.0) else tokens.toString()
