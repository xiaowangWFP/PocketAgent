package com.pocketagent.tools.system

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.phoneuse.AppLauncherHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Unified Android Intent & App gateway replacing fragmented app_manager, Intent actions
 * from system_action, and alarm/timer actions from system_calendar_alarm.
 */
class AndroidIntentTool(
    private val context: Context,
    private val validator: PathSecurityValidator,
    private val appLauncherHelper: AppLauncherHelper
) : AgentTool {

    override val name = "android_intent"
    override val description =
        "Android 原生 Intent 与应用统一网关（无需无障碍，一步直达，远快于屏幕点击）：" +
            "list_apps（查已安装应用与包名）、app_info（查应用版本/安装时间）、launch_app（秒开 App）、" +
            "open_file（用系统应用打开本地文件）、open_url（打开网页或 App DeepLink）、" +
            "open_settings（直达蓝牙/Wi-Fi/存储/应用详情等设置页）、share_content（系统分享文本或文件）、" +
            "dial_phone（预填拨号或 directCall=true 直接拨打）、compose_sms（预填短信）、" +
            "compose_email（预填邮件）、navigate_map（高德/百度/geo: 路线导航）、" +
            "set_alarm（静默设闹钟）、set_timer（静默设倒计时）、" +
            "start_intent（通用 Intent 调用：支持 intentAction/dataUri/mimeType/packageName/component/extras，覆盖未预置的合法系统或应用直达接口）。"

    override val riskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("enum", buildJsonArray {
                    listOf(
                        "list_apps", "app_info", "launch_app",
                        "open_file", "open_url", "open_settings", "share_content",
                        "dial_phone", "compose_sms", "compose_email", "navigate_map",
                        "set_alarm", "set_timer", "start_intent"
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
            putJsonObject("path") {
                put("type", "string")
                put("description", "本地文件路径（open_file / share_content）")
            }
            putJsonObject("url") {
                put("type", "string")
                put("description", "网页 URL 或 App DeepLink（open_url）")
            }
            putJsonObject("panel") {
                put("type", "string")
                put("description", "open_settings 目标页面：main/bluetooth/wifi/network/display/sound/battery/storage/location/notification/accessibility/app_details（支持中文）")
            }
            putJsonObject("text") {
                put("type", "string")
                put("description", "share_content 的文本内容")
            }
            putJsonObject("packageName") {
                put("type", "string")
                put("description", "目标包名（app_info/launch_app/open_settings/share_content/start_intent）")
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
            putJsonObject("title") {
                put("type", "string")
                put("description", "set_alarm / set_timer 备注标题")
            }
            putJsonObject("startTimeIso") {
                put("type", "string")
                put("description", "set_alarm 目标时间（支持 ISO 时间或 HH:mm）")
            }
            putJsonObject("hour") {
                put("type", "integer")
                put("description", "set_alarm 小时（0~23，可替代 startTimeIso）")
            }
            putJsonObject("minute") {
                put("type", "integer")
                put("description", "set_alarm 分钟（0~59，默认 0）")
            }
            putJsonObject("durationSeconds") {
                put("type", "integer")
                put("description", "set_timer 倒计时秒数")
            }
            putJsonObject("durationMinutes") {
                put("type", "integer")
                put("description", "set_timer 倒计时分钟数")
            }
            putJsonObject("skipUi") {
                put("type", "boolean")
                put("description", "set_alarm / set_timer 是否静默创建不弹界面（默认 true）")
            }
            putJsonObject("intentAction") {
                put("type", "string")
                put("description", "start_intent 的 Intent Action（如 android.intent.action.VIEW）")
            }
            putJsonObject("dataUri") {
                put("type", "string")
                put("description", "start_intent 的 data URI（禁止 file/content/javascript/intent）")
            }
            putJsonObject("mimeType") {
                put("type", "string")
                put("description", "start_intent 的 MIME 类型（可选）")
            }
            putJsonObject("component") {
                put("type", "string")
                put("description", "start_intent 的显式组件（格式：包名/类名，可选）")
            }
            putJsonObject("extras") {
                put("type", "object")
                put("description", "start_intent 的 extras JSON 对象（支持字符串/数字/布尔/字符串数组）")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
        if (action == "open_file" || action == "share_content") {
            val rawPath = args["path"]?.jsonPrimitive?.contentOrNull?.trim()
            if (!rawPath.isNullOrEmpty()) {
                return listOf(validator.expandShortcut(rawPath))
            }
        }
        return emptyList()
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "list_apps", "app_info", "open_file", "open_settings" -> RiskLevel.READ_ONLY
            "open_url" -> classifyUrlRisk(args["url"]?.jsonPrimitive?.contentOrNull.orEmpty())
            "dial_phone" -> if (args["directCall"]?.jsonPrimitive?.booleanOrNull == true) {
                RiskLevel.CONFIRM_REQUIRED
            } else RiskLevel.SAFE_WRITE
            "start_intent" -> classifyGenericIntentRisk(
                intentAction = args["intentAction"]?.jsonPrimitive?.contentOrNull,
                dataUri = args["dataUri"]?.jsonPrimitive?.contentOrNull
            )
            else -> RiskLevel.SAFE_WRITE
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim().orEmpty()
        val detail = when (action) {
            "launch_app" -> args["query"]?.jsonPrimitive?.contentOrNull
                ?: args["packageName"]?.jsonPrimitive?.contentOrNull
                ?: action
            "open_file" -> args["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            "open_settings" -> {
                val panel = args["panel"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "main"
                val pkg = args["packageName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                listOfNotNull(panel, pkg).joinToString(" · ")
            }
            "open_url" -> args["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            "share_content" -> {
                val p = args["path"]?.jsonPrimitive?.contentOrNull
                val t = args["text"]?.jsonPrimitive?.contentOrNull
                listOfNotNull(p?.takeIf { it.isNotBlank() }, t?.take(60)?.takeIf { it.isNotBlank() })
                    .joinToString(" · ")
            }
            "set_alarm" -> {
                val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "PocketAgent 提醒"
                val hm = parseHourMinute(
                    startTimeIso = args["startTimeIso"]?.jsonPrimitive?.contentOrNull,
                    hour = args["hour"]?.jsonPrimitive?.intOrNull,
                    minute = args["minute"]?.jsonPrimitive?.intOrNull
                )
                val timeStr = hm?.let { String.format(Locale.US, "%02d:%02d", it.first, it.second) }.orEmpty()
                "$title · $timeStr"
            }
            "set_timer" -> {
                val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "PocketAgent 提醒"
                "$title · ${resolveTimerSeconds(args)}秒"
            }
            "start_intent" -> {
                val parts = listOfNotNull(
                    args["intentAction"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                    args["dataUri"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                    args["component"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                )
                parts.joinToString(" | ")
            }
            else -> args["phone"]?.jsonPrimitive?.contentOrNull
                ?: args["destination"]?.jsonPrimitive?.contentOrNull
                ?: args["to"]?.jsonPrimitive?.contentOrNull
                ?: args["query"]?.jsonPrimitive?.contentOrNull
                ?: args["packageName"]?.jsonPrimitive?.contentOrNull
                ?: action
        }
        return listOf(
            DiffPreview(
                id = "intent_1",
                actionLabel = action.uppercase(),
                source = detail.ifBlank { action },
                target = args["packageName"]?.jsonPrimitive?.contentOrNull
            )
        )
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "launch_app" -> "即将跳转外部应用"
            "open_file" -> "即将调用外部应用打开文件"
            "open_url" -> "即将跳转外部链接"
            "open_settings" -> "即将跳转系统设置"
            "share_content" -> "即将调起系统分享"
            "dial_phone" -> "即将跳转拨号/通话"
            "compose_sms" -> "即将跳转短信"
            "compose_email" -> "即将跳转邮件"
            "navigate_map" -> "即将跳转地图导航"
            "set_alarm", "set_timer" -> "即将跳转闹钟/计时器"
            "start_intent" -> "即将跳转外部页面"
            else -> "确认执行应用/Intent 动作"
        }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?: return ToolResult(false, "缺少参数 action")
        return when (action) {
            "list_apps" -> executeListApps(
                query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 40).coerceIn(1, 100)
            )
            "app_info" -> executeAppInfo(
                args["query"]?.jsonPrimitive?.contentOrNull ?: args["packageName"]?.jsonPrimitive?.contentOrNull
            )
            "launch_app" -> {
                val q = (args["query"]?.jsonPrimitive?.contentOrNull
                    ?: args["packageName"]?.jsonPrimitive?.contentOrNull)?.trim().orEmpty()
                if (q.isEmpty()) ToolResult(false, "缺少参数 query（应用名或包名）")
                else appLauncherHelper.launchApp(q).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, it.message ?: "启动失败") }
                )
            }
            "open_file" -> executeOpenFile(args["path"]?.jsonPrimitive?.contentOrNull)
            "open_url" -> executeOpenUrl(args["url"]?.jsonPrimitive?.contentOrNull)
            "open_settings" -> executeOpenSettings(
                panel = args["panel"]?.jsonPrimitive?.contentOrNull,
                packageName = args["packageName"]?.jsonPrimitive?.contentOrNull
            )
            "share_content" -> executeShareContent(
                text = args["text"]?.jsonPrimitive?.contentOrNull,
                path = args["path"]?.jsonPrimitive?.contentOrNull,
                packageName = args["packageName"]?.jsonPrimitive?.contentOrNull
            )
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
            "set_alarm" -> executeSetAlarm(args)
            "set_timer" -> executeSetTimer(args)
            "start_intent" -> executeStartIntent(args)
            else -> ToolResult(false, "不支持的 android_intent 动作：$action")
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

    private suspend fun executeOpenFile(rawPath: String?): ToolResult = withContext(Dispatchers.IO) {
        if (rawPath.isNullOrBlank()) return@withContext ToolResult(false, "缺少参数 path")
        val file = validator.validateReadPath(rawPath).getOrElse {
            return@withContext ToolResult(false, it.message ?: "文件路径校验失败")
        }
        if (!file.exists() || !file.isFile) {
            return@withContext ToolResult(false, "文件不存在：${file.absolutePath}")
        }
        val mime = inferMimeType(file)
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolResult(true, "已调起系统应用打开文件：${file.name}（$mime）")
        }.getOrElse {
            runCatching {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val chooser = Intent.createChooser(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "打开文件"
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(chooser)
                ToolResult(true, "已弹出系统打开方式选择器：${file.name}")
            }.getOrElse { err ->
                ToolResult(false, "无法打开文件：${err.message ?: "未找到支持的应用"}")
            }
        }
    }

    private fun executeOpenUrl(rawUrl: String?): ToolResult {
        val validated = validateUrl(rawUrl)
            .getOrElse { return ToolResult(false, it.message ?: "链接校验失败") }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(validated)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolResult(true, "已打开链接：$validated")
        }.getOrElse {
            ToolResult(false, "无法打开链接（可能未安装对应 App）：${it.message}")
        }
    }

    private fun executeOpenSettings(panel: String?, packageName: String?): ToolResult {
        val actionStr = resolveSettingsAction(panel)
        val pkg = packageName?.trim().orEmpty()
        val intent = Intent(actionStr).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (actionStr == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
                val targetPkg = pkg.ifEmpty { context.packageName }
                data = Uri.parse("package:$targetPkg")
            } else if (actionStr == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                val targetPkg = pkg.ifEmpty { context.packageName }
                putExtra(Settings.EXTRA_APP_PACKAGE, targetPkg)
            }
        }
        return runCatching {
            context.startActivity(intent)
            ToolResult(true, "已打开系统设置页：${panel?.ifBlank { "main" } ?: "main"}")
        }.getOrElse {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                ToolResult(true, "目标设置页不可直达，已打开系统设置首页")
            }.getOrElse { err ->
                ToolResult(false, "无法打开系统设置：${err.message}")
            }
        }
    }

    private suspend fun executeShareContent(
        text: String?,
        path: String?,
        packageName: String?
    ): ToolResult = withContext(Dispatchers.IO) {
        if (text.isNullOrBlank() && path.isNullOrBlank()) {
            return@withContext ToolResult(false, "share_content 需要提供 text 或 path 至少一项")
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!path.isNullOrBlank()) {
                val file = validator.validateReadPath(path).getOrElse {
                    return@withContext ToolResult(false, it.message ?: "文件路径校验失败")
                }
                if (!file.exists() || !file.isFile) {
                    return@withContext ToolResult(false, "待分享文件不存在：${file.absolutePath}")
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                type = inferMimeType(file)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (!text.isNullOrBlank()) {
                    putExtra(Intent.EXTRA_TEXT, text)
                }
            } else {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
        }

        val targetPkg = packageName?.trim().orEmpty()
        return@withContext if (targetPkg.isNotEmpty()) {
            val resolvedPkg = if (targetPkg.contains('.')) {
                targetPkg
            } else {
                appLauncherHelper.listInstalledApps(100)
                    .firstOrNull { (label, _) ->
                        label.equals(targetPkg, ignoreCase = true) || label.contains(targetPkg, ignoreCase = true)
                    }?.second ?: targetPkg
            }
            shareIntent.setPackage(resolvedPkg)
            runCatching {
                context.startActivity(shareIntent)
                ToolResult(true, "已调起分享至：$resolvedPkg")
            }.getOrElse {
                shareIntent.setPackage(null)
                runCatching {
                    val chooser = Intent.createChooser(shareIntent, "分享内容")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(chooser)
                    ToolResult(true, "未能直达 $resolvedPkg，已弹出系统分享面板")
                }.getOrElse { err ->
                    ToolResult(false, "分享失败：${err.message}")
                }
            }
        } else {
            runCatching {
                val chooser = Intent.createChooser(shareIntent, "分享内容")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(chooser)
                ToolResult(true, "已弹出系统分享面板")
            }.getOrElse { err ->
                ToolResult(false, "分享失败：${err.message}")
            }
        }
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

    private fun executeSetAlarm(args: JsonObject): ToolResult {
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifEmpty { "PocketAgent 提醒" }
        val skipUi = args["skipUi"]?.jsonPrimitive?.booleanOrNull ?: true
        val hm = parseHourMinute(
            startTimeIso = args["startTimeIso"]?.jsonPrimitive?.contentOrNull,
            hour = args["hour"]?.jsonPrimitive?.intOrNull,
            minute = args["minute"]?.jsonPrimitive?.intOrNull
        ) ?: return ToolResult(false, "设置闹钟需要提供有效的 startTimeIso（ISO 时间或 HH:mm）或 hour（0~23）。")

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hm.first)
            putExtra(AlarmClock.EXTRA_MINUTES, hm.second)
            putExtra(AlarmClock.EXTRA_MESSAGE, title)
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            val formatted = String.format(Locale.US, "%02d:%02d", hm.first, hm.second)
            ToolResult(
                true,
                if (skipUi) "已静默设置系统闹钟（$formatted · $title）。" else "已拉起系统闹钟界面（$formatted · $title）。"
            )
        }.getOrElse {
            ToolResult(false, "无法设置闹钟：${it.message}")
        }
    }

    private fun executeSetTimer(args: JsonObject): ToolResult {
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifEmpty { "PocketAgent 提醒" }
        val skipUi = args["skipUi"]?.jsonPrimitive?.booleanOrNull ?: true
        val seconds = resolveTimerSeconds(args)
        if (seconds <= 0) {
            return ToolResult(false, "设置倒计时需要提供正整数 durationSeconds 或 durationMinutes。")
        }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, title)
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            val mins = seconds / 60
            val rem = seconds % 60
            val label = if (mins > 0 && rem == 0) "${mins} 分钟" else "${seconds} 秒"
            ToolResult(
                true,
                if (skipUi) "已静默启动系统倒计时（$label · $title）。" else "已拉起系统倒计时界面（$label · $title）。"
            )
        }.getOrElse {
            ToolResult(false, "无法设置倒计时：${it.message}")
        }
    }

    private fun executeStartIntent(args: JsonObject): ToolResult {
        val intentAction = args["intentAction"]?.jsonPrimitive?.contentOrNull?.trim()
        val dataUri = args["dataUri"]?.jsonPrimitive?.contentOrNull?.trim()
        val mimeType = args["mimeType"]?.jsonPrimitive?.contentOrNull?.trim()
        val pkgName = args["packageName"]?.jsonPrimitive?.contentOrNull?.trim()
        val componentStr = args["component"]?.jsonPrimitive?.contentOrNull?.trim()

        validateGenericIntent(intentAction, dataUri, componentStr).onFailure {
            return ToolResult(false, it.message ?: "Intent 参数校验失败")
        }

        val intent = Intent().apply {
            if (!intentAction.isNullOrEmpty()) action = intentAction
            val parsedUri = if (!dataUri.isNullOrEmpty()) Uri.parse(dataUri) else null
            when {
                parsedUri != null && !mimeType.isNullOrEmpty() -> setDataAndType(parsedUri, mimeType)
                parsedUri != null -> data = parsedUri
                !mimeType.isNullOrEmpty() -> type = mimeType
            }
            if (!pkgName.isNullOrEmpty()) setPackage(pkgName)
            if (!componentStr.isNullOrEmpty()) {
                val slashIdx = componentStr.indexOf('/')
                if (slashIdx <= 0 || slashIdx == componentStr.lastIndex) {
                    return ToolResult(false, "component 格式错误（应为 包名/类名）：$componentStr")
                }
                val compPkg = componentStr.substring(0, slashIdx).trim()
                val rawCls = componentStr.substring(slashIdx + 1).trim()
                val compCls = if (rawCls.startsWith('.')) compPkg + rawCls else rawCls
                component = ComponentName(compPkg, compCls)
            }
            val extrasObj = args["extras"] as? JsonObject
            if (extrasObj != null) {
                for ((key, value) in extrasObj) {
                    when (value) {
                        is JsonPrimitive -> {
                            when {
                                value.isString -> putExtra(key, value.content)
                                value.booleanOrNull != null -> putExtra(key, value.booleanOrNull!!)
                                value.intOrNull != null -> putExtra(key, value.intOrNull!!)
                                value.longOrNull != null -> putExtra(key, value.longOrNull!!)
                                value.doubleOrNull != null -> putExtra(key, value.doubleOrNull!!)
                                else -> putExtra(key, value.content)
                            }
                        }
                        is JsonArray -> {
                            val strItems = value.mapNotNull { it.jsonPrimitive.contentOrNull }
                            putExtra(key, strItems.toTypedArray())
                        }
                        else -> Unit
                    }
                }
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return runCatching {
            context.startActivity(intent)
            val summary = listOfNotNull(
                intentAction?.takeIf { it.isNotEmpty() },
                dataUri?.takeIf { it.isNotEmpty() },
                componentStr?.takeIf { it.isNotEmpty() } ?: pkgName?.takeIf { it.isNotEmpty() }
            ).joinToString(" | ")
            ToolResult(true, "已发起 Intent：$summary")
        }.getOrElse { err ->
            ToolResult(false, "发起 Intent 失败（可能无对应应用或权限不足）：${err.message}")
        }
    }

    private fun resolveTimerSeconds(args: JsonObject): Int {
        val sec = args["durationSeconds"]?.jsonPrimitive?.intOrNull
        if (sec != null && sec > 0) return sec.coerceAtMost(86_400)
        val min = args["durationMinutes"]?.jsonPrimitive?.intOrNull
        if (min != null && min > 0) return (min * 60).coerceAtMost(86_400)
        return 0
    }

    private fun inferMimeType(file: File): String {
        val ext = file.extension.lowercase()
        return when (ext) {
            "md", "txt", "log", "json", "xml", "kt", "py", "js", "ts" -> "text/plain"
            "csv" -> "text/csv"
            "pdf" -> "application/pdf"
            "jpg", "jpeg", "png", "webp", "gif" -> "image/*"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        }
    }

    companion object {
        private val blockedSchemes = setOf("file", "content", "javascript", "intent")
        private val confirmSchemes = setOf("tel", "alipays", "alipay")
        private val confirmIntentSchemes = setOf("tel", "alipays", "alipay", "smsto", "sms")
        private val blockedIntentActions = setOf(
            "android.intent.action.delete",
            "android.intent.action.uninstall_package",
            "android.intent.action.master_clear",
            "android.intent.action.factory_reset",
            "android.intent.action.reboot",
            "android.intent.action.shutdown",
            "android.app.action.wipe_data"
        )
        private val confirmIntentActions = setOf(
            "android.intent.action.call",
            "android.intent.action.call_privileged",
            "android.intent.action.send",
            "android.intent.action.sendto",
            "android.intent.action.send_multiple",
            "android.intent.action.delete"
        )
        private val simpleTimeRegex = Regex("^(\\d{1,2}):(\\d{2})$")

        fun validateUrl(rawUrl: String?): Result<String> {
            val cleaned = rawUrl?.trim().orEmpty()
            if (cleaned.isEmpty()) {
                return Result.failure(IllegalArgumentException("缺少参数 url"))
            }
            val scheme = cleaned.substringBefore(':', missingDelimiterValue = "").lowercase()
            if (scheme.isEmpty()) {
                return Result.failure(IllegalArgumentException("链接缺少协议头（如 https:// 或 App Scheme）：$cleaned"))
            }
            if (scheme in blockedSchemes) {
                return Result.failure(SecurityException("安全拦截：禁止通过 open_url 打开 $scheme: 协议链接"))
            }
            return Result.success(cleaned)
        }

        fun classifyUrlRisk(rawUrl: String): RiskLevel {
            val scheme = rawUrl.trim().substringBefore(':', missingDelimiterValue = "").lowercase()
            return when {
                scheme == "http" || scheme == "https" -> RiskLevel.READ_ONLY
                scheme in blockedSchemes -> RiskLevel.READ_ONLY // Refused inside execute()
                scheme in confirmSchemes -> RiskLevel.CONFIRM_REQUIRED
                scheme.isEmpty() -> RiskLevel.READ_ONLY
                else -> RiskLevel.SAFE_WRITE
            }
        }

        fun validateGenericIntent(
            intentAction: String?,
            dataUri: String?,
            component: String?
        ): Result<Unit> {
            val normAction = intentAction?.trim().orEmpty()
            val normUri = dataUri?.trim().orEmpty()
            val normComponent = component?.trim().orEmpty()
            if (normAction.isEmpty() && normUri.isEmpty() && normComponent.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("start_intent 至少需要提供 intentAction、dataUri 或 component 之一")
                )
            }
            if (normAction.lowercase() in blockedIntentActions) {
                return Result.failure(
                    SecurityException("安全拦截：禁止执行高危系统 Intent Action：$normAction")
                )
            }
            if (normUri.isNotEmpty()) {
                val scheme = normUri.substringBefore(':', missingDelimiterValue = "").lowercase()
                if (scheme in blockedSchemes) {
                    return Result.failure(
                        SecurityException("安全拦截：禁止在 start_intent 中使用 $scheme: 协议 URI")
                    )
                }
            }
            return Result.success(Unit)
        }

        fun classifyGenericIntentRisk(intentAction: String?, dataUri: String?): RiskLevel {
            val normAction = intentAction?.trim()?.lowercase().orEmpty()
            val normUri = dataUri?.trim().orEmpty()
            val scheme = normUri.substringBefore(':', missingDelimiterValue = "").lowercase()
            if (normAction in blockedIntentActions || (normUri.isNotEmpty() && scheme in blockedSchemes)) {
                return RiskLevel.READ_ONLY // Refused inside execute()
            }
            if (normAction in confirmIntentActions || (normUri.isNotEmpty() && scheme in confirmIntentSchemes)) {
                return RiskLevel.CONFIRM_REQUIRED
            }
            if (normAction.startsWith("android.settings.")) {
                return RiskLevel.READ_ONLY
            }
            if ((normAction.isEmpty() || normAction == "android.intent.action.view") &&
                (scheme == "http" || scheme == "https")
            ) {
                return RiskLevel.READ_ONLY
            }
            return RiskLevel.SAFE_WRITE
        }

        fun resolveSettingsAction(panel: String?): String {
            return when (panel?.trim()?.lowercase()) {
                "bluetooth", "bt", "蓝牙" -> Settings.ACTION_BLUETOOTH_SETTINGS
                "wifi", "wlan", "无线", "无线局域网" -> Settings.ACTION_WIFI_SETTINGS
                "network", "data", "mobile", "流量", "移动网络", "网络" -> Settings.ACTION_WIRELESS_SETTINGS
                "display", "brightness", "显示", "屏幕", "亮度" -> Settings.ACTION_DISPLAY_SETTINGS
                "sound", "audio", "volume", "声音", "音量" -> Settings.ACTION_SOUND_SETTINGS
                "battery", "power", "电池", "省电" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
                "storage", "space", "存储", "空间" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
                "location", "gps", "定位", "位置" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                "notification", "notifications", "通知" -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
                "accessibility", "a11y", "无障碍" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                "app_details", "app", "应用详情", "应用信息" -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                else -> Settings.ACTION_SETTINGS
            }
        }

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

        fun parseHourMinute(
            startTimeIso: String?,
            hour: Int?,
            minute: Int?
        ): Pair<Int, Int>? {
            if (hour != null) {
                val m = minute ?: 0
                if (hour in 0..23 && m in 0..59) return hour to m
                return null
            }
            val raw = startTimeIso?.trim().orEmpty()
            if (raw.isEmpty()) return null
            simpleTimeRegex.matchEntire(raw)?.let { match ->
                val h = match.groupValues[1].toIntOrNull() ?: return null
                val m = match.groupValues[2].toIntOrNull() ?: return null
                if (h in 0..23 && m in 0..59) return h to m
                return null
            }
            val zone = ZoneId.systemDefault()
            val dt = runCatching { OffsetDateTime.parse(raw).atZoneSameInstant(zone) }.getOrNull()
                ?: runCatching { ZonedDateTime.parse(raw).withZoneSameInstant(zone) }.getOrNull()
                ?: runCatching { LocalDateTime.parse(raw).atZone(zone) }.getOrNull()
                ?: runCatching { Instant.parse(raw).atZone(zone) }.getOrNull()
                ?: return null
            return dt.hour to dt.minute
        }
    }
}
