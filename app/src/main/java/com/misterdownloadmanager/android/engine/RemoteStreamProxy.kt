package com.misterdownloadmanager.android.engine

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Cast-ANY-video HTTP & HLS reverse proxy with a fixed 32 MB LRU segment cache
 * and true streaming passthrough for large progressive MP4/MKV/WebM videos (no 16 MB truncation).
 *
 * Forwards original request headers (`Referer`, `User-Agent`, `Origin`, `Cookie`,
 * `Authorization`, `Range`), handles `HEAD` without downloading media bodies, preserves
 * HTTP `206 Partial Content` + `Content-Range`, and rewrites `.m3u8` segment & AES-128 key URLs.
 */
class RemoteStreamProxy(
    private val maxCacheBytes: Long = DEFAULT_CACHE_BYTES,
    private val client: OkHttpClient = defaultProxyClient(),
) {
    private val cacheLock = Any()
    private var cachedBytes: Long = 0L
    private val segmentCache = object : LinkedHashMap<String, CacheEntry>(32, 0.75f, true) {}

    data class CacheEntry(
        val bytes: ByteArray,
        val contentType: String,
        val statusCode: Int = 200,
        val acceptRanges: String? = "bytes",
        val contentRange: String? = null,
        val storedAtMs: Long = System.currentTimeMillis(),
    )

    data class ProxyResponse(
        val statusCode: Int,
        val contentType: String,
        val body: ByteArray,
        val acceptRanges: String? = null,
        val contentRange: String? = null,
        val fromCache: Boolean = false,
    )

    /**
     * Streaming proxy handle. Either [bufferedBody] is populated (cache hit, rewritten HLS manifest,
     * or HEAD request) or [stream] is open and must be closed by the caller after piping bytes.
     */
    class StreamProxyHandle(
        val statusCode: Int,
        val contentType: String,
        val contentLength: Long,
        val acceptRanges: String?,
        val contentRange: String?,
        val fromCache: Boolean,
        val bufferedBody: ByteArray?,
        val stream: InputStream?,
        private val responseToClose: Response? = null,
    ) : Closeable {
        override fun close() {
            runCatching { stream?.close() }
            runCatching { responseToClose?.close() }
        }
    }

    fun currentCacheBytes(): Long = synchronized(cacheLock) { cachedBytes }

    fun clearCache() {
        synchronized(cacheLock) {
            segmentCache.clear()
            cachedBytes = 0L
        }
    }

    /**
     * Opens a streaming reverse-proxy response so arbitrarily large MP4/MKV files stream
     * directly from OkHttp to the LAN socket without buffering the whole video in RAM.
     */
    fun openStream(
        targetUrl: String,
        upstreamHeaders: Map<String, String> = emptyMap(),
        rangeHeader: String? = null,
        headOnly: Boolean = false,
        proxyRoutePrefix: String = "/api/proxy?url=",
        sessionToken: String? = null,
    ): StreamProxyHandle {
        val parsed = runCatching { URI(targetUrl) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase(Locale.US)
        require(scheme == "http" || scheme == "https") {
            "Unsupported proxy scheme: $scheme"
        }

        val isPlaylist = isHlsPlaylistUrl(targetUrl, null)
        val cacheKey = if (!isPlaylist && !headOnly) buildCacheKey(targetUrl, rangeHeader) else null
        if (cacheKey != null) {
            getCached(cacheKey)?.let { hit ->
                return StreamProxyHandle(
                    statusCode = hit.statusCode,
                    contentType = hit.contentType,
                    contentLength = hit.bytes.size.toLong(),
                    acceptRanges = hit.acceptRanges ?: "bytes",
                    contentRange = hit.contentRange,
                    fromCache = true,
                    bufferedBody = hit.bytes,
                    stream = null,
                )
            }
        }

        val req = buildUpstreamRequest(targetUrl, upstreamHeaders, rangeHeader, headOnly)
        val resp = client.newCall(req).execute()
        val ct = resp.header("Content-Type") ?: "application/octet-stream"
        val acceptRanges = resp.header("Accept-Ranges")
        val contentRange = resp.header("Content-Range")
        val upstreamLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L

        if (headOnly) {
            val code = resp.code
            resp.close()
            return StreamProxyHandle(
                statusCode = code,
                contentType = ct,
                contentLength = upstreamLength.coerceAtLeast(0L),
                acceptRanges = acceptRanges,
                contentRange = contentRange,
                fromCache = false,
                bufferedBody = ByteArray(0),
                stream = null,
            )
        }

        if (resp.isSuccessful && isHlsPlaylistUrl(targetUrl, ct)) {
            resp.use { r ->
                val rawBytes = readCappedBytes(r.body?.byteStream(), MAX_PLAYLIST_BYTES)
                val rawText = String(rawBytes, Charsets.UTF_8)
                val rewritten = rewriteM3u8Playlist(
                    playlistText = rawText,
                    baseUrl = r.request.url.toString(),
                    proxyRoutePrefix = proxyRoutePrefix,
                    sessionToken = sessionToken,
                ).toByteArray(Charsets.UTF_8)
                return StreamProxyHandle(
                    statusCode = r.code,
                    contentType = "application/vnd.apple.mpegurl; charset=utf-8",
                    contentLength = rewritten.size.toLong(),
                    acceptRanges = null,
                    contentRange = null,
                    fromCache = false,
                    bufferedBody = rewritten,
                    stream = null,
                )
            }
        }

        // Cache small-to-medium segments (<= 8 MB) inside the fixed 32 MB LRU cache
        val shouldCache = cacheKey != null &&
            (resp.code == 200 || resp.code == 206) &&
            upstreamLength in 1L..MAX_CACHEABLE_SEGMENT_BYTES.toLong()
        if (shouldCache) {
            resp.use { r ->
                val bytes = readCappedBytes(r.body?.byteStream(), MAX_CACHEABLE_SEGMENT_BYTES)
                if (bytes.isNotEmpty() && bytes.size <= MAX_CACHEABLE_SEGMENT_BYTES) {
                    putCached(
                        cacheKey!!,
                        CacheEntry(
                            bytes = bytes,
                            contentType = ct,
                            statusCode = r.code,
                            acceptRanges = acceptRanges ?: "bytes",
                            contentRange = contentRange,
                        ),
                    )
                }
                return StreamProxyHandle(
                    statusCode = r.code,
                    contentType = ct,
                    contentLength = bytes.size.toLong(),
                    acceptRanges = acceptRanges ?: "bytes",
                    contentRange = contentRange,
                    fromCache = false,
                    bufferedBody = bytes,
                    stream = null,
                )
            }
        }

        // Stream directly without truncation for large progressive media or unknown length
        val bodyStream = resp.body?.byteStream()
        return StreamProxyHandle(
            statusCode = resp.code,
            contentType = ct,
            contentLength = upstreamLength,
            acceptRanges = acceptRanges,
            contentRange = contentRange,
            fromCache = false,
            bufferedBody = null,
            stream = bodyStream,
            responseToClose = resp,
        )
    }

    /**
     * Convenience buffered fetch used by unit tests and small manifest/segment fetches.
     */
    fun fetch(
        targetUrl: String,
        upstreamHeaders: Map<String, String> = emptyMap(),
        rangeHeader: String? = null,
        proxyRoutePrefix: String = "/api/proxy?url=",
        sessionToken: String? = null,
    ): ProxyResponse {
        openStream(
            targetUrl = targetUrl,
            upstreamHeaders = upstreamHeaders,
            rangeHeader = rangeHeader,
            headOnly = false,
            proxyRoutePrefix = proxyRoutePrefix,
            sessionToken = sessionToken,
        ).use { handle ->
            val bytes = handle.bufferedBody
                ?: readCappedBytes(handle.stream, MAX_BUFFERED_FETCH_BYTES)
            return ProxyResponse(
                statusCode = handle.statusCode,
                contentType = handle.contentType,
                body = bytes,
                acceptRanges = handle.acceptRanges,
                contentRange = handle.contentRange,
                fromCache = handle.fromCache,
            )
        }
    }

    private fun buildUpstreamRequest(
        targetUrl: String,
        upstreamHeaders: Map<String, String>,
        rangeHeader: String?,
        headOnly: Boolean,
    ): Request {
        val reqBuilder = Request.Builder().url(targetUrl)
        var hasUa = false
        upstreamHeaders.forEach { (k, v) ->
            val key = k.trim()
            val value = v.trim()
            if (key.isNotEmpty() && value.isNotEmpty() && isForwardableHeader(key)) {
                if (key.equals("User-Agent", ignoreCase = true)) hasUa = true
                reqBuilder.header(key, value)
            }
        }
        if (!hasUa) {
            reqBuilder.header("User-Agent", HttpHeaderClient.DEFAULT_USER_AGENT)
        }
        if (!rangeHeader.isNullOrBlank()) {
            reqBuilder.header("Range", rangeHeader)
        }
        if (headOnly) {
            reqBuilder.head()
        }
        return reqBuilder.build()
    }

    private fun getCached(key: String): CacheEntry? = synchronized(cacheLock) {
        segmentCache[key]
    }

    private fun putCached(key: String, entry: CacheEntry) {
        val size = entry.bytes.size.toLong()
        if (size <= 0L || size > maxCacheBytes) return
        synchronized(cacheLock) {
            segmentCache.remove(key)?.let { old -> cachedBytes -= old.bytes.size.toLong() }
            val iter = segmentCache.entries.iterator()
            while (cachedBytes + size > maxCacheBytes && iter.hasNext()) {
                val oldest = iter.next()
                cachedBytes -= oldest.value.bytes.size.toLong()
                iter.remove()
            }
            segmentCache[key] = entry
            cachedBytes += size
        }
    }

    private fun buildCacheKey(url: String, rangeHeader: String?): String =
        if (rangeHeader.isNullOrBlank()) url else "$url|range=$rangeHeader"

    private fun readCappedBytes(stream: InputStream?, maxBytes: Int): ByteArray {
        if (stream == null) return ByteArray(0)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0
        stream.use { input ->
            while (total < maxBytes) {
                val toRead = minOf(buf.size, maxBytes - total)
                val r = input.read(buf, 0, toRead)
                if (r == -1) break
                out.write(buf, 0, r)
                total += r
            }
        }
        return out.toByteArray()
    }

    companion object {
        const val DEFAULT_CACHE_BYTES: Long = 32L * 1024L * 1024L // Fixed 32 MB LRU segment cache
        private const val MAX_CACHEABLE_SEGMENT_BYTES = 8 * 1024 * 1024
        private const val MAX_PLAYLIST_BYTES = 8 * 1024 * 1024
        private const val MAX_BUFFERED_FETCH_BYTES = 16 * 1024 * 1024

        private val FORWARDABLE_HEADERS = setOf(
            "referer",
            "user-agent",
            "origin",
            "cookie",
            "authorization",
            "accept",
            "accept-language",
        )

        fun isForwardableHeader(name: String): Boolean =
            name.lowercase(Locale.US) in FORWARDABLE_HEADERS

        fun isHlsPlaylistUrl(url: String, contentType: String?): Boolean {
            val cleanUrl = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
            val ct = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            return cleanUrl.endsWith(".m3u8") ||
                ct == "application/vnd.apple.mpegurl" ||
                ct == "application/x-mpegurl"
        }

        fun rewriteM3u8Playlist(
            playlistText: String,
            baseUrl: String,
            proxyRoutePrefix: String = "/api/proxy?url=",
            sessionToken: String? = null,
        ): String {
            val baseUri = runCatching { URI(baseUrl) }.getOrNull()
            val uriAttrRegex = Regex("""URI="([^"]+)"""")

            fun wrapUrl(rawRef: String): String {
                val resolved = resolveUrl(baseUri, baseUrl, rawRef.trim())
                val encoded = URLEncoder.encode(resolved, StandardCharsets.UTF_8.name())
                val tokenSuffix = if (!sessionToken.isNullOrBlank()) {
                    "&token=${URLEncoder.encode(sessionToken, StandardCharsets.UTF_8.name())}"
                } else ""
                return "$proxyRoutePrefix$encoded$tokenSuffix"
            }

            return playlistText.lineSequence().joinToString("\n") { rawLine ->
                val trimmed = rawLine.trim()
                when {
                    trimmed.isEmpty() -> rawLine
                    trimmed.startsWith("#EXT-X-KEY") ||
                        trimmed.startsWith("#EXT-X-MAP") ||
                        trimmed.startsWith("#EXT-X-MEDIA") ||
                        trimmed.startsWith("#EXT-X-I-FRAME-STREAM-INF") -> {
                        uriAttrRegex.replace(rawLine) { match ->
                            val inner = match.groupValues[1]
                            """URI="${wrapUrl(inner)}""""
                        }
                    }
                    trimmed.startsWith("#") -> rawLine
                    else -> wrapUrl(trimmed)
                }
            }
        }

        fun resolveUrl(baseUri: URI?, fallbackBase: String, ref: String): String {
            if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) {
                return ref
            }
            if (baseUri != null) {
                val resolved = runCatching { baseUri.resolve(ref).toString() }.getOrNull()
                if (!resolved.isNullOrBlank()) return resolved
            }
            return if (fallbackBase.endsWith("/")) fallbackBase + ref else fallbackBase.substringBeforeLast('/') + "/" + ref
        }

        fun decodeQueryValue(value: String): String =
            runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)

        private fun defaultProxyClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }
}
