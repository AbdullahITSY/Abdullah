package com.misterdownloadmanager.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.vdmSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "vdm_settings")

data class VdmSettings(
    val themeMode: String = "system",
    val languageMode: String = "system",
    val storagePromptShown: Boolean = false,
    val searchEngine: String = "duckduckgo",
    val adBlockEnabled: Boolean = true,
    val defaultContainer: ContainerFormat = ContainerFormat.MP4,
    val maxConcurrentDownloads: Int = 3,
    val defaultSaveFolderUri: String? = null,
    val defaultSaveFolderLabel: String = "",
    val askBeforeDownload: Boolean = true,
    val wifiOnly: Boolean = false,
    val ytDlpInstalled: Boolean = false,
    val ytDlpVersion: String? = null,
    val ytDlpLastUpdatedMs: Long = 0L,
    val updateChannel: String = "stable",
    // ADM-style downloading settings
    val threadsPerDownload: Int = 8,
    val speedLimitKbps: Int = 0, // 0 = MAX / unlimited
    val minThreadSizeKb: Int = 512,
    val maxErrors: Int = 128,
    val pauseAfterErrorSec: Int = 5,
    val multiThreadingMode: String = "smart", // "smart" or "fixed"
    val preallocateFile: Boolean = false,
    val autoResumeAfterError: Boolean = true,
    val userAgentPreset: String = "android_chrome",
    val customUserAgent: String = "",
    val redactLogs: Boolean = true,
    val batteryBannerDismissed: Boolean = false,
    val burnedInSubtitleScaleEnabled: Boolean = true,
) {
    fun resolvedUserAgent(): String = when (userAgentPreset) {
        "desktop_chrome" -> HttpHeaderClient.UA_DESKTOP_CHROME
        "firefox" -> HttpHeaderClient.UA_FIREFOX
        "vlc" -> HttpHeaderClient.UA_VLC
        "custom" -> customUserAgent.trim().ifBlank { HttpHeaderClient.DEFAULT_USER_AGENT }
        else -> HttpHeaderClient.DEFAULT_USER_AGENT
    }
}

