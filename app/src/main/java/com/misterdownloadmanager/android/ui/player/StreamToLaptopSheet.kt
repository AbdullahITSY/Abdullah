package com.misterdownloadmanager.android.ui.player

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.engine.CastConnectionMode
import com.misterdownloadmanager.android.engine.QrCodeHelper
import com.misterdownloadmanager.android.engine.SubtitleFormat
import com.misterdownloadmanager.android.engine.SubtitleHelper
import com.misterdownloadmanager.android.engine.WifiQrHelper
import com.misterdownloadmanager.android.engine.WifiStreamService
import com.misterdownloadmanager.android.engine.WifiStreamTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun StreamToLaptopOverlayHost(
    download: DownloadEntity?,
    fallbackTarget: String?,
    fallbackTitle: String,
    externalSubtitleText: String?,
    externalSubtitleFormat: SubtitleFormat,
    savedPositionMs: Long = 0L,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val streamState by WifiStreamService.stateFlow.collectAsStateWithLifecycle()

    var copiedNotice by remember { mutableStateOf(false) }
    var showWifiQrModal by remember { mutableStateOf(false) }
    var showHotspotPassword by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        WifiStreamService.loadStoredHotspotCredentialsIfIdle(context)
    }

    var ssidInput by remember { mutableStateOf(streamState.hotspotSsid) }
    var passInput by remember { mutableStateOf(streamState.hotspotPassword) }

    LaunchedEffect(streamState.hotspotSsid, streamState.hotspotPassword, streamState.hotspotFromLocalOnly) {
        if (streamState.hotspotFromLocalOnly || (ssidInput.isEmpty() && streamState.hotspotSsid.isNotEmpty())) {
            ssidInput = streamState.hotspotSsid
        }
        if (streamState.hotspotFromLocalOnly || (passInput.isEmpty() && streamState.hotspotPassword.isNotEmpty())) {
            passInput = streamState.hotspotPassword
        }
    }

    // Prompt Resume vs Start from Beginning whenever meaningful playback progress exists (> 1.5s)
    var chosenStartOffsetMs by remember(download?.id, fallbackTarget) {
        mutableStateOf(if (savedPositionMs > 1500L) null else 0L)
    }

    if (chosenStartOffsetMs == null) {
        val formattedTime = remember(savedPositionMs) { PlayerHelper.formatTimestamp(savedPositionMs) }
        AlertDialog(
            onDismissRequest = onClose,
            icon = { Icon(Icons.Outlined.Cast, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(stringResource(R.string.stream_resume_prompt_title)) },
            text = {
                Text(
                    text = stringResource(R.string.stream_resume_prompt_body, formattedTime),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = { chosenStartOffsetMs = savedPositionMs },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("stream_resume_saved_button"),
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.stream_resume_from_time, formattedTime))
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { chosenStartOffsetMs = 0L },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("stream_start_beginning_button"),
                ) {
                    Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.stream_start_beginning))
                }
            },
        )
        return
    }

    val startOffsetMs = chosenStartOffsetMs ?: 0L
    val target = remember(download?.id, fallbackTarget, fallbackTitle, externalSubtitleText, startOffsetMs) {
        val vtt = externalSubtitleText?.takeIf { it.isNotBlank() }?.let {
            SubtitleHelper.convertToWebVtt(it, externalSubtitleFormat)
        }
        WifiStreamTarget(
            downloadId = download?.id,
            title = download?.fileName ?: fallbackTitle,
            directOrCompletedPath = download?.outputUri ?: download?.partialFilePath ?: fallbackTarget,
            subtitleVtt = vtt,
            startOffsetMs = startOffsetMs,
        )
    }

    LaunchedEffect(target) {
        WifiStreamService.startStreaming(context, target)
    }

    val hotspotPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.NEARBY_WIFI_DEVICES
    } else {
        Manifest.permission.ACCESS_FINE_LOCATION
    }
    val hotspotPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            WifiStreamService.startLocalHotspot(context)
        } else {
            openSystemHotspotSettings(context)
        }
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
        } else {
            null
        }
    }

    if (showWifiQrModal) {
        WifiNetworkQrDialog(
            ssid = ssidInput,
            password = passInput,
            onDismiss = { showWifiQrModal = false },
        )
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
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Connection Mode Toggle (Router Wi-Fi vs Direct Phone Hotspot)
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("stream_connection_mode_selector"),
                ) {
                    val modes = listOf(
                        CastConnectionMode.ROUTER_WIFI to stringResource(R.string.stream_mode_router),
                        CastConnectionMode.DIRECT_HOTSPOT to stringResource(R.string.stream_mode_hotspot),
                    )
                    modes.forEachIndexed { idx, (mode, label) ->
                        SegmentedButton(
                            selected = streamState.connectionMode == mode,
                            onClick = {
                                if (mode == CastConnectionMode.DIRECT_HOTSPOT) {
                                    WifiStreamService.setConnectionMode(context, mode)
                                    val info = WifiStreamService.detectLanNetworkInfo(mode)
                                    if (info?.isHotspotInterface != true && !streamState.localHotspotActive) {
                                        val granted = ContextCompat.checkSelfPermission(context, hotspotPerm) == PackageManager.PERMISSION_GRANTED
                                        if (granted) {
                                            WifiStreamService.startLocalHotspot(context)
                                        } else {
                                            hotspotPermissionLauncher.launch(hotspotPerm)
                                        }
                                    }
                                } else {
                                    WifiStreamService.setConnectionMode(context, mode)
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("stream_mode_${mode.name.lowercase()}"),
                        ) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                // Live Connected Laptop Clients Status Pill
                LiveClientStatusBanner(
                    clientCount = streamState.connectedClientCount,
                    rateBytesPerSec = streamState.transferRateBytesPerSec,
                )

                if (!streamState.wifiConnected && !streamState.localHotspotActive) {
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
                        onClick = {
                            WifiStreamService.startStreaming(context, target)
                            WifiStreamService.refreshIpSnapshot()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.btn_retry))
                    }
                } else {
                    if (streamState.modeChangedNotice || streamState.ipChangedNotice) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(
                                    if (streamState.modeChangedNotice) R.string.stream_reconnect_notice else R.string.stream_ip_changed_notice,
                                ),
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.stream_session_instructions),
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
                                    .size(180.dp)
                                    .padding(10.dp)
                                    .testTag("stream_qr_image"),
                            )
                        }
                    }

                    if (!streamUrl.isNullOrBlank()) {
                        CopyableUrlChip(
                            label = if (streamState.hotspotInterfaceActive || streamState.connectionMode == CastConnectionMode.DIRECT_HOTSPOT) {
                                stringResource(R.string.stream_hotspot_url_label)
                            } else {
                                stringResource(R.string.stream_session_url_label)
                            },
                            url = streamUrl,
                            testTag = "stream_copy_url_pill",
                            onCopy = {
                                clipboard.setText(AnnotatedString(streamUrl))
                                copiedNotice = true
                            },
                        )
                    } else if (streamState.localHotspotActive) {
                        Text(
                            text = stringResource(R.string.stream_hotspot_waiting_ip),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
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

                // Direct Phone Hotspot Section + Wi-Fi QR Generator
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Outlined.WifiTethering,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = stringResource(R.string.stream_hotspot_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = stringResource(R.string.stream_hotspot_comparison),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.stream_hotspot_steps),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        // Editable / Auto-Filled Hotspot SSID
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(
                                value = ssidInput,
                                onValueChange = { newVal ->
                                    ssidInput = newVal
                                    if (!streamState.hotspotFromLocalOnly) {
                                        WifiStreamService.updateManualHotspotCredentials(context, newVal, passInput)
                                    }
                                },
                                label = { Text(stringResource(R.string.stream_hotspot_ssid_label)) },
                                placeholder = { Text(stringResource(R.string.stream_hotspot_ssid_hint)) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("stream_hotspot_ssid_input"),
                            )
                        }

                        // Hotspot Password + Generate Wi-Fi QR Button beside it
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                OutlinedTextField(
                                    value = passInput,
                                    onValueChange = { newVal ->
                                        passInput = newVal
                                        if (!streamState.hotspotFromLocalOnly) {
                                            WifiStreamService.updateManualHotspotCredentials(context, ssidInput, newVal)
                                        }
                                    },
                                    label = { Text(stringResource(R.string.stream_hotspot_password_label)) },
                                    placeholder = { Text(stringResource(R.string.stream_hotspot_password_hint)) },
                                    singleLine = true,
                                    visualTransformation = if (showHotspotPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        IconButton(onClick = { showHotspotPassword = !showHotspotPassword }) {
                                            Icon(
                                                imageVector = if (showHotspotPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                                contentDescription = stringResource(R.string.stream_toggle_password_cd),
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("stream_hotspot_password_input"),
                                )
                            }

                            FilledTonalButton(
                                onClick = {
                                    if (!streamState.hotspotFromLocalOnly) {
                                        WifiStreamService.updateManualHotspotCredentials(context, ssidInput, passInput)
                                    }
                                    showWifiQrModal = true
                                },
                                enabled = ssidInput.isNotBlank(),
                                modifier = Modifier
                                    .heightIn(min = 52.dp)
                                    .testTag("stream_generate_wifi_qr_button"),
                            ) {
                                Icon(Icons.Outlined.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.stream_generate_qr_btn),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (!streamState.localHotspotError.isNullOrBlank()) {
                            Text(
                                text = streamState.localHotspotError.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (streamState.localHotspotActive) {
                                        WifiStreamService.stopLocalHotspot(context)
                                    } else {
                                        val granted = ContextCompat.checkSelfPermission(context, hotspotPerm) == PackageManager.PERMISSION_GRANTED
                                        if (granted) {
                                            WifiStreamService.startLocalHotspot(context)
                                        } else {
                                            hotspotPermissionLauncher.launch(hotspotPerm)
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("stream_local_hotspot_button"),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (streamState.localHotspotActive) R.string.stream_stop_hotspot else R.string.stream_start_hotspot,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            OutlinedButton(
                                onClick = { openSystemHotspotSettings(context) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("stream_hotspot_settings_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.stream_hotspot_settings),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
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

@Composable
private fun LiveClientStatusBanner(
    clientCount: Int,
    rateBytesPerSec: Long,
) {
    val active = clientCount > 0
    val bgColor = if (active) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val fgColor = if (active) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val dotColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bgColor,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("stream_client_status_banner"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Icon(
                imageVector = Icons.Outlined.LaptopMac,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(16.dp),
            )
            val rateText = if (rateBytesPerSec > 0L) {
                String.format(Locale.US, " • %.1f MB/s", rateBytesPerSec / (1024.0 * 1024.0))
            } else {
                ""
            }
            Text(
                text = if (active) {
                    stringResource(R.string.stream_clients_connected, clientCount) + rateText
                } else {
                    stringResource(R.string.stream_waiting_client)
                },
                style = MaterialTheme.typography.labelMedium,
                color = fgColor,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WifiNetworkQrDialog(
    ssid: String,
    password: String,
    onDismiss: () -> Unit,
) {
    val payload = remember(ssid, password) { WifiQrHelper.buildWifiQrPayload(ssid, password) }
    var wifiQrBitmap by remember(payload) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(payload) {
        wifiQrBitmap = withContext(Dispatchers.Default) {
            QrCodeHelper.generateQrBitmap(payload, 512)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.QrCode2, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.stream_wifi_qr_modal_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = stringResource(R.string.stream_wifi_qr_distinct_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                wifiQrBitmap?.let { bmp ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.stream_wifi_qr_cd),
                            modifier = Modifier
                                .size(210.dp)
                                .padding(12.dp)
                                .testTag("stream_wifi_qr_modal_image"),
                        )
                    }
                }

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "SSID: ${ssid.trim()}",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            )
                            Text(
                                text = if (password.isEmpty()) "Security: Open" else "Password: $password",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            )
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.stream_wifi_qr_modal_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("stream_wifi_qr_close_button"),
            ) {
                Text(stringResource(R.string.btn_dismiss))
            }
        },
    )
}

@Composable
private fun CopyableUrlChip(
    label: String,
    url: String,
    testTag: String,
    onCopy: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onCopy)
            .testTag(testTag),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Outlined.BookmarkAdded,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.btn_copy_url),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun openSystemHotspotSettings(context: Activity?) {
    if (context == null) return
    openSystemHotspotSettings(context as android.content.Context)
}

private fun openSystemHotspotSettings(context: android.content.Context) {
    val intents = listOf(
        Intent("android.settings.TETHER_SETTINGS"),
        Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(Settings.ACTION_WIFI_SETTINGS),
    )
    for (intent in intents) {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
        if (ok) return
    }
}
