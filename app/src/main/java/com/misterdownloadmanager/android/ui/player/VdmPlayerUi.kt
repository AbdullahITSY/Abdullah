package com.misterdownloadmanager.android.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.Brightness6
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class DragGestureAxis { NONE, HORIZONTAL_SEEK, LEFT_BRIGHTNESS, RIGHT_VOLUME }

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VdmProPlayerScreen(
    player: ExoPlayer,
    title: String,
    download: DownloadEntity?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    currentPositionMs: Long,
    durationMs: Long,
    bufferedPositionMs: Long,
    playbackError: String?,
    currentSpeed: Float,
    resizeMode: PlayerResizeMode,
    orientationMode: PlayerOrientationMode,
    pipSupported: Boolean,
    isInPiPMode: Boolean,
    externalSubtitleName: String?,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onSetSpeed: (Float) -> Unit,
    onCycleResizeMode: () -> Unit,
    onCycleOrientation: () -> Unit,
    onEnterPiP: () -> Unit,
    onOpenExternally: () -> Unit,
    onLoadExternalSubtitle: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var showUnlockPill by remember { mutableStateOf(false) }
    var showLiveBanner by remember { mutableStateOf(true) }
    var expandLiveDetails by remember { mutableStateOf(false) }

    // Dialog states
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showAudioDialog by remember { mutableStateOf(false) }
    var showSubtitleDialog by remember { mutableStateOf(false) }

    // Gesture HUD states
    var speedBoostActive by remember { mutableStateOf(false) }
    var savedSpeedBeforeBoost by remember { mutableFloatStateOf(1.0f) }

    var brightnessHudPercent by remember { mutableIntStateOf(-1) }
    var volumeHudPercent by remember { mutableIntStateOf(-1) }
    var seekPreviewTargetMs by remember { mutableLongStateOf(-1L) }
    var seekPreviewDeltaMs by remember { mutableLongStateOf(0L) }
    var doubleTapFeedbackText by remember { mutableStateOf<String?>(null) }
    var doubleTapFeedbackRight by remember { mutableStateOf(true) }

    // Scrubbing state for Slider
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }

    // Auto-hide controls while playing
    LaunchedEffect(controlsVisible, isPlaying, isScrubbing, showSpeedDialog, showAudioDialog, showSubtitleDialog, isLocked) {
        if (controlsVisible && isPlaying && !isScrubbing && !showSpeedDialog && !showAudioDialog && !showSubtitleDialog && !isLocked) {
            delay(4000L)
            controlsVisible = false
        }
    }

    LaunchedEffect(showUnlockPill) {
        if (showUnlockPill) {
            delay(2500L)
            showUnlockPill = false
        }
    }

    LaunchedEffect(doubleTapFeedbackText) {
        if (doubleTapFeedbackText != null) {
            delay(750L)
            doubleTapFeedbackText = null
        }
    }

    val safeDurationMs = durationMs.coerceAtLeast(0L)
    val effectivePosMs = if (isScrubbing) scrubPosMs else currentPositionMs.coerceAtLeast(0L)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        // Video Surface (Media3 PlayerView with SubtitleView + Hardware Resize)
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            val viewModifier = if (resizeMode == PlayerResizeMode.RATIO_16_9) {
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
            } else {
                Modifier.fillMaxSize()
            }
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        keepScreenOn = true
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        this.player = player
                        this.resizeMode = resizeMode.media3Mode
                    }
                },
                update = { view ->
                    if (view.player !== player) {
                        view.player = player
                    }
                    view.resizeMode = resizeMode.media3Mode
                },
                modifier = viewModifier,
            )
        }

        // Gesture Layer (disabled in PiP)
        if (!isInPiPMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(isLocked, widthPx) {
                        detectTapGestures(
                            onPress = {
                                val released = try {
                                    tryAwaitRelease()
                                } finally {
                                    if (speedBoostActive) {
                                        speedBoostActive = false
                                        onSetSpeed(savedSpeedBeforeBoost)
                                    }
                                }
                                if (!released && speedBoostActive) {
                                    speedBoostActive = false
                                    onSetSpeed(savedSpeedBeforeBoost)
                                }
                            },
                            onTap = {
                                if (isLocked) {
                                    showUnlockPill = !showUnlockPill
                                } else {
                                    controlsVisible = !controlsVisible
                                }
                            },
                            onDoubleTap = { offset ->
                                if (isLocked) return@detectTapGestures
                                val xFrac = offset.x / widthPx
                                when {
                                    xFrac < 0.35f -> {
                                        onSeekBy(-10_000L)
                                        doubleTapFeedbackRight = false
                                        doubleTapFeedbackText = "-10s"
                                    }
                                    xFrac > 0.65f -> {
                                        onSeekBy(10_000L)
                                        doubleTapFeedbackRight = true
                                        doubleTapFeedbackText = "+10s"
                                    }
                                    else -> {
                                        onTogglePlayPause()
                                        controlsVisible = true
                                    }
                                }
                            },
                            onLongPress = {
                                if (isLocked) return@detectTapGestures
                                savedSpeedBeforeBoost = currentSpeed
                                speedBoostActive = true
                                onSetSpeed(2.0f)
                            },
                        )
                    }
                    .pointerInput(isLocked, widthPx, heightPx, safeDurationMs) {
                        if (isLocked) return@pointerInput
                        var axis = DragGestureAxis.NONE
                        var dragStartX = 0f
                        var totalDx = 0f
                        var totalDy = 0f
                        var startBrightness = 0.5f
                        var startVolumeFrac = 0.5f
                        var startSeekMs = 0L

                        detectDragGestures(
                            onDragStart = { startOffset ->
                                axis = DragGestureAxis.NONE
                                dragStartX = startOffset.x
                                totalDx = 0f
                                totalDy = 0f
                                startBrightness = readCurrentBrightness(context, activity)
                                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                startVolumeFrac = curVol.toFloat() / maxVol.toFloat()
                                startSeekMs = player.currentPosition.coerceAtLeast(0L)
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                totalDx += dragAmount.x
                                totalDy += dragAmount.y
                                if (axis == DragGestureAxis.NONE && (abs(totalDx) > 12f || abs(totalDy) > 12f)) {
                                    axis = when {
                                        abs(totalDx) > abs(totalDy) -> DragGestureAxis.HORIZONTAL_SEEK
                                        dragStartX < widthPx * 0.5f -> DragGestureAxis.LEFT_BRIGHTNESS
                                        else -> DragGestureAxis.RIGHT_VOLUME
                                    }
                                }
                                when (axis) {
                                    DragGestureAxis.LEFT_BRIGHTNESS -> {
                                        val delta = -totalDy / (heightPx * 0.7f)
                                        val next = (startBrightness + delta).coerceIn(0.02f, 1.0f)
                                        applyWindowBrightness(activity, next)
                                        brightnessHudPercent = (next * 100f).roundToInt().coerceIn(1, 100)
                                    }
                                    DragGestureAxis.RIGHT_VOLUME -> {
                                        val delta = -totalDy / (heightPx * 0.7f)
                                        val nextFrac = (startVolumeFrac + delta).coerceIn(0f, 1f)
                                        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                        val targetVol = (nextFrac * maxVol).roundToInt().coerceIn(0, maxVol)
                                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                        volumeHudPercent = (nextFrac * 100f).roundToInt().coerceIn(0, 100)
                                    }
                                    DragGestureAxis.HORIZONTAL_SEEK -> {
                                        val spanMs = if (safeDurationMs in 1L..90_000L) safeDurationMs.toFloat() else 90_000f
                                        val rawDeltaMs = ((totalDx / widthPx) * spanMs).toLong()
                                        val target = if (safeDurationMs > 0L) {
                                            (startSeekMs + rawDeltaMs).coerceIn(0L, safeDurationMs)
                                        } else {
                                            (startSeekMs + rawDeltaMs).coerceAtLeast(0L)
                                        }
                                        seekPreviewDeltaMs = target - startSeekMs
                                        seekPreviewTargetMs = target
                                    }
                                    DragGestureAxis.NONE -> Unit
                                }
                            },
                            onDragEnd = {
                                if (axis == DragGestureAxis.HORIZONTAL_SEEK && seekPreviewTargetMs >= 0L) {
                                    onSeekTo(seekPreviewTargetMs)
                                }
                                axis = DragGestureAxis.NONE
                                brightnessHudPercent = -1
                                volumeHudPercent = -1
                                seekPreviewTargetMs = -1L
                            },
                            onDragCancel = {
                                axis = DragGestureAxis.NONE
                                brightnessHudPercent = -1
                                volumeHudPercent = -1
                                seekPreviewTargetMs = -1L
                            },
                        )
                    },
            )
        }

        // Center Buffering / Playback Error
        if (isBuffering && playbackError == null && !isInPiPMode) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (!playbackError.isNullOrBlank() && !isInPiPMode) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xD91A1C22),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = playbackError,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable(onClick = onOpenExternally),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.player_open_external),
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        // Speed 2x Long-press Pill
        AnimatedVisibility(
            visible = speedBoostActive && !isInPiPMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = 16.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xCC000000),
            ) {
                Text(
                    text = stringResource(R.string.player_speed_2x_active),
                    color = Color(0xFF57CC5A),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        // Gesture HUD: Brightness
        if (brightnessHudPercent >= 0 && !isInPiPMode) {
            GestureMeterHud(
                icon = Icons.Outlined.Brightness6,
                label = "${brightnessHudPercent}%",
                fraction = brightnessHudPercent / 100f,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Gesture HUD: Volume
        if (volumeHudPercent >= 0 && !isInPiPMode) {
            GestureMeterHud(
                icon = Icons.AutoMirrored.Outlined.VolumeUp,
                label = "${volumeHudPercent}%",
                fraction = volumeHudPercent / 100f,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Gesture HUD: Horizontal Seek Preview
        if (seekPreviewTargetMs >= 0L && !isInPiPMode) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xCC000000),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = PlayerHelper.formatTimestamp(seekPreviewTargetMs),
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = PlayerHelper.formatSeekDelta(seekPreviewDeltaMs),
                        color = Color(0xFF57CC5A),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // Double-Tap Seek Badge
        AnimatedVisibility(
            visible = doubleTapFeedbackText != null && !isInPiPMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (doubleTapFeedbackRight) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 42.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xB3000000),
            ) {
                Text(
                    text = doubleTapFeedbackText.orEmpty(),
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                )
            }
        }

        // Locked Screen Unlock Button
        AnimatedVisibility(
            visible = isLocked && showUnlockPill && !isInPiPMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(start = 16.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xCC000000),
                modifier = Modifier.testTag("player_unlock_button"),
            ) {
                IconButton(
                    onClick = {
                        isLocked = false
                        showUnlockPill = false
                        controlsVisible = true
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = stringResource(R.string.player_unlock_screen),
                        tint = Color.White,
                    )
                }
            }
        }

        // Main HUD Overlay Controls (Hidden in PiP or when locked)
        AnimatedVisibility(
            visible = controlsVisible && !isLocked && !isInPiPMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Scrim + Header
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xD9000000), Color.Transparent),
                            ),
                        )
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("player_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.btn_cancel),
                                tint = Color.White,
                            )
                        }
                        Text(
                            text = title,
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onOpenExternally,
                            modifier = Modifier.testTag("player_external_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                contentDescription = stringResource(R.string.player_open_external),
                                tint = Color.White,
                            )
                        }
                        if (pipSupported) {
                            IconButton(
                                onClick = onEnterPiP,
                                modifier = Modifier.testTag("player_pip_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PictureInPictureAlt,
                                    contentDescription = stringResource(R.string.player_pip),
                                    tint = Color.White,
                                )
                            }
                        }
                    }

                    // Toggleable Live Download Telemetry Pill
                    if (download != null && download.status != DownloadStatus.COMPLETED) {
                        LiveDownloadOverlayRow(
                            download = download,
                            visible = showLiveBanner,
                            expanded = expandLiveDetails,
                            onToggleVisible = { showLiveBanner = !showLiveBanner },
                            onToggleExpanded = { expandLiveDetails = !expandLiveDetails },
                        )
                    }
                }

                // Center Play / Rewind / Forward Controls
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0x88000000),
                        ) {
                            IconButton(
                                onClick = { onSeekBy(-10_000L) },
                                modifier = Modifier.testTag("player_rewind_10_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Replay10,
                                    contentDescription = stringResource(R.string.player_rewind_10),
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = Color(0xB3000000),
                        ) {
                            IconButton(
                                onClick = onTogglePlayPause,
                                modifier = Modifier
                                    .size(64.dp)
                                    .testTag("player_play_pause_button"),
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(
                                        if (isPlaying) R.string.btn_pause else R.string.btn_play_file,
                                    ),
                                    tint = Color.White,
                                    modifier = Modifier.size(38.dp),
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = Color(0x88000000),
                        ) {
                            IconButton(
                                onClick = { onSeekBy(10_000L) },
                                modifier = Modifier.testTag("player_forward_10_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Forward10,
                                    contentDescription = stringResource(R.string.player_forward_10),
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }
                    }
                }

                // Bottom Scrim: Seek Bar + Action Strip
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xE6000000)),
                            ),
                        )
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = PlayerHelper.formatTimestamp(effectivePosMs),
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Slider(
                                value = if (safeDurationMs > 0L) {
                                    (effectivePosMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
                                } else 0f,
                                onValueChange = { fraction ->
                                    if (safeDurationMs > 0L) {
                                        isScrubbing = true
                                        scrubPosMs = (fraction * safeDurationMs).toLong()
                                    }
                                },
                                onValueChangeFinished = {
                                    if (safeDurationMs > 0L) {
                                        onSeekTo(scrubPosMs)
                                    }
                                    isScrubbing = false
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = Color(0xFF57CC5A),
                                    activeTrackColor = Color(0xFF57CC5A),
                                    inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp)
                                    .testTag("player_seek_slider"),
                            )
                            Text(
                                text = if (safeDurationMs > 0L) PlayerHelper.formatTimestamp(safeDurationMs) else "--:--",
                                color = Color.White.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }

                    // Bottom Feature Chips Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerControlChip(
                            icon = Icons.Outlined.LockOpen,
                            label = stringResource(R.string.player_lock),
                            onClick = {
                                isLocked = true
                                controlsVisible = false
                                showUnlockPill = true
                            },
                            testTag = "player_lock_button",
                        )
                        PlayerControlChip(
                            icon = Icons.Outlined.ScreenRotation,
                            label = stringResource(orientationMode.labelRes),
                            onClick = onCycleOrientation,
                            testTag = "player_orientation_button",
                        )
                        PlayerControlChip(
                            icon = Icons.Outlined.Speed,
                            label = String.format(Locale.US, "%.2gx", currentSpeed),
                            onClick = { showSpeedDialog = true },
                            testTag = "player_speed_button",
                        )
                        PlayerControlChip(
                            icon = Icons.Outlined.AspectRatio,
                            label = stringResource(resizeMode.labelRes),
                            onClick = onCycleResizeMode,
                            testTag = "player_aspect_button",
                        )
                        PlayerControlChip(
                            icon = Icons.Outlined.Audiotrack,
                            label = stringResource(R.string.player_audio),
                            onClick = { showAudioDialog = true },
                            testTag = "player_audio_button",
                        )
                        PlayerControlChip(
                            icon = Icons.Outlined.Subtitles,
                            label = stringResource(R.string.player_subtitles),
                            onClick = { showSubtitleDialog = true },
                            testTag = "player_subtitles_button",
                        )
                    }
                }
            }
        }
    }

    if (showSpeedDialog) {
        SpeedSelectorDialog(
            currentSpeed = currentSpeed,
            onSelectSpeed = onSetSpeed,
            onDismiss = { showSpeedDialog = false },
        )
    }

    if (showAudioDialog) {
        val audioTracks = remember(player.currentTracks) {
            PlayerHelper.extractTracks(player.currentTracks, C.TRACK_TYPE_AUDIO)
        }
        AudioTrackDialog(
            tracks = audioTracks,
            onSelectTrack = { track ->
                PlayerHelper.selectTrack(player, C.TRACK_TYPE_AUDIO, track.groupIndex, track.trackIndex)
            },
            onDismiss = { showAudioDialog = false },
        )
    }

    if (showSubtitleDialog) {
        val textTracks = remember(player.currentTracks) {
            PlayerHelper.extractTracks(player.currentTracks, C.TRACK_TYPE_TEXT)
        }
        val subsDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        SubtitleTrackDialog(
            tracks = textTracks,
            subtitlesDisabled = subsDisabled,
            externalSubtitleName = externalSubtitleName,
            onDisableSubtitles = { PlayerHelper.disableTrackType(player, C.TRACK_TYPE_TEXT) },
            onSelectTrack = { track ->
                PlayerHelper.selectTrack(player, C.TRACK_TYPE_TEXT, track.groupIndex, track.trackIndex)
            },
            onLoadExternalSubtitle = onLoadExternalSubtitle,
            onDismiss = { showSubtitleDialog = false },
        )
    }
}

