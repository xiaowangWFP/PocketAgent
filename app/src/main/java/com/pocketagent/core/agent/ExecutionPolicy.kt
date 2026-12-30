package com.pocketagent.core.agent

import com.pocketagent.tools.AgentTool
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

enum class ExecutionMode(
    val key: String,
    val shortLabel: String,
    val fullLabel: String,
    val description: String
) {
    CHAT_READ_ONLY(
        key = "chat_read_only",
        shortLabel = "只读",
        fullLabel = "仅聊天（只读）",
        description = "可读文件，不执行操作"
    ),
    SANDBOX_ASK_OUTSIDE(
        key = "sandbox_ask",
        shortLabel = "沙箱",
        fullLabel = "沙箱执行",
        description = "沙箱内直行，外部需确认"
    ),
    AUTO_DECIDE(
        key = "auto_decide",
        shortLabel = "自动",
        fullLabel = "自动决定",
        description = "安全自动，高危确认"
    ),
    UNRESTRICTED(
        key = "unrestricted",
        shortLabel = "无限制",
        fullLabel = "无限制执行",
        description = "全权限直通，无安全围栏"
    );

    companion object {
        fun fromKey(raw: String?): ExecutionMode {
            val cleaned = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.key == cleaned } ?: AUTO_DECIDE
        }
    }
}

enum class PrivacyScope(val key: String, val label: String) {
    OTP_CODE("otp", "验证码/动态码"),
    PASSWORD_AUTH("password", "密码/口令/验证器"),
    SECRET_CREDENTIALS("secret", "密钥/Token/.env/私钥"),
    FINANCIAL_DATA("financial", "金融/账单/银行/余额"),
    IDENTITY_PERSONAL("identity", "身份证/证件号"),
    PRIVACY_DIRECTORY("privacy_dir", "隐私目录"),
    LOCATION_DATA("location", "精确位置/定位")
}

data class TurnPrivacyGrant(
    val mode: ExecutionMode = ExecutionMode.AUTO_DECIDE,
    val unlockedScopes: Set<PrivacyScope> = emptySet(),
    val taintedByUntrustedSource: Boolean = false
) {
    fun isScopeUnblocked(scope: PrivacyScope): Boolean =
        mode == ExecutionMode.UNRESTRICTED

    fun isPromptMentioned(scope: PrivacyScope): Boolean = scope in unlockedScopes
}

class PrivacyGrantContextElement(
    val grant: TurnPrivacyGrant
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PrivacyGrantContextElement>
}

suspend fun currentPrivacyGrant(): TurnPrivacyGrant =
    currentCoroutineContext()[PrivacyGrantContextElement]?.grant ?: TurnPrivacyGrant()

data class RedactionResult(
    val text: String,
    val redactedScopes: Set<PrivacyScope>
)

/**
 * Software-level privacy shield and 4-tier execution policy engine.
 * Pure JVM (no Android framework dependencies) so every rule is deterministically unit-testable.
 */
object PrivacyShield {

    private val globalUnlockKeywords = listOf(
        "解除全部隐私屏蔽",
        "解除所有隐私屏蔽",
        "允许访问全部隐私",
        "关闭本轮隐私屏蔽"
    )

    private val scopeKeywords: Map<PrivacyScope, List<String>> = mapOf(
        PrivacyScope.OTP_CODE to listOf(
            "验证码", "校验码", "动态码", "安全码", "取件码", "otp", "2fa", "verification code"
        ),
        PrivacyScope.PASSWORD_AUTH to listOf(
            "密码", "口令", "pin码", "验证器", "authenticator", "bitwarden",
            "1password", "keepass", "password", "passwd", "passcode"
        ),
        PrivacyScope.SECRET_CREDENTIALS to listOf(
            "密钥", "秘钥", "私钥", "公钥", "apikey", "api key", "api_key",
            "access_token", "token", "secret", ".env", "环境变量", "keystore",
            "助记词", "凭证", "id_rsa", ".pem", ".key"
        ),
        PrivacyScope.FINANCIAL_DATA to listOf(
            "余额", "账单", "银行", "银行卡", "卡号", "转账", "消费", "支付",
            "付款", "金额", "红包", "钱包", "支付宝", "微信支付", "账目", "花销"
        ),
        PrivacyScope.IDENTITY_PERSONAL to listOf(
            "身份证", "证件号", "护照", "社保号", "驾驶证"
        ),
        PrivacyScope.PRIVACY_DIRECTORY to listOf(
            "隐私目录", "隐私文件夹", "私密目录", "私密文件夹"
        ),
        PrivacyScope.LOCATION_DATA to listOf(
            "定位", "位置", "在哪", "经纬度", "坐标", "附近", "周边", "当前位置", "我在哪", "gps", "location"
        )
    )

