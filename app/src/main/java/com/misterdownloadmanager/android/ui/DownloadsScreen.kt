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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    uiState: VdmUiState,
    onAddLink: () -> Unit,
    onOpenBrowser: () -> Unit,
    onFilterChange: (DownloadFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onClearCompleted: () -> Unit,
    onPauseItem: (DownloadEntity) -> Unit,
    onResumeItem: (DownloadEntity) -> Unit,
    onDeleteItem: (DownloadEntity) -> Unit,
    onRenameItem: (DownloadEntity) -> Unit,
    onOpenFile: (DownloadEntity) -> Unit,
    onShareFile: (DownloadEntity) -> Unit,
    onOpenFolder: (DownloadEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filteredDownloads = remember(uiState.downloads, uiState.filter, uiState.searchQuery) {
        val query = uiState.searchQuery.trim()
        uiState.downloads.filter { item ->
            val matchesFilter = when (uiState.filter) {
                DownloadFilter.ALL -> true
                DownloadFilter.ACTIVE -> item.status in setOf(
                    DownloadStatus.RUNNING,
                    DownloadStatus.QUEUED,
                    DownloadStatus.MUXING,
                )
                DownloadFilter.PAUSED -> item.status == DownloadStatus.PAUSED || item.status == DownloadStatus.FAILED
                DownloadFilter.COMPLETED -> item.status == DownloadStatus.COMPLETED
            }
            val matchesQuery = query.isEmpty() ||
                item.fileName.contains(query, ignoreCase = true) ||
                item.displayTitle.contains(query, ignoreCase = true) ||
                item.url.contains(query, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }

    var menuExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
        ) {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "VDM",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        val activeCount = uiState.downloads.count {
                            it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.MUXING
                        }
                        if (activeCount > 0) {
                            Text(
                                text = "$activeCount active transfer(s)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                actions = {
                    IconButton(
                        onClick = onOpenBrowser,
                        modifier = Modifier.testTag("topbar_browser_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Public,
                            contentDescription = "Open Browser",
                        )
                    }
                    IconButton(
                        onClick = onAddLink,
                        modifier = Modifier.testTag("topbar_add_link_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "Add URL",
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.testTag("topbar_more_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = "Transfer options",
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Pause all") },
                                leadingIcon = { Icon(Icons.Outlined.Pause, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onPauseAll()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Resume all") },
                                leadingIcon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onResumeAll()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Clear completed") },
                                leadingIcon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onClearCompleted()
                                },
                            )
                        }
                    }
                },
            )

            // Search bar (shown when there are downloads or search is active)
            if (uiState.downloads.isNotEmpty() || uiState.searchQuery.isNotEmpty()) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text("Filter downloads by title or URL") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(Icons.Outlined.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("downloads_search_input"),
                )
            }

            // Filter Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DownloadFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = uiState.filter == filter,
                        onClick = { onFilterChange(filter) },
                        label = { Text(filter.label) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("filter_${filter.name.lowercase()}"),
                    )
                }
            }

            if (filteredDownloads.isEmpty()) {
                EmptyDownloadsState(
                    hasAnyDownloads = uiState.downloads.isNotEmpty(),
                    onAddLink = onAddLink,
                    onOpenBrowser = onOpenBrowser,
                    modifier = Modifier.weight(1f),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 6.dp,
                        bottom = 92.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filteredDownloads, key = { it.id }) { item ->
                        DownloadCard(
                            item = item,
                            onPause = { onPauseItem(item) },
                            onResume = { onResumeItem(item) },
                            onDelete = { onDeleteItem(item) },
                            onRename = { onRenameItem(item) },
                            onOpenFile = { onOpenFile(item) },
                            onShareFile = { onShareFile(item) },
                            onOpenFolder = { onOpenFolder(item) },
                        )
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = onAddLink,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
                .testTag("fab_add_download"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = "Add download link",
            )
        }
    }
}

@Composable
private fun EmptyDownloadsState(
    hasAnyDownloads: Boolean,
    onAddLink: () -> Unit,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(68.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = "Downloads empty",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(34.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = if (hasAnyDownloads) "No matching downloads" else "No downloads yet",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (hasAnyDownloads) {
                "Try another filter or clear your search query."
            } else {
                "Send links from FaselHD, paste a URL, or browse websites with built-in ad-block and video capture."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onOpenBrowser,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("empty_open_browser_button"),
            ) {
                Icon(Icons.Outlined.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Browser")
            }
            Button(
                onClick = onAddLink,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("empty_add_url_button"),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add URL")
            }
        }
    }
}

@Composable
private fun DownloadCard(
    item: DownloadEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onRename: () -> Unit,
    onOpenFile: () -> Unit,
    onShareFile: () -> Unit,
    onOpenFolder: () -> Unit,
) {
    val vdmColors = LocalVdmColors.current
    var overflowOpen by remember { mutableStateOf(false) }

    val progressFraction: Float? = when {
        item.status == DownloadStatus.COMPLETED -> 1f
        item.streamKind == StreamKind.HLS_M3U8 && item.segmentsTotal > 0 ->
            (item.segmentsDone.toFloat() / item.segmentsTotal.toFloat()).coerceIn(0f, 1f)
        item.totalBytes > 0L ->
            (item.bytesDownloaded.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
        else -> null
    }

    val statusColor = when (item.status) {
        DownloadStatus.COMPLETED -> vdmColors.success
        DownloadStatus.RUNNING, DownloadStatus.MUXING -> MaterialTheme.colorScheme.primary
        DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
        DownloadStatus.PAUSED -> vdmColors.warning
        DownloadStatus.QUEUED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("download_card_${item.id}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(label = statusText(item.status), color = statusColor)
                        StatusBadge(
                            label = when (item.streamKind) {
                                StreamKind.HLS_M3U8 -> "HLS"
                                StreamKind.YTDLP -> "yt-dlp"
                                StreamKind.TORRENT_MAGNET -> "TORRENT"
                                StreamKind.DIRECT -> "DIRECT"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        StatusBadge(
                            label = item.containerFormat.label,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                // Primary action button (Pause / Resume / Retry / Open)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (item.status) {
                        DownloadStatus.RUNNING, DownloadStatus.QUEUED -> {
                            IconButton(
                                onClick = onPause,
                                modifier = Modifier.testTag("pause_download_${item.id}"),
                            ) {
                                Icon(Icons.Outlined.Pause, contentDescription = "Pause download")
                            }
                        }
                        DownloadStatus.PAUSED -> {
                            IconButton(
                                onClick = onResume,
                                modifier = Modifier.testTag("resume_download_${item.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PlayArrow,
                                    contentDescription = "Resume download",
                                    tint = vdmColors.go,
                                )
                            }
                        }
                        DownloadStatus.FAILED -> {
                            IconButton(
                                onClick = onResume,
                                modifier = Modifier.testTag("retry_download_${item.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = "Retry download",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        DownloadStatus.COMPLETED -> {
                            IconButton(
                                onClick = onOpenFile,
                                modifier = Modifier.testTag("open_download_${item.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PlayArrow,
                                    contentDescription = "Open file",
                                    tint = vdmColors.success,
                                )
                            }
                        }
                        DownloadStatus.MUXING -> Unit
                    }

                    Box {
                        IconButton(
                            onClick = { overflowOpen = true },
                            modifier = Modifier.testTag("more_download_${item.id}"),
                        ) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "Item actions")
                        }
                        DropdownMenu(
                            expanded = overflowOpen,
                            onDismissRequest = { overflowOpen = false },
                        ) {
                            if (item.status == DownloadStatus.COMPLETED) {
                                DropdownMenuItem(
                                    text = { Text("Open file") },
                                    leadingIcon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        onOpenFile()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Share") },
                                    leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        onShareFile()
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Open folder") },
                                leadingIcon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    onOpenFolder()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Rename / Container") },
                                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    onRename()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = {
                                    overflowOpen = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }

            if (item.status != DownloadStatus.COMPLETED || progressFraction != null) {
                if (item.status == DownloadStatus.MUXING || (item.status == DownloadStatus.RUNNING && progressFraction == null)) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (progressFraction != null) {
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (item.status == DownloadStatus.COMPLETED) vdmColors.success else MaterialTheme.colorScheme.primary,
                    )
                }
            }

            // Metrics row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val sizeLabel = buildString {
                    append(HttpHeaderClient.formatBytes(item.bytesDownloaded))
                    if (item.totalBytes > 0L) {
                        append(" / ")
                        append(HttpHeaderClient.formatBytes(item.totalBytes))
                    }
                    if (item.streamKind == StreamKind.HLS_M3U8 && item.segmentsTotal > 0) {
                        append("  •  seg ${item.segmentsDone}/${item.segmentsTotal}")
                    }
                }
                Text(
                    text = sizeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                val rightMetric = when (item.status) {
                    DownloadStatus.RUNNING -> {
                        val pct = progressFraction?.let { "${(it * 100).toInt()}% • " }.orEmpty()
                        val eta = if (item.etaSeconds > 0) " • ${HttpHeaderClient.formatEta(item.etaSeconds)}" else ""
                        "$pct${HttpHeaderClient.formatSpeed(item.speedBytesPerSec)}$eta"
                    }
                    DownloadStatus.MUXING -> "Muxing ${item.containerFormat.label}..."
                    DownloadStatus.COMPLETED -> item.saveDisplayPath
                    else -> progressFraction?.let { "${(it * 100).toInt()}%" }.orEmpty()
                }
                if (rightMetric.isNotEmpty()) {
                    Text(
                        text = rightMetric,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!item.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = item.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(label: String, color: androidx.compose.ui.graphics.Color) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = color.copy(alpha = 0.14f),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private fun statusText(status: DownloadStatus): String = when (status) {
    DownloadStatus.QUEUED -> "Queued"
    DownloadStatus.RUNNING -> "Downloading"
    DownloadStatus.PAUSED -> "Paused"
    DownloadStatus.MUXING -> "Muxing"
    DownloadStatus.COMPLETED -> "Completed"
    DownloadStatus.FAILED -> "Failed"
}
