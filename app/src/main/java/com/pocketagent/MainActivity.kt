package com.pocketagent

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.data.db.ChatSessionEntity
import com.pocketagent.data.prefs.AppSettingsSnapshot
import com.pocketagent.data.worker.ScreenshotIndexWorker
import com.pocketagent.ui.automations.AutomationsScreen
import com.pocketagent.ui.chat.ChatScreen
import com.pocketagent.ui.chat.ChatViewModel
import com.pocketagent.ui.common.LocalInlineAudioPlayer
import com.pocketagent.ui.common.LocalLinkPreviewResolver
import com.pocketagent.ui.common.LocalMediaImageLoader
import com.pocketagent.ui.common.LocalVideoMetadataLoader
import com.pocketagent.ui.common.PocketCatLogo
import com.pocketagent.ui.history.HistoryScreen
import com.pocketagent.ui.plugins.PluginsScreen
import com.pocketagent.ui.settings.SettingsScreen
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketAgentTheme
import com.pocketagent.ui.theme.PocketTheme
import com.pocketagent.ui.theme.resolvePocketDarkTheme
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private enum class AppRoute {
    CHAT,
    HISTORY,
    SETTINGS,
    PLUGINS,
    AUTOMATIONS
}

class MainActivity : ComponentActivity() {

