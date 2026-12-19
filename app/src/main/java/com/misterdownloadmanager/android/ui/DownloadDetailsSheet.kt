package com.misterdownloadmanager.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.HeaderJsonCodec
import com.misterdownloadmanager.android.data.MediaConvertFormat
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.data.hasPlayableLocalSource
import com.misterdownloadmanager.android.data.isPlayableVideo
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadDetailsSheet(
    item: DownloadEntity,
    configuredThreads: Int,
    onCopyUrlNotice: () -> Unit,
    onCopyErrorNotice: () -> Unit = {},
    onPlayOrPartial: () -> Unit,
    onStreamToLaptop: () -> Unit,
    onOpenExternal: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetryConversion: () -> Unit = {},
    onConvertFormat: (MediaConvertFormat) -> Unit = {},
    onToggleTorrentSequential: (Boolean) -> Unit = {},
    onRefreshLink: (newUrl: String, referer: String?) -> Unit,
    onOpenFolder: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val vdmColors = LocalVdmColors.current

    val headers = remember(item.headersJson) { HeaderJsonCodec.decode(item.headersJson) }
    var showRefreshDialog by remember(item.id) { mutableStateOf(false) }
    var showConvertDialog by remember(item.id) { mutableStateOf(false) }

    val canRetryConversion = remember(item.id, item.status, item.partialFilePath, item.segmentsDone, item.segmentsTotal) {
        val partialPath = item.partialFilePath
        item.status == DownloadStatus.FAILED &&
            item.streamKind == StreamKind.HLS_M3U8 &&
            !partialPath.isNullOrBlank() &&
            item.segmentsTotal > 0 &&
            item.segmentsDone >= item.segmentsTotal &&
            runCatching { File(partialPath).let { it.exists() && it.length() > 0L } }.getOrDefault(false)
    }

    val progressFraction: Float? = when {
        item.status == DownloadStatus.COMPLETED -> 1f
        item.streamKind == StreamKind.HLS_M3U8 && item.segmentsTotal > 0 ->
            (item.segmentsDone.toFloat() / item.segmentsTotal.toFloat()).coerceIn(0f, 1f)
        item.totalBytes > 0L ->
            (item.bytesDownloaded.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
        else -> null
    }

    val isVideo = remember(item.id, item.fileName, item.mimeType, item.streamKind, item.ytDlpAudioOnlyExt) {
        item.isPlayableVideo()
    }
    val canPlayNow = remember(item.id, item.status, item.bytesDownloaded, item.segmentsDone, item.partialFilePath, item.outputUri) {
        item.hasPlayableLocalSource()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.testTag("download_details_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.details_sheet_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )

            Text(
                text = item.fileName,
                style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                fontWeight = FontWeight.Bold,
            )

            val detailsPct = ((progressFraction ?: 0f) * 100f).coerceIn(0f, 100f)
            if (item.status == DownloadStatus.RUNNING || item.status == DownloadStatus.MUXING) {
                VdmAnimatedProgressBar(
                    progressPercent = detailsPct,
                    isActive = true,
                    modifier = Modifier.height(44.dp),
                )
            } else {
                VdmStaticProgressBar(
                    progressPercent = if (item.status == DownloadStatus.COMPLETED) 100f else detailsPct,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Telemetry grid
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val isEstimatedHls = item.streamKind == StreamKind.HLS_M3U8 && item.status != DownloadStatus.COMPLETED
                    val sizeText = buildString {
                        append(HttpHeaderClient.formatBytes(item.bytesDownloaded))
                        if (item.totalBytes > 0L) {
                            append(" / ")
                            if (isEstimatedHls) append("~")
                            append(HttpHeaderClient.formatBytes(item.totalBytes))
                        }
                        if (progressFraction != null) {
                            append(" (${(progressFraction * 100).toInt()}%)")
                        }
                    }
                    DetailMetricRow(
                        label = stringResource(R.string.details_progress),
                        value = sizeText,
                        ltrValue = true,
                    )

                    val speedEtaText = buildString {
                        append(HttpHeaderClient.formatSpeed(item.speedBytesPerSec))
                        if (item.etaSeconds > 0L && item.status == DownloadStatus.RUNNING) {
                            append("  •  ")
                            append(HttpHeaderClient.formatEta(item.etaSeconds))
                        }
                    }
                    DetailMetricRow(
                        label = stringResource(R.string.details_speed_eta),
                        value = speedEtaText,
                        ltrValue = true,
                    )

                    val threadsDisplay = if (item.activeThreads > 0) item.activeThreads else configuredThreads
                    DetailMetricRow(
                        label = stringResource(R.string.details_active_threads),
                        value = stringResource(R.string.details_threads_value, threadsDisplay),
                    )

                    if (item.streamKind == StreamKind.HLS_M3U8 || item.segmentsTotal > 0) {
                        val segText = if (item.segmentsTotal > 0) {
                            "${item.segmentsDone} / ${item.segmentsTotal}"
                        } else {
                            "—"
                        }
                        DetailMetricRow(
                            label = stringResource(R.string.details_segments),
                            value = segText,
                            ltrValue = true,
                        )
                    }

                    DetailMetricRow(
                        label = stringResource(R.string.details_errors),
                        value = item.retryCount.toString(),
                        ltrValue = true,
                    )

                    DetailMetricRow(
                        label = stringResource(R.string.details_save_path),
                        value = item.outputUri ?: item.saveDisplayPath,
                        ltrValue = true,
                    )

                    if (!item.partialFilePath.isNullOrBlank() && item.status != DownloadStatus.COMPLETED) {
                        DetailMetricRow(
                            label = stringResource(R.string.details_partial_file),
                            value = item.partialFilePath,
                            ltrValue = true,
                        )
                    }

                    if (item.streamKind == StreamKind.TORRENT_MAGNET) {
                        DetailMetricRow(
                            label = stringResource(R.string.torrent_seeds_peers, item.seedCount, item.peerCount),
                            value = stringResource(
                                R.string.torrent_upload_speed,
                                HttpHeaderClient.formatSpeed(item.uploadSpeedBytesPerSec),
                            ),
                            ltrValue = true,
                        )
                    }
                }
            }

            if (item.streamKind == StreamKind.TORRENT_MAGNET && item.status != DownloadStatus.COMPLETED) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.torrent_sequential_mode),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = stringResource(R.string.torrent_sequential_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = item.torrentSequential,
                            onCheckedChange = onToggleTorrentSequential,
                            modifier = Modifier.testTag("details_torrent_sequential_switch"),
                        )
                    }
                }
            }

            if (!item.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            SelectionContainer {
                                Text(
                                    text = item.errorMessage,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(item.errorMessage))
                                    onCopyErrorNotice()
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("details_copy_error_button"),
                            ) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.btn_copy_error), maxLines = 1)
                            }
                            if (canRetryConversion) {
                                Button(
                                    onClick = onRetryConversion,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("details_retry_conversion_button"),
                                ) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.btn_retry_conversion), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }

            // Full Source URL + Copy URL button
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.details_source_url),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(item.url))
                                onCopyUrlNotice()
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("details_copy_url_button"),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_copy_url))
                        }
                    }

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        SelectionContainer {
                            Text(
                                text = item.url,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Text(
                        text = stringResource(R.string.details_attached_headers),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (headers.isEmpty()) {
                        Text(
                            text = stringResource(R.string.details_no_headers),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                headers.forEach { (k, v) ->
                                    AssistChip(
                                        onClick = {
                                            clipboard.setText(AnnotatedString("$k: $v"))
                                            onCopyUrlNotice()
                                        },
                                        label = {
                                            Text(
                                                text = "$k: ${v.take(38)}",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 36.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Primary Action Row: Play/Play Partial + Pause/Resume
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onPlayOrPartial,
                    enabled = canPlayNow,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = vdmColors.go,
                        contentColor = vdmColors.onGo,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("details_play_partial_button"),
                ) {
                    Icon(
                        if (isVideo) Icons.Outlined.PlayCircle else Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            when {
                                isVideo -> R.string.btn_watch_now
                                item.status == DownloadStatus.COMPLETED -> R.string.btn_play_file
                                else -> R.string.btn_play_partial
                            },
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                when (item.status) {
                    DownloadStatus.RUNNING, DownloadStatus.QUEUED -> {
                        OutlinedButton(
                            onClick = onPause,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("details_pause_button"),
                        ) {
                            Icon(Icons.Outlined.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_pause), maxLines = 1)
                        }
                    }
                    DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                        OutlinedButton(
                            onClick = onResume,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("details_resume_button"),
                        ) {
                            Icon(
                                if (item.status == DownloadStatus.FAILED) Icons.Outlined.Refresh else Icons.Outlined.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(if (item.status == DownloadStatus.FAILED) R.string.btn_retry else R.string.btn_resume),
                                maxLines = 1,
                            )
                        }
                    }
                    DownloadStatus.MUXING, DownloadStatus.COMPLETED -> Unit
                }
            }

            if (isVideo && canPlayNow) {
                OutlinedButton(
                    onClick = onStreamToLaptop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("details_stream_laptop_button"),
                ) {
                    Icon(Icons.Outlined.Cast, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.stream_to_laptop), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (item.status == DownloadStatus.COMPLETED && (isVideo || item.mimeType?.startsWith("audio/", ignoreCase = true) == true)) {
                OutlinedButton(
                    onClick = { showConvertDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("details_convert_format_button"),
                ) {
                    Icon(Icons.Outlined.Transform, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_convert_format), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            // Secondary Action Row: Open Externally / Refresh Link + Open Folder + Delete
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (canPlayNow) {
                    OutlinedButton(
                        onClick = onOpenExternal,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("details_open_external_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.player_open_external), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (item.status != DownloadStatus.COMPLETED) {
                    OutlinedButton(
                        onClick = { showRefreshDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("details_refresh_link_button"),
                    ) {
                        Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.btn_refresh_link), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedButton(
                    onClick = onOpenFolder,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("details_open_folder_button"),
                ) {
                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_open_folder), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        onDelete()
                        onDismiss()
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("details_delete_button"),
                ) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.action_delete), modifier = Modifier.size(18.dp))
                }
            }
        }
    }

    if (showRefreshDialog) {
        val currentReferer = remember(headers) {
            headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value.orEmpty()
        }
        var urlInput by remember(item.url) { mutableStateOf(item.url) }
        var refererInput by remember(currentReferer) { mutableStateOf(currentReferer) }

        AlertDialog(
            onDismissRequest = { showRefreshDialog = false },
            title = { Text(stringResource(R.string.dialog_refresh_link_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.dialog_refresh_link_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text(stringResource(R.string.details_source_url)) },
                        singleLine = false,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("refresh_link_url_input"),
                    )
                    OutlinedTextField(
                        value = refererInput,
                        onValueChange = { refererInput = it },
                        label = { Text(stringResource(R.string.label_referer_optional)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRefreshDialog = false
                        onRefreshLink(urlInput.trim(), refererInput.trim().takeIf { it.isNotEmpty() })
                    },
                    enabled = urlInput.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.btn_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showRefreshDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.btn_cancel))
                }
            },
        )
    }

    if (showConvertDialog) {
        AlertDialog(
            onDismissRequest = { showConvertDialog = false },
            title = { Text(stringResource(R.string.dialog_convert_format_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.dialog_convert_format_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MediaConvertFormat.entries.forEach { fmt ->
                        OutlinedButton(
                            onClick = {
                                showConvertDialog = false
                                onConvertFormat(fmt)
                                onDismiss()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("convert_format_${fmt.extension}"),
                        ) {
                            Text(
                                text = if (fmt == MediaConvertFormat.MP3) stringResource(R.string.format_mp3_audio) else fmt.label,
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { showConvertDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.btn_cancel))
                }
            },
        )
    }
}

@Composable
private fun DetailMetricRow(
    label: String,
    value: String,
    ltrValue: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp),
        )
        if (ltrValue) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        } else {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}
