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
)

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
}