@Composable
private fun LiveDownloadOverlayRow(
    download: DownloadEntity,
    visible: Boolean,
    expanded: Boolean,
    onToggleVisible: () -> Unit,
    onToggleExpanded: () -> Unit,
) {
    val pct = when {
        download.streamKind == StreamKind.HLS_M3U8 && download.segmentsTotal > 0 ->
            ((download.segmentsDone * 100f) / download.segmentsTotal).toInt().coerceIn(0, 100)
        download.totalBytes > 0L ->
            ((download.bytesDownloaded * 100f) / download.totalBytes).toInt().coerceIn(0, 100)
        else -> null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (visible) Color(0xAA0C1A33) else Color(0x66000000),
            modifier = Modifier
                .heightIn(min = 36.dp)
                .clickable(onClick = if (visible) onToggleExpanded else onToggleVisible),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            color = when (download.status) {
                                DownloadStatus.RUNNING, DownloadStatus.MUXING -> Color(0xFF57CC5A)
                                DownloadStatus.PAUSED -> Color(0xFFF2C46B)
                                else -> Color(0xFFFFB4AB)
                            },
                            shape = CircleShape,
                        ),
                )
                if (!visible) {
                    Text(
                        text = stringResource(R.string.player_show_live_status),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                    )
                } else {
                    val summary = buildString {
                        append(stringResource(R.string.player_live_badge))
                        if (pct != null) append(" • $pct%")
                        if (download.status == DownloadStatus.RUNNING && download.speedBytesPerSec > 0L) {
                            append(" • ${HttpHeaderClient.formatSpeed(download.speedBytesPerSec)}")
                        }
                        if (expanded) {
                            append(" • ${HttpHeaderClient.formatBytes(download.bytesDownloaded)}")
                            if (download.streamKind == StreamKind.HLS_M3U8 && download.segmentsTotal > 0) {
                                append(" (${download.segmentsDone}/${download.segmentsTotal})")
                            }
                        }
                    }
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = summary,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        if (visible) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0x66000000),
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .clickable(onClick = onToggleVisible),
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.player_hide),
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerControlChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    testTag: String,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0x66FFFFFF).copy(alpha = 0.16f),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun GestureMeterHud(
    icon: ImageVector,
    label: String,
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xCC000000),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .width(150.dp)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(28.dp),
            )
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                color = Color(0xFF57CC5A),
                trackColor = Color.White.copy(alpha = 0.25f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
            Text(
                text = label,
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private fun readCurrentBrightness(context: Context, activity: Activity?): Float {
    val winBrightness = activity?.window?.attributes?.screenBrightness ?: -1f
    if (winBrightness in 0f..1f) return winBrightness
    val sys = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
    }.getOrDefault(0.5f)
    return sys.coerceIn(0.05f, 1f)
}

private fun applyWindowBrightness(activity: Activity?, brightness: Float) {
    val window = activity?.window ?: return
    val lp = window.attributes
    lp.screenBrightness = brightness.coerceIn(0.02f, 1.0f)
    window.attributes = lp
}
