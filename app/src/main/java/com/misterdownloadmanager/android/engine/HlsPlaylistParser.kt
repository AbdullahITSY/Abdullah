package com.misterdownloadmanager.android.engine

import java.net.URI

data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val resolution: String?,
)

data class HlsMediaSegment(
    val index: Int,
    val url: String,
    val durationSec: Double,
    val byteRangeOffset: Long = -1L,
    val byteRangeLength: Long = -1L,
    val keyUrl: String? = null,
    val keyMethod: String? = null,
    val keyIvHex: String? = null,
    val initSegmentUrl: String? = null,
)

sealed interface ParsedHlsPlaylist {
    data class Master(val variants: List<HlsVariant>) : ParsedHlsPlaylist
    data class Media(val segments: List<HlsMediaSegment>, val targetDuration: Double) : ParsedHlsPlaylist
}

object HlsPlaylistParser {
    private val ATTR_REGEX = Regex("""([A-Z0-9-]+)=("([^"]*)"|[^,]*)""")

    fun parse(playlistUrl: String, content: String): ParsedHlsPlaylist {
        val baseUri = runCatching { URI(playlistUrl) }.getOrNull()
        val lines = content.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

        if (lines.any { it.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) }) {
            val variants = mutableListOf<HlsVariant>()
            var pendingBandwidth = 0L
            var pendingResolution: String? = null
            var expectingUrl = false

            for (line in lines) {
                if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    pendingBandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                    pendingResolution = attrs["RESOLUTION"]
                    expectingUrl = true
                } else if (expectingUrl && !line.startsWith("#")) {
                    val resolved = resolveUrl(baseUri, line)
                    variants += HlsVariant(resolved, pendingBandwidth, pendingResolution)
                    expectingUrl = false
                }
            }
            return ParsedHlsPlaylist.Master(variants.sortedByDescending { it.bandwidth })
        }

        val segments = mutableListOf<HlsMediaSegment>()
        var currentDuration = 0.0
        var targetDuration = 10.0
        var currentKeyMethod: String? = null
        var currentKeyUrl: String? = null
        var currentKeyIv: String? = null
        var currentInitUrl: String? = null
        var pendingRangeOffset = -1L
        var pendingRangeLength = -1L
        var lastRangeEnd = 0L
        var mediaSequence = 0

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                    mediaSequence = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-TARGETDURATION:", ignoreCase = true) -> {
                    targetDuration = line.substringAfter(':').trim().toDoubleOrNull() ?: 10.0
                }
                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    currentKeyMethod = attrs["METHOD"]?.uppercase()
                    val uri = attrs["URI"]
                    currentKeyUrl = if (!uri.isNullOrBlank() && currentKeyMethod != "NONE") {
                        resolveUrl(baseUri, uri)
                    } else null
                    currentKeyIv = attrs["IV"]
                }
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val uri = attrs["URI"]
                    if (!uri.isNullOrBlank()) {
                        currentInitUrl = resolveUrl(baseUri, uri)
                    }
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    currentDuration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                }
                line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> {
                    val spec = line.substringAfter(':').trim()
                    val len = spec.substringBefore('@').toLongOrNull() ?: -1L
                    val offset = if (spec.contains('@')) {
                        spec.substringAfter('@').toLongOrNull() ?: lastRangeEnd
                    } else {
                        lastRangeEnd
                    }
                    pendingRangeLength = len
                    pendingRangeOffset = offset
                    if (len > 0 && offset >= 0) {
                        lastRangeEnd = offset + len
                    }
                }
                !line.startsWith("#") -> {
                    val index = segments.size
                    val resolved = resolveUrl(baseUri, line)
                    val defaultIv = currentKeyIv ?: String.format("0x%032x", mediaSequence + index)
                    segments += HlsMediaSegment(
                        index = index,
                        url = resolved,
                        durationSec = currentDuration,
                        byteRangeOffset = pendingRangeOffset,
                        byteRangeLength = pendingRangeLength,
                        keyUrl = currentKeyUrl,
                        keyMethod = currentKeyMethod,
                        keyIvHex = if (currentKeyUrl != null) defaultIv else null,
                        initSegmentUrl = currentInitUrl,
                    )
                    currentDuration = 0.0
                    pendingRangeOffset = -1L
                    pendingRangeLength = -1L
                }
            }
        }
        return ParsedHlsPlaylist.Media(segments, targetDuration)
    }

    fun parseAttributes(input: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        ATTR_REGEX.findAll(input).forEach { match ->
            val key = match.groupValues[1].uppercase()
            val quoted = match.groupValues[3]
            val raw = match.groupValues[2]
            map[key] = if (quoted.isNotEmpty() || raw.startsWith("\"")) quoted else raw.trim()
        }
        return map
    }

    fun resolveUrl(baseUri: URI?, raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        if (baseUri == null) return trimmed
        return runCatching { baseUri.resolve(trimmed).toString() }.getOrDefault(trimmed)
    }
}
