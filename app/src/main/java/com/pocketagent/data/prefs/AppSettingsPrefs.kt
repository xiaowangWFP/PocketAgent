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
    val themeMode: String = AppSettingsPrefs.THEME_SYSTEM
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
            themeMode = normalizeThemeMode(prefs[keyThemeMode])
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

    private fun normalizeThemeMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
        THEME_LIGHT -> THEME_LIGHT
        THEME_DARK -> THEME_DARK
        else -> THEME_SYSTEM
    }

    companion object {
        const val DEFAULT_MAX_AGENT_STEPS = 10
        const val MIN_MAX_AGENT_STEPS = 1
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val THEME_SYSTEM = "system"
    }
}
