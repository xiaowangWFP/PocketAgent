package com.pocketagent.ui.chat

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagent.core.agent.ApprovalCategory
import com.pocketagent.core.agent.ApprovalDecision
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.PendingApproval
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketAgentTheme
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.CompletableDeferred

@Composable
fun ApprovalCard(
    approval: PendingApproval,
    onDecision: (ApprovalDecision) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = PocketTheme.colors
    val selectedState = remember(approval.approvalId) {
        mutableStateMapOf<String, Boolean>().apply {
            approval.previewItems.forEach { put(it.id, it.defaultSelected) }
        }
    }
    val selectedIds = selectedState.filterValues { it }.keys
    val hasChecklist = approval.previewItems.isNotEmpty()

    val isExternalJump = approval.category == ApprovalCategory.EXTERNAL_JUMP
    var rememberMenuExpanded by remember(approval.approvalId) { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border),
        shadowElevation = 4.dp
    ) {
        if (isExternalJump) {
            val preview = approval.previewItems.firstOrNull()
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(colors.accentSoft)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "跳转确认",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accentStrong
                        )
                    }
                    Text(
                        text = approval.title,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (preview != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.surface2)
                                .padding(horizontal = 5.dp, vertical = 1.5.dp)
                        ) {
                            Text(
                                text = preview.actionLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.text2
                            )
                        }
                        Text(
                            text = preview.source,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (!preview.target.isNullOrBlank()) {
                        Text(
                            text = "→ ${preview.target}",
                            fontSize = 10.5.sp,
                            color = colors.text3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
                if (approval.summary.isNotBlank() && approval.summary != preview?.source) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = approval.summary,
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        color = colors.text2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box {
                        OutlinedButton(
                            onClick = { rememberMenuExpanded = true },
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, colors.border),
                            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(
                                text = "此对话不再询问？",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.text2,
                                maxLines = 1,
                                softWrap = false
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Icon(
                                imageVector = AppIcons.ChevronDown,
                                contentDescription = null,
                                tint = colors.text2,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = rememberMenuExpanded,
                            onDismissRequest = { rememberMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "允许",
                                        fontSize = 13.sp,
                                        color = colors.accentStrong,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                onClick = {
                                    rememberMenuExpanded = false
                                    onDecision(
                                        ApprovalDecision.Approved(
                                            selectedIds = null,
                                            rememberForSession = true
                                        )
                                    )
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "拒绝",
                                        fontSize = 13.sp,
                                        color = colors.danger,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                onClick = {
                                    rememberMenuExpanded = false
                                    onDecision(
                                        ApprovalDecision.Rejected(
                                            reason = "用户已设置本对话拒绝跳转",
                                            rememberForSession = true
                                        )
                                    )
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    OutlinedButton(
                        onClick = { onDecision(ApprovalDecision.Rejected("用户拒绝")) },
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, colors.border),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            text = "拒绝",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.text2,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onDecision(ApprovalDecision.Approved(null)) },
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            text = "允许",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        } else {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.accentSoft)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "需要你确认",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accentStrong
                    )
                }
                Text(
                    text = approval.title,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            if (approval.summary.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = approval.summary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = colors.text2
                )
            }

            if (hasChecklist) {
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)
                Spacer(modifier = Modifier.height(6.dp))

                Column(
                    modifier = Modifier
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    approval.previewItems.forEach { item ->
                        val checked = selectedState[item.id] ?: true
                        val isTrash = item.actionLabel.contains("回收") || item.actionLabel.contains("删除") || item.actionLabel.contains("DELETE")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { selectedState[item.id] = !checked }
                                .padding(horizontal = 4.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(RoundedCornerShape(4.5.dp))
                                    .background(if (checked) colors.accent else Color.Transparent)
                                    .border(
                                        width = 1.5.dp,
                                        color = if (checked) colors.accent else colors.text3,
                                        shape = RoundedCornerShape(4.5.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (checked) {
                                    Icon(
                                        imageVector = AppIcons.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(11.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(if (isTrash) colors.dangerSoft else colors.surface2)
                                            .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                    ) {
                                        Text(
                                            text = item.actionLabel,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isTrash) colors.danger else colors.text2
                                        )
                                    }
                                    Text(
                                        text = item.source,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                if (!item.target.isNullOrBlank()) {
                                    Text(
                                        text = "→ ${item.target}",
                                        fontSize = 10.5.sp,
                                        color = colors.text3,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 1.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onDecision(ApprovalDecision.Rejected("用户拒绝")) },
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, colors.border),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text(
                        text = "拒绝",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.text2
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        onDecision(
                            ApprovalDecision.Approved(
                                selectedIds = if (hasChecklist) selectedIds.toSet() else null
                            )
                        )
                    },
                    enabled = !hasChecklist || selectedIds.isNotEmpty(),
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = Color.White,
                        disabledContainerColor = colors.accent.copy(alpha = 0.45f),
                        disabledContentColor = Color.White.copy(alpha = 0.85f)
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text(
                        text = if (hasChecklist) "确认执行 (${selectedIds.size})" else "确认执行",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        }
    }
}

@Preview(name = "External Jump Card", showBackground = true, widthDp = 390)
@Composable
fun ExternalJumpApprovalCardPreview() {
    PocketAgentTheme(darkTheme = false) {
        Box(
            modifier = Modifier
                .background(PocketTheme.colors.bg)
                .padding(12.dp)
        ) {
            ApprovalCard(
                approval = PendingApproval(
                    approvalId = "preview_jump_1",
                    toolName = "open_external_url",
                    title = "即将打开外部应用",
                    summary = "AI 请求跳转到外部页面查看内容",
                    previewItems = listOf(
                        DiffPreview(
                            id = "jump_1",
                            actionLabel = "打开链接",
                            source = "https://www.bilibili.com/video/BV1xx",
                            target = "哔哩哔哩"
                        )
                    ),
                    riskLevel = RiskLevel.CONFIRM_REQUIRED,
                    deferred = CompletableDeferred(),
                    category = ApprovalCategory.EXTERNAL_JUMP
                ),
                onDecision = {}
            )
        }
    }
}