    private lateinit var chatViewModel: ChatViewModel
    private val pendingRouteToChat = mutableStateOf(0)
    private val pendingOpenSessionId = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as PocketAgentApp).container
        chatViewModel = ViewModelProvider(this, ChatViewModel.Factory(container))[ChatViewModel::class.java]

        handleSharedPrompt(intent)

        setContent {
            val settings by container.settingsPrefs.settingsFlow
                .collectAsStateWithLifecycle(initialValue = AppSettingsSnapshot())
            val darkTheme = resolvePocketDarkTheme(settings.themeMode)
            val view = LocalView.current
            SideEffect {
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = !darkTheme
                insetsController.isAppearanceLightNavigationBars = !darkTheme
            }

            PocketAgentTheme(darkTheme = darkTheme) {
                CompositionLocalProvider(
                    LocalMediaImageLoader provides container.mediaImageLoader,
                    LocalInlineAudioPlayer provides container.inlineAudioPlayer,
                    LocalVideoMetadataLoader provides container.videoMetadataLoader,
                    LocalLinkPreviewResolver provides container.linkPreviewResolver
                ) {
                    val colors = PocketTheme.colors
                var currentRoute by rememberSaveable { mutableStateOf(AppRoute.CHAT) }
                val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
                val scope = rememberCoroutineScope()
                val sessions by chatViewModel.sessions.collectAsStateWithLifecycle()
                val chatState by chatViewModel.uiState.collectAsStateWithLifecycle()
                val activeProfile by chatViewModel.activeProfile.collectAsStateWithLifecycle()
                val scheduledTasks by container.scheduledTaskManager.tasks.collectAsStateWithLifecycle()
                val enabledTaskCount = remember(scheduledTasks) { scheduledTasks.count { it.enabled } }

                val sharedRouteTrigger by pendingRouteToChat
                androidx.compose.runtime.LaunchedEffect(sharedRouteTrigger) {
                    if (sharedRouteTrigger > 0) {
                        currentRoute = AppRoute.CHAT
                    }
                }
                val openSessionReq by pendingOpenSessionId
                androidx.compose.runtime.LaunchedEffect(openSessionReq) {
                    val sid = openSessionReq
                    if (!sid.isNullOrBlank()) {
                        pendingOpenSessionId.value = null
                        currentRoute = AppRoute.CHAT
                        chatViewModel.selectSession(sid)
                    }
                }

                if (currentRoute == AppRoute.PLUGINS) {
                    BackHandler { currentRoute = AppRoute.SETTINGS }
                } else if (currentRoute != AppRoute.CHAT) {
                    BackHandler { currentRoute = AppRoute.CHAT }
                } else if (drawerState.isOpen) {
                    BackHandler { scope.launch { drawerState.close() } }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.bg)
                ) {
                    when (currentRoute) {
                        AppRoute.CHAT -> {
                            ModalNavigationDrawer(
                                drawerState = drawerState,
                                gesturesEnabled = drawerState.isOpen,
                                scrimColor = colors.scrim,
                                drawerContent = {
                                    PocketNavigationDrawerContent(
                                        sessions = sessions,
                                        currentSessionId = chatState.currentSessionId,
                                        activeProfile = activeProfile,
                                        onNewChat = {
                                            chatViewModel.createNewSession()
                                            scope.launch { drawerState.close() }
                                        },
                                        onSelectSession = { sessionId ->
                                            chatViewModel.selectSession(sessionId)
                                            scope.launch { drawerState.close() }
                                        },
                                        onDeleteSession = { sessionId ->
                                            chatViewModel.deleteSession(sessionId)
                                        },
                                        onOpenMemory = {
                                            scope.launch { drawerState.close() }
                                            currentRoute = AppRoute.HISTORY
                                        },
                                        enabledTaskCount = enabledTaskCount,
                                        onOpenAutomations = {
                                            scope.launch { drawerState.close() }
                                            currentRoute = AppRoute.AUTOMATIONS
                                        },
                                        onOpenSettings = {
                                            scope.launch { drawerState.close() }
                                            currentRoute = AppRoute.SETTINGS
                                        }
                                    )
                                }
                            ) {
                                ChatScreen(
                                    viewModel = chatViewModel,
                                    onOpenDrawer = { scope.launch { drawerState.open() } },
                                    onOpenSettings = { currentRoute = AppRoute.SETTINGS }
                                )
                            }
                        }

                        AppRoute.HISTORY -> {
                            HistoryScreen(
                                container = container,
                                onBack = { currentRoute = AppRoute.CHAT }
                            )
                        }

                        AppRoute.SETTINGS -> {
                            SettingsScreen(
                                container = container,
                                onBack = { currentRoute = AppRoute.CHAT },
                                onOpenPlugins = { currentRoute = AppRoute.PLUGINS }
                            )
                        }

                        AppRoute.PLUGINS -> {
                            PluginsScreen(
                                container = container,
                                onBack = { currentRoute = AppRoute.SETTINGS }
                            )
                        }

                        AppRoute.AUTOMATIONS -> {
                            AutomationsScreen(
                                container = container,
                                onBack = { currentRoute = AppRoute.CHAT },
                                onOpenSession = { sessionId ->
                                    currentRoute = AppRoute.CHAT
                                    chatViewModel.selectSession(sessionId)
                                }
                            )
                        }
                    }
                }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as PocketAgentApp).container.floatingOverlayManager.setAppInForeground(true)
    }

    override fun onResume() {
        super.onResume()
        if (::chatViewModel.isInitialized) {
            chatViewModel.refreshStoragePermission()
        }
    }

    override fun onStop() {
        val container = (application as PocketAgentApp).container
        container.floatingOverlayManager.setAppInForeground(false)
        container.inlineAudioPlayer.stop()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) {
            (application as PocketAgentApp).container.inlineAudioPlayer.release()
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSharedPrompt(intent)
    }

    private fun handleSharedPrompt(intent: Intent?) {
        if (BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_TRIGGER_OCR_INDEX, false) == true) {
            intent.removeExtra(EXTRA_TRIGGER_OCR_INDEX)
            ScreenshotIndexWorker.enqueueImmediate(applicationContext)
        }
        if (BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_PREVIEW_OVERLAY, false) == true) {
            intent.removeExtra(EXTRA_PREVIEW_OVERLAY)
            (application as PocketAgentApp).container.floatingOverlayManager.showPreview(8_000L)
        }
        val openSid = intent?.getStringExtra(EXTRA_OPEN_SESSION_ID)
        if (!openSid.isNullOrBlank()) {
            intent.removeExtra(EXTRA_OPEN_SESSION_ID)
            pendingOpenSessionId.value = openSid
            return
        }
        val prompt = intent?.getStringExtra(EXTRA_SHARED_PROMPT) ?: return
        intent.removeExtra(EXTRA_SHARED_PROMPT)
        if (prompt.isNotBlank()) {
            pendingRouteToChat.value += 1
            chatViewModel.handleIncomingPrompt(prompt)
        }
    }

    companion object {
        const val EXTRA_SHARED_PROMPT = "extra_shared_prompt"
        const val EXTRA_OPEN_SESSION_ID = "extra_open_session_id"
        const val EXTRA_TRIGGER_OCR_INDEX = "extra_trigger_ocr_index"
        const val EXTRA_PREVIEW_OVERLAY = "extra_preview_overlay"
    }
}

