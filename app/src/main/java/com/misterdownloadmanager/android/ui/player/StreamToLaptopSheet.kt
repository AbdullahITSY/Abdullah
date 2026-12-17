package com.misterdownloadmanager.android.ui.player

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.engine.QrCodeHelper
import com.misterdownloadmanager.android.engine.SubtitleFormat
import com.misterdownloadmanager.android.engine.SubtitleHelper
import com.misterdownloadmanager.android.engine.WifiStreamService
import com.misterdownloadmanager.android.engine.WifiStreamTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun StreamToLaptopOverlayHost(
    download: DownloadEntity?,
    fallbackTarget: String?,
    fallbackTitle: String,
    externalSubtitleText: String?,
    externalSubtitleFormat: SubtitleFormat,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val streamState by WifiStreamService.stateFlow.collectAsStateWithLifecycle()

    var copiedNotice by remember { mutableStateOf(false) }

    val target = remember(download?.id, fallbackTarget, fallbackTitle, externalSubtitleText) {
        val vtt = externalSubtitleText?.takeIf { it.isNotBlank() }?.let {
            SubtitleHelper.convertToWebVtt(it, externalSubtitleFormat)
        }
        WifiStreamTarget(
            downloadId = download?.id,
            title = download?.fileName ?: fallbackTitle,
            directOrCompletedPath = download?.outputUri ?: download?.partialFilePath ?: fallbackTarget,
            subtitleVtt = vtt,
        )
    }

    LaunchedEffect(target) {
        WifiStreamService.startStreaming(context, target)
    }

    // Restore original brightness cleanly when overlay leaves or OLED mode clears
    val savedBrightness = remember {
        mutableFloatStateOf(activity?.window?.attributes?.screenBrightness ?: -1f)
    }
    LaunchedEffect(streamState.oledPowerSaveActive) {
        val win = activity?.window ?: return@LaunchedEffect
        val lp = win.attributes
        if (streamState.oledPowerSaveActive) {
            savedBrightness.floatValue = lp.screenBrightness
            lp.screenBrightness = 0.01f
            win.attributes = lp
        } else {
            lp.screenBrightness = savedBrightness.floatValue
            win.attributes = lp
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val win = activity?.window
            if (win != null) {
                val lp = win.attributes
                lp.screenBrightness = savedBrightness.floatValue
                win.attributes = lp
            }
        }
    }

    if (streamState.oledPowerSaveActive) {
        Dialog(
            onDismissRequest = { WifiStreamService.dismissOledOverlay() },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = { WifiStreamService.dismissOledOverlay() },
                        )
                    }
                    .testTag("stream_oled_blackout_overlay"),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BatterySaver,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.28f),
                        modifier = Modifier.size(34.dp),
                    )
                    Text(
                        text = stringResource(R.string.stream_oled_active),
                        color = Color.White.copy(alpha = 0.36f),
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.stream_oled_wake_hint),
                        color = Color.White.copy(alpha = 0.24f),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        return
    }

    val streamUrl = streamState.streamUrl
    var qrBitmap by remember(streamUrl) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(streamUrl) {
        qrBitmap = if (!streamUrl.isNullOrBlank()) {
            withContext(Dispatchers.Default) {
                QrCodeHelper.generateQrBitmap(streamUrl, 512)
            }
        } else null
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.Cast, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.stream_to_laptop))
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!streamState.wifiConnected) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                Icons.Outlined.WifiOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                text = stringResource(R.string.stream_no_wifi_error),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { WifiStreamService.startStreaming(context, target) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.btn_retry))
                    }
                } else {
                    if (streamState.ipChangedNotice) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.stream_ip_changed_notice),
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.stream_instructions),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )

                    qrBitmap?.let { bmp ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = stringResource(R.string.stream_qr_cd),
                                modifier = Modifier
                                    .size(196.dp)
                                    .padding(10.dp)
                                    .testTag("stream_qr_image"),
                            )
                        }
                    }

                    if (!streamUrl.isNullOrBlank()) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    clipboard.setText(AnnotatedString(streamUrl))
                                    copiedNotice = true
                                }
                                .testTag("stream_copy_url_pill"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = streamUrl,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Icon(
                                    Icons.Outlined.ContentCopy,
                                    contentDescription = stringResource(R.string.btn_copy_url),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    if (copiedNotice) {
                        Text(
                            text = stringResource(R.string.msg_url_copied),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { WifiStreamService.enableOledOverlay() },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("stream_oled_dim_button"),
                        ) {
                            Icon(Icons.Outlined.BatterySaver, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.stream_oled_button), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = {
                                val castIntent = Intent(Settings.ACTION_CAST_SETTINGS)
                                val fallbackIntent = Intent(Settings.ACTION_WIFI_SETTINGS)
                                runCatching { context.startActivity(castIntent) }
                                    .onFailure { runCatching { context.startActivity(fallbackIntent) } }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("stream_cast_settings_button"),
                        ) {
                            Icon(Icons.Outlined.Cast, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.stream_smart_view), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    WifiStreamService.stopStreaming(context)
                    onClose()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("stream_stop_button"),
            ) {
                Icon(Icons.Outlined.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.stream_stop))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onClose,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.player_hide))
            }
        },
    )
}
