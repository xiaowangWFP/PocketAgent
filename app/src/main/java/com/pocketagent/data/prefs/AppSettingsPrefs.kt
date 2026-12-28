package com.pocketagent.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pocketagent.core.agent.ExecutionMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocket_agent_settings"
)

data class AppSettingsSnapshot(
    val autoApproveSafeWrite: Boolean = false,
    val privacyDirsOnlyLocal: Boolean = true,
    val privacyDirectories: Set<String> = emptySet(),
    val backgroundOcrIndexEnabled: Boolean = true,
    val phoneUseEnabled: Boolean = false,
    val phoneUseBlockedPackages: Set<String> = emptySet(),
    val useDefaultSystemPrompt: Boolean = true,
    val customSystemPrompt: String = "",
    val maxAgentSteps: Int = AppSettingsPrefs.DEFAULT_MAX_AGENT_STEPS,
    val themeMode: String = AppSettingsPrefs.THEME_SYSTEM,
    val reasoningEffort: String = AppSettingsPrefs.REASONING_MEDIUM,
    val contextLimitTokens: Int = AppSettingsPrefs.CONTEXT_LIMIT_AUTO,
    val autoCompactThresholdPct: Int = AppSettingsPrefs.AUTO_COMPACT_MANUAL,
    val executionMode: String = ExecutionMode.AUTO_DECIDE.key,
    val persistentFloatingIcon: Boolean = false,
    val shizukuEnabled: Boolean = false
)

class AppSettingsPrefs(private val context: Context) {

    private val keyAutoApproveSafeWrite = booleanPreferencesKey("auto_approve_safe_write")
    private val keyPrivacyDirsOnlyLocal = booleanPreferencesKey("privacy_dirs_only_local")
    private val keyPrivacyDirectories = stringSetPreferencesKey("privacy_directories")
    private val keyBackgroundOcrIndexEnabled = booleanPreferencesKey("background_ocr_index_enabled")
    private val keyPhoneUseEnabled = booleanPreferencesKey("phone_use_enabled")
    private val keyPhoneUseBlockedPackages = stringSetPreferencesKey("phone_use_blocked_packages")
    private val keyUseDefaultSystemPrompt = booleanPreferencesKey("use_default_system_prompt")
    private val keyCustomSystemPrompt = stringPreferencesKey("custom_system_prompt")
    private val keyMaxAgentSteps = intPreferencesKey("max_agent_steps")
    private val keyThemeMode = stringPreferencesKey("theme_mode")
    private val keyReasoningEffort = stringPreferencesKey("reasoning_effort")
    private val keyContextLimitTokens = intPreferencesKey("context_limit_tokens")
    private val keyAutoCompactThresholdPct = intPreferencesKey("auto_compact_threshold_pct")
    private val keyExecutionMode = stringPreferencesKey("execution_mode")
    private val keyPersistentFloatingIcon = booleanPreferencesKey("persistent_floating_icon")
    private val keyShizukuEnabled = booleanPreferencesKey("shizuku_enabled")

    val settingsFlow: Flow<AppSettingsSnapshot> = context.appSettingsDataStore.data.map { prefs ->
        AppSettingsSnapshot(
            autoApproveSafeWrite = prefs[keyAutoApproveSafeWrite] ?: false,
            privacyDirsOnlyLocal = prefs[keyPrivacyDirsOnlyLocal] ?: true,
            privacyDirectories = prefs[keyPrivacyDirectories] ?: emptySet(),
            backgroundOcrIndexEnabled = prefs[keyBackgroundOcrIndexEnabled] ?: true,
            phoneUseEnabled = prefs[keyPhoneUseEnabled] ?: false,
            phoneUseBlockedPackages = prefs[keyPhoneUseBlockedPackages] ?: emptySet(),
            useDefaultSystemPrompt = prefs[keyUseDefaultSystemPrompt] ?: true,
            customSystemPrompt = prefs[keyCustomSystemPrompt] ?: "",
            maxAgentSteps = (prefs[keyMaxAgentSteps] ?: DEFAULT_MAX_AGENT_STEPS)
                .coerceAtLeast(MIN_MAX_AGENT_STEPS),
            themeMode = normalizeThemeMode(prefs[keyThemeMode]),
            reasoningEffort = normalizeReasoningEffort(prefs[keyReasoningEffort]),
            contextLimitTokens = normalizeContextLimit(prefs[keyContextLimitTokens] ?: CONTEXT_LIMIT_AUTO),
            autoCompactThresholdPct = normalizeAutoCompactThreshold(
                prefs[keyAutoCompactThresholdPct] ?: AUTO_COMPACT_MANUAL
            ),
            executionMode = ExecutionMode.fromKey(prefs[keyExecutionMode]).key,
            persistentFloatingIcon = prefs[keyPersistentFloatingIcon] ?: false,
            shizukuEnabled = prefs[keyShizukuEnabled] ?: false
        )
    }

    suspend fun snapshot(): AppSettingsSnapshot = settingsFlow.first()

