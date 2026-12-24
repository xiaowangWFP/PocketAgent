package com.pocketagent.core.agent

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
        now: ZonedDateTime = ZonedDateTime.now()
    ): String {
        val cleanedCustom = customPrompt.trim()
        if (!useDefaultPrompt) {
            return cleanedCustom
        }
        val base = buildDefaultPrompt(
            hasAllFilesAccess = hasAllFilesAccess,
            memories = memories,
            phoneUseEnabled = phoneUseEnabled,
            accessibilityConnected = accessibilityConnected,
            now = now
        )
        return if (cleanedCustom.isEmpty()) {
            base
        } else {
            "$base\n\n用户自定义指令：\n$cleanedCustom"
        }
    }

    fun buildDefaultPrompt(
        hasAllFilesAccess: Boolean,
        memories: List<UserMemoryEntity>,
        phoneUseEnabled: Boolean = false,
        accessibilityConnected: Boolean = false,
        now: ZonedDateTime = ZonedDateTime.now()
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
        sb.appendLine("5. 手机屏幕空间有限，最终答复保持结构清晰、重点突出、精炼易读（优先中文）。")
        sb.appendLine("6. 当用户明确表达长期归档规则或个人偏好（例如“以后发票都放到某目录”、“回答尽量简短”）时，可调用 save_memory 记录。")
        sb.appendLine("7. 查询当前精确时间、打开本地文件、打开网页/DeepLink、查询蓝牙/Wi-Fi/电量状态、直达系统设置页、读写剪贴板或分享内容时，优先调用 system_action 一步直达，不要走屏幕点击。")
        sb.appendLine("8. 所有对 PocketAgent 自身的查看与操作（搜索/下载/取消/删除端侧离线模型、拉取在线模型列表、切换模型或改 Model ID、查下载进度、释放端侧内存、触发截图离线 OCR、管理隐私目录/保护名单、撤销文件整理、开关 Phone Use、调整单轮最大思考步数、修改系统提示词）全部直接调用 app_control，严禁使用 phone_action 模拟点击 PocketAgent 自身界面。")
        if (phoneUseEnabled) {
            sb.appendLine()
            sb.appendLine("Phone Use（跨 App 操控）规范：")
            sb.appendLine("- 仅当文件工具与 system_action 无法直达（如第三方 App 内部点击/浏览）时才使用 Phone Use。")
            sb.appendLine("- 首次观察可调用 phone_get_screen；phone_action 默认会自动返回动作后的精简界面，无需在每次动作后再单独调用 phone_get_screen。")
            sb.appendLine("- 严禁读取或填写任何密码框；遇到支付、转账、删除、发送等敏感动作会触发人工确认。")
        }
        // Place low-frequency/dynamic state at the tail to preserve KV-cache prefix matching.
        sb.appendLine()
        sb.appendLine("当前日期：$dateStr")
        sb.appendLine("存储权限状态：$storageStatus")
        if (phoneUseEnabled) {
            sb.appendLine("Phone Use（跨 App 操控）状态：" + if (accessibilityConnected) "无障碍服务已连接，可正常执行。" else "无障碍服务未开启，若需要操作屏幕请引导用户前往「设置 → 实验室 · Phone Use」开启无障碍服务。")
        }
        if (memories.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("用户个人长期记忆（请优先遵守用户习惯）：")
            for (mem in memories) {
                sb.append("- [").append(mem.category).append("] ").append(mem.content).append('\n')
            }
        }
        return sb.toString().trim()
    }
}
