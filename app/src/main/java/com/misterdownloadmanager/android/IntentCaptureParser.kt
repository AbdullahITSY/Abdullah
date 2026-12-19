package com.misterdownloadmanager.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.StreamKind
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Result of parsing an incoming Android Intent (e.g., FaselHD `com.flech.mathquiz`, browsers,
 * or manual links) into a structured capture request for VDM.
 */
data class ParsedCaptureRequest(
    val url: String,
    val rawTitle: String?,
    val sanitizedBaseTitle: String,
    val resolvedFileName: String,
    val streamKind: StreamKind,
    val defaultContainer: ContainerFormat,
    val headers: Map<String, String>,
    val secureUri: Boolean,
    val mimeType: String?,
    val shouldShowCaptureDialog: Boolean,
    val isBrowserPageOnly: Boolean,
    val sourceApp: String? = null,
    val hasExplicitDownloadExtras: Boolean = false,
    val structuredPayload: com.misterdownloadmanager.android.engine.SnaptubeMediaContract.ParsedContractPayload? = null,
    val payloadError: String? = null,
    val expectedSizeBytes: Long = -1L,
)

object IntentCaptureParser {
    private val ILLEGAL_FILENAME_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val MULTIPLE_SPACES = Regex("""\s{2,}""")
    private val FIRST_URL_REGEX = Regex("""(https?://[^\s<>"']+|magnet:\?[^\s<>"']+)""", RegexOption.IGNORE_CASE)
    private val MEDIA_EXTENSIONS = setOf(
        "m3u8", "mpd", "mp4", "mkv", "webm", "ts", "m4s", "avi", "mov", "flv",
        "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav",
        "zip", "rar", "7z", "tar", "gz", "apk", "pdf", "iso", "bin", "exe", "torrent"
    )
    private val HLS_INDICATORS = listOf(".m3u8", "application/x-mpegurl", "application/vnd.apple.mpegurl")

    private val SOCIAL_HOSTS = setOf(
        "youtube.com", "youtu.be", "youtube-nocookie.com",
        "vimeo.com", "dailymotion.com", "twitch.tv",
        "tiktok.com", "instagram.com", "instagr.am", "threads.net",
        "x.com", "twitter.com", "facebook.com", "fb.watch", "fb.com",
        "soundcloud.com", "reddit.com", "redd.it", "bilibili.com", "pinterest.com",
    )

