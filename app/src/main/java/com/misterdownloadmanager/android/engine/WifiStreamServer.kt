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
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.Locale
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
)

class WifiStreamServer(
    private val context: Context,
    private val target: WifiStreamTarget,
    private val downloadLookup: suspend (String) -> DownloadEntity?,
    private val onFirstVideoByteServed: () -> Unit,
    private val onActivity: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    private var firstByteNotified = false

    val sessionToken: String = generateToken()
    var boundPort: Int = 8080
        private set

    fun buildStreamUrl(hostIp: String): String = "http://$hostIp:$boundPort/s/$sessionToken/"

    fun start(preferredPort: Int = 8080): Int {
        if (serverSocket != null && acceptJob?.isActive == true) return boundPort
        val socket = bindAvailablePort(preferredPort)
        serverSocket = socket
        boundPort = socket.localPort

        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Throwable) {
                    continue
                }
                launch(Dispatchers.IO) {
                    handleClient(client)
                }
            }
        }
        VdmLogger.info(context, "STREAM", "Wi-Fi HTTP stream server started on port $boundPort")
        return boundPort
    }

    fun stop() {
        runCatching { acceptJob?.cancel() }
        runCatching { serverSocket?.close() }
        serverSocket = null
        scope.cancel()
        VdmLogger.info(context, "STREAM", "Wi-Fi HTTP stream server stopped")
    }

    private fun bindAvailablePort(startPort: Int): ServerSocket {
        for (port in startPort..(startPort + 20)) {
            runCatching {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
            }
        }
        return ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(0))
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 15_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.US)
            val rawPath = parts[1].substringBefore('?')

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                        line.substring(colon + 1).trim()
                }
            }

            val out = client.getOutputStream()
            if (method != "GET" && method != "HEAD") {
                writeSimpleResponse(out, 405, "Method Not Allowed", "text/plain", "Method Not Allowed".toByteArray())
                return
            }

            val expectedPrefix = "/s/$sessionToken"
            if (!rawPath.startsWith(expectedPrefix)) {
                writeSimpleResponse(out, 403, "Forbidden", "text/plain", "Forbidden".toByteArray())
                return
            }

            val subRoute = rawPath.removePrefix(expectedPrefix).ifEmpty { "/" }
            val headOnly = (method == "HEAD")

            when (subRoute) {
                "/", "/index.html" -> {
                    onActivity()
                    val latestDl = target.downloadId?.let { downloadLookup(it) }
                    val isLive = latestDl != null &&
                        latestDl.streamKind == StreamKind.HLS_M3U8 &&
                        latestDl.status != DownloadStatus.COMPLETED &&
                        !latestDl.partialFilePath.isNullOrBlank()
                    val html = buildHtmlPlayerPage(
                        title = latestDl?.fileName ?: target.title,
                        isLiveHls = isLive,
                        hasSubtitles = !target.subtitleVtt.isNullOrBlank(),
                    )
                    writeSimpleResponse(out, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8), headOnly)
                }

                "/hls.min.js" -> {
                    val bytes = runCatching {
                        context.assets.open("hls.min.js").use { it.readBytes() }
                    }.getOrNull()
                    if (bytes == null) {
                        writeSimpleResponse(out, 404, "Not Found", "text/plain", "hls.min.js missing".toByteArray(), headOnly)
                    } else {
                        writeSimpleResponse(out, 200, "OK", "application/javascript; charset=utf-8", bytes, headOnly)
                    }
                }

                "/subtitles.vtt" -> {
                    val vtt = target.subtitleVtt
                    if (vtt.isNullOrBlank()) {
                        writeSimpleResponse(out, 404, "Not Found", "text/plain", "No subtitles".toByteArray(), headOnly)
                    } else {
                        writeSimpleResponse(out, 200, "OK", "text/vtt; charset=utf-8", vtt.toByteArray(Charsets.UTF_8), headOnly)
                    }
                }

                "/status.json" -> {
                    val latestDl = target.downloadId?.let { downloadLookup(it) }
                    val json = JSONObject().apply {
                        put("status", latestDl?.status?.name ?: "COMPLETED")
                        put("completed", latestDl == null || latestDl.status == DownloadStatus.COMPLETED)
                        put("bytesDownloaded", latestDl?.bytesDownloaded ?: 0L)
                        put("totalBytes", latestDl?.totalBytes ?: 0L)
                        put("totalDurationMs", latestDl?.totalDurationMs ?: 0L)
                        put("downloadedDurationMs", latestDl?.downloadedDurationMs ?: 0L)
                    }.toString()
                    writeSimpleResponse(out, 200, "OK", "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8), headOnly)
                }

                "/playlist.m3u8" -> {
                    onActivity()
                    val latestDl = target.downloadId?.let { downloadLookup(it) }
                    val tsFile = latestDl?.partialFilePath?.takeIf { it.isNotBlank() }?.let(::File)
                        ?: target.directOrCompletedPath?.takeIf { !it.startsWith("content://") && it.endsWith(".ts", true) }?.let(::File)

                    if (tsFile == null || !tsFile.exists() || tsFile.length() == 0L) {
                        writeSimpleResponse(out, 404, "Not Found", "text/plain", "Stream not ready".toByteArray(), headOnly)
                        return
                    }

                    val playlist = buildLiveHlsPlaylist(tsFile, latestDl)
                    writeSimpleResponse(
                        out,
                        200,
                        "OK",
                        "application/vnd.apple.mpegurl; charset=utf-8",
                        playlist.toByteArray(Charsets.UTF_8),
                        headOnly,
                    )
                }

                "/live.ts" -> {
                    onActivity()
                    val latestDl = target.downloadId?.let { downloadLookup(it) }
                    val tsFile = latestDl?.partialFilePath?.takeIf { it.isNotBlank() }?.let(::File)
                        ?: target.directOrCompletedPath?.takeIf { !it.startsWith("content://") }?.let(::File)
                    if (tsFile == null || !tsFile.exists()) {
                        writeSimpleResponse(out, 404, "Not Found", "text/plain", "File not found".toByteArray(), headOnly)
                        return
                    }
                    serveLocalFileWithRange(
                        out = out,
                        file = tsFile,
                        mimeType = "video/mp2t",
                        rangeHeader = headers["range"],
                        headOnly = headOnly,
                    )
                }

                "/video" -> {
                    onActivity()
                    val latestDl = target.downloadId?.let { downloadLookup(it) }
                    val targetPath = when {
                        latestDl?.status == DownloadStatus.COMPLETED && !latestDl.outputUri.isNullOrBlank() -> latestDl.outputUri
                        latestDl != null && !latestDl.partialFilePath.isNullOrBlank() -> latestDl.partialFilePath
                        else -> target.directOrCompletedPath
                    }
                    if (targetPath.isNullOrBlank()) {
                        writeSimpleResponse(out, 404, "Not Found", "text/plain", "Video missing".toByteArray(), headOnly)
                        return
                    }
                    val mime = guessVideoMime(targetPath, latestDl?.fileName ?: target.title)
                    if (targetPath.startsWith("content://")) {
                        serveContentUriWithRange(
                            out = out,
                            uri = Uri.parse(targetPath),
                            mimeType = mime,
                            rangeHeader = headers["range"],
                            headOnly = headOnly,
                        )
                    } else {
                        val file = File(targetPath)
                        if (!file.exists()) {
                            writeSimpleResponse(out, 404, "Not Found", "text/plain", "File not found".toByteArray(), headOnly)
                            return
                        }
                        serveLocalFileWithRange(
                            out = out,
                            file = file,
                            mimeType = mime,
                            rangeHeader = headers["range"],
                            headOnly = headOnly,
                        )
                    }
                }

                else -> {
                    writeSimpleResponse(out, 404, "Not Found", "text/plain", "Not Found".toByteArray(), headOnly)
                }
            }
        }
    }

    private fun notifyFirstVideoServed() {
        onActivity()
        if (!firstByteNotified) {
            firstByteNotified = true
            onFirstVideoByteServed()
        }
    }

    private fun serveLocalFileWithRange(
        out: OutputStream,
        file: File,
        mimeType: String,
        rangeHeader: String?,
        headOnly: Boolean,
    ) {
        val totalLen = file.length()
        val parsed = HttpByteRange.parse(rangeHeader, totalLen)
        if (parsed.isFailure) {
            val header = buildString {
                append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                append("Content-Range: bytes */$totalLen\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.ISO_8859_1))
            out.flush()
            return
        }

        val range = parsed.getOrNull()
        val start = range?.start ?: 0L
        val length = range?.contentLength ?: totalLen
        val statusLine = if (range != null) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"

        val responseHeaders = buildString {
            append("$statusLine\r\n")
            append("Content-Type: $mimeType\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: $length\r\n")
            if (range != null) {
                append("Content-Range: bytes ${range.start}-${range.end}/$totalLen\r\n")
            }
            append("Cache-Control: no-cache\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(responseHeaders.toByteArray(Charsets.ISO_8859_1))
        out.flush()
        if (headOnly || length <= 0L) return

        notifyFirstVideoServed()
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buffer = ByteArray(64 * 1024)
            var remaining = length
            while (remaining > 0L) {
                val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                val read = raf.read(buffer, 0, toRead)
                if (read == -1) break
                out.write(buffer, 0, read)
                remaining -= read
            }
            out.flush()
        }
    }

    private fun serveContentUriWithRange(
        out: OutputStream,
        uri: Uri,
        mimeType: String,
        rangeHeader: String?,
        headOnly: Boolean,
    ) {
        val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: run {
            writeSimpleResponse(out, 404, "Not Found", "text/plain", "Cannot open URI".toByteArray(), headOnly)
            return
        }
        pfd.use { descriptor ->
            val statSize = descriptor.statSize
            if (statSize <= 0L) {
                writeSimpleResponse(out, 416, "Range Not Satisfiable", "text/plain", ByteArray(0), true)
                return
            }
            val parsed = HttpByteRange.parse(rangeHeader, statSize)
            if (parsed.isFailure) {
                val header = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$statSize\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.ISO_8859_1))
                out.flush()
                return
            }
            val range = parsed.getOrNull()
            val start = range?.start ?: 0L
            val length = range?.contentLength ?: statSize
            val statusLine = if (range != null) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
            val responseHeaders = buildString {
                append("$statusLine\r\n")
                append("Content-Type: $mimeType\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: $length\r\n")
                if (range != null) {
                    append("Content-Range: bytes ${range.start}-${range.end}/$statSize\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            out.write(responseHeaders.toByteArray(Charsets.ISO_8859_1))
            out.flush()
            if (headOnly || length <= 0L) return

            notifyFirstVideoServed()
            BufferedInputStream(FileInputStream(descriptor.fileDescriptor), 64 * 1024).use { input ->
                var skipped = 0L
                while (skipped < start) {
                    val s = input.skip(start - skipped)
                    if (s <= 0L) {
                        if (input.read() == -1) break
                        skipped++
                    } else {
                        skipped += s
                    }
                }
                val buffer = ByteArray(64 * 1024)
                var remaining = length
                while (remaining > 0L) {
                    val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                    val read = input.read(buffer, 0, toRead)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                    remaining -= read
                }
                out.flush()
            }
        }
    }

    private fun buildLiveHlsPlaylist(tsFile: File, download: DownloadEntity?): String {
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

        return buildString {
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
    }

    private fun readHlsIndexSegments(indexFile: File): List<HlsIndexSegment> {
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

    private fun writeSimpleResponse(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        headOnly: Boolean = false,
    ) {
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        if (!headOnly && body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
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

    private fun buildHtmlPlayerPage(
        title: String,
        isLiveHls: Boolean,
        hasSubtitles: Boolean,
    ): String {
        val safeTitle = title
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
        val subTrackTag = if (hasSubtitles) {
            """<track id="vdmSubTrack" kind="subtitles" label="Subtitles" src="./subtitles.vtt" default>"""
        } else ""
        val hlsScriptTag = if (isLiveHls) {
            """<script src="./hls.min.js"></script>"""
        } else ""

        return """
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>$safeTitle — VDM Stream</title>
  $hlsScriptTag
  <style>
    :root { --accent: #57cc5a; --glass: rgba(18, 20, 26, 0.78); }
    * { box-sizing: border-box; }
    body {
      margin: 0; background: #07080b; color: #f2f4f8;
      font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif;
      display: flex; flex-direction: column; height: 100vh; overflow: hidden;
    }
    .stage {
      position: relative; flex: 1; display: flex; align-items: center; justify-content: center;
      background: #000;
    }
    video { width: 100%; height: 100%; max-height: 100vh; background: #000; outline: none; }
    video::cue {
      background: rgba(0, 0, 0, 0.65); color: #fff; font-size: 1.05em;
    }
    .top-pill {
      position: absolute; top: 16px; left: 16px; right: 16px;
      display: flex; align-items: center; justify-content: space-between; gap: 12px;
      pointer-events: none;
    }
    .pill {
      pointer-events: auto;
      background: var(--glass); border: 1px solid rgba(255,255,255,0.14);
      backdrop-filter: blur(12px); border-radius: 999px;
      padding: 8px 16px; display: inline-flex; align-items: center; gap: 10px;
      max-width: 78%;
    }
    .title { font-weight: 600; font-size: 14px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .badge {
      font-size: 11px; font-weight: 700; color: #071209; background: var(--accent);
      padding: 2px 8px; border-radius: 999px;
    }
    .controls {
      position: absolute; left: 16px; right: 16px; bottom: 16px;
      background: var(--glass); border: 1px solid rgba(255,255,255,0.14);
      backdrop-filter: blur(12px); border-radius: 20px; padding: 10px 16px;
      display: flex; flex-direction: column; gap: 8px;
      transition: opacity 0.2s ease;
    }
    .seek-row { display: flex; align-items: center; gap: 10px; font-variant-numeric: tabular-nums; font-size: 13px; }
    input[type="range"] { accent-color: var(--accent); cursor: pointer; }
    .seek { flex: 1; height: 4px; }
    .btn-row { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 10px; }
    .grp { display: flex; align-items: center; gap: 8px; }
    button, select {
      background: rgba(255,255,255,0.12); color: #fff; border: 1px solid rgba(255,255,255,0.14);
      border-radius: 999px; padding: 6px 13px; font-size: 13px; font-weight: 600; cursor: pointer;
    }
    button:hover, select:hover { background: rgba(255,255,255,0.22); }
    .notice {
      position: absolute; top: 68px; left: 50%; transform: translateX(-50%);
      background: rgba(180, 40, 40, 0.9); color: #fff; padding: 10px 16px; border-radius: 12px;
      font-size: 13px; display: none; max-width: 90%; text-align: center;
    }
  </style>
</head>
<body>
  <div class="stage" id="stage">
    <video id="video" playsinline preload="metadata" crossorigin="anonymous">
      $subTrackTag
    </video>
    <div class="top-pill">
      <div class="pill">
        <span class="title">$safeTitle</span>
        <span class="badge" id="modeBadge">${if (isLiveHls) "LIVE HLS" else "VDM Wi-Fi"}</span>
      </div>
    </div>
    <div class="notice" id="errNotice"></div>
    <div class="controls" id="controls">
      <div class="seek-row">
        <span id="curTime">00:00</span>
        <input class="seek" id="seekBar" type="range" min="0" max="100" step="0.1" value="0" />
        <span id="totTime">00:00</span>
      </div>
      <div class="btn-row">
        <div class="grp">
          <button id="playBtn">Play</button>
          <button id="rwBtn">-10s</button>
          <button id="fwBtn">+10s</button>
        </div>
        <div class="grp">
          <label style="font-size:12px;">Vol</label>
          <input id="volBar" type="range" min="0" max="1" step="0.05" value="1" style="width:80px;" />
          <select id="speedSel">
            <option value="0.5">0.5x</option>
            <option value="0.75">0.75x</option>
            <option value="1" selected>1.0x</option>
            <option value="1.25">1.25x</option>
            <option value="1.5">1.5x</option>
            <option value="2">2.0x</option>
          </select>
          ${if (hasSubtitles) """<button id="ccBtn">CC</button>""" else ""}
          <button id="fsBtn">Fullscreen</button>
        </div>
      </div>
    </div>
  </div>
  <script>
    const video = document.getElementById('video');
    const playBtn = document.getElementById('playBtn');
    const seekBar = document.getElementById('seekBar');
    const curTime = document.getElementById('curTime');
    const totTime = document.getElementById('totTime');
    const volBar = document.getElementById('volBar');
    const speedSel = document.getElementById('speedSel');
    const errNotice = document.getElementById('errNotice');
    const modeBadge = document.getElementById('modeBadge');
    const stage = document.getElementById('stage');
    const isLive = ${if (isLiveHls) "true" else "false"};
    let hls = null;
    let totalDurationHintSec = 0;

    function fmt(sec) {
      if (!isFinite(sec) || sec < 0) return '00:00';
      const s = Math.floor(sec);
      const h = Math.floor(s / 3600);
      const m = Math.floor((s % 3600) / 60);
      const r = s % 60;
      const mm = String(m).padStart(2, '0');
      const ss = String(r).padStart(2, '0');
      return h > 0 ? h + ':' + mm + ':' + ss : mm + ':' + ss;
    }

    function showErr(msg) {
      errNotice.textContent = msg;
      errNotice.style.display = 'block';
    }

    function loadDirectVideo(resumeAt) {
      if (hls) { try { hls.destroy(); } catch(_) {} hls = null; }
      modeBadge.textContent = 'VDM Wi-Fi';
      video.src = './video';
      video.addEventListener('loadedmetadata', () => {
        if (resumeAt > 1 && isFinite(video.duration) && resumeAt < video.duration) {
          video.currentTime = resumeAt;
        }
        video.play().catch(() => {});
      }, { once: true });
    }

    if (isLive && window.Hls && Hls.isSupported()) {
      hls = new Hls({ lowLatencyMode: false, backBufferLength: 60 });
      hls.loadSource('./playlist.m3u8');
      hls.attachMedia(video);
      hls.on(Hls.Events.ERROR, (ev, data) => {
        if (data.fatal) {
          fetch('./status.json').then(r => r.json()).then(st => {
            if (st.completed) loadDirectVideo(video.currentTime || 0);
            else if (data.type === Hls.ErrorTypes.NETWORK_ERROR) hls.startLoad();
            else showErr('Stream playback error (' + (data.details || 'codec') + '). Try Chrome/Edge or VLC.');
          }).catch(() => showErr('Connection lost with VDM Wi-Fi server.'));
        }
      });
    } else if (isLive && video.canPlayType('application/vnd.apple.mpegurl')) {
      video.src = './playlist.m3u8';
    } else {
      loadDirectVideo(0);
    }

    async function pollStatus() {
      try {
        const res = await fetch('./status.json');
        if (!res.ok) return;
        const st = await res.json();
        if (st.totalDurationMs > 0) totalDurationHintSec = st.totalDurationMs / 1000;
        if (isLive && st.completed) {
          modeBadge.textContent = 'READY MP4';
        }
      } catch (_) {}
    }
    setInterval(pollStatus, 2500);
    pollStatus();

    video.addEventListener('error', () => {
      const code = video.error ? video.error.code : 0;
      if (code === 4 || code === 3) {
        showErr('Your browser may not support this video/audio codec (e.g. HEVC or AC-3). Try Microsoft Edge, Safari, or VLC.');
      } else {
        showErr('Unable to play media stream.');
      }
    });

    playBtn.onclick = () => {
      if (video.paused) video.play().catch(() => {});
      else video.pause();
    };
    document.getElementById('rwBtn').onclick = () => { video.currentTime = Math.max(0, video.currentTime - 10); };
    document.getElementById('fwBtn').onclick = () => { video.currentTime = video.currentTime + 10; };
    volBar.oninput = () => { video.volume = parseFloat(volBar.value); };
    speedSel.onchange = () => { video.playbackRate = parseFloat(speedSel.value); };
    document.getElementById('fsBtn').onclick = () => {
      if (!document.fullscreenElement) stage.requestFullscreen().catch(() => {});
      else document.exitFullscreen().catch(() => {});
    };
    const ccBtn = document.getElementById('ccBtn');
    if (ccBtn) {
      ccBtn.onclick = () => {
        for (let i = 0; i < video.textTracks.length; i++) {
          const t = video.textTracks[i];
          t.mode = (t.mode === 'showing') ? 'hidden' : 'showing';
        }
      };
    }

    let scrubbing = false;
    seekBar.oninput = () => { scrubbing = true; };
    seekBar.onchange = () => {
      const dur = Math.max(video.duration || 0, totalDurationHintSec || 0);
      if (dur > 0) video.currentTime = (parseFloat(seekBar.value) / 100) * dur;
      scrubbing = false;
    };

    function updateUi() {
      playBtn.textContent = video.paused ? 'Play' : 'Pause';
      const dur = isFinite(video.duration) && video.duration > 0 ? video.duration : totalDurationHintSec;
      curTime.textContent = fmt(video.currentTime);
      totTime.textContent = dur > 0 ? fmt(dur) : '--:--';
      if (!scrubbing && dur > 0) {
        seekBar.value = String(Math.min(100, Math.max(0, (video.currentTime / dur) * 100)));
      }
    }
    video.addEventListener('timeupdate', updateUi);
    video.addEventListener('play', updateUi);
    video.addEventListener('pause', updateUi);
    video.addEventListener('loadedmetadata', updateUi);
  </script>
</body>
</html>
""".trimIndent()
    }

    companion object {
        private fun generateToken(): String {
            val rnd = SecureRandom()
            val bytes = ByteArray(10)
            rnd.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
