package com.pocketagent.tools.system

import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.phoneuse.AgentAccessibilityService
import com.pocketagent.tools.phoneuse.AppLauncherHelper
import com.pocketagent.ui.chat.TtsSpeaker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Native Android shortcut tool that bypasses slow, token-heavy Phone Use UI clicking
 * whenever a direct Intent, DeepLink, ContentProvider, or system manager API exists.
 */
class SystemActionTool(
    private val context: Context,
    private val validator: PathSecurityValidator,
    private val appLauncherHelper: AppLauncherHelper,
    private val ttsSpeaker: TtsSpeaker? = null
) : AgentTool {

    override val name = "system_action"
    override val description = "Android 原生一步直达工具（极省 Token，优先于 Phone Use）：open_file(用系统应用打开本地文件)、open_url(打开网页或 App DeepLink/搜索直达)、open_settings(直达蓝牙/Wi-Fi/存储/应用详情等设置页)、device_status(直读当前精确时间/电量/Wi-Fi/蓝牙/音量/亮度)、clipboard_read/clipboard_write(读写剪贴板)、share_content(系统分享文本或文件)、speak_text/stop_speaking(原生 TTS 语音播报与停止)。"
    override val riskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        listOf(
                            "open_file",
                            "open_url",
                            "open_settings",
                            "device_status",
                            "clipboard_read",
                            "clipboard_write",
                            "share_content",
                            "speak_text",
                            "stop_speaking"
                        ).forEach { add(JsonPrimitive(it)) }
                    })
                })
                put("path", buildJsonObject {
                    put("type", "string")
                    put("description", "本地文件路径（用于 open_file / share_content）")
                })
                put("url", buildJsonObject {
                    put("type", "string")
                    put("description", "网页 URL 或 App DeepLink（如 https://search.bilibili.com/all?keyword=xxx、bilibili://...）")
                })
                put("panel", buildJsonObject {
                    put("type", "string")
                    put("description", "open_settings 目标页面：main/bluetooth/wifi/network/display/sound/battery/storage/location/notification/accessibility/app_details（也支持中文如蓝牙、无线、存储、应用详情）")
                })
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "clipboard_write 或 share_content 的文本内容")
                })
                put("packageName", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：app_details/notification 目标包名，或 share_content 指定接收 App 包名")
                })
            }
        )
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
        return when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "clipboard_write", "share_content" -> RiskLevel.SAFE_WRITE
            "open_url" -> classifyUrlRisk(args["url"]?.jsonPrimitive?.contentOrNull.orEmpty())
            else -> RiskLevel.READ_ONLY
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim().orEmpty()
        val detail = when (action) {
            "open_url" -> args["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            "clipboard_write" -> args["text"]?.jsonPrimitive?.contentOrNull.orEmpty().take(80)
            "share_content" -> {
                val p = args["path"]?.jsonPrimitive?.contentOrNull
                val t = args["text"]?.jsonPrimitive?.contentOrNull
                listOfNotNull(p?.takeIf { it.isNotBlank() }, t?.take(60)?.takeIf { it.isNotBlank() })
                    .joinToString(" · ")
            }
            else -> action
        }
        return listOf(
            DiffPreview(
                id = "sys_act_1",
                actionLabel = action.uppercase(),
                source = detail.ifBlank { action },
                target = args["packageName"]?.jsonPrimitive?.contentOrNull
            )
        )
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "clipboard_write" -> "确认写入剪贴板"
            "share_content" -> "确认分享内容"
            "open_url" -> "确认打开外部链接"
            else -> "确认系统动作"
        }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
            ?: return ToolResult(false, "缺少参数 action")

        return when (action) {
            "open_file" -> executeOpenFile(args["path"]?.jsonPrimitive?.contentOrNull)
            "open_url" -> executeOpenUrl(args["url"]?.jsonPrimitive?.contentOrNull)
            "open_settings" -> executeOpenSettings(
                panel = args["panel"]?.jsonPrimitive?.contentOrNull,
                packageName = args["packageName"]?.jsonPrimitive?.contentOrNull
            )
            "device_status" -> executeDeviceStatus()
            "clipboard_read" -> executeClipboardRead()
            "clipboard_write" -> executeClipboardWrite(args["text"]?.jsonPrimitive?.contentOrNull)
            "share_content" -> executeShareContent(
                text = args["text"]?.jsonPrimitive?.contentOrNull,
                path = args["path"]?.jsonPrimitive?.contentOrNull,
                packageName = args["packageName"]?.jsonPrimitive?.contentOrNull
            )
            "speak_text" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (text.isEmpty()) ToolResult(false, "缺少 text 参数")
                else if (ttsSpeaker == null) ToolResult(false, "TTS 播报引擎不可用")
                else {
                    ttsSpeaker.speakStandalone(text)
                    ToolResult(true, "已开始语音播报（${text.take(40)}…）。")
                }
            }
            "stop_speaking" -> {
                ttsSpeaker?.stop()
                ToolResult(true, "已停止语音播报。")
            }
            else -> ToolResult(false, "不支持的 system_action：$action")
        }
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

    private suspend fun executeDeviceStatus(): ToolResult = withContext(Dispatchers.IO) {
        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryLevel = runCatching {
            val prop = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (prop in 0..100) {
                prop
            } else if (batteryIntent != null) {
                val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (level >= 0 && scale > 0) (level * 100) / scale else -1
            } else -1
        }.getOrDefault(-1)

        val isCharging = runCatching {
            bm?.isCharging ?: run {
                val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            }
        }.getOrDefault(false)

        val wifiEnabled = runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.isWifiEnabled
        }.getOrNull()

        val networkType = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            when {
                caps == null -> "NONE"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                else -> "OTHER"
            }
        }.getOrDefault("UNKNOWN")

        val bluetoothEnabled = runCatching {
            val btm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            btm?.adapter?.isEnabled
        }.getOrNull()

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val ringerMode = runCatching {
            when (am?.ringerMode) {
                AudioManager.RINGER_MODE_NORMAL -> "NORMAL"
                AudioManager.RINGER_MODE_VIBRATE -> "VIBRATE"
                AudioManager.RINGER_MODE_SILENT -> "SILENT"
                else -> "UNKNOWN"
            }
        }.getOrDefault("UNKNOWN")
        val mediaVolume = runCatching {
            if (am != null) {
                "${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}"
            } else "unknown"
        }.getOrDefault("unknown")

        val brightness = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull()

        val currentTime = ZonedDateTime.now()
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss (EEEE)"))
        val payload = buildJsonObject {
            put("currentTime", currentTime)
            put("batteryPercent", batteryLevel)
            put("isCharging", isCharging)
            put("network", networkType)
            if (wifiEnabled != null) put("wifiEnabled", wifiEnabled) else put("wifiEnabled", "unknown")
            if (bluetoothEnabled != null) put("bluetoothEnabled", bluetoothEnabled) else put("bluetoothEnabled", "unknown")
            put("ringerMode", ringerMode)
            put("mediaVolume", mediaVolume)
            if (brightness != null) put("screenBrightness", brightness)
            put("accessibilityConnected", AgentAccessibilityService.isRunning())
        }
        ToolResult(true, payload.toString())
    }

    private suspend fun executeClipboardRead(): ToolResult {
        val grant = currentPrivacyGrant()
        return withContext(Dispatchers.Main) {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return@withContext ToolResult(false, "无法获取剪贴板服务")
                val clip = cm.primaryClip
                val itemText = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                if (itemText.isNullOrEmpty()) {
                    ToolResult(true, "(剪贴板为空或当前系统限制后台读取)")
                } else {
                    val truncated = if (itemText.length > 2_000) {
                        itemText.take(2_000) + "...(已截断，共 ${itemText.length} 字符)"
                    } else {
                        itemText
                    }
                    val redacted = PrivacyShield.redactSensitiveText(truncated, grant)
                    val note = if (redacted.redactedScopes.isNotEmpty()) {
                        val labels = redacted.redactedScopes.joinToString(" / ") { it.label }
                        "\n[隐私护盾已屏蔽：$labels。如需读取，请在 4 档无限制模式提示词中明确点名]"
                    } else ""
                    ToolResult(true, redacted.text + note)
                }
            }.getOrElse {
                ToolResult(false, "读取剪贴板失败：${it.message}")
            }
        }
    }

    private suspend fun executeClipboardWrite(text: String?): ToolResult = withContext(Dispatchers.Main) {
        if (text == null) return@withContext ToolResult(false, "缺少参数 text")
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@withContext ToolResult(false, "无法获取剪贴板服务")
            cm.setPrimaryClip(ClipData.newPlainText("PocketAgent", text))
            ToolResult(true, "已写入剪贴板（${text.length} 字符）")
        }.getOrElse {
            ToolResult(false, "写入剪贴板失败：${it.message}")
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
                    .firstOrNull { (label, _) -> label.equals(targetPkg, ignoreCase = true) || label.contains(targetPkg, ignoreCase = true) }
                    ?.second ?: targetPkg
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
    }
}
