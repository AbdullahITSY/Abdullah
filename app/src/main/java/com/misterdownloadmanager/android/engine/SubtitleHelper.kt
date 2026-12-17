package com.misterdownloadmanager.android.engine

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

enum class SubtitleFormat {
    SRT,
    VTT,
    ASS,
}

object SubtitleHelper {
    private val TIMESTAMP_SRT_OR_VTT = Regex("""(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3})""")
    private val ASS_DIALOGUE_REGEX = Regex("""^(Dialogue:\s*\d+,)(\d+:\d{2}:\d{2}\.\d{2}),(\d+:\d{2}:\d{2}\.\d{2})(,.*)$""")

    /**
     * Decodes raw subtitle bytes, preferring strict UTF-8 (with BOM support) and falling back
     * seamlessly to Windows-1256 for Arabic legacy `.srt`/`.ass` files.
     */
    fun decodeBytesSmart(raw: ByteArray): String {
        if (raw.isEmpty()) return ""
        val hasUtf8Bom = raw.size >= 3 &&
            raw[0] == 0xEF.toByte() &&
            raw[1] == 0xBB.toByte() &&
            raw[2] == 0xBF.toByte()
        if (hasUtf8Bom) {
            return String(raw, 3, raw.size - 3, Charsets.UTF_8)
        }

        val strictUtf8 = runCatching {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(raw)).toString()
        }.getOrNull()

        if (strictUtf8 != null) {
            return strictUtf8.removePrefix("\uFEFF")
        }

