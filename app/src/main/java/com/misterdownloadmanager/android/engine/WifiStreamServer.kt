package com.misterdownloadmanager.android.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.ParcelFileDescriptor
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.StreamKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.FileChannel
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.channels.WritableByteChannel
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil

data class HttpByteRange(
    val start: Long,
    val end: Long,
    val totalLength: Long,
) {
    val contentLength: Long get() = (end - start + 1L).coerceAtLeast(0L)

    companion object {
        /**
         * Parses an HTTP `Range: bytes=...` header against [totalLength].
         * Returns `null` if no Range header was present, or `Result.failure` on invalid/unsatisfiable (416) range.
         */
        fun parse(rangeHeader: String?, totalLength: Long): Result<HttpByteRange?> {
            if (rangeHeader.isNullOrBlank()) return Result.success(null)
            if (totalLength <= 0L) return Result.failure(IllegalArgumentException("Empty resource"))
            val trimmed = rangeHeader.trim()
            if (!trimmed.startsWith("bytes=", ignoreCase = true)) {
                return Result.failure(IllegalArgumentException("Unsupported range unit"))
            }
            val spec = trimmed.substring(6).substringBefore(',').trim()
            val dashIdx = spec.indexOf('-')
            if (dashIdx < 0) return Result.failure(IllegalArgumentException("Malformed range"))
            val startPart = spec.substring(0, dashIdx).trim()
            val endPart = spec.substring(dashIdx + 1).trim()

            return if (startPart.isEmpty()) {
                val suffixLen = endPart.toLongOrNull()
                    ?: return Result.failure(IllegalArgumentException("Invalid suffix range"))
                if (suffixLen <= 0L) return Result.failure(IllegalArgumentException("Zero suffix"))
                val start = (totalLength - suffixLen).coerceAtLeast(0L)
                Result.success(HttpByteRange(start = start, end = totalLength - 1L, totalLength = totalLength))
            } else {
                val start = startPart.toLongOrNull()
                    ?: return Result.failure(IllegalArgumentException("Invalid range start"))
                val rawEnd = if (endPart.isEmpty()) totalLength - 1L else endPart.toLongOrNull()
                    ?: return Result.failure(IllegalArgumentException("Invalid range end"))
                if (start < 0L || start >= totalLength || rawEnd < start) {
                    return Result.failure(IndexOutOfBoundsException("Range out of bounds"))
                }
                val clampedEnd = rawEnd.coerceAtMost(totalLength - 1L)
                Result.success(HttpByteRange(start = start, end = clampedEnd, totalLength = totalLength))
            }
        }
    }
}

data class HlsIndexSegment(
    val index: Int,
    val durationSec: Double,
    val startOffset: Long,
    val byteLength: Long,
)

data class WifiStreamTarget(
    val downloadId: String?,
    val title: String,
    val directOrCompletedPath: String?,
    val subtitleVtt: String?,
    val startOffsetMs: Long = 0L,
    val remoteUrl: String? = null,
    val remoteHeaders: Map<String, String> = emptyMap(),
)

