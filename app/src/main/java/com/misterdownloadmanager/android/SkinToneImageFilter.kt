package com.misterdownloadmanager.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * On-device heuristic scanner used alongside SafeSearch & DOM filtering on search result pages
 * to suppress explicit/high skin-exposure thumbnails without false-positives on UI icons or logos.
 */
object SkinToneImageFilter {
    private const val MAX_CACHE_ENTRIES = 300
    private const val MAX_IMAGE_BYTES = 512 * 1024
    private val scanSemaphore = Semaphore(3)
    private val cacheLock = Any()
    private val verdictCache = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    internal fun getCachedVerdict(url: String): Boolean? = synchronized(cacheLock) { verdictCache[url] }

    internal fun putCachedVerdict(url: String, blocked: Boolean) {
        synchronized(cacheLock) { verdictCache[url] = blocked }
    }

    internal fun clearCache() {
        synchronized(cacheLock) { verdictCache.clear() }
    }

    internal fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private val SEARCH_CHROME_WHITELIST = setOf(
        "www.gstatic.com", "ssl.gstatic.com", "fonts.gstatic.com",
        "r.bing.com", "www.bing.com", "duckduckgo.com",
    )

    private val neutralPlaceholderPng: ByteArray by lazy {
        val bmp = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF1A1F28.toInt())
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        out.toByteArray()
    }

    private val quickImageClient by lazy {
        HttpHeaderClient.okHttp.newBuilder()
            .callTimeout(3, TimeUnit.SECONDS)
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Pure JVM-testable pixel heuristic:
     * Uses RGB + YCbCr Chai & Ngan chrominance bounds over full image and central region.
     * Skips small images (< 64x64) to avoid blocking icons, badges, or favicons.
     */
    fun shouldBlockArgbPixels(pixels: IntArray, width: Int, height: Int): Boolean {
        if (width < 64 || height < 64 || pixels.size < width * height) return false

        var skinCount = 0
        var centerTotal = 0
        var centerSkin = 0

        val cMinX = width / 5
        val cMaxX = (width * 4) / 5
        val cMinY = height / 5
        val cMaxY = (height * 4) / 5

        for (y in 0 until height) {
            val rowOffset = y * width
            val inCenterY = y in cMinY until cMaxY
            for (x in 0 until width) {
                val argb = pixels[rowOffset + x]
                val a = (argb ushr 24) and 0xFF
                if (a < 128) continue

                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF

                val inCenter = inCenterY && x in cMinX until cMaxX
                if (inCenter) centerTotal++

                if (isSkinPixel(r, g, b)) {
                    skinCount++
                    if (inCenter) centerSkin++
                }
            }
        }

        val totalPixels = width * height
        val totalRatio = skinCount.toDouble() / totalPixels.toDouble()
        val centerRatio = if (centerTotal > 0) centerSkin.toDouble() / centerTotal.toDouble() else 0.0

        return totalRatio >= 0.52 || (totalRatio >= 0.40 && centerRatio >= 0.56)
    }

    fun isSkinPixel(r: Int, g: Int, b: Int): Boolean {
        val maxRgb = maxOf(r, maxOf(g, b))
        val minRgb = minOf(r, minOf(g, b))
        if (r <= 95 || g <= 40 || b <= 20) return false
        if (maxRgb - minRgb <= 15) return false
        if (kotlin.math.abs(r - g) <= 15 || r <= g || r <= b) return false

        val cb = 128.0 - 0.168736 * r - 0.331264 * g + 0.5 * b
        val cr = 128.0 + 0.5 * r - 0.418688 * g - 0.081312 * b
        return cb in 77.0..127.0 && cr in 133.0..173.0
    }

    fun shouldInspectImageUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host in SEARCH_CHROME_WHITELIST) return false
        val path = uri.path?.lowercase(Locale.US).orEmpty()
        if (path.endsWith(".svg") || path.endsWith(".ico")) return false
        return true
    }

    /**
     * Fetches and checks a search thumbnail on Android; returns neutral PNG bytes if blocked,
     * or null to allow normal browser loading.
     */
    fun inspectAndMaybeBlock(url: String, headers: Map<String, String>): ByteArray? {
        if (!shouldInspectImageUrl(url)) return null
        getCachedVerdict(url)?.let { blocked ->
            return if (blocked) neutralPlaceholderPng else null
        }
        if (!scanSemaphore.tryAcquire()) return null
        return try {
            runCatching {
                val req = HttpHeaderClient.buildRequest(url, headers)
                quickImageClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val cType = resp.header("Content-Type")?.lowercase(Locale.US).orEmpty()
                    if (!cType.startsWith("image/") || cType.contains("svg")) return@runCatching null
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                    if (len > MAX_IMAGE_BYTES.toLong()) {
                        putCachedVerdict(url, false)
                        return@runCatching null
                    }

                    val bodyStream = resp.body?.byteStream() ?: return@runCatching null
                    val bytes = readBoundedBytes(bodyStream, MAX_IMAGE_BYTES) ?: run {
                        putCachedVerdict(url, false)
                        return@runCatching null
                    }
                    if (bytes.size < 1024) {
                        putCachedVerdict(url, false)
                        return@runCatching null
                    }

                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val w = bounds.outWidth
                    val h = bounds.outHeight
                    if (w < 64 || h < 64) {
                        putCachedVerdict(url, false)
                        return@runCatching null
                    }

                    var sample = 1
                    while ((w / sample) > 160 || (h / sample) > 160) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@runCatching null
                    try {
                        val bw = bmp.width
                        val bh = bmp.height
                        val px = IntArray(bw * bh)
                        bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
                        val blocked = shouldBlockArgbPixels(px, bw, bh)
                        putCachedVerdict(url, blocked)
                        if (blocked) neutralPlaceholderPng else null
                    } finally {
                        bmp.recycle()
                    }
                }
            }.getOrNull()
        } finally {
            scanSemaphore.release()
        }
    }
}
