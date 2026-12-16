package com.misterdownloadmanager.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.IntentCaptureParser
import com.misterdownloadmanager.android.ParsedCaptureRequest
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.QueueEntity
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CaptureDialogSheet(
    capture: ParsedCaptureRequest,
    queues: List<QueueEntity>,
    defaultSaveFolderUri: String?,
    defaultSaveDisplayPath: String,
    onPickSaveFolder: () -> Unit,
    onDownloadNow: (editedName: String, container: ContainerFormat, queueId: String) -> Unit,
    onAddPaused: (editedName: String, container: ContainerFormat, queueId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editedTitle by remember(capture) { mutableStateOf(capture.sanitizedBaseTitle) }
    var selectedContainer by remember(capture) { mutableStateOf(capture.defaultContainer) }
    var selectedQueueId by remember(capture) { mutableStateOf(queues.firstOrNull()?.id ?: "main") }

    val resolvedPreview = remember(editedTitle, selectedContainer, capture) {
        IntentCaptureParser.buildFinalFileName(
            baseOrRawTitle = editedTitle.ifBlank { capture.sanitizedBaseTitle },
            url = capture.url,
            streamKind = capture.streamKind,
            container = selectedContainer,
            hasExplicitTitle = true,
        )
    }

    val vdmColors = LocalVdmColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.testTag("capture_dialog_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Movie,
                            contentDescription = "Captured download",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .padding(8.dp)
                                .size(22.dp),
                        )
                    }
                    Column {
                        Text(
                            text = "New Download",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = streamLabel(capture.streamKind),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (capture.secureUri) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = "Secure URI",
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Text(
                                text = "secure_uri",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }

            // Editable File Name
            OutlinedTextField(
                value = editedTitle,
                onValueChange = { editedTitle = it },
                label = { Text("File name") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("capture_filename_input"),
                supportingText = {
                    Text(
                        text = "Saved as: $resolvedPreview",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )

            // Output Container Selector (MP4 / MKV)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Output Container",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("capture_container_selector"),
                ) {
                    ContainerFormat.entries.forEachIndexed { index, format ->
                        SegmentedButton(
                            selected = selectedContainer == format,
                            onClick = { selectedContainer = format },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = ContainerFormat.entries.size,
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("container_${format.extension}"),
                        ) {
                            Text(
                                text = format.label,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            // Save Path Row
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Save Location",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = defaultSaveDisplayPath,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (defaultSaveFolderUri != null) {
                            Text(
                                text = "SAF Folder Selected",
                                style = MaterialTheme.typography.labelSmall,
                                color = vdmColors.success,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onPickSaveFolder,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("capture_pick_folder_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = "Choose save folder",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Folder")
                    }
                }
            }

            // Stream & Attached Headers Info Card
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
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Http,
                            contentDescription = "Stream details",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = if (capture.headers.isNotEmpty()) {
                                "${capture.headers.size} HTTP header(s) attached to stream & segments"
                            } else {
                                "Stream URL (default User-Agent attached)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (capture.headers.isNotEmpty()) vdmColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = capture.url,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (capture.headers.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            capture.headers.entries.forEach { (k, v) ->
                                AssistChip(
                                    onClick = {},
                                    label = {
                                        Text(
                                            text = "$k: ${v.take(28)}",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 32.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Queue selector row if more than 1 queue exists
            if (queues.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Queue:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    queues.forEach { queue ->
                        val selected = queue.id == selectedQueueId
                        if (selected) {
                            FilledTonalButton(
                                onClick = { selectedQueueId = queue.id },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(queue.name)
                            }
                        } else {
                            OutlinedButton(
                                onClick = { selectedQueueId = queue.id },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(queue.name)
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { onAddPaused(editedTitle, selectedContainer, selectedQueueId) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("capture_add_paused_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PauseCircleOutline,
                        contentDescription = "Add to Queue Paused",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Add Paused", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                Button(
                    onClick = { onDownloadNow(editedTitle, selectedContainer, selectedQueueId) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = vdmColors.go,
                        contentColor = vdmColors.onGo,
                    ),
                    modifier = Modifier
                        .weight(1.15f)
                        .heightIn(min = 48.dp)
                        .testTag("capture_download_now_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = "Download Now",
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Download Now", fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }

            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = 48.dp)
                    .testTag("capture_cancel_button"),
            ) {
                Text("Cancel")
            }
        }
    }
}

@Composable
fun ManualAddLinkDialog(
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var urlInput by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Download URL") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Paste a direct video link, HLS (.m3u8) playlist, or supported page URL.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("https://...") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_url_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(urlInput) },
                enabled = urlInput.isNotBlank(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("manual_url_submit"),
            ) {
                Text("Next")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
fun RenameDownloadDialog(
    item: DownloadEntity,
    onSave: (newTitle: String, container: ContainerFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(item) { mutableStateOf(item.displayTitle) }
    var container by remember(item) { mutableStateOf(item.containerFormat) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename & Container") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_title_input"),
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ContainerFormat.entries.forEachIndexed { index, format ->
                        SegmentedButton(
                            selected = container == format,
                            onClick = { container = format },
                            shape = SegmentedButtonDefaults.itemShape(index, ContainerFormat.entries.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(format.label)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name.ifBlank { item.displayTitle }, container) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("rename_confirm_button"),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}

private fun streamLabel(kind: StreamKind): String = when (kind) {
    StreamKind.HLS_M3U8 -> "HLS / M3U8 Stream"
    StreamKind.DIRECT -> "Direct HTTP Video / File"
    StreamKind.YTDLP -> "Video Extractor (yt-dlp)"
    StreamKind.TORRENT_MAGNET -> "Torrent / Magnet"
}