    suspend fun setAutoApproveSafeWrite(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[keyAutoApproveSafeWrite] = enabled }
    }

    suspend fun setPrivacyDirsOnlyLocal(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[keyPrivacyDirsOnlyLocal] = enabled }
    }

    suspend fun setBackgroundOcrIndexEnabled(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[keyBackgroundOcrIndexEnabled] = enabled }
    }

    suspend fun setPhoneUseEnabled(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[keyPhoneUseEnabled] = enabled }
    }

    suspend fun addPrivacyDirectory(path: String) {
        val cleaned = path.trim().trimEnd('/')
        if (cleaned.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[keyPrivacyDirectories] ?: emptySet()
            prefs[keyPrivacyDirectories] = current + cleaned
        }
    }

    suspend fun removePrivacyDirectory(path: String) {
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[keyPrivacyDirectories] ?: emptySet()
            prefs[keyPrivacyDirectories] = current - path
        }
    }

    suspend fun addPhoneUseBlockedPackage(pkg: String) {
        val cleaned = pkg.trim()
        if (cleaned.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[keyPhoneUseBlockedPackages] ?: emptySet()
            prefs[keyPhoneUseBlockedPackages] = current + cleaned
        }
    }

    suspend fun removePhoneUseBlockedPackage(pkg: String) {
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[keyPhoneUseBlockedPackages] ?: emptySet()
            prefs[keyPhoneUseBlockedPackages] = current - pkg
        }
    }

    suspend fun setUseDefaultSystemPrompt(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[keyUseDefaultSystemPrompt] = enabled }
    }

    suspend fun setCustomSystemPrompt(prompt: String) {
        context.appSettingsDataStore.edit { it[keyCustomSystemPrompt] = prompt }
    }

    suspend fun updateSystemPromptConfig(useDefault: Boolean, customPrompt: String) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[keyUseDefaultSystemPrompt] = useDefault
            prefs[keyCustomSystemPrompt] = customPrompt
        }
    }

    suspend fun setMaxAgentSteps(steps: Int) {
        val safeSteps = steps.coerceAtLeast(MIN_MAX_AGENT_STEPS)
        context.appSettingsDataStore.edit { it[keyMaxAgentSteps] = safeSteps }
    }

    suspend fun setThemeMode(mode: String) {
        val normalized = normalizeThemeMode(mode)
        context.appSettingsDataStore.edit { it[keyThemeMode] = normalized }
    }

    suspend fun setReasoningEffort(effort: String) {
        val normalized = normalizeReasoningEffort(effort)
        context.appSettingsDataStore.edit { it[keyReasoningEffort] = normalized }
    }

    suspend fun setContextLimitTokens(tokens: Int) {
        val normalized = normalizeContextLimit(tokens)
        context.appSettingsDataStore.edit { it[keyContextLimitTokens] = normalized }
    }

    suspend fun setAutoCompactThresholdPct(pct: Int) {
        val normalized = normalizeAutoCompactThreshold(pct)
        context.appSettingsDataStore.edit { it[keyAutoCompactThresholdPct] = normalized }
    }

    suspend fun setExecutionMode(mode: ExecutionMode) {
        context.appSettingsDataStore.edit { it[keyExecutionMode] = mode.key }
    }

    suspend fun setExecutionMode(modeKey: String) {
        val mode = ExecutionMode.fromKey(modeKey)
        context.appSettingsDataStore.edit { it[keyExecutionMode] = mode.key }
    }

    suspend fun setPersistentFloatingIcon(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[keyPersistentFloatingIcon] = enabled }
    }

    suspend fun setShizukuEnabled(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[keyShizukuEnabled] = enabled }
    }

    private fun normalizeThemeMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
        THEME_LIGHT -> THEME_LIGHT
        THEME_DARK -> THEME_DARK
        else -> THEME_SYSTEM
    }

    private fun normalizeReasoningEffort(raw: String?): String = when (raw?.trim()?.lowercase()) {
        REASONING_NONE -> REASONING_NONE
        REASONING_LOW -> REASONING_LOW
        REASONING_MEDIUM -> REASONING_MEDIUM
        REASONING_HIGH -> REASONING_HIGH
        REASONING_XHIGH -> REASONING_XHIGH
        else -> REASONING_MEDIUM
    }

    private fun normalizeContextLimit(raw: Int): Int =
        if (raw <= 0) CONTEXT_LIMIT_AUTO else raw.coerceAtLeast(MIN_CONTEXT_LIMIT_TOKENS)

    private fun normalizeAutoCompactThreshold(raw: Int): Int =
        if (raw <= 0) AUTO_COMPACT_MANUAL else raw.coerceIn(MIN_AUTO_COMPACT_PCT, MAX_AUTO_COMPACT_PCT)

    companion object {
        const val DEFAULT_MAX_AGENT_STEPS = 10
        const val MIN_MAX_AGENT_STEPS = 1
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val THEME_SYSTEM = "system"
        const val REASONING_NONE = "none"
        const val REASONING_LOW = "low"
        const val REASONING_MEDIUM = "medium"
        const val REASONING_HIGH = "high"
        const val REASONING_XHIGH = "xhigh"
        const val CONTEXT_LIMIT_AUTO = 0
        const val MIN_CONTEXT_LIMIT_TOKENS = 1_000
        const val AUTO_COMPACT_MANUAL = 0
        const val MIN_AUTO_COMPACT_PCT = 40
        const val MAX_AUTO_COMPACT_PCT = 95
    }
}
