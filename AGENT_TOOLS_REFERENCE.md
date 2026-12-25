# PocketAgent 工具与自我操控接口参考文档

> **适用版本**：PocketAgent `0.1.0-mvp`（共注册 **24 个工具**：22 个常驻工具 + 2 个按需启用的 Phone Use 工具）  
> **项目说明**：[README.md](README.md)

---

## 1. 四档执行权限与软件级隐私护盾

所有工具均实现统一接口 `AgentTool`（`app/src/main/java/com/pocketagent/tools/AgentTool.kt`），并由 `ExecutionPolicy.kt` + `SafetyGuard` 按当前执行档位与本轮隐私授权共同裁决：

| 档位 | `ExecutionMode` | 能力边界与确认策略 |
| :--- | :--- | :--- |
| **1 档 · 仅聊天（只读）** | `CHAT_READ_ONLY` | 可读取文件、搜资料、网页只读、查媒体库/日程/设备状态，**严禁一切写入、修改、系统控制、终端与跨 App 执行** |
| **2 档 · 沙箱执行（越界询问）** | `SANDBOX_ASK_OUTSIDE` | 专属沙箱（`Documents/PocketAgent/Sandbox`）内自由读写与运行终端；触碰沙箱外文件、系统设置或跨 App **一律弹窗确认** |
| **3 档 · 自动决定** | `AUTO_DECIDE` | 只读与可逆安全操作自动放行；高风险删除/覆盖、**外部网页/通知/插件污染后的敏感外发**与金钱操作自动弹窗确认 |
| **4 档 · 无限制执行** | `UNRESTRICTED` | 全机接口与后台自动化零弹窗直通（切入需指纹/锁屏认证）；**隐私项仍默认软件屏蔽，仅当本轮用户提示词点名哪方面时精准解锁哪方面，结束自动重新上锁** |

### 软件级「隐私护盾」（全档位默认开启 · 提示词按项定向解锁）
- **作用域**：`OTP_CODE`（验证码/动态码）、`PASSWORD_AUTH`（密码/口令/验证器）、`SECRET_CREDENTIALS`（密钥/Token/`.env`/私钥）、`FINANCIAL_DATA`（金融/账单/银行/余额）、`IDENTITY_PERSONAL`（身份证/证件号）、`PRIVACY_DIRECTORY`（用户隐私目录）、`LOCATION_DATA`（精确位置/定位）。
- **防注入铁律**：`PrivacyShield.parseUserPromptGrants` **仅扫描用户本人的直接输入**，绝不解析网页、通知或文件等工具返回值。
- **底层硬保护**：禁止 `phone_action` 模拟点击 PocketAgent 自身界面（强制引导用 `app_control`）；`local_shell` 与 `PathSecurityValidator` 硬拦截 `/system`、`/data/data`、`Android/data`、`shared_prefs`、`pocket_agent.db`、`.trash`（4 档开放用户隐藏目录如 `.obsidian` 写入）。
- **绝不物理盲删文件**：`file_organize` 的 `TRASH` 动作仅移动至应用内置回收站 `.trash/<batchId>/`，支持 7 天内一键撤销。
- **绝不暴露 API Key**：`app_control` 永远不提供读取、打印或修改 API Key 的能力，且禁止通过工具删除模型配置。

### 新增四大原生底层工具
| 工具名 | 核心动作 | 作用 |
| :--- | :--- | :--- |
| `device_control` | `get_status` / `set_volume` / `set_ringer_mode` / `set_dnd` / `media_control` / `set_torch` / `vibrate` / `set_brightness` / `set_screen_timeout` / `open_quick_panel` / `global_action` / `get_location` / `battery_optimization` | Android 硬件与系统一步直控 |
| `app_manager` | `list_apps` / `app_info` / `launch_app` / `dial_phone` / `compose_sms` / `compose_email` / `navigate_map` | 独立应用管理与通信/导航直达（不依赖 Phone Use） |
| `media_store` | `query_recent` / `storage_info` | 毫秒级查最新照片/截图/视频/录音与剩余空间 |
| `local_shell` | `command` / `workingDir` / `timeoutSec` | 内置 `/system/bin/sh`（Toybox）终端执行，受档位与隐私护盾双重管控 |

*(同时增强：`system_calendar_alarm` 支持静默闹钟 `EXTRA_SKIP_UI=true` 与 `type=TIMER` 倒计时器；`search_contacts` 新增 `action=create` 新建联系人。)*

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

## 3. 全量内置工具参考（共 20 个）

### 3.1 文件工具箱（常驻）