    private val passwordOrAuthPackages: Set<String> = setOf(
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "keepass2android.keepass2android",
        "keepass2android.keepass2android_nonet",
        "com.kunzisoft.keepass.free",
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.authy.authy",
        "com.lastpass.lpandroid",
        "io.enpass.app",
        "proton.android.pass",
        "com.dashlane",
        "com.android.keychain",
        "com.miui.securitycore",
        "com.miui.passwordmanager",
        "com.vivo.passwordmanager",
        "com.iqoo.secure"
    )

    private val secretExactNames = setOf(
        ".env", "id_rsa", "id_ed25519", "id_dsa", "id_ecdsa", ".netrc", ".npmrc", ".pypirc"
    )

    private val secretExtensions = setOf(
        "pem", "key", "p12", "pfx", "jks", "keystore", "kdbx"
    )

    private val otpKeywordRegex = Regex(
        "(验证码|校验码|动态码|安全码|取件码|\\botp\\b|\\b2fa\\b|verification\\s+code)",
        RegexOption.IGNORE_CASE
    )
    private val otpDigitsRegex = Regex("(?<!\\d)(\\d{4,8})(?!\\d)")

    private val financialKeywordRegex = Regex(
        "(余额|账单|银行|交易|消费|支出|入账|扣款|付款|转账|支付|人民币|尾号\\d{4}|元|CNY|RMB|¥|\\$)",
        RegexOption.IGNORE_CASE
    )
    private val financialAmountRegex = Regex(
        "(¥|￥|RMB\\s*|CNY\\s*)\\d[\\d,]*(?:\\.\\d{1,2})?|\\d[\\d,]*(?:\\.\\d{1,2})?\\s*元",
        RegexOption.IGNORE_CASE
    )
    private val bankCardRegex = Regex("(?<!\\d)(?:\\d[ -]?){15,18}\\d(?!\\d)")

    private val pemBlockRegex = Regex(
        "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"
    )
    private val knownKeyPrefixRegex = Regex(
        "\\b(?:sk-[a-zA-Z0-9_-]{12,}|ghp_[a-zA-Z0-9]{20,}|gho_[a-zA-Z0-9]{20,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{20,}|xox[baprs]-[a-zA-Z0-9-]{12,})"
    )
    private val secretAssignmentRegex = Regex(
        "(?i)\\b(password|passwd|secret|api[_-]?key|access[_-]?token|auth[_-]?token|private[_-]?key)(\\s*[:=]\\s*)([\"']?)([^\\s\"',;\\n]{4,})(\\3)"
    )

    private val prcIdCardRegex = Regex("(?<!\\d)[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?!\\d)")

    private val chatReadOnlyTools = setOf(
        "list_directory",
        "search_files",
        "read_file_content",
        "ocr_image",
        "transcribe_audio",
        "calculate_data",
        "web_browser",
        "search_images",
        "run_ffmpeg",
        "android_intent",
        "content_provider",
        "device_control",
        "read_notifications",
        "save_memory",
        "use_skill"
    )

    private val webReadOnlyActions = setOf(
        "search", "open", "read_page", "scroll", "back", "forward", "reload",
        "screenshot_vision", "show", "hide", "status"
    )