class SettingsStore(private val context: Context) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val LANGUAGE_MODE = stringPreferencesKey("language_mode")
        val STORAGE_PROMPT_SHOWN = booleanPreferencesKey("storage_prompt_shown")
        val SEARCH_ENGINE = stringPreferencesKey("search_engine")
        val AD_BLOCK_ENABLED = booleanPreferencesKey("ad_block_enabled")
        val DEFAULT_CONTAINER = stringPreferencesKey("default_container")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        val SAVE_FOLDER_URI = stringPreferencesKey("save_folder_uri")
        val SAVE_FOLDER_LABEL = stringPreferencesKey("save_folder_label")
        val ASK_BEFORE_DOWNLOAD = booleanPreferencesKey("ask_before_download")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val YTDLP_INSTALLED = booleanPreferencesKey("ytdlp_installed")
        val YTDLP_VERSION = stringPreferencesKey("ytdlp_version")
        val YTDLP_UPDATED_MS = longPreferencesKey("ytdlp_updated_ms")
        val UPDATE_CHANNEL = stringPreferencesKey("update_channel")

        val THREADS_PER_DOWNLOAD = intPreferencesKey("threads_per_download")
        val SPEED_LIMIT_KBPS = intPreferencesKey("speed_limit_kbps")
        val MIN_THREAD_SIZE_KB = intPreferencesKey("min_thread_size_kb")
        val MAX_ERRORS = intPreferencesKey("max_errors")
        val PAUSE_AFTER_ERROR_SEC = intPreferencesKey("pause_after_error_sec")
        val MULTI_THREADING_MODE = stringPreferencesKey("multi_threading_mode")
        val PREALLOCATE_FILE = booleanPreferencesKey("preallocate_file")
        val AUTO_RESUME_AFTER_ERROR = booleanPreferencesKey("auto_resume_after_error")
        val USER_AGENT_PRESET = stringPreferencesKey("user_agent_preset")
        val CUSTOM_USER_AGENT = stringPreferencesKey("custom_user_agent")
        val REDACT_LOGS = booleanPreferencesKey("redact_logs")
        val BATTERY_BANNER_DISMISSED = booleanPreferencesKey("battery_banner_dismissed")
        val BURNED_IN_SUB_SCALE = booleanPreferencesKey("burned_in_sub_scale")
    }

    val settingsFlow: Flow<VdmSettings> = context.vdmSettingsDataStore.data.map { prefs ->
        VdmSettings(
            themeMode = prefs[Keys.THEME_MODE] ?: "system",
            languageMode = prefs[Keys.LANGUAGE_MODE] ?: "system",
            storagePromptShown = prefs[Keys.STORAGE_PROMPT_SHOWN] ?: false,
            searchEngine = prefs[Keys.SEARCH_ENGINE] ?: "duckduckgo",
            adBlockEnabled = prefs[Keys.AD_BLOCK_ENABLED] ?: true,
            defaultContainer = runCatching {
                ContainerFormat.valueOf(prefs[Keys.DEFAULT_CONTAINER] ?: ContainerFormat.MP4.name)
            }.getOrDefault(ContainerFormat.MP4),
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT] ?: 3).coerceIn(1, 6),
            defaultSaveFolderUri = prefs[Keys.SAVE_FOLDER_URI],
            defaultSaveFolderLabel = prefs[Keys.SAVE_FOLDER_LABEL] ?: "",
            askBeforeDownload = prefs[Keys.ASK_BEFORE_DOWNLOAD] ?: true,
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            ytDlpInstalled = prefs[Keys.YTDLP_INSTALLED] ?: false,
            ytDlpVersion = prefs[Keys.YTDLP_VERSION],
            ytDlpLastUpdatedMs = prefs[Keys.YTDLP_UPDATED_MS] ?: 0L,
            updateChannel = prefs[Keys.UPDATE_CHANNEL] ?: "stable",
            threadsPerDownload = (prefs[Keys.THREADS_PER_DOWNLOAD] ?: 8).coerceIn(1, 16),
            speedLimitKbps = (prefs[Keys.SPEED_LIMIT_KBPS] ?: 0).coerceAtLeast(0),
            minThreadSizeKb = (prefs[Keys.MIN_THREAD_SIZE_KB] ?: 512).coerceIn(128, 8192),
            maxErrors = (prefs[Keys.MAX_ERRORS] ?: 128).coerceIn(1, 512),
            pauseAfterErrorSec = (prefs[Keys.PAUSE_AFTER_ERROR_SEC] ?: 5).coerceIn(1, 120),
            multiThreadingMode = prefs[Keys.MULTI_THREADING_MODE] ?: "smart",
            preallocateFile = prefs[Keys.PREALLOCATE_FILE] ?: false,
            autoResumeAfterError = prefs[Keys.AUTO_RESUME_AFTER_ERROR] ?: true,
            userAgentPreset = prefs[Keys.USER_AGENT_PRESET] ?: "android_chrome",
            customUserAgent = prefs[Keys.CUSTOM_USER_AGENT] ?: "",
            redactLogs = prefs[Keys.REDACT_LOGS] ?: true,
            batteryBannerDismissed = prefs[Keys.BATTERY_BANNER_DISMISSED] ?: false,
            burnedInSubtitleScaleEnabled = prefs[Keys.BURNED_IN_SUB_SCALE] ?: true,
        )
    }

    suspend fun snapshot(): VdmSettings = settingsFlow.first()

    suspend fun setThemeMode(mode: String) {
        context.vdmSettingsDataStore.edit { it[Keys.THEME_MODE] = mode }
    }

    suspend fun setLanguageMode(mode: String) {
        context.vdmSettingsDataStore.edit { it[Keys.LANGUAGE_MODE] = mode }
    }

    suspend fun setStoragePromptShown(shown: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.STORAGE_PROMPT_SHOWN] = shown }
    }

    suspend fun setSearchEngine(engine: String) {
        context.vdmSettingsDataStore.edit { it[Keys.SEARCH_ENGINE] = engine }
    }

    suspend fun setAdBlockEnabled(enabled: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.AD_BLOCK_ENABLED] = enabled }
    }

    suspend fun setDefaultContainer(format: ContainerFormat) {
        context.vdmSettingsDataStore.edit { it[Keys.DEFAULT_CONTAINER] = format.name }
    }

    suspend fun setMaxConcurrent(count: Int) {
        context.vdmSettingsDataStore.edit { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 6) }
    }

    suspend fun setSaveFolder(uri: String?, label: String) {
        context.vdmSettingsDataStore.edit {
            if (uri == null) {
                it.remove(Keys.SAVE_FOLDER_URI)
            } else {
                it[Keys.SAVE_FOLDER_URI] = uri
            }
            it[Keys.SAVE_FOLDER_LABEL] = label
        }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setAskBeforeDownload(enabled: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.ASK_BEFORE_DOWNLOAD] = enabled }
    }

    suspend fun setYtDlpState(installed: Boolean, version: String?, updatedMs: Long) {
        context.vdmSettingsDataStore.edit {
            it[Keys.YTDLP_INSTALLED] = installed
            if (version == null) it.remove(Keys.YTDLP_VERSION) else it[Keys.YTDLP_VERSION] = version
            it[Keys.YTDLP_UPDATED_MS] = updatedMs
        }
    }

    suspend fun setUpdateChannel(channel: String) {
        context.vdmSettingsDataStore.edit { it[Keys.UPDATE_CHANNEL] = channel }
    }

    suspend fun setThreadsPerDownload(threads: Int) {
        context.vdmSettingsDataStore.edit { it[Keys.THREADS_PER_DOWNLOAD] = threads.coerceIn(1, 16) }
    }

    suspend fun setSpeedLimitKbps(kbps: Int) {
        context.vdmSettingsDataStore.edit { it[Keys.SPEED_LIMIT_KBPS] = kbps.coerceAtLeast(0) }
    }

    suspend fun setMinThreadSizeKb(kb: Int) {
        context.vdmSettingsDataStore.edit { it[Keys.MIN_THREAD_SIZE_KB] = kb.coerceIn(128, 8192) }
    }

    suspend fun setMaxErrors(max: Int) {
        context.vdmSettingsDataStore.edit { it[Keys.MAX_ERRORS] = max.coerceIn(1, 512) }
    }

    suspend fun setPauseAfterErrorSec(sec: Int) {
        context.vdmSettingsDataStore.edit { it[Keys.PAUSE_AFTER_ERROR_SEC] = sec.coerceIn(1, 120) }
    }

    suspend fun setMultiThreadingMode(mode: String) {
        context.vdmSettingsDataStore.edit { it[Keys.MULTI_THREADING_MODE] = mode }
    }

    suspend fun setPreallocateFile(enabled: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.PREALLOCATE_FILE] = enabled }
    }

    suspend fun setAutoResumeAfterError(enabled: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.AUTO_RESUME_AFTER_ERROR] = enabled }
    }

    suspend fun setUserAgentPreset(preset: String) {
        context.vdmSettingsDataStore.edit { it[Keys.USER_AGENT_PRESET] = preset }
    }

    suspend fun setCustomUserAgent(ua: String) {
        context.vdmSettingsDataStore.edit { it[Keys.CUSTOM_USER_AGENT] = ua }
    }

    suspend fun setRedactLogs(enabled: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.REDACT_LOGS] = enabled }
    }

    suspend fun setBatteryBannerDismissed(dismissed: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.BATTERY_BANNER_DISMISSED] = dismissed }
    }

    suspend fun setBurnedInSubtitleScaleEnabled(enabled: Boolean) {
        context.vdmSettingsDataStore.edit { it[Keys.BURNED_IN_SUB_SCALE] = enabled }
    }
}
