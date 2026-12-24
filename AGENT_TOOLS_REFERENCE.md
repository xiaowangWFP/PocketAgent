# PocketAgent 工具与自我操控接口参考文档

> **适用版本**：PocketAgent `0.1.0-mvp`（共注册 **12 个工具**：10 个常驻工具 + 2 个按需启用的 Phone Use 工具）  
> **项目说明**：[README.md](README.md)

---

## 1. 工具体系与安全分级模型

所有工具均实现统一接口 `AgentTool`（`app/src/main/java/com/pocketagent/tools/AgentTool.kt`），并由 `SafetyGuard` 在执行前按 `evaluateRiskLevel(args)` 动态判定风险等级：

| 风险等级 | 枚举值 | 行为说明 |
| :--- | :--- | :--- |
| **只读** | `READ_ONLY` | 静默自动执行，不弹窗打扰 |
| **轻量写操作** | `SAFE_WRITE` | 默认弹确认卡片；若用户在设置页开启「自动放行轻量写操作」，则直接执行 |
| **敏感/高风险** | `CONFIRM_REQUIRED` | **强制挂起协程并弹出人工确认卡片**（Phone Use 场景同时在悬浮条弹出拒绝/允许按钮），不受自动放行开关影响 |

### 不可妥协的代码层硬红线
1. **绝不物理盲删文件**：`file_organize` 的 `TRASH` 动作仅移动至应用内置回收站 `.trash/<batchId>/`，支持 7 天内一键撤销。
2. **绝不暴露 API Key**：`app_control` 永远不提供读取、打印或修改 API Key 的能力，且禁止通过工具删除模型配置。
3. **路径黑名单校验**：`PathSecurityValidator` 在 Kotlin 层拦截 `..` 穿越及 `/system`、`/data`、`Android/data`、`Android/obb`、隐藏系统目录。
4. **隐私目录防上传**：开启「隐私目录禁止上传云端 API」后，涉及隐私目录的工具调用在云端模型下会被拦截；若提示词命中隐私目录且存在就绪本地模型，则自动路由至本地执行。
5. **Phone Use 密码框硬拦截**：任何 `isPassword == true` 的控件均返回 `HARD_BLOCK`，禁止读取与输入。

---

## 2. 核心接口：`app_control`（Agent 自我操控接口）

`app_control` 让大模型通过原生 Kotlin API **1 步直达**查看和调整 PocketAgent 自身状态（包括搜索/下载/取消/删除端侧离线模型、拉取在线模型列表、改 Model ID、查下载进度等），**严禁走 `phone_action` 模拟点击 PocketAgent 自身界面**。该工具常驻注册，不受 Phone Use 开关影响。

### 2.1 `action` 全量参考表（共 24 个动作）

#### A. 状态与在线/激活模型管理

| `action` | 风险级别 | 必填/可选参数 | 作用与安全说明 |
| :--- | :--- | :--- | :--- |
| `get_status` | `READ_ONLY` | 无 | 读取自身完整状态：激活模型、配置列表、已安装 `.litertlm` 权重、**`downloadState` 下载进度**、端侧引擎状态、设置项开关、**`maxAgentSteps` 单轮最大思考步数**、**权限状态（文件/日历/悬浮窗）**、隐私目录、保护包名、OCR 索引条数、最近 5 个未撤销批次。**不含任何 API Key。** |
| `list_remote_models` | `READ_ONLY` | `target` (可选配置名/ID) | 调用 `GET /models`（0 Token）拉取目标或当前在线配置的可用 Model ID 列表（最多 60 个）。 |
| `switch_model` | `SAFE_WRITE` | `target` (必填) | 按配置 `id` / `name` / `modelId` 切换激活模型；若未命中配置但匹配已安装本地 `.litertlm` 文件名，会自动创建并激活端侧模型配置（下一轮生效）。 |
| `update_model_id` | `SAFE_WRITE` | `modelId` (必填), `target` (可选) | 更新指定（默认当前）配置的 Model ID 并设为激活（下一轮生效）。 |
| `test_model_connection` | `SAFE_WRITE` | `target` (可选) | 测试目标或当前模型配置的连通性与延迟。 |

#### B. 端侧离线模型市场与系统下载（`litert-lm` + Android `DownloadManager`）

