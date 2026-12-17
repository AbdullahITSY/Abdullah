package com.misterdownloadmanager.android.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.R
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SpeedSelectorDialog(
    currentSpeed: Float,
    onSelectSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_speed_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                PlayerHelper.speedOptions.forEach { speed ->
                    val isSelected = kotlin.math.abs(currentSpeed - speed) < 0.02f
                    val label = if (speed == 1.0f) {
                        "1.0x (${stringResource(R.string.player_speed_normal)})"
                    } else {
                        String.format(Locale.US, "%.2gx", speed)
                    }
                    SelectableOptionRow(
                        label = label,
                        selected = isSelected,
                        onClick = {
                            onSelectSpeed(speed)
                            onDismiss()
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.btn_cancel))
            }
        },
    )
}

@Composable
fun AudioTrackDialog(
    tracks: List<SelectableTrackInfo>,
    onSelectTrack: (SelectableTrackInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_audio_tracks_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (tracks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.player_no_audio_tracks),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    tracks.forEach { track ->
                        SelectableOptionRow(
                            label = track.label,
                            selected = track.selected,
                            onClick = {
                                onSelectTrack(track)
                                onDismiss()
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.btn_cancel))
            }
        },
    )
}

@Composable
fun SubtitleTrackDialog(
    tracks: List<SelectableTrackInfo>,
    subtitlesDisabled: Boolean,
    externalSubtitleName: String?,
    subtitleOffsetMs: Long,
    onDisableSubtitles: () -> Unit,
    onSelectTrack: (SelectableTrackInfo) -> Unit,
    onLoadExternalSubtitle: () -> Unit,
    onOpenSubtitleSync: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_subtitles_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SelectableOptionRow(
                    label = stringResource(R.string.analyzer_subs_none),
                    selected = subtitlesDisabled || tracks.none { it.selected },
                    onClick = {
                        onDisableSubtitles()
                        onDismiss()
                    },
                )
                tracks.forEach { track ->
                    SelectableOptionRow(
                        label = track.label,
                        selected = !subtitlesDisabled && track.selected,
                        onClick = {
                            onSelectTrack(track)
                            onDismiss()
                        },
                    )
                }
                if (!externalSubtitleName.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.player_external_sub_loaded, externalSubtitleName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onLoadExternalSubtitle()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("player_dialog_load_subtitle"),
                ) {
                    Icon(Icons.Outlined.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.player_load_external_subtitle))
                }
                if (!externalSubtitleName.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onOpenSubtitleSync()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("player_dialog_sync_subtitle"),
                    ) {
                        Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "${stringResource(R.string.player_subtitle_sync)} (${PlayerHelper.formatSubtitleOffset(subtitleOffsetMs)})",
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.btn_cancel))
            }
        },
    )
}

@Composable
fun SubtitleSyncDialog(
    offsetMs: Long,
    hasExternalSubtitle: Boolean,
    onAdjustOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_subtitle_sync)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = PlayerHelper.formatSubtitleOffset(offsetMs),
                        style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedButton(
                        onClick = { onAdjustOffset(-500L) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("player_sub_sync_minus"),
                    ) {
                        Icon(Icons.Outlined.Remove, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("0.5s")
                    }
                    OutlinedButton(
                        onClick = onResetOffset,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("player_sub_sync_reset"),
                    ) {
                        Icon(
                            Icons.Outlined.RestartAlt,
                            contentDescription = stringResource(R.string.btn_reset),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    OutlinedButton(
                        onClick = { onAdjustOffset(500L) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("player_sub_sync_plus"),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("0.5s")
                    }
                }
                Text(
                    text = stringResource(
                        if (hasExternalSubtitle) {
                            R.string.player_subtitle_sync_hint_external
                        } else {
                            R.string.player_subtitle_sync_hint_missing
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.btn_save))
            }
        },
    )
}

@Composable
fun VolumeBoostDialog(
    boostPercent: Int,
    supported: Boolean,
    onBoostChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_volume_boost)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = "$boostPercent%",
                        style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = boostPercent.toFloat(),
                    onValueChange = { onBoostChange((it / 5f).roundToInt() * 5) },
                    valueRange = 100f..200f,
                    enabled = supported,
                    modifier = Modifier.testTag("player_volume_boost_slider"),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    listOf(100, 150, 200).forEach { preset ->
                        FilledTonalButton(
                            onClick = { onBoostChange(preset) },
                            enabled = supported,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Text("$preset%")
                        }
                    }
                }
                Text(
                    text = stringResource(
                        if (supported) R.string.player_volume_boost_desc else R.string.player_volume_boost_unsupported,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.btn_save))
            }
        },
    )
}

@Composable
fun SleepTimerDialog(
    selectedOption: SleepTimerOption,
    remainingMs: Long,
    onSelectOption: (SleepTimerOption) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_sleep_timer)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (selectedOption != SleepTimerOption.OFF && selectedOption != SleepTimerOption.END_OF_VIDEO && remainingMs > 0L) {
                    Text(
                        text = stringResource(
                            R.string.player_sleep_remaining,
                            PlayerHelper.formatTimestamp(remainingMs),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                SleepTimerOption.entries.forEach { option ->
                    SelectableOptionRow(
                        label = stringResource(option.labelRes),
                        selected = option == selectedOption,
                        onClick = {
                            onSelectOption(option)
                            onDismiss()
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.btn_cancel))
            }
        },
    )
}

@Composable
fun MediaInfoDialog(
    info: MediaInfoData,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_media_info)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InfoRow(stringResource(R.string.label_title), info.title)
                InfoRow(stringResource(R.string.player_info_container), info.containerLabel)
                InfoRow(stringResource(R.string.player_info_resolution), info.resolution)
                InfoRow(stringResource(R.string.player_info_video_codec), info.videoCodec)
                InfoRow(stringResource(R.string.player_info_audio_codec), info.audioCodec)
                InfoRow(stringResource(R.string.player_info_duration), info.durationText)
                InfoRow(stringResource(R.string.player_info_size), info.fileSize)
                InfoRow(stringResource(R.string.player_info_decoder), info.decoderMode)
                InfoRow(stringResource(R.string.details_save_path), info.filePath)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.btn_dismiss))
            }
        },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun SelectableOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
