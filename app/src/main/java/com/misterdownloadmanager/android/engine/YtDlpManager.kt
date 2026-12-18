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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException

data class YtDlpStatusState(
    val initialized: Boolean = false,
    val installed: Boolean = false,
    val busy: Boolean = false,
    val version: String? = null,
    val hasCookies: Boolean = false,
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
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var autoUpdateAttempted = false

    internal val analysisCache = AnalysisCache()

    fun prewarm() {
        bgScope.launch {
            ensureInitialized()
        }
    }

    fun clearAnalysisCache() {
        analysisCache.clear()
    }

    fun refreshCookieFlag() {
        _state.value = _state.value.copy(hasCookies = YtDlpCookieManager.hasCookies(context))
    }

    suspend fun ensureInitialized(): Result<Unit> = withContext(Dispatchers.IO) {
        initMutex.withLock {
            val cookiesPresent = YtDlpCookieManager.hasCookies(context)
            if (_state.value.initialized) {
                _state.value = _state.value.copy(hasCookies = cookiesPresent)
                return@withContext Result.success(Unit)
            }
            runCatching {
                YoutubeDL.getInstance().init(context)
                runCatching { FFmpeg.getInstance().init(context) }
                    .onFailure { VdmLogger.warn(context, "FFMPEG", "FFmpeg init warning: ${it.message}") }
                val ver = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull()
                _state.value = _state.value.copy(
                    initialized = true,
                    installed = !ver.isNullOrBlank(),
                    version = ver,
                    hasCookies = cookiesPresent,
                    message = if (!ver.isNullOrBlank()) {
                        context.getString(R.string.ytdlp_ready_ver, ver)
                    } else {
                        context.getString(R.string.ytdlp_initialized)
                    },
                )
                settingsStore.setYtDlpState(!ver.isNullOrBlank(), ver, System.currentTimeMillis())
                VdmLogger.info(context, "YTDLP", "Initialized yt-dlp (${ver ?: "unknown"})")

                if (isVersionStale(ver) && !autoUpdateAttempted) {
                    autoUpdateAttempted = true
                    bgScope.launch {
                        VdmLogger.info(context, "YTDLP", "yt-dlp version ($ver) looks stale; triggering background update")
                        val channel = runCatching { settingsStore.snapshot().updateChannel }.getOrDefault("stable")
                        installOrUpdate(channel)
                    }
                }
            }.onFailure { err ->
                VdmLogger.error(context, "YTDLP", "Initialization failed", err)
                _state.value = _state.value.copy(
                    initialized = false,
                    hasCookies = cookiesPresent,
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
                hasCookies = YtDlpCookieManager.hasCookies(context),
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
        bypassCache: Boolean = false,
    ): Result<MediaAnalysisResult> = withContext(Dispatchers.IO) {
        val startNanos = System.nanoTime()
        val cookiePresentAtStart = YtDlpCookieManager.hasCookies(context)
        val cacheKey = AnalysisCache.buildKey(url, cookiePresentAtStart)
        if (!bypassCache) {
            analysisCache.get(cacheKey)?.let { cached ->
                val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
                VdmLogger.info(
                    context,
                    "ANALYZE",
                    "Analyzed ${cached.title} (${cached.videoFormats.size} qualities) in ${elapsedMs}ms (cached=true)",
                )
                return@withContext Result.success(cached)
            }
        }

        val processId = "analyze_${System.currentTimeMillis()}_${url.hashCode().toUInt()}"
        val recentOutput = Collections.synchronizedList(mutableListOf<String>())
        var timedOut = false

        try {
            val result = withTimeout(40_000L) {
                ensureInitialized().getOrThrow()
                val watchdog = launch {
                    delay(38_500L)
                    timedOut = true
                    VdmLogger.warn(context, "ANALYZE", "yt-dlp timed out after 38s; terminating process")
                    cancelProcess(processId)
                }
                val worker = async(Dispatchers.IO) {
                    val isYt = isYouTubeUrl(url)
                    val cookieFile = if (isYt) null else YtDlpCookieManager.getCookieFileIfValid(context)
                    if (isYt) {
                        var lastErr: Throwable? = null
                        for (attempt in YOUTUBE_NO_LOGIN_CLIENTS.indices) {
                            if (timedOut) break
                            recentOutput.clear()
                            val clientArg = buildYoutubeExtractorArg(hasCookies = false, attempt = attempt)
                            try {
                                return@async runSingleAnalyze(
                                    processId = if (attempt == 0) processId else "${processId}_fb$attempt",
                                    url = url,
                                    headers = headers,
                                    defaultUserAgent = defaultUserAgent,
                                    cookieFile = null,
                                    youtubeExtractorArg = clientArg,
                                    recentOutput = recentOutput,
                                )
                            } catch (err: Throwable) {
                                lastErr = err
                                VdmLogger.warn(
                                    context,
                                    "ANALYZE",
                                    "No-login YouTube client '${YOUTUBE_NO_LOGIN_CLIENTS[attempt]}' failed: ${err.message?.take(120)}",
                                )
                            }
                        }
                        throw lastErr ?: IllegalStateException("All no-login YouTube clients failed")
                    } else {
                        runSingleAnalyze(
                            processId = processId,
                            url = url,
                            headers = headers,
                            defaultUserAgent = defaultUserAgent,
                            cookieFile = cookieFile,
                            youtubeExtractorArg = null,
                            recentOutput = recentOutput,
                        )
                    }
                }
                try {
                    worker.await()
                } finally {
                    watchdog.cancel()
                    if (worker.isActive) {
                        cancelProcess(processId)
                        cancelProcess("${processId}_fb")
                        worker.cancel()
                    }
                }
            }
            analysisCache.put(cacheKey, result)
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
            VdmLogger.info(
                context,
                "ANALYZE",
                "Analyzed ${result.title} (${result.videoFormats.size} qualities, ${result.subtitles.size} subs) in ${elapsedMs}ms (cached=false)",
            )
            Result.success(result)
        } catch (t: Throwable) {
            cancelProcess(processId)
            cancelProcess("${processId}_fb")
            if (t is CancellationException && t !is TimeoutCancellationException && !timedOut) {
                throw t
            }
            val stderrSummary = buildString {
                val base = when {
                    timedOut || t is TimeoutCancellationException ->
                        "Analysis timed out (yt-dlp took too long or site blocked metadata request)."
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
                "Format analysis failed: $stderrSummary",
                if (t is TimeoutCancellationException) TimeoutException(stderrSummary) else t,
            )
            Result.failure(IllegalStateException(stderrSummary, t))
        }
    }

    private fun runSingleAnalyze(
        processId: String,
        url: String,
        headers: Map<String, String>,
        defaultUserAgent: String,
        cookieFile: File?,
        youtubeExtractorArg: String?,
        recentOutput: MutableList<String>,
    ): MediaAnalysisResult {
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-json")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
            addOption("--socket-timeout", "10")
            addOption("--retries", "1")
            if (cookieFile != null) {
                addOption("--cookies", cookieFile.absolutePath)
            }
            if (isYouTubeUrl(url) && !youtubeExtractorArg.isNullOrBlank()) {
                addOption("--extractor-args", youtubeExtractorArg)
            }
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
        return parseAnalysisJson(url, json)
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
        val isYt = isYouTubeUrl(url)
        val cookieFile = if (isYt) null else YtDlpCookieManager.getCookieFileIfValid(context)
        val attempts = if (isYt) YOUTUBE_NO_LOGIN_CLIENTS.indices else 0..0
        var lastErr: Throwable? = null

        for (attempt in attempts) {
            try {
                val request = YoutubeDLRequest(url).apply {
                    addOption("-o", outputTemplate)
                    addOption("--no-mtime")
                    addOption("--no-playlist")
                    addOption("-c")
                    addOption("--retries", "5")
                    addOption("--fragment-retries", "5")
                    if (cookieFile != null) {
                        addOption("--cookies", cookieFile.absolutePath)
                    }
                    if (isYt) {
                        addOption("--extractor-args", buildYoutubeExtractorArg(hasCookies = false, attempt = attempt))
                    }

                    if (!audioOnlyExt.isNullOrBlank()) {
                        addOption("-f", formatId ?: "bestaudio/best")
                        addOption("-x")
                        addOption("--audio-format", audioOnlyExt)
                        addOption("--audio-quality", "0")
                    } else {
                        if (!formatId.isNullOrBlank()) {
                            addOption("-f", formatId)
                        }
                        // Lossless container remux only when yt-dlp must merge separate video+audio streams
                        addOption("--merge-output-format", "mp4/mkv")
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

                YoutubeDL.getInstance().execute(request, if (attempt == 0) processId else "${processId}_fb$attempt") { progress, etaInSeconds, line ->
                    onProgress(progress, etaInSeconds, line)
                }
                lastErr = null
                break
            } catch (err: Throwable) {
                lastErr = err
                if (!isYt || attempt == YOUTUBE_NO_LOGIN_CLIENTS.lastIndex) throw err
                VdmLogger.warn(
                    context,
                    "YTDLP",
                    "YouTube download client '${YOUTUBE_NO_LOGIN_CLIENTS[attempt]}' failed, trying next fallback: ${err.message?.take(120)}",
                )
            }
        }
        if (lastErr != null) throw lastErr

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
                key.equals("Cookie", ignoreCase = true) -> Unit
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

    companion object {
        fun isVersionStale(version: String?, today: LocalDate = LocalDate.now()): Boolean {
            if (version.isNullOrBlank()) return true
            val match = Regex("""(\d{4})\.(\d{2})\.(\d{2})""").find(version) ?: return true
            return runCatching {
                val parsed = LocalDate.of(
                    match.groupValues[1].toInt(),
                    match.groupValues[2].toInt(),
                    match.groupValues[3].toInt(),
                )
                ChronoUnit.DAYS.between(parsed, today) > 25L
            }.getOrDefault(true)
        }

        fun isYouTubeUrl(url: String): Boolean {
            val lower = url.lowercase(Locale.US)
            return lower.contains("youtube.com") ||
                lower.contains("youtu.be") ||
                lower.contains("youtube-nocookie.com")
        }

        fun isBotOrAuthError(errorText: String?): Boolean {
            val lower = errorText?.lowercase(Locale.US).orEmpty()
            return lower.contains("sign in to confirm") ||
                lower.contains("not a bot") ||
                lower.contains("cookies") ||
                lower.contains("login required") ||
                lower.contains("unable to extract yt initial data") ||
                lower.contains("http error 403")
        }

        val YOUTUBE_NO_LOGIN_CLIENTS = listOf("ios", "android", "tv_embedded", "mweb")

        /**
         * Strict no-login YouTube client fallback chain (`IOS -> ANDROID -> TV_EMBEDDED -> MWEB`).
         * Never requires Google sign-in or cookies.
         */
        fun buildYoutubeExtractorArg(hasCookies: Boolean, attempt: Int): String {
            val idx = attempt.coerceIn(0, YOUTUBE_NO_LOGIN_CLIENTS.lastIndex)
            val primary = YOUTUBE_NO_LOGIN_CLIENTS[idx]
            val fallbacks = YOUTUBE_NO_LOGIN_CLIENTS.drop(idx).joinToString(",")
            return if (fallbacks.isNotEmpty()) {
                "youtube:player_client=$fallbacks"
            } else {
                "youtube:player_client=$primary"
            }
        }

        fun parseAnalysisJson(sourceUrl: String, json: JSONObject): MediaAnalysisResult {
            val title = json.optString("title").takeIf { it.isNotBlank() && it != "null" }
                ?: json.optString("fulltitle").takeIf { it.isNotBlank() && it != "null" }
                ?: "video_${System.currentTimeMillis()}"
            val uploader = json.optString("uploader").takeIf { it.isNotBlank() && it != "null" }
                ?: json.optString("channel").takeIf { it.isNotBlank() && it != "null" }
            val durationSec = json.optDouble("duration", 0.0).toLong().coerceAtLeast(0L)
            val thumb = json.optString("thumbnail").takeIf { it.isNotBlank() && it != "null" }

            val byHeight = linkedMapOf<Int, YtDlpFormatOption>()
            val unHeighted = mutableListOf<YtDlpFormatOption>()
            val formatsArr = json.optJSONArray("formats")
            if (formatsArr != null) {
                for (i in 0 until formatsArr.length()) {
                    val f = formatsArr.optJSONObject(i) ?: continue
                    val formatId = f.optString("format_id").takeIf { it.isNotBlank() } ?: continue
                    val vcodec = f.optString("vcodec", "").lowercase(Locale.US)
                    val acodec = f.optString("acodec", "none").lowercase(Locale.US)
                    val height = f.optInt("height", 0)
                    val width = f.optInt("width", 0)
                    val ext = f.optString("ext", "mp4").lowercase(Locale.US)

                    // Skip pure audio-only streams or non-media manifests
                    if (vcodec == "none") continue
                    if (ext in setOf("mhtml", "jpg", "jpeg", "png", "webp", "vtt", "srt")) continue

                    val approxBytes = f.optLong("filesize", -1L).takeIf { it > 0L }
                        ?: f.optLong("filesize_approx", -1L)
                    val hasAudio = acodec != "none" && acodec.isNotBlank()
                    val normalizedExt = if (ext == "webm" || ext == "mp4") ext else "mp4"

                    if (height > 0) {
                        val selector = if (hasAudio) {
                            formatId
                        } else {
                            "$formatId+bestaudio/best[height<=$height]/best"
                        }
                        val existing = byHeight[height]
                        if (existing == null || (ext == "mp4" && existing.ext != "mp4") || (approxBytes > 0 && existing.fileSizeBytes <= 0)) {
                            byHeight[height] = YtDlpFormatOption(
                                formatSelector = selector,
                                resolutionLabel = "${height}p",
                                resolutionHeight = height,
                                ext = normalizedExt,
                                fileSizeBytes = approxBytes,
                                isAudioOnly = false,
                            )
                        }
                    } else {
                        // Platforms like TikTok/Instagram sometimes omit `height` on progressive formats
                        val note = f.optString("format_note").takeIf { it.isNotBlank() && it != "null" }
                        val dimLabel = when {
                            width > 0 -> "${width}w"
                            note != null -> note
                            else -> "Original"
                        }
                        val selector = if (hasAudio) formatId else "$formatId+bestaudio/best"
                        unHeighted += YtDlpFormatOption(
                            formatSelector = selector,
                            resolutionLabel = dimLabel,
                            resolutionHeight = 1,
                            ext = normalizedExt,
                            fileSizeBytes = approxBytes,
                            isAudioOnly = false,
                        )
                    }
                }
            } else if (json.optString("url").isNotBlank() && json.optString("format_id").isNotBlank()) {
                val ext = json.optString("ext", "mp4").lowercase(Locale.US)
                unHeighted += YtDlpFormatOption(
                    formatSelector = json.optString("format_id"),
                    resolutionLabel = "Original",
                    resolutionHeight = 1,
                    ext = if (ext == "webm" || ext == "mp4") ext else "mp4",
                    fileSizeBytes = json.optLong("filesize", -1L),
                    isAudioOnly = false,
                )
            }

            val sortedVideos = buildList {
                add(
                    YtDlpFormatOption(
                        formatSelector = "bestvideo+bestaudio/best",
                        resolutionLabel = "Best",
                        resolutionHeight = 9999,
                        ext = "mp4",
                        fileSizeBytes = -1L,
                    ),
                )
                addAll(byHeight.values.sortedByDescending { it.resolutionHeight })
                if (byHeight.isEmpty()) {
                    addAll(unHeighted.take(4))
                }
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
    }

    internal class AnalysisCache(
        private val ttlMs: Long = 5 * 60_000L,
        private val clock: () -> Long = { System.currentTimeMillis() },
    ) {
        private data class Entry(
            val value: MediaAnalysisResult,
            val storedAtMs: Long,
        )

        private val entries = ConcurrentHashMap<String, Entry>()

        fun get(key: String): MediaAnalysisResult? {
            val entry = entries[key] ?: return null
            if (clock() - entry.storedAtMs > ttlMs) {
                entries.remove(key, entry)
                return null
            }
            return entry.value
        }

        fun put(key: String, value: MediaAnalysisResult) {
            if (entries.size > 40) {
                val now = clock()
                entries.entries.removeIf { now - it.value.storedAtMs > ttlMs }
            }
            entries[key] = Entry(value, clock())
        }

        fun clear() {
            entries.clear()
        }

        companion object {
            fun buildKey(url: String, hasCookies: Boolean): String {
                val trimmed = url.trim().removeSuffix("/")
                return "$trimmed|cookies=$hasCookies"
            }
        }
    }
}
