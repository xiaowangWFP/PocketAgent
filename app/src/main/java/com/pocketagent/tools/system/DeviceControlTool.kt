package com.pocketagent.tools.system

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.PathSecurityValidator
import com.pocketagent.tools.phoneuse.AgentAccessibilityService
import com.pocketagent.ui.chat.TtsSpeaker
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
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Direct Android hardware & system control tool so the Agent adjusts volume, DND, media,
 * flashlight, brightness, timeout, quick panels, global actions, and location via native APIs
 * instead of slow UI clicking.
 */
class DeviceControlTool(
    private val context: Context,
    private val pathValidator: PathSecurityValidator? = null,
    private val ttsSpeaker: TtsSpeaker? = null
) : AgentTool {

    override val name = "device_control"
    override val description =
        "Android 硬件与系统直控工具（一步 API 调用，远快于屏幕点击）：" +
            "get_status（统一读取精确时间/电量/网络/Wi-Fi/蓝牙/音量/亮度/勿扰/息屏/存储容量/沙箱文件数/保活与无障碍状态）、" +
            "clipboard_read / clipboard_write（读写剪贴板，读取自动脱敏）、" +
            "speak_text / stop_speaking（原生 TTS 语音播报与停止）、" +
            "set_volume（调节媒体/铃声/闹钟/通话音量，支持 percent 0-100 或 delta）、" +
            "set_ringer_mode（normal/vibrate/silent）、set_dnd（开关勿扰模式）、" +
            "media_control（play_pause/play/pause/next/prev/stop）、" +
            "set_torch（开关手电筒）、vibrate（震动提醒）、" +
            "set_brightness（调节屏幕亮度 0-100% 或 autoBrightness=true/false）、" +
            "set_screen_timeout（设置息屏时间秒数）、" +
            "open_quick_panel（Android 10+ 半屏弹出 wifi/internet/bluetooth/volume/nfc 面板）、" +
            "global_action（通过无障碍执行 notifications/quick_settings/screenshot/split_screen/lock_screen）、" +
            "get_location（读取定位与地址，受隐私护盾管控）、" +
            "battery_optimization（检查或拉起忽略电池优化保活设置）。"

    override val riskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("enum", buildJsonArray {
                    listOf(
                        "get_status", "clipboard_read", "clipboard_write",
                        "speak_text", "stop_speaking",
                        "set_volume", "set_ringer_mode", "set_dnd",
                        "media_control", "set_torch", "vibrate", "set_brightness",
                        "set_screen_timeout", "open_quick_panel", "global_action",
                        "get_location", "battery_optimization"
                    ).forEach { add(JsonPrimitive(it)) }
                })
            }
            putJsonObject("stream") {
                put("type", "string")
                put("description", "set_volume 音轨：music（默认）/ ring / alarm / call / notification")
            }
            putJsonObject("percent") {
                put("type", "integer")
                put("description", "音量或亮度目标百分比（0~100）")
            }
            putJsonObject("delta") {
                put("type", "integer")
                put("description", "相对增减步数（如 +2 或 -2）")
            }
            putJsonObject("mode") {
                put("type", "string")
                put("description", "set_ringer_mode: normal/vibrate/silent；media_control: play_pause/play/pause/next/prev/stop；set_dnd: off/priority/alarms/total_silence/on；open_quick_panel: wifi/internet/bluetooth/volume/nfc")
            }
            putJsonObject("enabled") {
                put("type", "boolean")
                put("description", "set_torch / set_dnd / autoBrightness 开关")
            }
            putJsonObject("autoBrightness") {
                put("type", "boolean")
                put("description", "set_brightness 是否开启自动亮度")
            }
            putJsonObject("timeoutSeconds") {
                put("type", "integer")
                put("description", "set_screen_timeout 息屏秒数（15~1800）")
            }
            putJsonObject("durationMs") {
                put("type", "integer")
                put("description", "vibrate 震动毫秒数（50~3000，默认 200）")
            }
            putJsonObject("command") {
                put("type", "string")
                put("description", "global_action 子命令：notifications/quick_settings/screenshot/split_screen/lock_screen")
            }
            putJsonObject("text") {
                put("type", "string")
                put("description", "clipboard_write 写入内容或 speak_text 语音播报文本")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "get_status", "get_location", "clipboard_read" -> RiskLevel.READ_ONLY
            "global_action" -> {
                val cmd = args["command"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                    ?: args["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                if (cmd == "lock_screen") RiskLevel.CONFIRM_REQUIRED else RiskLevel.SAFE_WRITE
            }
            else -> RiskLevel.SAFE_WRITE
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val detail = when (action) {
            "clipboard_write", "speak_text" -> args["text"]?.jsonPrimitive?.contentOrNull.orEmpty().take(80)
            else -> args["command"]?.jsonPrimitive?.contentOrNull
                ?: args["mode"]?.jsonPrimitive?.contentOrNull
                ?: args["percent"]?.jsonPrimitive?.contentOrNull
                ?: args["enabled"]?.jsonPrimitive?.contentOrNull
                ?: action
        }
        return listOf(DiffPreview("dev_1", action.uppercase(), detail.ifBlank { action }, null))
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        when (args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()) {
            "clipboard_write" -> "确认写入剪贴板"
            "speak_text" -> "确认语音播报"
            "stop_speaking" -> "确认停止语音播报"
            else -> "确认执行设备系统控制"
        }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?: return ToolResult(false, "缺少参数 action")

        return when (action) {
            "get_status" -> executeGetStatus()
            "clipboard_read" -> executeClipboardRead()
            "clipboard_write" -> executeClipboardWrite(args["text"]?.jsonPrimitive?.contentOrNull)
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
            "set_volume" -> executeSetVolume(args)
            "set_ringer_mode" -> executeSetRingerMode(args["mode"]?.jsonPrimitive?.contentOrNull)
            "set_dnd" -> executeSetDnd(args)
            "media_control" -> executeMediaControl(args["mode"]?.jsonPrimitive?.contentOrNull ?: args["command"]?.jsonPrimitive?.contentOrNull)
            "set_torch" -> executeSetTorch(args["enabled"]?.jsonPrimitive?.booleanOrNull)
            "vibrate" -> executeVibrate(args["durationMs"]?.jsonPrimitive?.longOrNull ?: 200L)
            "set_brightness" -> executeSetBrightness(args)
            "set_screen_timeout" -> executeSetScreenTimeout(args["timeoutSeconds"]?.jsonPrimitive?.intOrNull)
            "open_quick_panel" -> executeOpenQuickPanel(args["mode"]?.jsonPrimitive?.contentOrNull ?: args["command"]?.jsonPrimitive?.contentOrNull)
            "global_action" -> executeGlobalAction(args["command"]?.jsonPrimitive?.contentOrNull ?: args["mode"]?.jsonPrimitive?.contentOrNull)
            "get_location" -> executeGetLocation()
            "battery_optimization" -> executeBatteryOptimization()
            else -> ToolResult(false, "不支持的 device_control 动作：$action")
        }
    }

    private suspend fun executeGetStatus(): ToolResult = withContext(Dispatchers.IO) {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val batteryPct = runCatching {
            val p = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (p in 0..100) p else {
                val lvl = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (lvl >= 0 && scale > 0) (lvl * 100) / scale else -1
            }
        }.getOrDefault(-1)
        val isCharging = bm?.isCharging ?: false

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val netType = when {
            caps == null -> "NONE"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            else -> "OTHER"
        }
        val wifiEnabled = runCatching {
            (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.isWifiEnabled
        }.getOrNull()
        val btEnabled = runCatching {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled
        }.getOrNull()
        val brightness = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull()
        val autoBright = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        }.getOrNull()
        val timeoutSec = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT) / 1000
        }.getOrNull()
        val dndFilter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        val dndLabel = when (dndFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority"
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms"
            NotificationManager.INTERRUPTION_FILTER_NONE -> "total_silence"
            else -> "unknown"
        }

        val storageStats = runCatching {
            val root = Environment.getExternalStorageDirectory()
            val stat = StatFs(root.absolutePath)
            val total = stat.totalBytes
            val avail = stat.availableBytes
            val used = (total - avail).coerceAtLeast(0L)
            Triple(total, used, avail)
        }.getOrNull()
        val sandboxInfo = pathValidator?.let { pv ->
            runCatching {
                val dir = File(pv.sandboxRootCanonical)
                val count = if (dir.exists() && dir.isDirectory) {
                    dir.walkTopDown().maxDepth(3).count { it.isFile }
                } else 0
                pv.sandboxRootCanonical to count
            }.getOrNull()
        }

        val payload = buildJsonObject {
            put("time", ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss (EEEE)")))
            put("batteryPercent", batteryPct)
            put("isCharging", isCharging)
            put("network", netType)
            if (wifiEnabled != null) put("wifiEnabled", wifiEnabled)
            if (btEnabled != null) put("bluetoothEnabled", btEnabled)
            if (am != null) {
                put("ringerMode", when (am.ringerMode) {
                    AudioManager.RINGER_MODE_NORMAL -> "normal"
                    AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                    AudioManager.RINGER_MODE_SILENT -> "silent"
                    else -> "unknown"
                })
                put("mediaVolume", "${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}")
                put("ringVolume", "${am.getStreamVolume(AudioManager.STREAM_RING)}/${am.getStreamMaxVolume(AudioManager.STREAM_RING)}")
                put("alarmVolume", "${am.getStreamVolume(AudioManager.STREAM_ALARM)}/${am.getStreamMaxVolume(AudioManager.STREAM_ALARM)}")
            }
            put("dndMode", dndLabel)
            if (brightness != null) put("brightnessPercent", ((brightness * 100f) / 255f).roundToInt().coerceIn(0, 100))
            if (autoBright != null) put("autoBrightness", autoBright)
            if (timeoutSec != null) put("screenTimeoutSec", timeoutSec)
            if (storageStats != null) {
                val (total, used, avail) = storageStats
                put("storageTotalGB", formatGb(total))
                put("storageUsedGB", formatGb(used))
                put("storageAvailableGB", formatGb(avail))
                put("storageUsedPercent", if (total > 0L) ((used * 100L) / total).toInt() else 0)
            }
            if (sandboxInfo != null) {
                put("sandboxPath", sandboxInfo.first)
                put("sandboxFileCount", sandboxInfo.second)
            }
            put("canWriteSettings", Settings.System.canWrite(context))
            put("hasDndAccess", nm?.isNotificationPolicyAccessGranted == true)
            put("ignoringBatteryOptimizations", pm?.isIgnoringBatteryOptimizations(context.packageName) == true)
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

    private fun formatGb(bytes: Long): String =
        String.format(Locale.US, "%.2f", bytes / (1024.0 * 1024.0 * 1024.0))

    private fun executeSetVolume(args: JsonObject): ToolResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ToolResult(false, "无法获取 AudioManager")
        val streamName = args["stream"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "music"
        val streamType = when (streamName) {
            "ring", "铃声" -> AudioManager.STREAM_RING
            "alarm", "闹钟" -> AudioManager.STREAM_ALARM
            "call", "通话" -> AudioManager.STREAM_VOICE_CALL
            "notification", "通知" -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
        val current = am.getStreamVolume(streamType)
        val percent = args["percent"]?.jsonPrimitive?.intOrNull
        val delta = args["delta"]?.jsonPrimitive?.intOrNull
        val target = computeTargetVolume(current, max, percent, delta)
        return runCatching {
            am.setStreamVolume(streamType, target, 0)
            val pctOut = ((target * 100f) / max).roundToInt()
            ToolResult(true, "已将 $streamName 音量调整为 $target/$max（约 $pctOut%）。")
        }.getOrElse {
            ToolResult(false, "调节音量失败（可能是勿扰权限限制）：${it.message}")
        }
    }

    private fun executeSetRingerMode(rawMode: String?): ToolResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ToolResult(false, "无法获取 AudioManager")
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val target = when (rawMode?.trim()?.lowercase()) {
            "normal", "响铃", "正常" -> AudioManager.RINGER_MODE_NORMAL
            "vibrate", "震动", "振动" -> AudioManager.RINGER_MODE_VIBRATE
            "silent", "静音" -> AudioManager.RINGER_MODE_SILENT
            else -> return ToolResult(false, "不支持的响铃模式：$rawMode（可选 normal/vibrate/silent）")
        }
        if (target == AudioManager.RINGER_MODE_SILENT && nm?.isNotificationPolicyAccessGranted == false) {
            return ToolResult(false, "切换静音需要「勿扰模式权限」，请在「设置 → 权限与工具 → 勿扰模式权限」开启。")
        }
        return runCatching {
            am.ringerMode = target
            ToolResult(true, "已切换响铃模式为：$rawMode")
        }.getOrElse {
            ToolResult(false, "切换响铃模式失败：${it.message}")
        }
    }

    private fun executeSetDnd(args: JsonObject): ToolResult {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return ToolResult(false, "无法获取 NotificationManager")
        if (!nm.isNotificationPolicyAccessGranted) {
            return ToolResult(false, "尚未授予「勿扰模式权限」，请引导用户前往「设置 → 权限与工具 → 勿扰模式权限」开启。")
        }
        val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
        val modeRaw = args["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        val filter = when {
            modeRaw == "off" || enabled == false -> NotificationManager.INTERRUPTION_FILTER_ALL
            modeRaw == "alarms" -> NotificationManager.INTERRUPTION_FILTER_ALARMS
            modeRaw == "total_silence" || modeRaw == "none" -> NotificationManager.INTERRUPTION_FILTER_NONE
            modeRaw == "priority" || modeRaw == "on" || enabled == true -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
            else -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
        return runCatching {
            nm.setInterruptionFilter(filter)
            ToolResult(true, "已更新勿扰模式状态（filter=$filter）。")
        }.getOrElse { ToolResult(false, "设置勿扰模式失败：${it.message}") }
    }

    private fun executeMediaControl(rawCmd: String?): ToolResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ToolResult(false, "无法获取 AudioManager")
        val keyCode = when (rawCmd?.trim()?.lowercase()) {
            "play_pause", "toggle", "暂停", "播放暂停" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "play", "播放" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next", "下一首", "下一曲" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "prev", "previous", "上一首", "上一曲" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop", "停止" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return ToolResult(false, "不支持的媒体指令：$rawCmd（可选 play_pause/play/pause/next/prev/stop）")
        }
        return runCatching {
            val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
            val up = KeyEvent(KeyEvent.ACTION_UP, keyCode)
            am.dispatchMediaKeyEvent(down)
            am.dispatchMediaKeyEvent(up)
            ToolResult(true, "已发送媒体控制指令：$rawCmd")
        }.getOrElse { ToolResult(false, "媒体控制失败：${it.message}") }
    }

    private fun executeSetTorch(enabled: Boolean?): ToolResult {
        if (enabled == null) return ToolResult(false, "缺少 boolean 参数 enabled")
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return ToolResult(false, "无法获取 CameraManager")
        return runCatching {
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return ToolResult(false, "当前设备未检测到可用闪光灯/手电筒")

            cm.setTorchMode(cameraId, enabled)
            ToolResult(true, if (enabled) "已开启手电筒。" else "已关闭手电筒。")
        }.getOrElse { ToolResult(false, "控制手电筒失败（可能正被相机占用）：${it.message}") }
    }

    private fun executeVibrate(durationMs: Long): ToolResult {
        val safeMs = durationMs.coerceIn(50L, 3_000L)
        return runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return ToolResult(false, "设备不支持震动")
            vibrator.vibrate(VibrationEffect.createOneShot(safeMs, VibrationEffect.DEFAULT_AMPLITUDE))
            ToolResult(true, "已触发震动（${safeMs}ms）。")
        }.getOrElse { ToolResult(false, "触发震动失败：${it.message}") }
    }

    private fun executeSetBrightness(args: JsonObject): ToolResult {
        if (!Settings.System.canWrite(context)) {
            return ToolResult(false, "尚未授予「修改系统设置」权限，请引导用户前往「设置 → 权限与工具 → 修改系统设置」开启。")
        }
        val autoBright = args["autoBrightness"]?.jsonPrimitive?.booleanOrNull
        val percent = args["percent"]?.jsonPrimitive?.intOrNull
        if (autoBright == null && percent == null) {
            return ToolResult(false, "请至少提供 percent（0~100）或 autoBrightness（true/false）")
        }
        return runCatching {
            val parts = mutableListOf<String>()
            if (autoBright != null) {
                Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    if (autoBright) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                parts += if (autoBright) "自动亮度已开启" else "自动亮度已关闭"
            }
            if (percent != null) {
                if (autoBright == null) {
                    Settings.System.putInt(
                        context.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    )
                }
                val val255 = clampBrightness(percent)
                Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, val255)
                parts += "亮度设为 ${percent.coerceIn(0, 100)}%（$val255/255）"
            }
            ToolResult(true, "已完成：${parts.joinToString("，")}。")
        }.getOrElse { ToolResult(false, "修改亮度失败：${it.message}") }
    }

    private fun executeSetScreenTimeout(seconds: Int?): ToolResult {
        if (!Settings.System.canWrite(context)) {
            return ToolResult(false, "尚未授予「修改系统设置」权限，请在「设置 → 权限与工具 → 修改系统设置」开启。")
        }
        if (seconds == null) return ToolResult(false, "缺少参数 timeoutSeconds（15~1800）")
        val ms = clampTimeoutMs(seconds)
        return runCatching {
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, ms)
            ToolResult(true, "已将息屏时间设置为 ${ms / 1000} 秒。")
        }.getOrElse { ToolResult(false, "设置息屏时间失败：${it.message}") }
    }

    private fun executeOpenQuickPanel(panelRaw: String?): ToolResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return ToolResult(false, "系统快捷半屏面板仅支持 Android 10+")
        }
        val action = when (panelRaw?.trim()?.lowercase()) {
            "wifi", "wlan" -> Settings.Panel.ACTION_WIFI
            "internet", "network", "流量", "网络" -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            "volume", "音量" -> Settings.Panel.ACTION_VOLUME
            "nfc" -> Settings.Panel.ACTION_NFC
            "bluetooth", "bt", "蓝牙" -> Settings.ACTION_BLUETOOTH_SETTINGS
            else -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
        }
        return runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolResult(true, "已弹出系统快捷面板：$panelRaw")
        }.getOrElse { ToolResult(false, "打开快捷面板失败：${it.message}") }
    }

    private fun executeGlobalAction(cmdRaw: String?): ToolResult {
        val svc = AgentAccessibilityService.currentInstance
            ?: return ToolResult(false, "执行全局系统动作需要开启无障碍服务（设置 → 权限与工具 → 无障碍手机操控）。")
        val cmd = cmdRaw?.trim()?.lowercase().orEmpty()
        val actionCode = when (cmd) {
            "notifications", "通知栏" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "控制中心" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "split_screen", "分屏" -> AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "lock_screen", "锁屏" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
                else return ToolResult(false, "一键锁屏仅支持 Android 9+")
            }
            "screenshot", "截屏" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
                else return ToolResult(false, "系统截屏仅支持 Android 9+")
            }
            else -> return ToolResult(false, "不支持的全局动作：$cmdRaw")
        }
        return if (svc.performGlobal(actionCode)) {
            ToolResult(true, "已执行全局系统动作：$cmd")
        } else {
            ToolResult(false, "全局系统动作执行失败：$cmd")
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun executeGetLocation(): ToolResult {
        val grant = currentPrivacyGrant()
        if (!grant.isScopeUnblocked(PrivacyScope.LOCATION_DATA)) {
            return ToolResult(
                false,
                "隐私护盾已屏蔽【${PrivacyScope.LOCATION_DATA.label}】：如需读取当前位置，请切换到「4 档 · 无限制执行」并在提示词中明确提及「定位/位置/在哪」。"
            )
        }
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            return ToolResult(false, "尚未授予定位权限，请在「设置 → 权限与工具 → 定位权限」开启。")
        }
        return withContext(Dispatchers.IO) {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return@withContext ToolResult(false, "无法获取 LocationManager")
            val candidates = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            var best: Location? = null
            for (prov in candidates) {
                val loc = runCatching { lm.getLastKnownLocation(prov) }.getOrNull() ?: continue
                if (best == null || loc.time > best.time) best = loc
            }
            if (best == null) {
                return@withContext ToolResult(false, "暂未获取到最近定位缓存，请先确认手机已开启定位服务。")
            }
            val address = runCatching {
                @Suppress("DEPRECATION")
                Geocoder(context, Locale.CHINA).getFromLocation(best.latitude, best.longitude, 1)
                    ?.firstOrNull()?.getAddressLine(0)
            }.getOrNull()
            val payload = buildJsonObject {
                put("latitude", best.latitude)
                put("longitude", best.longitude)
                put("accuracyMeters", best.accuracy.toInt())
                put("provider", best.provider ?: "unknown")
                if (!address.isNullOrBlank()) put("address", address)
            }
            ToolResult(true, payload.toString())
        }
    }

    @SuppressLint("BatteryLife")
    private fun executeBatteryOptimization(): ToolResult {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return ToolResult(false, "无法获取 PowerManager")
        val ignoring = pm.isIgnoringBatteryOptimizations(context.packageName)
        if (ignoring) {
            return ToolResult(true, "PocketAgent 已处于「忽略电池优化」白名单，后台定时任务保活正常。")
        }
        return runCatching {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolResult(true, "已拉起系统「忽略电池优化」授权弹窗，请用户确认以保障后台定时任务稳定运行。")
        }.getOrElse {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                ToolResult(true, "已打开电池优化设置页，请将 PocketAgent 设为无限制。")
            }.getOrElse { err ->
                ToolResult(false, "无法打开电池优化设置：${err.message}")
            }
        }
    }

    companion object {
        fun computeTargetVolume(current: Int, max: Int, percent: Int?, delta: Int?): Int {
            val safeMax = max.coerceAtLeast(1)
            return when {
                percent != null -> ((percent.coerceIn(0, 100) / 100f) * safeMax).roundToInt().coerceIn(0, safeMax)
                delta != null -> (current + delta).coerceIn(0, safeMax)
                else -> current.coerceIn(0, safeMax)
            }
        }

        fun clampBrightness(percent: Int): Int {
            val pct = percent.coerceIn(0, 100)
            return ((pct / 100f) * 255f).roundToInt().coerceIn(1, 255)
        }

        fun clampTimeoutMs(seconds: Int): Int = seconds.coerceIn(15, 1800) * 1000
    }
}
