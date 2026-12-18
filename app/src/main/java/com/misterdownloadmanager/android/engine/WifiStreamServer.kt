package com.misterdownloadmanager.android.engine

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.StreamKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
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
    private val clientHeartbeats = ConcurrentHashMap<String, Long>()
    private val bytesWindowLock = Any()
    private val transferSamples = ArrayDeque<Pair<Long, Long>>() // (timestampMs, bytes)
    private var windowBytesSum: Long = 0L

    @Volatile
    private var firstByteNotified = false

    @Volatile
    private var cachedPlayerHtml: ByteArray? = null

    @Volatile
    private var cachedHlsJs: ByteArray? = null

    var boundPort: Int = DEFAULT_PORT
        private set

    fun updateTarget(newTarget: WifiStreamTarget?) {
        currentTarget = newTarget
        firstByteNotified = false
        sessionEpoch.incrementAndGet()
    }

    fun buildStreamUrl(hostIp: String): String = "http://$hostIp:$boundPort/s/$sessionToken"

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
            while (isActive && channel.isOpen) {
                val clientChannel = try {
                    channel.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    if (!channel.isOpen) break
                    continue
                } catch (_: Throwable) {
                    continue
                }
                launch(Dispatchers.IO) {
                    handleClient(clientChannel)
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
                client.sendBufferSize = SOCKET_BUFFER_BYTES
                client.receiveBufferSize = 64 * 1024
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
                while (true) {
                    val line = readHttpLine(input) ?: break
                    if (line.isEmpty()) break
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

                val subRoute = normalizeCastRoute(rawPath)
                val headOnly = (method == "HEAD")

                if (method == "POST") {
                    if (subRoute == "/api/progress") {
                        handleProgressPost(bodyBytes)
                        writeSimpleResponse(
                            out = clientChannel,
                            code = 200,
                            reason = "OK",
                            contentType = "application/json; charset=utf-8",
                            body = """{"ok":true}""".toByteArray(Charsets.UTF_8),
                            keepAlive = keepAlive,
                        )
                    } else {
                        writeSimpleResponse(
                            out = clientChannel,
                            code = 404,
                            reason = "Not Found",
                            contentType = "text/plain",
                            body = "Not Found".toByteArray(),
                            keepAlive = keepAlive,
                        )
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
                    "/", "/index.html" -> {
                        onActivity()
                        val cid = queryParams["cid"] ?: "$remoteKeyBase:page"
                        clientHeartbeats[cid] = System.currentTimeMillis()
                        val htmlBytes = loadCastPlayerHtml()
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

                    "/status.json", "/api/now-playing" -> {
                        val cid = queryParams["cid"] ?: "$remoteKeyBase:${headers["user-agent"]?.hashCode() ?: 0}"
                        clientHeartbeats[cid] = System.currentTimeMillis()

                        val snapTarget = currentTarget
                        val latestDl = snapTarget?.downloadId?.let { downloadLookup(it) }
                        val active = snapTarget != null
                        val isLive = active && latestDl != null &&
                            latestDl.streamKind == StreamKind.HLS_M3U8 &&
                            latestDl.status != DownloadStatus.COMPLETED &&
                            !latestDl.partialFilePath.isNullOrBlank()
                        val modeStr = if (connectionModeProvider() == CastConnectionMode.DIRECT_HOTSPOT) "HOTSPOT" else "WIFI"

                        val json = JSONObject().apply {
                            put("active", active)
                            put("sessionEpoch", sessionEpoch.get())
                            put("sessionToken", sessionToken)
                            put("connectionMode", modeStr)
                            put("downloadId", snapTarget?.downloadId ?: JSONObject.NULL)
                            put("title", latestDl?.fileName ?: snapTarget?.title ?: "VDM Cast Player")
                            put("fileName", latestDl?.fileName ?: snapTarget?.title ?: "video.mp4")
                            put("isLiveHls", isLive)
                            put("hasSubtitles", !snapTarget?.subtitleVtt.isNullOrBlank())
                            put("startOffsetSec", ((snapTarget?.startOffsetMs ?: 0L).coerceAtLeast(0L)) / 1000.0)
                            put("status", if (!active) "STANDBY" else (latestDl?.status?.name ?: "COMPLETED"))
                            put("completed", !active || latestDl == null || latestDl.status == DownloadStatus.COMPLETED)
                            put("bytesDownloaded", latestDl?.bytesDownloaded ?: 0L)
                            put("totalBytes", latestDl?.totalBytes ?: 0L)
                            put("totalDurationMs", latestDl?.totalDurationMs ?: 0L)
                            put("downloadedDurationMs", latestDl?.downloadedDurationMs ?: 0L)
                            put("serverRateBytesPerSec", currentRateBytesPerSec())
                            put("connectedClients", connectedClientCount())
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
        } catch (_: Throwable) {
            // Closed cleanly by client disconnect or timeout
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

    private fun loadCastPlayerHtml(): ByteArray {
        cachedPlayerHtml?.let { return it }
        val loaded = runCatching {
            context.assets.open("cast_player.html").use { it.readBytes() }
        }.getOrElse {
            "<html><body style='background:#07080b;color:#fff;font-family:sans-serif'><h2>VDM Cast Player</h2></body></html>".toByteArray(Charsets.UTF_8)
        }
        cachedPlayerHtml = loaded
        return loaded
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
        writeRangeHeaders(out, mimeType, range, totalLen, length, keepAlive, cacheControl, attachmentFileName)
        if (headOnly || length <= 0L) return

        notifyFirstVideoServed()
        RandomAccessFile(file, "r").use { raf ->
            streamChannelRangeZeroCopy(raf.channel, start, length, out)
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
        val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: run {
            writeSimpleResponse(out, 404, "Not Found", "text/plain", "Cannot open URI".toByteArray(), headOnly, keepAlive)
            return
        }
        pfd.use { descriptor ->
            val statSize = descriptor.statSize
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
            FileInputStream(descriptor.fileDescriptor).use { fis ->
                streamChannelRangeZeroCopy(fis.channel, start, length, out)
            }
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

        while (remaining > 0L) {
            val chunk = minOf(remaining, STREAM_BUFFER_BYTES.toLong())
            val transferred = try {
                channel.transferTo(pos, chunk, out)
            } catch (_: IOException) {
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
    }

    private fun streamChannelRangeBuffered(
        channel: FileChannel,
        start: Long,
        length: Long,
        out: WritableByteChannel,
    ) {
        channel.position(start)
        val byteBuf = ByteBuffer.allocate(STREAM_BUFFER_BYTES)
        var remaining = length
        while (remaining > 0L) {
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
            append("Content-Length: 0\r\n")
            append(connectionHeaderBlock(keepAlive))
            append("\r\n")
        }
        writeFully(out, ByteBuffer.wrap(header.toByteArray(Charsets.ISO_8859_1)))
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

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        query.split('&').forEach { pair ->
            val eq = pair.indexOf('=')
            if (eq > 0) {
                result[pair.substring(0, eq)] = pair.substring(eq + 1)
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
    }
}
