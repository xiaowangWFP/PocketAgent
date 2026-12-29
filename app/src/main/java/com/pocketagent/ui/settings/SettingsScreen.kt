package com.pocketagent.ui.settings

import android.Manifest
import android.app.DownloadManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.pocketagent.BuildConfig
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.llm.LocalDownloadState
import com.pocketagent.core.llm.LocalModelCatalog
import com.pocketagent.core.llm.LocalRuntimeState
import com.pocketagent.core.llm.ModelCapabilities
import com.pocketagent.core.llm.ModelFileTag
import com.pocketagent.core.llm.ModelHubSource
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.RemoteModelFile
import com.pocketagent.core.llm.RemoteModelRepo
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.data.prefs.AppSettingsSnapshot
import com.pocketagent.data.worker.ScreenshotIndexWorker
import com.pocketagent.di.AppContainer
import com.pocketagent.service.NotificationInboxStore
import com.pocketagent.tools.phoneuse.AgentAccessibilityService
import com.pocketagent.tools.system.ShizukuStatus
import com.pocketagent.ui.common.ModelPickerDialog
import com.pocketagent.ui.common.PocketSegmentedControl
import com.pocketagent.ui.common.PocketSwitch
import com.pocketagent.ui.common.PocketTopBar
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.UUID

