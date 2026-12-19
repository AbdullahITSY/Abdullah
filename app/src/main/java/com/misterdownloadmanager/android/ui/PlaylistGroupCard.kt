package com.misterdownloadmanager.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.hasSubtitlesAttached
import com.misterdownloadmanager.android.data.isApkFile
import com.misterdownloadmanager.android.data.isAudioFile
import com.misterdownloadmanager.android.data.isPlayableVideo
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors
import java.util.Locale

sealed interface DownloadListEntry {
    val stableKey: String
    val contentType: String

    data class Single(val item: DownloadEntity) : DownloadListEntry {
        override val stableKey: String = "single_${item.id}"
        override val contentType: String = "single_${item.status.name.lowercase()}"
    }

    data class PlaylistGroup(
        val playlistId: String,
        val title: String,
        val items: List<DownloadEntity>,
    ) : DownloadListEntry {
        override val stableKey: String = "playlist_$playlistId"
        override val contentType: String = "playlist_group"
    }
}

fun matchesDownloadFilter(item: DownloadEntity, filter: DownloadFilter): Boolean = when (filter) {
    DownloadFilter.ALL -> true
    DownloadFilter.VIDEO -> item.isPlayableVideo()
    DownloadFilter.APK -> item.isApkFile()
    DownloadFilter.AUDIO -> item.isAudioFile()
    DownloadFilter.PLAYLISTS -> !item.playlistId.isNullOrBlank()
    DownloadFilter.FAILED -> item.status == DownloadStatus.FAILED
}

fun buildDownloadListEntries(items: List<DownloadEntity>): List<DownloadListEntry> {
    val result = mutableListOf<DownloadListEntry>()
    val seenPlaylists = mutableSetOf<String>()
    val playlistBuckets = items
        .filter { !it.playlistId.isNullOrBlank() }
        .groupBy { it.playlistId!! }

    for (item in items) {
        val pid = item.playlistId
        if (pid.isNullOrBlank()) {
            result.add(DownloadListEntry.Single(item))
        } else if (seenPlaylists.add(pid)) {
            val ordered = playlistBuckets[pid].orEmpty().sortedWith(
                compareBy<DownloadEntity> { it.playlistIndex }.thenBy { it.createdAtMs },
            )
            val title = ordered.firstOrNull()?.displayTitle
                ?.substringBefore(" - ")
                ?.takeIf { it.isNotBlank() }
                ?: ordered.firstOrNull()?.fileName
                ?: "Playlist"
            result.add(DownloadListEntry.PlaylistGroup(pid, title, ordered))
        }
    }
    return result
}

@Composable
fun CollapsiblePlaylistCard(
    group: DownloadListEntry.PlaylistGroup,
    onPausePlaylist: (String) -> Unit,
    onResumePlaylist: (String) -> Unit,
    onRetryFailed: (String) -> Unit,
    onSelectItem: (DownloadEntity) -> Unit,
    onRetryItem: (DownloadEntity) -> Unit,
    onOpenItem: (DownloadEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(group.playlistId) { mutableStateOf(false) }
    val vdmColors = LocalVdmColors.current

    val total = group.items.size
    val completed = group.items.count { it.status == DownloadStatus.COMPLETED }
    val failed = group.items.count { it.status == DownloadStatus.FAILED }
    val hasActive = group.items.any { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.MUXING }
    val overallPct = if (total == 0) 0f else {
        val sum = group.items.sumOf { it ->
            when {
                it.status == DownloadStatus.COMPLETED -> 100.0
                it.totalBytes > 0L -> ((it.bytesDownloaded.toDouble() / it.totalBytes.toDouble()) * 100.0).coerceIn(0.0, 100.0)
                else -> 0.0
            }
        }
        (sum / total).toFloat().coerceIn(0f, 100f)
    }

    VdmGlowingBorderCardContainer(
        progressPercent = overallPct,
        isActive = hasActive,
        cornerRadius = 16.dp,
        outerPadding = 10.dp,
        modifier = modifier.testTag("playlist_card_${group.playlistId}"),
    ) {
        Card(
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PlaylistPlay,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .padding(8.dp)
                                .size(22.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = group.title,
                            style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Content),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.playlist_progress_summary, completed, total),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (failed > 0) {
                                Text(
                                    text = stringResource(R.string.playlist_failed_count, failed),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasActive) {
                        IconButton(
                            onClick = { onPausePlaylist(group.playlistId) },
                            modifier = Modifier.testTag("playlist_pause_${group.playlistId}"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Pause,
                                contentDescription = stringResource(R.string.btn_pause),
                            )
                        }
                    } else if (completed < total) {
                        IconButton(
                            onClick = { onResumePlaylist(group.playlistId) },
                            modifier = Modifier.testTag("playlist_resume_${group.playlistId}"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PlayArrow,
                                contentDescription = stringResource(R.string.btn_resume),
                                tint = vdmColors.go,
                            )
                        }
                    }
                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.testTag("playlist_toggle_${group.playlistId}"),
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = stringResource(R.string.cd_playlist_toggle),
                        )
                    }
                }
            }

            VdmCardProgressBar(
                progressPercent = overallPct,
                isActive = hasActive,
                modifier = Modifier.fillMaxWidth(),
            )

            if (failed > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = { onRetryFailed(group.playlistId) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("playlist_retry_failed_${group.playlistId}"),
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.playlist_retry_failed))
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    group.items.forEachIndexed { idx, child ->
                        val ord = String.format(Locale.US, "%03d", if (child.playlistIndex > 0) child.playlistIndex else idx + 1)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectItem(child) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = ord,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Text(
                                    text = child.fileName,
                                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (child.hasSubtitlesAttached()) {
                                    Surface(
                                        shape = MaterialTheme.shapes.extraSmall,
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.playlist_subtitles_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                            }
                            when (child.status) {
                                DownloadStatus.FAILED -> IconButton(
                                    onClick = { onRetryItem(child) },
                                    modifier = Modifier.testTag("playlist_item_retry_${child.id}"),
                                ) {
                                    Icon(
                                        Icons.Outlined.Refresh,
                                        contentDescription = stringResource(R.string.cd_retry_download),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                                DownloadStatus.COMPLETED -> IconButton(
                                    onClick = { onOpenItem(child) },
                                    modifier = Modifier.testTag("playlist_item_open_${child.id}"),
                                ) {
                                    Icon(
                                        Icons.Outlined.PlayArrow,
                                        contentDescription = stringResource(R.string.cd_open_file),
                                        tint = vdmColors.success,
                                    )
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
