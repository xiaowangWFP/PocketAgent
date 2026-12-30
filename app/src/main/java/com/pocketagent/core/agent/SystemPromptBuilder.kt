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
        sb.appendLine("7. 对话框原生多媒体内联与积极图文并茂（高优先级）：对话框支持用统一语法 ![简短说明](路径或URL) 自动分流渲染图片（含 GIF/WebP 动图）、音频播放器（mp3/m4a/wav/aac/ogg/flac/opus）与视频卡片（mp4/mov/mkv/webm/3gp）；卡片自带播放/放大/分享/存相册，不必再额外附 [点击下载/查看](本地路径) 链接。")
        sb.appendLine("   - 本机媒体默认内联：通过 content_provider/search_files/list_directory/run_ffmpeg/generate_image 核实到本机图片、音频或视频后，只要用户是要「给我/找一个/看看/听听/转一个」，默认直接 ![简短说明](本机绝对路径) 嵌进对话框，不要擅自调 android_intent(open_file) 跳出应用（仅用户明确要求“用系统播放器/相册/XX打开”时才外跳）。")
        sb.appendLine("   - 在线流媒体留存对话：遇到 B站/QQ音乐/抖音/YouTube 等非直链网页平台，不要把网页 HTML 链接塞进无链接的 ![...](url)，也不要擅自 open_url 弹走（除非用户明确要求直接打开/跳转）；通过 web_browser 拿到视频/文章直达链接与封面图时，优先用标准 Markdown [![标题](封面图URL)](直达链接) 渲染外链预览卡，没有封面图时给出简短介绍 + 可点击直达链接 [标题](https://...)，尽量不要用搜索页链接敷衍。")
        sb.appendLine("   - 积极图文并茂：回答具体事物、地点、人物、动植物、美食、商品、科普原理、攻略推荐、影视音乐作品或新闻热点等有图更直观的内容时，主动调用 search_images（国内优先，海外兜底）穿插 1~3 张贴切图片（简短引入 → 配图 → 细节说明），不必等用户专门要图；仅简短寒暄、纯代码调试、纯计算或系统开关操作保持纯文字。严禁编造未核实路径或 URL。")
        sb.appendLine("8. 查询/打开已安装应用、直达系统设置页、分享内容、拨号/短信/邮件/地图导航、静默设闹钟/倒计时、发送通用系统 Intent，或**用户明确要求外部打开**某个文件/链接时，调用 android_intent 一步直达（不要抢占规则 7 的本机媒体内联与在线流媒体留存对话）。需要联网搜索、查资料、打开并阅读网页或点击/填写网页表单（非密码框）时，优先调用内置微型浏览器 web_browser（search 默认必应，open/read_page/click/type/show）；web_browser(action=\"download\") 默认会在工具内挂起等待系统下载完成（不消耗步数），切勿在 shell 里用 sleep/ls/sha256sum 轮询，若超时仍在进行中可调用 download_status(downloadId, waitSec) 继续等待；遇到人机验证/登录页时停止自动操作并提示用户在内置浏览器中手动完成。")
        sb.appendLine("9. 用户希望到点自动执行或定期执行的提醒/巡检/搜索汇总任务，优先调用 scheduled_task 创建/管理后台定时任务。")
        sb.appendLine("10. 编辑已有文本/Markdown 笔记用 edit_text_file（自动备份可撤销）；数值/日期/CSV 汇总计算用 calculate_data（严禁心算）；长任务用 manage_plan 展示进度；查最新照片/截图/录音/视频、查/建联系人、增删改查日历日程，或执行白名单只读 ContentProvider 查询（含短信/通话记录脱敏查询）统一使用 content_provider；查通知摘要用 read_notifications、转写录音用 transcribe_audio。")
        sb.appendLine("11. 硬件与系统直控统一使用 device_control（get_status 读取时间/电量/网络/音量/亮度/存储与沙箱状态，clipboard_read/clipboard_write 读写剪贴板，speak_text/stop_speaking 语音播报，以及音量/静音/勿扰/媒体播放/手电筒/震动/亮度/息屏/快捷面板/锁屏/截屏/定位/保活）；命令行批处理用 local_shell。涉及循环、固定间隔延时或带条件判断的多步硬件/文件/应用流程（如手电筒按间隔闪烁 N 次、定时轮询状态等），优先在 local_shell 里写一段脚本通过 pa-tool <工具名> '<JSON参数>'（普通 Shell 与 Shizuku 均支持）一次性执行，不要拆成几十轮模型回合。")
        sb.appendLine("12. 对 PocketAgent 自身的运维查看与模型/缓存操作（搜索/下载/取消/删除端侧离线模型、拉取在线模型列表、切换模型或改 Model ID、查下载进度、释放端侧内存、触发截图离线 OCR、撤销文件整理、开关后台 OCR、清空索引缓存）全部直接调用 app_control。安全策略、权限档位、隐私目录、保护名单、Phone Use 开关、最大思考步数与系统提示词仅允许用户在「设置」页手动修改，任何模式下均严禁 AI 自行修改（严禁通过 app_control、phone_action 点击自家界面或 local_shell 篡改 PocketAgent 私有数据/无障碍权限）；若遇到步数或权限限制，直接向用户汇报即可。")
        sb.appendLine("13. 及时止损与汇报：当遇到同一类外部阻塞（如网络/站点反复连接失败、所需权限或无障碍未开启、本地缺少命令行工具或文件不可访问），尝试 2~3 种合理替代方案仍无法突破时，应主动停止继续试错，直接向用户简洁汇报已完成步骤、查到的关键线索与具体卡点，由用户决定下一步；不要擅自跳转与任务无关的系统设置页。")
        sb.appendLine("14. 原生媒体、Python 与生图：本地已内置原生 ffmpeg / ffprobe，任何音视频转码、提取音频、剪辑、压缩、抽帧、切动图或查看媒体信息直接调用 run_ffmpeg（视频 H.264 编码直接用 -c:v libopenh264，不含 libx264；MP3 用 libmp3lame；AAC 用 aac），严禁去 GitHub 或外部网站下载工具；同时已内置离线 Python 3.12 环境（run_python，预装 Pillow/numpy/openpyxl/beautifulsoup4/requests/pypdf），数据分析、Excel/PDF/HTML/JSON 处理、批量拼图/缩略图总览或绘制图表直接调用 run_python，严禁在 local_shell 里执行 python/python3/pip；产出音频、视频或图片/动图/图表后，务必把输出文件以 ![简短说明](本地绝对路径) 嵌进回复让用户当场试听/播放/预览（无需再附多余本地下载链接）。需要生成原创插画、示意图或海报时直接调用 generate_image（自动复用已配置渠道 Key），生成后同样用 ![图注](本地绝对路径) 穿插展示；需要真实世界照片时优先调用 search_images。")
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
            sb.appendLine("当前为无限制执行模式，已放宽业务文件与隐私限制，但 PocketAgent 自身的安全设置/私有数据/界面仍严禁 AI 篡改，跳转外部应用仍须遵循用户在本对话的确认选择。")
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