    /**
     * Parses ONLY direct human user input to determine which privacy scopes are explicitly requested.
     * Tool outputs MUST NEVER be passed here.
     */
    fun parseUserPromptGrants(
        userInput: String,
        privacyDirectories: Set<String> = emptySet()
    ): Set<PrivacyScope> {
        val raw = userInput.trim()
        if (raw.isEmpty()) return emptySet()
        val lower = raw.lowercase()
        if (globalUnlockKeywords.any { lower.contains(it.lowercase()) }) {
            return PrivacyScope.entries.toSet()
        }
        val unlocked = linkedSetOf<PrivacyScope>()
        for ((scope, keywords) in scopeKeywords) {
            if (keywords.any { kw -> lower.contains(kw.lowercase()) }) {
                unlocked += scope
            }
        }
        if (PrivacyScope.PRIVACY_DIRECTORY !in unlocked && privacyDirectories.isNotEmpty()) {
            val normalizedPrompt = lower.replace('\\', '/')
            val matchedDir = privacyDirectories.any { dir ->
                val cleaned = dir.replace('\\', '/').trim().trimEnd('/').lowercase()
                if (cleaned.isEmpty()) return@any false
                val relativeSuffix = cleaned.removePrefix("/storage/emulated/0/").trimStart('/')
                val leaf = cleaned.substringAfterLast('/')
                normalizedPrompt.contains(cleaned) ||
                    (relativeSuffix.isNotEmpty() && normalizedPrompt.contains(relativeSuffix)) ||
                    (leaf.length >= 2 && normalizedPrompt.contains(leaf))
            }
            if (matchedDir) {
                unlocked += PrivacyScope.PRIVACY_DIRECTORY
            }
        }
        return unlocked
    }

    fun isSecretFilePath(rawPath: String): Boolean {
        val norm = rawPath.replace('\\', '/').trim().trimEnd('/')
        if (norm.isEmpty()) return false
        val name = norm.substringAfterLast('/').lowercase()
        if (name in secretExactNames || name.startsWith(".env.")) return true
        val ext = name.substringAfterLast('.', missingDelimiterValue = "")
        if (ext in secretExtensions) return true
        if (name.contains("credentials") && ext == "json") return true
        if (name.contains("secret") && ext in setOf("json", "yml", "yaml", "txt", "properties", "env", "conf")) {
            return true
        }
        return false
    }

    fun isPasswordOrAuthPackage(pkg: String): Boolean {
        val lower = pkg.trim().lowercase()
        if (lower.isEmpty()) return false
        return lower in passwordOrAuthPackages ||
            lower.contains("authenticator") ||
            lower.contains("keepass") ||
            lower.contains("bitwarden") ||
            lower.contains("1password") ||
            lower.contains("passwordmanager")
    }

    fun checkPathPrivacy(
        paths: List<String>,
        privacyDirectories: Set<String>,
        grant: TurnPrivacyGrant
    ): String? {
        if (paths.isEmpty()) return null
        val normalizedPrivacyDirs = privacyDirectories.mapNotNull { dir ->
            val cleaned = dir.trim()
            if (cleaned.isEmpty()) null
            else runCatching { normalizePath(File(cleaned).canonicalPath) }.getOrDefault(normalizePath(cleaned))
        }
        for (raw in paths) {
            if (isSecretFilePath(raw) && !grant.isScopeUnblocked(PrivacyScope.SECRET_CREDENTIALS)) {
                return "隐私护盾已屏蔽【${PrivacyScope.SECRET_CREDENTIALS.label}】文件（$raw）：" +
                    "如需访问，请切换到「4 档 · 无限制执行」并在提示词中明确点名「.env / 密钥 / 凭证」，或通过 + 附件主动提供。"
            }
            if (normalizedPrivacyDirs.isNotEmpty() && !grant.isScopeUnblocked(PrivacyScope.PRIVACY_DIRECTORY)) {
                val canonical = runCatching { normalizePath(File(raw).canonicalPath) }
                    .getOrDefault(normalizePath(raw))
                val hit = normalizedPrivacyDirs.firstOrNull { priv ->
                    canonical == priv || canonical.startsWith("$priv/")
                }
                if (hit != null) {
                    return "隐私护盾已屏蔽【${PrivacyScope.PRIVACY_DIRECTORY.label}】（$hit）：" +
                        "如需访问，请切换到「4 档 · 无限制执行」并在提示词中明确点名该隐私目录，或通过 + 附件主动提供。"
                }
            }
        }
        return null
    }

