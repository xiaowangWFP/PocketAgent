package com.pocketagent.ui.history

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.data.db.FileOperationLogEntity
import com.pocketagent.data.db.UserMemoryEntity
import com.pocketagent.di.AppContainer
import com.pocketagent.ui.common.PocketSegmentedControl
import com.pocketagent.ui.common.PocketTopBar
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Composable
fun HistoryScreen(
    container: AppContainer,
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = PocketTheme.colors
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }

    val memories by container.database.userMemoryDao().observeAll()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val logs by container.database.fileOperationLogDao().observeAll()
        .collectAsStateWithLifecycle(initialValue = emptyList())

    var editingMemory by remember { mutableStateOf<UserMemoryEntity?>(null) }
    var showMemoryDialog by remember { mutableStateOf(false) }
    var toastText by remember { mutableStateOf<String?>(null) }

    val groupedLogs = remember(logs) {
        logs.groupBy { it.batchId }
            .entries
            .sortedByDescending { (_, entries) -> entries.maxOfOrNull { it.createdAt } ?: 0L }
    }

    val handleRevert: (String) -> Unit = { batchId ->
        scope.launch(Dispatchers.IO) {
            val res = container.undoManager.revertBatch(batchId)
            withContext(Dispatchers.Main) {
                toastText = if (res.allSucceeded) {
                    "已还原批次 $batchId（共 ${res.restoredCount} 项）"
                } else {
                    "还原提示：${res.failures.joinToString("; ")}"
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            PocketTopBar(
                title = "记忆与撤销",
                onBack = onBack
            )

            AnimatedVisibility(visible = toastText != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = colors.successSoft
                ) {
                    Text(
                        text = toastText.orEmpty(),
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
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = if (selectedTab == 0) 92.dp else 24.dp
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "seg_control") {
                    PocketSegmentedControl(
                        options = listOf("我的记忆 (${memories.size})", "文件变更 (${groupedLogs.size})"),
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it }
                    )
                }

                if (selectedTab == 0) {
                    if (memories.isEmpty()) {
                        item(key = "mem_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp, horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "暂无个人记忆。\n点击右下角「添加记忆」记录归档习惯，Agent 每次对话都会自动遵守。",
                                    fontSize = 13.5.sp,
                                    lineHeight = 22.sp,
                                    color = colors.text2,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        items(memories, key = { it.id }) { mem ->
                            MemoryCard(
                                mem = mem,
                                onEdit = {
                                    editingMemory = mem
                                    showMemoryDialog = true
                                },
                                onDelete = {
                                    scope.launch(Dispatchers.IO) {
                                        container.database.userMemoryDao().deleteById(mem.id)
                                    }
                                }
                            )
                        }
                    }
                } else {
                    if (groupedLogs.isEmpty()) {
                        item(key = "log_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 56.dp, horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "暂无文件变更记录。\n所有通过 Agent 执行的重命名、移动和回收站清理都会记录在此，支持一键无损撤销。",
                                    fontSize = 13.5.sp,
                                    lineHeight = 22.sp,
                                    color = colors.text2,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        items(groupedLogs, key = { it.key }) { (batchId, entries) ->
                            UndoBatchCard(
                                batchId = batchId,
                                entries = entries,
                                onRevert = { handleRevert(batchId) }
                            )
                        }
                    }
                }
            }
        }

        // Extended pill terracotta FAB on Memory tab
        if (selectedTab == 0) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 16.dp, bottom = 22.dp)
                    .shadow(elevation = 6.dp, shape = CircleShape)
                    .height(44.dp)
                    .clip(CircleShape)
                    .background(colors.accent)
                    .clickable {
                        editingMemory = null
                        showMemoryDialog = true
                    }
                    .padding(start = 14.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = AppIcons.Plus,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "添加记忆",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }
        }
    }

    if (showMemoryDialog) {
        MemoryEditDialog(
            initial = editingMemory,
            onDismiss = { showMemoryDialog = false },
            onSave = { category, content ->
                val entity = UserMemoryEntity(
                    id = editingMemory?.id ?: "mem_${UUID.randomUUID().toString().take(8)}",
                    category = category,
                    content = content.trim(),
                    updatedAt = System.currentTimeMillis()
                )
                scope.launch(Dispatchers.IO) {
                    container.database.userMemoryDao().upsert(entity)
                }
                showMemoryDialog = false
            }
        )
    }
}