        val win1256 = Charset.forName("windows-1256")
        return String(raw, win1256).removePrefix("\uFEFF")
    }

    fun readAndDecodeSubtitleUri(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                decodeBytesSmart(input.readBytes())
            }
        }.getOrNull()
    }

    fun detectFormat(fileNameOrMime: String, content: String): SubtitleFormat {
        val lower = fileNameOrMime.lowercase(Locale.US)
        return when {
            lower.endsWith(".vtt") || lower.contains("vtt") || content.trimStart().startsWith("WEBVTT") -> SubtitleFormat.VTT
            lower.endsWith(".ass") || lower.endsWith(".ssa") || lower.contains("ssa") || content.contains("[Events]") -> SubtitleFormat.ASS
            else -> SubtitleFormat.SRT
        }
    }

    fun shiftSubtitleText(content: String, format: SubtitleFormat, offsetMs: Long): String {
        if (offsetMs == 0L) return content
        return when (format) {
            SubtitleFormat.SRT, SubtitleFormat.VTT -> shiftSrtOrVtt(content, offsetMs, isVtt = format == SubtitleFormat.VTT)
            SubtitleFormat.ASS -> shiftAss(content, offsetMs)
        }
    }

    private fun shiftSrtOrVtt(content: String, offsetMs: Long, isVtt: Boolean): String {
        val sep = if (isVtt) '.' else ','
        val lines = content.replace("\r\n", "\n").split('\n')
        val out = StringBuilder(content.length + 32)
        lines.forEachIndexed { idx, line ->
            if (line.contains("-->")) {
                val parts = line.split("-->")
                if (parts.size == 2) {
                    val startMs = parseTimestampMs(parts[0].trim())
                    val endPart = parts[1].trim()
                    val endToken = endPart.substringBefore(' ').trim()
                    val trailingSettings = if (endPart.contains(' ')) " ${endPart.substringAfter(' ')}" else ""
                    val endMs = parseTimestampMs(endToken)
                    if (startMs != null && endMs != null) {
                        val s = (startMs + offsetMs).coerceAtLeast(0L)
                        val e = (endMs + offsetMs).coerceAtLeast(s + 100L)
                        out.append(formatTimestamp(s, sep))
                        out.append(" --> ")
                        out.append(formatTimestamp(e, sep))
                        out.append(trailingSettings)
                    } else {
                        out.append(line)
                    }
                } else {
                    out.append(line)
                }
            } else {
                out.append(line)
            }
            if (idx < lines.lastIndex) out.append('\n')
        }
        return out.toString()
    }

    private fun shiftAss(content: String, offsetMs: Long): String {
        val lines = content.replace("\r\n", "\n").split('\n')
        return lines.joinToString("\n") { line ->
            val match = ASS_DIALOGUE_REGEX.matchEntire(line)
            if (match != null) {
                val prefix = match.groupValues[1]
                val sMs = parseAssTimestampMs(match.groupValues[2])
                val eMs = parseAssTimestampMs(match.groupValues[3])
                val suffix = match.groupValues[4]
                if (sMs != null && eMs != null) {
                    val newS = (sMs + offsetMs).coerceAtLeast(0L)
                    val newE = (eMs + offsetMs).coerceAtLeast(newS + 100L)
                    "$prefix${formatAssTimestamp(newS)},${formatAssTimestamp(newE)}$suffix"
                } else line
            } else line
        }
    }

    fun convertToWebVtt(content: String, format: SubtitleFormat): String {
        val normalized = content.replace("\r\n", "\n").removePrefix("\uFEFF")
        return when (format) {
            SubtitleFormat.VTT -> {
                if (normalized.trimStart().startsWith("WEBVTT")) normalized
                else "WEBVTT\n\n$normalized"
            }
            SubtitleFormat.SRT -> {
                val body = normalized.split('\n').joinToString("\n") { line ->
                    if (line.contains("-->")) {
                        line.replace(',', '.')
                    } else line
                }
                "WEBVTT\n\n$body"
            }
            SubtitleFormat.ASS -> {
                val sb = StringBuilder("WEBVTT\n\n")
                var cueIdx = 1
                normalized.lineSequence().forEach { line ->
                    val match = ASS_DIALOGUE_REGEX.matchEntire(line.trim()) ?: return@forEach
                    val sMs = parseAssTimestampMs(match.groupValues[2]) ?: return@forEach
                    val eMs = parseAssTimestampMs(match.groupValues[3]) ?: return@forEach
                    // ASS Dialogue fields: Style,Name,MarginL,MarginR,MarginV,Effect,Text (7th comma after End)
                    val suffix = match.groupValues[4]
                    var commaCount = 0
                    var textStart = -1
                    for (i in suffix.indices) {
                        if (suffix[i] == ',') {
                            commaCount++
                            if (commaCount == 7) {
                                textStart = i + 1
                                break
                            }
                        }
                    }
                    if (textStart in 0..suffix.length) {
                        val rawDialogue = suffix.substring(textStart)
                            .replace(Regex("""\{[^}]*\}"""), "")
                            .replace("\\N", "\n")
                            .replace("\\n", "\n")
                            .trim()
                        if (rawDialogue.isNotEmpty()) {
                            sb.append(cueIdx++).append('\n')
                            sb.append(formatTimestamp(sMs, '.')).append(" --> ").append(formatTimestamp(eMs, '.')).append('\n')
                            sb.append(rawDialogue).append("\n\n")
                        }
                    }
                }
                sb.toString()
            }
        }
    }

    fun writeCachedSubtitleFile(
        context: Context,
        baseName: String,
        format: SubtitleFormat,
        content: String,
    ): File {
        val dir = File(context.cacheDir, "vdm_subtitles").apply { mkdirs() }
        val ext = when (format) {
            SubtitleFormat.VTT -> "vtt"
            SubtitleFormat.ASS -> "ass"
            SubtitleFormat.SRT -> "srt"
        }
        val cleanBase = baseName.substringBeforeLast('.').replace(Regex("""[^a-zA-Z0-9._-]"""), "_").ifBlank { "sub" }
        val file = File(dir, "${cleanBase}_${System.currentTimeMillis()}.$ext")
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    fun parseTimestampMs(raw: String): Long? {
        val match = TIMESTAMP_SRT_OR_VTT.find(raw) ?: return null
        val h = match.groupValues[1].ifBlank { "0" }.toLongOrNull() ?: return null
        val m = match.groupValues[2].toLongOrNull() ?: return null
        val s = match.groupValues[3].toLongOrNull() ?: return null
        val ms = match.groupValues[4].toLongOrNull() ?: return null
        return ((h * 3600L) + (m * 60L) + s) * 1000L + ms
    }

    fun formatTimestamp(ms: Long, decimalSep: Char): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val mins = (safe % 3_600_000L) / 60_000L
        val secs = (safe % 60_000L) / 1000L
        val millis = safe % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d%c%03d", hours, mins, secs, decimalSep, millis)
    }

    private fun parseAssTimestampMs(raw: String): Long? {
        val parts = raw.trim().split(':', '.')
        if (parts.size != 4) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val s = parts[2].toLongOrNull() ?: return null
        val cs = parts[3].toLongOrNull() ?: return null
        return ((h * 3600L) + (m * 60L) + s) * 1000L + (cs * 10L)
    }

    private fun formatAssTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val mins = (safe % 3_600_000L) / 60_000L
        val secs = (safe % 60_000L) / 1000L
        val cs = (safe % 1000L) / 10L
        return String.format(Locale.US, "%d:%02d:%02d.%02d", hours, mins, secs, cs)
    }
}
