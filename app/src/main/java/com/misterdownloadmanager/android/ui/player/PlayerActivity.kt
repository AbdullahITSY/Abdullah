package com.misterdownloadmanager.android.ui.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import com.misterdownloadmanager.android.Opener
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.engine.GrowingFileDataSource
import com.misterdownloadmanager.android.engine.VdmLogger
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
import java.io.File

@androidx.annotation.OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private lateinit var core: DownloadManagerCore
    private lateinit var player: ExoPlayer
    private var mediaSession: MediaSession? = null
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val currentDownloadIdFlow = MutableStateFlow<String?>(null)
    private val fallbackTargetFlow = MutableStateFlow<String?>(null)
    private val fallbackTitleFlow = MutableStateFlow<String?>(null)
    private val isInPiPFlow = MutableStateFlow(false)

    @Volatile
    private var latestDownload: DownloadEntity? = null
    private var activeSourceKey: String? = null
    private var activeResumeAppliedForId: String? = null
    private var externalSubtitleConfig: MediaItem.SubtitleConfiguration? = null
    private var externalSubtitleNameState = MutableStateFlow<String?>(null)

    private var positionSaverJob: Job? = null
    private var videoAspectRatio: Rational = Rational(16, 9)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Mdm)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        core = DownloadManagerCore.getInstance(applicationContext)
        consumeIntent(intent)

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

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(adaptiveFactory, extractorsFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .build()

        mediaSession = MediaSession.Builder(this, player)
            .setId("vdm_player_${System.currentTimeMillis()}")
            .build()

        configureImmersiveSystemBars()

        requestedOrientation = PlayerOrientationMode.AUTO.activityOrientation

        setContent {
            val settings by core.settingsStore.settingsFlow.collectAsStateWithLifecycle(initialValue = com.misterdownloadmanager.android.data.VdmSettings())
            val downloadId by currentDownloadIdFlow.collectAsStateWithLifecycle()
            val fallbackTarget by fallbackTargetFlow.collectAsStateWithLifecycle()
            val fallbackTitle by fallbackTitleFlow.collectAsStateWithLifecycle()
            val isInPiP by isInPiPFlow.collectAsStateWithLifecycle()
            val externalSubName by externalSubtitleNameState.collectAsStateWithLifecycle()

            val downloadStateFlow = remember(downloadId) {
                downloadId?.let { core.repository.dao.observeById(it) }
            }
            val observedDownload = if (downloadStateFlow != null) {
                downloadStateFlow.collectAsStateWithLifecycle(initialValue = null).value
            } else {
                null
            }

            var isPlaying by remember { mutableStateOf(false) }
            var isBuffering by remember { mutableStateOf(true) }
            var currentPosMs by remember { mutableLongStateOf(0L) }
            var durationMs by remember { mutableLongStateOf(0L) }
            var bufferedPosMs by remember { mutableLongStateOf(0L) }
            var playbackError by remember { mutableStateOf<String?>(null) }
            var currentSpeed by remember { mutableFloatStateOf(1.0f) }
            var resizeMode by remember { mutableStateOf(PlayerResizeMode.FIT) }
            var orientationMode by remember { mutableStateOf(PlayerOrientationMode.AUTO) }

            val subtitlePickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri: Uri? ->
                if (uri != null) {
                    attachExternalSubtitle(uri)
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
                        val msg = error.localizedMessage ?: error.message ?: getString(R.string.player_playback_error)
                        playbackError = msg
                        VdmLogger.error(applicationContext, "PLAYER", "ExoPlayer playback error: $msg", error)
                    }
                }
                player.addListener(listener)
                onDispose { player.removeListener(listener) }
            }

            // Poll smooth playback timestamps for UI slider
            LaunchedEffect(player) {
                while (isActive) {
                    currentPosMs = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration
                    durationMs = if (dur != C.TIME_UNSET && dur > 0L) dur else 0L
                    bufferedPosMs = player.bufferedPosition.coerceAtLeast(0L)
                    delay(250L)
                }
            }

            // Bind download entity to ExoPlayer source & auto hot-swap when COMPLETED
            LaunchedEffect(observedDownload, fallbackTarget) {
                latestDownload = observedDownload
                val resolvedTarget = resolvePlayableTarget(observedDownload, fallbackTarget)
                if (resolvedTarget != null && resolvedTarget != activeSourceKey) {
                    val wasAlreadyPlaying = activeSourceKey != null
                    val preservePos = if (wasAlreadyPlaying) {
                        player.currentPosition.coerceAtLeast(0L)
                    } else {
                        observedDownload?.lastPlaybackPositionMs?.takeIf { it > 1500L } ?: 0L
                    }
                    val preservePlayWhenReady = if (wasAlreadyPlaying) player.playWhenReady else true

                    activeSourceKey = resolvedTarget
                    playbackError = null
                    loadMediaUri(
                        target = resolvedTarget,
                        startPositionMs = preservePos,
                        playWhenReady = preservePlayWhenReady,
                    )
                    if (!wasAlreadyPlaying && observedDownload != null) {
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

            val displayTitle = observedDownload?.fileName
                ?: fallbackTitle
                ?: getString(R.string.app_name)

            val pipSupported = remember {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
            }

            VdmTheme(themeMode = settings.themeMode) {
                VdmProPlayerScreen(
                    player = player,
                    title = displayTitle,
                    download = observedDownload,
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    currentPositionMs = currentPosMs,
                    durationMs = durationMs,
                    bufferedPositionMs = bufferedPosMs,
                    playbackError = playbackError,
                    currentSpeed = currentSpeed,
                    resizeMode = resizeMode,
                    orientationMode = orientationMode,
                    pipSupported = pipSupported,
                    isInPiPMode = isInPiP,
                    externalSubtitleName = externalSubName,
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
                    onSeekTo = { targetMs -> player.seekTo(targetMs.coerceAtLeast(0L)) },
                    onSeekBy = { deltaMs ->
                        val cur = player.currentPosition.coerceAtLeast(0L)
                        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                        val next = (cur + deltaMs).coerceAtLeast(0L).let { pos ->
                            if (dur != null) pos.coerceAtMost(dur) else pos
                        }
                        player.seekTo(next)
                    },
                    onSetSpeed = { speed ->
                        currentSpeed = speed
                        player.setPlaybackSpeed(speed)
                    },
                    onCycleResizeMode = { resizeMode = resizeMode.next() },
                    onCycleOrientation = {
                        val next = orientationMode.next()
                        orientationMode = next
                        requestedOrientation = next.activityOrientation
                    },
                    onEnterPiP = { enterPiPNow() },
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
                )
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        persistCurrentPosition()
        activeSourceKey = null
        activeResumeAppliedForId = null
        externalSubtitleConfig = null
        externalSubtitleNameState.value = null
        consumeIntent(intent)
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            player.isPlaying
        ) {
            enterPiPNow()
        }
    }

    override fun onStop() {
        super.onStop()
        persistCurrentPosition()
        if (!isInPictureInPictureMode) {
            player.pause()
        }
    }

    override fun onDestroy() {
        persistCurrentPosition()
        positionSaverJob?.cancel()
        activityScope.cancel()
        mediaSession?.release()
        mediaSession = null
        player.release()
        super.onDestroy()
    }

    private fun consumeIntent(intent: Intent?) {
        currentDownloadIdFlow.value = intent?.getStringExtra(EXTRA_DOWNLOAD_ID)
        fallbackTargetFlow.value = intent?.getStringExtra(EXTRA_TARGET_URI)
        fallbackTitleFlow.value = intent?.getStringExtra(EXTRA_TITLE)
    }

    private fun resolvePlayableTarget(download: DownloadEntity?, fallback: String?): String? {
        if (download != null) {
            if (download.status == DownloadStatus.COMPLETED && !download.outputUri.isNullOrBlank()) {
                val uri = download.outputUri
                if (uri.startsWith("content://") || File(uri).let { it.exists() && it.length() > 0L }) {
                    return uri
                }
            }
            val partial = download.partialFilePath
            if (!partial.isNullOrBlank() && File(partial).let { it.exists() && it.length() > 0L }) {
                return partial
            }
        }
        return fallback?.takeIf { target ->
            target.startsWith("content://") || File(target).let { it.exists() && it.length() > 0L }
        }
    }

    private fun loadMediaUri(
        target: String,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        val uri = if (target.startsWith("content://")) Uri.parse(target) else Uri.fromFile(File(target))
        val builder = MediaItem.Builder().setUri(uri)
        externalSubtitleConfig?.let { sub ->
            builder.setSubtitleConfigurations(listOf(sub))
        }
        player.setMediaItem(builder.build(), startPositionMs.coerceAtLeast(0L))
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    private fun attachExternalSubtitle(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val name = PlayerHelper.resolveDisplayName(this, uri)
        val mime = PlayerHelper.resolveSubtitleMimeType(this, uri)
        val config = MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(mime)
            .setLanguage("und")
            .setLabel(name)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        externalSubtitleConfig = config
        externalSubtitleNameState.value = name

        val pos = player.currentPosition.coerceAtLeast(0L)
        val wasPlaying = player.playWhenReady
        val target = activeSourceKey ?: return
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        loadMediaUri(target, pos, wasPlaying)
    }

    private fun persistCurrentPosition() {
        val id = currentDownloadIdFlow.value ?: return
        val pos = runCatching { player.currentPosition }.getOrDefault(0L)
        if (pos > 0L) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { core.repository.dao.updatePlaybackPosition(id, pos) }
            }
        }
    }

    private fun enterPiPNow() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val params = buildPipParams(player.isPlaying)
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

    companion object {
        const val EXTRA_DOWNLOAD_ID = "extra_download_id"
        const val EXTRA_TARGET_URI = "extra_target_uri"
        const val EXTRA_TITLE = "extra_title"

        fun launch(context: Context, download: DownloadEntity, fallbackTarget: String? = null) {
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_DOWNLOAD_ID, download.id)
                putExtra(EXTRA_TARGET_URI, fallbackTarget ?: download.outputUri ?: download.partialFilePath)
                putExtra(EXTRA_TITLE, download.fileName)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        }
    }
}
