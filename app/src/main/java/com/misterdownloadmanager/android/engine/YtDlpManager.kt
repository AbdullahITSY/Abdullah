package com.misterdownloadmanager.android.engine

import android.content.Context
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.SettingsStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeoutException

data class YtDlpStatusState(
    val initialized: Boolean = false,
    val installed: Boolean = false,
    val busy: Boolean = false,
    val version: String? = null,
    val message: String = "",
)

data class YtDlpFormatOption(
    val formatSelector: String,
    val resolutionLabel: String,
    val resolutionHeight: Int,
    val ext: String,
    val fileSizeBytes: Long,
    val isAudioOnly: Boolean = false,
    val audioFormatExt: String? = null,
)

data class YtDlpSubtitleOption(
    val langCode: String,
    val label: String,
    val isAuto: Boolean,
)

data class MediaAnalysisResult(
    val url: String,
    val title: String,
    val uploader: String?,
    val durationSec: Long,
    val thumbnailUrl: String?,
    val videoFormats: List<YtDlpFormatOption>,
    val audioFormats: List<YtDlpFormatOption>,
    val subtitles: List<YtDlpSubtitleOption>,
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
                    .onFailure { VdmLogger.warn(context, "FFMPEG", "FFmpeg init warning: ${it.message}") }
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
                VdmLogger.info(context, "YTDLP", "Initialized yt-dlp (${ver ?: "unknown"})")
            }.onFailure { err ->
                VdmLogger.error(context, "YTDLP", "Initialization failed", err)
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
            VdmLogger.info(context, "YTDLP", msg)
            _state.value = YtDlpStatusState(
                initialized = true,
                installed = true,
                busy = false,
                version = version,
                message = msg,
            )
            msg
        }.onFailure { err ->
            VdmLogger.error(context, "YTDLP", "Update failed", err)
            _state.value = _state.value.copy(
                busy = false,
                message = err.message ?: context.getString(R.string.ytdlp_init_failed),
            )
        }
    }

    suspend fun analyzeUrl(
        url: String,
        headers: Map<String, String> = emptyMap(),
        defaultUserAgent: String = HttpHeaderClient.DEFAULT_USER_AGENT,
    ): Result<MediaAnalysisResult> = withContext(Dispatchers.IO) {
        val processId = "analyze_${System.currentTimeMillis()}_${url.hashCode().toUInt()}"
        val recentOutput = Collections.synchronizedList(mutableListOf<String>())
        var timedOut = false

        try {
            val result = withTimeout(30_000L) {
                ensureInitialized().getOrThrow()
                val watchdog = launch {
                    delay(29_000L)
                    timedOut = true
                    VdmLogger.warn(context, "ANALYZE", "yt-dlp timed out after 30s for $url; terminating process")
                    cancelProcess(processId)
                }
                val worker = async(Dispatchers.IO) {
                    val request = YoutubeDLRequest(url).apply {
                        addOption("--dump-json")
                        addOption("--no-playlist")
                        addOption("--no-warnings")
                        addOption("--socket-timeout", "15")
                        addOption("--retries", "2")
                        applyHeaders(this, headers, defaultUserAgent)
                    }
                    val response = YoutubeDL.getInstance().execute(request, processId) { _, _, line ->
                        if (line.isNotBlank()) {
                            recentOutput.add(line)
                            if (recentOutput.size > 40) {
                                runCatching { recentOutput.removeAt(0) }
                            }
                        }
                    }
                    val rawOut = runCatching { response.out.trim() }.getOrDefault("")
                    val rawErr = runCatching { response.err.trim() }.getOrDefault("")
                    if (rawErr.isNotBlank()) {
                        recentOutput.add("stderr: $rawErr")
                    }
                    val jsonStart = rawOut.indexOf('{')
                    if (jsonStart < 0) {
                        val details = rawErr.ifBlank { recentOutput.joinToString("\n") }.ifBlank { "No JSON metadata returned" }
                        throw IllegalStateException("yt-dlp did not return JSON metadata: $details")
                    }
                    val json = JSONObject(rawOut.substring(jsonStart))
                    parseAnalysisJson(url, json)
                }
                try {
                    worker.await()
                } finally {
                    watchdog.cancel()
                    if (worker.isActive) {
                        cancelProcess(processId)
                        worker.cancel()
                    }
                }
            }
            VdmLogger.info(
                context,
                "ANALYZE",
                "Analyzed ${result.title} (${result.videoFormats.size} qualities, ${result.subtitles.size} subs)",
            )
            Result.success(result)
        } catch (t: Throwable) {
            cancelProcess(processId)
            if (t is CancellationException && t !is TimeoutCancellationException && !timedOut) {
                throw t
            }
            val stderrSummary = buildString {
                val base = when {
                    timedOut || t is TimeoutCancellationException ->
                        "Analysis timed out after 30s (yt-dlp took too long or site blocked metadata request)."
                    t is YoutubeDLException -> t.message ?: "yt-dlp process failed"
                    else -> t.localizedMessage ?: t.message ?: t.javaClass.simpleName
                }
                append(base)
                val captured = recentOutput.joinToString("\n").trim()
                if (captured.isNotBlank() && !base.contains(captured)) {
                    append("\n").append(captured.takeLast(600))
                }
            }
            VdmLogger.error(
                context,
                "ANALYZE",
                "Format analysis failed for $url: $stderrSummary",
                if (t is TimeoutCancellationException) TimeoutException(stderrSummary) else t,
            )
            Result.failure(IllegalStateException(stderrSummary, t))
        }
    }

    private fun parseAnalysisJson(sourceUrl: String, json: JSONObject): MediaAnalysisResult {
        val title = json.optString("title").takeIf { it.isNotBlank() && it != "null" }
            ?: json.optString("fulltitle").takeIf { it.isNotBlank() && it != "null" }
            ?: "video_${System.currentTimeMillis()}"
        val uploader = json.optString("uploader").takeIf { it.isNotBlank() && it != "null" }
            ?: json.optString("channel").takeIf { it.isNotBlank() && it != "null" }
        val durationSec = json.optDouble("duration", 0.0).toLong().coerceAtLeast(0L)
        val thumb = json.optString("thumbnail").takeIf { it.isNotBlank() && it != "null" }

        val byHeight = linkedMapOf<Int, YtDlpFormatOption>()
        val formatsArr = json.optJSONArray("formats")
        if (formatsArr != null) {
            for (i in 0 until formatsArr.length()) {
                val f = formatsArr.optJSONObject(i) ?: continue
                val formatId = f.optString("format_id").takeIf { it.isNotBlank() } ?: continue
                val vcodec = f.optString("vcodec", "none")
                val acodec = f.optString("acodec", "none")
                val height = f.optInt("height", 0)
                val ext = f.optString("ext", "mp4").lowercase()
                if (vcodec == "none" || height <= 0) continue

                val approxBytes = f.optLong("filesize", -1L).takeIf { it > 0L }
                    ?: f.optLong("filesize_approx", -1L)
                val hasAudio = acodec != "none" && acodec.isNotBlank()
                val selector = if (hasAudio) {
                    formatId
                } else {
                    "$formatId+bestaudio/best[height<=$height]/best"
                }

                val existing = byHeight[height]
                // Prefer MP4/combined streams or larger filesize accuracy for the same resolution
                if (existing == null || (ext == "mp4" && existing.ext != "mp4") || (approxBytes > 0 && existing.fileSizeBytes <= 0)) {
                    byHeight[height] = YtDlpFormatOption(
                        formatSelector = selector,
                        resolutionLabel = "${height}p",
                        resolutionHeight = height,
                        ext = if (ext == "webm" || ext == "mp4") ext else "mp4",
                        fileSizeBytes = approxBytes,
                        isAudioOnly = false,
                    )
                }
            }
        }

        val sortedVideos = buildList {
            add(
                YtDlpFormatOption(
                    formatSelector = "bestvideo+bestaudio/best",
                    resolutionLabel = "Best",
                    resolutionHeight = 9999,
                    ext = "mp4",
                    fileSizeBytes = -1L,
                )
            )
            addAll(byHeight.values.sortedByDescending { it.resolutionHeight })
        }

        val audioOptions = listOf(
            YtDlpFormatOption(
                formatSelector = "bestaudio/best",
                resolutionLabel = "M4A Audio",
                resolutionHeight = 0,
                ext = "m4a",
                fileSizeBytes = -1L,
                isAudioOnly = true,
                audioFormatExt = "m4a",
            ),
            YtDlpFormatOption(
                formatSelector = "bestaudio/best",
                resolutionLabel = "MP3 Audio",
                resolutionHeight = 0,
                ext = "mp3",
                fileSizeBytes = -1L,
                isAudioOnly = true,
                audioFormatExt = "mp3",
            ),
        )

        val subtitleList = mutableListOf<YtDlpSubtitleOption>()
        val seenLang = hashSetOf<String>()

        fun collectSubs(obj: JSONObject?, isAuto: Boolean) {
            if (obj == null) return
            val keys = obj.keys()
            while (keys.hasNext()) {
                val code = keys.next()
                if (code == "live_chat" || !seenLang.add(code)) continue
                val arr = obj.optJSONArray(code)
                val langName = arr?.optJSONObject(0)?.optString("name")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: runCatching { Locale.forLanguageTag(code).displayName }.getOrNull()
                    ?: code
                subtitleList += YtDlpSubtitleOption(
                    langCode = code,
                    label = langName,
                    isAuto = isAuto,
                )
                if (subtitleList.size >= 24) return
            }
        }

        collectSubs(json.optJSONObject("subtitles"), isAuto = false)
        if (subtitleList.size < 16) {
            collectSubs(json.optJSONObject("automatic_captions"), isAuto = true)
        }

        return MediaAnalysisResult(
            url = sourceUrl,
            title = title,
            uploader = uploader,
            durationSec = durationSec,
            thumbnailUrl = thumb,
            videoFormats = sortedVideos,
            audioFormats = audioOptions,
            subtitles = subtitleList,
        )
    }

    fun executeDownload(
        processId: String,
        url: String,
        outputDir: File,
        baseFileName: String,
        container: ContainerFormat,
        headers: Map<String, String>,
        formatId: String? = null,
        audioOnlyExt: String? = null,
        subtitleLang: String? = null,
        embedSubtitles: Boolean = false,
        defaultUserAgent: String = HttpHeaderClient.DEFAULT_USER_AGENT,
        onProgress: (percent: Float, etaSeconds: Long, line: String) -> Unit,
    ): File {
        outputDir.mkdirs()
        val cleanBase = baseFileName.substringBeforeLast('.').ifBlank { "video" }
        val outputTemplate = File(outputDir, "$cleanBase.%(ext)s").absolutePath

        val request = YoutubeDLRequest(url).apply {
            addOption("-o", outputTemplate)
            addOption("--no-mtime")
            addOption("--no-playlist")
            addOption("-c")
            addOption("--retries", "5")
            addOption("--fragment-retries", "5")

            if (!audioOnlyExt.isNullOrBlank()) {
                addOption("-f", formatId ?: "bestaudio/best")
                addOption("-x")
                addOption("--audio-format", audioOnlyExt)
                addOption("--audio-quality", "0")
            } else {
                if (!formatId.isNullOrBlank()) {
                    addOption("-f", formatId)
                }
                addOption("--merge-output-format", container.extension)
            }

            if (!subtitleLang.isNullOrBlank()) {
                addOption("--write-subs")
                addOption("--write-auto-subs")
                addOption("--sub-langs", subtitleLang)
                if (embedSubtitles && audioOnlyExt.isNullOrBlank()) {
                    addOption("--embed-subs")
                }
            }

            applyHeaders(this, headers, defaultUserAgent)
        }

        YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
            onProgress(progress, etaInSeconds, line)
        }

        val targetExt = audioOnlyExt?.takeIf { it.isNotBlank() } ?: container.extension
        val expected = File(outputDir, "$cleanBase.$targetExt")
        if (expected.exists() && expected.length() > 0L) return expected

        return outputDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") && !it.name.endsWith(".vtt") && !it.name.endsWith(".srt") }
            ?.maxByOrNull { it.lastModified() }
            ?: throw IllegalStateException("yt-dlp finished without producing output file")
    }

    private fun applyHeaders(
        request: YoutubeDLRequest,
        headers: Map<String, String>,
        defaultUserAgent: String,
    ) {
        var hasUa = false
        headers.forEach { (key, value) ->
            when {
                key.equals("User-Agent", ignoreCase = true) -> {
                    hasUa = true
                    request.addOption("--user-agent", value)
                }
                key.equals("Referer", ignoreCase = true) -> request.addOption("--referer", value)
                else -> request.addOption("--add-header", "$key:$value")
            }
        }
        if (!hasUa && defaultUserAgent.isNotBlank()) {
            request.addOption("--user-agent", defaultUserAgent)
        }
    }

    fun cancelProcess(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }
}
