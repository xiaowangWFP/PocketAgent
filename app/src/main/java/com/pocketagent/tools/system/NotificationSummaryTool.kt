package com.pocketagent.tools.system

import android.content.Context
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.service.NotificationInboxStore
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure on-device notification digest tool reading the ring buffer maintained by NotificationInboxService.
 */
class NotificationSummaryTool(
    private val context: Context
) : AgentTool {

    override val name = "read_notifications"
    override val description = "读取本机最近收到的通知摘要（纯端侧缓存，最多 48 小时），适合整理错过的快递/账单/会议通知。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") {
                put("type", "string")
                put("description", "可选关键词筛选（如 快递、验证码、账单）")
            }
            putJsonObject("appFilter") {
                put("type", "string")
                put("description", "可选应用名或包名筛选")
            }
            putJsonObject("hours") {
                put("type", "integer")
                put("description", "回溯小时数，默认 24，最大 48")
            }
            putJsonObject("limit") {
                put("type", "integer")
                put("description", "最多返回条数，默认 30，最大 80")
            }
        }
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        if (!NotificationInboxStore.isListenerEnabled(context)) {
            return ToolResult(
                false,
                "尚未开启通知读取权限。请引导用户前往「设置 → 权限与工具 → 通知摘要权限」手动授权后再试。"
            )
        }
        val query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val appFilter = args["appFilter"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val hours = (args["hours"]?.jsonPrimitive?.intOrNull ?: 24).coerceIn(1, 48)
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(1, 80)

        val items = NotificationInboxStore.readRecent(context, hours, query, appFilter, limit)
        if (items.isEmpty()) {
            return ToolResult(true, "最近 $hours 小时内没有匹配的通知记录。")
        }
        val grant = currentPrivacyGrant()
        val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)
        val zone = ZoneId.systemDefault()
        val text = items.joinToString("\n") { n ->
            val t = Instant.ofEpochMilli(n.postedAt).atZone(zone).format(fmt)
            val filtered = PrivacyShield.filterNotification(n.appLabel, n.title, n.text, grant)
            "- [$t] ${n.appLabel}｜$filtered"
        }
        return ToolResult(true, "最近 $hours 小时共匹配 ${items.size} 条通知：\n$text")
    }
}
