package com.pocketagent.ui.automations

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.core.automation.ScheduleKind
import com.pocketagent.core.automation.ScheduledTask
import com.pocketagent.core.automation.ScheduledTaskPlanner
import com.pocketagent.di.AppContainer
import com.pocketagent.ui.common.PocketSwitch
import com.pocketagent.ui.common.PocketTopBar
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme

@Composable
fun AutomationsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = PocketTheme.colors
    val tasks by container.scheduledTaskManager.tasks.collectAsStateWithLifecycle()
    var showCreateDialog by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<String?>(null) }

    val checkNotifPerm: () -> Boolean = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
    var hasNotifPerm by remember { mutableStateOf(checkNotifPerm()) }
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPerm = granted
        banner = if (granted) "已开启通知权限，定时任务完成后将推送摘要。" else "未授予通知权限，任务仍会运行并写入会话列表。"
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg),
        containerColor = colors.bg,
        topBar = {
            PocketTopBar(title = "定时任务与自动化", onBack = onBack)
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = colors.accent,
                contentColor = Color.White,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.navigationBarsPadding(),
                icon = { Icon(AppIcons.Plus, contentDescription = null, modifier = Modifier.size(18.dp)) },
                text = { Text("新建任务", fontSize = 13.5.sp, fontWeight = FontWeight.Medium) }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!hasNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                item(key = "notif_perm") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surface2,
                        border = BorderStroke(1.dp, colors.border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(AppIcons.AlarmClock, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                            Text(
                                text = "开启通知权限以便接收任务完成回报",
                                fontSize = 12.sp,
                                color = colors.text2,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "去授权",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accentStrong,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            if (banner != null) {
                item(key = "banner") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = colors.successSoft,
                        border = BorderStroke(1.dp, colors.borderSoft)
                    ) {
                        Text(
                            text = banner.orEmpty(),
                            fontSize = 12.sp,
                            color = colors.success,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            item(key = "hint") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.borderSoft)
                ) {
                    Text(
                        text = "到点自动在后台调用非交互工具（如 web_browser、search_files、read_file_content、ocr_image、export_document）并写入新对话与系统通知。也可以直接在聊天里对 Agent 说“每天早上 8 点帮我搜一下科技新闻”。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.text2,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }
            }

            if (tasks.isEmpty()) {
                item(key = "empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "暂无定时任务\n点击右下角「新建任务」或直接对话创建",
                            fontSize = 13.sp,
                            color = colors.text3
                        )
                    }
                }
            } else {
                items(tasks, key = { it.id }) { task ->
                    ScheduledTaskCard(
                        task = task,
                        onToggle = { enabled ->
                            container.scheduledTaskManager.toggleTask(task.id, enabled)
                        },
                        onRunNow = {
                            container.scheduledTaskManager.runNow(task.id)
                            banner = "已提交「${task.name}」后台立即执行。"
                        },
                        onOpenSession = { sessionId -> onOpenSession(sessionId) },
                        onDelete = {
                            container.scheduledTaskManager.deleteTask(task.id)
                            banner = "已删除任务「${task.name}」。"
                        }
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateScheduledTaskDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { name, prompt, kind, delayMin, hour, minute, days, intervalHours ->
                val created = container.scheduledTaskManager.createTask(
                    name = name,
                    prompt = prompt,
                    scheduleKind = kind,
                    delayMinutes = delayMin,
                    hour = hour,
                    minute = minute,
                    daysOfWeek = days,
                    intervalHours = intervalHours
                )
                banner = "已创建「${created.name}」，下次执行：${ScheduledTaskPlanner.formatNextRunTime(created.nextRunAt)}"
                showCreateDialog = false
            }
        )
    }
}

@Composable
private fun ScheduledTaskCard(
    task: ScheduledTask,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onOpenSession: (String) -> Unit,
    onDelete: () -> Unit
) {
    val colors = PocketTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.name,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.padding(top = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.accentSoft)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = ScheduledTaskPlanner.formatScheduleLabel(task),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.accentStrong
                            )
                        }
                        if (task.enabled && task.nextRunAt != null) {
                            Text(
                                text = "下次：${ScheduledTaskPlanner.formatNextRunTime(task.nextRunAt)}",
                                fontSize = 11.sp,
                                color = colors.text3
                            )
                        }
                    }
                }
                PocketSwitch(checked = task.enabled, onCheckedChange = onToggle)
            }

            SelectionContainer {
                Text(
                    text = task.prompt,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = colors.text2,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!task.lastSummary.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = colors.bg
                ) {
                    SelectionContainer {
                        Text(
                            text = "上次（${task.lastStatus ?: "已完成"}）：${task.lastSummary}",
                            fontSize = 11.5.sp,
                            color = colors.text2,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                        .background(colors.bg)
                        .clickable(onClick = onRunNow)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text("立即执行", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.text)
                }
                if (!task.lastSessionId.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, colors.accent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                            .background(colors.accentSoft)
                            .clickable { onOpenSession(task.lastSessionId) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text("查看结果", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.accentStrong)
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "删除任务",
                        tint = colors.danger,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CreateScheduledTaskDialog(
    onDismiss: () -> Unit,
    onCreate: (
        name: String,
        prompt: String,
        kind: ScheduleKind,
        delayMinutes: Int,
        hour: Int,
        minute: Int,
        daysOfWeek: List<Int>,
        intervalHours: Int
    ) -> Unit
) {
    val colors = PocketTheme.colors
    var name by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(ScheduleKind.DAILY) }
    var delayText by remember { mutableStateOf("30") }
    var hourText by remember { mutableStateOf("8") }
    var minuteText by remember { mutableStateOf("0") }
    var intervalText by remember { mutableStateOf("6") }
    var selectedDays by remember { mutableStateOf(setOf(1, 2, 3, 4, 5)) }

    val dayLabels = listOf(1 to "一", 2 to "二", 3 to "三", 4 to "四", 5 to "五", 6 to "六", 7 to "日")
    val tfColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = colors.border,
        focusedContainerColor = colors.bg,
        unfocusedContainerColor = colors.bg
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = { Text("新建定时任务", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.text) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("任务名称") },
                    placeholder = { Text("如：早间 AI 要闻") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = tfColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("执行指令") },
                    placeholder = { Text("如：用内置浏览器搜索今日 AI 热点并总结 3 条") },
                    minLines = 3,
                    maxLines = 5,
                    shape = RoundedCornerShape(10.dp),
                    colors = tfColors,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("执行周期", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.text2)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        ScheduleKind.ONCE to "延迟单次",
                        ScheduleKind.DAILY to "每天",
                        ScheduleKind.WEEKLY to "每周",
                        ScheduleKind.INTERVAL_HOURS to "每隔 N 小时"
                    ).forEach { (k, label) ->
                        val active = kind == k
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (active) colors.accentSoft else colors.bg)
                                .border(1.dp, if (active) colors.accent else colors.border, RoundedCornerShape(9.dp))
                                .clickable { kind = k }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) colors.accentStrong else colors.text2
                            )
                        }
                    }
                }

                when (kind) {
                    ScheduleKind.ONCE -> {
                        OutlinedTextField(
                            value = delayText,
                            onValueChange = { s -> delayText = s.filter { it.isDigit() } },
                            label = { Text("多少分钟后执行") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(10.dp),
                            colors = tfColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    ScheduleKind.INTERVAL_HOURS -> {
                        OutlinedTextField(
                            value = intervalText,
                            onValueChange = { s -> intervalText = s.filter { it.isDigit() } },
                            label = { Text("间隔小时数（≥ 1）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(10.dp),
                            colors = tfColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    ScheduleKind.DAILY, ScheduleKind.WEEKLY -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = hourText,
                                onValueChange = { s -> hourText = s.filter { it.isDigit() }.take(2) },
                                label = { Text("时 (0-23)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(10.dp),
                                colors = tfColors,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = minuteText,
                                onValueChange = { s -> minuteText = s.filter { it.isDigit() }.take(2) },
                                label = { Text("分 (0-59)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(10.dp),
                                colors = tfColors,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (kind == ScheduleKind.WEEKLY) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                dayLabels.forEach { (d, lbl) ->
                                    val checked = d in selectedDays
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (checked) colors.accent else colors.bg)
                                            .border(1.dp, if (checked) colors.accent else colors.border, RoundedCornerShape(8.dp))
                                            .clickable {
                                                selectedDays = if (checked && selectedDays.size > 1) {
                                                    selectedDays - d
                                                } else {
                                                    selectedDays + d
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = lbl,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (checked) Color.White else colors.text2
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = colors.text2) }
        },
        confirmButton = {
            val valid = name.isNotBlank() && prompt.isNotBlank()
            Button(
                onClick = {
                    onCreate(
                        name.trim(),
                        prompt.trim(),
                        kind,
                        (delayText.toIntOrNull() ?: 30).coerceAtLeast(1),
                        (hourText.toIntOrNull() ?: 8).coerceIn(0, 23),
                        (minuteText.toIntOrNull() ?: 0).coerceIn(0, 59),
                        selectedDays.sorted(),
                        (intervalText.toIntOrNull() ?: 6).coerceAtLeast(1)
                    )
                },
                enabled = valid,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("创建")
            }
        }
    )
}
