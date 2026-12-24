package com.misterdownloadmanager.android.engine

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.misterdownloadmanager.android.BrowserTabs
import com.misterdownloadmanager.android.data.DownloadStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

enum class OperatingMode {
    NORMAL_MODE,
    MOVIE_FOCUS_MODE,
    MOVIE_FOCUS_EXITING,
}

data class FocusModeSnapshot(
    val mode: OperatingMode = OperatingMode.NORMAL_MODE,
    val focusedDownloadId: String? = null,
    val pausedByFocusIds: Set<String> = emptySet(),
    val enteredAtMs: Long = 0L,
    val thermalSeverity: Int = 0,
) {
    val isMovieFocusActive: Boolean
        get() = mode == OperatingMode.MOVIE_FOCUS_MODE
}

data class FocusedDownloadProgress(
    val downloadId: String,
    val status: DownloadStatus,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val segmentsDone: Int,
    val segmentsTotal: Int,
    val downloadedDurationMs: Long,
    val totalDurationMs: Long,
    val progressiveReady: Boolean,
)

/**
 * Pure JVM, deterministic operating-mode state machine.
 * Uses token ownership so overlapping Activity launches/destroys never leave the app stuck
 * in [OperatingMode.MOVIE_FOCUS_MODE] or prematurely exit while another player is still active.
 */
internal class OperatingModeController(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val tokenCounter = AtomicInteger(0)
    private var activeToken: Int = 0

    private val _snapshot = MutableStateFlow(FocusModeSnapshot())
    val snapshot: StateFlow<FocusModeSnapshot> = _snapshot.asStateFlow()

    private val _mode = MutableStateFlow(OperatingMode.NORMAL_MODE)
    val mode: StateFlow<OperatingMode> = _mode.asStateFlow()

    fun enterFocus(
        downloadId: String?,
        pauseOtherDownloads: (focusedId: String?) -> Set<String> = { emptySet() },
        suspendSubsystems: () -> Unit = {},
    ): Int {
        val paused: Set<String>
        val needsSuspend: Boolean
        val token: Int
        synchronized(lock) {
            token = tokenCounter.incrementAndGet()
            activeToken = token
            val current = _snapshot.value
            if (current.mode == OperatingMode.MOVIE_FOCUS_MODE) {
                // Already in focus mode; update focused movie target without losing previously paused IDs
                val mergedPaused = if (downloadId != null) {
                    current.pausedByFocusIds - downloadId
                } else {
                    current.pausedByFocusIds
                }
                _snapshot.value = current.copy(
                    focusedDownloadId = downloadId,
                    pausedByFocusIds = mergedPaused,
                )
                return token
            }
            needsSuspend = true
            paused = pauseOtherDownloads(downloadId)
            val next = FocusModeSnapshot(
                mode = OperatingMode.MOVIE_FOCUS_MODE,
                focusedDownloadId = downloadId,
                pausedByFocusIds = paused,
                enteredAtMs = clockMs(),
                thermalSeverity = current.thermalSeverity,
            )
            _snapshot.value = next
            _mode.value = OperatingMode.MOVIE_FOCUS_MODE
        }
        if (needsSuspend) {
            suspendSubsystems()
        }
        return token
    }

    fun updateFocusedDownload(downloadId: String?) {
        synchronized(lock) {
            val current = _snapshot.value
            if (current.mode != OperatingMode.MOVIE_FOCUS_MODE) return
            _snapshot.value = current.copy(
                focusedDownloadId = downloadId,
                pausedByFocusIds = if (downloadId != null) current.pausedByFocusIds - downloadId else current.pausedByFocusIds,
            )
        }
    }

    fun updateThermalSeverity(severity: Int) {
        synchronized(lock) {
            val current = _snapshot.value
            if (current.thermalSeverity == severity) return
            _snapshot.value = current.copy(thermalSeverity = severity)
        }
    }

    fun exitFocus(
        token: Int,
        resumeDownloads: (Set<String>) -> Unit = {},
        restoreSubsystems: () -> Unit = {},
    ): Boolean {
        val idsToResume: Set<String>
        synchronized(lock) {
            if (token != activeToken) return false
            val current = _snapshot.value
            if (current.mode == OperatingMode.NORMAL_MODE) return false

            idsToResume = current.pausedByFocusIds
            _snapshot.value = current.copy(mode = OperatingMode.MOVIE_FOCUS_EXITING)
            _mode.value = OperatingMode.MOVIE_FOCUS_EXITING
        }

        // Release playback-only hooks first, then return cleanly to NORMAL_MODE
        try {
            restoreSubsystems()
        } finally {
            synchronized(lock) {
                if (token == activeToken) {
                    activeToken = 0
                    val thermal = _snapshot.value.thermalSeverity
                    _snapshot.value = FocusModeSnapshot(
                        mode = OperatingMode.NORMAL_MODE,
                        thermalSeverity = thermal,
                    )
                    _mode.value = OperatingMode.NORMAL_MODE
                }
            }
            if (idsToResume.isNotEmpty()) {
                resumeDownloads(idsToResume)
            }
        }
        return true
    }

    fun isDownloadAllowed(downloadId: String): Boolean {
        val snap = _snapshot.value
        return when (snap.mode) {
            OperatingMode.NORMAL_MODE -> true
            OperatingMode.MOVIE_FOCUS_MODE -> snap.focusedDownloadId != null && snap.focusedDownloadId == downloadId
            OperatingMode.MOVIE_FOCUS_EXITING -> true
        }
    }

    fun isCastAllowed(): Boolean = _snapshot.value.mode == OperatingMode.NORMAL_MODE

    fun isBackgroundWorkAllowed(): Boolean = _snapshot.value.mode == OperatingMode.NORMAL_MODE
}

