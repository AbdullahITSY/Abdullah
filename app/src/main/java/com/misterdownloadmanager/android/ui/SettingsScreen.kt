package com.misterdownloadmanager.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.Alarms
import com.misterdownloadmanager.android.BuildConfig
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.VdmSettings
import com.misterdownloadmanager.android.engine.YtDlpStatusState
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: VdmSettings,
    ytDlpState: YtDlpStatusState,
    onSetThemeMode: (String) -> Unit,
    onSetDefaultContainer: (ContainerFormat) -> Unit,
    onPickSaveFolder: () -> Unit,
    onResetSaveFolder: () -> Unit,
    onSetMaxConcurrent: (Int) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetUpdateChannel: (String) -> Unit,
    onInstallOrUpdateYtDlp: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenBrowserSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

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
                        text = "Settings",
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
                    SettingsSectionCard(title = "Look") {
                        val themes = listOf("system" to "System", "light" to "Light", "dark" to "Dark")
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
                                    Text(label)
                                }
                            }
                        }
                    }
                }

                // Downloads & Storage
                item {
                    SettingsSectionCard(title = "Downloads") {
                        Text(
                            text = "Default Container",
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
                                Text("Save Folder", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    text = settings.defaultSaveFolderLabel,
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
                                        Text("Reset")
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
                                    Text("Change")
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Concurrent Downloads", style = MaterialTheme.typography.labelLarge)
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

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Wi-Fi Only", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    text = "Wait for an unmetered / Wi-Fi connection before starting queued items.",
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

                // Built-in Browser & AdBlock
                item {
                    SettingsSectionCard(title = "Built-in Browser") {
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
                                Text("Open Browser")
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
                                Text("AdBlock & Search")
                            }
                        }
                    }
                }

                // Install / Update yt-dlp Service (Full Edition)
                item {
                    SettingsSectionCard(title = "Video Engine (yt-dlp & FFmpeg)") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.VideoLibrary,
                                contentDescription = "yt-dlp engine",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = ytDlpState.version?.let { "Installed: $it" } ?: "Not updated yet",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = ytDlpState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        val channels = listOf("stable" to "Stable", "nightly" to "Nightly")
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
                                Text("Updating yt-dlp...")
                            } else {
                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (ytDlpState.installed) "Update yt-dlp" else "Install yt-dlp")
                            }
                        }
                    }
                }

                // Alarms & About
                item {
                    SettingsSectionCard(title = "System & About") {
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
                                    contentDescription = "Exact alarm status",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = if (Alarms.exactAllowed(context)) "Exact alarms allowed" else "Exact alarms restricted",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (!Alarms.exactAllowed(context)) {
                                OutlinedButton(
                                    onClick = { Alarms.ask(context) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Grant")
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
                                contentDescription = "About VDM",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column {
                                Text(
                                    text = "VDM ${BuildConfig.VERSION_NAME}",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = "${BuildConfig.APPLICATION_ID} • Native Kotlin & FFmpeg engine",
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
