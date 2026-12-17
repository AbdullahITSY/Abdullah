package com.misterdownloadmanager.android.engine

import java.net.URI
import java.util.Locale

data class ExtractedHtmlMedia(
    val url: String,
    val isHls: Boolean,
)

object HtmlMediaLinkExtractor {
    private val HTML_IGNORE_EXTS = setOf("html", "htm", "xhtml", "shtml", "mhtml", "txt", "xml", "json", "csv")

    private val META_OG_VIDEO = listOf(
        Regex(
            """<meta[^>]+(?:property|name)\s*=\s*["'](?:og:video(?::secure_url|:url)?|twitter:player:stream)["'][^>]*content\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """<meta[^>]+content\s*=\s*["']([^"']+)["'][^>]*(?:property|name)\s*=\s*["'](?:og:video(?::secure_url|:url)?|twitter:player:stream)["']""",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val TAG_SRC_REGEX = Regex(
        """<(?:video|source)\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )

    private val INLINE_MEDIA_REGEX = Regex(
        """((?:https?:\\?/\\?/|/)[^"'\s<>\\)]+\.(?:m3u8|mp4|webm|mov|m4v|mpd)(?:\?[^"'\s<>)]*)?)""",
        RegexOption.IGNORE_CASE,
    )

    fun isHtmlContentType(contentType: String?): Boolean {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        return base == "text/html" || base == "application/xhtml+xml"
    }

    fun shouldRejectHtmlPayload(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isBlank()) return true
        return ext !in HTML_IGNORE_EXTS
    }

    fun extractDirectMedia(html: String, baseUrl: String): ExtractedHtmlMedia? {
        if (html.isBlank()) return null
        val candidates = linkedSetOf<String>()

        fun addCandidate(raw: String?) {
            val cleaned = raw
                ?.trim()
                ?.replace("\\/", "/")
                ?.replace("\\u002F", "/", ignoreCase = true)
                ?.replace("&amp;", "&")
                ?.takeIf { it.isNotBlank() }
                ?: return
            val lower = cleaned.lowercase(Locale.US)
            if (lower.startsWith("blob:") || lower.startsWith("data:") || lower.startsWith("javascript:")) return
            val resolved = resolveUrl(baseUrl, cleaned) ?: return
            if (!resolved.equals(baseUrl, ignoreCase = true)) {
                candidates += resolved
            }
        }

        META_OG_VIDEO.forEach { rx ->
            rx.findAll(html).forEach { m -> addCandidate(m.groupValues.getOrNull(1)) }
        }
        TAG_SRC_REGEX.findAll(html).forEach { m ->
            addCandidate(m.groupValues.getOrNull(1))
        }
        INLINE_MEDIA_REGEX.findAll(html).forEach { m ->
            addCandidate(m.groupValues.getOrNull(1))
        }

        val filtered = candidates.filter { url ->
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
            !path.endsWith(".html") && !path.endsWith(".htm") && !path.endsWith(".js") && !path.endsWith(".css")
        }
        val best = filtered.firstOrNull { isHlsUrl(it) }
            ?: filtered.firstOrNull { isDirectVideoExt(it) }
            ?: filtered.firstOrNull()
            ?: return null

        return ExtractedHtmlMedia(
            url = best,
            isHls = isHlsUrl(best),
        )
    }

    private fun resolveUrl(baseUrl: String, candidate: String): String? {
        if (candidate.startsWith("http://", ignoreCase = true) || candidate.startsWith("https://", ignoreCase = true)) {
            return candidate
        }
        return runCatching {
            val resolved = URI(baseUrl).resolve(candidate).toString()
            resolved.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        }.getOrNull()
    }

    private fun isHlsUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return path.endsWith(".m3u8") || url.lowercase(Locale.US).contains(".m3u8")
    }

    private fun isDirectVideoExt(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mov") || path.endsWith(".m4v")
    }
}