| 工具名 | 风险级别 | 核心参数 | 说明 |
| :--- | :--- | :--- | :--- |
| `list_directory` | `READ_ONLY` | `path`, `sortBy(time/name/size)`, `limit`, `offset` | 浏览公共目录（支持 `Download`/`Documents`/`WeiXin`/`截图` 快捷名） |
| `search_files` | `READ_ONLY` | `query`, `extensions[]`, `dateFrom`, `dateTo`, `searchOcr`, `limit` | 联合检索 Room FTS 全文索引（含 OCR 缓存）+ `MediaStore` + 常用目录 |
| `read_file_content` | `READ_ONLY` | `path`, `zipEntry`, `startOffset`, `maxChars` | 分页读取 TXT/MD/CSV/PDF/DOCX/XLSX/**PPTX/ZIP 列表或条目** |
| `ocr_image` | `READ_ONLY` | `paths[]`（最多 10 张） | 缓存命中 0ms → 内置 ML Kit 离线中文 OCR（0 Token）→ 可选 Vision API 兜底 |
| `file_organize` | `CONFIRM_REQUIRED` | `operations[]` (`id`, `action`: `RENAME/MOVE/TRASH/MKDIR/UNZIP`, `sourcePath`, `targetPath`) | 批量文件整理与安全解压 ZIP（防 Zip-Slip 与炸弹上限）；支持一键撤销 |
| `edit_text_file` | 动态分级（`append`/`prepend` 为 `SAFE_WRITE`，`replace`/`overwrite` 为 `CONFIRM_REQUIRED`） | `action`, `path`, `content`, `oldText`, `newText`, `replaceAll` | 编辑已有文本/Markdown 笔记，修改前自动备份进内置回收站支持一键撤销 |
| `transcribe_audio` | `READ_ONLY` | `path`, `model`, `language` | 复用 OpenAI 兼容 `/audio/transcriptions` 转写本地录音（≤25MB） |
| `export_document` | `SAFE_WRITE` | `fileName`, `format(md/csv/txt)`, `content`, `targetDir` | 导出文档至 `Documents/PocketAgent/`，返回路径供 UI 提供「打开/分享」按钮 |

### 3.2 系统与自我工具（常驻）

| 工具名 | 风险级别 | 核心参数 | 说明 |
| :--- | :--- | :--- | :--- |
| `web_browser` | 动态分级（`click`/`type`/`download` 为 `SAFE_WRITE`，其余 `READ_ONLY`） | `action` (`search`/`open`/`read_page`/`click`/`type`/`scroll`/`back`/`forward`/`reload`/`download`/`screenshot_vision`/`show`/`hide`/`status`), `query`, `engine`, `url`, `elementId`, `text`, `submit`, `direction`, `startOffset`, `maxChars`, `fileName`, `prompt` | **内置 `WebView` 微型浏览器**（JS 渲染、默认必应搜索、系统 `DownloadManager` 下载、网页截屏交 Vision 模型分析/OCR 兜底、可视化接管窗口） |
| `scheduled_task` | 动态分级（`list` 为 `READ_ONLY`，`delete` 为 `CONFIRM_REQUIRED`，其余 `SAFE_WRITE`） | `action` (`list`/`create`/`toggle`/`delete`/`run_now`), `id`, `name`, `prompt`, `scheduleKind` (`ONCE`/`DAILY`/`WEEKLY`/`INTERVAL_HOURS`), `delayMinutes`, `hour`, `minute`, `daysOfWeek[]`, `intervalHours`, `enabled` | **后台定时与周期自动化任务**（基于 `WorkManager`）；到点使用非交互工具在后台执行并写入新会话与系统通知 |
| `search_contacts` | `READ_ONLY` | `query`, `limit` | 只读检索手机通讯录联系人号码与邮箱 |
| `read_notifications` | `READ_ONLY` | `query`, `appFilter`, `hours`, `limit` | 读取本机 `NotificationInboxService` 端侧 48h 通知摘要 |
| `calculate_data` | `READ_ONLY` | `action` (`eval`/`date_math`/`csv_stats`), `expression`, `op`, `date`, `date2`, `amount`, `path`, `csvText`, `valueColumn`, `groupBy` | 精确数学表达式、ISO 日期计算与 CSV 求和/均值/分组统计 |
| `manage_plan` | `READ_ONLY` | `goal`, `steps[]` | 在对话流展示实时可视化多步任务进度清单 |
| `system_action` | 动态分级 | `action` (`open_file`/`open_url`/`open_settings`/`device_status`/`clipboard_read`/`clipboard_write`/`share_content`/`speak_text`/`stop_speaking`), `path`, `url`, `panel`, `text`, `packageName` | Android 原生 Intent/Manager/TTS 一步直达 |
| `system_calendar_alarm` | 动态分级（`list` 为 `READ_ONLY`，`delete` 为 `CONFIRM_REQUIRED`，其余 `SAFE_WRITE`） | `action` (`create`/`list`/`update`/`delete`), `type`, `eventId`, `title`, `startTimeIso`, `endTimeIso`, `location`, `description`, `remindMinutesBefore` | 查询/创建/修改/删除系统日历日程或拉起闹钟设置 |
| `save_memory` | 动态分级（`SEARCH` 为 `READ_ONLY`，其余 `SAFE_WRITE`） | `action(SAVE/SEARCH/DELETE)`, `category(preference/folder_rule/fact)`, `content` | 读写/按相关性检索个人记忆（自动合并相近重复项） |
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

## 6. 外接插件接口（Skills · MCP · HTTP）

入口：**左侧抽屉底部 → 设置 → 权限与工具 → 外接插件（Skill · MCP · HTTP）**。配置保存于 `filesDir/plugins/plugins_config.json`，鉴权 Token 经 `AndroidKeyStore`（`SecurePrefs`）加密存储，且**严禁覆盖/遮蔽任何内置工具名**。

| 插件类型 | 动态工具名 | 协议/格式 | 风险控制 |
| :--- | :--- | :--- | :--- |
| **Skill（按需）** | `use_skill`（仅在有启用按需 Skill 时暴露） | `SKILL.md` / `.md`（可选 YAML frontmatter：`name`、`description`、`activation: always`）；支持 SAF 导入或扫描 `Documents/PocketAgent/skills/` | `READ_ONLY`，系统提示词末尾仅放 1 行摘要 |
| **Skill（常驻）** | 无（注入提示词末尾） | 同上，`activation: always` | 保留静态前缀，不破坏 KV-Cache |
| **MCP 服务** | `mcp__<service>__<tool>`（最长 64 字符） | **Streamable HTTP (`2025-03-26`)** + 自动回退 **Legacy HTTP+SSE (`2024-11-05`)**，支持 `Mcp-Session-Id` 与鉴权 Header | 可按服务配置默认 `CONFIRM_REQUIRED` / `SAFE_WRITE` / `READ_ONLY` |
| **HTTP / Webhook** | `ext__<slug>` | `GET` / `POST` / `PUT` / `DELETE`；支持 `{{param}}` URL 模板替换、GET 查询参数与 JSON Body | 同上，报错自动脱敏鉴权密钥 |

### 输入栏快捷控制（模型 · 推理等级 · 上下文窗口环）
位于对话页输入栏 **`+`（添加附件）按钮右侧**，点击直接弹出锚定在输入栏上方的悬浮浮层（不再在顶栏重复放模型下拉）：
- **一体化 `[ 模型 · 推理等级 ⌄ ]` 胶囊**：浮层内含模型快速切换与刷新、5 档金属质感 **`推理等级`（`reasoning_effort`）** 拖动/点击滑杆（`关 none` / `低 low` / `中 medium` / `高 high` / `极高 xhigh`；已移除冗余「默认」档，服务端返回 HTTP 400/422 不支持该字段时自动无感去掉参数重试一次）。
- **实时 `[ ◔ XX% ]` 上下文窗口环胶囊**：显示当前上下文占用比例圆环与百分比/上限，点击直达上下文窗口与压缩面板：支持 **`立即压缩上下文（/compact）`**、用户自选 **`自动压缩阈值`**（`仅手动` / `60%` / `70%` / `80%` / `90%` / 自定义 `40~95%`）、7 档窗口滑杆（`自动（跟随模型）` / `4K~128K` 或自定义 `≥ 2000` Tokens）及最新缓存命中率。
- **`+` 附件菜单**：支持 **相册选图**、**拍照识图**（视觉模型直发 `image_url`，纯文本模型自动走端侧离线 ML Kit OCR 兜底）与 **选择文件**。

---

## 7. 开发者扩展新工具指南

1. 在 `app/src/main/java/com/pocketagent/tools/` 下新建类实现 `AgentTool`（声明 `name`、`description`、`parametersSchema`、`riskLevel`、`evaluateRiskLevel`、`execute`）。
2. 如需纯 JVM 单测，参照 `AppControlDelegate` / `MemoryStore` 将 Android 依赖抽为接口。
3. 在 `app/src/main/java/com/pocketagent/di/AppContainer.kt` 的 `toolRegistry` 注册实例。
4. 若属于需按开关隐藏的扩展工具，在 `AppContainer.kt` 的 `agentRuntime` `toolFilter` 中补充条件。
5. 在 `app/src/test/` 下补充对应 JVM 单元测试并运行 `.\gradlew.bat testDebugUnitTest`。
