package com.pocketagent.tools.system

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.phoneuse.AppLauncherHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Independent native app management & communication/navigation shortcut tool.
 * Works without enabling AccessibilityService / Phone Use.
 */
class AppManagerTool(
    private val context: Context,
    private val appLauncherHelper: AppLauncherHelper
) : AgentTool {

    override val name = "app_manager"
    override val description =
        "独立应用管理与通信/导航直达工具（无需开启无障碍 Phone Use）：" +
            "list_apps（查已安装应用名与包名）、app_info（查某应用版本/包名/安装时间）、" +
            "launch_app（按名称或包名秒开 App）、dial_phone（预填拨号或 directCall=true 直接拨打）、" +
            "compose_sms（预填短信内容并调起短信 App）、compose_email（预填收件人/主题/正文并调起邮件）、" +
            "navigate_map（高德/百度/系统 geo: 一步发起地点搜索或路线导航）。"

    override val riskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("enum", buildJsonArray {
                    listOf(
                        "list_apps", "app_info", "launch_app",
                        "dial_phone", "compose_sms", "compose_email", "navigate_map"
                    ).forEach { add(JsonPrimitive(it)) }
                })
            }
            putJsonObject("query") {
                put("type", "string")
                put("description", "list_apps 筛选词，或 app_info / launch_app 应用名或包名")
            }
            putJsonObject("limit") {
                put("type", "integer")
                put("description", "list_apps 最大返回条数（默认 40，上限 100）")
            }
            putJsonObject("phone") {
                put("type", "string")
                put("description", "dial_phone / compose_sms 电话号码")
            }
            putJsonObject("directCall") {
                put("type", "boolean")
                put("description", "dial_phone 是否直接拨出（默认 false 仅预填；true 需 CALL_PHONE 权限与确认）")
            }
            putJsonObject("to") {
                put("type", "string")
                put("description", "compose_email 收件人邮箱")
            }
            putJsonObject("subject") {
                put("type", "string")
                put("description", "compose_email 邮件主题")
            }
            putJsonObject("body") {
                put("type", "string")
                put("description", "compose_sms 或 compose_email 正文内容")
            }
            putJsonObject("destination") {
                put("type", "string")
                put("description", "navigate_map 目的地名称或地址")
            }
            putJsonObject("mode") {
                put("type", "string")
                put("description", "navigate_map 出行方式：driving（默认）/ transit / walking / riding")
            }
            putJsonObject("mapApp") {
                put("type", "string")
                put("description", "navigate_map 指定地图：auto（默认）/ amap / baidu / geo")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "list_apps", "app_info" -> RiskLevel.READ_ONLY
            "dial_phone" -> if (args["directCall"]?.jsonPrimitive?.booleanOrNull == true) {
                RiskLevel.CONFIRM_REQUIRED
            } else RiskLevel.SAFE_WRITE
            else -> RiskLevel.SAFE_WRITE
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val detail = args["phone"]?.jsonPrimitive?.contentOrNull
            ?: args["destination"]?.jsonPrimitive?.contentOrNull
            ?: args["to"]?.jsonPrimitive?.contentOrNull
            ?: args["query"]?.jsonPrimitive?.contentOrNull
            ?: action
        return listOf(DiffPreview("app_mgr_1", action.uppercase(), detail, null))
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?: return ToolResult(false, "缺少参数 action")
        return when (action) {
            "list_apps" -> executeListApps(
                query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 40).coerceIn(1, 100)
            )
            "app_info" -> executeAppInfo(args["query"]?.jsonPrimitive?.contentOrNull)
            "launch_app" -> {
                val q = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (q.isEmpty()) ToolResult(false, "缺少参数 query（应用名或包名）")
                else appLauncherHelper.launchApp(q).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "启动失败") }
                )
            }
            "dial_phone" -> executeDialPhone(
                phone = args["phone"]?.jsonPrimitive?.contentOrNull,
                directCall = args["directCall"]?.jsonPrimitive?.booleanOrNull == true
            )
            "compose_sms" -> executeComposeSms(
                phone = args["phone"]?.jsonPrimitive?.contentOrNull,
                body = args["body"]?.jsonPrimitive?.contentOrNull
            )
            "compose_email" -> executeComposeEmail(
                to = args["to"]?.jsonPrimitive?.contentOrNull,
                subject = args["subject"]?.jsonPrimitive?.contentOrNull,
                body = args["body"]?.jsonPrimitive?.contentOrNull
            )
            "navigate_map" -> executeNavigateMap(
                destination = args["destination"]?.jsonPrimitive?.contentOrNull,
                mode = args["mode"]?.jsonPrimitive?.contentOrNull,
                mapApp = args["mapApp"]?.jsonPrimitive?.contentOrNull
            )
            else -> ToolResult(false, "不支持的 app_manager 动作：$action")
        }
    }

    private suspend fun executeListApps(query: String, limit: Int): ToolResult = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase()
        val apps = appLauncherHelper.listInstalledApps(limit = 300).filter { (label, pkg) ->
            q.isEmpty() || label.lowercase().contains(q) || pkg.lowercase().contains(q)
        }.take(limit)
        if (apps.isEmpty()) {
            ToolResult(true, if (q.isEmpty()) "未查询到可启动应用。" else "未找到匹配「$query」的应用。")
        } else {
            val lines = apps.joinToString("\n") { (label, pkg) -> "- $label ($pkg)" }
            ToolResult(true, "共找到 ${apps.size} 个应用：\n$lines")
        }
    }

    private suspend fun executeAppInfo(query: String?): ToolResult = withContext(Dispatchers.IO) {
        val q = query?.trim().orEmpty()
        if (q.isEmpty()) return@withContext ToolResult(false, "缺少参数 query（应用名或包名）")
        val resolvedPkg = if (q.contains('.')) q else {
            appLauncherHelper.listInstalledApps(300)
                .firstOrNull { (label, pkg) ->
                    label.equals(q, ignoreCase = true) || label.contains(q, ignoreCase = true) || pkg.equals(q, ignoreCase = true)
                }?.second ?: return@withContext ToolResult(false, "未找到应用：$q")
        }
        runCatching {
            val pm = context.packageManager
            val info = pm.getPackageInfo(resolvedPkg, 0)
            val appLabel = info.applicationInfo?.let { pm.getApplicationLabel(it).toString() } ?: resolvedPkg
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            val payload = buildJsonObject {
                put("label", appLabel)
                put("packageName", resolvedPkg)
                put("versionName", info.versionName.orEmpty())
                put("versionCode", versionCode)
                put("firstInstallTime", info.firstInstallTime)
                put("lastUpdateTime", info.lastUpdateTime)
            }
            ToolResult(true, payload.toString())
        }.getOrElse { ToolResult(false, "读取应用信息失败（$resolvedPkg）：${it.message}") }
    }

    private fun executeDialPhone(phone: String?, directCall: Boolean): ToolResult {
        val clean = phone?.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }.orEmpty()
        if (clean.isEmpty()) return ToolResult(false, "缺少有效电话号码 phone")
        if (directCall) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                return ToolResult(false, "尚未授予「直接拨号权限」，已可改用 directCall=false 预填拨号界面，或在「设置 → 权限与工具」开启。")
            }
            return runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_CALL, Uri.parse("tel:$clean"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                ToolResult(true, "已直接拨打电话：$clean")
            }.getOrElse { ToolResult(false, "直接拨号失败：${it.message}") }
        }
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            ToolResult(true, "已打开拨号盘并预填号码：$clean")
        }.getOrElse { ToolResult(false, "打开拨号盘失败：${it.message}") }
    }

    private fun executeComposeSms(phone: String?, body: String?): ToolResult {
        val cleanPhone = phone?.filter { it.isDigit() || it == '+' }.orEmpty()
        val msgBody = body.orEmpty()
        if (cleanPhone.isEmpty() && msgBody.isEmpty()) {
            return ToolResult(false, "compose_sms 需要至少提供 phone 或 body")
        }
        return runCatching {
            val uri = Uri.parse(if (cleanPhone.isNotEmpty()) "smsto:$cleanPhone" else "smsto:")
            val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
                if (msgBody.isNotEmpty()) putExtra("sms_body", msgBody)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolResult(true, "已拉起短信界面（收件人：${cleanPhone.ifBlank { "未填" }}，正文 ${msgBody.length} 字）。")
        }.getOrElse { ToolResult(false, "拉起短信失败：${it.message}") }
    }

    private fun executeComposeEmail(to: String?, subject: String?, body: String?): ToolResult {
        return runCatching {
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:")
                if (!to.isNullOrBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(to.trim()))
                if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject.trim())
                if (!body.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolResult(true, "已拉起邮件编辑界面（收件人：${to.orEmpty().ifBlank { "未填" }}）。")
        }.getOrElse { ToolResult(false, "未找到支持邮件的应用或拉起失败：${it.message}") }
    }

    private fun executeNavigateMap(destination: String?, mode: String?, mapApp: String?): ToolResult {
        val dest = destination?.trim().orEmpty()
        if (dest.isEmpty()) return ToolResult(false, "缺少参数 destination")
        val targetMap = mapApp?.trim()?.lowercase() ?: "auto"
        val candidates = if (targetMap == "auto") {
            listOf("amap", "baidu", "geo")
        } else {
            listOf(targetMap, "geo")
        }
        for (app in candidates) {
            val uriStr = buildMapUri(dest, mode, app)
            val launched = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriStr)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            if (launched.isSuccess) {
                return ToolResult(true, "已拉起地图导航（$app → $dest）。")
            }
        }
        return ToolResult(false, "未找到可用的地图应用（已尝试 $candidates）。")
    }

    companion object {
        fun buildMapUri(destination: String, mode: String? = "driving", mapApp: String = "geo"): String {
            val encodedDest = URLEncoder.encode(destination.trim(), StandardCharsets.UTF_8.name())
            val normMode = mode?.trim()?.lowercase() ?: "driving"
            return when (mapApp.trim().lowercase()) {
                "amap", "gaode", "高德" -> {
                    val t = when (normMode) {
                        "transit", "bus", "公交", "地铁" -> 1
                        "walking", "walk", "步行" -> 2
                        "riding", "bike", "骑行" -> 3
                        else -> 0
                    }
                    "amapuri://route/plan/?dname=$encodedDest&t=$t&dev=0&sourceApplication=PocketAgent"
                }
                "baidu", "百度" -> {
                    val m = when (normMode) {
                        "transit", "bus", "公交", "地铁" -> "transit"
                        "walking", "walk", "步行" -> "walking"
                        "riding", "bike", "骑行" -> "riding"
                        else -> "driving"
                    }
                    "baidumap://map/direction?destination=$encodedDest&mode=$m&src=PocketAgent"
                }
                else -> "geo:0,0?q=$encodedDest"
            }
        }
    }
}