@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: () -> Unit = {},
    onOpenPlugins: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = PocketTheme.colors
    val scope = rememberCoroutineScope()

    val profiles by container.modelRouter.observeProfiles()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val activeProfile = profiles.firstOrNull { it.isActive } ?: profiles.firstOrNull()
    val settings by container.settingsPrefs.settingsFlow
        .collectAsStateWithLifecycle(initialValue = AppSettingsSnapshot())
    val indexCount by container.database.fileIndexDao().observeCount()
        .collectAsStateWithLifecycle(initialValue = 0)
    val ocrWorkInfos by remember(context) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ScreenshotIndexWorker.UNIQUE_IMMEDIATE_NAME)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeOcrWork = ocrWorkInfos.firstOrNull()
    val isOcrScanning = activeOcrWork?.state == WorkInfo.State.RUNNING ||
        activeOcrWork?.state == WorkInfo.State.ENQUEUED

    var showProfileDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<ModelProfile?>(null) }
    var showDownloadModelDialog by remember { mutableStateOf(false) }
    var newPrivacyDir by remember { mutableStateOf("") }
    var newBlockedPkg by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    // Expandable panels inside calm grouped cards
    var expandCurrentModel by remember { mutableStateOf(false) }
    var expandProfiles by remember { mutableStateOf(false) }
    var expandLocalModels by remember { mutableStateOf(false) }
    var expandMaxSteps by remember { mutableStateOf(false) }
    var expandSystemPrompt by remember { mutableStateOf(false) }
    var expandPhoneUseDetails by remember { mutableStateOf(false) }
    var expandShizukuDetails by remember { mutableStateOf(false) }
    var expandOcrDetails by remember { mutableStateOf(false) }
    var expandPrivacyDirs by remember { mutableStateOf(false) }
    var expandExecutionMode by remember { mutableStateOf(false) }
    var expandSystemPermissions by remember { mutableStateOf(false) }

    val a11yConnected by AgentAccessibilityService.serviceState.collectAsStateWithLifecycle()
    val shizukuState by container.shizukuManager.state.collectAsStateWithLifecycle()
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    val installedLocalModels by container.localModelManager.installedModels.collectAsStateWithLifecycle()
    val localDownloadState by container.localModelManager.downloadState.collectAsStateWithLifecycle()
    val localRuntimeState by container.localModelRuntimeManager.runtimeState.collectAsStateWithLifecycle()
    val memories by container.database.userMemoryDao().observeAll()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val pluginState by container.pluginManager.state.collectAsStateWithLifecycle()

    var customPromptDraft by remember(settings.customSystemPrompt) { mutableStateOf(settings.customSystemPrompt) }
    var showPromptPreview by remember { mutableStateOf(false) }
    var maxStepsDraft by remember(settings.maxAgentSteps) { mutableStateOf(settings.maxAgentSteps.toString()) }

    val hasCalendarPermsFn: () -> Boolean = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
    }
    var hasCalendarAccess by remember { mutableStateOf(hasCalendarPermsFn()) }
    val calendarPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val ok = result[Manifest.permission.READ_CALENDAR] == true &&
            result[Manifest.permission.WRITE_CALENDAR] == true
        hasCalendarAccess = ok
        statusMessage = if (ok) "已授予日历读写权限，可直接静默写入日程。" else "未授予日历权限，添加日程时将拉起系统编辑页。"
    }

    val hasContactsPermFn: () -> Boolean = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
    }
    val hasReadContactsOnlyFn: () -> Boolean = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    }
    var hasContactsAccess by remember { mutableStateOf(hasContactsPermFn()) }
    var hasReadContactsOnly by remember { mutableStateOf(hasReadContactsOnlyFn()) }
    val contactsPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val r = result[Manifest.permission.READ_CONTACTS] == true
        val w = result[Manifest.permission.WRITE_CONTACTS] == true
        hasReadContactsOnly = r
        hasContactsAccess = r && w
        statusMessage = when {
            r && w -> "已授予通讯录读写权限，Agent 可检索与新建联系人。"
            r -> "已授予通讯录只读权限，新建联系人时将拉起系统页面。"
            else -> "未授予通讯录权限。"
        }
    }

    val hasLocationPermFn: () -> Boolean = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    var hasLocationAccess by remember { mutableStateOf(hasLocationPermFn()) }
    val locationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val ok = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        hasLocationAccess = ok
        statusMessage = if (ok) "已授予定位权限。" else "未授予定位权限。"
    }

    val hasCallPhonePermFn: () -> Boolean = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    }
    var hasCallPhoneAccess by remember { mutableStateOf(hasCallPhonePermFn()) }
    val callPhonePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCallPhoneAccess = granted
        statusMessage = if (granted) "已授予直接拨号权限。" else "未授予直接拨号权限（将使用预填拨号盘）。"
    }

    val canWriteSettingsFn: () -> Boolean = { Settings.System.canWrite(context) }
    var canWriteSettings by remember { mutableStateOf(canWriteSettingsFn()) }
    val hasDndAccessFn: () -> Boolean = {
        (context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as? NotificationManager)
            ?.isNotificationPolicyAccessGranted == true
    }
    var hasDndAccess by remember { mutableStateOf(hasDndAccessFn()) }
    val ignoringBatteryFn: () -> Boolean = {
        (context.getSystemService(android.content.Context.POWER_SERVICE) as? PowerManager)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true
    }
    var ignoringBattery by remember { mutableStateOf(ignoringBatteryFn()) }

    var hasNotifListenerAccess by remember { mutableStateOf(NotificationInboxStore.isListenerEnabled(context)) }

    val localModelPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            statusMessage = "正在导入本地模型文件…"
            scope.launch {
                val res = container.localModelManager.importFromUri(uri)
                res.fold(
                    onSuccess = { m ->
                        statusMessage = "已导入端侧模型：${m.name}（${formatMb(m.sizeBytes)}）"
                    },
                    onFailure = { e ->
                        statusMessage = "导入失败：${e.message}"
                    }
                )
            }
        }
    }

    var hasAllFilesAccess by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true
        )
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAllFilesAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Environment.isExternalStorageManager()
                } else true
                canDrawOverlays = Settings.canDrawOverlays(context)
                hasCalendarAccess = hasCalendarPermsFn()
                hasContactsAccess = hasContactsPermFn()
                hasReadContactsOnly = hasReadContactsOnlyFn()
                hasLocationAccess = hasLocationPermFn()
                hasCallPhoneAccess = hasCallPhonePermFn()
                canWriteSettings = canWriteSettingsFn()
                hasDndAccess = hasDndAccessFn()
                ignoringBattery = ignoringBatteryFn()
                hasNotifListenerAccess = NotificationInboxStore.isListenerEnabled(context)
                container.shizukuManager.refreshStatus()
                container.localModelManager.syncActiveSystemDownloads()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        PocketTopBar(title = "设置", onBack = onBack)

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (statusMessage != null) {
                item(key = "status_banner") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = colors.successSoft,
                        border = BorderStroke(1.dp, colors.borderSoft)
                    ) {
                        Text(
                            text = statusMessage.orEmpty(),
                            fontSize = 12.sp,
                            color = colors.success,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }
            }

            // Group 1: 模型
            item(key = "group_models") {
                SettingsGroup(title = "模型") {
                    // 当前模型
                    SettingsRow(
                        icon = AppIcons.Sparkle,
                        label = "当前模型",
                        accentIcon = true,
                        onClick = { expandCurrentModel = !expandCurrentModel },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = activeProfile?.name ?: "未配置",
                                    fontSize = 12.5.sp,
                                    color = colors.text2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                ChevronTrailing(expanded = expandCurrentModel)
                            }
                        }
                    )
                    AnimatedVisibility(visible = expandCurrentModel) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            profiles.forEach { profile ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (profile.isActive) colors.surface else Color.Transparent)
                                        .clickable {
                                            scope.launch(Dispatchers.IO) { container.modelRouter.setActive(profile.id) }
                                            expandCurrentModel = false
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = profile.name,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.text
                                        )
                                        Text(
                                            text = profile.modelId,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = colors.text3
                                        )
                                    }
                                    if (profile.isActive) {
                                        Icon(
                                            imageVector = AppIcons.Check,
                                            contentDescription = null,
                                            tint = colors.accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    RowDivider()

                    // 模型配置管理
                    SettingsRow(
                        icon = AppIcons.Sliders,
                        label = "模型配置管理",
                        onClick = { expandProfiles = !expandProfiles },
                        trailing = { ChevronTrailing(expanded = expandProfiles) }
                    )
                    AnimatedVisibility(visible = expandProfiles) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            profiles.forEach { profile ->
                                val hasKey = container.modelRouter.hasApiKey(profile)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.surface)
                                        .border(1.dp, if (profile.isActive) colors.accent else colors.borderSoft, RoundedCornerShape(10.dp))
                                        .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = profile.isActive,
                                        onClick = { scope.launch(Dispatchers.IO) { container.modelRouter.setActive(profile.id) } }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = profile.name,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.text,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val keyState = when {
                                            profile.type == ProviderType.LOCAL_ON_DEVICE -> "端侧离线"
                                            hasKey -> "已加密存 Key"
                                            else -> "无 Key（适合本地 Ollama）"
                                        }
                                        Text(
                                            text = "${profile.modelId} · $keyState",
                                            fontSize = 11.sp,
                                            color = colors.text3,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            editingProfile = profile
                                            showProfileDialog = true
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = colors.text2, modifier = Modifier.size(16.dp))
                                    }
                                    if (profiles.size > 1) {
                                        IconButton(
                                            onClick = {
                                                scope.launch(Dispatchers.IO) { container.modelRouter.deleteProfile(profile.id) }
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Rounded.Delete, contentDescription = "删除", tint = colors.text3, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                            Button(
                                onClick = {
                                    editingProfile = null
                                    showProfileDialog = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("添加模型配置", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    RowDivider()

                    // 端侧离线小模型（LiteRT-LM）
                    val localSub = when (val dl = localDownloadState) {
                        is LocalDownloadState.Downloading -> "下载中 ${dl.fileName}"
                        else -> "已安装 ${installedLocalModels.size} 个"
                    }
                    SettingsRow(
                        icon = AppIcons.FolderDownload,
                        label = "端侧离线小模型",
                        subtitle = localSub,
                        onClick = { expandLocalModels = !expandLocalModels },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                MonoChip("LiteRT-LM")
                                ChevronTrailing(expanded = expandLocalModels)
                            }
                        }
                    )
                    AnimatedVisibility(visible = expandLocalModels) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val runtimeText = when (val st = localRuntimeState) {
                                LocalRuntimeState.Idle -> "引擎状态：空闲（未占用内存）"
                                is LocalRuntimeState.Loading -> "引擎状态：正在加载 ${st.modelName}…"
                                is LocalRuntimeState.Ready -> "引擎状态：已就绪（${st.backendName} 后端）"
                                is LocalRuntimeState.Error -> "引擎状态：错误 - ${st.message}"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.surface2)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(runtimeText, fontSize = 11.5.sp, color = colors.text2, modifier = Modifier.weight(1f))
                                if (localRuntimeState is LocalRuntimeState.Ready) {
                                    Text(
                                        text = "释放内存",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.accentStrong,
                                        modifier = Modifier
                                            .clickable {
                                                container.localModelRuntimeManager.release("user_release")
                                                statusMessage = "已释放端侧模型内存。"
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = {
                                    container.localModelManager.syncActiveSystemDownloads()
                                    statusMessage = "已刷新本地模型。"
                                }) { Text("刷新", fontSize = 12.sp, color = colors.accentStrong) }
                            }

                            when (val dl = localDownloadState) {
                                is LocalDownloadState.Downloading -> {
                                    val progress = if (dl.totalBytes > 0L) {
                                        (dl.downloadedBytes.toFloat() / dl.totalBytes.toFloat()).coerceIn(0f, 1f)
                                    } else null
                                    if (progress != null) {
                                        LinearProgressIndicator(
                                            progress = { progress },
                                            modifier = Modifier.fillMaxWidth(),
                                            color = colors.accent,
                                            trackColor = colors.surface2
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            modifier = Modifier.fillMaxWidth(),
                                            color = colors.accent,
                                            trackColor = colors.surface2
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        val totalLabel = if (dl.totalBytes > 0L) " / ${formatMb(dl.totalBytes)}" else ""
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(dl.fileName, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${dl.statusText}（${formatMb(dl.downloadedBytes)}$totalLabel）", fontSize = 10.5.sp, color = colors.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        TextButton(onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            }
                                        }) { Text("系统下载", fontSize = 11.5.sp) }
                                        TextButton(onClick = { container.localModelManager.cancelDownload() }) {
                                            Text("取消", fontSize = 11.5.sp, color = colors.danger)
                                        }
                                    }
                                }
                                is LocalDownloadState.Success -> {
                                    Text("✓ 下载完成：${dl.fileName}", fontSize = 11.5.sp, color = colors.success)
                                }
                                is LocalDownloadState.Error -> {
                                    Text("✕ ${dl.message}", fontSize = 11.5.sp, color = colors.danger)
                                }
                                LocalDownloadState.Idle -> Unit
                            }

                            if (installedLocalModels.isNotEmpty()) {
                                installedLocalModels.forEach { model ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colors.surface)
                                            .border(1.dp, colors.borderSoft, RoundedCornerShape(10.dp))
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(model.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${formatMb(model.sizeBytes)} · ${model.sourceLabel}", fontSize = 10.5.sp, color = colors.text3)
                                        }
                                        TextButton(onClick = {
                                            scope.launch(Dispatchers.IO) {
                                                val profileId = "local_${model.name.hashCode().toUInt()}"
                                                val existing = profiles.firstOrNull { it.localModelPath == model.path }
                                                val targetProfile = existing?.copy(isActive = true) ?: ModelProfile(
                                                    id = profileId,
                                                    name = "端侧 · ${model.name.substringBeforeLast('.').take(18)}",
                                                    type = ProviderType.LOCAL_ON_DEVICE,
                                                    baseUrl = null,
                                                    apiKeyRef = null,
                                                    modelId = model.name,
                                                    localModelPath = model.path,
                                                    capabilities = ModelCapabilities(
                                                        supportsToolCalling = false,
                                                        supportsVision = false,
                                                        maxContextTokens = 4_096
                                                    ),
                                                    temperature = 0.2f,
                                                    isActive = true
                                                )
                                                container.modelRouter.saveProfile(targetProfile, null)
                                                statusMessage = "已激活端侧模型：${targetProfile.name}"
                                            }
                                        }) { Text("设为当前", fontSize = 11.5.sp, color = colors.accentStrong) }
                                        IconButton(
                                            onClick = {
                                                container.localModelManager.deleteModel(model.path)
                                                statusMessage = "已删除模型文件：${model.name}"
                                            },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(Icons.Rounded.Delete, contentDescription = "删除", tint = colors.text3, modifier = Modifier.size(15.dp))
                                        }
                                    }
                                }
                            } else {
                                Text(
                                    text = "暂无本地 .litertlm 模型",
                                    fontSize = 11.5.sp,
                                    color = colors.text3
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { localModelPicker.launch(arrayOf("*/*")) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, colors.border)
                                ) { Text("导入文件", fontSize = 12.5.sp, color = colors.text) }
                                Button(
                                    onClick = {
                                        container.localModelManager.clearDownloadStatus()
                                        showDownloadModelDialog = true
                                    },
                                    enabled = localDownloadState !is LocalDownloadState.Downloading,
                                    modifier = Modifier.weight(1.3f),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
                                ) { Text("搜索并下载模型", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
                            }
                        }
                    }

                    RowDivider()

                    // 单轮最大思考步数
                    SettingsRow(
                        icon = AppIcons.Retry,
                        label = "单轮最大思考步数",
                        onClick = { expandMaxSteps = !expandMaxSteps },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("${settings.maxAgentSteps} 步", fontSize = 12.5.sp, color = colors.text2)
                                ChevronTrailing(expanded = expandMaxSteps)
                            }
                        }
                    )
                    AnimatedVisibility(visible = expandMaxSteps) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = maxStepsDraft,
                                    onValueChange = { input -> maxStepsDraft = input.filter { it.isDigit() } },
                                    label = { Text("最大步数（≥ 1）") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = warmTextFieldColors(),
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        val parsed = maxStepsDraft.trim().toIntOrNull()
                                        if (parsed == null || parsed < 1) {
                                            statusMessage = "请输入 ≥ 1 的正整数。"
                                        } else {
                                            scope.launch {
                                                container.settingsPrefs.setMaxAgentSteps(parsed)
                                                statusMessage = if (parsed > 100) {
                                                    "已保存单轮最大思考步数：$parsed 步（提醒：步数较高，建议留意 Token 消耗）。"
                                                } else {
                                                    "已保存单轮最大思考步数：$parsed 步。"
                                                }
                                            }
                                        }
                                    },
                                    enabled = maxStepsDraft.trim() != settings.maxAgentSteps.toString(),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
                                ) { Text("保存") }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    10 to "10 步",
                                    20 to "20 步",
                                    50 to "50 步",
                                    100 to "100 步"
                                ).forEach { (value, label) ->
                                    AssistChip(
                                        onClick = {
                                            maxStepsDraft = value.toString()
                                            scope.launch {
                                                container.settingsPrefs.setMaxAgentSteps(value)
                                                statusMessage = "已设为单轮最大思考步数：$value 步。"
                                            }
                                        },
                                        label = { Text(label, fontSize = 11.5.sp) }
                                    )
                                }
                            }
                            Text(
                                text = "到达上限时，若任务正顺利推进会自动宽限最多 3 步完成收尾；若受阻则自动停下汇报原因并保留全部进度。",
                                fontSize = 11.5.sp,
                                color = colors.text3,
                                lineHeight = 16.sp
                            )
                        }
                    }

                    RowDivider()

                    // 系统提示词
                    val promptSummary = when {
                        !settings.useDefaultSystemPrompt && settings.customSystemPrompt.isBlank() -> "空 · 0 Token"
                        !settings.useDefaultSystemPrompt -> "仅自定义"
                        settings.customSystemPrompt.isNotBlank() -> "默认 + 自定义"
                        else -> "默认"
                    }
                    SettingsRow(
                        icon = AppIcons.Document,
                        label = "系统提示词",
                        onClick = { expandSystemPrompt = !expandSystemPrompt },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(promptSummary, fontSize = 12.5.sp, color = colors.text2)
                                ChevronTrailing(expanded = expandSystemPrompt)
                            }
                        }
                    )
                    AnimatedVisibility(visible = expandSystemPrompt) {
                        val effectivePrompt = remember(
                            hasAllFilesAccess,
                            memories,
                            settings.phoneUseEnabled,
                            a11yConnected,
                            shizukuState,
                            settings.useDefaultSystemPrompt,
                            customPromptDraft
                        ) {
                            container.systemPromptBuilder.build(
                                hasAllFilesAccess = hasAllFilesAccess,
                                memories = memories,
                                phoneUseEnabled = settings.phoneUseEnabled,
                                accessibilityConnected = a11yConnected,
                                useDefaultPrompt = settings.useDefaultSystemPrompt,
                                customPrompt = customPromptDraft,
                                shizukuActive = container.shizukuManager.isActiveAndReady()
                            )
                        }
                        val estTokens = container.contextTrimmer.estimateTokens(effectivePrompt)

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("启用默认系统提示词", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.text)
                                }
                                PocketSwitch(
                                    checked = settings.useDefaultSystemPrompt,
                                    onCheckedChange = { enabled ->
                                        scope.launch {
                                            container.settingsPrefs.setUseDefaultSystemPrompt(enabled)
                                            statusMessage = if (enabled) "已启用内置默认系统提示词。" else "已关闭内置默认系统提示词。"
                                        }
                                    }
                                )
                            }
                            OutlinedTextField(
                                value = customPromptDraft,
                                onValueChange = { customPromptDraft = it },
                                label = { Text("自定义系统提示词") },
                                placeholder = {
                                    Text(
                                        if (settings.useDefaultSystemPrompt) "可选：追加在默认提示词末尾的指令…"
                                        else "留空则不发送任何 system 提示词…",
                                        color = colors.text3
                                    )
                                },
                                minLines = 3,
                                maxLines = 8,
                                shape = RoundedCornerShape(10.dp),
                                colors = warmTextFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    scope.launch {
                                        container.settingsPrefs.setCustomSystemPrompt(customPromptDraft)
                                        statusMessage = "已保存系统提示词。"
                                    }
                                },
                                enabled = customPromptDraft != settings.customSystemPrompt,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("保存提示词", fontSize = 13.sp) }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AssistChip(
                                    onClick = {
                                        val defaultText = container.systemPromptBuilder.buildDefaultPrompt(
                                            hasAllFilesAccess = hasAllFilesAccess,
                                            memories = memories,
                                            phoneUseEnabled = settings.phoneUseEnabled,
                                            accessibilityConnected = a11yConnected,
                                            shizukuActive = container.shizukuManager.isActiveAndReady()
                                        )
                                        customPromptDraft = defaultText
                                        scope.launch {
                                            container.settingsPrefs.updateSystemPromptConfig(useDefault = false, customPrompt = defaultText)
                                            statusMessage = "已导入默认提示词并关闭拼接，可自由修改。"
                                        }
                                    },
                                    label = { Text("导入默认词修改", fontSize = 11.5.sp) }
                                )
                                AssistChip(
                                    onClick = {
                                        customPromptDraft = ""
                                        scope.launch {
                                            container.settingsPrefs.updateSystemPromptConfig(useDefault = false, customPrompt = "")
                                            statusMessage = "已清空全部 system 提示词（0 Token）。"
                                        }
                                    },
                                    label = { Text("清空全部", fontSize = 11.5.sp) }
                                )
                                AssistChip(
                                    onClick = {
                                        customPromptDraft = ""
                                        scope.launch {
                                            container.settingsPrefs.updateSystemPromptConfig(useDefault = true, customPrompt = "")
                                            statusMessage = "已恢复使用内置默认系统提示词。"
                                        }
                                    },
                                    label = { Text("恢复默认", fontSize = 11.5.sp) }
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.surface2)
                                    .clickable { showPromptPreview = !showPromptPreview }
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = if (effectivePrompt.isBlank()) {
                                        "实际发送预览：空（0 Token · 点击${if (showPromptPreview) "收起" else "展开"}）"
                                    } else {
                                        "实际发送预览：约 $estTokens Tokens · 点击${if (showPromptPreview) "收起" else "展开"}"
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.text2
                                )
                                AnimatedVisibility(visible = showPromptPreview) {
                                    Text(
                                        text = effectivePrompt.ifBlank { "（当前为空：不会发送 system 提示词）" },
                                        fontSize = 11.5.sp,
                                        color = colors.text2,
                                        modifier = Modifier.padding(top = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Group 2: 权限与工具
            item(key = "group_permissions") {
                val enabledSkillCount = pluginState.skills.count { it.enabled }
                val enabledMcpToolsCount = pluginState.mcpServers.filter { it.enabled }.sumOf { it.cachedTools.size }
                val enabledHttpCount = pluginState.httpServices.count { it.enabled }
                val currentMode = ExecutionMode.fromKey(settings.executionMode)
                val grantedPermissionsCount = listOf(
                    hasAllFilesAccess,
                    a11yConnected,
                    canDrawOverlays,
                    hasCalendarAccess,
                    hasContactsAccess,
                    canWriteSettings,
                    hasDndAccess,
                    ignoringBattery,
                    hasLocationAccess,
                    hasCallPhoneAccess,
                    hasNotifListenerAccess
                ).count { it }
                val totalPermissionsCount = 11
                SettingsGroup(title = "权限与工具") {
                    // 执行权限
                    SettingsRow(
                        icon = AppIcons.Shield,
                        label = "执行权限",
                        accentIcon = currentMode != ExecutionMode.CHAT_READ_ONLY,
                        onClick = { expandExecutionMode = !expandExecutionMode },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = currentMode.shortLabel,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (currentMode == ExecutionMode.UNRESTRICTED) colors.danger else colors.accentStrong
                                )
                                ChevronTrailing(expanded = expandExecutionMode)
                            }
                        }
                    )
                    AnimatedVisibility(visible = expandExecutionMode) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ExecutionMode.entries.forEach { mode ->
                                val selected = mode == currentMode
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) colors.surface else Color.Transparent)
                                        .border(
                                            1.dp,
                                            if (selected) {
                                                if (mode == ExecutionMode.UNRESTRICTED) colors.danger else colors.accent
                                            } else colors.borderSoft,
                                            RoundedCornerShape(10.dp)
                                        )
                                        .clickable {
                                            scope.launch { container.settingsPrefs.setExecutionMode(mode) }
                                            statusMessage = "已切换为「${mode.fullLabel}」。"
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(mode.fullLabel, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
                                        Text(mode.description, fontSize = 11.sp, color = colors.text3)
                                    }
                                    if (selected) {
                                        Icon(
                                            imageVector = AppIcons.Check,
                                            contentDescription = null,
                                            tint = if (mode == ExecutionMode.UNRESTRICTED) colors.danger else colors.accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    RowDivider()

                    // 系统权限（整合全部 11 项系统授权入口）
                    SettingsRow(
                        icon = AppIcons.Lock,
                        label = "系统权限",
                        subtitle = "已开启 $grantedPermissionsCount / $totalPermissionsCount",
                        accentIcon = grantedPermissionsCount < totalPermissionsCount,
                        onClick = { expandSystemPermissions = !expandSystemPermissions },
                        trailing = { ChevronTrailing(expanded = expandSystemPermissions) }
                    )
                    AnimatedVisibility(visible = expandSystemPermissions) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                        ) {
                            // 所有文件访问
                            SettingsRow(
                                icon = AppIcons.Folder,
                                label = "所有文件访问",
                                trailing = {
                                    if (hasAllFilesAccess) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去授权") {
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
                                    }
                                }
                            )

                            RowDivider()

                            // 无障碍服务
                            SettingsRow(
                                icon = AppIcons.Phone,
                                label = "无障碍服务",
                                trailing = {
                                    if (a11yConnected) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去开启") {
                                            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 悬浮窗
                            SettingsRow(
                                icon = AppIcons.Overlay,
                                label = "悬浮窗",
                                trailing = {
                                    if (canDrawOverlays) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = "预览",
                                                fontSize = 12.sp,
                                                color = colors.accentStrong,
                                                modifier = Modifier
                                                    .clickable {
                                                        container.floatingOverlayManager.showPreview(8_000L)
                                                        statusMessage = "已显示悬浮窗预览"
                                                    }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                            StatusPillOk("已开启")
                                        }
                                    } else {
                                        SmallAccentButton("去授权") {
                                            val intent = Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                            runCatching { context.startActivity(intent) }.onFailure {
                                                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                                            }
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 日历与闹钟
                            SettingsRow(
                                icon = AppIcons.Calendar,
                                label = "日历与闹钟",
                                trailing = {
                                    if (hasCalendarAccess) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去授权") {
                                            calendarPermLauncher.launch(
                                                arrayOf(
                                                    Manifest.permission.READ_CALENDAR,
                                                    Manifest.permission.WRITE_CALENDAR
                                                )
                                            )
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 通讯录
                            SettingsRow(
                                icon = AppIcons.Phone,
                                label = "通讯录",
                                trailing = {
                                    if (hasContactsAccess) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton(if (hasReadContactsOnly) "补写权限" else "去授权") {
                                            contactsPermLauncher.launch(
                                                arrayOf(
                                                    Manifest.permission.READ_CONTACTS,
                                                    Manifest.permission.WRITE_CONTACTS
                                                )
                                            )
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 修改系统设置
                            SettingsRow(
                                icon = AppIcons.Sliders,
                                label = "修改系统设置",
                                trailing = {
                                    if (canWriteSettings) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去授权") {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(
                                                        Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                                        Uri.parse("package:${context.packageName}")
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 勿扰模式
                            SettingsRow(
                                icon = AppIcons.Volume,
                                label = "勿扰模式",
                                trailing = {
                                    if (hasDndAccess) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去开启") {
                                            runCatching {
                                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                                            }
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 后台保活
                            SettingsRow(
                                icon = AppIcons.AlarmClock,
                                label = "后台保活",
                                trailing = {
                                    if (ignoringBattery) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去开启") {
                                            runCatching {
                                                @Suppress("BatteryLife")
                                                context.startActivity(
                                                    Intent(
                                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                                        Uri.parse("package:${context.packageName}")
                                                    )
                                                )
                                            }.onFailure {
                                                runCatching {
                                                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                                }
                                            }
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 位置信息
                            SettingsRow(
                                icon = AppIcons.Globe,
                                label = "位置信息",
                                trailing = {
                                    if (hasLocationAccess) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去授权") {
                                            locationPermLauncher.launch(
                                                arrayOf(
                                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                                )
                                            )
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 直接拨号
                            SettingsRow(
                                icon = AppIcons.Phone,
                                label = "直接拨号",
                                trailing = {
                                    if (hasCallPhoneAccess) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去授权") {
                                            callPhonePermLauncher.launch(Manifest.permission.CALL_PHONE)
                                        }
                                    }
                                }
                            )

                            RowDivider()

                            // 通知读取
                            SettingsRow(
                                icon = AppIcons.Info,
                                label = "通知读取",
                                trailing = {
                                    if (hasNotifListenerAccess) {
                                        StatusPillOk("已开启")
                                    } else {
                                        SmallAccentButton("去开启") {
                                            runCatching {
                                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }

                    RowDivider()

                    // 外接插件
                    SettingsRow(
                        icon = AppIcons.Wrench,
                        label = "外接插件",
                        subtitle = if (enabledSkillCount + enabledMcpToolsCount + enabledHttpCount > 0) {
                            "$enabledSkillCount Skill · $enabledMcpToolsCount MCP · $enabledHttpCount HTTP"
                        } else null,
                        accentIcon = true,
                        onClick = onOpenPlugins,
                        trailing = { ChevronTrailing(expanded = false) }
                    )

                    RowDivider()

                    // 无障碍手机操控
                    SettingsRow(
                        icon = AppIcons.Phone,
                        label = "无障碍手机操控",
                        subtitle = if (a11yConnected) "已连接" else "未开启",
                        onClick = { expandPhoneUseDetails = !expandPhoneUseDetails },
                        trailing = {
                            PocketSwitch(
                                checked = settings.phoneUseEnabled,
                                onCheckedChange = { enabled ->
                                    scope.launch { container.settingsPrefs.setPhoneUseEnabled(enabled) }
                                }
                            )
                        }
                    )
                    AnimatedVisibility(visible = expandPhoneUseDetails) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (a11yConnected) "无障碍服务已连接（PocketAgent 屏幕操控服务）" else "尚未开启无障碍服务",
                                    fontSize = 12.sp,
                                    color = if (a11yConnected) colors.success else colors.text2,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!a11yConnected) {
                                    SmallAccentButton("去开启") {
                                        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                                    }
                                }
                            }
                            Text(
                                text = "受保护应用",
                                fontSize = 11.sp,
                                color = colors.text3
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = newBlockedPkg,
                                    onValueChange = { newBlockedPkg = it },
                                    placeholder = { Text("com.tencent.mm", color = colors.text3) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = warmTextFieldColors(),
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = {
                                        val pkg = newBlockedPkg.trim()
                                        if (pkg.isNotEmpty()) {
                                            scope.launch { container.settingsPrefs.addPhoneUseBlockedPackage(pkg) }
                                            newBlockedPkg = ""
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, colors.border)
                                ) { Text("添加", fontSize = 12.5.sp, color = colors.text) }
                            }
                            settings.phoneUseBlockedPackages.forEach { pkg ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(pkg, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, color = colors.text2, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    IconButton(
                                        onClick = { scope.launch { container.settingsPrefs.removePhoneUseBlockedPackage(pkg) } },
                                        modifier = Modifier.size(28.dp)
                                    ) { Icon(Icons.Rounded.Delete, contentDescription = "移除", tint = colors.text3, modifier = Modifier.size(15.dp)) }
                                }
                            }
                        }
                    }

                    RowDivider()

                    // Shizuku 增强终端
                    SettingsRow(
                        icon = AppIcons.Sliders,
                        label = "Shizuku 增强终端",
                        accentIcon = settings.shizukuEnabled && shizukuState.status == ShizukuStatus.READY,
                        subtitle = if (!settings.shizukuEnabled) {
                            "已关闭"
                        } else {
                            when (shizukuState.status) {
                                ShizukuStatus.READY -> {
                                    val roleLabel = if (shizukuState.uid == 0) "Root (UID 0)"
                                    else "ADB Shell (UID ${shizukuState.uid ?: 2000})"
                                    "已连接 · $roleLabel"
                                }
                                ShizukuStatus.UNAUTHORIZED -> "已运行 · 待授权"
                                ShizukuStatus.NOT_RUNNING -> "服务未启动"
                                ShizukuStatus.NOT_INSTALLED -> "未安装 Shizuku"
                            }
                        },
                        onClick = { expandShizukuDetails = !expandShizukuDetails },
                        trailing = {
                            PocketSwitch(
                                checked = settings.shizukuEnabled,
                                onCheckedChange = { enabled ->
                                    if (enabled) {
                                        scope.launch { container.settingsPrefs.setShizukuEnabled(true) }
                                        container.shizukuManager.setEnabled(true)
                                        container.shizukuManager.refreshStatus()
                                        when (container.shizukuManager.state.value.status) {
                                            ShizukuStatus.READY -> {
                                                statusMessage = "已开启 Shizuku 增强终端。"
                                            }
                                            ShizukuStatus.UNAUTHORIZED -> {
                                                container.shizukuManager.requestPermission()
                                                expandShizukuDetails = true
                                                statusMessage = "正在请求 Shizuku 授权…"
                                            }
                                            ShizukuStatus.NOT_RUNNING -> {
                                                expandShizukuDetails = true
                                                statusMessage = "Shizuku 服务未启动，请先在 Shizuku 中启动。"
                                            }
                                            ShizukuStatus.NOT_INSTALLED -> {
                                                expandShizukuDetails = true
                                                statusMessage = "未检测到 Shizuku（或 Sui），请先安装并启动。"
                                            }
                                        }
                                    } else {
                                        scope.launch { container.settingsPrefs.setShizukuEnabled(false) }
                                        container.shizukuManager.setEnabled(false)
                                        statusMessage = "已关闭 Shizuku 增强终端（恢复普通本地终端）。"
                                    }
                                }
                            )
                        }
                    )
                    AnimatedVisibility(visible = expandShizukuDetails) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when (shizukuState.status) {
                                ShizukuStatus.READY -> {
                                    Text(
                                        text = "Shizuku 已连接，local_shell 将自动以特权模式执行系统命令。",
                                        fontSize = 12.sp,
                                        color = colors.success
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SmallAccentButton("测试连接") {
                                            scope.launch {
                                                val res = container.shizukuManager.executeShell("id", File("/"), 5)
                                                statusMessage = if (res.exitCode == 0) {
                                                    "Shizuku 连接正常：${res.output.ifBlank { "(ok)" }}"
                                                } else {
                                                    "Shizuku 测试失败（exit=${res.exitCode}）：${res.output}"
                                                }
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = { container.shizukuManager.refreshStatus() },
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, colors.border)
                                        ) { Text("刷新状态", fontSize = 12.sp, color = colors.text) }
                                    }
                                }
                                ShizukuStatus.UNAUTHORIZED -> {
                                    Text(
                                        text = "Shizuku 服务正在运行，需要授予 PocketAgent 使用权限。",
                                        fontSize = 12.sp,
                                        color = colors.text2
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SmallAccentButton("立即授权") {
                                            val ok = container.shizukuManager.requestPermission()
                                            if (!ok) statusMessage = "发起 Shizuku 授权失败，请重试。"
                                        }
                                        OutlinedButton(
                                            onClick = { container.shizukuManager.refreshStatus() },
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, colors.border)
                                        ) { Text("刷新状态", fontSize = 12.sp, color = colors.text) }
                                    }
                                }
                                ShizukuStatus.NOT_RUNNING -> {
                                    Text(
                                        text = "已安装 Shizuku，但后台服务尚未启动。请先在 Shizuku 中通过无线调试或电脑 ADB 启动。",
                                        fontSize = 12.sp,
                                        color = colors.text2
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SmallAccentButton("打开 Shizuku") {
                                            if (!container.shizukuManager.openShizukuApp()) {
                                                statusMessage = "无法打开 Shizuku 应用。"
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = { container.shizukuManager.refreshStatus() },
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, colors.border)
                                        ) { Text("刷新状态", fontSize = 12.sp, color = colors.text) }
                                    }
                                }
                                ShizukuStatus.NOT_INSTALLED -> {
                                    Text(
                                        text = "未检测到 Shizuku（或 Sui），请先安装并启动 Shizuku 后刷新状态。",
                                        fontSize = 12.sp,
                                        color = colors.text2
                                    )
                                    OutlinedButton(
                                        onClick = { container.shizukuManager.refreshStatus() },
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, colors.border)
                                    ) { Text("刷新状态", fontSize = 12.sp, color = colors.text) }
                                }
                            }
                            if (!shizukuState.lastError.isNullOrBlank()) {
                                Text(
                                    text = "最近错误：${shizukuState.lastError}",
                                    fontSize = 11.sp,
                                    color = colors.danger
                                )
                            }
                        }
                    }

                    RowDivider()

                    // 悬浮图标
                    SettingsRow(
                        icon = AppIcons.Overlay,
                        label = "悬浮图标",
                        subtitle = when {
                            !canDrawOverlays -> "需先开启悬浮窗权限"
                            settings.persistentFloatingIcon -> "常驻屏幕 · 侧拉贴边隐藏"
                            else -> null
                        },
                        trailing = {
                            PocketSwitch(
                                checked = settings.persistentFloatingIcon,
                                onCheckedChange = { enabled ->
                                    if (enabled && !canDrawOverlays) {
                                        statusMessage = "请先在系统权限中开启悬浮窗权限"
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        runCatching { context.startActivity(intent) }.onFailure {
                                            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                                        }
                                    } else {
                                        scope.launch { container.settingsPrefs.setPersistentFloatingIcon(enabled) }
                                        container.floatingOverlayManager.setPersistentMode(enabled)
                                    }
                                }
                            )
                        }
                    )

                    RowDivider()

                    // 离线 OCR 索引
                    SettingsRow(
                        icon = AppIcons.Search,
                        label = "离线 OCR 索引",
                        subtitle = "已索引 $indexCount 条",
                        onClick = { expandOcrDetails = !expandOcrDetails },
                        trailing = {
                            PocketSwitch(
                                checked = settings.backgroundOcrIndexEnabled,
                                onCheckedChange = { enabled ->
                                    scope.launch {
                                        container.settingsPrefs.setBackgroundOcrIndexEnabled(enabled)
                                        if (enabled) ScreenshotIndexWorker.schedulePeriodic(context)
                                        else ScreenshotIndexWorker.cancelPeriodic(context)
                                    }
                                }
                            )
                        }
                    )
                    AnimatedVisibility(visible = expandOcrDetails) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (activeOcrWork?.state == WorkInfo.State.SUCCEEDED) {
                                val added = activeOcrWork.outputData.getInt(ScreenshotIndexWorker.KEY_INDEXED_COUNT, 0)
                                val skipped = activeOcrWork.outputData.getInt(ScreenshotIndexWorker.KEY_SKIPPED_COUNT, 0)
                                Text("上次新增 $added 张，跳过 $skipped 张", fontSize = 11.5.sp, color = colors.text3)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { ScreenshotIndexWorker.enqueueImmediate(context) },
                                    enabled = !isOcrScanning,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                                    modifier = Modifier.weight(1.2f)
                                ) {
                                    if (isOcrScanning) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("扫描中…", fontSize = 12.5.sp)
                                    } else {
                                        Text("立即扫描截图", fontSize = 12.5.sp)
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            container.database.fileIndexDao().clearAll()
                                            statusMessage = "已清空本地索引缓存。"
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier.weight(1f)
                                ) { Text("清空缓存", fontSize = 12.5.sp, color = colors.text) }
                            }
                        }
                    }
                }
            }

            // Group 3: 隐私与安全
            item(key = "group_privacy") {
                SettingsGroup(title = "隐私与安全") {
                    SettingsRow(
                        icon = AppIcons.Shield,
                        label = "隐私目录",
                        subtitle = if (settings.privacyDirectories.isEmpty()) null else "${settings.privacyDirectories.size} 个目录",
                        onClick = { expandPrivacyDirs = !expandPrivacyDirs },
                        trailing = {
                            PocketSwitch(
                                checked = settings.privacyDirsOnlyLocal,
                                onCheckedChange = { scope.launch { container.settingsPrefs.setPrivacyDirsOnlyLocal(it) } }
                            )
                        }
                    )
                    AnimatedVisibility(visible = expandPrivacyDirs) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.bg.copy(alpha = 0.55f))
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = newPrivacyDir,
                                    onValueChange = { newPrivacyDir = it },
                                    placeholder = { Text("/storage/emulated/0/Documents/证件", color = colors.text3) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = warmTextFieldColors(),
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = {
                                        val path = newPrivacyDir.trim()
                                        if (path.isNotEmpty()) {
                                            scope.launch { container.settingsPrefs.addPrivacyDirectory(path) }
                                            newPrivacyDir = ""
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, colors.border)
                                ) { Text("添加", fontSize = 12.5.sp, color = colors.text) }
                            }
                            settings.privacyDirectories.forEach { dir ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(dir, fontSize = 11.5.sp, color = colors.text2, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    IconButton(
                                        onClick = { scope.launch { container.settingsPrefs.removePrivacyDirectory(dir) } },
                                        modifier = Modifier.size(28.dp)
                                    ) { Icon(Icons.Rounded.Delete, contentDescription = "移除", tint = colors.text3, modifier = Modifier.size(15.dp)) }
                                }
                            }
                        }
                    }

                    RowDivider()

                    SettingsRow(
                        icon = AppIcons.Check,
                        label = "隐私护盾",
                        trailing = {
                            if (ExecutionMode.fromKey(settings.executionMode) == ExecutionMode.UNRESTRICTED) {
                                Text("已关闭", fontSize = 12.sp, color = colors.text3)
                            } else {
                                StatusPillOk("已开启")
                            }
                        }
                    )

                    RowDivider()

                    SettingsRow(
                        icon = AppIcons.Lock,
                        label = "API Key 加密存储",
                        trailing = { MonoChip("AndroidKeyStore") }
                    )
                }
            }

            // Group 4: 外观
            item(key = "group_appearance") {
                val selectedThemeIdx = when (settings.themeMode) {
                    AppSettingsPrefs.THEME_LIGHT -> 0
                    AppSettingsPrefs.THEME_DARK -> 1
                    else -> 2
                }
                SettingsGroup(title = "外观") {
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        PocketSegmentedControl(
                            options = listOf("浅色", "深色", "跟随系统"),
                            selectedIndex = selectedThemeIdx,
                            onSelect = { idx ->
                                val mode = when (idx) {
                                    0 -> AppSettingsPrefs.THEME_LIGHT
                                    1 -> AppSettingsPrefs.THEME_DARK
                                    else -> AppSettingsPrefs.THEME_SYSTEM
                                }
                                scope.launch { container.settingsPrefs.setThemeMode(mode) }
                            }
                        )
                    }
                }
            }

            // Group 5: 关于
            item(key = "group_about") {
                SettingsGroup(title = "关于") {
                    SettingsRow(
                        icon = AppIcons.Info,
                        label = "版本",
                        trailing = {
                            Text(
                                text = BuildConfig.VERSION_NAME,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = colors.text2
                            )
                        }
                    )
                }
            }
        }
    }

    if (showDownloadModelDialog) {
        LocalModelBrowserDialog(
            container = container,
            onDismiss = { showDownloadModelDialog = false },
            onStartDownload = { url, fileName ->
                val res = container.localModelManager.startSystemDownload(url, fileName)
                res.fold(
                    onSuccess = {
                        statusMessage = "已交给系统下载服务：$fileName（可在通知栏查看进度与断点续传）"
                    },
                    onFailure = { e ->
                        statusMessage = "提交系统下载失败：${e.message}"
                    }
                )
                showDownloadModelDialog = false
            }
        )
    }

    if (showProfileDialog) {
        ModelProfileDialog(
            initial = editingProfile,
            container = container,
            onDismiss = { showProfileDialog = false },
            onSaved = { profile, apiKey ->
                scope.launch(Dispatchers.IO) {
                    container.modelRouter.saveProfile(profile, apiKey)
                    statusMessage = "已保存模型配置：${profile.name}"
                }
                showProfileDialog = false
            }
        )
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit
) {
    val colors = PocketTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.text3,
            modifier = Modifier.padding(start = 6.dp)
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(15.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.border)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    accentIcon: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit
) {
    val colors = PocketTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (accentIcon) colors.accentSoft else colors.surface2),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (accentIcon) colors.accentStrong else colors.text2,
                modifier = Modifier.size(15.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = colors.text
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    color = colors.text3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
        }
        trailing()
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(thickness = 1.dp, color = PocketTheme.colors.borderSoft)
}

@Composable
private fun ChevronTrailing(expanded: Boolean) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        label = "settings_chevron"
    )
    Icon(
        imageVector = AppIcons.ChevronRight,
        contentDescription = null,
        tint = PocketTheme.colors.text3,
        modifier = Modifier
            .size(15.dp)
            .rotate(rotation)
    )
}

@Composable
private fun StatusPillOk(text: String) {
    val colors = PocketTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(colors.successSoft)
            .padding(horizontal = 9.dp, vertical = 2.5.dp)
    ) {
        Text(text = text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.success)
    }
}

