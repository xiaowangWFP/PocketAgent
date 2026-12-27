# PocketAgent

基于 Android 原生打造的个人 AI Agent，直接运行在手机端，无需依赖电脑或云端中转服务。支持在线 API、自建模型服务以及端侧离线本地模型，开箱即可调用手机上的文件、系统功能与外部插件。

## 模型支持

- **在线 API（OpenAI 兼容）**：支持 DeepSeek、OpenAI、OpenRouter、Gemini 等主流接口，支持在线拉取模型列表、思考强度调节与图片理解。
- **局域网 / 自建服务**：可直接连接 Ollama、vLLM 等兼容端点（支持局域网直连或 USB `adb reverse`）。
- **端侧离线模型**：内置 LiteRT-LM 运行时，支持在线搜索下载或直接读取手机 `Download/` 目录下的 `.litertlm` 权重，断网也能运行。

## 能做什么（工具调用）

- **文件与文档处理**：按关键词或类型检索手机文件，读取 TXT / Markdown / PDF / Word / Excel / PPT / ZIP；支持离线图片识字（OCR）、批量整理与文本编辑，改动前可预览确认并支持撤销。
- **设备与系统控制**：调节音量、亮度、手电筒、勿扰与媒体播放；设置闹钟、倒计时和日历日程；检索或新建联系人、快速启动应用，以及执行本地 Shell 命令。
- **联网与浏览器**：内置轻量浏览器，支持网页搜索、页面阅读、文件下载与截图识图。
- **手机界面操控（Phone Use，默认关闭）**：开启无障碍权限后可理解当前屏幕并自动点击、滑动、输入，跨应用完成任务，配合悬浮窗随时查看进度或一键急停。
- **全局悬浮窗**：支持在任意应用上层随时展开对话，可直接打字或语音发送指令并实时查看输出、审批操作或一键急停；支持贴边收纳、拖动左下角调整对话框大小与一键返回主应用，回到应用内时自动静默不打扰。
- **定时任务**：支持创建单次、每天、每周或按小时间隔的后台自动化任务，到点自动执行并将结果汇总为新会话与系统通知。
- **外接插件扩展**：支持导入 Markdown **Skills**、连接远程 **MCP** 服务，以及把任意 **HTTP / Webhook** 接口注册为可用工具。

## 安全与权限

- 提供四档执行权限（**仅聊天** / **沙箱** / **自动** / **无限制**），高风险操作默认需用户确认。
- 隐私护盾默认开启，保护密码、验证码与隐私目录等敏感信息；API Key 在本地加密存储。

## 快速开始

### 环境要求
- JDK 21
- Android SDK 34（`minSdk 26`，`arm64-v8a`）

### 构建与安装

```powershell
# 运行单元测试并构建 Debug APK
.\gradlew.bat testDebugUnitTest assembleDebug --console=plain

# 一键安装并启动到已连接的 Android 手机
powershell -ExecutionPolicy Bypass -File .\scripts\install-debug.ps1
```

*(macOS / Linux 可将 `.\gradlew.bat` 替换为 `./gradlew`，并用 `adb install -r` 安装 APK。)*

### 配置模型
打开应用 **左侧抽屉 → 设置 → 模型**，按需选择一种方式接入：
1. **在线 API**：填写 `Base URL` 与 `API Key`，拉取并选择模型即可使用。
2. **局域网 / 本机服务**：填写 `http://<电脑局域网IP>:<端口>/v1`；USB 直连可先执行 `adb reverse tcp:<端口> tcp:<端口>`，再填写 `http://127.0.0.1:<端口>/v1`。
3. **端侧离线模型**：在端侧模型页搜索下载，或将 `.litertlm` 文件放入手机 `Download/` 目录后刷新识别。

## 参考文档

- 如需查看完整工具列表与详细参数说明，请参阅 [AGENT_TOOLS_REFERENCE.md](AGENT_TOOLS_REFERENCE.md)。
