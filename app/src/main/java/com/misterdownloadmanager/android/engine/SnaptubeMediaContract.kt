package com.misterdownloadmanager.android.engine

import com.misterdownloadmanager.android.IntentCaptureParser
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * Universal Media Download Contract (`schema_version = "1.0"`) for structured payloads
 * arriving from Snaptube 7.67.1 (VDM first, cleanly compatible with QDM second).
 *
 * Security & Validation rules:
 * - Unknown JSON keys are safely ignored (`opt*`).
 * - Only `http` and `https` schemes are allowed for media/audio/subtitle URLs.
 * - Malformed JSON or unsupported schema versions are rejected explicitly — never silently
 *   falling back to the first URL inside the text.
 * - Secrets in headers are never logged in error messages.
 */
object SnaptubeMediaContract {
    const val SUPPORTED_SCHEMA_VERSION = "1.0"
    const val DEFAULT_SUBTITLE_MODE = "external"

    enum class MediaJobKind {
        PROGRESSIVE_VIDEO,
        ADAPTIVE_VIDEO_AUDIO,
        AUDIO_ONLY,
        PLAYLIST,
    }

    enum class SubtitleMode {
        EXTERNAL,
        EMBEDDED;

        companion object {
            fun fromRaw(raw: String?): SubtitleMode = when (raw?.trim()?.lowercase(Locale.US)) {
                "embedded", "embed" -> EMBEDDED
                else -> EXTERNAL
            }
        }
    }

    data class StreamTrack(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val mimeType: String? = null,
        val container: String? = null,
        val codec: String? = null,
        val width: Int = 0,
        val height: Int = 0,
        val fps: Double = 0.0,
        val bitrateBps: Long = 0L,
        val durationMs: Long = 0L,
        val startTimeSec: Double = 0.0,
        val language: String? = null,
        val label: String? = null,
        val isDefault: Boolean = false,
        val sampleRate: Int = 0,
        val channels: Int = 0,
    )

    data class SubtitleTrack(
        val url: String,
        val language: String,
        val label: String? = null,
        val format: String = "srt",
        val headers: Map<String, String> = emptyMap(),
        val isDefault: Boolean = false,
    )

    data class ProcessingOptions(
        val outputContainer: String = "mp4",
        val subtitleMode: SubtitleMode = SubtitleMode.EXTERNAL,
        val keepOriginalStreamsOnFailure: Boolean = true,
        val preserveTsOnMp4Failure: Boolean = true,
        val exactAvSync: Boolean = true,
    )

    data class MediaItemPayload(
        val id: String? = null,
        val title: String,
        val index: Int = 1,
        val kind: MediaJobKind,
        val durationMs: Long = 0L,
        val headers: Map<String, String> = emptyMap(),
        val videoTrack: StreamTrack? = null,
        val audioTracks: List<StreamTrack> = emptyList(),
        val subtitles: List<SubtitleTrack> = emptyList(),
        val processing: ProcessingOptions = ProcessingOptions(),
        val sourceApp: String? = null,
        val rawItemJson: String = "{}",
    ) {
        fun formattedOrderedTitle(totalItems: Int): String {
            val clean = IntentCaptureParser.sanitizeFileName(title).ifBlank { "media_$index" }
            val padWidth = maxOf(3, totalItems.toString().length)
            return "${index.toString().padStart(padWidth, '0')} - $clean"
        }

        fun primaryUrl(): String =
            videoTrack?.url ?: audioTracks.firstOrNull()?.url ?: ""

        fun primaryHeaders(): Map<String, String> {
            val merged = linkedMapOf<String, String>()
            merged.putAll(headers)
            videoTrack?.headers?.let { merged.putAll(it) }
            if (videoTrack == null) {
                audioTracks.firstOrNull()?.headers?.let { merged.putAll(it) }
            }
            return merged
        }
    }

    data class ParsedContractPayload(
        val schemaVersion: String,
        val sourceApp: String?,
        val playlistTitle: String?,
        val isPlaylist: Boolean,
        val items: List<MediaItemPayload>,
        val processing: ProcessingOptions,
    )

    sealed class ParseResult {
        data class Success(val payload: ParsedContractPayload) : ParseResult()
        data class Invalid(val reason: String) : ParseResult()
        object NotJson : ParseResult()
    }

    /**
     * Returns true if [raw] looks like a JSON document (object or array), so callers know
     * NOT to apply naive first-URL regex fallback on malformed JSON text.
     */
    fun looksLikeJson(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        return trimmed.startsWith("{") || trimmed.startsWith("[")
    }

