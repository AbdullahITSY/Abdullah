package com.misterdownloadmanager.android.ui.player

import android.app.Activity
import android.content.Context
import android.graphics.Color as AndroidColor
import android.media.AudioManager
import android.provider.Settings
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.Brightness6
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Crop169
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.ui.VdmTransparentProgressBar
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.engine.CapturedScreenshot
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class DragGestureAxis { NONE, HORIZONTAL_SEEK, LEFT_BRIGHTNESS, RIGHT_VOLUME }

private val PillGlassColor = VdmLiquidGlassTokens.GlassBg
private val PillGlassBorder = VdmLiquidGlassTokens.GlassBorder
private val VdmEmerald = VdmLiquidGlassTokens.AccentEmerald

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VdmProPlayerScreen(
    player: ExoPlayer,
    title: String,
    download: DownloadEntity?,
    activeTargetPath: String?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    currentPositionMs: Long,
    durationMs: Long,
    bufferedPositionMs: Long,
    cues: List<Cue>,
    playbackError: String?,
    currentSpeed: Float,
    resizeMode: PlayerResizeMode,
    orientationMode: PlayerOrientationMode,
    pipSupported: Boolean,
    isInPiPMode: Boolean,
    externalSubtitleName: String?,
    subtitleOffsetMs: Long,
    volumeBoostPercent: Int,
    volumeBoostSupported: Boolean,
    dspState: AudioDspState = AudioDspState(),
    batteryPercent: Int = -1,
    batteryCharging: Boolean = false,
    onDspChange: (AudioDspState) -> Unit = {},
    sleepTimerOption: SleepTimerOption,
    sleepTimerRemainingMs: Long,
    burnedInScaleEnabled: Boolean,
    usingSoftwareDecoder: Boolean,
    statusChipMessage: String?,
    screenshotToast: CapturedScreenshot?,
    onPlayerViewReady: (PlayerView) -> Unit,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekPastBufferEdge: () -> Unit,
    onSetSpeed: (Float) -> Unit,
    onCycleResizeMode: () -> Unit,
    onCycleOrientation: () -> Unit,
    onEnterPiP: () -> Unit,
    onTakeScreenshot: () -> Unit,
    onStreamToLaptop: () -> Unit,
    onOpenExternally: () -> Unit,
    onLoadExternalSubtitle: () -> Unit,
    onAdjustSubtitleOffset: (Long) -> Unit,
    onResetSubtitleOffset: () -> Unit,
    onVolumeBoostChange: (Int) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onToggleBurnedInScale: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val density = LocalDensity.current
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var showUnlockPill by remember { mutableStateOf(false) }
    var expandLiveDetails by remember { mutableStateOf(false) }
    var overflowMenuOpen by remember { mutableStateOf(false) }

    // Dialog states
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showAudioDialog by remember { mutableStateOf(false) }
    var showSubtitleDialog by remember { mutableStateOf(false) }
    var showSubtitleSyncDialog by remember { mutableStateOf(false) }
    var showVolumeBoostDialog by remember { mutableStateOf(false) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var showMediaInfoDialog by remember { mutableStateOf(false) }
    var showProAudioDrawer by remember { mutableStateOf(false) }

    // Gesture HUD states
    var speedBoostActive by remember { mutableStateOf(false) }
    var savedSpeedBeforeBoost by remember { mutableFloatStateOf(1.0f) }

    var brightnessHudPercent by remember { mutableIntStateOf(-1) }
    var volumeHudPercent by remember { mutableIntStateOf(-1) }
    var seekPreviewTargetMs by remember { mutableLongStateOf(-1L) }
    var seekPreviewDeltaMs by remember { mutableLongStateOf(0L) }
    var doubleTapFeedbackText by remember { mutableStateOf<String?>(null) }
    var doubleTapFeedbackRight by remember { mutableStateOf(true) }

    // Scrubbing state
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }

    // Runtime height measurement of bottom controls bar (seek row + bottom pills + bottom inset)
    var measuredBottomControlsHeightPx by remember { mutableIntStateOf(0) }

    // Persistent controls toggle: single tap toggles controls ON/OFF indefinitely (no forced auto-hide)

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
    val maxSeekableEdgeMs = remember(safeDurationMs, bufferedPositionMs, download) {
        PlayerHelper.resolveMaxSeekableEdgeMs(safeDurationMs, bufferedPositionMs, download)
    }
    val effectivePosMs = if (isScrubbing) scrubPosMs else currentPositionMs.coerceAtLeast(0L)

    val subsDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    val hasSelectedTextTrack = remember(player.currentTracks, subsDisabled) {
        !subsDisabled && PlayerHelper.extractTracks(player.currentTracks, C.TRACK_TYPE_TEXT).any { it.selected }
    }
    val hasActiveSoftSubtitle = !subsDisabled && (hasSelectedTextTrack || cues.isNotEmpty())

    val navBarBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val measuredBottomDp = with(density) { measuredBottomControlsHeightPx.toDp() }
    val targetSubtitleBottomDp = if (controlsVisible && !isLocked && !isInPiPMode && measuredBottomDp > 0.dp) {
        measuredBottomDp + 6.dp
    } else {
        navBarBottomDp + 18.dp
    }
    val animatedSubtitleBottomDp by animateDpAsState(
        targetValue = targetSubtitleBottomDp,
        animationSpec = tween(durationMillis = 200),
        label = "subtitle_bottom_offset",
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(VdmLiquidGlassTokens.BgObsidian),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        // 1. Video Surface (stationary 100% viewport so controls/play/seek never shrink or shift the frame)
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
                        keepScreenOn = isPlaying
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        subtitleView?.visibility = View.GONE
                        this.player = player
                        this.resizeMode = resizeMode.media3Mode
                        onPlayerViewReady(this)
                    }
                },
                update = { view ->
                    if (view.player !== player) {
                        view.player = player
                    }
                    view.resizeMode = resizeMode.media3Mode
                    view.keepScreenOn = isPlaying
                    view.subtitleView?.visibility = View.GONE
                    onPlayerViewReady(view)
                },
                modifier = viewModifier,
            )
        }

        // 2. Gesture Layer (disabled in PiP)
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
                    .pointerInput(isLocked, widthPx, heightPx, safeDurationMs, maxSeekableEdgeMs) {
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
                                        val cap = if (download != null && download.status != DownloadStatus.COMPLETED && maxSeekableEdgeMs > 0L) {
                                            maxSeekableEdgeMs
                                        } else {
                                            safeDurationMs
                                        }
                                        val target = if (cap > 0L) {
                                            (startSeekMs + rawDeltaMs).coerceIn(0L, cap)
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

        // 3. Dedicated Soft SubtitleView (dynamically lifted smoothly above measured bottom controls height)
        AndroidView(
            factory = { ctx ->
                SubtitleView(ctx).apply {
                    setApplyEmbeddedStyles(true)
                    setApplyEmbeddedFontSizes(false)
                    setFractionalTextSize(if (isInPiPMode) 0.08f else 0.056f)
                    setStyle(
                        CaptionStyleCompat(
                            AndroidColor.WHITE,
                            AndroidColor.TRANSPARENT,
                            AndroidColor.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                            AndroidColor.BLACK,
                            null,
                        ),
                    )
                    setCues(cues)
                }
            },
            update = { view ->
                view.setFractionalTextSize(if (isInPiPMode) 0.08f else 0.056f)
                view.setCues(cues)
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = if (isInPiPMode) 6.dp else animatedSubtitleBottomDp),
        )

        // 4. Center Buffering / Playback Error
        if (isBuffering && playbackError == null && !isInPiPMode) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (!playbackError.isNullOrBlank() && !isInPiPMode) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = PillGlassColor,
                border = PillGlassBorder,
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
                        shape = RoundedCornerShape(999.dp),
                        color = VdmEmerald,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable(onClick = onOpenExternally),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.player_open_external),
                                color = Color.Black,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        // 5. Status / Buffer Clamp / Aspect / 2x Speed Pill
        AnimatedVisibility(
            visible = (speedBoostActive || !statusChipMessage.isNullOrBlank()) && !isInPiPMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = 64.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = PillGlassColor,
                border = PillGlassBorder,
            ) {
                Text(
                    text = if (speedBoostActive) stringResource(R.string.player_speed_2x_active) else statusChipMessage.orEmpty(),
                    color = if (speedBoostActive) VdmEmerald else Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        // 6. Floating Screenshot Preview Toast
        AnimatedVisibility(
            visible = screenshotToast != null && !isInPiPMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = 64.dp),
        ) {
            screenshotToast?.let { snap ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = PillGlassColor,
                    border = PillGlassBorder,
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Image(
                            bitmap = snap.previewBitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.player_screenshot),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 64.dp, height = 40.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Column {
                            Text(
                                text = stringResource(R.string.player_screenshot_saved),
                                color = VdmEmerald,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = snap.displayName,
                                color = Color.White.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                        }
                    }
                }
            }
        }

        // 7. Gesture HUDs
        if (brightnessHudPercent >= 0 && !isInPiPMode) {
            GestureMeterHud(
                icon = Icons.Outlined.Brightness6,
                label = "$brightnessHudPercent%",
                fraction = brightnessHudPercent / 100f,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (volumeHudPercent >= 0 && !isInPiPMode) {
            GestureMeterHud(
                icon = Icons.AutoMirrored.Outlined.VolumeUp,
                label = "$volumeHudPercent%",
                fraction = volumeHudPercent / 100f,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (seekPreviewTargetMs >= 0L && !isInPiPMode) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = PillGlassColor,
                border = PillGlassBorder,
                modifier = Modifier.align(Alignment.Center),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = PlayerHelper.formatTimestamp(seekPreviewTargetMs),
                            color = Color.White,
                            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = PlayerHelper.formatSeekDelta(seekPreviewDeltaMs),
                            color = VdmEmerald,
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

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
                color = PillGlassColor,
                border = PillGlassBorder,
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = doubleTapFeedbackText.orEmpty(),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    )
                }
            }
        }

        // 8. Screen Lock Unlock Pill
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
                color = PillGlassColor,
                border = PillGlassBorder,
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
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = stringResource(R.string.player_unlock_screen),
                        tint = Color.White,
                    )
                }
            }
        }

        // 9. Floating-Pill Cinema Controls (Matching Reference Screenshot + Phase 1 Decisions)
        AnimatedVisibility(
            visible = controlsVisible && !isLocked && !isInPiPMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // TOP ROW: Compact Left Pill (Back + Title + Collapsible LIVE badge) & Right Pill (Cast, CC, Overflow)
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Top-Left Compact Pill
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = PillGlassColor,
                        border = PillGlassBorder,
                        modifier = Modifier.weight(1f, fill = false),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 12.dp),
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
                            VdmBadgeChip()
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = title,
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (batteryPercent >= 0) {
                                Spacer(Modifier.width(8.dp))
                                BatteryStatusGlassChip(
                                    percent = batteryPercent,
                                    isCharging = batteryCharging,
                                )
                            }
                            if (download != null && download.status != DownloadStatus.COMPLETED) {
                                Spacer(Modifier.width(8.dp))
                                CompactLiveBadge(
                                    download = download,
                                    expanded = expandLiveDetails,
                                    onClick = { expandLiveDetails = !expandLiveDetails },
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(10.dp))

                    // Top-Right Floating Pill: Cast/SmartView, CC, Overflow
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = PillGlassColor,
                        border = PillGlassBorder,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        ) {
                            IconButton(
                                onClick = { showProAudioDrawer = true },
                                modifier = Modifier.testTag("player_dsp_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Tune,
                                    contentDescription = stringResource(R.string.dsp_drawer_title),
                                    tint = if (dspState.atmosEnabled) VdmLiquidGlassTokens.AccentEmerald else Color.White,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            IconButton(
                                onClick = onStreamToLaptop,
                                modifier = Modifier.testTag("player_stream_laptop_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Cast,
                                    contentDescription = stringResource(R.string.stream_to_laptop),
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(CircleShape)
                                    .clickable { showSubtitleDialog = true }
                                    .padding(horizontal = 10.dp, vertical = 10.dp)
                                    .testTag("player_cc_button"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "CC",
                                    color = if (hasActiveSoftSubtitle) VdmEmerald else Color.White,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Box {
                                IconButton(
                                    onClick = { overflowMenuOpen = true },
                                    modifier = Modifier.testTag("player_more_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.MoreVert,
                                        contentDescription = stringResource(R.string.cd_item_actions),
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                                DropdownMenu(
                                    expanded = overflowMenuOpen,
                                    onDismissRequest = { overflowMenuOpen = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.dsp_drawer_title)) },
                                        leadingIcon = { Icon(Icons.Outlined.Tune, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            showProAudioDrawer = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.player_audio_tracks_title)) },
                                        leadingIcon = { Icon(Icons.Outlined.Audiotrack, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            showAudioDialog = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.player_subtitles_title)) },
                                        leadingIcon = { Icon(Icons.Outlined.Subtitles, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            showSubtitleDialog = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text("${stringResource(R.string.player_subtitle_sync)} (${PlayerHelper.formatSubtitleOffset(subtitleOffsetMs)})")
                                        },
                                        leadingIcon = { Icon(Icons.Outlined.Sync, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            showSubtitleSyncDialog = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("${stringResource(R.string.player_volume_boost)} ($volumeBoostPercent%)") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            showVolumeBoostDialog = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            val label = if (sleepTimerOption == SleepTimerOption.OFF) {
                                                stringResource(R.string.player_sleep_timer)
                                            } else {
                                                "${stringResource(R.string.player_sleep_timer)} • ${stringResource(sleepTimerOption.labelRes)}"
                                            }
                                            Text(label)
                                        },
                                        leadingIcon = { Icon(Icons.Outlined.Timer, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            showSleepTimerDialog = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.stream_to_laptop)) },
                                        leadingIcon = { Icon(Icons.Outlined.Cast, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            onStreamToLaptop()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.player_open_external)) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            onOpenExternally()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.player_media_info)) },
                                        leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            showMediaInfoDialog = true
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // CENTER CONTROLS: -10s, Large Circular Play/Pause, +10s
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = PillGlassColor,
                            border = PillGlassBorder,
                        ) {
                            IconButton(
                                onClick = { onSeekBy(-10_000L) },
                                modifier = Modifier.testTag("player_rewind_10_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Replay10,
                                    contentDescription = stringResource(R.string.player_rewind_10),
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = PillGlassColor,
                            border = PillGlassBorder,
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
                                    modifier = Modifier.size(36.dp),
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = PillGlassColor,
                            border = PillGlassBorder,
                        ) {
                            IconButton(
                                onClick = { onSeekBy(10_000L) },
                                modifier = Modifier.testTag("player_forward_10_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Forward10,
                                    contentDescription = stringResource(R.string.player_forward_10),
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                    }
                }

                // BOTTOM CONTROLS (Measured dynamically for zero subtitle collision!)
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .onSizeChanged { measuredBottomControlsHeightPx = it.height }
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                        )
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 90%-width 100% transparent vdm1.html seek bar floating directly over video
                    // with compact LTR timestamps row directly below (zero background box/pill/scrim)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val seekPct = if (safeDurationMs > 0L) {
                                ((effectivePosMs.toDouble() / safeDurationMs.toDouble()) * 100.0).toFloat().coerceIn(0f, 100f)
                            } else 0f
                            val isLiveIncomplete = download != null && download.status != DownloadStatus.COMPLETED
                            VdmTransparentProgressBar(
                                progressPercent = seekPct,
                                isActive = isPlaying,
                                interactive = safeDurationMs > 0L,
                                onSeekRatio = { ratio, finished ->
                                    if (safeDurationMs <= 0L) return@VdmTransparentProgressBar
                                    val requestedMs = (ratio.toDouble() * safeDurationMs.toDouble()).toLong().coerceIn(0L, safeDurationMs)
                                    val clampedMs = if (isLiveIncomplete && maxSeekableEdgeMs > 0L && requestedMs > maxSeekableEdgeMs) {
                                        onSeekPastBufferEdge()
                                        maxSeekableEdgeMs
                                    } else {
                                        requestedMs
                                    }
                                    if (finished) {
                                        isScrubbing = false
                                        onSeekTo(clampedMs)
                                    } else {
                                        isScrubbing = true
                                        scrubPosMs = clampedMs
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth(0.90f)
                                    .testTag("player_seek_slider"),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(0.90f),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = PlayerHelper.formatTimestamp(effectivePosMs),
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = if (safeDurationMs > 0L) PlayerHelper.formatTimestamp(safeDurationMs) else "--:--",
                                    color = Color.White.copy(alpha = 0.88f),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    // Bottom Floating Pills Row: Left = Screenshot ONLY; Right = Aspect, PiP, Speed, Rotation, Lock
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Bottom-Left Pill: Screenshot ONLY (no GIF button)
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = PillGlassColor,
                            border = PillGlassBorder,
                        ) {
                            IconButton(
                                onClick = onTakeScreenshot,
                                modifier = Modifier.testTag("player_screenshot_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PhotoCamera,
                                    contentDescription = stringResource(R.string.player_screenshot),
                                    tint = Color.White,
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }

                        // Bottom-Right Pill: Aspect Ratio, PiP, Speed, Rotation, Lock
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = PillGlassColor,
                            border = PillGlassBorder,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            ) {
                                IconButton(
                                    onClick = onCycleResizeMode,
                                    modifier = Modifier.testTag("player_aspect_button"),
                                ) {
                                    val aspectIcon = when (resizeMode) {
                                        PlayerResizeMode.FIT -> Icons.Rounded.FitScreen
                                        PlayerResizeMode.FILL -> Icons.Rounded.Fullscreen
                                        PlayerResizeMode.ZOOM -> Icons.Rounded.ZoomOutMap
                                        PlayerResizeMode.RATIO_16_9 -> Icons.Rounded.Crop169
                                    }
                                    Icon(
                                        imageVector = aspectIcon,
                                        contentDescription = stringResource(resizeMode.labelRes),
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                                if (pipSupported) {
                                    IconButton(
                                        onClick = onEnterPiP,
                                        modifier = Modifier.testTag("player_pip_button"),
                                    ) {
                                        CrispPipIcon(
                                            tint = Color.White,
                                            contentDescription = stringResource(R.string.player_pip),
                                            modifier = Modifier.size(21.dp),
                                        )
                                    }
                                }
                                val speedChanged = abs(currentSpeed - 1.0f) > 0.02f
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (speedChanged) VdmEmerald.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.10f),
                                    border = if (speedChanged) BorderStroke(1.dp, VdmEmerald.copy(alpha = 0.65f)) else null,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .padding(horizontal = 2.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable { showSpeedDialog = true }
                                        .testTag("player_speed_button"),
                                ) {
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(
                                            text = String.format(Locale.US, "%.2gx", currentSpeed).let {
                                                if (it == "1x") "1.0x" else it
                                            },
                                            color = if (speedChanged) VdmEmerald else Color.White,
                                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = onCycleOrientation,
                                    modifier = Modifier.testTag("player_orientation_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ScreenRotation,
                                        contentDescription = stringResource(orientationMode.labelRes),
                                        tint = Color.White,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        isLocked = true
                                        controlsVisible = false
                                        showUnlockPill = true
                                    },
                                    modifier = Modifier.testTag("player_lock_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.LockOpen,
                                        contentDescription = stringResource(R.string.player_lock),
                                        tint = Color.White,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialogs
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
        SubtitleTrackDialog(
            tracks = textTracks,
            subtitlesDisabled = subsDisabled,
            externalSubtitleName = externalSubtitleName,
            subtitleOffsetMs = subtitleOffsetMs,
            onDisableSubtitles = { PlayerHelper.disableTrackType(player, C.TRACK_TYPE_TEXT) },
            onSelectTrack = { track ->
                PlayerHelper.selectTrack(player, C.TRACK_TYPE_TEXT, track.groupIndex, track.trackIndex)
            },
            onLoadExternalSubtitle = onLoadExternalSubtitle,
            onOpenSubtitleSync = { showSubtitleSyncDialog = true },
            onDismiss = { showSubtitleDialog = false },
        )
    }

    if (showSubtitleSyncDialog) {
        SubtitleSyncDialog(
            offsetMs = subtitleOffsetMs,
            hasExternalSubtitle = !externalSubtitleName.isNullOrBlank(),
            onAdjustOffset = onAdjustSubtitleOffset,
            onResetOffset = onResetSubtitleOffset,
            onDismiss = { showSubtitleSyncDialog = false },
        )
    }

    if (showVolumeBoostDialog) {
        VolumeBoostDialog(
            boostPercent = volumeBoostPercent,
            supported = volumeBoostSupported,
            onBoostChange = onVolumeBoostChange,
            onDismiss = { showVolumeBoostDialog = false },
        )
    }

    if (showSleepTimerDialog) {
        SleepTimerDialog(
            selectedOption = sleepTimerOption,
            remainingMs = sleepTimerRemainingMs,
            onSelectOption = onSelectSleepTimer,
            onDismiss = { showSleepTimerDialog = false },
        )
    }

    if (showMediaInfoDialog) {
        val info = remember(player.currentTracks, download, activeTargetPath, usingSoftwareDecoder) {
            PlayerHelper.extractMediaInfo(
                player = player,
                download = download,
                fallbackTitle = title,
                activeTargetPath = activeTargetPath,
                usingSoftwareDecoder = usingSoftwareDecoder,
            )
        }
        MediaInfoDialog(
            info = info,
            onDismiss = { showMediaInfoDialog = false },
        )
    }

    if (showProAudioDrawer) {
        VdmProAudioDrawer(
            dspState = dspState,
            currentSpeed = currentSpeed,
            subtitleOffsetMs = subtitleOffsetMs,
            onDspChange = onDspChange,
            onSelectSpeed = onSetSpeed,
            onLoadSubtitle = onLoadExternalSubtitle,
            onAdjustSubtitleOffset = onAdjustSubtitleOffset,
            onResetSubtitleOffset = onResetSubtitleOffset,
            onDismiss = { showProAudioDrawer = false },
        )
    }
}

@Composable
private fun DualTrackLiveSeekBar(
    positionMs: Long,
    durationMs: Long,
    downloadedEdgeMs: Long,
    isLiveIncomplete: Boolean,
    onScrubChange: (targetMs: Long, clampedPastBuffer: Boolean) -> Unit,
    onScrubFinish: (finalMs: Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var notifiedBufferClamp by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier
            .height(48.dp)
            .pointerInput(durationMs, downloadedEdgeMs, isLiveIncomplete) {
                val trackWidth = size.width.toFloat().coerceAtLeast(1f)
                fun computeSeekTarget(x: Float): Pair<Long, Boolean> {
                    if (durationMs <= 0L) return 0L to false
                    val rawMs = ((x / trackWidth).coerceIn(0f, 1f) * durationMs).toLong()
                    return if (isLiveIncomplete && downloadedEdgeMs >= 0L && rawMs > downloadedEdgeMs) {
                        downloadedEdgeMs to true
                    } else {
                        rawMs to false
                    }
                }
                detectTapGestures { offset ->
                    val (target, clamped) = computeSeekTarget(offset.x)
                    onScrubChange(target, clamped)
                    onScrubFinish(target)
                }
            }
            .pointerInput(durationMs, downloadedEdgeMs, isLiveIncomplete) {
                val trackWidth = size.width.toFloat().coerceAtLeast(1f)
                var latestTarget = 0L
                fun computeSeekTarget(x: Float): Pair<Long, Boolean> {
                    if (durationMs <= 0L) return 0L to false
                    val rawMs = ((x / trackWidth).coerceIn(0f, 1f) * durationMs).toLong()
                    return if (isLiveIncomplete && downloadedEdgeMs >= 0L && rawMs > downloadedEdgeMs) {
                        downloadedEdgeMs to true
                    } else {
                        rawMs to false
                    }
                }
                detectHorizontalDragGestures(
                    onDragStart = { start ->
                        notifiedBufferClamp = false
                        val (target, clamped) = computeSeekTarget(start.x)
                        latestTarget = target
                        onScrubChange(target, clamped && !notifiedBufferClamp)
                        if (clamped) notifiedBufferClamp = true
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val (target, clamped) = computeSeekTarget(change.position.x)
                        latestTarget = target
                        onScrubChange(target, clamped && !notifiedBufferClamp)
                        if (clamped) notifiedBufferClamp = true
                    },
                    onDragEnd = {
                        notifiedBufferClamp = false
                        onScrubFinish(latestTarget)
                    },
                    onDragCancel = {
                        notifiedBufferClamp = false
                        onScrubFinish(latestTarget)
                    },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val playFraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        val bufferFraction = if (durationMs > 0L) {
            (downloadedEdgeMs.coerceAtLeast(0L).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f

        val thumbRadiusPx = with(density) { 7.dp.toPx() }
        val thumbOffsetX = ((widthPx - thumbRadiusPx * 2f) * playFraction).roundToInt().coerceAtLeast(0)

        // Base inactive track
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.24f)),
        ) {
            // Downloaded buffer / ExoPlayer buffer track
            if (bufferFraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(bufferFraction)
                        .fillMaxHeight()
                        .background(Color.White.copy(alpha = 0.56f)),
                )
            }
            // Active playback track
            if (playFraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(playFraction)
                        .fillMaxHeight()
                        .background(VdmEmerald),
                )
            }
        }

        // Thumb
        Box(
            modifier = Modifier
                .offset { IntOffset(thumbOffsetX, 0) }
                .size(14.dp)
                .background(Color.White, CircleShape),
        )
    }
}

@Composable
private fun CompactLiveBadge(
    download: DownloadEntity,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val pct = when {
        download.streamKind == StreamKind.HLS_M3U8 && download.segmentsTotal > 0 ->
            ((download.segmentsDone * 100f) / download.segmentsTotal).toInt().coerceIn(0, 100)
        download.totalBytes > 0L ->
            ((download.bytesDownloaded * 100f) / download.totalBytes).toInt().coerceIn(0, 100)
        else -> null
    }
    Surface(
        shape = CircleShape,
        color = Color.White.copy(alpha = 0.12f),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(
                        color = when (download.status) {
                            DownloadStatus.RUNNING, DownloadStatus.MUXING -> VdmEmerald
                            DownloadStatus.PAUSED -> Color(0xFFF2C46B)
                            else -> Color(0xFFFFB4AB)
                        },
                        shape = CircleShape,
                    ),
            )
            val text = buildString {
                append(stringResource(R.string.player_live_badge))
                if (pct != null) append(" $pct%")
                if (expanded) {
                    if (download.status == DownloadStatus.RUNNING && download.speedBytesPerSec > 0L) {
                        append(" • ${HttpHeaderClient.formatSpeed(download.speedBytesPerSec)}")
                    }
                    append(" • ${HttpHeaderClient.formatBytes(download.bytesDownloaded)}")
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = text,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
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
        color = PillGlassColor,
        border = PillGlassBorder,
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
                color = VdmEmerald,
                trackColor = Color.White.copy(alpha = 0.25f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = label,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                )
            }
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

@Composable
private fun CrispPipIcon(
    tint: Color,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier.semantics {
            this.contentDescription = contentDescription
        },
    ) {
        val strokePx = 1.8.dp.toPx()
        val inset = strokePx / 2f
        val outerTop = size.height * 0.14f
        val outerHeight = size.height * 0.72f
        val outerWidth = size.width - strokePx
        val outerRadius = 2.8.dp.toPx()
        drawRoundRect(
            color = tint,
            topLeft = Offset(inset, outerTop),
            size = Size(outerWidth, outerHeight),
            cornerRadius = CornerRadius(outerRadius, outerRadius),
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        val pipW = size.width * 0.40f
        val pipH = size.height * 0.28f
        val pipX = size.width - inset - strokePx * 1.15f - pipW
        val pipY = outerTop + outerHeight - strokePx * 1.15f - pipH
        val pipRadius = 1.6.dp.toPx()
        drawRoundRect(
            color = tint,
            topLeft = Offset(pipX, pipY),
            size = Size(pipW, pipH),
            cornerRadius = CornerRadius(pipRadius, pipRadius),
        )
    }
}
