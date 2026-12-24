package com.misterdownloadmanager.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.Alarms
import com.misterdownloadmanager.android.BatteryHelper
import com.misterdownloadmanager.android.BuildConfig
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.auth.AccountProvider
import com.misterdownloadmanager.android.auth.ConnectedAccountUiState
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.VdmSettings
import com.misterdownloadmanager.android.data.VdmStorage
import com.misterdownloadmanager.android.engine.VdmLogger
import com.misterdownloadmanager.android.engine.YtDlpStatusState
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: VdmSettings,
    ytDlpState: YtDlpStatusState,
    storageRefreshTick: Int,
    onSetThemeMode: (String) -> Unit,
    onSetLanguageMode: (String) -> Unit,
    onSetDefaultContainer: (ContainerFormat) -> Unit,
    onPickSaveFolder: () -> Unit,
    onResetSaveFolder: () -> Unit,
    onGrantStorageAccess: () -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onSetMaxConcurrent: (Int) -> Unit,
    onSetThreadsPerDownload: (Int) -> Unit,
    onSetSpeedLimitKbps: (Int) -> Unit,
    onSetMinThreadSizeKb: (Int) -> Unit,
    onSetMaxErrors: (Int) -> Unit,
    onSetPauseAfterErrorSec: (Int) -> Unit,
    onSetMultiThreadingMode: (String) -> Unit,
    onSetPreallocateFile: (Boolean) -> Unit,
    onSetAutoResumeAfterError: (Boolean) -> Unit,
    onSetUserAgentPreset: (String) -> Unit,
    onSetCustomUserAgent: (String) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetUpdateChannel: (String) -> Unit,
    onInstallOrUpdateYtDlp: () -> Unit,
    onOpenYouTubeSignIn: () -> Unit,
    onSyncBrowserCookies: () -> Unit,
    onImportCookies: () -> Unit,
    onClearCookies: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenBrowserSettings: () -> Unit,
    onSetRedactLogs: (Boolean) -> Unit,
    onViewLogs: () -> Unit,
    onClearLogs: (String) -> Unit,
    onShareLogs: () -> Unit,
    accountsState: List<ConnectedAccountUiState> = AccountProvider.entries.map {
        ConnectedAccountUiState(provider = it)
    },
    onSignInAccountBrowser: (AccountProvider) -> Unit = {},
    onConnectAccountOAuth: (AccountProvider) -> Unit = {},
    onDisconnectAccount: (AccountProvider) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val vdmColors = LocalVdmColors.current
    val hasAllStorage = remember(storageRefreshTick) { VdmStorage.hasStorageAccess(context) }
    val batteryUnrestricted = remember(storageRefreshTick) { BatteryHelper.isIgnoringOptimizations(context) }
    val exactAllowed = remember(storageRefreshTick) { Alarms.exactAllowed(context) }
    val clearedMsg = stringResource(R.string.logs_cleared)

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
        ) {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.nav_settings),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )

            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Appearance / Look
                item {
                    SettingsSectionCard(title = stringResource(R.string.settings_section_look)) {
                        val themes = listOf(
                            "system" to stringResource(R.string.theme_system),
                            "light" to stringResource(R.string.theme_light),
                            "dark" to stringResource(R.string.theme_dark),
                        )
                        SingleChoiceSegmentedButtonRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_theme_selector"),
                        ) {
                            themes.forEachIndexed { index, (value, label) ->
                                SegmentedButton(
                                    selected = settings.themeMode == value,
                                    onClick = { onSetThemeMode(value) },
                                    shape = SegmentedButtonDefaults.itemShape(index, themes.size),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("theme_$value"),
                                ) {
                                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                // Language Switcher (System / English / Arabic + RTL)
                item {
                    SettingsSectionCard(title = stringResource(R.string.settings_section_language)) {
                        val languages = listOf(
                            "system" to stringResource(R.string.lang_system),
                            "en" to stringResource(R.string.lang_en),
                            "ar" to stringResource(R.string.lang_ar),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Language,
                                contentDescription = stringResource(R.string.settings_section_language),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            SingleChoiceSegmentedButtonRow(
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_language_selector"),
                            ) {
                                languages.forEachIndexed { index, (value, label) ->
                                    SegmentedButton(
                                        selected = settings.languageMode == value,
                                        onClick = { onSetLanguageMode(value) },
                                        shape = SegmentedButtonDefaults.itemShape(index, languages.size),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("lang_$value"),
                                    ) {
                                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }

                // Connected Accounts (Google, Facebook, Instagram — strictly isolated)
                item {
                    SettingsSectionCard(title = stringResource(R.string.accounts_section_title)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            accountsState.forEachIndexed { idx, state ->
                                if (idx > 0) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                                ConnectedAccountProviderRow(
                                    state = state,
                                    onSignInViaBrowser = { onSignInAccountBrowser(state.provider) },
                                    onConnectOAuth = { onConnectAccountOAuth(state.provider) },
                                    onDisconnect = { onDisconnectAccount(state.provider) },
                                )
                            }
                        }
                    }
                }

                // Downloads & Storage
                item {
                    SettingsSectionCard(title = stringResource(R.string.settings_section_downloads)) {
                        Text(
                            text = stringResource(R.string.settings_default_container),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        SingleChoiceSegmentedButtonRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_container_selector"),
                        ) {
                            ContainerFormat.entries.forEachIndexed { index, format ->
                                SegmentedButton(
                                    selected = settings.defaultContainer == format,
                                    onClick = { onSetDefaultContainer(format) },
                                    shape = SegmentedButtonDefaults.itemShape(index, ContainerFormat.entries.size),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("default_container_${format.extension}"),
                                ) {
                                    Text(format.label)
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_save_folder),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = settings.defaultSaveFolderLabel.ifBlank {
                                        stringResource(R.string.settings_save_auto_organized)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (settings.defaultSaveFolderUri != null) {
                                    TextButton(
                                        onClick = onResetSaveFolder,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.btn_reset))
                                    }
                                }
                                OutlinedButton(
                                    onClick = onPickSaveFolder,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_pick_folder_button"),
                                ) {
                                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.btn_change))
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.SdStorage,
                                    contentDescription = stringResource(R.string.settings_storage_access),
                                    tint = if (hasAllStorage) vdmColors.success else vdmColors.warning,
                                )
                                Column {
                                    Text(
                                        text = stringResource(R.string.settings_storage_access),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    Text(
                                        text = stringResource(
                                            if (hasAllStorage) {
                                                R.string.storage_access_granted
                                            } else {
                                                R.string.storage_access_scoped
                                            },
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (hasAllStorage) vdmColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (!hasAllStorage) {
                                OutlinedButton(
                                    onClick = onGrantStorageAccess,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_grant_storage_button"),
                                ) {
                                    Text(stringResource(R.string.btn_grant))
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_wifi_only),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(R.string.settings_wifi_only_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.wifiOnly,
                                onCheckedChange = onSetWifiOnly,
                                modifier = Modifier.testTag("settings_wifi_only_switch"),
                            )
                        }
                    }
                }

                // ADM-Style Downloading Settings
                item {
                    SettingsSectionCard(title = stringResource(R.string.settings_section_adm)) {
                        // Simultaneous downloads
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_concurrent_downloads),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = "${settings.maxConcurrentDownloads}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = settings.maxConcurrentDownloads.toFloat(),
                                onValueChange = { onSetMaxConcurrent(it.roundToInt().coerceIn(1, 6)) },
                                valueRange = 1f..6f,
                                steps = 4,
                                modifier = Modifier.testTag("settings_concurrent_slider"),
                            )
                        }

                        // Threads per download (1-16)
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_threads_per_download),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = "${settings.threadsPerDownload}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = settings.threadsPerDownload.toFloat(),
                                onValueChange = { onSetThreadsPerDownload(it.roundToInt().coerceIn(1, 16)) },
                                valueRange = 1f..16f,
                                steps = 14,
                                modifier = Modifier.testTag("settings_threads_slider"),
                            )
                        }

                        // Multi-threading mode (Smart / Fixed)
                        Text(
                            text = stringResource(R.string.settings_multithread_mode),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        val modes = listOf(
                            "smart" to stringResource(R.string.mode_smart),
                            "fixed" to stringResource(R.string.mode_fixed),
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            modes.forEachIndexed { index, (value, label) ->
                                SegmentedButton(
                                    selected = settings.multiThreadingMode == value,
                                    onClick = { onSetMultiThreadingMode(value) },
                                    shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(label)
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Speed Limit (MAX / Custom presets)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_speed_limit),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = if (settings.speedLimitKbps <= 0) {
                                    stringResource(R.string.speed_unlimited)
                                } else {
                                    stringResource(R.string.speed_kbps_value, settings.speedLimitKbps)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        val speedOptions = listOf(0, 512, 1024, 2048, 5120, 10240)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            speedOptions.forEach { kbps ->
                                FilterChip(
                                    selected = settings.speedLimitKbps == kbps,
                                    onClick = { onSetSpeedLimitKbps(kbps) },
                                    label = {
                                        Text(
                                            if (kbps == 0) {
                                                stringResource(R.string.speed_unlimited)
                                            } else {
                                                stringResource(R.string.speed_kbps_value, kbps)
                                            },
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }

                        // Minimum Size of Thread
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_min_thread_size),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = stringResource(R.string.size_kb_value, settings.minThreadSizeKb),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        val threadSizeOptions = listOf(256, 512, 1024, 2048, 4096)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            threadSizeOptions.forEach { kb ->
                                FilterChip(
                                    selected = settings.minThreadSizeKb == kb,
                                    onClick = { onSetMinThreadSizeKb(kb) },
                                    label = { Text(stringResource(R.string.size_kb_value, kb)) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Maximum number of errors & Pause after error (sec)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_max_errors),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = "${settings.maxErrors}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(16, 32, 64, 128, 256).forEach { count ->
                                FilterChip(
                                    selected = settings.maxErrors == count,
                                    onClick = { onSetMaxErrors(count) },
                                    label = { Text("$count") },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }

                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_pause_after_error),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(R.string.sec_value, settings.pauseAfterErrorSec),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = settings.pauseAfterErrorSec.toFloat(),
                                onValueChange = { onSetPauseAfterErrorSec(it.roundToInt().coerceIn(1, 30)) },
                                valueRange = 1f..30f,
                                steps = 28,
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Create empty file (pre-allocation toggle)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_preallocate),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(R.string.settings_preallocate_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.preallocateFile,
                                onCheckedChange = onSetPreallocateFile,
                            )
                        }

                        // Auto-resume after error / break
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_auto_resume_error),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(R.string.settings_auto_resume_error_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.autoResumeAfterError,
                                onCheckedChange = onSetAutoResumeAfterError,
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // User-Agent preset / custom
                        Text(
                            text = stringResource(R.string.settings_user_agent),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        val uaPresets = listOf(
                            "android_chrome" to stringResource(R.string.ua_android_chrome),
                            "desktop_chrome" to stringResource(R.string.ua_desktop_chrome),
                            "firefox" to stringResource(R.string.ua_firefox),
                            "vlc" to stringResource(R.string.ua_vlc),
                            "custom" to stringResource(R.string.ua_custom),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            uaPresets.forEach { (key, label) ->
                                FilterChip(
                                    selected = settings.userAgentPreset == key,
                                    onClick = { onSetUserAgentPreset(key) },
                                    label = { Text(label) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        if (settings.userAgentPreset == "custom") {
                            var customUaInput by remember(settings.customUserAgent) {
                                mutableStateOf(settings.customUserAgent)
                            }
                            OutlinedTextField(
                                value = customUaInput,
                                onValueChange = {
                                    customUaInput = it
                                    onSetCustomUserAgent(it)
                                },
                                label = { Text(stringResource(R.string.ua_custom_hint)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Disable Battery Optimization row + banner when restricted
                        if (!batteryUnrestricted) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.BatteryAlert,
                                        contentDescription = stringResource(R.string.settings_battery_opt),
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.settings_battery_opt),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                        Text(
                                            text = stringResource(R.string.battery_opt_restricted),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                    }
                                    Button(
                                        onClick = onDisableBatteryOptimization,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("settings_battery_opt_button"),
                                    ) {
                                        Text(stringResource(R.string.btn_disable_battery_opt))
                                    }
                                }
                            }
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.BatteryChargingFull,
                                    contentDescription = stringResource(R.string.settings_battery_opt),
                                    tint = vdmColors.success,
                                )
                                Column {
                                    Text(
                                        text = stringResource(R.string.settings_battery_opt),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    Text(
                                        text = stringResource(R.string.battery_opt_unrestricted),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = vdmColors.success,
                                    )
                                }
                            }
                        }
                    }
                }

                // Error Log & Diagnostics
                item {
                    SettingsSectionCard(title = stringResource(R.string.settings_section_logs)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_redact_logs),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(R.string.settings_redact_logs_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.redactLogs,
                                onCheckedChange = onSetRedactLogs,
                                modifier = Modifier.testTag("settings_redact_logs_switch"),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onViewLogs,
                                modifier = Modifier
                                    .weight(1.2f)
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_view_logs_button"),
                            ) {
                                Icon(Icons.Outlined.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.btn_view_logs), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = {
                                    VdmLogger.clear(context)
                                    onClearLogs(clearedMsg)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.btn_clear_logs), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = onShareLogs,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.btn_export_log), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Last Crash Log Viewer (View, Copy, Clear — redacted snapshot)
                        var crashRefreshKey by remember { mutableStateOf(0) }
                        var showCrashDialog by remember { mutableStateOf(false) }
                        val lastCrashText by produceState(initialValue = "", crashRefreshKey) {
                            value = withContext(Dispatchers.IO) { VdmLogger.readLastCrash(context) }
                        }
                        val hasCrash = lastCrashText.isNotBlank()
                        @Suppress("DEPRECATION")
                        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                        val copiedMsg = stringResource(R.string.msg_crash_log_copied)
                        val clearedCrashMsg = stringResource(R.string.msg_crash_log_cleared)

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.settings_last_crash_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(
                                    if (hasCrash) R.string.settings_last_crash_available else R.string.settings_last_crash_empty,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hasCrash) vdmColors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        crashRefreshKey++
                                        showCrashDialog = true
                                    },
                                    enabled = hasCrash,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_view_crash_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_view_logs),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(lastCrashText))
                                        onClearLogs(copiedMsg)
                                    },
                                    enabled = hasCrash,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_copy_crash_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_copy_crash),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        VdmLogger.clearLastCrash(context)
                                        crashRefreshKey++
                                        onClearLogs(clearedCrashMsg)
                                    },
                                    enabled = hasCrash,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_clear_crash_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_clear_crash),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        if (showCrashDialog) {
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { showCrashDialog = false },
                                title = { Text(stringResource(R.string.settings_last_crash_title)) },
                                text = {
                                    val scrollState = rememberScrollState()
                                    androidx.compose.runtime.CompositionLocalProvider(
                                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
                                    ) {
                                        androidx.compose.foundation.text.selection.SelectionContainer {
                                            Text(
                                                text = lastCrashText.ifBlank { stringResource(R.string.settings_last_crash_empty) },
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                                ),
                                                modifier = Modifier
                                                    .heightIn(max = 360.dp)
                                                    .verticalScroll(scrollState),
                                            )
                                        }
                                    }
                                },
                                confirmButton = {
                                    TextButton(
                                        onClick = {
                                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(lastCrashText))
                                            onClearLogs(copiedMsg)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.btn_copy_crash))
                                    }
                                },
                                dismissButton = {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(
                                            onClick = {
                                                VdmLogger.clearLastCrash(context)
                                                crashRefreshKey++
                                                showCrashDialog = false
                                                onClearLogs(clearedCrashMsg)
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(stringResource(R.string.btn_clear_crash))
                                        }
                                        TextButton(
                                            onClick = { showCrashDialog = false },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(stringResource(R.string.btn_close))
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                // Built-in Browser & AdBlock
                item {
                    SettingsSectionCard(title = stringResource(R.string.settings_section_browser)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onOpenBrowser,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_open_browser_button"),
                            ) {
                                Icon(Icons.Outlined.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.btn_open_browser), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = onOpenBrowserSettings,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_browser_options_button"),
                            ) {
                                Icon(Icons.Outlined.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.btn_adblock_search), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }

                // Install / Update yt-dlp Service (Full Edition)
                item {
                    SettingsSectionCard(title = stringResource(R.string.settings_section_ytdlp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.VideoLibrary,
                                contentDescription = stringResource(R.string.settings_section_ytdlp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = ytDlpState.version?.let {
                                        stringResource(R.string.ytdlp_installed_version, it)
                                    } ?: stringResource(R.string.ytdlp_not_updated),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = ytDlpState.message.ifBlank {
                                        stringResource(R.string.ytdlp_not_updated)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        val channels = listOf(
                            "stable" to stringResource(R.string.ytdlp_channel_stable),
                            "nightly" to stringResource(R.string.ytdlp_channel_nightly),
                        )
                        SingleChoiceSegmentedButtonRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_ytdlp_channel"),
                        ) {
                            channels.forEachIndexed { index, (value, label) ->
                                SegmentedButton(
                                    selected = settings.updateChannel.equals(value, ignoreCase = true),
                                    onClick = { onSetUpdateChannel(value) },
                                    shape = SegmentedButtonDefaults.itemShape(index, channels.size),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(label)
                                }
                            }
                        }

                        Button(
                            onClick = onInstallOrUpdateYtDlp,
                            enabled = !ytDlpState.busy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("install_ytdlp_button"),
                        ) {
                            if (ytDlpState.busy) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.ytdlp_updating_progress))
                            } else {
                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(
                                        if (ytDlpState.installed) R.string.btn_update_ytdlp else R.string.btn_install_ytdlp,
                                    ),
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.ytdlp_cookies_title),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = stringResource(
                                    if (ytDlpState.hasCookies) R.string.ytdlp_cookies_active else R.string.ytdlp_cookies_none,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ytDlpState.hasCookies) vdmColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onOpenYouTubeSignIn,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_youtube_signin_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_youtube_signin_browser),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    onClick = onImportCookies,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_import_cookies_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_import_cookies_txt),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onSyncBrowserCookies,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_sync_cookies_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_sync_browser_cookies),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (ytDlpState.hasCookies) {
                                    TextButton(
                                        onClick = onClearCookies,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("settings_clear_cookies_button"),
                                    ) {
                                        Text(stringResource(R.string.btn_clear_cookies))
                                    }
                                }
                            }
                        }
                    }
                }

                // Alarms & About
                item {
                    SettingsSectionCard(title = stringResource(R.string.settings_section_system_about)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Alarm,
                                    contentDescription = stringResource(R.string.exact_alarms_allowed),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = stringResource(
                                        if (exactAllowed) R.string.exact_alarms_allowed else R.string.exact_alarms_restricted,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (!exactAllowed) {
                                OutlinedButton(
                                    onClick = { Alarms.ask(context) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.btn_grant))
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = stringResource(R.string.settings_section_system_about),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.about_version_line, BuildConfig.VERSION_NAME),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(R.string.about_subtitle, BuildConfig.APPLICATION_ID),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}