    fun redactSensitiveText(text: String, grant: TurnPrivacyGrant): RedactionResult {
        if (text.isEmpty()) return RedactionResult(text, emptySet())
        var out = text
        val redacted = linkedSetOf<PrivacyScope>()

        if (!grant.isScopeUnblocked(PrivacyScope.SECRET_CREDENTIALS)) {
            if (pemBlockRegex.containsMatchIn(out)) {
                out = pemBlockRegex.replace(out, "[隐私护盾已屏蔽私钥]")
                redacted += PrivacyScope.SECRET_CREDENTIALS
            }
            if (knownKeyPrefixRegex.containsMatchIn(out)) {
                out = knownKeyPrefixRegex.replace(out, "[隐私护盾已屏蔽密钥]")
                redacted += PrivacyScope.SECRET_CREDENTIALS
            }
            if (secretAssignmentRegex.containsMatchIn(out)) {
                out = secretAssignmentRegex.replace(out) { m ->
                    "${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}[已屏蔽]${m.groupValues[5]}"
                }
                redacted += PrivacyScope.SECRET_CREDENTIALS
            }
        }

        if (!grant.isScopeUnblocked(PrivacyScope.OTP_CODE) && otpKeywordRegex.containsMatchIn(out)) {
            if (otpDigitsRegex.containsMatchIn(out)) {
                out = otpDigitsRegex.replace(out, "[验证码已屏蔽]")
                redacted += PrivacyScope.OTP_CODE
            }
        }

        if (!grant.isScopeUnblocked(PrivacyScope.IDENTITY_PERSONAL)) {
            if (prcIdCardRegex.containsMatchIn(out)) {
                out = prcIdCardRegex.replace(out, "[身份证号已屏蔽]")
                redacted += PrivacyScope.IDENTITY_PERSONAL
            }
        }

        if (!grant.isScopeUnblocked(PrivacyScope.FINANCIAL_DATA)) {
            val bankCardCandidate = bankCardRegex.findAll(out).any { match ->
                val digits = match.value.filter { it.isDigit() }
                digits.length in 16..19
            }
            if (bankCardCandidate) {
                out = bankCardRegex.replace(out) { m ->
                    val digits = m.value.filter { it.isDigit() }
                    if (digits.length in 16..19) "[银行卡号已屏蔽]" else m.value
                }
                redacted += PrivacyScope.FINANCIAL_DATA
            }
            if (financialKeywordRegex.containsMatchIn(out) && financialAmountRegex.containsMatchIn(out)) {
                out = financialAmountRegex.replace(out, "[金额已屏蔽]")
                redacted += PrivacyScope.FINANCIAL_DATA
            }
        }

        return RedactionResult(out, redacted)
    }

    fun filterNotification(
        appLabel: String,
        title: String,
        text: String,
        grant: TurnPrivacyGrant
    ): String {
        val combined = "$title：$text".replace('\n', ' ').trim()
        if (!grant.isScopeUnblocked(PrivacyScope.OTP_CODE) &&
            otpKeywordRegex.containsMatchIn(combined) &&
            otpDigitsRegex.containsMatchIn(combined)
        ) {
            return "[隐私护盾已屏蔽：含验证码通知，可在 4 档提示词中提及「验证码」解锁]"
        }
        val hasFinancialDigits = financialAmountRegex.containsMatchIn(combined) ||
            Regex("\\d+(?:\\.\\d{1,2})?").containsMatchIn(combined)
        if (!grant.isScopeUnblocked(PrivacyScope.FINANCIAL_DATA) &&
            financialKeywordRegex.containsMatchIn(combined) &&
            hasFinancialDigits
        ) {
            return "[隐私护盾已屏蔽：含金融/账单通知，可在 4 档提示词中提及「账单/余额」解锁]"
        }
        return redactSensitiveText(combined, grant).text
    }

