# PocketAgent

纯端侧原生的轻量级 Android Personal Agent（包名 `com.pocketagent`）。不依赖 PC 或自有后端服务器，基于 Kotlin 2.2 + Jetpack Compose + Room/FTS + ML Kit 离线中文 OCR + LiteRT-LM，通过统一 `LlmProvider` 接口无缝切换在线商业 API、局域网/自建 Ollama/vLLM 以及端侧离线小模型。

## 核心特性
- **统一模型接入层 (`LlmProvider`)**
  - **OpenAI 兼容接口**：支持 SSE 流式增量、`tool_calls` 分片重组、`reasoning_content`、`<tool_call>` 降级解析、Vision 多模态识图，以及免费 `GET /models` 在线拉取模型列表。
  - **端侧离线模型（LiteRT-LM）**：支持按 `litert-lm` 标签实时检索魔搭 ModelScope（默认国内直连）与 HuggingFace 开源模型，调用 Android 系统 `DownloadManager` 后台断点续传，并自动扫描 `Download/` 与应用模型目录（零拷贝）；支持 `Backend.GPU → CPU` 自动回退与隐私目录自动本地路由。
- **24 个内置工具（常驻 22 + 按需 Phone Use 2）**
  - 文件与媒体工具箱：`list_directory`、`search_files`（Room FTS + `MediaStore` + 目录扫描）、`media_store`（毫秒级查最新照片/截图/视频/音频与存储容量）、`read_file_content`（TXT/MD/CSV/PDF/DOCX/XLSX/**PPTX/ZIP**）、`ocr_image`（本地缓存 + 内置 ML Kit 离线中文 OCR + 可选 Vision 兜底）、`file_organize`（批量 Diff 勾选确认 + `UNZIP` 安全解压 + 内置 `.trash/` 回收站 + 一键撤销）、`edit_text_file`（本地文本/Markdown 增量编辑，自动备份可撤销）、`export_document`（导出 + 系统打开/分享）、`transcribe_audio`（本地录音转写，复用 `/audio/transcriptions`）。
  - 系统底层直控、联网与自我管理：`device_control`（音量/静音/勿扰/媒体播放/手电筒/震动/亮度/息屏/半屏快捷面板/锁屏/截屏/定位/保活）、`app_manager`（独立应用列表/详情/秒开、拨号/短信/邮件/地图导航直达）、`local_shell`（内置 `/system/bin/sh` 命令行，受档位与隐私护盾管控）、`web_browser`（内置 `WebView` 微型浏览器，支持联网搜索、`DownloadManager` 下载、`screenshot_vision` 截屏看图/OCR 兜底、反爬验证接管）、`scheduled_task`（后台定时/周期任务 + 通知回报，4 档无限制下放开自动整理/编辑）、`system_calendar_alarm`（日历 CRUD + 静默闹钟 + **倒计时器**）、`search_contacts`（通讯录检索与**新建**）、`read_notifications`（可选端侧 48h 通知摘要，经隐私护盾过滤）、`calculate_data`（精确表达式/日期计算/CSV 分组统计）、`manage_plan`（实时任务进度清单卡片）、`save_memory`（按相关性召回 + 自动去重合并 + `SEARCH`）、`system_action`（原生 Intent/设备状态/剪贴板脱敏读写/分享/TTS 语音播报）、`app_control`（24 个原生直达动作，绝不暴露 API Key）。
  - 同一轮返回多个只读工具调用时，`AgentRuntime` 自动**并行执行**并保序汇总。
  - Phone Use（默认关闭，开启后按需暴露）：`phone_get_screen` 与 `phone_action`（无障碍极简语义节点树、嵌套控件保留、剪贴板输入兜底、`FLAG_SECURE` 提示、悬浮急停与审批条、硬拦截模拟点击自身界面）。
- **四档执行权限与软件级隐私护盾**
  - 输入栏内置 **`[ 🛡 自动 ]`** 快捷档位胶囊（切入 4 档需系统指纹/锁屏认证）：**1 档 · 仅聊天（只读）** / **2 档 · 沙箱执行（越界询问）** / **3 档 · 自动决定**（含外部网页/通知污染防注入升级确认）/ **4 档 · 无限制执行**。
  - **隐私护盾全档位默认开启**（屏蔽密码/验证码/金融账单/密钥 `.env`/证件号/隐私目录/定位）；在 4 档中，**仅当本轮用户提示词明确点名哪方面时精准解锁哪方面**，结束自动重新上锁。
- **KV-Cache 与可控体验**
  - 默认 System Prompt 静态规则前置、动态状态后置（仅保留日期，精确时间按需通过 `system_action(device_status)` 读取）；前缀安全的历史屏幕折叠与助手原文落盘，并在气泡下方实时展示 Token 用量与缓存命中率。
  - 支持完全自定义或彻底清空内置 System Prompt（留空时 0 system Token）。
  - 单轮最大思考步数由用户自由设定（默认建议 10 步，不设硬上限，保留相同调用连续 3 次自动熔断）。
  - 输入栏 **`+` 附件按钮** 支持 **相册选图 / 拍照识图 / 选择文件**（视觉模型直发多模态 `image_url`，纯文本模型自动走离线 ML Kit OCR 兜底）；旁侧一体化 **`[ 模型 · 推理等级 ⌄ ]`** 胶囊与实时 **`[ ◔ XX% ]`** 上下文窗口环，支持 5 档 **`推理等级`** 滑杆（`关` / `低` / `中` / `高` / `极高 xhigh`；遇不支持该参数的服务端自动无感回退重试）、手动一键 **`/compact` 上下文压缩**、用户自选 **自动压缩阈值**（`仅手动` / `60~90%` / 自定义 `40~95%`）及上下文窗口限制滑杆（`自动` / `4K~128K` / 自定义）；助手回复底部新增原生 **TTS 语音朗读** 按钮。
- **外接插件接口（Skills · MCP · HTTP）**
  - **Skills**：支持导入 `SKILL.md` / `.md`（含 YAML frontmatter）或扫描 `Documents/PocketAgent/skills/`，支持按需加载（`use_skill`）与常驻注入两种模式。
  - **MCP 服务**：支持远程 Streamable HTTP（`2025-03-26`）与 Legacy HTTP+SSE（`2024-11-05`），自动同步 `tools/list` 并在聊天中桥接为原生工具（`mcp__*`）。
  - **HTTP / Webhook 接口**：将任意 REST API 封装为 `ext__*` 工具，支持 `{{param}}` 模板替换与 `AndroidKeyStore` 密钥加密存储，且可配置独立风险等级（必确认 / 轻量写 / 只读）。
- **界面与安全**
  - 暖纸浅色 / 暖炭深色双主题（支持跟随系统），左侧抽屉导航（搜索历史会话、新对话、记忆与撤销、底部设置入口），去气泡 Markdown 流式渲染与语音输入。
  - 硬编码路径黑名单防穿越、`AndroidKeyStore` AES-256-GCM 加密存储 API Key、隐私目录禁止上传云端 API、密码框 `HARD_BLOCK`。

## 构建环境要求
- **JDK**：21（请配置 `JAVA_HOME` 指向 JDK 21）
- **Android SDK**：`compileSdk = 34`、`targetSdk = 34`、`minSdk = 26`、`abiFilters = arm64-v8a`（在本地 `local.properties` 配置 `sdk.dir`）
- **构建栈**：Gradle 8.9 / AGP 8.5.2 / Kotlin 2.2.21 / KSP 2.2.21-2.0.5 / Room 2.7.2 / LiteRT-LM 0.8.0

## 常用命令

```powershell
# 运行 JVM 单元测试（不消耗在线 API）
.\gradlew.bat testDebugUnitTest --no-daemon --console=plain

# 构建 Debug & Release APK（Release 开启 R8 与资源压缩）
.\gradlew.bat assembleDebug assembleRelease --no-daemon --console=plain

# 覆盖安装到已连接真机并启动
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb shell appops set com.pocketagent MANAGE_EXTERNAL_STORAGE allow
adb shell am start -n com.pocketagent/.MainActivity

# 查看崩溃日志
adb logcat -s AndroidRuntime:E PocketAgent:*
```

*(macOS / Linux 将 `.\gradlew.bat` 替换为 `./gradlew`。)*

## 连接模型服务
打开 **左侧抽屉底部 → 设置 → 模型 → 模型配置管理**：
1. **在线商业 API**（DeepSeek / OpenAI / OpenRouter / Gemini 兼容端点）：填写 `Base URL`、`API Key`，点击「拉取并选择模型」。
2. **局域网 Ollama / vLLM / 代理服务**：如 `http://<电脑局域网IP>:<端口>/v1`，填写对应 Key（本地无鉴权可留空）。
3. **USB 直连电脑本地服务**：在电脑执行 `adb reverse tcp:<端口> tcp:<端口>`，App 中 `Base URL` 填写 `http://127.0.0.1:<端口>/v1`。
4. **端侧离线模型**：在 **设置 → 模型 → 端侧离线小模型** 中按 `litert-lm` 标签搜索下载，或将 `.litertlm` 权重放入手机 `Download/` 目录后刷新识别。

## 参考文档
- [工具与自我操控接口参考（含 `app_control` 全量动作与精简 System Prompt 模板）](AGENT_TOOLS_REFERENCE.md)
