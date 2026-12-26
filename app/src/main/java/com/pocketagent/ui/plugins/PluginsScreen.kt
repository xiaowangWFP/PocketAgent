package com.pocketagent.ui.plugins

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.plugin.HttpServicePlugin
import com.pocketagent.core.plugin.McpServerPlugin
import com.pocketagent.core.plugin.McpToolSchema
import com.pocketagent.core.plugin.McpTransport
import com.pocketagent.core.plugin.SkillActivationMode
import com.pocketagent.core.plugin.SkillMarkdownParser
import com.pocketagent.core.plugin.SkillPlugin
import com.pocketagent.di.AppContainer
import com.pocketagent.ui.common.PocketSegmentedControl
import com.pocketagent.ui.common.PocketSwitch
import com.pocketagent.ui.common.PocketTopBar
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.util.UUID

@Composable
fun PluginsScreen(
    container: AppContainer,
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = PocketTheme.colors
    val scope = rememberCoroutineScope()
    val pluginState by container.pluginManager.state.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    var showSkillDialog by remember { mutableStateOf(false) }
    var editingSkill by remember { mutableStateOf<SkillPlugin?>(null) }

    var showMcpDialog by remember { mutableStateOf(false) }
    var editingMcp by remember { mutableStateOf<McpServerPlugin?>(null) }
    var syncingMcpId by remember { mutableStateOf<String?>(null) }
    var expandedMcpId by remember { mutableStateOf<String?>(null) }

    var showHttpDialog by remember { mutableStateOf(false) }
    var editingHttp by remember { mutableStateOf<HttpServicePlugin?>(null) }

    val skillMdPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val imported = runCatching {
                    val fileName = context.contentResolver
                        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        ?: "imported_skill.md"
                    val raw = context.contentResolver.openInputStream(uri)?.use {
                        it.bufferedReader(Charsets.UTF_8).readText()
                    } ?: error("无法读取文件内容")
                    if (raw.isBlank()) error("文件内容为空")
                    container.pluginManager.importSkillFromMarkdown(raw, fileName)
                }
                withContext(Dispatchers.Main) {
                    imported.fold(
                        onSuccess = { statusMessage = "已导入 Skill：${it.name}" },
                        onFailure = { statusMessage = "导入失败：${it.message}" }
                    )
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        PocketTopBar(title = "外接插件", onBack = onBack)

        AnimatedVisibility(visible = statusMessage != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
                color = colors.successSoft,
                border = BorderStroke(1.dp, colors.borderSoft)
            ) {
                Text(
                    text = statusMessage.orEmpty(),
                    fontSize = 12.sp,
                    color = colors.success,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "plugin_tabs") {
                PocketSegmentedControl(
                    options = listOf(
                        "Skills (${pluginState.skills.size})",
                        "MCP 服务 (${pluginState.mcpServers.size})",
                        "HTTP 接口 (${pluginState.httpServices.size})"
                    ),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it }
                )
            }

            when (selectedTab) {
                0 -> {
                    item(key = "skills_actions") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "支持导入 SKILL.md（含 YAML frontmatter）或直接从 Documents/PocketAgent/skills/ 批量扫描。按需 Skill 仅暴露轻量摘要，匹配时自动调用 use_skill 加载正文。",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.text2
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { skillMdPicker.launch(arrayOf("*/*")) },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier.weight(1f)
                                ) { Text("导入 .md", fontSize = 12.5.sp, color = colors.text) }
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val res = container.pluginManager.scanExternalSkillsDir()
                                            res.fold(
                                                onSuccess = { n ->
                                                    statusMessage = if (n > 0) "已从 skills 目录导入/更新 $n 个 Skill。"
                                                    else "未在 Documents/PocketAgent/skills/ 找到 .md 或 SKILL.md 文件（目录已自动创建）。"
                                                },
                                                onFailure = { statusMessage = "扫描目录失败：${it.message}" }
                                            )
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier.weight(1f)
                                ) { Text("扫描目录", fontSize = 12.5.sp, color = colors.text) }
                                Button(
                                    onClick = {
                                        editingSkill = null
                                        showSkillDialog = true
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                                    modifier = Modifier.weight(0.95f)
                                ) { Text("新建", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
                            }
                        }
                    }

                    if (pluginState.skills.isEmpty()) {
                        item(key = "skills_empty") {
                            EmptyHintCard("暂无外接 Skill。\n点击「导入 .md」「扫描目录」或「新建」添加自定义技能指令。")
                        }
                    } else {
                        items(pluginState.skills, key = { it.id }) { skill ->
                            SkillCard(
                                skill = skill,
                                onToggle = { container.pluginManager.toggleSkill(skill.id, it) },
                                onEdit = {
                                    editingSkill = skill
                                    showSkillDialog = true
                                },
                                onDelete = {
                                    container.pluginManager.deleteSkill(skill.id)
                                    statusMessage = "已删除 Skill：${skill.name}"
                                }
                            )
                        }
                    }
                }

                1 -> {
                    item(key = "mcp_header") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "连接远程 MCP Server（支持 Streamable HTTP 与 Legacy SSE）。Android 端不内置子进程运行时，本地 stdio MCP 可用网关桥接成 HTTP 后填入。",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.text2
                            )
                            Button(
                                onClick = {
                                    editingMcp = null
                                    showMcpDialog = true
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(AppIcons.Plus, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("添加 MCP 服务", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    if (pluginState.mcpServers.isEmpty()) {
                        item(key = "mcp_empty") {
                            EmptyHintCard("暂无 MCP 服务。\n添加 Streamable HTTP 或 SSE 地址后，同步工具列表即可直接被 Agent 调用。")
                        }
                    } else {
                        items(pluginState.mcpServers, key = { it.id }) { server ->
                            McpServerCard(
                                server = server,
                                isSyncing = syncingMcpId == server.id,
                                isExpanded = expandedMcpId == server.id,
                                onToggleExpand = {
                                    expandedMcpId = if (expandedMcpId == server.id) null else server.id
                                },
                                onToggle = { container.pluginManager.toggleMcpServer(server.id, it) },
                                onSync = {
                                    syncingMcpId = server.id
                                    scope.launch {
                                        val res = container.pluginManager.syncMcpServer(server.id)
                                        res.fold(
                                            onSuccess = { list ->
                                                statusMessage = "已同步「${server.name}」：发现 ${list.size} 个工具。"
                                            },
                                            onFailure = { err ->
                                                statusMessage = "同步「${server.name}」失败：${err.message}"
                                            }
                                        )
                                        syncingMcpId = null
                                    }
                                },
                                onEdit = {
                                    editingMcp = server
                                    showMcpDialog = true
                                },
                                onDelete = {
                                    container.pluginManager.deleteMcpServer(server.id)
                                    statusMessage = "已删除 MCP 服务：${server.name}"
                                }
                            )
                        }
                    }
                }

                2 -> {
                    item(key = "http_header") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "将任意 REST API / Webhook 封装为原生工具（支持 {{param}} URL 模板替换、GET 查询参数与 POST/PUT JSON Body），密钥自动由 AndroidKeyStore 加密保存。",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.text2
                            )
                            Button(
                                onClick = {
                                    editingHttp = null
                                    showHttpDialog = true
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(AppIcons.Plus, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("添加 HTTP 接口", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    if (pluginState.httpServices.isEmpty()) {
                        item(key = "http_empty") {
                            EmptyHintCard("暂无 HTTP 服务插件。\n可将天气查询、Notion、Bark 通知等接口直接桥接成 Agent 工具。")
                        }
                    } else {
                        items(pluginState.httpServices, key = { it.id }) { svc ->
                            HttpServiceCard(
                                service = svc,
                                onToggle = { container.pluginManager.toggleHttpService(svc.id, it) },
                                onEdit = {
                                    editingHttp = svc
                                    showHttpDialog = true
                                },
                                onDelete = {
                                    container.pluginManager.deleteHttpService(svc.id)
                                    statusMessage = "已删除 HTTP 接口：${svc.name}"
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSkillDialog) {
        SkillEditDialog(
            initial = editingSkill,
            onDismiss = { showSkillDialog = false },
            onSave = { skill ->
                container.pluginManager.saveSkill(skill)
                statusMessage = "已保存 Skill：${skill.name}"
                showSkillDialog = false
            }
        )
    }

    if (showMcpDialog) {
        McpServerEditDialog(
            initial = editingMcp,
            container = container,
            onDismiss = { showMcpDialog = false },
            onSave = { server, secret ->
                container.pluginManager.saveMcpServer(server, secret)
                statusMessage = "已保存 MCP 服务：${server.name}"
                showMcpDialog = false
            }
        )
    }

    if (showHttpDialog) {
        HttpServiceEditDialog(
            initial = editingHttp,
            container = container,
            onDismiss = { showHttpDialog = false },
            onSave = { svc, secret ->
                container.pluginManager.saveHttpService(svc, secret)
                statusMessage = "已保存 HTTP 接口：${svc.name}"
                showHttpDialog = false
            }
        )
    }
}

@Composable
private fun EmptyHintCard(text: String) {
    val colors = PocketTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = colors.text3,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 32.dp)
        )
    }
}

@Composable
private fun SkillCard(
    skill: SkillPlugin,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = PocketTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = skill.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        BadgeChip(
                            text = if (skill.activationMode == SkillActivationMode.ALWAYS) "常驻" else "按需",
                            bg = if (skill.activationMode == SkillActivationMode.ALWAYS) colors.accentSoft else colors.surface2,
                            fg = if (skill.activationMode == SkillActivationMode.ALWAYS) colors.accentStrong else colors.text2
                        )
                    }
                    Text(
                        text = skill.description,
                        fontSize = 12.sp,
                        color = colors.text2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                PocketSwitch(checked = skill.enabled, onCheckedChange = onToggle)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${skill.instructions.length} 字符${skill.sourcePath?.let { " · 文件导入" }.orEmpty()}",
                    fontSize = 11.sp,
                    color = colors.text3
                )
                Row {
                    IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = colors.text3, modifier = Modifier.size(15.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除", tint = colors.text3, modifier = Modifier.size(15.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun McpServerCard(
    server: McpServerPlugin,
    isSyncing: Boolean,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onSync: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = PocketTheme.colors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .clickable(onClick = onToggleExpand),
        shape = RoundedCornerShape(15.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = server.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        BadgeChip(
                            text = if (server.transport == McpTransport.SSE) "SSE" else "HTTP",
                            bg = colors.surface2,
                            fg = colors.text2
                        )
                        RiskBadge(server.riskLevel)
                    }
                    Text(
                        text = server.endpointUrl,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = colors.text3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                PocketSwitch(checked = server.enabled, onCheckedChange = onToggle)
            }

            if (!server.lastError.isNullOrBlank()) {
                Text(
                    text = "✕ ${server.lastError}",
                    fontSize = 11.sp,
                    color = colors.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (server.cachedTools.isEmpty()) {
                        if (server.lastError.isNullOrBlank()) "尚未同步工具 · 点击右侧「同步工具」拉取"
                        else "0 个工具"
                    } else {
                        "已发现 ${server.cachedTools.size} 个工具${if (isExpanded) " ▲" else " ▼"}"
                    },
                    fontSize = 11.5.sp,
                    color = colors.text2,
                    modifier = Modifier.weight(1f)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onSync, enabled = !isSyncing) {
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = colors.accent)
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text("同步工具", fontSize = 12.sp, color = colors.accentStrong)
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = colors.text3, modifier = Modifier.size(15.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除", tint = colors.text3, modifier = Modifier.size(15.dp))
                    }
                }
            }

            AnimatedVisibility(visible = isExpanded && server.cachedTools.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)
                    server.cachedTools.forEach { tool ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.bg)
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = SkillMarkdownParser.sanitizeToolName("mcp", server.name, tool.name),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                color = colors.text
                            )
                            if (tool.description.isNotBlank()) {
                                Text(
                                    text = tool.description,
                                    fontSize = 11.sp,
                                    color = colors.text3,
                                    maxLines = 2,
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

@Composable
private fun HttpServiceCard(
    service: HttpServicePlugin,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = PocketTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = service.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        BadgeChip(text = service.method.uppercase(), bg = colors.surface2, fg = colors.text2)
                        RiskBadge(service.riskLevel)
                    }
                    Text(
                        text = SkillMarkdownParser.sanitizeToolName("ext", service.toolSlug.ifBlank { service.name }),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = colors.accentStrong,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    Text(
                        text = service.urlTemplate,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = colors.text3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                PocketSwitch(checked = service.enabled, onCheckedChange = onToggle)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = service.description.ifBlank { "无描述" },
                    fontSize = 11.5.sp,
                    color = colors.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row {
                    IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = colors.text3, modifier = Modifier.size(15.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除", tint = colors.text3, modifier = Modifier.size(15.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun BadgeChip(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 1.5.dp)
    ) {
        Text(text = text, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = fg)
    }
}

@Composable
private fun RiskBadge(level: RiskLevel) {
    val colors = PocketTheme.colors
    val (label, bg, fg) = when (level) {
        RiskLevel.READ_ONLY -> Triple("只读", colors.successSoft, colors.success)
        RiskLevel.SAFE_WRITE -> Triple("轻量写", colors.surface2, colors.text2)
        RiskLevel.CONFIRM_REQUIRED -> Triple("必确认", colors.accentSoft, colors.accentStrong)
    }
    BadgeChip(label, bg, fg)
}

@Composable
private fun pluginFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = PocketTheme.colors.accent,
    unfocusedBorderColor = PocketTheme.colors.border,
    focusedContainerColor = PocketTheme.colors.bg,
    unfocusedContainerColor = PocketTheme.colors.bg,
    focusedTextColor = PocketTheme.colors.text,
    unfocusedTextColor = PocketTheme.colors.text
)

@Composable
private fun SkillEditDialog(
    initial: SkillPlugin?,
    onDismiss: () -> Unit,
    onSave: (SkillPlugin) -> Unit
) {
    val colors = PocketTheme.colors
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var description by remember { mutableStateOf(initial?.description.orEmpty()) }
    var instructions by remember { mutableStateOf(initial?.instructions.orEmpty()) }
    var modeIdx by remember {
        mutableIntStateOf(if (initial?.activationMode == SkillActivationMode.ALWAYS) 1 else 0)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = {
            Text(
                text = if (initial == null) "新建 Skill" else "编辑 Skill",
                fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.text
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("一句话触发摘要") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                PocketSegmentedControl(
                    options = listOf("按需加载（省 Token）", "常驻注入"),
                    selectedIndex = modeIdx,
                    onSelect = { modeIdx = it }
                )
                OutlinedTextField(
                    value = instructions,
                    onValueChange = { instructions = it },
                    label = { Text("Markdown 指令正文") },
                    minLines = 5,
                    maxLines = 10,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val skill = SkillPlugin(
                        id = initial?.id ?: "skill_${UUID.randomUUID().toString().take(8)}",
                        name = name.trim(),
                        description = description.trim().ifEmpty { name.trim() },
                        instructions = instructions.trim(),
                        activationMode = if (modeIdx == 1) SkillActivationMode.ALWAYS else SkillActivationMode.ON_DEMAND,
                        enabled = initial?.enabled ?: true,
                        sourcePath = initial?.sourcePath
                    )
                    onSave(skill)
                },
                enabled = name.isNotBlank() && instructions.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = colors.text2) }
        }
    )
}

@Composable
private fun McpServerEditDialog(
    initial: McpServerPlugin?,
    container: AppContainer,
    onDismiss: () -> Unit,
    onSave: (McpServerPlugin, String?) -> Unit
) {
    val colors = PocketTheme.colors
    val scope = rememberCoroutineScope()
    val serverId = remember(initial) { initial?.id ?: "mcp_${UUID.randomUUID().toString().take(8)}" }

    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var endpointUrl by remember { mutableStateOf(initial?.endpointUrl.orEmpty()) }
    var transportIdx by remember { mutableIntStateOf(if (initial?.transport == McpTransport.SSE) 1 else 0) }
    var authHeader by remember { mutableStateOf(initial?.authHeaderName ?: "Authorization") }
    var authSecret by remember { mutableStateOf("") }
    var extraHeaders by remember { mutableStateOf(initial?.extraHeadersJson ?: "{}") }
    var riskIdx by remember {
        mutableIntStateOf(
            when (initial?.riskLevel) {
                RiskLevel.READ_ONLY -> 2
                RiskLevel.SAFE_WRITE -> 1
                else -> 0
            }
        )
    }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var discoveredTools by remember { mutableStateOf(initial?.cachedTools.orEmpty()) }

    fun buildDraft(): McpServerPlugin = McpServerPlugin(
        id = serverId,
        name = name.trim().ifEmpty { "MCP 服务" },
        endpointUrl = endpointUrl.trim(),
        transport = if (transportIdx == 1) McpTransport.SSE else McpTransport.STREAMABLE_HTTP,
        authHeaderName = authHeader.trim().ifEmpty { "Authorization" },
        authSecretRef = initial?.authSecretRef,
        extraHeadersJson = extraHeaders.trim().ifEmpty { "{}" },
        riskLevel = when (riskIdx) {
            2 -> RiskLevel.READ_ONLY
            1 -> RiskLevel.SAFE_WRITE
            else -> RiskLevel.CONFIRM_REQUIRED
        },
        enabled = initial?.enabled ?: true,
        cachedTools = discoveredTools,
        lastSyncAt = if (discoveredTools.isNotEmpty()) System.currentTimeMillis() else initial?.lastSyncAt
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = {
            Text(
                text = if (initial == null) "添加 MCP 服务" else "编辑 MCP 服务",
                fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.text
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("服务名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = endpointUrl,
                    onValueChange = { endpointUrl = it },
                    label = { Text("端点 URL") },
                    placeholder = { Text("https://example.com/mcp", color = colors.text3) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                PocketSegmentedControl(
                    options = listOf("Streamable HTTP", "SSE"),
                    selectedIndex = transportIdx,
                    onSelect = { transportIdx = it }
                )
                OutlinedTextField(
                    value = authHeader,
                    onValueChange = { authHeader = it },
                    label = { Text("鉴权 Header 名") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authSecret,
                    onValueChange = { authSecret = it },
                    label = {
                        Text(
                            if (initial != null && container.pluginManager.hasSecret(initial.authSecretRef)) {
                                "Token / API Key（留空保持不变）"
                            } else {
                                "Token / API Key（无鉴权留空）"
                            }
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = extraHeaders,
                    onValueChange = { extraHeaders = it },
                    label = { Text("附加 Headers (JSON)") },
                    maxLines = 3,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Text("默认风险等级", fontSize = 11.5.sp, color = colors.text3)
                PocketSegmentedControl(
                    options = listOf("必确认", "轻量写", "只读"),
                    selectedIndex = riskIdx,
                    onSelect = { riskIdx = it }
                )
                OutlinedButton(
                    onClick = {
                        testing = true
                        testResult = null
                        val draft = buildDraft()
                        val secretArg = if (authSecret.isBlank() && initial != null) null else authSecret
                        scope.launch {
                            val res = container.pluginManager.syncMcpServerDirect(
                                server = draft,
                                authSecretOverride = secretArg,
                                persistResult = false
                            )
                            res.fold(
                                onSuccess = { list ->
                                    discoveredTools = list
                                    testResult = "✓ 成功发现 ${list.size} 个工具"
                                },
                                onFailure = { err ->
                                    testResult = "✕ ${err.message}"
                                }
                            )
                            testing = false
                        }
                    },
                    enabled = !testing && endpointUrl.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = colors.accent)
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text("测试并拉取工具", color = colors.text)
                }
                testResult?.let { msg ->
                    Text(
                        text = msg,
                        fontSize = 12.sp,
                        color = if (msg.startsWith("✓")) colors.success else colors.danger
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val secretArg = if (authSecret.isBlank() && initial != null) null else authSecret
                    onSave(buildDraft(), secretArg)
                },
                enabled = name.isNotBlank() && endpointUrl.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = colors.text2) }
        }
    )
}

@Composable
private fun HttpServiceEditDialog(
    initial: HttpServicePlugin?,
    container: AppContainer,
    onDismiss: () -> Unit,
    onSave: (HttpServicePlugin, String?) -> Unit
) {
    val colors = PocketTheme.colors
    val scope = rememberCoroutineScope()
    val serviceId = remember(initial) { initial?.id ?: "http_${UUID.randomUUID().toString().take(8)}" }

    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var toolSlug by remember { mutableStateOf(initial?.toolSlug.orEmpty()) }
    var description by remember { mutableStateOf(initial?.description.orEmpty()) }
    var methodIdx by remember {
        mutableIntStateOf(
            when (initial?.method?.uppercase()) {
                "GET" -> 0
                "PUT" -> 2
                else -> 1
            }
        )
    }
    var urlTemplate by remember { mutableStateOf(initial?.urlTemplate.orEmpty()) }
    var authHeader by remember { mutableStateOf(initial?.authHeaderName ?: "Authorization") }
    var authSecret by remember { mutableStateOf("") }
    var extraHeaders by remember { mutableStateOf(initial?.extraHeadersJson ?: "{}") }
    var paramsSchema by remember {
        mutableStateOf(
            initial?.parametersSchemaJson
                ?: """{"type":"object","properties":{"query":{"type":"string","description":"查询参数"}}}"""
        )
    }
    var riskIdx by remember {
        mutableIntStateOf(
            when (initial?.riskLevel) {
                RiskLevel.READ_ONLY -> 2
                RiskLevel.SAFE_WRITE -> 1
                else -> 0
            }
        )
    }
    var testArgsJson by remember { mutableStateOf("{}") }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    fun buildDraft(): HttpServicePlugin = HttpServicePlugin(
        id = serviceId,
        name = name.trim(),
        toolSlug = toolSlug.trim().ifEmpty { name.trim() },
        description = description.trim(),
        method = when (methodIdx) {
            0 -> "GET"
            2 -> "PUT"
            else -> "POST"
        },
        urlTemplate = urlTemplate.trim(),
        authHeaderName = authHeader.trim().ifEmpty { "Authorization" },
        authSecretRef = initial?.authSecretRef,
        extraHeadersJson = extraHeaders.trim().ifEmpty { "{}" },
        parametersSchemaJson = paramsSchema.trim(),
        riskLevel = when (riskIdx) {
            2 -> RiskLevel.READ_ONLY
            1 -> RiskLevel.SAFE_WRITE
            else -> RiskLevel.CONFIRM_REQUIRED
        },
        enabled = initial?.enabled ?: true
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = {
            Text(
                text = if (initial == null) "添加 HTTP 接口" else "编辑 HTTP 接口",
                fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.text
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("显示名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = toolSlug,
                    onValueChange = { toolSlug = it },
                    label = { Text("工具标识（英文/数字/下划线）") },
                    placeholder = { Text("weather_query", color = colors.text3) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("工具说明（给模型看）") },
                    maxLines = 2,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                PocketSegmentedControl(
                    options = listOf("GET", "POST", "PUT"),
                    selectedIndex = methodIdx,
                    onSelect = { methodIdx = it }
                )
                OutlinedTextField(
                    value = urlTemplate,
                    onValueChange = { urlTemplate = it },
                    label = { Text("URL 模板（支持 {{参数名}}）") },
                    placeholder = { Text("https://api.example.com/search?q={{query}}", color = colors.text3) },
                    maxLines = 2,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authHeader,
                    onValueChange = { authHeader = it },
                    label = { Text("鉴权 Header 名") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authSecret,
                    onValueChange = { authSecret = it },
                    label = {
                        Text(
                            if (initial != null && container.pluginManager.hasSecret(initial.authSecretRef)) {
                                "Token / Key（留空保持不变）"
                            } else {
                                "Token / Key（可选）"
                            }
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = extraHeaders,
                    onValueChange = { extraHeaders = it },
                    label = { Text("附加 Headers (JSON)") },
                    maxLines = 2,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = paramsSchema,
                    onValueChange = { paramsSchema = it },
                    label = { Text("参数 JSON Schema") },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Text("默认风险等级", fontSize = 11.5.sp, color = colors.text3)
                PocketSegmentedControl(
                    options = listOf("必确认", "轻量写", "只读"),
                    selectedIndex = riskIdx,
                    onSelect = { riskIdx = it }
                )
                OutlinedTextField(
                    value = testArgsJson,
                    onValueChange = { testArgsJson = it },
                    label = { Text("测试参数 (JSON)") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = pluginFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        testing = true
                        testResult = null
                        val draft = buildDraft()
                        val secretArg = if (authSecret.isBlank() && initial != null) null else authSecret
                        scope.launch {
                            val parsedArgs = runCatching {
                                Json.parseToJsonElement(testArgsJson.trim().ifEmpty { "{}" }).jsonObject
                            }.getOrElse {
                                testResult = "✕ 测试参数不是合法 JSON 对象"
                                testing = false
                                return@launch
                            }
                            val res = container.pluginManager.testHttpServiceDirect(
                                service = draft,
                                authSecretOverride = secretArg,
                                sampleArgs = parsedArgs
                            )
                            val snippet = res.content.replace('\n', ' ').take(180)
                            testResult = if (res.success) "✓ $snippet" else "✕ $snippet"
                            testing = false
                        }
                    },
                    enabled = !testing && urlTemplate.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = colors.accent)
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text("测试调用", color = colors.text)
                }
                testResult?.let { msg ->
                    Text(
                        text = msg,
                        fontSize = 12.sp,
                        color = if (msg.startsWith("✓")) colors.success else colors.danger,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val secretArg = if (authSecret.isBlank() && initial != null) null else authSecret
                    onSave(buildDraft(), secretArg)
                },
                enabled = name.isNotBlank() && urlTemplate.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = colors.text2) }
        }
    )
}
