package com.misterdownloadmanager.android.ui.player

import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.engine.FocusedDownloadProgress
import java.util.Locale

private val FOCUS_SPEED_OPTIONS = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f)

/**
 * Lightweight, zero-animation player screen used strictly during mandatory `MOVIE_FOCUS_MODE`.
 *
 * Design rules:
 * - Zero continuous animation loops, zero wave/glow canvases, zero blur/offscreen layers.
 * - Shows ONLY essential controls: back, title, play/pause, static seek bar, time/duration,
 *   fullscreen/orientation toggle, playback speed, and a flat ~1s download status indicator.
 * - Instant show/hide on tap with zero cross-fade recompositions.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun MovieFocusPlayerScreen(
    player: Player,
    title: String,
    download: DownloadEntity?,
    focusedProgress: FocusedDownloadProgress?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    currentPositionMs: Long,
    durationMs: Long,
    bufferedPositionMs: Long,
    playbackError: String?,
    currentSpeed: Float,
    resizeMode: PlayerResizeMode,
    isInPiPMode: Boolean,
    thermalSeverity: Int,
    onPlayerViewReady: (PlayerView) -> Unit,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleFullscreenResize: () -> Unit,
    onCycleOrientation: () -> Unit,
    onRetryPlayback: () -> Unit,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    val safeDuration = durationMs.coerceAtLeast(0L)
    val sliderFraction = if (isScrubbing) {
        scrubFraction
    } else if (safeDuration > 0L) {
        (currentPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val displayedTimeMs = if (isScrubbing && safeDuration > 0L) {
        (scrubFraction * safeDuration).toLong()
    } else {
        currentPositionMs
    }

    val aspectMode = resizeMode.media3Mode

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (!isInPiPMode) controlsVisible = !controlsVisible
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    this.player = player
                    this.resizeMode = aspectMode
                    onPlayerViewReady(this)
                }
            },
            update = { view ->
                if (view.player !== player) view.player = player
                if (view.resizeMode != aspectMode) view.resizeMode = aspectMode
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (!isInPiPMode && isBuffering && playbackError == null) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Text(
                    text = stringResource(R.string.player_waiting_buffer),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        if (!isInPiPMode && playbackError != null) {
            Surface(
                color = Color(0xE6141414),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = playbackError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                    )
                    TextButton(
                        onClick = onRetryPlayback,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("focus_player_retry_button"),
                    ) {
                        Text(text = stringResource(R.string.btn_retry))
                    }
                }
            }
        }

        if (!isInPiPMode && controlsVisible) {
            // Top static bar: back, title, lightweight download status & thermal badge
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color.Black.copy(alpha = 0.62f))
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("focus_player_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = Color.White,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val dlStatusText = remember(focusedProgress, download?.status) {
                        buildCompactDownloadStatus(focusedProgress, download)
                    }
                    if (dlStatusText != null) {
                        Text(
                            text = dlStatusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.80f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("focus_player_download_status"),
                        )
                    }
                }
                if (thermalSeverity >= PowerManager.THERMAL_STATUS_SEVERE) {
                    Surface(
                        color = Color(0xCC6B2C1A),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.padding(end = 6.dp),
                    ) {
                        Text(
                            text = "THERMAL",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            // Center static play/pause button
            if (playbackError == null && !isBuffering) {
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(64.dp)
                        .background(Color.Black.copy(alpha = 0.62f), CircleShape)
                        .testTag("focus_player_play_pause_center"),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.cd_pause_download else R.string.cd_resume_download,
                        ),
                        tint = Color.White,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }

            // Bottom static bar: flat seek bar + compact timestamp row + essential buttons
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.68f))
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                // Lightweight static download-progress hairline above seek bar when actively downloading
                val dlFraction = remember(focusedProgress) {
                    val p = focusedProgress ?: return@remember -1f
                    if (p.status == DownloadStatus.COMPLETED) return@remember -1f
                    when {
                        p.totalBytes > 0L -> (p.bytesDownloaded.toFloat() / p.totalBytes.toFloat()).coerceIn(0f, 1f)
                        p.segmentsTotal > 0 -> (p.segmentsDone.toFloat() / p.segmentsTotal.toFloat()).coerceIn(0f, 1f)
                        else -> -1f
                    }
                }
                if (dlFraction >= 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(Color.White.copy(alpha = 0.16f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(dlFraction)
                                .height(2.dp)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Slider(
                        value = sliderFraction,
                        onValueChange = { frac ->
                            isScrubbing = true
                            scrubFraction = frac.coerceIn(0f, 1f)
                        },
                        onValueChangeFinished = {
                            if (safeDuration > 0L) {
                                onSeekTo((scrubFraction * safeDuration).toLong())
                            }
                            isScrubbing = false
                        },
                        enabled = safeDuration > 0L,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("focus_player_seek_bar"),
                    )

                    // Compact timestamp row just below the seek bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = formatSimpleDuration(displayedTimeMs),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = Color.White,
                        )
                        val bufLabel = if (bufferedPositionMs > displayedTimeMs + 1000L && safeDuration > 0L) {
                            "Buf ${formatSimpleDuration(bufferedPositionMs)}"
                        } else {
                            ""
                        }
                        if (bufLabel.isNotEmpty()) {
                            Text(
                                text = bufLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = Color.White.copy(alpha = 0.60f),
                            )
                        }
                        Text(
                            text = if (safeDuration > 0L) formatSimpleDuration(safeDuration) else "--:--",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                // Essential controls row only: play/pause, speed, fullscreen/resize, orientation
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier.testTag("focus_player_play_pause"),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(
                                if (isPlaying) R.string.cd_pause_download else R.string.cd_resume_download,
                            ),
                            tint = Color.White,
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = onCycleSpeed,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("focus_player_speed_button"),
                        ) {
                            Text(
                                text = formatSpeedLabel(currentSpeed),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        IconButton(
                            onClick = onCycleOrientation,
                            modifier = Modifier.testTag("focus_player_orientation_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ScreenRotation,
                                contentDescription = stringResource(R.string.player_orient_auto),
                                tint = Color.White,
                            )
                        }
                        IconButton(
                            onClick = onToggleFullscreenResize,
                            modifier = Modifier.testTag("focus_player_fullscreen_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fullscreen,
                                contentDescription = stringResource(resizeMode.labelRes),
                                tint = Color.White,
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun nextFocusSpeed(currentSpeed: Float): Float {
    val idx = FOCUS_SPEED_OPTIONS.indexOfFirst { kotlin.math.abs(it - currentSpeed) < 0.05f }
    return if (idx < 0) 1.0f else FOCUS_SPEED_OPTIONS[(idx + 1) % FOCUS_SPEED_OPTIONS.size]
}

private fun formatSpeedLabel(speed: Float): String {
    return if (speed == speed.toInt().toFloat()) {
        "${speed.toInt()}.0x"
    } else {
        String.format(Locale.US, "%.2fx", speed).trimEnd('0').let {
            if (it.endsWith('.')) "${it}0x" else it
        }
    }
}

private fun formatSimpleDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

internal fun buildCompactDownloadStatus(
    progress: FocusedDownloadProgress?,
    download: DownloadEntity?,
): String? {
    val status = progress?.status ?: download?.status ?: return null
    if (status == DownloadStatus.COMPLETED) return null
    if (status == DownloadStatus.MUXING) return "Finalizing…"
    if (status == DownloadStatus.PAUSED) return "Download paused"
    if (status == DownloadStatus.FAILED) return "Download paused (error)"
    if (status == DownloadStatus.QUEUED) return "Waiting for download…"

    val bytes = progress?.bytesDownloaded ?: download?.bytesDownloaded ?: 0L
    val total = progress?.totalBytes ?: download?.totalBytes ?: -1L
    val speed = progress?.speedBytesPerSec ?: download?.speedBytesPerSec ?: 0L
    val segDone = progress?.segmentsDone ?: download?.segmentsDone ?: 0
    val segTotal = progress?.segmentsTotal ?: download?.segmentsTotal ?: 0

    val pct = when {
        total > 0L -> ((bytes * 100L) / total).coerceIn(0L, 100L).toInt()
        segTotal > 0 -> ((segDone * 100) / segTotal).coerceIn(0, 100)
        else -> -1
    }
    val speedText = if (speed > 0L) {
        val mbps = speed / (1024.0 * 1024.0)
        if (mbps >= 0.1) {
            String.format(Locale.US, "%.1f MB/s", mbps)
        } else {
            "${speed / 1024L} KB/s"
        }
    } else {
        null
    }
    return buildString {
        append("Downloading")
        if (pct >= 0) append(" $pct%")
        if (speedText != null) append(" • $speedText")
    }
}