| `action` | 风险级别 | 必填/可选参数 | 作用与安全说明 |
| :--- | :--- | :--- | :--- |
| `search_local_models` | `READ_ONLY` | `query` (可选), `source` (`modelscope`/`huggingface`, 默认 `modelscope`) | 按 `litert-lm` 标签实时检索魔搭（国内直连）或 HuggingFace 开源厂商模型（如 `Qwen`/`Gemma`/`MiniCPM`/`DeepSeek`）；结果为空或无关键词时附带已验证可用的 `curatedPresets`。 |
| `list_local_model_files` | `READ_ONLY` | `repoId` (必填), `source` (可选) | 拉取指定仓库下的 `.litertlm` / `.task` 文件列表，按 **`RECOMMENDED` → `CHIP_SPECIFIC` → `TOO_LARGE`** 排序并附带精确大小与下载直链。 |
| `download_local_model` | `SAFE_WRITE` | `repoId` 或 `url` (二选一必填), `fileName` (可选), `source` (可选) | 直接交给手机自带 **`DownloadManager`** 后台断点续传下载至 `Download/PocketAgentModels/`（通知栏可见进度）。仅传 `repoId` 省略 `fileName` 时自动挑选仓库内第一个 `RECOMMENDED` 通用推荐文件。 |
| `cancel_local_download` | `SAFE_WRITE` | 无 | 取消当前进行中的端侧模型系统下载任务。 |
| `delete_local_model` | `CONFIRM_REQUIRED` | `target` (必填文件名/关键词) | 释放（若已加载）并删除本地 `.litertlm` / `.task` 模型文件（强制人工确认）。 |
| `release_local_model` | `SAFE_WRITE` | 无 | 立即释放 LiteRT-LM 端侧引擎占用的 GPU/CPU 内存。 |

#### C. 索引与撤销

| `action` | 风险级别 | 必填/可选参数 | 作用与安全说明 |
| :--- | :--- | :--- | :--- |
| `trigger_ocr_scan` | `SAFE_WRITE` | 无 | 立即投递一次 `ScreenshotIndexWorker` 后台离线中文 OCR 增量索引（0 API Token）。 |
| `revert_file_batch` | `SAFE_WRITE` | `batchId` (可选) | 撤销指定批次的文件变更；留空时自动撤销**最新一个未还原批次**。 |
| `clear_ocr_cache` | `CONFIRM_REQUIRED` | 无 | 清空本地 `file_index_meta` 与 FTS 全文索引缓存。 |

#### D. 设置与安全护栏

| `action` | 风险级别 | 必填/可选参数 | 作用与安全说明 |
| :--- | :--- | :--- | :--- |
| `add_privacy_dir` | `SAFE_WRITE` | `path` (必填) | 将目录加入隐私保护列表（自动展开 `Documents`/`Download`/`截图` 等快捷别名）。 |
| `remove_privacy_dir` | `CONFIRM_REQUIRED` | `path` (必填) | 从隐私保护列表移除目录（降低安全保护，强制人工确认）。 |
| `add_protected_app` | `SAFE_WRITE` | `packageName` (必填) | 将应用加入 Phone Use 敏感保护名单（支持包名或中文别名如 `微信`/`支付宝`/`淘宝`/`抖音`/`美团`）。 |
| `remove_protected_app` | `CONFIRM_REQUIRED` | `packageName` (必填) | 从 Phone Use 保护名单移除应用（强制人工确认）。 |
| `set_background_ocr` | `SAFE_WRITE` | `enabled` (必填 bool) | 开关每 6 小时后台定时截图离线 OCR 索引（同步调度/取消 `WorkManager`）。 |
| `set_privacy_only_local` | **不对称分级** | `enabled` (必填 bool) | `true`（加强保护）为 `SAFE_WRITE`；`false`（允许隐私目录传云端）强制 `CONFIRM_REQUIRED`。 |
| `set_auto_approve_safe_write` | **不对称分级** | `enabled` (必填 bool) | `false`（恢复确认）为 `SAFE_WRITE`；`true`（自动放行写操作）强制 `CONFIRM_REQUIRED`。 |
| `set_phone_use` | `CONFIRM_REQUIRED` | `enabled` (必填 bool) | 开启或关闭 Phone Use 跨 App 操控（关闭后下一轮起不暴露 `phone_*` 工具，0 额外 Token）。 |
| `set_max_steps` | **不对称分级** | `maxSteps` (必填 int, ≥ 1) | 调整单轮最大思考步数（**不设硬上限**；`≤ 30` 为 `SAFE_WRITE`，`> 30` 强制 `CONFIRM_REQUIRED`）。 |
| `set_system_prompt` | `CONFIRM_REQUIRED` | `useDefault` (可选 bool) / `customPrompt` (可选 string) | 开关内置默认系统提示词或更新自定义词（至少传一项；`useDefault=false` 且 `customPrompt=""` 时彻底清空，下一轮 0 system Token）。 |

### 2.2 调用示例（JSON）

#### 查看自身状态
```json
{ "action": "get_status" }
```

