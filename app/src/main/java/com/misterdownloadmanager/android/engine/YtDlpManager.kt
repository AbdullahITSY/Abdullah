package com.misterdownloadmanager.android.engine

import android.content.Context
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.SettingsStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class YtDlpStatusState(
    val initialized: Boolean = false,
    val installed: Boolean = false,
    val busy: Boolean = false,
    val version: String? = null,
    val message: String = "",
)

class YtDlpManager(
    private val context: Context,
    private val settingsStore: SettingsStore,
) {
    private val _state = MutableStateFlow(YtDlpStatusState())
    val state: StateFlow<YtDlpStatusState> = _state.asStateFlow()
    private val initMutex = Mutex()

    suspend fun ensureInitialized(): Result<Unit> = withContext(Dispatchers.IO) {
        initMutex.withLock {
            if (_state.value.initialized) return@withContext Result.success(Unit)
            runCatching {
                YoutubeDL.getInstance().init(context)
                runCatching { FFmpeg.getInstance().init(context) }
                val ver = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull()
                _state.value = _state.value.copy(
                    initialized = true,
                    installed = !ver.isNullOrBlank(),
                    version = ver,
                    message = if (!ver.isNullOrBlank()) {
                        context.getString(R.string.ytdlp_ready_ver, ver)
                    } else {
                        context.getString(R.string.ytdlp_initialized)
                    },
                )
                settingsStore.setYtDlpState(!ver.isNullOrBlank(), ver, System.currentTimeMillis())
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    initialized = false,
                    message = err.message ?: context.getString(R.string.ytdlp_init_failed),
                )
            }
        }
    }

    suspend fun installOrUpdate(channelName: String): Result<String> = withContext(Dispatchers.IO) {
        _state.value = _state.value.copy(
            busy = true,
            message = context.getString(R.string.ytdlp_initializing),
        )
        ensureInitialized().onFailure { err ->
            _state.value = _state.value.copy(
                busy = false,
                message = err.message ?: context.getString(R.string.ytdlp_init_failed),
            )
            return@withContext Result.failure(err)
        }

        val channel = if (channelName.equals("nightly", ignoreCase = true) ||
            channelName.equals("beta", ignoreCase = true)
        ) {
            YoutubeDL.UpdateChannel._NIGHTLY
        } else {
            YoutubeDL.UpdateChannel._STABLE
        }

        _state.value = _state.value.copy(
            busy = true,
            message = context.getString(R.string.ytdlp_updating_channel, channelName),
        )
        runCatching {
            val status = YoutubeDL.getInstance().updateYoutubeDL(context, channel)
            val version = YoutubeDL.getInstance().version(context) ?: "installed"
            val now = System.currentTimeMillis()
            settingsStore.setYtDlpState(true, version, now)
            val msg = when (status) {
                YoutubeDL.UpdateStatus.DONE -> context.getString(R.string.ytdlp_updated_to, version)
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> context.getString(R.string.ytdlp_up_to_date, version)
                else -> context.getString(R.string.ytdlp_ready_ver, version)
            }
            _state.value = YtDlpStatusState(
                initialized = true,
                installed = true,
                busy = false,
                version = version,
                message = msg,
            )
            msg
        }.onFailure { err ->
            _state.value = _state.value.copy(
                busy = false,
                message = err.message ?: context.getString(R.string.ytdlp_init_failed),
            )
        }
    }

    fun executeDownload(
        processId: String,
        url: String,
        outputDir: File,
        baseFileName: String,
        container: ContainerFormat,
        headers: Map<String, String>,
        onProgress: (percent: Float, etaSeconds: Long, line: String) -> Unit,
    ): File {
        outputDir.mkdirs()
        val cleanBase = baseFileName.substringBeforeLast('.').ifBlank { "video" }
        val outputTemplate = File(outputDir, "$cleanBase.%(ext)s").absolutePath

        val request = YoutubeDLRequest(url).apply {
            addOption("-o", outputTemplate)
            addOption("--no-mtime")
            addOption("-c")
            addOption("--merge-output-format", container.extension)
            addOption("--retries", "5")
            addOption("--fragment-retries", "5")

            headers.forEach { (key, value) ->
                when {
                    key.equals("User-Agent", ignoreCase = true) -> addOption("--user-agent", value)
                    key.equals("Referer", ignoreCase = true) -> addOption("--referer", value)
                    else -> addOption("--add-header", "$key:$value")
                }
            }
        }

        YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
            onProgress(progress, etaInSeconds, line)
        }

        val expected = File(outputDir, "$cleanBase.${container.extension}")
        if (expected.exists() && expected.length() > 0L) return expected

        return outputDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.lastModified() }
            ?: throw IllegalStateException("yt-dlp finished without producing output file")
    }

    fun cancelProcess(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }
}
