package com.misterdownloadmanager.android.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.IntentCaptureParser
import com.misterdownloadmanager.android.ParsedCaptureRequest
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.QueueEntity
import com.misterdownloadmanager.android.data.VdmStorage
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import com.misterdownloadmanager.android.engine.MediaAnalysisResult
import com.misterdownloadmanager.android.engine.YtDlpManager
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun YtDlpFormatSheet(
    capture: ParsedCaptureRequest,
    isAnalyzing: Boolean,
    result: MediaAnalysisResult?,
    analysisError: String?,
    hasYtCookies: Boolean,
    queues: List<QueueEntity>,
    defaultSaveFolderUri: String?,
    defaultSaveDisplayPath: String,
    onPickSaveFolder: () -> Unit,
    onRetry: () -> Unit,
    onFallbackToStandard: () -> Unit,
    onOpenYouTubeSignIn: () -> Unit,
    onImportCookies: () -> Unit,
    onSyncBrowserCookies: () -> Unit,
    onDownloadNow: (
        editedName: String,
        container: ContainerFormat,
        queueId: String,
        formatId: String?,
        audioOnlyExt: String?,
        subtitleLang: String?,
        embedSubs: Boolean,
    ) -> Unit,
    onAddPaused: (
        editedName: String,
        container: ContainerFormat,
        queueId: String,
        formatId: String?,
        audioOnlyExt: String?,
        subtitleLang: String?,
        embedSubs: Boolean,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val vdmColors = LocalVdmColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.testTag("ytdlp_format_sheet"),
    ) {
        if (isAnalyzing) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(44.dp))
                Text(
                    text = stringResource(R.string.analyzer_loading_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = capture.url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.btn_cancel))
                    }
                    OutlinedButton(
                        onClick = onFallbackToStandard,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.analyzer_use_standard_capture))
                    }
                }
            }
            return@ModalBottomSheet
        }

        if (result == null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.analyzer_failed_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                )
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = analysisError ?: stringResource(R.string.ytdlp_init_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                val showCookieHelp = YtDlpManager.isYouTubeUrl(capture.url) || YtDlpManager.isBotOrAuthError(analysisError)
                if (showCookieHelp) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (hasYtCookies) R.string.ytdlp_auth_help_with_cookies else R.string.ytdlp_auth_help_no_cookies,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                        .testTag("analyzer_youtube_signin_button"),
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
                                        .testTag("analyzer_import_cookies_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_import_cookies_txt),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            TextButton(
                                onClick = onSyncBrowserCookies,
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .heightIn(min = 48.dp)
                                    .testTag("analyzer_sync_cookies_button"),
                            ) {
                                Text(stringResource(R.string.btn_sync_browser_cookies))
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onFallbackToStandard,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("analyzer_standard_capture_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.analyzer_use_standard_capture),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = onRetry,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("analyzer_retry_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.btn_retry),
                            maxLines = 1,
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.btn_cancel))
                }
            }
            return@ModalBottomSheet
        }

        var editedTitle by remember(result) {
            mutableStateOf(IntentCaptureParser.sanitizeFileName(result.title))
        }
        var isAudioMode by remember(result) { mutableStateOf(false) }
        var selectedVideoIdx by remember(result) { mutableStateOf(0) }
        var selectedAudioIdx by remember(result) { mutableStateOf(0) }
        var selectedContainer by remember(capture) { mutableStateOf(capture.defaultContainer) }
        var selectedSubLang by remember(result) { mutableStateOf<String?>(null) }
        var embedSubs by remember(result) { mutableStateOf(true) }
        var selectedQueueId by remember(result) { mutableStateOf(queues.firstOrNull()?.id ?: "main") }
        var thumbBitmap by remember(result.thumbnailUrl) { mutableStateOf<ImageBitmap?>(null) }

        LaunchedEffect(result.thumbnailUrl) {
            val tUrl = result.thumbnailUrl ?: return@LaunchedEffect
            thumbBitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val req = HttpHeaderClient.buildRequest(tUrl, capture.headers)
                    HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            resp.body?.byteStream()?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
                        } else null
                    }
                }.getOrNull()
            }
        }

        val activeFormat = if (isAudioMode) {
            result.audioFormats[selectedAudioIdx.coerceIn(result.audioFormats.indices)]
        } else {
            result.videoFormats[selectedVideoIdx.coerceIn(result.videoFormats.indices)]
        }
        val activeExt = activeFormat.audioFormatExt ?: selectedContainer.extension
        val effectiveFileName = remember(editedTitle, activeExt) {
            val base = IntentCaptureParser.sanitizeFileName(editedTitle).ifBlank { "video" }
            "$base.$activeExt"
        }
        val savePathPreview = remember(effectiveFileName, defaultSaveFolderUri, defaultSaveDisplayPath, capture) {
            if (defaultSaveFolderUri.isNullOrBlank()) {
                val cat = VdmStorage.categorize(
                    fileName = effectiveFileName,
                    mimeType = null,
                    streamKind = capture.streamKind,
                    url = capture.url,
                    headers = capture.headers,
                    sourceApp = capture.sourceApp,
                )
                VdmStorage.defaultDisplayPathFor(cat)
            } else {
                defaultSaveDisplayPath
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Thumbnail + Video Title Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 112.dp, height = 64.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = thumbBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = result.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Movie,
                            contentDescription = result.title,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = result.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildString {
                        if (!result.uploader.isNullOrBlank()) append(result.uploader)
                        if (result.durationSec > 0L) {
                            if (isNotEmpty()) append(" • ")
                            append(formatDuration(result.durationSec))
                        }
                    }
                    if (meta.isNotEmpty()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = editedTitle,
                onValueChange = { editedTitle = it },
                label = { Text(stringResource(R.string.label_file_name)) },
                singleLine = true,
                supportingText = {
                    Text(
                        text = stringResource(R.string.saved_as_preview, effectiveFileName),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("analyzer_filename_input"),
            )

            // Video vs Audio Only Switcher
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !isAudioMode,
                    onClick = { isAudioMode = false },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                    modifier = Modifier.heightIn(min = 48.dp),
                    icon = { Icon(Icons.Outlined.Movie, contentDescription = null, modifier = Modifier.size(18.dp)) },
                ) {
                    Text(stringResource(R.string.analyzer_tab_video))
                }
                SegmentedButton(
                    selected = isAudioMode,
                    onClick = { isAudioMode = true },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                    modifier = Modifier.heightIn(min = 48.dp),
                    icon = { Icon(Icons.Outlined.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp)) },
                ) {
                    Text(stringResource(R.string.analyzer_tab_audio))
                }
            }

            if (!isAudioMode) {
                Text(
                    text = stringResource(R.string.analyzer_video_quality),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    result.videoFormats.forEachIndexed { idx, fmt ->
                        val label = buildString {
                            append(if (fmt.resolutionHeight >= 9999) stringResource(R.string.analyzer_best_quality) else fmt.resolutionLabel)
                            if (fmt.fileSizeBytes > 0L) {
                                append(" (")
                                append(HttpHeaderClient.formatBytes(fmt.fileSizeBytes))
                                append(")")
                            }
                        }
                        FilterChip(
                            selected = selectedVideoIdx == idx,
                            onClick = { selectedVideoIdx = idx },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                // Output Container MP4 / MKV
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ContainerFormat.entries.forEachIndexed { index, format ->
                        SegmentedButton(
                            selected = selectedContainer == format,
                            onClick = { selectedContainer = format },
                            shape = SegmentedButtonDefaults.itemShape(index, ContainerFormat.entries.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(format.label, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.analyzer_audio_format),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    result.audioFormats.forEachIndexed { index, fmt ->
                        SegmentedButton(
                            selected = selectedAudioIdx == index,
                            onClick = { selectedAudioIdx = index },
                            shape = SegmentedButtonDefaults.itemShape(index, result.audioFormats.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(fmt.ext.uppercase(Locale.US), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Subtitles picker
            if (result.subtitles.isNotEmpty() && !isAudioMode) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Subtitles,
                            contentDescription = stringResource(R.string.analyzer_subtitles),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.analyzer_subtitles),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = selectedSubLang == null,
                            onClick = { selectedSubLang = null },
                            label = { Text(stringResource(R.string.analyzer_subs_none)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        result.subtitles.forEach { sub ->
                            FilterChip(
                                selected = selectedSubLang == sub.langCode,
                                onClick = { selectedSubLang = sub.langCode },
                                label = {
                                    Text(if (sub.isAuto) "${sub.label} (auto)" else sub.label)
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                    if (selectedSubLang != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.analyzer_embed_subs),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Switch(
                                checked = embedSubs,
                                onCheckedChange = { embedSubs = it },
                            )
                        }
                    }
                }
            }

            // Destination Path Card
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
                            text = stringResource(R.string.label_save_location),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = savePathPreview,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = onPickSaveFolder,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.btn_folder))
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
                    onClick = {
                        onAddPaused(
                            editedTitle,
                            selectedContainer,
                            selectedQueueId,
                            activeFormat.formatSelector,
                            activeFormat.audioFormatExt,
                            selectedSubLang,
                            embedSubs,
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("analyzer_add_paused_button"),
                ) {
                    Icon(Icons.Outlined.PauseCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_add_paused), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                Button(
                    onClick = {
                        onDownloadNow(
                            editedTitle,
                            selectedContainer,
                            selectedQueueId,
                            activeFormat.formatSelector,
                            activeFormat.audioFormatExt,
                            selectedSubLang,
                            embedSubs,
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = vdmColors.go,
                        contentColor = vdmColors.onGo,
                    ),
                    modifier = Modifier
                        .weight(1.15f)
                        .heightIn(min = 48.dp)
                        .testTag("analyzer_download_now_button"),
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_download_now), fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }

            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.btn_cancel))
            }
        }
    }
}

private fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}