@Composable
private fun MonoChip(text: String) {
    val colors = PocketTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(colors.surface2)
            .padding(horizontal = 6.dp, vertical = 2.5.dp)
    ) {
        Text(text = text, fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, color = colors.text2)
    }
}

@Composable
private fun SmallAccentButton(text: String, onClick: () -> Unit) {
    val colors = PocketTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(colors.accentSoft)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text = text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.accentStrong)
    }
}

@Composable
private fun warmTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = PocketTheme.colors.accent,
    unfocusedBorderColor = PocketTheme.colors.border,
    focusedContainerColor = PocketTheme.colors.surface,
    unfocusedContainerColor = PocketTheme.colors.surface,
    focusedTextColor = PocketTheme.colors.text,
    unfocusedTextColor = PocketTheme.colors.text
)

@Composable
private fun LocalModelBrowserDialog(
    container: AppContainer,
    onDismiss: () -> Unit,
    onStartDownload: (String, String) -> Unit
) {
    val colors = PocketTheme.colors
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(ModelHubSource.MODELSCOPE) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedVendor by remember { mutableStateOf("") }
    var repos by remember { mutableStateOf<List<RemoteModelRepo>>(emptyList()) }
    var loadingRepos by remember { mutableStateOf(false) }
    var repoError by remember { mutableStateOf<String?>(null) }

    var expandedRepoId by remember { mutableStateOf<String?>(null) }
    var repoFilesCache by remember { mutableStateOf<Map<String, List<RemoteModelFile>>>(emptyMap()) }
    var loadingFilesRepoId by remember { mutableStateOf<String?>(null) }
    var fileError by remember { mutableStateOf<String?>(null) }

    var showManual by remember { mutableStateOf(false) }
    var manualUrl by remember { mutableStateOf(LocalModelCatalog.curatedPresets.first().downloadUrlFor(ModelHubSource.MODELSCOPE)) }
    var manualFileName by remember { mutableStateOf(LocalModelCatalog.curatedPresets.first().fileName) }

    fun runSearch(targetSource: ModelHubSource, query: String) {
        loadingRepos = true
        repoError = null
        expandedRepoId = null
        fileError = null
        scope.launch {
            val res = container.localModelCatalog.searchRepos(targetSource, query)
            res.fold(
                onSuccess = { list ->
                    repos = list
                    if (list.isEmpty()) repoError = "未找到包含 litert-lm 标签的匹配模型。"
                },
                onFailure = { e ->
                    repos = emptyList()
                    repoError = "${e.message ?: "搜索失败"}（可尝试切换上方下载源或展开下方推荐预设）"
                }
            )
            loadingRepos = false
        }
    }

    LaunchedEffect(source, selectedVendor) {
        val effectiveQuery = if (selectedVendor.isNotEmpty()) selectedVendor else searchQuery
        runSearch(source, effectiveQuery)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = { Text("搜索端侧模型（litert-lm 标签）", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.text) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 490.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ModelHubSource.entries.forEach { hub ->
                        AssistChip(
                            onClick = {
                                if (source != hub) {
                                    source = hub
                                    repoFilesCache = emptyMap()
                                    manualUrl = LocalModelCatalog.curatedPresets.first().downloadUrlFor(hub)
                                }
                            },
                            label = {
                                Text(
                                    text = if (source == hub) "✓ ${hub.shortLabel}" else hub.shortLabel,
                                    fontWeight = if (source == hub) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LocalModelCatalog.vendorFilters.forEach { (label, kw) ->
                        AssistChip(
                            onClick = {
                                selectedVendor = kw
                                searchQuery = kw
                            },
                            label = {
                                Text(
                                    text = if (selectedVendor == kw) "● $label" else label,
                                    fontSize = 11.5.sp
                                )
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("厂商/模型名，如 Qwen / Gemma", color = colors.text3) },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        colors = warmTextFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { runSearch(source, searchQuery) },
                        enabled = !loadingRepos,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
                    ) { Text("搜") }
                }

                if (loadingRepos) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accent)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在检索 litert-lm 模型…", fontSize = 12.sp, color = colors.text2)
                    }
                }

                repoError?.let { err ->
                    Text(err, fontSize = 12.sp, color = colors.danger)
                }

                if (!loadingRepos && repos.isEmpty()) {
                    Text("已验证可用推荐（${source.shortLabel}）：", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = colors.text2)
                    LocalModelCatalog.curatedPresets.forEach { p ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surface2)
                                .padding(8.dp)
                        ) {
                            Text("${p.name} · ${p.sizeHint}", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.text)
                            Text(p.description, fontSize = 11.sp, color = colors.text2)
                            Spacer(modifier = Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = { onStartDownload(p.downloadUrlFor(source), p.fileName) },
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, colors.border)
                            ) { Text("系统下载", fontSize = 12.sp, color = colors.accentStrong) }
                        }
                    }
                }

                repos.forEach { repo ->
                    val isExpanded = expandedRepoId == repo.repoId
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isExpanded) colors.surface2 else colors.bg)
                            .border(1.dp, colors.borderSoft, RoundedCornerShape(10.dp))
                            .clickable {
                                if (isExpanded) {
                                    expandedRepoId = null
                                } else {
                                    expandedRepoId = repo.repoId
                                    fileError = null
                                    if (!repoFilesCache.containsKey(repo.repoId)) {
                                        loadingFilesRepoId = repo.repoId
                                        scope.launch {
                                            val res = container.localModelCatalog.fetchRepoFiles(repo)
                                            res.fold(
                                                onSuccess = { files ->
                                                    repoFilesCache = repoFilesCache + (repo.repoId to files)
                                                    if (files.isEmpty()) {
                                                        fileError = "该仓库暂无可直接运行的 .litertlm / .task 文件"
                                                    }
                                                },
                                                onFailure = { e ->
                                                    fileError = e.message ?: "读取文件列表失败"
                                                }
                                            )
                                            loadingFilesRepoId = null
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(repo.repoId, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val gatedTag = if (repo.gated) " · 需登录授权" else ""
                                Text(
                                    text = "下载量 ${repo.downloads}$gatedTag",
                                    fontSize = 11.sp,
                                    color = if (repo.gated) colors.danger else colors.text3
                                )
                            }
                            Text(
                                text = if (isExpanded) "收起" else "查看文件",
                                fontSize = 11.5.sp,
                                color = colors.accentStrong
                            )
                        }

                        if (isExpanded) {
                            Spacer(modifier = Modifier.height(6.dp))
                            if (loadingFilesRepoId == repo.repoId) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.accent)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("加载 .litertlm 文件列表…", fontSize = 11.sp, color = colors.text2)
                                }
                            } else {
                                val files = repoFilesCache[repo.repoId].orEmpty()
                                if (files.isEmpty()) {
                                    Text(fileError ?: "暂无可用 .litertlm 文件", fontSize = 11.sp, color = colors.text3)
                                } else {
                                    files.forEach { file ->
                                        val tagColor = when (file.tag) {
                                            ModelFileTag.RECOMMENDED -> colors.success
                                            ModelFileTag.CHIP_SPECIFIC -> colors.accentStrong
                                            ModelFileTag.TOO_LARGE -> colors.danger
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 3.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(colors.surface)
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(file.fileName, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                val sizeLabel = if (file.sizeBytes > 0L) formatMb(file.sizeBytes) else "大小未知"
                                                Text("$sizeLabel · ${file.tagReason}", fontSize = 10.5.sp, color = tagColor)
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            TextButton(onClick = { onStartDownload(file.downloadUrl, file.fileName) }) {
                                                Text("系统下载", fontSize = 11.5.sp, color = colors.accentStrong)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = colors.borderSoft, modifier = Modifier.padding(vertical = 4.dp))
                Text(
                    text = if (showManual) "收起手动粘贴直链下载 ▲" else "手动粘贴直链下载 ▼",
                    fontSize = 11.5.sp,
                    color = colors.accentStrong,
                    modifier = Modifier.clickable { showManual = !showManual }
                )
                AnimatedVisibility(visible = showManual) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = manualFileName,
                            onValueChange = { manualFileName = it },
                            label = { Text("保存文件名") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            colors = warmTextFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = manualUrl,
                            onValueChange = { manualUrl = it },
                            label = { Text("直链 URL") },
                            maxLines = 2,
                            shape = RoundedCornerShape(10.dp),
                            colors = warmTextFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = { onStartDownload(manualUrl, manualFileName) },
                            enabled = manualUrl.isNotBlank() && manualFileName.isNotBlank(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("提交给系统下载服务", color = colors.accentStrong) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭", color = colors.text2) }
        }
    )
}

private fun formatMb(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb)
    }
}

@Composable
private fun ModelProfileDialog(
    initial: ModelProfile?,
    container: AppContainer,
    onDismiss: () -> Unit,
    onSaved: (ModelProfile, String?) -> Unit
) {
    val colors = PocketTheme.colors
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var type by remember { mutableStateOf(initial?.type ?: ProviderType.OPENAI_COMPATIBLE) }
    var baseUrl by remember { mutableStateOf(initial?.baseUrl ?: "https://api.deepseek.com/v1") }
    var apiKey by remember { mutableStateOf("") }
    var modelId by remember { mutableStateOf(initial?.modelId ?: "deepseek-chat") }
    var supportsTools by remember { mutableStateOf(initial?.capabilities?.supportsToolCalling ?: true) }
    var supportsVision by remember { mutableStateOf(initial?.capabilities?.supportsVision ?: false) }
    var maxContext by remember { mutableStateOf((initial?.capabilities?.maxContextTokens ?: 32_000).toString()) }
    var localPath by remember { mutableStateOf(initial?.localModelPath.orEmpty()) }

    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    var showModelPicker by remember { mutableStateOf(false) }
    var fetchingModels by remember { mutableStateOf(false) }
    var availableModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelFetchError by remember { mutableStateOf<String?>(null) }

    val draftId = remember(initial) { initial?.id ?: "prof_${UUID.randomUUID().toString().take(8)}" }

    fun buildDraft(): ModelProfile = ModelProfile(
        id = draftId,
        name = name.trim().ifEmpty { modelId.trim().ifEmpty { "未命名模型" } },
        type = type,
        baseUrl = if (type == ProviderType.OPENAI_COMPATIBLE) baseUrl.trim() else null,
        apiKeyRef = initial?.apiKeyRef,
        modelId = modelId.trim().ifEmpty { "gpt-4o-mini" },
        localModelPath = if (type == ProviderType.LOCAL_ON_DEVICE) localPath.trim().ifEmpty { null } else null,
        capabilities = ModelCapabilities(
            supportsToolCalling = supportsTools,
            supportsVision = supportsVision,
            maxContextTokens = maxContext.toIntOrNull()?.coerceAtLeast(2_048) ?: 32_000
        ),
        temperature = initial?.temperature ?: 0.2f,
        isActive = initial?.isActive ?: false
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = {
            Text(
                text = if (initial == null) "添加模型配置" else "编辑模型配置",
                fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.text
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (initial == null) {
                    Text("快捷预设", fontSize = 11.5.sp, color = colors.text3)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(
                            onClick = {
                                type = ProviderType.OPENAI_COMPATIBLE
                                name = "DeepSeek"
                                baseUrl = "https://api.deepseek.com/v1"
                                modelId = "deepseek-chat"
                                supportsTools = true
                                supportsVision = false
                            },
                            label = { Text("DeepSeek", fontSize = 12.sp) }
                        )
                        AssistChip(
                            onClick = {
                                type = ProviderType.OPENAI_COMPATIBLE
                                name = "Ollama"
                                baseUrl = "http://127.0.0.1:11434/v1"
                                modelId = "qwen2.5:7b"
                                supportsTools = true
                                supportsVision = false
                            },
                            label = { Text("Ollama", fontSize = 12.sp) }
                        )
                        AssistChip(
                            onClick = {
                                type = ProviderType.LOCAL_ON_DEVICE
                                name = "端侧离线3B"
                                modelId = "gemma-3-4b.litertlm"
                            },
                            label = { Text("端侧", fontSize = 12.sp) }
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = type == ProviderType.OPENAI_COMPATIBLE,
                        onClick = { type = ProviderType.OPENAI_COMPATIBLE }
                    )
                    Text("在线 / 自建 API", fontSize = 12.5.sp, color = colors.text)
                    Spacer(modifier = Modifier.width(8.dp))
                    RadioButton(
                        selected = type == ProviderType.LOCAL_ON_DEVICE,
                        onClick = { type = ProviderType.LOCAL_ON_DEVICE }
                    )
                    Text("端侧离线", fontSize = 12.5.sp, color = colors.text)
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("显示名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = warmTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                if (type == ProviderType.OPENAI_COMPATIBLE) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        placeholder = { Text("https://api.deepseek.com/v1", color = colors.text3) },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        colors = warmTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text(if (initial != null && container.modelRouter.hasApiKey(initial)) "API Key（留空保持不变）" else "API Key（本地 Ollama 可留空）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        colors = warmTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    val installed by container.localModelManager.installedModels.collectAsStateWithLifecycle()
                    if (installed.isNotEmpty()) {
                        Text("选择已安装模型：", fontSize = 11.5.sp, color = colors.text3)
                        installed.forEach { m ->
                            AssistChip(
                                onClick = {
                                    localPath = m.path
                                    modelId = m.name
                                    supportsTools = false
                                },
                                label = { Text("${m.name} (${formatMb(m.sizeBytes)})", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = localPath,
                        onValueChange = { localPath = it },
                        label = { Text("本地模型路径 (.litertlm)") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        colors = warmTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Model ID") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = warmTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (type == ProviderType.OPENAI_COMPATIBLE) {
                    OutlinedButton(
                        onClick = {
                            showModelPicker = true
                            fetchingModels = true
                            modelFetchError = null
                            val draft = buildDraft()
                            val keyArg = if (apiKey.isBlank() && initial != null) null else apiKey
                            scope.launch {
                                val res = container.modelRouter.fetchModels(draft, keyArg, forceRefresh = false)
                                res.fold(
                                    onSuccess = { list -> availableModels = list },
                                    onFailure = { err -> modelFetchError = err.message ?: "拉取模型列表失败" }
                                )
                                fetchingModels = false
                            }
                        },
                        enabled = !fetchingModels,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (fetchingModels) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.accent)
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text("拉取并选择模型", color = colors.text)
                    }
                }
                OutlinedTextField(
                    value = maxContext,
                    onValueChange = { maxContext = it.filter(Char::isDigit) },
                    label = { Text("最大上下文 Tokens") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = warmTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("支持原生 Tool Calling", fontSize = 12.5.sp, color = colors.text, modifier = Modifier.weight(1f))
                    PocketSwitch(checked = supportsTools, onCheckedChange = { supportsTools = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("支持 Vision 多模态识图", fontSize = 12.5.sp, color = colors.text, modifier = Modifier.weight(1f))
                    PocketSwitch(checked = supportsVision, onCheckedChange = { supportsVision = it })
                }

                OutlinedButton(
                    onClick = {
                        testing = true
                        testResult = null
                        val draft = buildDraft()
                        val keyArg = if (apiKey.isBlank() && initial != null) null else apiKey
                        scope.launch {
                            val res = container.modelRouter.createProviderWithPlainKey(draft, keyArg).testConnection()
                            testResult = if (res.success) "✓ ${res.message}" else "✕ ${res.message}"
                            testing = false
                        }
                    },
                    enabled = !testing,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.accent)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("测试连通性", color = colors.text)
                }

                if (testResult != null) {
                    Text(
                        text = testResult.orEmpty(),
                        fontSize = 12.sp,
                        color = if (testResult!!.startsWith("✓")) colors.success else colors.danger
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val keyArg = if (apiKey.isBlank() && initial != null) null else apiKey
                    onSaved(buildDraft(), keyArg)
                },
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = colors.text2) }
        }
    )

    if (showModelPicker) {
        val pickerCapabilities = remember(availableModels, baseUrl, type, supportsTools, supportsVision, maxContext) {
            val fallback = ModelCapabilities(
                supportsToolCalling = supportsTools,
                supportsVision = supportsVision,
                maxContextTokens = maxContext.toIntOrNull()?.coerceAtLeast(1_000) ?: 32_000
            )
            availableModels.associateWith { id ->
                container.modelRouter.resolveCapabilitiesForModel(
                    baseUrl = if (type == ProviderType.OPENAI_COMPATIBLE) baseUrl.trim() else null,
                    modelId = id,
                    type = type,
                    fallback = fallback
                )
            }
        }
        ModelPickerDialog(
            title = "选择模型",
            currentModelId = modelId,
            models = availableModels,
            isLoading = fetchingModels,
            errorMessage = modelFetchError,
            modelCapabilities = pickerCapabilities,
            onRefresh = {
                fetchingModels = true
                modelFetchError = null
                val draft = buildDraft()
                val keyArg = if (apiKey.isBlank() && initial != null) null else apiKey
                scope.launch {
                    val res = container.modelRouter.fetchModels(draft, keyArg, forceRefresh = true)
                    res.fold(
                        onSuccess = { list -> availableModels = list },
                        onFailure = { err -> modelFetchError = err.message ?: "拉取模型列表失败" }
                    )
                    fetchingModels = false
                }
            },
            onSelect = { selected ->
                modelId = selected
                pickerCapabilities[selected]?.let { cap ->
                    if (cap.isKnownModel) {
                        maxContext = cap.maxContextTokens.toString()
                        supportsVision = cap.supportsVision
                    }
                }
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false }
        )
    }
}