返回结构示例：
```json
{
  "activeProfile": {
    "id": "preset_deepseek",
    "name": "DeepSeek (在线 API)",
    "type": "OPENAI_COMPATIBLE",
    "modelId": "deepseek-chat"
  },
  "profiles": [
    { "id": "preset_deepseek", "name": "DeepSeek (在线 API)", "type": "OPENAI_COMPATIBLE", "modelId": "deepseek-chat", "isActive": true }
  ],
  "installedLocalModels": [
    { "name": "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm", "sizeBytes": 343490560, "source": "系统下载" }
  ],
  "downloadState": { "state": "idle" },
  "localRuntimeState": "idle",
  "settings": {
    "useDefaultSystemPrompt": true,
    "customPromptChars": 0,
    "phoneUseEnabled": true,
    "accessibilityConnected": true,
    "canDrawOverlays": false,
    "hasAllFilesAccess": true,
    "hasCalendarAccess": true,
    "privacyDirsOnlyLocal": true,
    "privacyDirectories": [],
    "phoneUseBlockedPackages": [],
    "backgroundOcrIndexEnabled": true,
    "autoApproveSafeWrite": false,
    "maxAgentSteps": 10
  },
  "ocrIndexCount": 35,
  "recentUndoBatches": []
}
```

#### 搜索并交给系统下载端侧模型（1–2 步直达，不模拟点击 UI）
```json
{ "action": "search_local_models", "query": "Qwen", "source": "modelscope" }
```
```json
{ "action": "download_local_model", "repoId": "litert-community/Qwen3-0.6B", "source": "modelscope" }
```
*(省略 `fileName` 时自动挑选仓库内第一个 `RECOMMENDED` 通用推荐 `.litertlm` 文件并提交给系统 `DownloadManager`。)*

#### 切换到已安装的端侧小模型
```json
{ "action": "switch_model", "target": "Qwen3-0.6B" }
```

#### 把微信加入 Phone Use 敏感保护名单
```json
{ "action": "add_protected_app", "packageName": "微信" }
```

#### 清空内置默认系统提示词并改为极简指令
```json
{
  "action": "set_system_prompt",
  "useDefault": false,
  "customPrompt": "优先调用原生工具一步直达，回答尽量简短。"
}
```

#### 撤销最近一次文件整理
```json
{ "action": "revert_file_batch" }
```

---

## 3. 全量内置工具参考（共 12 个）

### 3.1 文件工具箱（常驻）

| 工具名 | 风险级别 | 核心参数 | 说明 |
| :--- | :--- | :--- | :--- |
| `list_directory` | `READ_ONLY` | `path`, `sortBy(time/name/size)`, `limit`, `offset` | 浏览公共目录（支持 `Download`/`Documents`/`WeiXin`/`截图` 快捷名） |
| `search_files` | `READ_ONLY` | `query`, `extensions[]`, `dateFrom`, `dateTo`, `searchOcr`, `limit` | 联合检索 Room FTS 全文索引（含 OCR 缓存）+ `MediaStore` + 常用目录 |
| `read_file_content` | `READ_ONLY` | `path`, `startOffset`, `maxChars` | 分页读取 TXT/MD/CSV/PDF（PDFBox）/DOCX/XLSX（原生 ZIP+SAX） |
| `ocr_image` | `READ_ONLY` | `paths[]`（最多 10 张） | 缓存命中 0ms → 内置 ML Kit 离线中文 OCR（0 Token）→ 可选 Vision API 兜底 |
| `file_organize` | `CONFIRM_REQUIRED` | `operations[]` (`id`, `action`: `RENAME/MOVE/TRASH/MKDIR`, `sourcePath`, `targetPath`) | 批量文件整理；弹出 Diff 勾选确认卡片，记录批次日志支持一键撤销 |
| `export_document` | `SAFE_WRITE` | `fileName`, `format(md/csv/txt)`, `content`, `targetDir` | 导出文档至 `Documents/PocketAgent/`，返回路径供 UI 提供「打开/分享」按钮 |

### 3.2 系统与自我工具（常驻）

| 工具名 | 风险级别 | 核心参数 | 说明 |
| :--- | :--- | :--- | :--- |
| `system_action` | 动态分级 | `action` (`open_file`/`open_url`/`open_settings`/`device_status`/`clipboard_read`/`clipboard_write`/`share_content`), `path`, `url`, `panel`, `text`, `packageName` | Android 原生 Intent/Manager 一步直达；`device_status` 内置返回 `currentTime` 精确时间（使 System Prompt 保持静态以最大化 KV-Cache 命中）；硬拦截 `file:`/`content:`/`javascript:`/`intent:` 危险链接 |
| `system_calendar_alarm` | `SAFE_WRITE` | `type(CALENDAR/ALARM)`, `title`, `startTimeIso`, `endTimeIso`, `remindMinutesBefore` | 写入系统日历（无权限时降级打开预填编辑页）或拉起闹钟设置 |
| `save_memory` | `SAFE_WRITE` | `action(SAVE/DELETE)`, `category(preference/folder_rule/fact)`, `content` | 读写用户长期偏好与归档习惯记忆（自动去重） |
| `app_control` | 动态分级 | 见第 2 节 | 查看与操控 PocketAgent 自身状态与设置（绝不暴露 API Key） |

