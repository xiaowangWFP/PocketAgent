package com.pocketagent.tools.phoneuse

import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.core.llm.ModelRouter
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import com.pocketagent.tools.file.OfflineOcrEngine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class PhoneGetScreenTool(
    private val appLauncherHelper: AppLauncherHelper,
    private val modelRouter: ModelRouter,
    private val offlineOcrEngine: OfflineOcrEngine? = null
) : AgentTool {

    override val name = "phone_get_screen"
    override val description = "读取当前手机屏幕的精简 UI 节点树（为可交互控件分配短编号 [1]、[2]...，极省 Token）。当页面为自绘/Canvas/H5 或需要看画面时可设 useVisionFallback=true：Android 14+ 自动仅抓取目标应用窗口（排除本应用悬浮窗与状态栏，不保存截图文件），多模态模型默认直接查看原图（也可传 visionQuery 做聚焦转述），纯文本模型自动走内存离线 OCR。也可设 listInstalledApps=true 查看可启动应用。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("useVisionFallback", buildJsonObject {
                    put("type", "boolean")
                    put("description", "当节点树为空或需要看图理解页面时设为 true（不保存相册文件，Android 14+ 自动排除悬浮窗）")
                })
                put("visionQuery", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：配合 useVisionFallback=true 使用，指定希望聚焦识别屏幕中的哪类信息；留空时多模态模型直接查看无遮挡窗口原图")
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
        val visionQuery = args["visionQuery"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val includeBounds = args["includeBounds"]?.jsonPrimitive?.booleanOrNull ?: false
        val service = AgentAccessibilityService.currentInstance
            ?: return ToolResult(
                false,
                "无障碍服务未开启。请引导用户前往「设置 → 实验室 · Phone Use → 开启无障碍服务」。"
            )

        val grant = currentPrivacyGrant()
        val allowPassword = grant.isScopeUnblocked(PrivacyScope.PASSWORD_AUTH)
        val snapshot = service.captureScreenSnapshot()

        if (PrivacyShield.isPasswordOrAuthPackage(snapshot.packageName) && !allowPassword) {
            return ToolResult(
                true,
                "[隐私护盾] 当前处于密码管理器/验证器界面（${snapshot.packageName}），已对 Agent 遮蔽。" +
                    "如需读取，请切换到「4 档 · 无限制执行」并在提示词中明确提及「密码」或「验证器」。"
            )
        }

        val sb = StringBuilder(
            UiTreeCompressor.formatForLlm(
                snapshot,
                includeBounds = includeBounds,
                maskPasswordLabels = !allowPassword
            )
        )
        val attachedImages = mutableListOf<String>()

        val needsVision = useVision || snapshot.nodes.isEmpty()
        if (needsVision && (!snapshot.hasPasswordField || allowPassword)) {
            val activeProfile = modelRouter.getActiveProfile()
            val resolvedCaps = activeProfile?.let { modelRouter.resolveCapabilities(it) }
            val screenshotRes = service.takeScreenshotBase64Jpeg(
                preferredPackage = snapshot.packageName.takeIf { it.isNotBlank() && it != "unknown" }
            )
            screenshotRes.onSuccess { b64 ->
                if (activeProfile != null && resolvedCaps?.supportsVision == true) {
                    if (visionQuery == null && activeProfile.type == ProviderType.OPENAI_COMPATIBLE) {
                        attachedImages += b64
                        sb.append("\n\n[已附带当前应用窗口无遮挡画面，请直接查看图片内容]")
                    } else {
                        val provider = modelRouter.createProvider(activeProfile)
                        val descRes = provider.describeImage(
                            imageBase64Jpeg = b64,
                            prompt = visionQuery ?: "请简洁描述这张手机屏幕当前显示的内容与主要可点击按钮位置（中文）。"
                        )
                        descRes.onSuccess { desc ->
                            sb.append("\n\n[视觉截屏补充]\n").append(desc.trim())
                        }.onFailure { err ->
                            sb.append("\n\n[视觉识图失败: ${err.message}]")
                        }
                    }
                } else if (offlineOcrEngine != null) {
                    val ocrRes = offlineOcrEngine.recognizeJpegBase64(b64)
                    val ocrText = ocrRes.getOrNull()?.trim().orEmpty()
                    if (ocrText.isNotEmpty()) {
                        sb.append("\n\n[屏幕离线OCR补充]\n").append(ocrText.take(3_000))
                    } else if (useVision) {
                        sb.append("\n\n[提示：当前模型未启用 Vision，端侧内存离线 OCR 未检测到明显文字]")
                    }
                } else if (useVision) {
                    sb.append("\n\n[提示：当前模型未启用 Vision 多模态能力，无法执行截屏识图]")
                }
            }.onFailure { err ->
                if (useVision) {
                    sb.append("\n\n[无障碍截屏失败: ${err.message}]")
                }
            }
        }

        if (listApps) {
            val apps = appLauncherHelper.listInstalledApps(limit = 50)
            sb.append("\n\n[可启动应用（前 ").append(apps.size).append(" 项）]\n")
            apps.forEach { (label, pkg) ->
                sb.append("- ").append(label).append(" (").append(pkg).append(")\n")
            }
        }

        val finalOutput = PrivacyShield.redactSensitiveText(sb.toString().trimEnd(), grant).text
        return ToolResult(
            success = true,
            content = finalOutput,
            attachedImagesBase64 = attachedImages
        )
    }
}
