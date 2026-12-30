package com.pocketagent.tools.phoneuse

import android.accessibilityservice.AccessibilityService
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.service.FloatingOverlayManager
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

class PhoneActionTool(
    private val appLauncherHelper: AppLauncherHelper,
    private val guard: SensitiveScreenGuard,
    private val overlayManager: FloatingOverlayManager,
    private val blockedPackagesProvider: () -> Set<String>
) : AgentTool {

    override val name = "phone_action"
    override val description = "执行手机界面操控动作：click_node(按ID点击)、tap(坐标点击)、input_text(输入文本)、swipe(上下左右滑动)、back/home/recents(系统键)、launch_app(启动App)、wait(等待)。默认在动作完成后自动返回精简新界面，无需再单独调用 phone_get_screen。敏感/支付界面会自动弹窗人工确认，密码框硬性禁止操作。"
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
                            "click_node", "tap", "input_text", "swipe",
                            "back", "home", "recents", "launch_app", "wait"
                        ).forEach { add(JsonPrimitive(it)) }
                    })
                })
                put("nodeId", buildJsonObject {
                    put("type", "integer")
                    put("description", "phone_get_screen 返回的节点短编号")
                })
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "input_text 要填入的文本")
                })
                put("submit", buildJsonObject {
                    put("type", "boolean")
                    put("description", "input_text 后是否自动触发搜索/回车键，默认 false")
                })
                put("x", buildJsonObject { put("type", "number") })
                put("y", buildJsonObject { put("type", "number") })
                put("direction", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        listOf("up", "down", "left", "right").forEach { add(JsonPrimitive(it)) }
                    })
                })
                put("app", buildJsonObject {
                    put("type", "string")
                    put("description", "launch_app 应用名或包名（如 Chrome、设置、哔哩哔哩）")
                })
                put("durationMs", buildJsonObject {
                    put("type", "integer")
                    put("description", "wait 或 swipe 持续毫秒数")
                })
                put("returnScreen", buildJsonObject {
                    put("type", "boolean")
                    put("description", "执行后是否自动附带动作后的精简屏幕节点树（默认 true，省去再单独调 phone_get_screen）")
                })
            }
        )
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val assessment = assess(args)
        return when (assessment.level) {
            ActionRiskLevel.CONFIRM -> RiskLevel.CONFIRM_REQUIRED
            ActionRiskLevel.ALLOW, ActionRiskLevel.HARD_BLOCK -> RiskLevel.READ_ONLY // HARD_BLOCK refused in execute()
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim().orEmpty()
        val nodeId = args["nodeId"]?.jsonPrimitive?.intOrNull
        val node = nodeId?.let { AgentAccessibilityService.currentInstance?.getCachedNode(it) }
        val assessment = assess(args)
        val desc = when {
            action == "launch_app" -> args["app"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "外部应用" }
            action == "home" -> "返回系统桌面"
            action == "recents" -> "打开最近任务"
            node != null -> "[$nodeId] ${node.label.ifBlank { node.role }}"
            action == "tap" -> "(${args["x"]?.jsonPrimitive?.floatOrNull}, ${args["y"]?.jsonPrimitive?.floatOrNull})"
            action == "input_text" -> "输入：${args["text"]?.jsonPrimitive?.contentOrNull.orEmpty().take(30)}"
            else -> action
        }
        val target = when (action) {
            "launch_app", "home", "recents" -> null
            else -> assessment.reason
        }
        return listOf(
            DiffPreview(
                id = "phone_act_1",
                actionLabel = action.uppercase(),
                source = desc,
                target = target
            )
        )
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "launch_app" -> "即将跳转外部应用"
            "home" -> "即将离开应用返回桌面"
            "recents" -> "即将切换最近任务"
            else -> "敏感屏幕操作确认"
        }

    override fun buildApprovalSummary(args: JsonObject, previews: List<DiffPreview>): String =
        when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "launch_app" -> "将离开 PocketAgent 并打开外部应用：${args["app"]?.jsonPrimitive?.contentOrNull.orEmpty()}"
            "home" -> "将离开 PocketAgent 返回系统桌面"
            "recents" -> "将离开 PocketAgent 打开最近任务"
            else -> assess(args).reason
        }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
            ?: return ToolResult(false, "缺少参数 action")
        val returnScreen = args["returnScreen"]?.jsonPrimitive?.booleanOrNull ?: true

        val grant = currentPrivacyGrant()
        val allowPassword = grant.isScopeUnblocked(PrivacyScope.PASSWORD_AUTH)

        // Check hard block even for ALLOW path
        val assessment = assess(args, allowPassword)
        if (assessment.level == ActionRiskLevel.HARD_BLOCK) {
            return ToolResult(false, assessment.reason)
        }

        // Hard-block operating PocketAgent's own UI in ALL modes (including UNRESTRICTED)
        val activePkg = AgentAccessibilityService.currentInstance?.getCurrentPackage()
        if (isSelfUiBlocked(action, activePkg)) {
            return ToolResult(
                false,
                "安全拦截：任何模式下均严禁通过 phone_action 操作 PocketAgent 自身界面（防止越权修改设置或自点确认按钮）。"
            )
        }

        if (action == "launch_app") {
            val query = args["app"]?.jsonPrimitive?.contentOrNull
                ?: return ToolResult(false, "缺少参数 app")
            overlayManager.updateStatus("正在打开 $query…")
            val res = appLauncherHelper.launchApp(query)
            if (res.isSuccess) delay(800L)
            return res.fold(
                onSuccess = { msg -> ToolResult(true, appendPostActionScreen(msg, returnScreen, allowPassword)) },
                onFailure = { ToolResult(false, it.message ?: "启动失败") }
            )
        }

        if (action == "wait") {
            val ms = (args["durationMs"]?.jsonPrimitive?.longOrNull ?: 1_000L).coerceIn(100L, 5_000L)
            overlayManager.updateStatus("等待 ${ms}ms…")
            delay(ms)
            return ToolResult(true, appendPostActionScreen("已等待 ${ms}ms", returnScreen, allowPassword))
        }

        val service = AgentAccessibilityService.currentInstance
            ?: return ToolResult(
                false,
                "无障碍服务未开启。请引导用户前往「设置 → 实验室 · Phone Use → 开启无障碍服务」。"
            )

        val res: Result<String> = when (action) {
            "click_node" -> {
                val nodeId = args["nodeId"]?.jsonPrimitive?.intOrNull
                    ?: return ToolResult(false, "缺少参数 nodeId")
                overlayManager.updateStatus("点击节点 [$nodeId]…")
                service.clickNode(nodeId)
            }
            "tap" -> {
                val x = args["x"]?.jsonPrimitive?.floatOrNull
                    ?: return ToolResult(false, "缺少参数 x")
                val y = args["y"]?.jsonPrimitive?.floatOrNull
                    ?: return ToolResult(false, "缺少参数 y")
                overlayManager.updateStatus("点击坐标 (${x.toInt()},${y.toInt()})…")
                if (service.performTap(x, y)) Result.success("已点击 (${x.toInt()},${y.toInt()})")
                else Result.failure(IllegalStateException("手势点击失败"))
            }
            "input_text" -> {
                val nodeId = args["nodeId"]?.jsonPrimitive?.intOrNull
                    ?: return ToolResult(false, "缺少参数 nodeId")
                val text = args["text"]?.jsonPrimitive?.contentOrNull
                    ?: return ToolResult(false, "缺少参数 text")
                val submit = args["submit"]?.jsonPrimitive?.booleanOrNull ?: false
                overlayManager.updateStatus("输入文本…")
                service.inputText(nodeId, text, submit, allowPassword = allowPassword)
            }
            "swipe" -> {
                val direction = args["direction"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "up"
                val duration = (args["durationMs"]?.jsonPrimitive?.longOrNull ?: 350L).coerceIn(150L, 1_500L)
                val snap = service.getLastSnapshot()
                val w = (snap?.screenWidth ?: service.resources.displayMetrics.widthPixels).toFloat()
                val h = (snap?.screenHeight ?: service.resources.displayMetrics.heightPixels).toFloat()
                val (x1, y1, x2, y2) = when (direction) {
                    "down" -> listOf(w * 0.5f, h * 0.30f, w * 0.5f, h * 0.75f)
                    "left" -> listOf(w * 0.80f, h * 0.5f, w * 0.20f, h * 0.5f)
                    "right" -> listOf(w * 0.20f, h * 0.5f, w * 0.80f, h * 0.5f)
                    else -> listOf(w * 0.5f, h * 0.75f, w * 0.5f, h * 0.30f)
                }
                overlayManager.updateStatus("滑动 ($direction)…")
                if (service.performSwipe(x1, y1, x2, y2, duration)) Result.success("已执行滑动：$direction")
                else Result.failure(IllegalStateException("滑动失败"))
            }
            "back" -> {
                if (service.performGlobal(AccessibilityService.GLOBAL_ACTION_BACK)) Result.success("已返回上一页")
                else Result.failure(IllegalStateException("返回操作失败"))
            }
            "home" -> {
                if (service.performGlobal(AccessibilityService.GLOBAL_ACTION_HOME)) Result.success("已返回桌面")
                else Result.failure(IllegalStateException("回到桌面失败"))
            }
            "recents" -> {
                if (service.performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS)) Result.success("已打开最近任务")
                else Result.failure(IllegalStateException("打开最近任务失败"))
            }
            else -> Result.failure(IllegalArgumentException("不支持的 phone_action：$action"))
        }

        if (res.isSuccess) {
            delay(500L)
        }
        return res.fold(
            onSuccess = { msg -> ToolResult(true, appendPostActionScreen(msg, returnScreen, allowPassword)) },
            onFailure = { ToolResult(false, it.message ?: "动作执行失败") }
        )
    }

    private suspend fun appendPostActionScreen(
        baseMessage: String,
        returnScreen: Boolean,
        allowPassword: Boolean
    ): String {
        if (!returnScreen) return baseMessage
        val svc = AgentAccessibilityService.currentInstance ?: return baseMessage
        val snap = runCatching { svc.captureScreenSnapshot() }.getOrNull() ?: return baseMessage
        val grant = currentPrivacyGrant()
        if (PrivacyShield.isPasswordOrAuthPackage(snap.packageName) && !allowPassword) {
            return "$baseMessage\n\n[隐私护盾] 已遮蔽密码管理器/验证器界面（${snap.packageName}）。"
        }
        val screenText = PrivacyShield.redactSensitiveText(
            UiTreeCompressor.formatForLlm(snap, includeBounds = false, maskPasswordLabels = !allowPassword),
            grant
        ).text
        return "$baseMessage\n\n[当前屏幕]\n$screenText"
    }

    private fun assess(args: JsonObject, allowPassword: Boolean = false): ActionRiskAssessment {
        val action = args["action"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val nodeId = args["nodeId"]?.jsonPrimitive?.intOrNull
        val text = args["text"]?.jsonPrimitive?.contentOrNull
        val svc = AgentAccessibilityService.currentInstance
        val targetNode = nodeId?.let { svc?.getCachedNode(it) }
        val pkg = svc?.getCurrentPackage()
        return guard.assessAction(
            action = action,
            targetNode = targetNode,
            currentPackage = pkg,
            inputText = text,
            customBlockedPackages = blockedPackagesProvider(),
            allowPasswordInput = allowPassword
        )
    }

    companion object {
        private val SELF_BLOCKED_ACTIONS = setOf("click_node", "tap", "input_text", "swipe")

        fun isSelfUiBlocked(action: String, activePackage: String?): Boolean =
            activePackage?.trim() == "com.pocketagent" &&
                action.trim().lowercase() in SELF_BLOCKED_ACTIONS
    }
}
