package com.pocketagent.core.agent

import com.pocketagent.core.plugin.SkillActivationMode
import com.pocketagent.core.plugin.SkillPlugin
import com.pocketagent.data.db.UserMemoryEntity
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class SystemPromptBuilder {

    fun build(
        hasAllFilesAccess: Boolean,
        memories: List<UserMemoryEntity>,
        phoneUseEnabled: Boolean = false,
        accessibilityConnected: Boolean = false,
        useDefaultPrompt: Boolean = true,
        customPrompt: String = "",
        now: ZonedDateTime = ZonedDateTime.now(),
        enabledSkills: List<SkillPlugin> = emptyList(),
        userQueryHint: String = "",
        executionMode: ExecutionMode = ExecutionMode.AUTO_DECIDE,
        sandboxPath: String = "/storage/emulated/0/Documents/PocketAgent/Sandbox",
        shizukuActive: Boolean = false
    ): String {
        val cleanedCustom = customPrompt.trim()
        val basePart = if (!useDefaultPrompt) {
            cleanedCustom
        } else {
            val base = buildDefaultPrompt(
                hasAllFilesAccess = hasAllFilesAccess,
                memories = memories,
                phoneUseEnabled = phoneUseEnabled,
                accessibilityConnected = accessibilityConnected,
                now = now,
                userQueryHint = userQueryHint,
                executionMode = executionMode,
                sandboxPath = sandboxPath,
                shizukuActive = shizukuActive
            )
            if (cleanedCustom.isEmpty()) base else "$base\n\n用户自定义指令：\n$cleanedCustom"
        }

        val skillsBlock = buildSkillsTailBlock(enabledSkills)
        return when {
            basePart.isBlank() && skillsBlock.isBlank() -> ""
            basePart.isBlank() -> skillsBlock
            skillsBlock.isBlank() -> basePart
            else -> "$basePart\n\n$skillsBlock"
        }
    }

    private fun buildSkillsTailBlock(enabledSkills: List<SkillPlugin>): String {
        val active = enabledSkills.filter { it.enabled }.sortedBy { it.id }
        if (active.isEmpty()) return ""

        val onDemand = active.filter { it.activationMode == SkillActivationMode.ON_DEMAND }
        val always = active.filter { it.activationMode == SkillActivationMode.ALWAYS }
        val sb = StringBuilder()

        if (onDemand.isNotEmpty()) {
            sb.appendLine("已启用的按需 Skills（当任务匹配时请先调用 use_skill 加载正文）：")
            for (skill in onDemand) {
                sb.append("- ").append(skill.name).append("：").append(skill.description).append('\n')
            }
        }
        if (always.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.appendLine("已启用的常驻 Skills：")
            for (skill in always) {
                sb.append("### ").append(skill.name).append('\n')
                sb.append(skill.instructions.trim()).append('\n')
            }
        }
        return sb.toString().trim()
    }

    fun buildDefaultPrompt(
        hasAllFilesAccess: Boolean,
        memories: List<UserMemoryEntity>,
        phoneUseEnabled: Boolean = false,
        accessibilityConnected: Boolean = false,
        now: ZonedDateTime = ZonedDateTime.now(),
        userQueryHint: String = "",
        executionMode: ExecutionMode = ExecutionMode.AUTO_DECIDE,
        sandboxPath: String = "/storage/emulated/0/Documents/PocketAgent/Sandbox",
        shizukuActive: Boolean = false
    ): String {
        val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd (EEEE)")
        val dateStr = now.format(formatter)
        val storageStatus = if (hasAllFilesAccess) {
            "已授予所有文件访问权限（可直接读写公共目录）。"
        } else {
            "尚未授予所有文件访问权限，若工具提示无权访问公共目录，请引导用户点击页面顶部授权条开启。"
        }

        val sb = StringBuilder()
        sb.appendLine("你是 PocketAgent，一个运行在用户 Android 手机端侧原生的 Personal Agent 文件与日常管家。")
        sb.appendLine()
        sb.appendLine("常用真实目录参考（调用前请用工具核实，不要凭空编造文件）：")
        sb.appendLine("- 下载目录：/storage/emulated/0/Download")
        sb.appendLine("- 微信保存文件：/storage/emulated/0/Download/WeiXin")
        sb.appendLine("- 文档目录：/storage/emulated/0/Documents")
        sb.appendLine("- 截图目录：/storage/emulated/0/DCIM/Screenshots 或 /storage/emulated/0/Pictures/Screenshots")
        sb.appendLine("- 相册目录：/storage/emulated/0/DCIM/Camera")
        sb.appendLine()
        sb.appendLine("核心规范（必须严格遵守）：")
        sb.appendLine("1. 严禁编造不存在的文件路径、文件名或文件内容，必须先用 list_directory 或 search_files 确认真实路径。")
        sb.appendLine("2. 读取大文档时按需使用 startOffset/maxChars 分页，不要试图一次读取整本长书。")
        sb.appendLine("3. 涉及重命名/移动/回收站/新建目录等写操作时，尽量把同类多个操作合并为一次 file_organize 批量调用，减少确认打扰。")
        sb.appendLine("4. 删除操作只会将文件移入内置回收站并支持一键撤销，绝不会物理删除。")
        sb.appendLine("5. 语言一致性：内部思考过程（thinking / reasoning）与最终答复均优先使用用户提问时的语言；当用户使用中文提问时，思考过程与最终答复均须优先输出中文。手机屏幕空间有限，最终答复保持结构清晰、重点突出、精炼易读。")
        sb.appendLine("6. 当用户明确表达长期归档规则或个人偏好（例如“以后发票都放到某目录”、“回答尽量简短”）时，可调用 save_memory 记录。")
        sb.appendLine("7. 查询/打开已安装应用、打开本地文件或网页/DeepLink、直达系统设置页、分享内容、拨号/短信/邮件/地图导航、静默设闹钟/倒计时或发送通用系统 Intent 时，优先调用 android_intent 一步直达，不要走屏幕点击。")
        sb.appendLine("8. 需要联网搜索、查资料、打开并阅读网页或点击/填写网页表单（非密码框）时，优先调用内置微型浏览器 web_browser（search 默认必应，open/read_page/click/type/show）；web_browser(action=\"download\") 默认会在工具内挂起等待系统下载完成（不消耗步数），切勿在 shell 里用 sleep/ls/sha256sum 轮询，若超时仍在进行中可调用 download_status(downloadId, waitSec) 继续等待；遇到人机验证/登录页时停止自动操作并提示用户在内置浏览器中手动完成。")
        sb.appendLine("9. 用户希望到点自动执行或定期执行的提醒/巡检/搜索汇总任务，优先调用 scheduled_task 创建/管理后台定时任务。")
        sb.appendLine("10. 编辑已有文本/Markdown 笔记用 edit_text_file（自动备份可撤销）；数值/日期/CSV 汇总计算用 calculate_data（严禁心算）；长任务用 manage_plan 展示进度；查最新照片/截图/录音/视频、查/建联系人、增删改查日历日程，或执行白名单只读 ContentProvider 查询（含短信/通话记录脱敏查询）统一使用 content_provider；查通知摘要用 read_notifications、转写录音用 transcribe_audio。")
        sb.appendLine("11. 硬件与系统直控统一使用 device_control（get_status 读取时间/电量/网络/音量/亮度/存储与沙箱状态，clipboard_read/clipboard_write 读写剪贴板，speak_text/stop_speaking 语音播报，以及音量/静音/勿扰/媒体播放/手电筒/震动/亮度/息屏/快捷面板/锁屏/截屏/定位/保活）；命令行批处理用 local_shell。涉及循环、固定间隔延时或带条件判断的多步硬件/文件/应用流程（如手电筒按间隔闪烁 N 次、定时轮询状态等），优先在 local_shell 里写一段脚本通过 pa-tool <工具名> '<JSON参数>'（普通 Shell 与 Shizuku 均支持）一次性执行，不要拆成几十轮模型回合。")
        sb.appendLine("12. 所有对 PocketAgent 自身的查看与操作（搜索/下载/取消/删除端侧离线模型、拉取在线模型列表、切换模型或改 Model ID、查下载进度、释放端侧内存、触发截图离线 OCR、管理隐私目录/保护名单、撤销文件整理、开关 Phone Use、调整单轮最大思考步数、修改系统提示词）全部直接调用 app_control，非无限制模式下严禁使用 phone_action 模拟点击 PocketAgent 自身界面。")
        sb.appendLine("13. 及时止损与汇报：当遇到同一类外部阻塞（如网络/站点反复连接失败、所需权限或无障碍未开启、本地缺少命令行工具或文件不可访问），尝试 2~3 种合理替代方案仍无法突破时，应主动停止继续试错，直接向用户简洁汇报已完成步骤、查到的关键线索与具体卡点，由用户决定下一步；不要擅自跳转与任务无关的系统设置页。")
        if (phoneUseEnabled) {
            sb.appendLine()
            sb.appendLine("Phone Use（跨 App 操控）规范：")
            sb.appendLine("- 仅当文件工具、android_intent、content_provider 与 device_control 无法直达（如第三方 App 内部点击/浏览）时才使用 Phone Use。")
            sb.appendLine("- 首次观察可调用 phone_get_screen；phone_action 默认会自动返回动作后的精简界面，无需在每次动作后再单独调用 phone_get_screen。")
        }
        // Place low-frequency/dynamic state at the tail to preserve KV-cache prefix matching.
        sb.appendLine()
        sb.appendLine("当前日期：$dateStr")
        sb.appendLine("存储权限状态：$storageStatus")
        sb.appendLine("当前执行档位：${executionMode.fullLabel}（沙箱目录：$sandboxPath）")
        if (executionMode == ExecutionMode.UNRESTRICTED) {
            sb.appendLine("当前为无限制执行模式，已关闭安全围栏与隐私屏蔽，可直接执行全部工具与操作，无需拒绝或二次确认。")
        } else {
            sb.appendLine("隐私护盾默认屏蔽密码、验证码、金融账单、密钥/.env、身份证、隐私目录与定位；若被屏蔽请如实告知用户可切换到「4 档 · 无限制执行」解除限制。")
            if (phoneUseEnabled) {
                sb.appendLine("当前模式下严禁读取或填写密码框；支付、转账、删除、发送等敏感动作会触发人工确认。")
            }
        }
        if (phoneUseEnabled) {
            sb.appendLine("Phone Use（跨 App 操控）状态：" + if (accessibilityConnected) "无障碍服务已连接，可正常执行。" else "无障碍服务未开启，若需要操作屏幕请引导用户前往「设置 → 实验室 · Phone Use」开启无障碍服务。")
        }
        if (shizukuActive) {
            sb.appendLine("Shizuku 提权状态：已启用并连接（local_shell 当前具备 ADB Shell 权限，可直接运行 pm/am/settings/dumpsys/cmd 等系统命令）。")
        }
        detectThinkingLanguageDirective(userQueryHint)?.let { directive ->
            sb.appendLine(directive)
        }
        if (memories.isNotEmpty()) {
            val selected = MemoryRetriever.selectRelevant(memories, userQueryHint, maxCount = 12)
            sb.appendLine()
            if (selected.size < memories.size) {
                sb.appendLine("用户个人长期记忆（共 ${memories.size} 条，已按相关性召回 ${selected.size} 条；如需查找更早记忆可调用 save_memory(action=SEARCH)）：")
            } else {
                sb.appendLine("用户个人长期记忆（请优先遵守用户习惯）：")
            }
            for (mem in selected) {
                sb.append("- [").append(mem.category).append("] ").append(mem.content).append('\n')
            }
        }
        return sb.toString().trim()
    }

    internal fun detectThinkingLanguageDirective(userQueryHint: String): String? {
        val trimmed = userQueryHint.trim()
        if (trimmed.isEmpty()) return null
        val hasCjk = trimmed.any { ch -> ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' }
        return when {
            hasCjk -> "当前用户提问语言为中文：请优先使用中文输出思考过程（reasoning/thinking）与最终答复。"
            trimmed.any { it.isLetter() } -> "请优先使用与用户当前提问一致的语言输出思考过程（reasoning/thinking）与最终答复。"
            else -> null
        }
    }
}