    fun parseFromIntent(
        intent: Intent?,
        preferredContainer: ContainerFormat = ContainerFormat.MP4,
    ): ParsedCaptureRequest? {
        if (intent == null) return null
        val action = intent.action ?: return null
        val mimeType = intent.type
        val extras = intent.extras

        val rawTextExtra = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        val extraJson = intent.getStringExtra("com.misterdownloadmanager.extra.MEDIA_JSON")?.trim()
            ?: intent.getStringExtra("media_json")?.trim()

        val jsonCandidate = extraJson?.takeIf { it.isNotBlank() }
            ?: rawTextExtra?.takeIf { com.misterdownloadmanager.android.engine.SnaptubeMediaContract.looksLikeJson(it) }
        if (jsonCandidate != null) {
            return parseStructuredJsonText(jsonCandidate, mimeType, preferredContainer, extras)
        }

        val rawExtracted = when (action) {
            Intent.ACTION_VIEW -> intent.dataString?.trim()
            Intent.ACTION_SEND -> {
                if (!rawTextExtra.isNullOrBlank()) {
                    FIRST_URL_REGEX.find(rawTextExtra)?.value ?: rawTextExtra
                } else {
                    intent.dataString?.trim()
                }
            }
            else -> null
        }?.takeIf { it.isNotBlank() } ?: return null

        val url = cleanSharedUrl(rawExtracted)
        val hasExplicitExtras = hasDownloadExtras(extras)
        val headers = extractHeadersFromBundle(extras)
        val extraFilename = extras?.getString("com.android.extra.filename")?.takeIf { it.isNotBlank() }
        val extraTitle = extras?.getString("title")?.takeIf { it.isNotBlank() }
        val androidTitle = extras?.getString(Intent.EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: extras?.getString(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }
        val secureUri = extras?.getBoolean("secure_uri", false) ?: false

        return parseFields(
            url = url,
            mimeType = mimeType,
            extraAndroidFilename = extraFilename,
            extraTitle = extraTitle,
            extraIntentTitleOrSubject = androidTitle,
            headers = headers,
            secureUri = secureUri,
            hasExplicitDownloadExtras = hasExplicitExtras,
            preferredContainer = preferredContainer,
            isSendAction = action == Intent.ACTION_SEND,
        )
    }

    fun parseStructuredJsonText(
        jsonText: String,
        mimeType: String? = "application/json",
        preferredContainer: ContainerFormat = ContainerFormat.MP4,
        extras: Bundle? = null,
    ): ParsedCaptureRequest {
        return when (val res = com.misterdownloadmanager.android.engine.SnaptubeMediaContract.parse(jsonText)) {
            is com.misterdownloadmanager.android.engine.SnaptubeMediaContract.ParseResult.Success -> {
                val payload = res.payload
                val first = payload.items.first()
                val primaryUrl = first.primaryUrl()
                val displayTitle = if (payload.isPlaylist) {
                    payload.playlistTitle ?: first.title
                } else {
                    first.title
                }
                val container = if (first.processing.outputContainer.equals("mkv", ignoreCase = true)) {
                    ContainerFormat.MKV
                } else {
                    preferredContainer
                }
                val baseParsed = parseFields(
                    url = primaryUrl,
                    mimeType = first.videoTrack?.mimeType ?: first.audioTracks.firstOrNull()?.mimeType ?: mimeType,
                    extraAndroidFilename = displayTitle,
                    headers = first.primaryHeaders(),
                    hasExplicitDownloadExtras = true,
                    preferredContainer = container,
                    isSendAction = true,
                )
                baseParsed.copy(
                    sourceApp = payload.sourceApp ?: extras?.getString("source_app"),
                    structuredPayload = payload,
                    payloadError = null,
                )
            }
            is com.misterdownloadmanager.android.engine.SnaptubeMediaContract.ParseResult.Invalid -> {
                ParsedCaptureRequest(
                    url = "",
                    rawTitle = null,
                    sanitizedBaseTitle = "invalid_payload",
                    resolvedFileName = "invalid_payload",
                    streamKind = StreamKind.DIRECT,
                    defaultContainer = preferredContainer,
                    headers = emptyMap(),
                    secureUri = false,
                    mimeType = mimeType,
                    shouldShowCaptureDialog = false,
                    isBrowserPageOnly = false,
                    payloadError = res.reason,
                )
            }
            com.misterdownloadmanager.android.engine.SnaptubeMediaContract.ParseResult.NotJson -> {
                ParsedCaptureRequest(
                    url = "",
                    rawTitle = null,
                    sanitizedBaseTitle = "invalid_payload",
                    resolvedFileName = "invalid_payload",
                    streamKind = StreamKind.DIRECT,
                    defaultContainer = preferredContainer,
                    headers = emptyMap(),
                    secureUri = false,
                    mimeType = mimeType,
                    shouldShowCaptureDialog = false,
                    isBrowserPageOnly = false,
                    payloadError = "Payload is not valid JSON.",
                )
            }
        }
    }

    fun cleanSharedUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('.', ',', ';', '!', ')', ']', '"', '\'')
        val unwrapped = unwrapRedirectWrapper(trimmed)
        return unwrapped.trim()
    }