### 3.3 Phone Use 跨 App 操控（仅在开启 Phone Use 时暴露）

| 工具名 | 风险级别 | 核心参数 | 说明 |
| :--- | :--- | :--- | :--- |
| `phone_get_screen` | `READ_ONLY` | `useVisionFallback`, `includeBounds`, `listInstalledApps` | 抓当前窗口极简 UI 节点树（默认不含坐标与容器类名）；Canvas/H5 且模型支持 Vision 时可截屏识别 |
| `phone_action` | 动态分级 | `action` (`click_node`/`tap`/`input_text`/`swipe`/`back`/`home`/`recents`/`launch_app`/`wait`), `nodeId`, `text`, `submit`, `x`, `y`, `direction`, `app`, `durationMs`, `returnScreen` | 操控屏幕控件（输入支持 `SET_TEXT` 失败剪贴板粘贴兜底与 `submit=true` 回车）；默认 `returnScreen=true` 动作后自动返回精简新界面 |

---

## 4. 工具路由优先级与省 Token 机制

1. **优先原生直达**：能用文件工具、`system_action`、`app_control`、`save_memory` 1 步完成的任务，绝不绕行 Phone Use 点屏幕。
2. **动作后自动附带界面**：`phone_action` 默认 `returnScreen=true`，省略每次操作后单独调用 `phone_get_screen` 的额外轮次。
3. **极简无坐标节点格式**：默认输出如 `[1] "蓝牙" (click)`、`[2] Switch "蓝牙开关" (off,click)`；仅需要坐标点击 `tap` 时才设 `includeBounds=true`。
4. **历史屏幕自动折叠（前缀缓存友好）**：`ContextTrimmer.foldHistoricalScreenSnapshots` 仅在当轮范围内将非最新的屏幕快照压成 1 行摘要（`[历史屏幕已折叠: <pkg>，共 N 个节点]`），永远不回改已落盘的历史轮次，且当两屏之间夹着大块非屏幕输出（`> 250` Tokens）时跳过折叠以避免破坏 KV-Cache。
5. **KV-Cache 前缀稳定性**：默认 System Prompt 已移除分钟级 `HH:mm`（仅保留日期）并将静态规则前置、动态状态后置，精确时间按需通过 `system_action(device_status)` 读取；助手回复按模型真实输出原文落盘（合并旁白仅用于 UI 展示），保证跨轮重放字节级一致。对话气泡底部自动展示实际 Token 消耗与缓存命中率。

---

## 5. 可复制的精简自定义 System Prompt 模板

前往 **设置 → 系统提示词（System Prompt）**，关闭「启用内置默认系统提示词」，粘贴以下精简模板即可替代默认词（约 95 Token）：

```text
你是 PocketAgent（Android 端侧助手）。
1. 查读改文件优先用 list_directory/search_files/read_file_content/ocr_image/file_organize，严禁编造路径。
2. 打开文件/链接/设置页、查电量蓝牙Wi-Fi、剪贴板与分享用 system_action 一步直达。
3. 所有自身操作（搜索/下载/取消/删除端侧模型、拉在线模型列表、切模型/改 Model ID、查下载进度、OCR 扫描、隐私目录/保护名单、撤销、改提示词）全部用 app_control，严禁模拟点击自家界面。
4. 仅当原生工具无法直达时才用 phone_action/phone_get_screen；phone_action 默认返回新界面，无需每步重抓屏幕。
5. 用简洁中文答复。
```

---

## 6. 开发者扩展新工具指南

1. 在 `app/src/main/java/com/pocketagent/tools/` 下新建类实现 `AgentTool`（声明 `name`、`description`、`parametersSchema`、`riskLevel`、`evaluateRiskLevel`、`execute`）。
2. 如需纯 JVM 单测，参照 `AppControlDelegate` / `MemoryStore` 将 Android 依赖抽为接口。
3. 在 `app/src/main/java/com/pocketagent/di/AppContainer.kt` 的 `toolRegistry` 注册实例。
4. 若属于需按开关隐藏的扩展工具，在 `AppContainer.kt` 的 `agentRuntime` `toolFilter` 中补充条件。
5. 在 `app/src/test/` 下补充对应 JVM 单元测试并运行 `.\gradlew.bat testDebugUnitTest`。
