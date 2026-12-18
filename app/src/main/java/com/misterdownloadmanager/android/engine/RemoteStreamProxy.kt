package com.misterdownloadmanager.android.engine

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Cast-ANY-video HTTP & HLS reverse proxy with a 32 MB LRU segment cache.
 *
 * Forwards original request headers (`Referer`, `User-Agent`, `Origin`, `Cookie`,
 * `Authorization`, `Range`) and rewrites `.m3u8` segment & AES-128 key URLs so they
 * route cleanly through the local VDM server on LAN/Hotspot.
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

    fun currentCacheBytes(): Long = synchronized(cacheLock) { cachedBytes }

    fun clearCache() {
        synchronized(cacheLock) {
            segmentCache.clear()
            cachedBytes = 0L
        }
    }

    /**
     * Fetches a remote resource (direct media, `.m3u8` playlist, `.ts`/`.m4s` segment, or AES key),
     * forwarding [upstreamHeaders] and caching small-to-medium segments inside the 32 MB LRU pool.
     */
    fun fetch(
        targetUrl: String,
        upstreamHeaders: Map<String, String> = emptyMap(),
        rangeHeader: String? = null,
        proxyRoutePrefix: String = "/api/proxy?url=",
        sessionToken: String? = null,
    ): ProxyResponse {
        val parsed = runCatching { URI(targetUrl) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase(Locale.US)
        require(scheme == "http" || scheme == "https") {
            "Unsupported proxy scheme: $scheme"
        }

        val isPlaylist = isHlsPlaylistUrl(targetUrl, null)
        val cacheKey = if (!isPlaylist) buildCacheKey(targetUrl, rangeHeader) else null
        if (cacheKey != null) {
            getCached(cacheKey)?.let { hit ->
                return ProxyResponse(
                    statusCode = 200,
                    contentType = hit.contentType,
                    body = hit.bytes,
                    acceptRanges = "bytes",
                    fromCache = true,
                )
            }
        }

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

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val ct = resp.header("Content-Type") ?: "application/octet-stream"
            val acceptRanges = resp.header("Accept-Ranges")
            val contentRange = resp.header("Content-Range")
            val bytes = readCappedBytes(resp.body?.byteStream(), MAX_SINGLE_OBJECT_BYTES)

            if (resp.isSuccessful && isHlsPlaylistUrl(targetUrl, ct)) {
                val rawText = String(bytes, Charsets.UTF_8)
                val rewritten = rewriteM3u8Playlist(
                    playlistText = rawText,
                    baseUrl = resp.request.url.toString(),
                    proxyRoutePrefix = proxyRoutePrefix,
                    sessionToken = sessionToken,
                )
                return ProxyResponse(
                    statusCode = resp.code,
                    contentType = "application/vnd.apple.mpegurl; charset=utf-8",
                    body = rewritten.toByteArray(Charsets.UTF_8),
                    acceptRanges = null,
                    contentRange = null,
                    fromCache = false,
                )
            }

            if (cacheKey != null && resp.code == 200 && bytes.size in 1..MAX_CACHEABLE_SEGMENT_BYTES) {
                putCached(cacheKey, CacheEntry(bytes, ct))
            }

            return ProxyResponse(
                statusCode = resp.code,
                contentType = ct,
                body = bytes,
                acceptRanges = acceptRanges,
                contentRange = contentRange,
                fromCache = false,
            )
        }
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

    private fun readCappedBytes(stream: java.io.InputStream?, maxBytes: Int): ByteArray {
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
        const val DEFAULT_CACHE_BYTES: Long = 32L * 1024L * 1024L // 32 MB Ring/LRU cache
        private const val MAX_CACHEABLE_SEGMENT_BYTES = 8 * 1024 * 1024
        private const val MAX_SINGLE_OBJECT_BYTES = 16 * 1024 * 1024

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

        /**
         * Rewrites every segment URI, sub-playlist URI, `#EXT-X-KEY` URI, and `#EXT-X-MAP` URI
         * inside an HLS `.m3u8` manifest so the laptop browser fetches everything through the
         * local VDM proxy (preserving phone headers & avoiding CORS errors).
         */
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
                val tokenSuffix = if (!sessionToken.isNullOrBlank()) "&token=${URLEncoder.encode(sessionToken, StandardCharsets.UTF_8.name())}" else ""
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