@Composable
private fun MemoryCard(
    mem: UserMemoryEntity,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = PocketTheme.colors
    val dateFmt = remember {
        DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault())
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SelectionContainer {
                Text(
                    text = mem.content,
                    fontSize = 13.5.sp,
                    lineHeight = 21.sp,
                    color = colors.text
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = mem.category,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.accentStrong,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.accentSoft)
                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                    )
                    Text(
                        text = "保存于 ${dateFmt.format(Instant.ofEpochMilli(mem.updatedAt))}",
                        fontSize = 11.sp,
                        color = colors.text3
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onEdit),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "编辑",
                            tint = colors.text3,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onDelete),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "删除",
                            tint = colors.text3,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UndoBatchCard(
    batchId: String,
    entries: List<FileOperationLogEntity>,
    onRevert: () -> Unit
) {
    val colors = PocketTheme.colors
    var expanded by remember { mutableStateOf(false) }
    val allReverted = entries.all { it.reverted }
    val createdAt = entries.maxOfOrNull { it.createdAt } ?: 0L
    val fmt = remember {
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(15.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(modifier = Modifier.padding(13.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (allReverted) colors.border else colors.accent)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = summarizeBatch(entries),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (allReverted) colors.text3 else colors.text,
                        textDecoration = if (allReverted) TextDecoration.LineThrough else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${fmt.format(Instant.ofEpochMilli(createdAt))} · 批次 $batchId · ${entries.size} 项",
                        fontSize = 11.sp,
                        color = colors.text3
                    )
                }
                if (allReverted) {
                    Text(
                        text = "已撤销",
                        fontSize = 11.5.sp,
                        color = colors.text3
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .border(1.dp, colors.border, CircleShape)
                            .background(colors.bg)
                            .clickable(onClick = onRevert)
                            .padding(horizontal = 11.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "撤销",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.text
                        )
                    }
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)
                    Spacer(modifier = Modifier.height(6.dp))
                    entries.forEach { e ->
                        Text(
                            text = "[${e.action}] ${e.sourcePath}",
                            fontSize = 11.5.sp,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (e.action != "MKDIR") {
                            Text(
                                text = "  → ${e.targetPath}",
                                fontSize = 11.sp,
                                color = colors.accentStrong,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun summarizeBatch(entries: List<FileOperationLogEntity>): String {
    if (entries.isEmpty()) return "文件变更"
    val first = entries.first()
    val name = File(first.sourcePath).name.ifBlank { first.sourcePath }
    return if (entries.size == 1) {
        when (first.action.uppercase()) {
            "TRASH" -> "移至回收站 $name"
            "RENAME" -> "重命名 $name"
            "MOVE" -> "移动 $name"
            "MKDIR" -> "新建目录 $name"
            else -> "${first.action} $name"
        }
    } else {
        "${first.action} 等 ${entries.size} 个文件"
    }
}

@Composable
private fun MemoryEditDialog(
    initial: UserMemoryEntity?,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    val colors = PocketTheme.colors
    var category by remember { mutableStateOf(initial?.category ?: "folder_rule") }
    var content by remember { mutableStateOf(initial?.content.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = {
            Text(
                text = if (initial == null) "新增个人记忆" else "编辑记忆",
                fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.text
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("preference", "folder_rule", "fact").forEach { cat ->
                        val selected = category == cat
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) colors.accentSoft else colors.surface2)
                                .clickable { category = cat }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = cat,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colors.accentStrong else colors.text2
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("记忆内容") },
                    placeholder = { Text("例如：电子发票统一按年月归档到 /Documents/发票/", color = colors.text3) },
                    minLines = 3,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        focusedContainerColor = colors.bg,
                        unfocusedContainerColor = colors.bg
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(category, content) },
                enabled = content.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = Color.White
                )
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.text2)
            }
        }
    )
}
