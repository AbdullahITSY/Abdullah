package com.misterdownloadmanager.android.ui.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import com.misterdownloadmanager.android.Opener
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.VdmSettings
import com.misterdownloadmanager.android.engine.AppOperatingModeManager
import com.misterdownloadmanager.android.engine.CapturedScreenshot
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.engine.FocusedDownloadProgress
import com.misterdownloadmanager.android.engine.GrowingFileDataSource
import com.misterdownloadmanager.android.engine.PlayerScreenshotHelper
import com.misterdownloadmanager.android.engine.SubtitleFormat
import com.misterdownloadmanager.android.engine.SubtitleHelper
import com.misterdownloadmanager.android.engine.VdmLogger
import com.misterdownloadmanager.android.engine.WatchPriorityCoordinator
import com.misterdownloadmanager.android.ui.theme.VdmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@androidx.annotation.OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private lateinit var core: DownloadManagerCore
    private var mediaSession: MediaSession? = null
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val currentDownloadIdFlow = MutableStateFlow<String?>(null)
    private val fallbackTargetFlow = MutableStateFlow<String?>(null)
    private val fallbackTitleFlow = MutableStateFlow<String?>(null)
    private val isInPiPFlow = MutableStateFlow(false)

    private val activePlayerFlow = MutableStateFlow<ExoPlayer?>(null)
    private val usingSoftwareDecoderFlow = MutableStateFlow(false)
    private val externalSubtitleNameState = MutableStateFlow<String?>(null)
    private val subtitleOffsetMsFlow = MutableStateFlow(0L)
    private val streamToLaptopOpenFlow = MutableStateFlow(false)

    private val dspProcessor = VdmAudioDspProcessor()
    private val dspStateFlow = MutableStateFlow(AudioDspState())
    private val batteryPercentFlow = MutableStateFlow(-1)
    private val batteryChargingFlow = MutableStateFlow(false)

    @Volatile
    private var latestDownload: DownloadEntity? = null
    private var activeSourceKey: String? = null
    private var activeResumeAppliedForId: String? = null

    private var externalSubtitleConfig: MediaItem.SubtitleConfiguration? = null
    private var rawExternalSubText: String? = null
    private var rawExternalSubFormat: SubtitleFormat = SubtitleFormat.SRT
    private var externalSubFileCache: File? = null

    private var playerViewRef: PlayerView? = null
    private var positionSaverJob: Job? = null
    private var videoAspectRatio: Rational = Rational(16, 9)
    private var focusModeToken: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Mdm)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        core = DownloadManagerCore.getInstance(applicationContext)
        val restoredDsp = loadPersistedDspState()
        dspStateFlow.value = restoredDsp
        dspProcessor.updateState(restoredDsp)
        refreshBatteryState()
        consumeIntent(intent)
        // Enter mandatory MOVIE_FOCUS_MODE before building player or UI
        focusModeToken = AppOperatingModeManager.enterMovieFocus(
            context = applicationContext,
            downloadId = currentDownloadIdFlow.value,
        )

        val initialPlayer = buildExoPlayer(preferSoftware = false)
        activePlayerFlow.value = initialPlayer
        mediaSession = MediaSession.Builder(this, initialPlayer)
            .setId("vdm_player_${System.currentTimeMillis()}")
            .build()

        configureImmersiveSystemBars()
        requestedOrientation = PlayerOrientationMode.AUTO.activityOrientation

        setContent {
            val settings by core.settingsStore.settingsFlow.collectAsStateWithLifecycle(initialValue = VdmSettings())
            val uiScope = rememberCoroutineScope()

            val playerInstance by activePlayerFlow.collectAsStateWithLifecycle()
            val player = playerInstance ?: return@setContent

            val downloadId by currentDownloadIdFlow.collectAsStateWithLifecycle()
            val fallbackTarget by fallbackTargetFlow.collectAsStateWithLifecycle()
            val fallbackTitle by fallbackTitleFlow.collectAsStateWithLifecycle()
            val isInPiP by isInPiPFlow.collectAsStateWithLifecycle()
            val externalSubName by externalSubtitleNameState.collectAsStateWithLifecycle()
            val subtitleOffsetMs by subtitleOffsetMsFlow.collectAsStateWithLifecycle()
            val usingSoftwareDecoder by usingSoftwareDecoderFlow.collectAsStateWithLifecycle()
            val showStreamSheet by streamToLaptopOpenFlow.collectAsStateWithLifecycle()
            val dspState by dspStateFlow.collectAsStateWithLifecycle()
            val batteryPercent by batteryPercentFlow.collectAsStateWithLifecycle()
            val batteryCharging by batteryChargingFlow.collectAsStateWithLifecycle()

            val focusSnapshot by AppOperatingModeManager.snapshot.collectAsStateWithLifecycle()
            val downloadStateFlow = remember(downloadId) {
                downloadId?.let { core.repository.dao.observeById(it) }
            }
            val observedDownload = if (downloadStateFlow != null) {
                downloadStateFlow.collectAsStateWithLifecycle(initialValue = null).value
            } else {
                null
            }
            // During MOVIE_FOCUS_MODE, do NOT collect the global liveMetricsFlow map.
            // Poll only the single focused movie's metrics once per second.
            var focusedProgress by remember(downloadId) { mutableStateOf<FocusedDownloadProgress?>(null) }
            LaunchedEffect(downloadId, observedDownload?.status) {
                val base = observedDownload
                if (downloadId == null || base == null) {
                    focusedProgress = null
                    return@LaunchedEffect
                }
                while (isActive) {
                    val live = core.liveMetricsFlow.value[downloadId]
                    val current = observedDownload
                    focusedProgress = FocusedDownloadProgress(
                        downloadId = current.id,
                        status = current.status,
                        bytesDownloaded = if (live != null) maxOf(current.bytesDownloaded, live.bytesDownloaded) else current.bytesDownloaded,
                        totalBytes = if (live != null && live.totalBytes > 0L) live.totalBytes else current.totalBytes,
                        speedBytesPerSec = if (current.status == DownloadStatus.RUNNING && live != null) live.speedBytesPerSec else current.speedBytesPerSec,
                        segmentsDone = if (live != null) maxOf(current.segmentsDone, live.segmentsDone) else current.segmentsDone,
                        segmentsTotal = if (live != null && live.segmentsTotal > 0) live.segmentsTotal else current.segmentsTotal,
                        downloadedDurationMs = if (live != null) maxOf(current.downloadedDurationMs, live.downloadedDurationMs) else current.downloadedDurationMs,
                        totalDurationMs = if (live != null && live.totalDurationMs > 0L) live.totalDurationMs else current.totalDurationMs,
                        progressiveReady = !current.partialFilePath.isNullOrBlank(),
                    )
                    if (current.status == DownloadStatus.COMPLETED) break
                    delay(1000L)
                }
            }
            val effectiveDownload = remember(observedDownload, focusedProgress) {
                val base = observedDownload ?: return@remember null
                val p = focusedProgress
                if (p != null && p.downloadId == base.id && base.status == DownloadStatus.RUNNING) {
                    base.copy(
                        bytesDownloaded = maxOf(base.bytesDownloaded, p.bytesDownloaded),
                        totalBytes = if (p.totalBytes > 0L) p.totalBytes else base.totalBytes,
                        speedBytesPerSec = p.speedBytesPerSec,
                        segmentsDone = maxOf(base.segmentsDone, p.segmentsDone),
                        segmentsTotal = if (p.segmentsTotal > 0) p.segmentsTotal else base.segmentsTotal,
                        totalDurationMs = if (p.totalDurationMs > 0L) p.totalDurationMs else base.totalDurationMs,
                        downloadedDurationMs = maxOf(base.downloadedDurationMs, p.downloadedDurationMs),
                    )
                } else {
                    base
                }
            }

            var isPlaying by remember { mutableStateOf(false) }
            var isBuffering by remember { mutableStateOf(true) }
            var currentPosMs by remember { mutableLongStateOf(0L) }
            var exoDurationMs by remember { mutableLongStateOf(0L) }
            var bufferedPosMs by remember { mutableLongStateOf(0L) }
            var currentCues by remember { mutableStateOf<List<Cue>>(emptyList()) }
            var playbackError by remember { mutableStateOf<String?>(null) }
            var currentSpeed by remember { mutableFloatStateOf(1.0f) }
            var resizeMode by remember { mutableStateOf(PlayerResizeMode.FIT) }
            var orientationMode by remember { mutableStateOf(PlayerOrientationMode.AUTO) }

            var sleepTimerOption by remember { mutableStateOf(SleepTimerOption.OFF) }
            var sleepTimerRemainingMs by remember { mutableLongStateOf(0L) }

            var statusChipMessage by remember { mutableStateOf<String?>(null) }
            var screenshotToast by remember { mutableStateOf<CapturedScreenshot?>(null) }

            val subtitlePickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri: Uri? ->
                if (uri != null) {
                    attachExternalSubtitle(uri) { msg -> statusChipMessage = msg }
                }
            }

            LaunchedEffect(statusChipMessage) {
                if (statusChipMessage != null) {
                    delay(2400L)
                    statusChipMessage = null
                }
            }

            LaunchedEffect(screenshotToast) {
                if (screenshotToast != null) {
                    delay(3000L)
                    screenshotToast = null
                }
            }

            // Conditional keepScreenOn flag ONLY while actively playing
            LaunchedEffect(isPlaying) {
                if (isPlaying) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            // Sleep Timer Countdown
            LaunchedEffect(sleepTimerOption) {
                if (sleepTimerOption == SleepTimerOption.OFF || sleepTimerOption == SleepTimerOption.END_OF_VIDEO) {
                    sleepTimerRemainingMs = 0L
                    return@LaunchedEffect
                }
                var remaining = sleepTimerOption.minutes * 60_000L
                sleepTimerRemainingMs = remaining
                while (isActive && remaining > 0L) {
                    delay(1000L)
                    remaining -= 1000L
                    sleepTimerRemainingMs = remaining.coerceAtLeast(0L)
                }
                if (remaining <= 0L && sleepTimerOption != SleepTimerOption.OFF) {
                    activePlayerFlow.value?.pause()
                    sleepTimerOption = SleepTimerOption.OFF
                    sleepTimerRemainingMs = 0L
                    statusChipMessage = getString(R.string.player_sleep_triggered)
                }
            }

            DisposableEffect(player) {
                val listener = object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) {
                        isPlaying = playing
                        updatePipParams(playing)
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        isBuffering = playbackState == Player.STATE_BUFFERING
                        if (playbackState == Player.STATE_READY) {
                            playbackError = null
                        }
                        if (playbackState == Player.STATE_ENDED && sleepTimerOption == SleepTimerOption.END_OF_VIDEO) {
                            player.pause()
                            sleepTimerOption = SleepTimerOption.OFF
                            statusChipMessage = getString(R.string.player_sleep_triggered)
                        }
                    }

                    override fun onAudioSessionIdChanged(audioSessionId: Int) {
                        // Software DSP runs directly in DefaultAudioSink; no LoudnessEnhancer session needed.
                    }

                    override fun onCues(cueGroup: CueGroup) {
                        currentCues = cueGroup.cues
                    }

                    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                        if (videoSize.width > 0 && videoSize.height > 0) {
                            val ratio = videoSize.width.toFloat() / videoSize.height.toFloat()
                            videoAspectRatio = if (ratio in 0.42f..2.38f) {
                                Rational(videoSize.width, videoSize.height)
                            } else if (ratio > 2.38f) {
                                Rational(239, 100)
                            } else {
                                Rational(100, 239)
                            }
                            updatePipParams(player.isPlaying)
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (!usingSoftwareDecoderFlow.value && PlayerHelper.isLikelyDecoderError(error)) {
                            VdmLogger.warn(
                                applicationContext,
                                "PLAYER",
                                "Hardware decoder failed (${error.errorCodeName}); falling back to software MediaCodec",
                            )
                            switchToSoftwareDecoder(currentSpeed)
                            statusChipMessage = getString(R.string.player_sw_decoder_active)
                            return
                        }
                        val activeDl = latestDownload
                        val isStillDownloading = activeDl != null &&
                            (activeDl.status == DownloadStatus.RUNNING || activeDl.status == DownloadStatus.QUEUED)
                        val isContainerWaiting = isStillDownloading && (
                            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                                error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                            )
                        val msg = if (isContainerWaiting) {
                            getString(R.string.player_waiting_moov)
                        } else {
                            error.localizedMessage ?: error.message ?: getString(R.string.player_playback_error)
                        }
                        playbackError = msg
                        VdmLogger.error(applicationContext, "PLAYER", "ExoPlayer playback error: $msg", error)
                    }
                }
                player.addListener(listener)
                onDispose { player.removeListener(listener) }
            }

            // Poll playback timestamp once per second (~1s cadence) & drive Smart Watch-Priority Coordinator
            LaunchedEffect(player, effectiveDownload?.id, effectiveDownload?.status) {
                while (isActive) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    currentPosMs = pos
                    val dur = player.duration
                    exoDurationMs = if (dur != C.TIME_UNSET && dur > 0L) dur else 0L
                    bufferedPosMs = player.bufferedPosition.coerceAtLeast(0L)

                    val dl = effectiveDownload
                    if (dl != null && dl.status != DownloadStatus.COMPLETED) {
                        WatchPriorityCoordinator.setWatching(dl.id, pos)
                    } else if (dl != null) {
                        WatchPriorityCoordinator.clearWatching(dl.id)
                    }
                    delay(1000L)
                }
            }

            // Bind download entity to ExoPlayer source & auto hot-swap when COMPLETED
            LaunchedEffect(observedDownload, fallbackTarget, player) {
                latestDownload = observedDownload
                val resolvedTarget = resolvePlayableTarget(observedDownload, fallbackTarget)
                if (resolvedTarget != null && resolvedTarget != activeSourceKey) {
                    val wasAlreadyLoaded = activeSourceKey != null
                    val preservePos = if (wasAlreadyLoaded) {
                        player.currentPosition.coerceAtLeast(0L)
                    } else {
                        observedDownload?.lastPlaybackPositionMs?.takeIf { it > 1500L } ?: 0L
                    }
                    val preservePlayWhenReady = if (wasAlreadyLoaded) player.playWhenReady else true

                    activeSourceKey = resolvedTarget
                    playbackError = null
                    loadMediaUri(
                        targetPlayer = player,
                        target = resolvedTarget,
                        startPositionMs = preservePos,
                        playWhenReady = preservePlayWhenReady,
                    )
                    if (!wasAlreadyLoaded && observedDownload != null) {
                        activeResumeAppliedForId = observedDownload.id
                    }
                } else if (observedDownload != null &&
                    activeResumeAppliedForId != observedDownload.id &&
                    observedDownload.lastPlaybackPositionMs > 1500L
                ) {
                    activeResumeAppliedForId = observedDownload.id
                    player.seekTo(observedDownload.lastPlaybackPositionMs)
                }
            }

            val totalDurationMs = PlayerHelper.resolveEffectiveTotalDurationMs(exoDurationMs, effectiveDownload)
            val displayTitle = effectiveDownload?.fileName
                ?: fallbackTitle
                ?: getString(R.string.app_name)

            val pipSupported = remember {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
            }

            VdmTheme(themeMode = settings.themeMode) {
                if (focusSnapshot.isMovieFocusActive) {
                    MovieFocusPlayerScreen(
                        player = player,
                        title = displayTitle,
                        download = effectiveDownload,
                        focusedProgress = focusedProgress,
                        isPlaying = isPlaying,
                        isBuffering = isBuffering,
                        currentPositionMs = currentPosMs,
                        durationMs = totalDurationMs,
                        bufferedPositionMs = bufferedPosMs,
                        playbackError = playbackError,
                        currentSpeed = currentSpeed,
                        resizeMode = resizeMode,
                        isInPiPMode = isInPiP,
                        thermalSeverity = focusSnapshot.thermalSeverity,
                        onPlayerViewReady = { playerViewRef = it },
                        onBack = { finish() },
                        onTogglePlayPause = {
                            if (player.isPlaying) {
                                player.pause()
                            } else {
                                if (player.playbackState == Player.STATE_ENDED) {
                                    player.seekTo(0L)
                                }
                                player.play()
                            }
                            currentPosMs = player.currentPosition.coerceAtLeast(0L)
                        },
                        onSeekTo = { targetMs ->
                            val clamped = clampSeekTarget(
                                targetMs = targetMs,
                                totalDurationMs = totalDurationMs,
                                bufferedPosMs = bufferedPosMs,
                                download = effectiveDownload,
                                onClamped = { statusChipMessage = getString(R.string.player_waiting_buffer) },
                            )
                            player.seekTo(clamped)
                            currentPosMs = clamped
                            effectiveDownload?.takeIf { it.status != DownloadStatus.COMPLETED }?.let { dl ->
                                WatchPriorityCoordinator.setWatching(dl.id, clamped)
                            }
                        },
                        onCycleSpeed = {
                            val next = nextFocusSpeed(currentSpeed)
                            currentSpeed = next
                            player.setPlaybackSpeed(next)
                        },
                        onToggleFullscreenResize = {
                            resizeMode = resizeMode.next()
                        },
                        onCycleOrientation = {
                            val next = orientationMode.next()
                            orientationMode = next
                            requestedOrientation = next.activityOrientation
                        },
                        onRetryPlayback = {
                            playbackError = null
                            activeSourceKey?.let { src ->
                                loadMediaUri(player, src, player.currentPosition.coerceAtLeast(0L), true)
                            }
                        },
                    )
                } else {
                    VdmProPlayerScreen(
                        player = player,
                        title = displayTitle,
                        download = effectiveDownload,
                    activeTargetPath = activeSourceKey,
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    currentPositionMs = currentPosMs,
                    durationMs = totalDurationMs,
                    bufferedPositionMs = bufferedPosMs,
                    cues = currentCues,
                    playbackError = playbackError,
                    currentSpeed = currentSpeed,
                    resizeMode = resizeMode,
                    orientationMode = orientationMode,
                    pipSupported = pipSupported,
                    isInPiPMode = isInPiP,
                    externalSubtitleName = externalSubName,
                    subtitleOffsetMs = subtitleOffsetMs,
                    volumeBoostPercent = dspState.volumeBoostPercent,
                    volumeBoostSupported = true,
                    dspState = dspState,
                    batteryPercent = batteryPercent,
                    batteryCharging = batteryCharging,
                    onDspChange = { next -> updateDspState(next) },
                    sleepTimerOption = sleepTimerOption,
                    sleepTimerRemainingMs = sleepTimerRemainingMs,
                    burnedInScaleEnabled = settings.burnedInSubtitleScaleEnabled,
                    usingSoftwareDecoder = usingSoftwareDecoder,
                    statusChipMessage = statusChipMessage,
                    screenshotToast = screenshotToast,
                    onPlayerViewReady = { playerViewRef = it },
                    onBack = { finish() },
                    onTogglePlayPause = {
                        if (player.isPlaying) {
                            player.pause()
                        } else {
                            if (player.playbackState == Player.STATE_ENDED) {
                                player.seekTo(0L)
                            }
                            player.play()
                        }
                    },
                    onSeekTo = { targetMs ->
                        val clamped = clampSeekTarget(
                            targetMs = targetMs,
                            totalDurationMs = totalDurationMs,
                            bufferedPosMs = bufferedPosMs,
                            download = effectiveDownload,
                            onClamped = { statusChipMessage = getString(R.string.player_waiting_buffer) },
                        )
                        player.seekTo(clamped)
                        effectiveDownload?.takeIf { it.status != DownloadStatus.COMPLETED }?.let { dl ->
                            WatchPriorityCoordinator.setWatching(dl.id, clamped)
                        }
                    },
                    onSeekBy = { deltaMs ->
                        val cur = player.currentPosition.coerceAtLeast(0L)
                        val clamped = clampSeekTarget(
                            targetMs = cur + deltaMs,
                            totalDurationMs = totalDurationMs,
                            bufferedPosMs = bufferedPosMs,
                            download = effectiveDownload,
                            onClamped = { statusChipMessage = getString(R.string.player_waiting_buffer) },
                        )
                        player.seekTo(clamped)
                        effectiveDownload?.takeIf { it.status != DownloadStatus.COMPLETED }?.let { dl ->
                            WatchPriorityCoordinator.setWatching(dl.id, clamped)
                        }
                    },
                    onSeekPastBufferEdge = {
                        statusChipMessage = getString(R.string.player_waiting_buffer)
                    },
                    onSetSpeed = { speed ->
                        currentSpeed = speed
                        player.setPlaybackSpeed(speed)
                    },
                    onCycleResizeMode = {
                        val next = resizeMode.next()
                        resizeMode = next
                        statusChipMessage = getString(next.labelRes)
                    },
                    onCycleOrientation = {
                        val next = orientationMode.next()
                        orientationMode = next
                        requestedOrientation = next.activityOrientation
                        statusChipMessage = getString(next.labelRes)
                    },
                    onEnterPiP = { enterPiPNow(player) },
                    onTakeScreenshot = {
                        uiScope.launch {
                            val result = PlayerScreenshotHelper.captureFrame(
                                context = this@PlayerActivity,
                                playerView = playerViewRef,
                                fallbackMediaPath = activeSourceKey,
                                positionMs = player.currentPosition,
                                titleHint = displayTitle,
                            )
                            result.onSuccess { captured ->
                                screenshotToast = captured
                            }.onFailure { err ->
                                VdmLogger.warn(applicationContext, "PLAYER", "Screenshot capture failed: ${err.message}")
                                statusChipMessage = getString(R.string.player_screenshot_failed)
                            }
                        }
                    },
                    onStreamToLaptop = {
                        player.pause()
                        streamToLaptopOpenFlow.value = true
                    },
                    onOpenExternally = {
                        val target = resolvePlayableTarget(observedDownload, fallbackTarget)
                        if (target != null) {
                            player.pause()
                            runCatching { Opener.open(this@PlayerActivity, "chooser", target) }
                        }
                    },
                    onLoadExternalSubtitle = {
                        subtitlePickerLauncher.launch(
                            arrayOf(
                                "application/x-subrip",
                                "text/vtt",
                                "text/plain",
                                "application/octet-stream",
                                "*/*",
                            ),
                        )
                    },
                    onAdjustSubtitleOffset = { deltaMs ->
                        val nextOffset = (subtitleOffsetMs + deltaMs).coerceIn(-60_000L, 60_000L)
                        subtitleOffsetMsFlow.value = nextOffset
                        rebuildShiftedExternalSubtitle(nextOffset)
                    },
                    onResetSubtitleOffset = {
                        subtitleOffsetMsFlow.value = 0L
                        rebuildShiftedExternalSubtitle(0L)
                    },
                    onVolumeBoostChange = { pct ->
                        updateDspState(dspStateFlow.value.copy(volumeBoostPercent = pct.coerceIn(0, 200)))
                    },
                    onSelectSleepTimer = { option ->
                        sleepTimerOption = option
                        statusChipMessage = if (option == SleepTimerOption.OFF) {
                            getString(R.string.player_sleep_off)
                        } else {
                            "${getString(R.string.player_sleep_timer)}: ${getString(option.labelRes)}"
                        }
                    },
                    onToggleBurnedInScale = { enabled ->
                        uiScope.launch {
                            core.settingsStore.setBurnedInSubtitleScaleEnabled(enabled)
                        }
                    },
                )

                // Step 5 Stream to Laptop modal / OLED overlay will render cleanly right here when showStreamSheet == true
                if (showStreamSheet && !focusSnapshot.isMovieFocusActive) {
                    StreamToLaptopOverlayHost(
                        download = effectiveDownload,
                        fallbackTarget = activeSourceKey ?: fallbackTarget,
                        fallbackTitle = displayTitle,
                        externalSubtitleText = rawExternalSubText?.let { raw ->
                            SubtitleHelper.shiftSubtitleText(raw, rawExternalSubFormat, subtitleOffsetMs)
                        },
                        externalSubtitleFormat = rawExternalSubFormat,
                        savedPositionMs = maxOf(currentPosMs, effectiveDownload?.lastPlaybackPositionMs ?: 0L),
                        onClose = { streamToLaptopOpenFlow.value = false },
                    )
                }
                }
            }
        }

        // Persist playback position every 3 seconds
        positionSaverJob = activityScope.launch {
            while (isActive) {
                delay(3000L)
                persistCurrentPosition()
            }
        }
    }

    private fun buildExoPlayer(preferSoftware: Boolean): ExoPlayer {
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)

        val baseDefaultFactory = DefaultDataSource.Factory(this)
        val growingFactory = GrowingFileDataSource.Factory(
            isStillAppending = {
                val status = latestDownload?.status
                status == DownloadStatus.RUNNING || status == DownloadStatus.QUEUED
            },
            isFinalized = { latestDownload?.status == DownloadStatus.COMPLETED },
            downloadIdProvider = { currentDownloadIdFlow.value },
        )

        val adaptiveFactory = androidx.media3.datasource.DataSource.Factory {
            val snap = latestDownload
            val completed = snap?.status == DownloadStatus.COMPLETED
            val uriStr = activeSourceKey.orEmpty()
            if (!completed && !uriStr.startsWith("content://")) {
                growingFactory.createDataSource()
            } else {
                baseDefaultFactory.createDataSource()
            }
        }

        val renderersFactory = PlayerHelper.buildRenderersFactory(
            context = this,
            preferSoftwareDecoder = preferSoftware,
            audioProcessor = dspProcessor,
        )

        return ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(adaptiveFactory, extractorsFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .build()
    }

    private fun switchToSoftwareDecoder(preserveSpeed: Float) {
        val oldPlayer = activePlayerFlow.value ?: return
        val resumePos = runCatching { oldPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
        val playWhenReady = runCatching { oldPlayer.playWhenReady }.getOrDefault(true)
        val disabledText = oldPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)

        usingSoftwareDecoderFlow.value = true
        oldPlayer.release()
        mediaSession?.release()

        val swPlayer = buildExoPlayer(preferSoftware = true)
        swPlayer.setPlaybackSpeed(preserveSpeed)
        if (disabledText) {
            PlayerHelper.disableTrackType(swPlayer, C.TRACK_TYPE_TEXT)
        }
        activePlayerFlow.value = swPlayer
        mediaSession = MediaSession.Builder(this, swPlayer)
            .setId("vdm_player_sw_${System.currentTimeMillis()}")
            .build()

        activeSourceKey?.let { src ->
            loadMediaUri(swPlayer, src, resumePos, playWhenReady)
        }
    }

    private fun clampSeekTarget(
        targetMs: Long,
        totalDurationMs: Long,
        bufferedPosMs: Long,
        download: DownloadEntity?,
        onClamped: () -> Unit,
    ): Long {
        val nonNeg = targetMs.coerceAtLeast(0L)
        if (download != null && download.status != DownloadStatus.COMPLETED) {
            val edge = PlayerHelper.resolveMaxSeekableEdgeMs(totalDurationMs, bufferedPosMs, download)
            if (edge > 0L && nonNeg > edge) {
                onClamped()
                return edge
            }
            return nonNeg
        }
        return if (totalDurationMs > 0L) nonNeg.coerceAtMost(totalDurationMs) else nonNeg
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        persistCurrentPosition()
        currentDownloadIdFlow.value?.let { WatchPriorityCoordinator.clearWatching(it) }
        activeSourceKey = null
        activeResumeAppliedForId = null
        externalSubtitleConfig = null
        externalSubtitleNameState.value = null
        rawExternalSubText = null
        subtitleOffsetMsFlow.value = 0L
        consumeIntent(intent)
        AppOperatingModeManager.updateFocusedDownload(applicationContext, currentDownloadIdFlow.value)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPiPFlow.value = isInPictureInPictureMode
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val p = activePlayerFlow.value ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            p.isPlaying
        ) {
            enterPiPNow(p)
        }
    }

    override fun onStop() {
        super.onStop()
        persistCurrentPosition()
        if (!isInPictureInPictureMode && !streamToLaptopOpenFlow.value) {
            activePlayerFlow.value?.pause()
        }
    }

    override fun onDestroy() {
        persistCurrentPosition()
        currentDownloadIdFlow.value?.let { WatchPriorityCoordinator.clearWatching(it) }
        positionSaverJob?.cancel()
        activityScope.cancel()
        mediaSession?.release()
        mediaSession = null
        activePlayerFlow.value?.release()
        activePlayerFlow.value = null
        // Release Focus Mode ONLY after ExoPlayer & MediaSession have been freed
        AppOperatingModeManager.exitMovieFocus(applicationContext, focusModeToken)
        super.onDestroy()
    }

    private fun consumeIntent(intent: Intent?) {
        val downloadId = intent?.getStringExtra(EXTRA_DOWNLOAD_ID)
        val explicitTarget = intent?.getStringExtra(EXTRA_TARGET_URI)
        val explicitTitle = intent?.getStringExtra(EXTRA_TITLE)

        currentDownloadIdFlow.value = downloadId

        if (!explicitTarget.isNullOrBlank()) {
            fallbackTargetFlow.value = explicitTarget
            fallbackTitleFlow.value = explicitTitle
        } else if (intent?.data != null) {
            val dataUri = intent.data!!
            if (dataUri.scheme == "content") {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        dataUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            fallbackTargetFlow.value = dataUri.toString()
            val resolvedTitle = runCatching {
                if (dataUri.scheme == "content") {
                    contentResolver.query(
                        dataUri,
                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val col = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (col >= 0) cursor.getString(col) else null
                        } else null
                    }
                } else null
            }.getOrNull() ?: dataUri.lastPathSegment ?: getString(R.string.vdm_player_label)

            fallbackTitleFlow.value = explicitTitle ?: resolvedTitle
        } else {
            fallbackTargetFlow.value = null
            fallbackTitleFlow.value = explicitTitle
        }
    }

    private fun resolvePlayableTarget(download: DownloadEntity?, fallback: String?): String? {
        if (download != null) {
            if (download.status == DownloadStatus.COMPLETED && !download.outputUri.isNullOrBlank()) {
                val uri = download.outputUri
                if (uri.startsWith("content://") || uri.startsWith("file://") || File(uri).let { it.exists() && it.length() > 0L }) {
                    return uri
                }
            }
            val partial = download.partialFilePath
            if (!partial.isNullOrBlank() && File(partial).let { it.exists() && it.length() > 0L }) {
                return partial
            }
        }
        return fallback?.takeIf { target ->
            target.startsWith("content://") || target.startsWith("file://") || File(target).let { it.exists() && it.length() > 0L }
        }
    }

    private fun loadMediaUri(
        targetPlayer: ExoPlayer,
        target: String,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        val check = MediaLaunchGuard.validateLocalOrRemote(
            context = this,
            target = target,
            fileName = fallbackTitleFlow.value,
        )
        if (check is MediaLaunchCheck.Rejected) {
            val res = when (check.reason) {
                MediaLaunchCheck.Reason.UNREADABLE_OR_DENIED -> R.string.msg_media_access_denied
                MediaLaunchCheck.Reason.NON_MEDIA_FILE -> R.string.msg_media_not_playable
                MediaLaunchCheck.Reason.MISSING_FILE -> R.string.msg_partial_not_ready
            }
            android.widget.Toast.makeText(this, getString(res), android.widget.Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val safeTarget = (check as MediaLaunchCheck.Allowed).resolvedTarget
        try {
            val uri = when {
                safeTarget.startsWith("content://") || safeTarget.startsWith("file://") || safeTarget.startsWith("http://") || safeTarget.startsWith("https://") -> Uri.parse(safeTarget)
                else -> Uri.fromFile(File(safeTarget))
            }
            val builder = MediaItem.Builder().setUri(uri)
            externalSubtitleConfig?.let { sub ->
                builder.setSubtitleConfigurations(listOf(sub))
            }
            targetPlayer.setMediaItem(builder.build(), startPositionMs.coerceAtLeast(0L))
            targetPlayer.playWhenReady = playWhenReady
            targetPlayer.prepare()
        } catch (err: Throwable) {
            val res = if (err is SecurityException) R.string.msg_media_access_denied else R.string.msg_media_not_playable
            VdmLogger.warn(applicationContext, "PLAYER", "Safe launch caught ${err.javaClass.simpleName}: ${err.message}")
            android.widget.Toast.makeText(this, getString(res), android.widget.Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun attachExternalSubtitle(uri: Uri, onStatus: (String) -> Unit) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val name = PlayerHelper.resolveDisplayName(this, uri)
        activityScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val decoded = SubtitleHelper.readAndDecodeSubtitleUri(this@PlayerActivity, uri)
                    ?: return@withContext null
                val format = SubtitleHelper.detectFormat(name, decoded)
                val cached = SubtitleHelper.writeCachedSubtitleFile(
                    context = this@PlayerActivity,
                    baseName = name,
                    format = format,
                    content = decoded,
                )
                Triple(decoded, format, cached)
            }
            if (loaded == null) {
                onStatus(getString(R.string.player_subtitle_load_failed))
                return@launch
            }
            val (decoded, format, cachedFile) = loaded
            runCatching { externalSubFileCache?.delete() }
            rawExternalSubText = decoded
            rawExternalSubFormat = format
            externalSubFileCache = cachedFile
            subtitleOffsetMsFlow.value = 0L
            externalSubtitleNameState.value = name

            val mime = PlayerHelper.resolveSubtitleMimeTypeFromName(cachedFile.name)
            applySubtitleConfigToActivePlayer(
                fileUri = Uri.fromFile(cachedFile),
                mime = mime,
                label = name,
            )
        }
    }

    private fun rebuildShiftedExternalSubtitle(offsetMs: Long) {
        val raw = rawExternalSubText ?: return
        val name = externalSubtitleNameState.value ?: "subtitle.srt"
        val format = rawExternalSubFormat
        activityScope.launch {
            val cachedFile = withContext(Dispatchers.IO) {
                val shifted = SubtitleHelper.shiftSubtitleText(raw, format, offsetMs)
                SubtitleHelper.writeCachedSubtitleFile(
                    context = this@PlayerActivity,
                    baseName = name,
                    format = format,
                    content = shifted,
                )
            }
            runCatching { externalSubFileCache?.delete() }
            externalSubFileCache = cachedFile
            applySubtitleConfigToActivePlayer(
                fileUri = Uri.fromFile(cachedFile),
                mime = PlayerHelper.resolveSubtitleMimeTypeFromName(cachedFile.name),
                label = name,
            )
        }
    }

    private fun applySubtitleConfigToActivePlayer(
        fileUri: Uri,
        mime: String,
        label: String,
    ) {
        val p = activePlayerFlow.value ?: return
        val config = MediaItem.SubtitleConfiguration.Builder(fileUri)
            .setMimeType(mime)
            .setLanguage("und")
            .setLabel(label)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        externalSubtitleConfig = config

        val pos = p.currentPosition.coerceAtLeast(0L)
        val wasPlaying = p.playWhenReady
        val target = activeSourceKey ?: return
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        loadMediaUri(p, target, pos, wasPlaying)
    }

    private fun persistCurrentPosition() {
        val id = currentDownloadIdFlow.value ?: return
        val pos = runCatching { activePlayerFlow.value?.currentPosition ?: 0L }.getOrDefault(0L)
        if (pos > 0L) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { core.repository.dao.updatePlaybackPosition(id, pos) }
            }
        }
    }

    private fun enterPiPNow(targetPlayer: Player) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val params = buildPipParams(targetPlayer.isPlaying)
        runCatching { enterPictureInPictureMode(params) }
    }

    private fun updatePipParams(isPlaying: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching { setPictureInPictureParams(buildPipParams(isPlaying)) }
    }

    private fun buildPipParams(isPlaying: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(videoAspectRatio)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(isPlaying)
        }
        return builder.build()
    }

    private fun configureImmersiveSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun updateDspState(next: AudioDspState) {
        dspStateFlow.value = next
        dspProcessor.updateState(next)
        persistDspState(next)
    }

    private fun persistDspState(state: AudioDspState) {
        val prefs = getSharedPreferences(PREFS_DSP, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_EQ_PRESET, state.eqPreset.name)
            .putString(KEY_EQ_BANDS, state.eqBandsDb.joinToString(","))
            .putBoolean(KEY_ATMOS_ENABLED, state.atmosEnabled)
            .putString(KEY_ATMOS_PROFILE, state.atmosProfile.name)
            .putInt(KEY_VOLUME_BOOST, state.volumeBoostPercent)
            .apply()
    }

    private fun loadPersistedDspState(): AudioDspState {
        val prefs = getSharedPreferences(PREFS_DSP, Context.MODE_PRIVATE)
        val eqPreset = runCatching {
            EqPreset.valueOf(prefs.getString(KEY_EQ_PRESET, EqPreset.BALANCED.name)!!)
        }.getOrDefault(EqPreset.BALANCED)
        val bands = prefs.getString(KEY_EQ_BANDS, null)
            ?.split(',')
            ?.mapNotNull { it.trim().toFloatOrNull() }
            ?.take(5)
            ?.takeIf { it.size == 5 }
            ?: eqPreset.gainsDb.toList()
        val atmosEnabled = prefs.getBoolean(KEY_ATMOS_ENABLED, true)
        val atmosProfile = runCatching {
            AtmosProfile.valueOf(prefs.getString(KEY_ATMOS_PROFILE, AtmosProfile.MOVIES.name)!!)
        }.getOrDefault(AtmosProfile.MOVIES)
        val volumeBoost = prefs.getInt(KEY_VOLUME_BOOST, 100).coerceIn(0, 200)
        return AudioDspState(
            eqPreset = eqPreset,
            eqBandsDb = bands,
            atmosEnabled = atmosEnabled,
            atmosProfile = atmosProfile,
            volumeBoostPercent = volumeBoost,
        )
    }

    private fun refreshBatteryState() {
        runCatching {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            batteryPercentFlow.value = if (level >= 0) ((level * 100) / scale).coerceIn(0, 100) else -1
            batteryChargingFlow.value = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        }
    }

    companion object {
        const val EXTRA_DOWNLOAD_ID = "extra_download_id"
        const val EXTRA_TARGET_URI = "extra_target_uri"
        const val EXTRA_TITLE = "extra_title"
        private const val PREFS_DSP = "vdm_audio_dsp_prefs"
        private const val KEY_EQ_PRESET = "eq_preset"
        private const val KEY_EQ_BANDS = "eq_bands"
        private const val KEY_ATMOS_ENABLED = "atmos_enabled"
        private const val KEY_ATMOS_PROFILE = "atmos_profile"
        private const val KEY_VOLUME_BOOST = "volume_boost"

        fun launch(context: Context, download: DownloadEntity, fallbackTarget: String? = null) {
            val target = fallbackTarget ?: download.outputUri ?: download.partialFilePath
            val check = MediaLaunchGuard.validateLocalOrRemote(
                context = context,
                target = target,
                fileName = download.fileName,
                mimeType = download.mimeType,
            )
            if (check is MediaLaunchCheck.Rejected) {
                val res = when (check.reason) {
                    MediaLaunchCheck.Reason.UNREADABLE_OR_DENIED -> R.string.msg_media_access_denied
                    MediaLaunchCheck.Reason.NON_MEDIA_FILE -> R.string.msg_media_not_playable
                    MediaLaunchCheck.Reason.MISSING_FILE -> R.string.msg_partial_not_ready
                }
                android.widget.Toast.makeText(context, context.getString(res), android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_DOWNLOAD_ID, download.id)
                putExtra(EXTRA_TARGET_URI, (check as MediaLaunchCheck.Allowed).resolvedTarget)
                putExtra(EXTRA_TITLE, download.fileName)
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            runCatching { context.startActivity(intent) }.onFailure { err ->
                val res = if (err is SecurityException) R.string.msg_media_access_denied else R.string.msg_media_not_playable
                android.widget.Toast.makeText(context, context.getString(res), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
}
