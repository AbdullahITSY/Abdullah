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
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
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
            rangeEnd = 0L,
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
                com.misterdownloadmanager.android.IntentCaptureParser.UrlProbeOutcome(
                    finalUrl = resp.request.url.toString(),
                    contentType = resp.header("Content-Type"),
                    contentDisposition = resp.header("Content-Disposition"),
                    contentLength = contentLen,
                )
            }
        }.getOrNull()
    }
}
