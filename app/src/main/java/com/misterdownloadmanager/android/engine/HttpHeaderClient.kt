package com.misterdownloadmanager.android.engine

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

object HttpHeaderClient {
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    const val UA_DESKTOP_CHROME =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val UA_FIREFOX =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0"
    const val UA_VLC = "VLC/3.0.21 LibVLC/3.0.21"

    val okHttp: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 24
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(20, 2, TimeUnit.MINUTES))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun buildRequest(
        url: String,
        headers: Map<String, String>,
        rangeStart: Long? = null,
        rangeEnd: Long? = null,
        ifRange: String? = null,
        defaultUserAgent: String = DEFAULT_USER_AGENT,
    ): Request {
        val builder = Request.Builder().url(url)
        var hasUserAgent = false
        headers.forEach { (rawKey, rawValue) ->
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                if (key.equals("User-Agent", ignoreCase = true)) {
                    hasUserAgent = true
                }
                if (!key.equals("Range", ignoreCase = true) &&
                    !key.equals("If-Range", ignoreCase = true)
                ) {
                    builder.header(key, value)
                }
            }
        }
        if (!hasUserAgent) {
            builder.header("User-Agent", defaultUserAgent.ifBlank { DEFAULT_USER_AGENT })
        }
        if (rangeStart != null && rangeStart >= 0L) {
            val rangeHeader = if (rangeEnd != null && rangeEnd >= rangeStart) {
                "bytes=$rangeStart-$rangeEnd"
            } else {
                "bytes=$rangeStart-"
            }
            builder.header("Range", rangeHeader)
            if (!ifRange.isNullOrBlank()) {
                builder.header("If-Range", ifRange)
            }
        }
        return builder.build()
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.3f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.3f GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        if (bytesPerSec < 1024L) return "$bytesPerSec B/s"
        val kb = bytesPerSec / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB/s", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB/s", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB/s", gb)
    }

    fun formatEta(seconds: Long): String {
        if (seconds <= 0L) return "—"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> String.format(Locale.US, "%dh %02dm", h, m)
            m > 0 -> String.format(Locale.US, "%dm %02ds", m, s)
            else -> String.format(Locale.US, "%ds", s)
        }
    }

    /** Treats HTTP 103 Early Hints and other 1xx responses as informational (never fatal). */
    fun isInformationalStatus(code: Int): Boolean = code in 100..199

    fun isAcceptableHttpStatus(code: Int, allowPartial: Boolean = true): Boolean =
        code in 200..299 || (allowPartial && code == 206) || code == 103

    fun probeUrl(
        url: String,
        headers: Map<String, String> = emptyMap(),
        defaultUserAgent: String = DEFAULT_USER_AGENT,
    ): com.misterdownloadmanager.android.IntentCaptureParser.UrlProbeOutcome? {
        val probeClient = okHttp.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()

        val headReq = buildRequest(url, headers, defaultUserAgent = defaultUserAgent)
            .newBuilder()
            .head()
            .build()

        runCatching {
            probeClient.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val contentRangeLen = resp.header("Content-Range")
                        ?.substringAfterLast('/')
                        ?.toLongOrNull() ?: -1L
                    val contentLen = resp.header("Content-Length")?.toLongOrNull()
                        ?: contentRangeLen
                    return com.misterdownloadmanager.android.IntentCaptureParser.UrlProbeOutcome(
                        finalUrl = resp.request.url.toString(),
                        contentType = resp.header("Content-Type"),
                        contentDisposition = resp.header("Content-Disposition"),
                        contentLength = contentLen,
                    )
                }
            }
        }

        val getReq = buildRequest(
            url = url,
            headers = headers,
            rangeStart = 0L,
            rangeEnd = 63L,
            defaultUserAgent = defaultUserAgent,
        )
        return runCatching {
            probeClient.newCall(getReq).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) return@use null
                val contentRangeLen = resp.header("Content-Range")
                    ?.substringAfterLast('/')
                    ?.toLongOrNull() ?: -1L
                val contentLen = contentRangeLen.takeIf { it > 0L }
                    ?: resp.header("Content-Length")?.toLongOrNull()
                    ?: -1L
                val magicBytes = runCatching {
                    val stream = resp.body?.byteStream() ?: return@runCatching ByteArray(0)
                    val buf = ByteArray(64)
                    var total = 0
                    while (total < buf.size) {
                        val n = stream.read(buf, total, buf.size - total)
                        if (n <= 0) break
                        total += n
                    }
                    buf.copyOf(total)
                }.getOrDefault(ByteArray(0))
                com.misterdownloadmanager.android.IntentCaptureParser.UrlProbeOutcome(
                    finalUrl = resp.request.url.toString(),
                    contentType = resp.header("Content-Type"),
                    contentDisposition = resp.header("Content-Disposition"),
                    contentLength = contentLen,
                    magicBytes = magicBytes,
                )
            }
        }.getOrNull()
    }

    /**
     * Identifies real file extension from the first bytes of a response payload so mislabeled
     * binaries (e.g. APKs served as `application/octet-stream` or `text/plain`) never become `.mp4`/`.txt`.
     */
    fun sniffExtensionFromMagicBytes(
        bytes: ByteArray,
        urlHint: String? = null,
        contentType: String? = null,
    ): String? {
        if (bytes.size < 3) return null
        val lowerHint = urlHint?.lowercase(Locale.US).orEmpty()
        val lowerCt = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

        // ZIP / APK (PK\x03\x04 or PK\x05\x06)
        if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            ((bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()) ||
                (bytes[2] == 0x05.toByte() && bytes[3] == 0x06.toByte()))
        ) {
            val ascii = String(bytes, Charsets.ISO_8859_1)
            val looksLikeApk = ascii.contains("AndroidManifest.xml") ||
                ascii.contains("classes.dex") ||
                lowerHint.contains(".apk") ||
                lowerCt == "application/vnd.android.package-archive"
            return if (looksLikeApk) "apk" else "zip"
        }

        // PDF (%PDF)
        if (bytes.size >= 4 &&
            bytes[0] == 0x25.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x44.toByte() && bytes[3] == 0x46.toByte()
        ) {
            return "pdf"
        }

        // RAR (Rar!)
        if (bytes.size >= 4 &&
            bytes[0] == 0x52.toByte() && bytes[1] == 0x61.toByte() &&
            bytes[2] == 0x72.toByte() && bytes[3] == 0x21.toByte()
        ) {
            return "rar"
        }

        // 7z (37 7A BC AF 27 1C)
        if (bytes.size >= 6 &&
            bytes[0] == 0x37.toByte() && bytes[1] == 0x7A.toByte() &&
            bytes[2] == 0xBC.toByte() && bytes[3] == 0xAF.toByte() &&
            bytes[4] == 0x27.toByte() && bytes[5] == 0x1C.toByte()
        ) {
            return "7z"
        }

        // MP4 / MOV ISO BMFF (offset 4..7 == "ftyp")
        if (bytes.size >= 12 &&
            bytes[4] == 0x66.toByte() && bytes[5] == 0x74.toByte() &&
            bytes[6] == 0x79.toByte() && bytes[7] == 0x70.toByte()
        ) {
            val brand = String(bytes, 8, 4, Charsets.ISO_8859_1).trim().lowercase(Locale.US)
            return if (brand == "qt") "mov" else "mp4"
        }

        // Matroska / WebM EBML header (1A 45 DF A3)
        if (bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
        ) {
            val ascii = String(bytes, Charsets.ISO_8859_1).lowercase(Locale.US)
            return if (ascii.contains("webm") || lowerCt == "video/webm") "webm" else "mkv"
        }

        // MPEG-TS sync byte (0x47)
        if (bytes[0] == 0x47.toByte()) {
            return "ts"
        }

        // MP3 (ID3 or MPEG frame sync 0xFF 0xFB / 0xF3 / 0xF2)
        if ((bytes[0] == 0x49.toByte() && bytes[1] == 0x44.toByte() && bytes[2] == 0x33.toByte()) ||
            (bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xE0) == 0xE0)
        ) {
            return "mp3"
        }

        return null
    }
}