/**
 * Application-wide coordinator for mandatory [OperatingMode.MOVIE_FOCUS_MODE].
 * Isolates CPU, memory, network, and UI rendering strictly to the active video playback and its
 * matching download.
 */
object AppOperatingModeManager {
    private val controller = OperatingModeController()
    private val mainHandler = Handler(Looper.getMainLooper())

    val snapshot: StateFlow<FocusModeSnapshot> = controller.snapshot
    val mode: StateFlow<OperatingMode> = controller.mode

    val isMovieFocusActive: Boolean
        get() = controller.snapshot.value.isMovieFocusActive

    val focusedDownloadId: String?
        get() = controller.snapshot.value.focusedDownloadId

    fun isDownloadAllowed(downloadId: String): Boolean = controller.isDownloadAllowed(downloadId)

    fun isCastAllowed(): Boolean = controller.isCastAllowed()

    fun isBackgroundWorkAllowed(): Boolean = controller.isBackgroundWorkAllowed()

    private var thermalListener: Any? = null
    private var appContextRef: Context? = null

    fun enterMovieFocus(context: Context, downloadId: String?): Int {
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        val core = DownloadManagerCore.getInstance(appCtx)

        val token = controller.enterFocus(
            downloadId = downloadId,
            pauseOtherDownloads = { focusedId ->
                core.enterMovieFocusIsolation(focusedId)
            },
            suspendSubsystems = {
                // 1. Stop Wi-Fi Cast / local streaming immediately
                runCatching { WifiStreamService.stopStreaming(appCtx) }

                // 2. Suspend non-essential browser tabs & destroy live Chromium WebViews after saving URLs
                val destroyBrowser = {
                    runCatching { BrowserTabs.saveAndDestroyAll(appCtx) }
                    Unit
                }
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    destroyBrowser()
                } else {
                    mainHandler.post(destroyBrowser)
                }

                // 3. Cancel any idle yt-dlp process not belonging to focused movie
                runCatching { core.cancelOtherYtDlpProcesses(downloadId) }

                // 4. Register lightweight thermal listener ONLY while in Movie Focus Mode
                registerThermalListener(appCtx)

                VdmLogger.info(appCtx, "FOCUS", "Entered MOVIE_FOCUS_MODE (focusedId=${downloadId ?: "local"})")
            },
        )
        return token
    }

    fun updateFocusedDownload(context: Context, downloadId: String?) {
        controller.updateFocusedDownload(downloadId)
        val appCtx = context.applicationContext ?: context
        runCatching {
            val core = DownloadManagerCore.getInstance(appCtx)
            core.enterMovieFocusIsolation(downloadId)
            core.cancelOtherYtDlpProcesses(downloadId)
        }
    }

    fun exitMovieFocus(context: Context, token: Int) {
        val appCtx = context.applicationContext ?: context
        val core = DownloadManagerCore.getInstance(appCtx)
        val exited = controller.exitFocus(
            token = token,
            resumeDownloads = { pausedIds ->
                core.exitMovieFocusIsolation(pausedIds)
            },
            restoreSubsystems = {
                unregisterThermalListener(appCtx)
                WatchPriorityCoordinator.clearAll()
                VdmLogger.info(appCtx, "FOCUS", "Exiting MOVIE_FOCUS_MODE -> NORMAL_MODE")
            },
        )
        if (!exited) return
    }

    private fun registerThermalListener(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (thermalListener != null) return
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java) ?: return
            controller.updateThermalSeverity(pm.currentThermalStatus)
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                controller.updateThermalSeverity(status)
            }
            pm.addThermalStatusListener(mainHandler::post, listener)
            thermalListener = listener
        }
    }

    private fun unregisterThermalListener(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val existing = thermalListener as? PowerManager.OnThermalStatusChangedListener ?: return
        thermalListener = null
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java) ?: return
            pm.removeThermalStatusListener(existing)
        }
    }
}
