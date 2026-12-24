package com.pocketagent.tools.phoneuse

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.llm.ModelRouter
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class PhoneGetScreenTool(
    private val appLauncherHelper: AppLauncherHelper,
    private val modelRouter: ModelRouter
) : AgentTool {

    override val name = "phone_get_screen"
    override val description = "读取当前手机屏幕的精简 UI 节点树（为可交互控件分配短编号 [1]、[2]...，极省 Token）。当页面为游戏/Canvas/H5 且当前模型支持 Vision 时，可设 useVisionFallback=true 截屏识别。也可设 listInstalledApps=true 查看可启动应用。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("useVisionFallback", buildJsonObject {
                    put("type", "boolean")
                    put("description", "当节点树为空或需要看图理解页面时设为 true（需当前模型支持 Vision）")
                })
                put("includeBounds", buildJsonObject {
                    put("type", "boolean")
                    put("description", "是否附带每个控件的像素坐标 (left,top,right,bottom)，仅在需要坐标点击 tap 时设为 true，默认 false")
                })
                put("listInstalledApps", buildJsonObject {
                    put("type", "boolean")
                    put("description", "可选：附带返回手机已安装可启动的应用列表（用于 launch_app）")
                })
            }
        )
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val listApps = args["listInstalledApps"]?.jsonPrimitive?.booleanOrNull ?: false
        val useVision = args["useVisionFallback"]?.jsonPrimitive?.booleanOrNull ?: false
        val includeBounds = args["includeBounds"]?.jsonPrimitive?.booleanOrNull ?: false
        val service = AgentAccessibilityService.currentInstance
            ?: return ToolResult(
                false,
                "无障碍服务未开启。请引导用户前往「设置 → 实验室 · Phone Use → 开启无障碍服务」。"
            )

        val snapshot = service.captureScreenSnapshot()
        val sb = StringBuilder(UiTreeCompressor.formatForLlm(snapshot, includeBounds = includeBounds))

        val needsVision = useVision || snapshot.nodes.isEmpty()
        if (needsVision && !snapshot.hasPasswordField) {
            val activeProfile = modelRouter.getActiveProfile()
            if (activeProfile != null && activeProfile.capabilities.supportsVision) {
                val screenshotRes = service.takeScreenshotBase64Jpeg()
                screenshotRes.onSuccess { b64 ->
                    val provider = modelRouter.createProvider(activeProfile)
                    val descRes = provider.describeImage(
                        imageBase64Jpeg = b64,
                        prompt = "请简洁描述这张手机屏幕当前显示的内容与主要可点击按钮位置（中文）。"
                    )
                    descRes.onSuccess { desc ->
                        sb.append("\n\n[视觉截屏补充]\n").append(desc.trim())
                    }.onFailure { err ->
                        sb.append("\n\n[视觉识图失败: ${err.message}]")
                    }
                }.onFailure { err ->
                    if (useVision) {
                        sb.append("\n\n[无障碍截屏失败: ${err.message}]")
                    }
                }
            } else if (useVision) {
                sb.append("\n\n[提示：当前模型未启用 Vision 多模态能力，无法执行截屏识图]")
            }
        }

        if (listApps) {
            val apps = appLauncherHelper.listInstalledApps(limit = 50)
            sb.append("\n\n[可启动应用（前 ").append(apps.size).append(" 项）]\n")
            apps.forEach { (label, pkg) ->
                sb.append("- ").append(label).append(" (").append(pkg).append(")\n")
            }
        }

        return ToolResult(true, sb.toString().trimEnd())
    }
}
