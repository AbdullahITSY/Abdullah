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
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.R
import java.util.Locale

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
    onDisableSubtitles: () -> Unit,
    onSelectTrack: (SelectableTrackInfo) -> Unit,
    onLoadExternalSubtitle: () -> Unit,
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
                        .heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Outlined.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.player_load_external_subtitle))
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