    fun validateHttpUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        return trimmed
    }

    fun parse(rawText: String?): ParseResult {
        val trimmed = rawText?.trim().orEmpty()
        if (trimmed.isEmpty()) return ParseResult.NotJson
        if (!looksLikeJson(trimmed)) return ParseResult.NotJson

        val root = try {
            if (trimmed.startsWith("{")) {
                JSONObject(trimmed)
            } else {
                // Top-level JSON arrays are unsupported for schema_version = "1.0"
                return ParseResult.Invalid("Expected a JSON object with schema_version \"1.0\".")
            }
        } catch (e: Throwable) {
            return ParseResult.Invalid("Malformed JSON payload: ${e.message ?: "syntax error"}")
        }

        val schemaVersion = root.optString("schema_version").trim()
        if (schemaVersion.isEmpty()) {
            return ParseResult.Invalid("Missing required field: schema_version.")
        }
        if (schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            return ParseResult.Invalid("Unsupported schema_version \"$schemaVersion\" (expected \"$SUPPORTED_SCHEMA_VERSION\").")
        }

        val sourceApp = root.optString("source_app").trim().takeIf { it.isNotEmpty() }
            ?: root.optString("source").trim().takeIf { it.isNotEmpty() }
        val rootHeaders = parseHeaders(root.optJSONObject("headers"))
        val processing = parseProcessingOptions(root.optJSONObject("processing"))

        val playlistObj = root.optJSONObject("playlist")
        val itemsArray = root.optJSONArray("items")
            ?: playlistObj?.optJSONArray("items")

        if (itemsArray != null) {
            if (itemsArray.length() == 0) {
                return ParseResult.Invalid("Playlist payload contains zero items.")
            }
            val playlistTitle = playlistObj?.optString("title")?.trim()?.takeIf { it.isNotEmpty() }
                ?: root.optString("title").trim().takeIf { it.isNotEmpty() }
                ?: "Playlist"
            val parsedItems = mutableListOf<MediaItemPayload>()
            for (i in 0 until itemsArray.length()) {
                val obj = itemsArray.optJSONObject(i)
                    ?: return ParseResult.Invalid("Playlist item at index $i is not a valid JSON object.")
                val itemRes = parseSingleItem(
                    obj = obj,
                    defaultIndex = obj.optInt("index", i + 1).coerceAtLeast(1),
                    inheritedHeaders = rootHeaders,
                    inheritedProcessing = processing,
                    sourceApp = sourceApp,
                )
                when (itemRes) {
                    is ItemResult.Ok -> parsedItems += itemRes.item
                    is ItemResult.Err -> return ParseResult.Invalid("Playlist item ${i + 1}: ${itemRes.reason}")
                }
            }
            parsedItems.sortBy { it.index }
            return ParseResult.Success(
                ParsedContractPayload(
                    schemaVersion = schemaVersion,
                    sourceApp = sourceApp,
                    playlistTitle = playlistTitle,
                    isPlaylist = true,
                    items = parsedItems,
                    processing = processing,
                ),
            )
        }

        return when (val single = parseSingleItem(root, 1, rootHeaders, processing, sourceApp)) {
            is ItemResult.Ok -> ParseResult.Success(
                ParsedContractPayload(
                    schemaVersion = schemaVersion,
                    sourceApp = sourceApp,
                    playlistTitle = null,
                    isPlaylist = false,
                    items = listOf(single.item),
                    processing = processing,
                ),
            )
            is ItemResult.Err -> ParseResult.Invalid(single.reason)
        }
    }

    private sealed class ItemResult {
        data class Ok(val item: MediaItemPayload) : ItemResult()
        data class Err(val reason: String) : ItemResult()
    }

    private fun parseSingleItem(
        obj: JSONObject,
        defaultIndex: Int,
        inheritedHeaders: Map<String, String>,
        inheritedProcessing: ProcessingOptions,
        sourceApp: String?,
    ): ItemResult {
        val mergedHeaders = linkedMapOf<String, String>().apply {
            putAll(inheritedHeaders)
            putAll(parseHeaders(obj.optJSONObject("headers")))
        }
        val processing = if (obj.has("processing")) {
            parseProcessingOptions(obj.optJSONObject("processing"), inheritedProcessing)
        } else {
            inheritedProcessing
        }

        val title = obj.optString("title").trim()
            .ifEmpty { obj.optString("filename").trim() }
            .ifEmpty { "media_$defaultIndex" }
        val id = obj.optString("id").trim().takeIf { it.isNotEmpty() }
        val durationMs = parseDurationMs(obj)

        val videoObj = obj.optJSONObject("video") ?: obj.optJSONObject("media")?.takeIf {
            !obj.optString("type").equals("audio", ignoreCase = true)
        }
        val videoTrack = if (videoObj != null) {
            parseStreamTrack(videoObj, mergedHeaders, defaultIsDefault = true)
                ?: return ItemResult.Err("Invalid video stream URL (must be http/https).")
        } else {
            val directUrl = obj.optString("url").trim().takeIf { it.isNotEmpty() }
            if (directUrl != null && !obj.optString("type").equals("audio", ignoreCase = true)) {
                val valid = validateHttpUrl(directUrl)
                    ?: return ItemResult.Err("Invalid media URL (only http/https allowed).")
                StreamTrack(
                    url = valid,
                    headers = mergedHeaders,
                    mimeType = obj.optString("mime_type").trim().takeIf { it.isNotEmpty() },
                    container = obj.optString("container").trim().takeIf { it.isNotEmpty() },
                    durationMs = durationMs,
                    isDefault = true,
                )
            } else null
        }

        val audioTracks = mutableListOf<StreamTrack>()
        obj.optJSONArray("audio_tracks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val aObj = arr.optJSONObject(i) ?: continue
                val track = parseStreamTrack(aObj, mergedHeaders, defaultIsDefault = i == 0)
                    ?: return ItemResult.Err("Invalid audio track URL at index $i (must be http/https).")
                audioTracks += track
            }
        }
        if (audioTracks.isEmpty()) {
            val audioObj = obj.optJSONObject("audio")
            if (audioObj != null) {
                val track = parseStreamTrack(audioObj, mergedHeaders, defaultIsDefault = true)
                    ?: return ItemResult.Err("Invalid audio stream URL (must be http/https).")
                audioTracks += track
            } else if (videoTrack == null && obj.optString("type").equals("audio", ignoreCase = true)) {
                val directUrl = obj.optString("url").trim().takeIf { it.isNotEmpty() }
                if (directUrl != null) {
                    val valid = validateHttpUrl(directUrl)
                        ?: return ItemResult.Err("Invalid audio URL (only http/https allowed).")
                    audioTracks += StreamTrack(
                        url = valid,
                        headers = mergedHeaders,
                        mimeType = obj.optString("mime_type").trim().takeIf { it.isNotEmpty() },
                        container = obj.optString("container").trim().takeIf { it.isNotEmpty() },
                        durationMs = durationMs,
                        isDefault = true,
                    )
                }
            }
        }

        val subtitles = mutableListOf<SubtitleTrack>()
        obj.optJSONArray("subtitles")?.let { arr ->
            for (i in 0 until arr.length()) {
                val sObj = arr.optJSONObject(i) ?: continue
                val validSubUrl = validateHttpUrl(sObj.optString("url"))
                    ?: return ItemResult.Err("Invalid subtitle URL at index $i (must be http/https).")
                val lang = sObj.optString("language").trim()
                    .ifEmpty { sObj.optString("lang").trim() }
                    .ifEmpty { "und" }
                val rawFmt = sObj.optString("format").trim().lowercase(Locale.US)
                    .ifEmpty { inferSubtitleFormat(validSubUrl) }
                val subHeaders = linkedMapOf<String, String>().apply {
                    putAll(mergedHeaders)
                    putAll(parseHeaders(sObj.optJSONObject("headers")))
                }
                subtitles += SubtitleTrack(
                    url = validSubUrl,
                    language = lang,
                    label = sObj.optString("label").trim().takeIf { it.isNotEmpty() },
                    format = rawFmt,
                    headers = subHeaders,
                    isDefault = sObj.optBoolean("is_default", i == 0),
                )
            }
        }

        if (videoTrack == null && audioTracks.isEmpty()) {
            return ItemResult.Err("Payload contains neither a valid video stream nor an audio stream.")
        }

        val rawType = obj.optString("type").trim().lowercase(Locale.US)
        val kind = when {
            rawType == "audio" || (videoTrack == null && audioTracks.isNotEmpty()) -> MediaJobKind.AUDIO_ONLY
            rawType == "adaptive" || (videoTrack != null && audioTracks.isNotEmpty()) -> MediaJobKind.ADAPTIVE_VIDEO_AUDIO
            else -> MediaJobKind.PROGRESSIVE_VIDEO
        }

        return ItemResult.Ok(
            MediaItemPayload(
                id = id,
                title = title,
                index = defaultIndex,
                kind = kind,
                durationMs = durationMs,
                headers = mergedHeaders,
                videoTrack = videoTrack,
                audioTracks = audioTracks,
                subtitles = subtitles,
                processing = processing,
                sourceApp = sourceApp,
                rawItemJson = obj.toString(),
            ),
        )
    }

    private fun parseStreamTrack(
        obj: JSONObject,
        inheritedHeaders: Map<String, String>,
        defaultIsDefault: Boolean,
    ): StreamTrack? {
        val validUrl = validateHttpUrl(obj.optString("url")) ?: return null
        val trackHeaders = linkedMapOf<String, String>().apply {
            putAll(inheritedHeaders)
            putAll(parseHeaders(obj.optJSONObject("headers")))
        }
        return StreamTrack(
            url = validUrl,
            headers = trackHeaders,
            mimeType = obj.optString("mime_type").trim().takeIf { it.isNotEmpty() },
            container = obj.optString("container").trim().takeIf { it.isNotEmpty() },
            codec = obj.optString("codec").trim().takeIf { it.isNotEmpty() },
            width = obj.optInt("width", 0).coerceAtLeast(0),
            height = obj.optInt("height", 0).coerceAtLeast(0),
            fps = obj.optDouble("fps", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            bitrateBps = obj.optLong("bitrate", obj.optLong("bitrate_bps", 0L)).coerceAtLeast(0L),
            durationMs = parseDurationMs(obj),
            startTimeSec = obj.optDouble("start_time_sec", 0.0).takeIf { it.isFinite() } ?: 0.0,
            language = obj.optString("language").trim().ifEmpty { obj.optString("lang").trim() }.takeIf { it.isNotEmpty() },
            label = obj.optString("label").trim().takeIf { it.isNotEmpty() },
            isDefault = obj.optBoolean("is_default", defaultIsDefault),
            sampleRate = obj.optInt("sample_rate", 0).coerceAtLeast(0),
            channels = obj.optInt("channels", 0).coerceAtLeast(0),
        )
    }

    private fun parseHeaders(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = linkedMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()?.trim().orEmpty()
            val v = obj.optString(k).trim()
            if (k.isNotEmpty() && v.isNotEmpty() && v != "null") {
                map[k] = v
            }
        }
        return map
    }

    private fun parseProcessingOptions(
        obj: JSONObject?,
        fallback: ProcessingOptions = ProcessingOptions(),
    ): ProcessingOptions {
        if (obj == null) return fallback
        val container = obj.optString("output_container").trim().lowercase(Locale.US)
            .takeIf { it == "mp4" || it == "mkv" } ?: fallback.outputContainer
        val subMode = if (obj.has("subtitle_mode")) {
            SubtitleMode.fromRaw(obj.optString("subtitle_mode"))
        } else {
            fallback.subtitleMode
        }
        return ProcessingOptions(
            outputContainer = container,
            subtitleMode = subMode,
            keepOriginalStreamsOnFailure = obj.optBoolean("keep_original_streams_on_failure", fallback.keepOriginalStreamsOnFailure),
            preserveTsOnMp4Failure = obj.optBoolean("preserve_ts_on_mp4_failure", fallback.preserveTsOnMp4Failure),
            exactAvSync = obj.optBoolean("exact_av_sync", fallback.exactAvSync),
        )
    }

    private fun parseDurationMs(obj: JSONObject): Long {
        if (obj.has("duration_ms")) {
            val ms = obj.optLong("duration_ms", 0L)
            if (ms > 0L) return ms
        }
        if (obj.has("duration_sec")) {
            val sec = obj.optDouble("duration_sec", 0.0)
            if (sec.isFinite() && sec > 0.0) return (sec * 1000.0).toLong()
        }
        return 0L
    }

    private fun inferSubtitleFormat(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return when {
            clean.endsWith(".vtt") -> "vtt"
            clean.endsWith(".ass") -> "ass"
            clean.endsWith(".ssa") -> "ssa"
            else -> "srt"
        }
    }

    fun encodeAudioTracksJson(tracks: List<StreamTrack>): String {
        if (tracks.isEmpty()) return "[]"
        val arr = JSONArray()
        tracks.forEach { t ->
            arr.put(JSONObject().apply {
                put("url", t.url)
                t.mimeType?.let { put("mime_type", it) }
                t.codec?.let { put("codec", it) }
                t.language?.let { put("language", it) }
                t.label?.let { put("label", it) }
                put("is_default", t.isDefault)
                if (t.bitrateBps > 0L) put("bitrate_bps", t.bitrateBps)
                if (t.sampleRate > 0) put("sample_rate", t.sampleRate)
                if (t.channels > 0) put("channels", t.channels)
                if (t.startTimeSec != 0.0) put("start_time_sec", t.startTimeSec)
                if (t.headers.isNotEmpty()) put("headers", JSONObject(t.headers))
            })
        }
        return arr.toString()
    }

    fun encodeSubtitlesJson(subs: List<SubtitleTrack>): String {
        if (subs.isEmpty()) return "[]"
        val arr = JSONArray()
        subs.forEach { s ->
            arr.put(JSONObject().apply {
                put("url", s.url)
                put("language", s.language)
                s.label?.let { put("label", it) }
                put("format", s.format)
                put("is_default", s.isDefault)
                if (s.headers.isNotEmpty()) put("headers", JSONObject(s.headers))
            })
        }
        return arr.toString()
    }
}