    private fun unwrapRedirectWrapper(url: String): String {
        val parsed = runCatching { URI(url) }.getOrNull() ?: return url
        val host = parsed.host?.lowercase(Locale.US)?.removePrefix("www.") ?: return url
        val query = parsed.rawQuery ?: return url
        val targetParam = when {
            host == "l.facebook.com" || host == "lm.facebook.com" -> "u"
            host.endsWith("google.com") && parsed.path == "/url" -> "q"
            else -> null
        } ?: return url

        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val k = pair.substring(0, idx)
            if (k == targetParam) {
                val decoded = runCatching {
                    URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                }.getOrNull()
                if (!decoded.isNullOrBlank() && (decoded.startsWith("http://") || decoded.startsWith("https://"))) {
                    return decoded
                }
            }
        }
        return url
    }

    /**
     * Pure JVM-testable parser implementing exact FaselHD extras priority, Unicode/Arabic filename
     * preservation, and CDN `.m3u8` naming lock.
     */
    fun parseFields(
        url: String,
        mimeType: String? = null,
        extraAndroidFilename: String? = null,
        extraTitle: String? = null,
        extraIntentTitleOrSubject: String? = null,
        headers: Map<String, String> = emptyMap(),
        secureUri: Boolean = false,
        hasExplicitDownloadExtras: Boolean = false,
        preferredContainer: ContainerFormat = ContainerFormat.MP4,
        isSendAction: Boolean = false,
    ): ParsedCaptureRequest {
        val normalizedUrl = cleanSharedUrl(url)
        val streamKind = detectStreamKind(normalizedUrl, mimeType)

        // Exact Priority Order:
        // 1. com.android.extra.filename
        // 2. title
        // 3. android.intent.extra.TITLE / android.intent.extra.SUBJECT
        // 4. URL path fallback ONLY if all of the above are null or blank
        val prioritizedTitle = extraAndroidFilename?.takeIf { it.isNotBlank() }
            ?: extraTitle?.takeIf { it.isNotBlank() }
            ?: extraIntentTitleOrSubject?.takeIf { it.isNotBlank() }

        val fallbackFromUrl = if (prioritizedTitle == null) extractFileNameFromUrl(normalizedUrl) else null
        val rawTitle = prioritizedTitle ?: fallbackFromUrl ?: "download_${System.currentTimeMillis()}"

        val sanitizedTitle = sanitizeFileName(rawTitle).ifBlank { "video_download" }
        val baseTitle = stripKnownExtension(sanitizedTitle, streamKind)
        val finalName = buildFinalFileName(
            baseOrRawTitle = baseTitle,
            url = normalizedUrl,
            streamKind = streamKind,
            container = preferredContainer,
            hasExplicitTitle = prioritizedTitle != null,
            mimeType = mimeType,
            contentDisposition = null,
        )

        val lowerUrl = normalizedUrl.lowercase(Locale.US)
        val isDownloadIntent = isSendAction ||
            hasExplicitDownloadExtras ||
            streamKind != StreamKind.DIRECT ||
            hasDownloadableExtension(lowerUrl) ||
            (mimeType != null && mimeType != "text/html")

        val isBrowserPageOnly = !isDownloadIntent && (lowerUrl.startsWith("http://") || lowerUrl.startsWith("https://"))

        return ParsedCaptureRequest(
            url = normalizedUrl,
            rawTitle = prioritizedTitle,
            sanitizedBaseTitle = baseTitle,
            resolvedFileName = finalName,
            streamKind = streamKind,
            defaultContainer = preferredContainer,
            headers = headers,
            secureUri = secureUri,
            mimeType = mimeType,
            shouldShowCaptureDialog = !isBrowserPageOnly,
            isBrowserPageOnly = isBrowserPageOnly,
            hasExplicitDownloadExtras = hasExplicitDownloadExtras,
        )
    }

    val MIME_EXTENSION_MAP = mapOf(
        "application/vnd.android.package-archive" to "apk",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/x-zip" to "zip",
        "application/pdf" to "pdf",
        "application/x-rar-compressed" to "rar",
        "application/vnd.rar" to "rar",
        "application/x-rar" to "rar",
        "application/x-7z-compressed" to "7z",
        "application/x-tar" to "tar",
        "application/gzip" to "gz",
        "application/x-gzip" to "gz",
        "application/x-bzip2" to "bz2",
        "application/x-xz" to "xz",
        "application/x-bittorrent" to "torrent",
        "application/x-msdos-program" to "exe",
        "application/x-msdownload" to "exe",
        "application/vnd.microsoft.portable-executable" to "exe",
        "application/x-iso9660-image" to "iso",
        "audio/mpeg" to "mp3",
        "audio/mp3" to "mp3",
        "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/aac" to "aac",
        "audio/flac" to "flac",
        "audio/ogg" to "ogg",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "video/mp4" to "mp4",
        "video/x-m4v" to "m4v",
        "video/x-matroska" to "mkv",
        "video/webm" to "webm",
        "video/mp2t" to "ts",
        "video/quicktime" to "mov",
        "video/x-msvideo" to "avi",
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "image/gif" to "gif",
        "image/svg+xml" to "svg",
        "text/plain" to "txt",
        "application/json" to "json",
        "application/xml" to "xml",
        "text/html" to "html",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    )

    fun sanitizeFileName(input: String): String {
        val cleaned = input
            .replace(ILLEGAL_FILENAME_CHARS, "_")
            .replace(MULTIPLE_SPACES, " ")
            .trim()
            .trim('.')
        return cleaned.take(180)
    }

    fun stripKnownExtension(name: String, streamKind: StreamKind): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot >= name.length - 1) return name
        val ext = name.substring(dot + 1).lowercase(Locale.US)
        return when {
            streamKind == StreamKind.HLS_M3U8 && ext in setOf("m3u8", "ts") -> name.substring(0, dot)
            streamKind == StreamKind.YTDLP && ext in setOf("m3u8") -> name.substring(0, dot)
            else -> name
        }
    }

    private fun isValidExtensionToken(ext: String): Boolean =
        ext in MEDIA_EXTENSIONS || (ext.length in 2..5 && ext.any { it.isLetter() })

    fun resolveSmartFileName(
        url: String,
        contentDisposition: String? = null,
        mimeType: String? = null,
        candidateTitle: String? = null,
        streamKind: StreamKind = StreamKind.DIRECT,
        container: ContainerFormat = ContainerFormat.MP4,
        magicBytes: ByteArray = ByteArray(0),
    ): String {
        if (streamKind == StreamKind.HLS_M3U8) {
            val base = candidateTitle ?: extractFileNameFromUrl(url) ?: "video_download"
            val clean = stripKnownExtension(sanitizeFileName(base), streamKind).ifBlank { "video_download" }
            return "$clean.${container.extension}"
        }

        val sniffedExt = if (magicBytes.isNotEmpty()) {
            com.misterdownloadmanager.android.engine.HttpHeaderClient.sniffExtensionFromMagicBytes(
                bytes = magicBytes,
                urlHint = candidateTitle ?: extractFileNameFromUrl(url) ?: url,
                contentType = mimeType,
            )
        } else {
            null
        }

        // Priority 1: Content-Disposition
        val cdName = extractFileNameFromContentDisposition(contentDisposition)
        if (!cdName.isNullOrBlank()) {
            val sanitized = sanitizeFileName(cdName)
            val ext = sanitized.substringAfterLast('.', "").lowercase(Locale.US)
            if (isValidExtensionToken(ext)) {
                return if (sniffedExt == "apk" && ext != "apk") {
                    "${sanitized.substringBeforeLast('.')}.apk"
                } else {
                    sanitized
                }
            }
        }

        // Priority 2: MIME mapping (ignoring generic text/plain when magic/URL specifies a binary/media extension)
        val urlFileName = extractFileNameFromUrl(url)
        val urlExt = extractExtensionFromUrl(url)
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        val rawMimeExt = MIME_EXTENSION_MAP[cleanMime]
            ?: when {
                cleanMime.startsWith("audio/") -> "mp3"
                cleanMime.startsWith("video/") -> "mp4"
                cleanMime.startsWith("image/") -> "jpg"
                cleanMime.startsWith("text/") && cleanMime != "text/html" -> "txt"
                else -> null
            }
        val mimeExt = if (rawMimeExt == "txt" && (sniffedExt != null || (urlExt != null && urlExt in MEDIA_EXTENSIONS))) {
            null
        } else {
            rawMimeExt
        }

        val effectiveTitle = candidateTitle?.takeIf { it.isNotBlank() }
            ?: cdName
            ?: urlFileName
            ?: "download_${System.currentTimeMillis()}"

        val cleanTitle = sanitizeFileName(effectiveTitle).ifBlank { "download" }
        val existingExt = cleanTitle.substringAfterLast('.', "").lowercase(Locale.US)
        val hasValidExistingExt = existingExt != cleanTitle.lowercase(Locale.US) &&
            isValidExtensionToken(existingExt)

        if (hasValidExistingExt) {
            if (sniffedExt != null && existingExt in setOf("txt", "bin", "dat", "download") && sniffedExt != existingExt) {
                return "${cleanTitle.substringBeforeLast('.')}.$sniffedExt"
            }
            return cleanTitle
        }

        // Strict order: APK magic safety -> MIME type -> Magic bytes -> URL path
        val bestExt = when {
            sniffedExt == "apk" -> "apk"
            mimeExt != null && mimeExt != "txt" -> mimeExt
            sniffedExt != null -> sniffedExt
            urlExt != null && isValidExtensionToken(urlExt) -> urlExt
            mimeExt != null -> mimeExt
            else -> null
        }

        return if (bestExt != null) {
            "$cleanTitle.$bestExt"
        } else {
            if (cleanMime == "application/octet-stream" || cleanMime == "binary/octet-stream") {
                "$cleanTitle.bin"
            } else {
                cleanTitle
            }
        }
    }

    fun buildFinalFileName(
        baseOrRawTitle: String,
        url: String,
        streamKind: StreamKind,
        container: ContainerFormat,
        hasExplicitTitle: Boolean = true,
        mimeType: String? = null,
        contentDisposition: String? = null,
        magicBytes: ByteArray = ByteArray(0),
    ): String {
        val cleanBase = stripKnownExtension(sanitizeFileName(baseOrRawTitle), streamKind)
            .ifBlank { "download" }

        if (streamKind == StreamKind.HLS_M3U8) {
            return "$cleanBase.${container.extension}"
        }

        val sniffedExt = if (magicBytes.isNotEmpty()) {
            com.misterdownloadmanager.android.engine.HttpHeaderClient.sniffExtensionFromMagicBytes(
                bytes = magicBytes,
                urlHint = baseOrRawTitle.ifBlank { url },
                contentType = mimeType,
            )
        } else {
            null
        }

        val cdName = extractFileNameFromContentDisposition(contentDisposition)
        val cdExt = cdName?.substringAfterLast('.', "")?.lowercase(Locale.US)
            ?.takeIf { isValidExtensionToken(it) }

        val urlExt = extractExtensionFromUrl(url)?.takeIf { isValidExtensionToken(it) }

        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        val rawMimeExt = MIME_EXTENSION_MAP[cleanMime] ?: when {
            cleanMime.startsWith("audio/") -> "mp3"
            cleanMime.startsWith("video/") -> "mp4"
            cleanMime.startsWith("image/") -> "jpg"
            else -> null
        }
        val mimeExt = if (rawMimeExt == "txt" && (sniffedExt != null || (urlExt != null && urlExt in MEDIA_EXTENSIONS))) {
            null
        } else {
            rawMimeExt
        }

        val baseExt = cleanBase.substringAfterLast('.', "").lowercase(Locale.US)
        if (baseExt != cleanBase.lowercase(Locale.US) && isValidExtensionToken(baseExt)) {
            if (sniffedExt != null && baseExt in setOf("txt", "bin", "dat", "download") && sniffedExt != baseExt) {
                return "${cleanBase.substringBeforeLast('.')}.$sniffedExt"
            }
            return cleanBase
        }

        // Strict priority: Content-Disposition -> MIME type -> Magic bytes -> URL path
        val effectiveExt = cdExt ?: mimeExt ?: sniffedExt ?: urlExt

        return when {
            sniffedExt == "apk" -> "$cleanBase.apk"
            effectiveExt != null && effectiveExt != "m3u8" -> "$cleanBase.$effectiveExt"
            urlExt == "m3u8" -> "$cleanBase.${container.extension}"
            cleanBase.contains('.') && isValidExtensionToken(cleanBase.substringAfterLast('.', "").lowercase(Locale.US)) -> cleanBase
            cleanMime.startsWith("video/") -> "$cleanBase.mp4"
            cleanMime == "application/octet-stream" -> "$cleanBase.bin"
            else -> cleanBase
        }
    }

    fun detectStreamKind(url: String, mimeType: String?): StreamKind {
        val lowerUrl = url.lowercase(Locale.US)
        val lowerMime = mimeType?.lowercase(Locale.US).orEmpty()
        return when {
            lowerUrl.startsWith("magnet:") || lowerMime == "application/x-bittorrent" || lowerUrl.endsWith(".torrent") ->
                StreamKind.TORRENT_MAGNET
            HLS_INDICATORS.any { lowerUrl.contains(it) || lowerMime.contains(it) } ||
                lowerUrl.contains("playlist.m3u8") ||
                lowerUrl.substringBefore('?').endsWith(".m3u8") ->
                StreamKind.HLS_M3U8
            isSocialOrStreamingPage(lowerUrl) ->
                StreamKind.YTDLP
            else -> StreamKind.DIRECT
        }
    }

    fun isSocialOrStreamingPage(url: String): Boolean {
        val lowerUrl = url.lowercase(Locale.US)
        if (hasDownloadableExtension(lowerUrl)) return false
        val host = runCatching { URI(lowerUrl).host?.lowercase(Locale.US) }.getOrNull()
        if (!host.isNullOrBlank()) {
            return SOCIAL_HOSTS.any { h -> host == h || host.endsWith(".$h") }
        }
        return SOCIAL_HOSTS.any { lowerUrl.contains(it) }
    }

    private fun hasDownloadableExtension(lowerUrl: String): Boolean {
        val ext = extractExtensionFromUrl(lowerUrl) ?: return false
        return ext in MEDIA_EXTENSIONS
    }

    fun extractExtensionFromUrl(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#')
        val lastSegment = path.substringAfterLast('/', "")
        val dot = lastSegment.lastIndexOf('.')
        if (dot <= 0 || dot >= lastSegment.length - 1) return null
        val ext = lastSegment.substring(dot + 1).lowercase(Locale.US)
        return ext.takeIf { it.length in 2..6 && it.all { ch -> ch.isLetterOrDigit() } }
    }

    fun extractFileNameFromUrl(url: String): String? {
        if (url.startsWith("magnet:", ignoreCase = true)) {
            val dn = Regex("""[?&]dn=([^&]+)""").find(url)?.groupValues?.getOrNull(1)
            if (!dn.isNullOrBlank()) {
                return runCatching { URLDecoder.decode(dn, StandardCharsets.UTF_8.name()) }.getOrDefault(dn)
            }
            return "magnet_download"
        }
        val path = runCatching { Uri.parse(url).lastPathSegment }.getOrNull()
            ?: url.substringBefore('?').substringBefore('#').substringAfterLast('/', "")
        val decoded = runCatching { URLDecoder.decode(path, StandardCharsets.UTF_8.name()) }.getOrDefault(path)
        return decoded.takeIf { it.isNotBlank() && it != "/" }
    }

    fun extractHeadersFromBundle(extras: Bundle?): Map<String, String> {
        if (extras == null) return emptyMap()
        val result = linkedMapOf<String, String>()

        val bundleCandidates = listOfNotNull(
            @Suppress("DEPRECATION")
            extras.getBundle("android.media.intent.extra.HTTP_HEADERS"),
            @Suppress("DEPRECATION")
            extras.getBundle("headers"),
        )
        bundleCandidates.forEach { headerBundle ->
            for (key in headerBundle.keySet()) {
                @Suppress("DEPRECATION")
                val value = headerBundle.get(key)?.toString()?.trim()
                if (!key.isNullOrBlank() && !value.isNullOrBlank()) {
                    result[key.trim()] = value
                }
            }
        }

        listOf("User-Agent", "user-agent", "Referer", "referer", "Cookie", "cookie", "Origin", "origin").forEach { key ->
            val v = extras.getString(key)?.trim()
            if (!v.isNullOrBlank() && result.keys.none { it.equals(key, ignoreCase = true) }) {
                result[key] = v
            }
        }
        return result
    }

    private fun hasDownloadExtras(extras: Bundle?): Boolean {
        if (extras == null) return false
        return extras.containsKey("com.android.extra.filename") ||
            extras.containsKey("title") ||
            extras.containsKey("android.media.intent.extra.HTTP_HEADERS") ||
            extras.containsKey("headers") ||
            extras.containsKey("secure_uri")
    }

    data class UrlProbeOutcome(
        val finalUrl: String,
        val contentType: String?,
        val contentDisposition: String?,
        val contentLength: Long = -1L,
        val magicBytes: ByteArray = ByteArray(0),
    )

    fun extractFileNameFromContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val utf8Match = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;\r\n]+)""").find(header)
        if (utf8Match != null) {
            val raw = utf8Match.groupValues[1].trim().trim('"', '\'')
            val decoded = runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
            if (decoded.isNotBlank()) return decoded
        }
        val quotedMatch = Regex("""filename\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(header)
            ?: Regex("""filename\s*=\s*([^;\r\n]+)""", RegexOption.IGNORE_CASE).find(header)
        val raw = quotedMatch?.groupValues?.getOrNull(1)?.trim()?.trim('"', '\'')
        return raw?.takeIf { it.isNotBlank() }
    }

    fun isDownloadableProbeResponse(
        contentType: String?,
        contentDisposition: String?,
        finalUrl: String,
    ): Boolean {
        val lowerCt = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        val lowerCd = contentDisposition?.lowercase(Locale.US).orEmpty()
        if (lowerCd.contains("attachment") || lowerCd.contains("filename=")) {
            return true
        }
        val lowerFinal = finalUrl.lowercase(Locale.US)
        if (hasDownloadableExtension(lowerFinal) || detectStreamKind(finalUrl, lowerCt.ifBlank { null }) != StreamKind.DIRECT) {
            return true
        }
        if (lowerCt.isBlank() || lowerCt == "text/html" || lowerCt == "application/xhtml+xml" || lowerCt == "text/plain") {
            return false
        }
        return lowerCt.startsWith("video/") ||
            lowerCt.startsWith("audio/") ||
            lowerCt == "application/octet-stream" ||
            lowerCt == "binary/octet-stream" ||
            lowerCt == "application/x-mpegurl" ||
            lowerCt == "application/vnd.apple.mpegurl" ||
            lowerCt == "application/dash+xml" ||
            lowerCt == "application/zip" ||
            lowerCt == "application/x-rar-compressed" ||
            lowerCt == "application/x-7z-compressed" ||
            lowerCt == "application/pdf" ||
            lowerCt == "application/vnd.android.package-archive" ||
            lowerCt == "application/x-bittorrent"
    }

    fun buildCaptureFromProbe(
        originalCapture: ParsedCaptureRequest,
        probe: UrlProbeOutcome,
        preferredContainer: ContainerFormat,
    ): ParsedCaptureRequest {
        val cleanMime = probe.contentType?.substringBefore(';')?.trim()?.ifBlank { null }
        val cdName = extractFileNameFromContentDisposition(probe.contentDisposition)
        return parseFields(
            url = probe.finalUrl,
            mimeType = cleanMime,
            extraAndroidFilename = cdName,
            extraTitle = originalCapture.rawTitle,
            headers = originalCapture.headers,
            secureUri = originalCapture.secureUri,
            hasExplicitDownloadExtras = true,
            preferredContainer = preferredContainer,
        ).copy(
            sourceApp = originalCapture.sourceApp,
            expectedSizeBytes = probe.contentLength,
        )
    }
}