data class SyncPlaybackState(
    val file: String,
    val downloadId: String?,
    val currentTimeSec: Double,
    val speed: Double = 1.0,
    val subtitleOffsetSec: Double = 0.0,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

class WifiStreamServer(
    private val context: Context,
    initialTarget: WifiStreamTarget?,
    private val downloadLookup: suspend (String) -> DownloadEntity?,
    private val onProgressUpdate: suspend (String, Long) -> Unit = { _, _ -> },
    private val onFirstVideoByteServed: () -> Unit = {},
    private val onActivity: () -> Unit = {},
    private val connectionModeProvider: () -> CastConnectionMode = { CastConnectionMode.ROUTER_WIFI },
    val sessionToken: String = generateSessionToken(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverChannel: ServerSocketChannel? = null
    private var acceptJob: Job? = null

    @Volatile
    private var currentTarget: WifiStreamTarget? = initialTarget

    private val sessionEpoch = AtomicLong(1L)
    private val activeSockets = AtomicInteger(0)
    private val clientSemaphore = Semaphore(MAX_CONCURRENT_CLIENTS)
    private val clientHeartbeats = ConcurrentHashMap<String, Long>()
    private val syncStatesByFile = ConcurrentHashMap<String, SyncPlaybackState>()
    private val bytesWindowLock = Any()
    private val transferSamples = ArrayDeque<Pair<Long, Long>>() // (timestampMs, bytes)
    private var windowBytesSum: Long = 0L
    private val remoteProxy = RemoteStreamProxy(maxCacheBytes = VdmMemoryBudget.proxyCacheBytes(context))
    private val assetCache = ConcurrentHashMap<String, ByteArray>()

    @Volatile
    private var firstByteNotified = false

    @Volatile
    private var cachedHlsJs: ByteArray? = null

    var boundPort: Int = DEFAULT_PORT
        private set

    fun updateTarget(newTarget: WifiStreamTarget?) {
        currentTarget = newTarget
        firstByteNotified = false
        sessionEpoch.incrementAndGet()
    }

    fun buildStreamUrl(hostIp: String): String = "http://$hostIp:$boundPort/s/$sessionToken/"

    fun connectedClientCount(): Int {
        val now = System.currentTimeMillis()
        clientHeartbeats.entries.removeIf { (_, ts) -> now - ts > CLIENT_HEARTBEAT_TTL_MS }
        return maxOf(activeSockets.get(), clientHeartbeats.size)
    }

    fun currentRateBytesPerSec(): Long {
        val now = System.currentTimeMillis()
        synchronized(bytesWindowLock) {
            pruneTransferSamples(now)
            if (windowBytesSum <= 0L) return 0L
            return (windowBytesSum * 1000L) / RATE_WINDOW_MS
        }
    }

    fun start(preferredPort: Int = DEFAULT_PORT): Int {
        if (serverChannel != null && acceptJob?.isActive == true) return boundPort
        val channel = bindAvailablePort(preferredPort)
        serverChannel = channel
        boundPort = channel.socket().localPort

        acceptJob = scope.launch {
            var consecutiveErrors = 0
            while (isActive && channel.isOpen) {
                val clientChannel = try {
                    val accepted = channel.accept()
                    consecutiveErrors = 0
                    accepted
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    if (!channel.isOpen) break
                    consecutiveErrors++
                    if (consecutiveErrors >= MAX_ACCEPT_ERRORS) break
                    val backoffMs = minOf(50L shl (consecutiveErrors - 1).coerceAtMost(4), 500L)
                    delay(backoffMs)
                    continue
                } catch (_: Throwable) {
                    if (!channel.isOpen) break
                    consecutiveErrors++
                    if (consecutiveErrors >= MAX_ACCEPT_ERRORS) break
                    val backoffMs = minOf(50L shl (consecutiveErrors - 1).coerceAtMost(4), 500L)
                    delay(backoffMs)
                    continue
                }
                if (!clientSemaphore.tryAcquire()) {
                    runCatching { clientChannel.close() }
                    continue
                }
                launch(Dispatchers.IO) {
                    try {
                        handleClient(clientChannel)
                    } finally {
                        clientSemaphore.release()
                    }
                }
            }
        }
        VdmLogger.info(
            context,
            "STREAM",
            "HTTP/1.1 Keep-Alive zero-copy server bound strictly to 0.0.0.0:$boundPort (/s/$sessionToken)",
        )
        return boundPort
    }

    fun stop() {
        runCatching { acceptJob?.cancel() }
        runCatching { serverChannel?.close() }
        serverChannel = null
        clientHeartbeats.clear()
        remoteProxy.clearCache()
        assetCache.clear()
        cachedHlsJs = null
        scope.cancel()
        VdmLogger.info(context, "STREAM", "Wi-Fi HTTP stream server stopped")
    }

    private fun bindAvailablePort(startPort: Int): ServerSocketChannel {
        val wildcard = InetAddress.getByName("0.0.0.0")
        val portsToTry = if (startPort > 0) (startPort..(startPort + 20)).toList() else listOf(0)
        for (port in portsToTry) {
            runCatching {
                val channel = ServerSocketChannel.open()
                channel.configureBlocking(true)
                channel.socket().reuseAddress = true
                channel.bind(InetSocketAddress(wildcard, port))
                return channel
            }
        }
        return ServerSocketChannel.open().apply {
            configureBlocking(true)
            socket().reuseAddress = true
            bind(InetSocketAddress(wildcard, 0))
        }
    }

    private suspend fun handleClient(clientChannel: SocketChannel) {
        val client = clientChannel.socket()
        val remoteKeyBase = runCatching { client.inetAddress?.hostAddress }.getOrNull().orEmpty().ifBlank { "client" }
        activeSockets.incrementAndGet()
        try {
            clientChannel.configureBlocking(true)
            runCatching {
                client.soTimeout = 30_000
                client.tcpNoDelay = true
                client.keepAlive = true
                runCatching { client.sendBufferSize = NativeStreamEngine.PREFERRED_SOCKET_BUFFER_BYTES }
                    .onFailure { client.sendBufferSize = NativeStreamEngine.FALLBACK_SOCKET_BUFFER_BYTES }
                runCatching { client.receiveBufferSize = NativeStreamEngine.FALLBACK_SOCKET_BUFFER_BYTES }
                    .onFailure { client.receiveBufferSize = SOCKET_BUFFER_BYTES }
            }

            val input = BufferedInputStream(client.getInputStream(), 32 * 1024)
            var requestsHandled = 0

            while (requestsHandled < MAX_KEEPALIVE_REQUESTS && clientChannel.isOpen && !client.isClosed) {
                val requestLine = try {
                    readHttpLine(input)
                } catch (_: SocketTimeoutException) {
                    break
                } catch (_: Throwable) {
                    break
                } ?: break

                if (requestLine.isBlank()) continue
                val parts = requestLine.split(' ')
                if (parts.size < 2) break

                val method = parts[0].uppercase(Locale.US)
                val fullTarget = parts[1]
                val rawPath = fullTarget.substringBefore('?')
                val queryString = fullTarget.substringAfter('?', "")
                val queryParams = parseQueryParams(queryString)
                val httpVersion = parts.getOrNull(2)?.uppercase(Locale.US) ?: "HTTP/1.1"

                val headers = mutableMapOf<String, String>()
                var headerCount = 0
                while (headerCount < MAX_HEADER_COUNT) {
                    val line = readHttpLine(input) ?: break
                    if (line.isEmpty()) break
                    headerCount++
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                            line.substring(colon + 1).trim()
                    }
                }

                val connHeader = headers["connection"]?.lowercase(Locale.US)
                val keepAlive = when {
                    connHeader == "close" -> false
                    connHeader == "keep-alive" -> true
                    httpVersion == "HTTP/1.0" -> false
                    else -> true
                }

                val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_POST_BODY_BYTES) ?: 0
                val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)

                if (rawPath.startsWith("/s/")) {
                    val pathToken = rawPath.removePrefix("/s/").substringBefore('/')
                    if (pathToken.isNotEmpty() && pathToken != sessionToken) {
                        writeSimpleResponse(
                            out = clientChannel,
                            code = 403,
                            reason = "Forbidden",
                            contentType = "application/json; charset=utf-8",
                            body = """{"error":"Invalid session token"}""".toByteArray(Charsets.UTF_8),
                            keepAlive = false,
                        )
                        break
                    }
                    if (rawPath == "/s/$sessionToken" && (method == "GET" || method == "HEAD")) {
                        val redirectTarget = if (queryString.isNotEmpty()) {
                            "/s/$sessionToken/?$queryString"
                        } else {
                            "/s/$sessionToken/"
                        }
                        writeRedirectResponse(clientChannel, redirectTarget, keepAlive)
                        requestsHandled++
                        if (!keepAlive) break
                        continue
                    }
                }

                val subRoute = normalizeCastRoute(rawPath)
                val headOnly = (method == "HEAD")

                if (method == "OPTIONS") {
                    writeCorsPreflightResponse(clientChannel, keepAlive)
                    requestsHandled++
                    if (!keepAlive) break
                    continue
                }

                if (method == "POST") {
                    when (subRoute) {
                        "/api/progress" -> {
                            handleProgressPost(bodyBytes)
                            writeSimpleResponse(
                                out = clientChannel,
                                code = 200,
                                reason = "OK",
                                contentType = "application/json; charset=utf-8",
                                body = """{"ok":true}""".toByteArray(Charsets.UTF_8),
                                keepAlive = keepAlive,
                            )
                        }
                        "/api/sync/position" -> {
                            val saved = handleSyncPositionPost(bodyBytes)
                            writeSimpleResponse(
                                out = clientChannel,
                                code = 200,
                                reason = "OK",
                                contentType = "application/json; charset=utf-8",
                                body = saved.toString().toByteArray(Charsets.UTF_8),
                                keepAlive = keepAlive,
                            )
                        }
                        "/api/explorer/play" -> {
                            handleExplorerPlayPost(clientChannel, bodyBytes, keepAlive)
                        }
                        else -> {
                            writeSimpleResponse(
                                out = clientChannel,
                                code = 404,
                                reason = "Not Found",
                                contentType = "text/plain",
                                body = "Not Found".toByteArray(),
                                keepAlive = keepAlive,
                            )
                        }
                    }
                    requestsHandled++
                    if (!keepAlive) break
                    continue
                }

                if (method != "GET" && method != "HEAD") {
                    writeSimpleResponse(
                        out = clientChannel,
                        code = 405,
                        reason = "Method Not Allowed",
                        contentType = "text/plain",
                        body = "Method Not Allowed".toByteArray(),
                        keepAlive = false,
                    )
                    break
                }

                when (subRoute) {
                    "/", "/index.html", "/player.html" -> {
                        onActivity()
                        val cid = queryParams["cid"] ?: "$remoteKeyBase:page"
                        clientHeartbeats[cid] = System.currentTimeMillis()
                        val htmlBytes = loadBundledPlayerHtml()
                            ?: loadLegacyCastPlayerHtml()
                        writeSimpleResponse(
                            out = clientChannel,
                            code = 200,
                            reason = "OK",
                            contentType = "text/html; charset=utf-8",
                            body = htmlBytes,
                            headOnly = headOnly,
                            keepAlive = keepAlive,
                            cacheControl = "no-cache",
                        )
                    }

                    "/vdm-bar.html" -> serveStaticWebAsset(
                        clientChannel,
                        "vdm_progress_bar/vdm1.html",
                        "text/html; charset=utf-8",
                        headOnly,
                        keepAlive,
                    )
                    "/player.css" -> serveStaticWebAsset(clientChannel, "web/player.css", "text/css; charset=utf-8", headOnly, keepAlive)
                    "/audio-dsp.js" -> serveStaticWebAsset(clientChannel, "web/audio-dsp.js", "application/javascript; charset=utf-8", headOnly, keepAlive)
                    "/player.js" -> serveStaticWebAsset(clientChannel, "web/player.js", "application/javascript; charset=utf-8", headOnly, keepAlive)

                    "/hls.min.js" -> {
                        val bytes = loadHlsJs()
                        if (bytes == null) {
                            writeSimpleResponse(clientChannel, 404, "Not Found", "text/plain", "hls.min.js missing".toByteArray(), headOnly, keepAlive)
                        } else {
                            writeSimpleResponse(
                                out = clientChannel,
                                code = 200,
                                reason = "OK",
                                contentType = "application/javascript; charset=utf-8",
                                body = bytes,
                                headOnly = headOnly,
                                keepAlive = keepAlive,
                                cacheControl = "public, max-age=86400",
                            )
                        }
                    }

                    "/subtitles.vtt" -> {
                        val vtt = currentTarget?.subtitleVtt
                        if (vtt.isNullOrBlank()) {
                            writeSimpleResponse(clientChannel, 404, "Not Found", "text/plain", "No subtitles".toByteArray(), headOnly, keepAlive)
                        } else {
                            writeSimpleResponse(clientChannel, 200, "OK", "text/vtt; charset=utf-8", vtt.toByteArray(Charsets.UTF_8), headOnly, keepAlive)
                        }
                    }

                    "/status.json", "/api/now-playing", "/api/status" -> {
                        val cid = queryParams["cid"] ?: "$remoteKeyBase:${headers["user-agent"]?.hashCode() ?: 0}"
                        clientHeartbeats[cid] = System.currentTimeMillis()

                        val snapTarget = currentTarget
                        val latestDl = snapTarget?.downloadId?.let { downloadLookup(it) }
                        val active = snapTarget != null
                        val isRemoteHls = active && !snapTarget?.remoteUrl.isNullOrBlank() &&
                            RemoteStreamProxy.isHlsPlaylistUrl(snapTarget!!.remoteUrl!!, null)
                        val isLive = active && latestDl != null &&
                            latestDl.streamKind == StreamKind.HLS_M3U8 &&
                            latestDl.status != DownloadStatus.COMPLETED &&
                            !latestDl.partialFilePath.isNullOrBlank()
                        val modeStr = if (connectionModeProvider() == CastConnectionMode.DIRECT_HOTSPOT) "HOTSPOT" else "WIFI"
                        val (batteryPct, isCharging, isLowBattery) = getBatteryInfo()
                        val fileName = latestDl?.fileName ?: snapTarget?.title ?: "VDM Explorer"
                        val streamUrl = when {
                            !active -> JSONObject.NULL
                            !snapTarget?.remoteUrl.isNullOrBlank() ->
                                "/s/$sessionToken/api/proxy?url=${java.net.URLEncoder.encode(snapTarget!!.remoteUrl!!, "UTF-8")}"
                            isLive -> "/s/$sessionToken/playlist.m3u8"
                            else -> "/s/$sessionToken/video"
                        }
                        val totalBytes = latestDl?.totalBytes ?: 0L
                        val doneBytes = latestDl?.bytesDownloaded ?: 0L
                        val progressPct = if (totalBytes > 0L) ((doneBytes * 100.0) / totalBytes).coerceIn(0.0, 100.0) else (if (active && latestDl == null) 100.0 else 0.0)
                        val speedBytes = currentRateBytesPerSec()

                        val json = JSONObject().apply {
                            put("active", active)
                            put("explorerOnly", !active)
                            put("sessionEpoch", sessionEpoch.get())
                            put("sessionToken", sessionToken)
                            put("connectionMode", modeStr)
                            put("networkMode", if (modeStr == "HOTSPOT") "Hotspot" else "Wi-Fi")
                            put("downloadId", snapTarget?.downloadId ?: JSONObject.NULL)
                            put("title", latestDl?.fileName ?: snapTarget?.title ?: "VDM File Explorer")
                            put("fileName", fileName)
                            put("streamUrl", streamUrl)
                            put("isLiveHls", isLive || isRemoteHls)
                            put("isRemoteProxy", !snapTarget?.remoteUrl.isNullOrBlank())
                            put("hasSubtitles", !snapTarget?.subtitleVtt.isNullOrBlank())
                            put("startOffsetSec", ((snapTarget?.startOffsetMs ?: 0L).coerceAtLeast(0L)) / 1000.0)
                            put("status", if (!active) "EXPLORER" else (latestDl?.status?.name ?: "COMPLETED"))
                            put("completed", !active || latestDl == null || latestDl.status == DownloadStatus.COMPLETED)
                            put("bytesDownloaded", doneBytes)
                            put("totalBytes", totalBytes)
                            put("progressPercent", progressPct)
                            put("totalDurationMs", latestDl?.totalDurationMs ?: 0L)
                            put("downloadedDurationMs", latestDl?.downloadedDurationMs ?: 0L)
                            put("serverRateBytesPerSec", speedBytes)
                            put("speedMbps", (speedBytes * 8.0) / (1024.0 * 1024.0))
                            put("connectedClients", connectedClientCount())
                            put("nativeEngineActive", NativeStreamEngine.isNativeLoaded)
                            put("batteryLevel", batteryPct)
                            put("battery", batteryPct)
                            put("isCharging", isCharging)
                            put("charging", isCharging)
                            put("lowBattery", isLowBattery)
                        }.toString()
                        writeSimpleResponse(
                            out = clientChannel,
                            code = 200,
                            reason = "OK",
                            contentType = "application/json; charset=utf-8",
                            body = json.toByteArray(Charsets.UTF_8),
                            headOnly = headOnly,
                            keepAlive = keepAlive,
                            cacheControl = "no-store",
                        )
                    }

                    "/api/sync/position" -> {
                        val dlId = queryParams["downloadId"]
                        val fileKey = queryParams["file"]
                        val saved = fileKey?.let { syncStatesByFile[it] }
                            ?: dlId?.let { id -> syncStatesByFile.values.firstOrNull { it.downloadId == id } }
                        val dbPosMs = if (!dlId.isNullOrBlank()) {
                            downloadLookup(dlId)?.lastPlaybackPositionMs ?: 0L
                        } else 0L
                        val effectiveSec = saved?.currentTimeSec ?: (dbPosMs / 1000.0)
                        val resp = JSONObject().apply {
                            put("downloadId", dlId ?: saved?.downloadId ?: JSONObject.NULL)
                            put("file", fileKey ?: saved?.file ?: JSONObject.NULL)
                            put("positionMs", if (saved != null) (saved.currentTimeSec * 1000.0).toLong() else dbPosMs)
                            put("currentTime", effectiveSec)
                            put("speed", saved?.speed ?: 1.0)
                            put("subtitleOffset", saved?.subtitleOffsetSec ?: 0.0)
                        }.toString()
                        writeSimpleResponse(
                            out = clientChannel,
                            code = 200,
                            reason = "OK",
                            contentType = "application/json; charset=utf-8",
                            body = resp.toByteArray(Charsets.UTF_8),
                            headOnly = headOnly,
                            keepAlive = keepAlive,
                            cacheControl = "no-store",
                        )
                    }

                    "/api/explorer" -> {
                        onActivity()
                        handleExplorerGet(clientChannel, queryParams["path"], headOnly, keepAlive)
                    }

                    "/api/explorer/file", "/api/stream" -> {
                        onActivity()
                        handleExplorerFileGet(
                            out = clientChannel,
                            requestedSubPath = queryParams["path"],
                            isDownload = queryParams["download"] == "1",
                            rangeHeader = headers["range"],
                            headOnly = headOnly,
                            keepAlive = keepAlive,
                        )
                    }

                    "/api/proxy" -> {
                        onActivity()
                        handleRemoteProxyGet(
                            out = clientChannel,
                            encodedTargetUrl = queryParams["url"],
                            rangeHeader = headers["range"],
                            headOnly = headOnly,
                            keepAlive = keepAlive,
                        )
                    }

                    "/playlist.m3u8" -> {
                        onActivity()
                        val snapTarget = currentTarget
                        val latestDl = snapTarget?.downloadId?.let { downloadLookup(it) }
                        val tsFile = latestDl?.partialFilePath?.takeIf { it.isNotBlank() }?.let(::File)
                            ?: snapTarget?.directOrCompletedPath?.takeIf { !it.startsWith("content://") && it.endsWith(".ts", true) }?.let(::File)

                        if (tsFile == null || !tsFile.exists() || tsFile.length() == 0L) {
                            writeSimpleResponse(clientChannel, 404, "Not Found", "text/plain", "Stream not ready".toByteArray(), headOnly, keepAlive)
                        } else {
                            val playlistResult = buildLiveHlsPlaylist(tsFile, latestDl)
                            writeSimpleResponse(
                                out = clientChannel,
                                code = 200,
                                reason = "OK",
                                contentType = "application/vnd.apple.mpegurl; charset=utf-8",
                                body = playlistResult.playlist.toByteArray(Charsets.UTF_8),
                                headOnly = headOnly,
                                keepAlive = keepAlive,
                                cacheControl = if (playlistResult.isEnded) IMMUTABLE_CACHE else "no-store",
                            )
                        }
                    }

                    "/live.ts" -> {
                        onActivity()
                        val snapTarget = currentTarget
                        val latestDl = snapTarget?.downloadId?.let { downloadLookup(it) }
                        val tsFile = latestDl?.partialFilePath?.takeIf { it.isNotBlank() }?.let(::File)
                            ?: snapTarget?.directOrCompletedPath?.takeIf { !it.startsWith("content://") }?.let(::File)
                        if (tsFile == null || !tsFile.exists()) {
                            writeSimpleResponse(clientChannel, 404, "Not Found", "text/plain", "File not found".toByteArray(), headOnly, keepAlive)
                        } else {
                            val isEnded = latestDl == null || latestDl.status == DownloadStatus.COMPLETED
                            val parsedRange = HttpByteRange.parse(headers["range"], tsFile.length()).getOrNull()
                            val immutable = isEnded || (parsedRange != null && parsedRange.end < tsFile.length() - 1L)
                            serveLocalFileWithRange(
                                out = clientChannel,
                                file = tsFile,
                                mimeType = "video/mp2t",
                                rangeHeader = headers["range"],
                                headOnly = headOnly,
                                keepAlive = keepAlive,
                                cacheControl = if (immutable) IMMUTABLE_CACHE else "no-store",
                                attachmentFileName = null,
                            )
                        }
                    }

                    "/video" -> {
                        onActivity()
                        val snapTarget = currentTarget
                        val latestDl = snapTarget?.downloadId?.let { downloadLookup(it) }
                        val targetPath = when {
                            latestDl?.status == DownloadStatus.COMPLETED && !latestDl.outputUri.isNullOrBlank() -> latestDl.outputUri
                            latestDl != null && !latestDl.partialFilePath.isNullOrBlank() -> latestDl.partialFilePath
                            else -> snapTarget?.directOrCompletedPath
                        }
                        if (targetPath.isNullOrBlank()) {
                            writeSimpleResponse(clientChannel, 404, "Not Found", "text/plain", "Video missing".toByteArray(), headOnly, keepAlive)
                        } else {
                            val displayName = latestDl?.fileName ?: snapTarget?.title ?: "video.mp4"
                            val mime = guessVideoMime(targetPath, displayName)
                            val isCompleted = latestDl == null || latestDl.status == DownloadStatus.COMPLETED
                            val attachment = if (queryParams["download"] == "1") sanitizeHeaderFileName(displayName) else null
                            val cacheHeader = if (isCompleted) IMMUTABLE_CACHE else "private, max-age=0"
                            if (targetPath.startsWith("content://")) {
                                serveContentUriWithRange(
                                    out = clientChannel,
                                    uri = Uri.parse(targetPath),
                                    mimeType = mime,
                                    rangeHeader = headers["range"],
                                    headOnly = headOnly,
                                    keepAlive = keepAlive,
                                    cacheControl = cacheHeader,
                                    attachmentFileName = attachment,
                                )
                            } else {
                                val file = File(targetPath)
                                if (!file.exists()) {
                                    writeSimpleResponse(clientChannel, 404, "Not Found", "text/plain", "File not found".toByteArray(), headOnly, keepAlive)
                                } else {
                                    serveLocalFileWithRange(
                                        out = clientChannel,
                                        file = file,
                                        mimeType = mime,
                                        rangeHeader = headers["range"],
                                        headOnly = headOnly,
                                        keepAlive = keepAlive,
                                        cacheControl = cacheHeader,
                                        attachmentFileName = attachment,
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        writeSimpleResponse(clientChannel, 404, "Not Found", "text/plain", "Not Found".toByteArray(), headOnly, keepAlive)
                    }
                }

                requestsHandled++
                if (!keepAlive) break
            }
        } catch (t: Throwable) {
            if (!isNormalClientDisconnect(t)) {
                VdmLogger.warn(context, "STREAM", "Client handler closed unexpectedly: ${t.javaClass.simpleName}: ${t.message}")
            }
        } finally {
            activeSockets.decrementAndGet()
            runCatching { clientChannel.close() }
        }
    }

    private suspend fun handleProgressPost(bodyBytes: ByteArray) {
        if (bodyBytes.isEmpty()) return
        runCatching {
            val json = JSONObject(String(bodyBytes, Charsets.UTF_8))
            val dlId = json.optString("downloadId").takeIf { it.isNotBlank() } ?: return
            val posMs = json.optLong("positionMs", -1L)
            if (posMs > 0L) {
                onActivity()
                onProgressUpdate(dlId, posMs)
            }
        }
    }

    private fun getBatteryInfo(): Triple<Int, Boolean, Boolean> {
        return try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val batteryStatus = context.registerReceiver(null, filter)
            val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else 100
            val status = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val isLow = pct in 0..14 && !isCharging
            Triple(pct, isCharging, isLow)
        } catch (_: Throwable) {
            Triple(100, false, false)
        }
    }

    private fun getVdmRootFolder(): File {
        val publicDir = com.misterdownloadmanager.android.data.VdmStorage.publicVdmRootDir()
        if (publicDir.exists()) return publicDir
        val internalDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "VDM")
        if (!internalDir.exists()) internalDir.mkdirs()
        return internalDir
    }

    private fun handleSyncPositionPost(bodyBytes: ByteArray): JSONObject {
        val json = runCatching { JSONObject(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
            ?: return JSONObject().put("success", false)
        val dlId = json.optString("downloadId").takeIf { it.isNotBlank() } ?: currentTarget?.downloadId
        val fileKey = json.optString("file").takeIf { it.isNotBlank() } ?: currentTarget?.title ?: dlId ?: "default"
        val currentTimeSec = when {
            json.has("currentTime") -> json.optDouble("currentTime", 0.0).coerceAtLeast(0.0)
            json.has("positionMs") -> json.optLong("positionMs", 0L).coerceAtLeast(0L) / 1000.0
            else -> 0.0
        }
        val posMs = (currentTimeSec * 1000.0).toLong()
        val speed = json.optDouble("speed", 1.0).coerceIn(0.25, 4.0)
        val subOffset = json.optDouble("subtitleOffset", 0.0)

        syncStatesByFile[fileKey] = SyncPlaybackState(
            file = fileKey,
            downloadId = dlId,
            currentTimeSec = currentTimeSec,
            speed = speed,
            subtitleOffsetSec = subOffset,
        )
        if (!dlId.isNullOrBlank() && posMs > 0L) {
            scope.launch {
                onProgressUpdate(dlId, posMs)
            }
        }
        return JSONObject().apply {
            put("success", true)
            put("file", fileKey)
            put("currentTime", currentTimeSec)
            put("positionMs", posMs)
            put("speed", speed)
            put("subtitleOffset", subOffset)
        }
    }

    private fun handleRemoteProxyGet(
        out: SocketChannel,
        encodedTargetUrl: String?,
        rangeHeader: String?,
        headOnly: Boolean,
        keepAlive: Boolean,
    ) {
        val rawUrl = encodedTargetUrl?.takeIf { it.isNotBlank() }?.let { RemoteStreamProxy.decodeQueryValue(it) }
        if (rawUrl.isNullOrBlank()) {
            writeSimpleResponse(out, 400, "Bad Request", "application/json", """{"error":"Missing url"}""".toByteArray(), headOnly, keepAlive)
            return
        }
        val headers = currentTarget?.remoteHeaders.orEmpty()
        try {
            remoteProxy.openStream(
                targetUrl = rawUrl,
                upstreamHeaders = headers,
                rangeHeader = rangeHeader,
                headOnly = headOnly,
                proxyRoutePrefix = "/s/$sessionToken/api/proxy?url=",
                sessionToken = sessionToken,
            ).use { handle ->
                val statusReason = when {
                    handle.statusCode == 206 -> "Partial Content"
                    handle.statusCode in 200..299 -> "OK"
                    else -> "Upstream"
                }
                val canKeepAlive = keepAlive && (handle.bufferedBody != null || handle.contentLength >= 0L)
                val headerStr = buildString {
                    append("HTTP/1.1 ${handle.statusCode} $statusReason\r\n")
                    append("Content-Type: ${handle.contentType}\r\n")
                    if (handle.contentLength >= 0L) {
                        append("Content-Length: ${handle.contentLength}\r\n")
                    }
                    if (!handle.acceptRanges.isNullOrBlank()) {
                        append("Accept-Ranges: ${handle.acceptRanges}\r\n")
                    }
                    if (!handle.contentRange.isNullOrBlank()) {
                        append("Content-Range: ${handle.contentRange}\r\n")
                    }
                    append("Access-Control-Allow-Origin: *\r\n")
                    append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
                    append("X-VDM-Proxy-Cache: ${if (handle.fromCache) "HIT" else "MISS"}\r\n")
                    append("Cache-Control: no-store\r\n")
                    append(connectionHeaderBlock(canKeepAlive))
                    append("\r\n")
                }
                writeFully(out, ByteBuffer.wrap(headerStr.toByteArray(Charsets.ISO_8859_1)))
                if (headOnly) return

                val buffered = handle.bufferedBody
                if (buffered != null) {
                    if (buffered.isNotEmpty()) {
                        writeFully(out, ByteBuffer.wrap(buffered))
                        recordTransferredBytes(buffered.size.toLong())
                    }
                } else {
                    val upstream = handle.stream ?: return
                    val buf = ByteArray(64 * 1024)
                    while (out.isOpen) {
                        val read = upstream.read(buf)
                        if (read <= 0) break
                        writeFully(out, ByteBuffer.wrap(buf, 0, read))
                        recordTransferredBytes(read.toLong())
                        onActivity()
                    }
                }
            }
        } catch (io: IOException) {
            // Client aborted mid-stream or upstream reset; log concisely without crashing
            VdmLogger.warn(context, "STREAM", "Proxy stream closed/failed: ${io.message ?: io.javaClass.simpleName}")
        } catch (t: Throwable) {
            runCatching {
                writeSimpleResponse(
                    out = out,
                    code = 502,
                    reason = "Bad Gateway",
                    contentType = "application/json",
                    body = JSONObject().put("error", t.message ?: "Proxy error").toString().toByteArray(Charsets.UTF_8),
                    headOnly = headOnly,
                    keepAlive = false,
                )
            }
        }
    }

    private fun handleExplorerGet(
        out: SocketChannel,
        requestedSubPath: String?,
        headOnly: Boolean,
        keepAlive: Boolean,
    ) {
        val root = getVdmRootFolder()
        val decoded = requestedSubPath?.let { RemoteStreamProxy.decodeQueryValue(it) }.orEmpty()
        val target = resolveSandboxedFile(root, decoded)
        if (target == null) {
            writeSimpleResponse(out, 403, "Forbidden", "application/json", """{"error":"Directory traversal forbidden"}""".toByteArray(), headOnly, keepAlive)
            return
        }
        if (!target.exists() || !target.isDirectory) {
            writeSimpleResponse(out, 404, "Not Found", "application/json", """{"error":"Directory not found"}""".toByteArray(), headOnly, keepAlive)
            return
        }

        val files = target.listFiles() ?: emptyArray()
        val videoExts = setOf("mp4", "mkv", "webm", "ts", "avi", "mov", "m4v", "flv")
        val audioExts = setOf("mp3", "m4a", "flac", "wav", "aac", "ogg", "opus")
        val sorted = files.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase(Locale.US) }))

        val itemsArray = JSONArray()
        for (f in sorted) {
            val ext = f.extension.lowercase(Locale.US)
            val itemRel = f.relativeTo(root.canonicalFile).path.replace('\\', '/')
            val obj = JSONObject().apply {
                put("name", f.name)
                put("path", itemRel)
                put("isDirectory", f.isDirectory)
                put("sizeBytes", if (f.isDirectory) 0L else f.length())
                put("lastModified", f.lastModified())
                put("isVideo", !f.isDirectory && ext in videoExts)
                put("isAudio", !f.isDirectory && ext in audioExts)
                put("extension", ext)
            }
            itemsArray.put(obj)
        }

        val rootCanon = root.canonicalFile
        val parentRel = if (target == rootCanon) null else target.parentFile?.let { p ->
            if (isInsideSandbox(rootCanon, p) && p != rootCanon) {
                p.relativeTo(rootCanon).path.replace('\\', '/')
            } else ""
        }

        val currentRel = if (target == rootCanon) "" else target.relativeTo(rootCanon).path.replace('\\', '/')
        val responseJson = JSONObject().apply {
            put("currentPath", currentRel)
            put("parentPath", parentRel ?: JSONObject.NULL)
            put("items", itemsArray)
        }.toString()

        writeSimpleResponse(
            out = out,
            code = 200,
            reason = "OK",
            contentType = "application/json; charset=utf-8",
            body = responseJson.toByteArray(Charsets.UTF_8),
            headOnly = headOnly,
            keepAlive = keepAlive,
            cacheControl = "no-store",
        )
    }

    private fun handleExplorerFileGet(
        out: SocketChannel,
        requestedSubPath: String?,
        isDownload: Boolean,
        rangeHeader: String?,
        headOnly: Boolean,
        keepAlive: Boolean,
    ) {
        val root = getVdmRootFolder()
        val decoded = requestedSubPath?.let { RemoteStreamProxy.decodeQueryValue(it) }.orEmpty()
        val target = resolveSandboxedFile(root, decoded)
        if (target == null) {
            writeSimpleResponse(out, 403, "Forbidden", "application/json", """{"error":"Directory traversal forbidden"}""".toByteArray(), headOnly, keepAlive)
            return
        }
        if (!target.exists() || target.isDirectory) {
            writeSimpleResponse(out, 404, "Not Found", "text/plain", "File not found".toByteArray(), headOnly, keepAlive)
            return
        }

        val mime = when (target.extension.lowercase(Locale.US)) {
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "ts" -> "video/mp2t"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "apk" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
        val attachment = if (isDownload) sanitizeHeaderFileName(target.name) else null
        serveLocalFileWithRange(
            out = out,
            file = target,
            mimeType = mime,
            rangeHeader = rangeHeader,
            headOnly = headOnly,
            keepAlive = keepAlive,
            cacheControl = IMMUTABLE_CACHE,
            attachmentFileName = attachment,
        )
    }

    private fun handleExplorerPlayPost(
        out: SocketChannel,
        bodyBytes: ByteArray,
        keepAlive: Boolean,
    ) {
        val root = getVdmRootFolder()
        val json = runCatching { JSONObject(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
        val path = json?.optString("path")?.trim().orEmpty()
        val target = resolveSandboxedFile(root, path)
        if (target == null || !target.exists() || target.isDirectory) {
            writeSimpleResponse(out, 403, "Forbidden", "application/json", """{"error":"Invalid file"}""".toByteArray(), keepAlive = keepAlive)
            return
        }
        currentTarget = WifiStreamTarget(
            downloadId = null,
            title = target.nameWithoutExtension,
            directOrCompletedPath = target.absolutePath,
            subtitleVtt = null,
            startOffsetMs = 0L,
        )
        firstByteNotified = false
        val newEpoch = sessionEpoch.incrementAndGet()
        val resp = JSONObject().apply {
            put("success", true)
            put("sessionEpoch", newEpoch)
            put("title", target.nameWithoutExtension)
            put("fileName", target.name)
        }.toString()
        writeSimpleResponse(
            out = out,
            code = 200,
            reason = "OK",
            contentType = "application/json; charset=utf-8",
            body = resp.toByteArray(Charsets.UTF_8),
            keepAlive = keepAlive,
        )
    }

    private fun readHttpLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(Charsets.ISO_8859_1.name())
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                baos.write(b)
            }
            if (baos.size() > 8192) break
        }
        return baos.toString(Charsets.ISO_8859_1.name())
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buf, offset, count - offset)
            if (read <= 0) break
            offset += read
        }
        return if (offset == count) buf else buf.copyOf(offset)
    }

    private fun loadWebAsset(assetPath: String): ByteArray? {
        assetCache[assetPath]?.let { return it }
        val loaded = runCatching {
            context.assets.open(assetPath).use { it.readBytes() }
        }.getOrNull()
        if (loaded != null) {
            assetCache[assetPath] = loaded
        }
        return loaded
    }

    private fun serveStaticWebAsset(
        out: SocketChannel,
        assetPath: String,
        contentType: String,
        headOnly: Boolean,
        keepAlive: Boolean,
    ) {
        val bytes = loadWebAsset(assetPath)
        if (bytes == null) {
            writeSimpleResponse(out, 404, "Not Found", "text/plain", "Asset missing".toByteArray(), headOnly, keepAlive)
        } else {
            writeSimpleResponse(
                out = out,
                code = 200,
                reason = "OK",
                contentType = contentType,
                body = bytes,
                headOnly = headOnly,
                keepAlive = keepAlive,
                cacheControl = "no-cache",
            )
        }
    }

    private fun loadBundledPlayerHtml(): ByteArray? {
        val rawHtml = loadWebAsset("web/player.html")?.toString(Charsets.UTF_8) ?: return null
        val css = loadWebAsset("web/player.css")?.toString(Charsets.UTF_8)
        val hlsJs = loadHlsJs()?.toString(Charsets.UTF_8)
        val dspJs = loadWebAsset("web/audio-dsp.js")?.toString(Charsets.UTF_8)
        val playerJs = loadWebAsset("web/player.js")?.toString(Charsets.UTF_8)
        return bundleSelfContainedPlayerHtml(rawHtml, css, hlsJs, dspJs, playerJs)
            .toByteArray(Charsets.UTF_8)
    }

    private fun loadLegacyCastPlayerHtml(): ByteArray {
        return loadWebAsset("cast_player.html")
            ?: "<html><body style='background:#060913;color:#fff;font-family:sans-serif'><h2>VDM Web Player</h2></body></html>".toByteArray(Charsets.UTF_8)
    }

    private fun loadHlsJs(): ByteArray? {
        cachedHlsJs?.let { return it }
        val loaded = runCatching {
            context.assets.open("hls.min.js").use { it.readBytes() }
        }.getOrNull()
        cachedHlsJs = loaded
        return loaded
    }

    private fun notifyFirstVideoServed() {
        onActivity()
        if (!firstByteNotified) {
            firstByteNotified = true
            onFirstVideoByteServed()
        }
    }

    private fun recordTransferredBytes(count: Long) {
        if (count <= 0L) return
        val now = System.currentTimeMillis()
        synchronized(bytesWindowLock) {
            transferSamples.addLast(now to count)
            windowBytesSum += count
            pruneTransferSamples(now)
        }
    }

    private fun pruneTransferSamples(nowMs: Long) {
        val cutoff = nowMs - RATE_WINDOW_MS
        while (transferSamples.isNotEmpty() && transferSamples.first().first < cutoff) {
            windowBytesSum -= transferSamples.removeFirst().second
        }
        if (windowBytesSum < 0L) windowBytesSum = 0L
    }

    private fun serveLocalFileWithRange(
        out: SocketChannel,
        file: File,
        mimeType: String,
        rangeHeader: String?,
        headOnly: Boolean,
        keepAlive: Boolean,
        cacheControl: String,
        attachmentFileName: String?,
    ) {
        val totalLen = file.length()
        val parsed = HttpByteRange.parse(rangeHeader, totalLen)
        if (parsed.isFailure) {
            write416Response(out, totalLen, keepAlive)
            return
        }

        val range = parsed.getOrNull()
        val start = range?.start ?: 0L
        val length = range?.contentLength ?: totalLen
        try {
            writeRangeHeaders(out, mimeType, range, totalLen, length, keepAlive, cacheControl, attachmentFileName)
            if (headOnly || length <= 0L) return

            notifyFirstVideoServed()
            val telemetryCallback = object : NativeStreamTelemetryCallback {
                override fun onNativeProgress(bytesDelta: Long, rateBytesPerSec: Long, activeStreams: Int) {
                    if (bytesDelta > 0L) {
                        recordTransferredBytes(bytesDelta)
                        onActivity()
                    }
                }
            }
            if (NativeStreamEngine.isNativeLoaded) {
                val pfd = runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
                if (pfd != null) {
                    val sent = NativeStreamEngine.streamParcelFdRange(out, pfd, start, length, telemetryCallback)
                    if (sent >= 0L) return
                    VdmLogger.warn(context, "STREAM", "Native sendfile64 failed ($sent) for ${file.name}; falling back to NIO channel")
                }
            }
            RandomAccessFile(file, "r").use { raf ->
                streamChannelRangeZeroCopy(raf.channel, start, length, out)
            }
        } catch (t: Throwable) {
            if (!isNormalClientDisconnect(t)) {
                VdmLogger.warn(context, "STREAM", "Local file stream interrupted (${file.name}): ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun serveContentUriWithRange(
        out: SocketChannel,
        uri: Uri,
        mimeType: String,
        rangeHeader: String?,
        headOnly: Boolean,
        keepAlive: Boolean,
        cacheControl: String,
        attachmentFileName: String?,
    ) {
        val pfd: ParcelFileDescriptor = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (t: Throwable) {
            if (!isNormalClientDisconnect(t)) {
                VdmLogger.warn(context, "STREAM", "Cannot open content URI: ${t.javaClass.simpleName}: ${t.message}")
            }
            null
        } ?: run {
            runCatching {
                writeSimpleResponse(out, 404, "Not Found", "text/plain", "Cannot open URI".toByteArray(), headOnly, keepAlive)
            }
            return
        }
        try {
            val statSize = pfd.statSize
            if (statSize <= 0L) {
                write416Response(out, 0L, keepAlive)
                return
            }
            val parsed = HttpByteRange.parse(rangeHeader, statSize)
            if (parsed.isFailure) {
                write416Response(out, statSize, keepAlive)
                return
            }
            val range = parsed.getOrNull()
            val start = range?.start ?: 0L
            val length = range?.contentLength ?: statSize
            writeRangeHeaders(out, mimeType, range, statSize, length, keepAlive, cacheControl, attachmentFileName)
            if (headOnly || length <= 0L) return

            notifyFirstVideoServed()
            val telemetryCallback = object : NativeStreamTelemetryCallback {
                override fun onNativeProgress(bytesDelta: Long, rateBytesPerSec: Long, activeStreams: Int) {
                    if (bytesDelta > 0L) {
                        recordTransferredBytes(bytesDelta)
                        onActivity()
                    }
                }
            }
            NativeStreamEngine.streamParcelFdRange(out, pfd, start, length, telemetryCallback)
        } catch (t: Throwable) {
            if (!isNormalClientDisconnect(t)) {
                VdmLogger.warn(context, "STREAM", "Content URI stream interrupted: ${t.javaClass.simpleName}: ${t.message}")
            }
        } finally {
            runCatching { pfd.close() }
        }
    }

    /**
     * Streams [length] bytes starting at [start] using zero-copy `FileChannel.transferTo(...)`
     * in 512 KB slices, falling back cleanly to buffered NIO reads if `sendfile` is rejected by a SAF descriptor.
     */
    private fun streamChannelRangeZeroCopy(
        channel: FileChannel,
        start: Long,
        length: Long,
        out: WritableByteChannel,
    ) {
        var pos = start
        var remaining = length
        var zeroTransferCount = 0

        try {
            while (remaining > 0L) {
                val chunk = minOf(remaining, STREAM_BUFFER_BYTES.toLong())
                val transferred = try {
                    channel.transferTo(pos, chunk, out)
                } catch (t: Throwable) {
                    if (isNormalClientDisconnect(t)) return
                    -1L
                }

                if (transferred > 0L) {
                    pos += transferred
                    remaining -= transferred
                    zeroTransferCount = 0
                    recordTransferredBytes(transferred)
                    onActivity()
                } else if (transferred == 0L && zeroTransferCount < 2) {
                    zeroTransferCount++
                } else {
                    // Fallback for non-sendfile file descriptors (e.g., certain SAF FUSE pipes)
                    streamChannelRangeBuffered(channel, pos, remaining, out)
                    return
                }
            }
        } catch (t: Throwable) {
            if (!isNormalClientDisconnect(t)) {
                VdmLogger.warn(context, "STREAM", "Zero-copy stream ended: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun streamChannelRangeBuffered(
        channel: FileChannel,
        start: Long,
        length: Long,
        out: WritableByteChannel,
    ) {
        try {
            channel.position(start)
            val byteBuf = ByteBuffer.allocate(STREAM_BUFFER_BYTES)
            var remaining = length
            while (remaining > 0L && out.isOpen) {
                byteBuf.clear()
                if (remaining < byteBuf.capacity()) {
                    byteBuf.limit(remaining.toInt())
                }
                val read = channel.read(byteBuf)
                if (read <= 0) break
                byteBuf.flip()
                writeFully(out, byteBuf)
                remaining -= read.toLong()
                recordTransferredBytes(read.toLong())
                onActivity()
            }
        } catch (t: Throwable) {
            if (!isNormalClientDisconnect(t)) {
                VdmLogger.warn(context, "STREAM", "Buffered stream ended: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun writeFully(out: WritableByteChannel, buf: ByteBuffer) {
        while (buf.hasRemaining()) {
            out.write(buf)
        }
    }

    private fun writeRangeHeaders(
        out: WritableByteChannel,
        mimeType: String,
        range: HttpByteRange?,
        totalLen: Long,
        contentLength: Long,
        keepAlive: Boolean,
        cacheControl: String,
        attachmentFileName: String?,
    ) {
        val statusLine = if (range != null) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
        val headers = buildString {
            append("$statusLine\r\n")
            append("Content-Type: $mimeType\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: $contentLength\r\n")
            if (range != null) {
                append("Content-Range: bytes ${range.start}-${range.end}/$totalLen\r\n")
            }
            if (!attachmentFileName.isNullOrBlank()) {
                append("Content-Disposition: attachment; filename=\"$attachmentFileName\"\r\n")
            }
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Expose-Headers: Content-Range, Content-Length, Accept-Ranges\r\n")
            append("Cache-Control: $cacheControl\r\n")
            append(connectionHeaderBlock(keepAlive))
            append("\r\n")
        }
        writeFully(out, ByteBuffer.wrap(headers.toByteArray(Charsets.ISO_8859_1)))
    }

    private fun write416Response(out: WritableByteChannel, totalLen: Long, keepAlive: Boolean) {
        val header = buildString {
            append("HTTP/1.1 416 Range Not Satisfiable\r\n")
            append("Content-Range: bytes */$totalLen\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Expose-Headers: Content-Range, Content-Length, Accept-Ranges\r\n")
            append("Content-Length: 0\r\n")
            append(connectionHeaderBlock(keepAlive))
            append("\r\n")
        }
        writeFully(out, ByteBuffer.wrap(header.toByteArray(Charsets.ISO_8859_1)))
    }

    private fun writeRedirectResponse(
        out: WritableByteChannel,
        location: String,
        keepAlive: Boolean,
    ) {
        val headers = buildString {
            append("HTTP/1.1 302 Found\r\n")
            append("Location: $location\r\n")
            append("Content-Length: 0\r\n")
            append("Cache-Control: no-store\r\n")
            append(connectionHeaderBlock(keepAlive))
            append("\r\n")
        }
        writeFully(out, ByteBuffer.wrap(headers.toByteArray(Charsets.ISO_8859_1)))
    }

    private fun writeSimpleResponse(
        out: WritableByteChannel,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        headOnly: Boolean = false,
        keepAlive: Boolean = true,
        cacheControl: String = "no-cache",
    ) {
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Expose-Headers: Content-Range, Content-Length, Accept-Ranges\r\n")
            append("Cache-Control: $cacheControl\r\n")
            append(connectionHeaderBlock(keepAlive))
            append("\r\n")
        }
        writeFully(out, ByteBuffer.wrap(headers.toByteArray(Charsets.ISO_8859_1)))
        if (!headOnly && body.isNotEmpty()) {
            writeFully(out, ByteBuffer.wrap(body))
        }
    }

    private fun connectionHeaderBlock(keepAlive: Boolean): String {
        return if (keepAlive) {
            "Connection: keep-alive\r\nKeep-Alive: timeout=30, max=$MAX_KEEPALIVE_REQUESTS\r\n"
        } else {
            "Connection: close\r\n"
        }
    }

    private fun guessVideoMime(path: String, fileName: String): String {
        val check = "$path $fileName".lowercase(Locale.US)
        return when {
            check.contains(".mkv") -> "video/x-matroska"
            check.contains(".webm") -> "video/webm"
            check.contains(".ts") -> "video/mp2t"
            else -> "video/mp4"
        }
    }

    private fun sanitizeHeaderFileName(name: String): String =
        name.replace(Regex("[\"\\r\\n]"), "_").ifBlank { "video.mp4" }

    private fun writeCorsPreflightResponse(out: WritableByteChannel, keepAlive: Boolean) {
        val headers = buildString {
            append("HTTP/1.1 204 No Content\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, HEAD, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Authorization, Range\r\n")
            append("Access-Control-Max-Age: 86400\r\n")
            append("Content-Length: 0\r\n")
            append(connectionHeaderBlock(keepAlive))
            append("\r\n")
        }
        writeFully(out, ByteBuffer.wrap(headers.toByteArray(Charsets.ISO_8859_1)))
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        query.split('&').forEach { pair ->
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val key = RemoteStreamProxy.decodeQueryValue(pair.substring(0, eq))
                val value = RemoteStreamProxy.decodeQueryValue(pair.substring(eq + 1))
                result[key] = value
            }
        }
        return result
    }

    data class LivePlaylistResult(
        val playlist: String,
        val isEnded: Boolean,
    )

    companion object {
        const val DEFAULT_PORT = 8080
        private const val STREAM_BUFFER_BYTES = 512 * 1024 // 512 KB zero-copy slice & fallback buffer
        private const val SOCKET_BUFFER_BYTES = 1024 * 1024 // 1 MB socket send buffer
        private const val MAX_KEEPALIVE_REQUESTS = 400
        private const val MAX_HEADER_COUNT = 100
        private const val MAX_CONCURRENT_CLIENTS = 24
        private const val MAX_ACCEPT_ERRORS = 10
        private const val MAX_POST_BODY_BYTES = 8192
        private const val CLIENT_HEARTBEAT_TTL_MS = 6_000L
        private const val RATE_WINDOW_MS = 2_000L
        const val IMMUTABLE_CACHE = "public, max-age=31536000, immutable"

        private val TOKEN_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789".toCharArray()
        private val RANDOM = SecureRandom()

        fun generateSessionToken(length: Int = 8): String =
            CharArray(length) { TOKEN_ALPHABET[RANDOM.nextInt(TOKEN_ALPHABET.size)] }.concatToString()

        fun buildLiveHlsPlaylist(tsFile: File, download: DownloadEntity?): LivePlaylistResult {
            val indexFile = File("${tsFile.absolutePath}.hlsindex")
            val segments = readHlsIndexSegments(indexFile)
            val effectiveSegs = if (segments.isNotEmpty()) {
                segments
            } else {
                val len = tsFile.length()
                if (len > 0L) listOf(HlsIndexSegment(0, 6.0, 0L, len)) else emptyList()
            }

            val targetDur = ceil(effectiveSegs.maxOfOrNull { it.durationSec } ?: 6.0).toInt().coerceAtLeast(2)
            val isEnded = download == null ||
                download.status == DownloadStatus.COMPLETED ||
                (download.segmentsTotal > 0 && download.lastAppendedSegmentIndex >= download.segmentsTotal - 1)

            val playlist = buildString {
                append("#EXTM3U\n")
                append("#EXT-X-VERSION:4\n")
                append("#EXT-X-TARGETDURATION:").append(targetDur).append('\n')
                append("#EXT-X-MEDIA-SEQUENCE:0\n")
                append("#EXT-X-PLAYLIST-TYPE:EVENT\n")
                effectiveSegs.forEach { seg ->
                    append(String.format(Locale.US, "#EXTINF:%.3f,\n", seg.durationSec))
                    append("#EXT-X-BYTERANGE:${seg.byteLength}@${seg.startOffset}\n")
                    append("live.ts\n")
                }
                if (isEnded) {
                    append("#EXT-X-ENDLIST\n")
                }
            }
            return LivePlaylistResult(playlist = playlist, isEnded = isEnded)
        }

        fun readHlsIndexSegments(indexFile: File): List<HlsIndexSegment> {
            if (!indexFile.exists()) return emptyList()
            return runCatching {
                indexFile.readLines(Charsets.UTF_8).mapNotNull { line ->
                    val parts = line.trim().split(',')
                    if (parts.size != 4) return@mapNotNull null
                    val idx = parts[0].toIntOrNull() ?: return@mapNotNull null
                    val dur = parts[1].toDoubleOrNull() ?: return@mapNotNull null
                    val offset = parts[2].toLongOrNull() ?: return@mapNotNull null
                    val len = parts[3].toLongOrNull() ?: return@mapNotNull null
                    if (len <= 0L) return@mapNotNull null
                    HlsIndexSegment(idx, dur, offset, len)
                }
            }.getOrDefault(emptyList())
        }

        /**
         * Inlines local CSS and JS assets directly into player.html so the Web Player renders
         * with full Liquid Glass styling and interactivity even if relative sub-asset paths fail
         * or a user opens a bookmarked URL. Uses literal replacement so `$` characters in JS
         * bundles are never interpreted as regex backreferences.
         */
        fun bundleSelfContainedPlayerHtml(
            html: String,
            css: String?,
            hlsJs: String?,
            dspJs: String?,
            playerJs: String?,
        ): String {
            fun inlineFirst(source: String, pattern: Regex, replacement: String): String {
                val match = pattern.find(source) ?: return source
                return source.replaceRange(match.range, replacement)
            }
            var out = html
            if (!css.isNullOrBlank()) {
                val safeCss = css.replace("</style", "<\\/style", ignoreCase = true)
                out = inlineFirst(
                    out,
                    Regex("""<link\s+rel=["']stylesheet["']\s+href=["']player\.css["']\s*/?>"""),
                    "<style>\n$safeCss\n</style>",
                )
            }
            if (!hlsJs.isNullOrBlank()) {
                val safeHls = hlsJs.replace("</script", "<\\/script", ignoreCase = true)
                out = inlineFirst(
                    out,
                    Regex("""<script\s+src=["']hls\.min\.js["']\s*>\s*</script>"""),
                    "<script>\n$safeHls\n</script>",
                )
            }
            if (!dspJs.isNullOrBlank()) {
                val safeDsp = dspJs.replace("</script", "<\\/script", ignoreCase = true)
                out = inlineFirst(
                    out,
                    Regex("""<script\s+src=["']audio-dsp\.js["']\s*>\s*</script>"""),
                    "<script>\n$safeDsp\n</script>",
                )
            }
            if (!playerJs.isNullOrBlank()) {
                val safePlayer = playerJs.replace("</script", "<\\/script", ignoreCase = true)
                out = inlineFirst(
                    out,
                    Regex("""<script\s+src=["']player\.js["']\s*>\s*</script>"""),
                    "<script>\n$safePlayer\n</script>",
                )
            }
            return out
        }

        fun normalizeCastRoute(rawPath: String): String {
            val cleaned = rawPath.trim().ifEmpty { "/" }
            val stripped = when {
                cleaned == "/cast" || cleaned == "/cast/" -> "/"
                cleaned.startsWith("/cast/") -> cleaned.removePrefix("/cast")
                cleaned.startsWith("/s/") -> {
                    val afterPrefix = cleaned.removePrefix("/s/")
                    val slashIdx = afterPrefix.indexOf('/')
                    if (slashIdx < 0) "/" else afterPrefix.substring(slashIdx)
                }
                else -> cleaned
            }
            return stripped.ifEmpty { "/" }
        }

        /**
         * Strictly sandboxes [requestedPath] inside [root], rejecting `..`, null bytes,
         * Windows/Unix drive escapes, and sibling-prefix escapes like `/VDM_secret`.
         */
        fun resolveSandboxedFile(root: File, requestedPath: String?): File? {
            val raw = requestedPath.orEmpty().trim()
            if (raw.contains('\u0000')) return null
            val normalizedInput = raw.replace('\\', '/')
            if (normalizedInput.split('/').any { it == ".." }) return null
            val cleanRel = normalizedInput.trimStart('/')
            val rootCanon = runCatching { root.canonicalFile }.getOrNull() ?: return null
            val candidate = if (cleanRel.isEmpty()) rootCanon else File(rootCanon, cleanRel)
            val candidateCanon = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
            return if (isInsideSandbox(rootCanon, candidateCanon)) candidateCanon else null
        }

        fun isInsideSandbox(rootCanon: File, candidateCanon: File): Boolean {
            val rootPath = rootCanon.path
            val candPath = candidateCanon.path
            return candPath == rootPath || candPath.startsWith(rootPath + File.separator)
        }

        /**
         * Identifies normal browser disconnects/resets (ConnectionResetException, Broken pipe,
         * SocketException, EOFException, ClosedChannelException, CancellationException) so they
         * are never treated as fatal crashes.
         */
        fun isNormalClientDisconnect(t: Throwable): Boolean {
            if (t is CancellationException ||
                t is EOFException ||
                t is SocketException ||
                t is SocketTimeoutException ||
                t is ClosedChannelException
            ) {
                return true
            }
            val clsName = t.javaClass.name
            if (clsName.contains("ConnectionReset", ignoreCase = true)) return true
            if (t is IOException) {
                val msg = t.message.orEmpty().lowercase(Locale.US)
                if (msg.contains("connection reset") ||
                    msg.contains("broken pipe") ||
                    msg.contains("connection abort") ||
                    msg.contains("software caused connection abort") ||
                    msg.contains("socket closed") ||
                    msg.contains("channel closed") ||
                    msg.contains("epipe") ||
                    msg.contains("econnreset")
                ) {
                    return true
                }
            }
            return t.cause?.let { isNormalClientDisconnect(it) } == true
        }
    }
}