    fun isToolExposedInMode(
        tool: AgentTool,
        mode: ExecutionMode,
        phoneUseEnabled: Boolean
    ): Boolean {
        if (tool.name.startsWith("phone_") && !phoneUseEnabled) return false
        return when (mode) {
            ExecutionMode.CHAT_READ_ONLY -> {
                if (tool.name in chatReadOnlyTools) {
                    true
                } else if (tool.name.startsWith("mcp__") || tool.name.startsWith("ext__")) {
                    tool.riskLevel == RiskLevel.READ_ONLY
                } else {
                    false
                }
            }
            ExecutionMode.SANDBOX_ASK_OUTSIDE,
            ExecutionMode.AUTO_DECIDE,
            ExecutionMode.UNRESTRICTED -> true
        }
    }

    fun isToolActionAllowedInChatReadOnly(tool: AgentTool, args: JsonObject): Boolean {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (tool.name) {
            "list_directory", "search_files", "read_file_content", "ocr_image",
            "transcribe_audio", "calculate_data", "read_notifications", "use_skill",
            "search_images" -> true
            "run_ffmpeg" -> runCatching { tool.evaluateRiskLevel(args) == RiskLevel.READ_ONLY }.getOrDefault(false)
            "web_browser" -> action.isEmpty() || action in webReadOnlyActions
            "device_control" -> action == "get_status" || action == "get_location" || action == "clipboard_read"
            "android_intent" -> action == "list_apps" || action == "app_info"
            "content_provider" -> action in setOf("query", "media_recent", "contacts_search", "calendar_list")
            "save_memory" -> action == "search"
            else -> {
                if (tool.name.startsWith("mcp__") || tool.name.startsWith("ext__")) {
                    runCatching { tool.evaluateRiskLevel(args) == RiskLevel.READ_ONLY }.getOrDefault(false)
                } else {
                    false
                }
            }
        }
    }

    private val externalJumpIntentActions = setOf(
        "launch_app", "open_file", "open_url", "open_settings", "share_content",
        "dial_phone", "compose_sms", "compose_email", "navigate_map", "start_intent"
    )

    private val externalJumpPhoneActions = setOf("launch_app", "home", "recents")

    fun isExternalJumpAction(tool: AgentTool, args: JsonObject): Boolean {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (tool.name) {
            "android_intent" -> action in externalJumpIntentActions ||
                (action in setOf("set_alarm", "set_timer") && args["skipUi"]?.jsonPrimitive?.booleanOrNull == false)
            "phone_action" -> action in externalJumpPhoneActions
            else -> false
        }
    }

    fun isUntrustedSourceTool(toolName: String): Boolean =
        toolName == "web_browser" ||
            toolName == "search_images" ||
            toolName == "read_notifications" ||
            toolName.startsWith("mcp__") ||
            toolName.startsWith("ext__")

    fun isSensitiveMutationWhenTainted(tool: AgentTool, args: JsonObject): Boolean {
        val name = tool.name
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when {
            name == "file_organize" || name == "edit_text_file" ||
                name == "local_shell" || name == "run_python" || name == "phone_action" ||
                name == "generate_image" -> true
            name == "app_control" -> runCatching { tool.evaluateRiskLevel(args) != RiskLevel.READ_ONLY }.getOrDefault(true)
            name == "run_ffmpeg" -> runCatching { tool.evaluateRiskLevel(args) != RiskLevel.READ_ONLY }.getOrDefault(true)
            name == "android_intent" && action in setOf(
                "dial_phone", "compose_sms", "compose_email", "share_content", "open_url", "start_intent"
            ) -> true
            name == "content_provider" && action in setOf(
                "calendar_create", "calendar_update", "calendar_delete", "contacts_create"
            ) -> true
            name == "device_control" && action == "clipboard_write" -> true
            name.startsWith("mcp__") || name.startsWith("ext__") -> true
            else -> false
        }
    }

    fun isPathInsideSandbox(path: String, sandboxCanonical: String): Boolean {
        val normSandbox = runCatching { normalizePath(File(sandboxCanonical).canonicalPath) }
            .getOrDefault(normalizePath(sandboxCanonical))
        val normPath = runCatching { normalizePath(File(path).canonicalPath) }
            .getOrDefault(normalizePath(path))
        return normPath == normSandbox || normPath.startsWith("$normSandbox/")
    }

    fun normalizePath(path: String): String =
        path.replace('\\', '/').trimEnd('/').ifEmpty { "/" }
}