@Composable
private fun PocketNavigationDrawerContent(
    sessions: List<ChatSessionEntity>,
    currentSessionId: String?,
    activeProfile: ModelProfile?,
    enabledTaskCount: Int,
    onNewChat: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onOpenMemory: () -> Unit,
    onOpenAutomations: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = PocketTheme.colors
    var searchQuery by remember { mutableStateOf("") }

    val groupedSessions = remember(sessions, searchQuery) {
        val q = searchQuery.trim()
        val filtered = if (q.isEmpty()) {
            sessions
        } else {
            sessions.filter { it.title.contains(q, ignoreCase = true) }
        }
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val yesterday = today.minusDays(1)
        val weekAgo = today.minusDays(7)
        val buckets = linkedMapOf(
            "今天" to mutableListOf<ChatSessionEntity>(),
            "昨天" to mutableListOf(),
            "7 天内" to mutableListOf(),
            "更早" to mutableListOf()
        )
        for (sess in filtered.sortedByDescending { it.updatedAt }) {
            val d = Instant.ofEpochMilli(sess.updatedAt).atZone(zone).toLocalDate()
            val label = when {
                !d.isBefore(today) -> "今天"
                d == yesterday -> "昨天"
                !d.isBefore(weekAgo) -> "7 天内"
                else -> "更早"
            }
            buckets.getValue(label).add(sess)
        }
        buckets.filterValues { it.isNotEmpty() }.toList()
    }

    val modelLabel = remember { Build.MODEL.orEmpty().ifBlank { "Android" } }
    val avatarInitials = remember(modelLabel) {
        modelLabel.filter { it.isLetterOrDigit() }.take(2).uppercase().ifBlank { "PA" }
    }
    val providerSub = remember(activeProfile) {
        if (activeProfile == null) {
            "尚未配置模型"
        } else {
            val kind = when {
                activeProfile.type == ProviderType.LOCAL_ON_DEVICE -> "端侧离线"
                activeProfile.baseUrl?.contains("127.0.0.1") == true ||
                    activeProfile.baseUrl?.contains("192.168.") == true ||
                    activeProfile.baseUrl?.contains("localhost") == true -> "局域网模型"
                else -> "云端模型"
            }
            "$kind · ${activeProfile.name}"
        }
    }

    ModalDrawerSheet(
        modifier = Modifier
            .width(304.dp)
            .fillMaxHeight()
            .border(width = 1.dp, color = colors.border),
        drawerShape = RoundedCornerShape(0.dp),
        drawerContainerColor = colors.bg,
        drawerTonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            // Brand Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PocketCatLogo(size = 26.dp)
                Spacer(modifier = Modifier.width(9.dp))
                Text(
                    text = "PocketAgent",
                    fontFamily = FontFamily.Serif,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.text
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Search box
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = AppIcons.Search,
                        contentDescription = null,
                        tint = colors.text3,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "搜索对话",
                                fontSize = 13.5.sp,
                                color = colors.text3
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 13.5.sp,
                                color = colors.text
                            ),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Primary Navigation Actions
            DrawerNavItem(
                icon = AppIcons.Compose,
                label = "新对话",
                isPrimary = true,
                onClick = onNewChat
            )
            DrawerNavItem(
                icon = AppIcons.Book,
                label = "记忆与撤销",
                isPrimary = false,
                onClick = onOpenMemory
            )
            DrawerNavItem(
                icon = AppIcons.AlarmClock,
                label = "定时任务",
                badgeText = if (enabledTaskCount > 0) "$enabledTaskCount" else null,
                isPrimary = false,
                onClick = onOpenAutomations
            )

            HorizontalDivider(
                thickness = 1.dp,
                color = colors.borderSoft,
                modifier = Modifier.padding(top = 12.dp, bottom = 6.dp)
            )

            // Grouped Recent Sessions
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (groupedSessions.isEmpty()) {
                    item {
                        Text(
                            text = if (searchQuery.isBlank()) "暂无历史会话" else "没有匹配的会话",
                            fontSize = 13.sp,
                            color = colors.text3,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp)
                        )
                    }
                } else {
                    groupedSessions.forEach { (groupLabel, groupItems) ->
                        item(key = "hdr_$groupLabel") {
                            Text(
                                text = groupLabel,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.text3,
                                modifier = Modifier.padding(start = 10.dp, top = 10.dp, bottom = 4.dp)
                            )
                        }
                        items(groupItems, key = { it.id }) { sess ->
                            val isActive = sess.id == currentSessionId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isActive) colors.surface2 else Color.Transparent)
                                    .clickable { onSelectSession(sess.id) }
                                    .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = sess.title.ifBlank { "未命名对话" },
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                                    color = if (isActive) colors.text else colors.text2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { onDeleteSession(sess.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "删除会话",
                                        tint = colors.text3,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Device Footer (single Settings entry)
            HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.accentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = avatarInitials,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accentStrong
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "本机 · $modelLabel",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = providerSub,
                        fontSize = 11.5.sp,
                        color = colors.text3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier.size(34.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AppIcons.SettingsGear,
                        contentDescription = "设置",
                        tint = colors.text2,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerNavItem(
    icon: ImageVector,
    label: String,
    isPrimary: Boolean,
    badgeText: String? = null,
    onClick: () -> Unit
) {
    val colors = PocketTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (isPrimary) colors.accent else colors.text2,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(11.dp))
        Text(
            text = label,
            fontSize = 14.5.sp,
            fontWeight = if (isPrimary) FontWeight.SemiBold else FontWeight.Medium,
            color = if (isPrimary) colors.accentStrong else colors.text,
            modifier = Modifier.weight(1f)
        )
        if (!badgeText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(colors.accentSoft)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = badgeText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accentStrong
                )
            }
        }
    }
}
