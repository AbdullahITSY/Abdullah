package com.misterdownloadmanager.android.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import org.json.JSONObject

enum class DownloadStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    MUXING,
    COMPLETED,
    FAILED,
}

enum class StreamKind {
    DIRECT,
    HLS_M3U8,
    YTDLP,
    TORRENT_MAGNET,
}

enum class ContainerFormat(val extension: String, val mimeType: String, val label: String) {
    MP4("mp4", "video/mp4", "MP4"),
    MKV("mkv", "video/x-matroska", "MKV"),
}

enum class MediaConvertFormat(
    val extension: String,
    val ffmpegMuxer: String,
    val mimeType: String,
    val label: String,
) {
    MP4("mp4", "mp4", "video/mp4", "MP4"),
    MKV("mkv", "matroska", "video/x-matroska", "MKV"),
    MOV("mov", "mov", "video/quicktime", "MOV"),
    MP3("mp3", "mp3", "audio/mpeg", "MP3"),
}

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val id: String,
    val url: String,
    val fileName: String,
    val displayTitle: String,
    val saveFolderUri: String? = null,
    val saveDisplayPath: String = "Downloads/VDM",
    val outputUri: String? = null,
    val localTempPath: String,
    val mimeType: String? = null,
    val streamKind: StreamKind = StreamKind.DIRECT,
    val containerFormat: ContainerFormat = ContainerFormat.MP4,
    val headersJson: String = "{}",
    val secureUri: Boolean = false,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0,
    val acceptRanges: Boolean = false,
    val etag: String? = null,
    val lastModified: String? = null,
    val errorMessage: String? = null,
    val queueId: String = "main",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val sourceApp: String? = null,
    val ytDlpFormatId: String? = null,
    val ytDlpAudioOnlyExt: String? = null,
    val ytDlpSubtitleLang: String? = null,
    val ytDlpEmbedSubtitles: Boolean = false,
    val partialFilePath: String? = null,
    val lastAppendedSegmentIndex: Int = -1,
    val activeThreads: Int = 0,
    val retryCount: Int = 0,
    val lastPlaybackPositionMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val downloadedDurationMs: Long = 0L,
    val waitingForRefresh: Boolean = false,
    val refreshRequestedAtMs: Long = 0L,
    val torrentSequential: Boolean = false,
    val torrentSelectedFilesJson: String = "[]",
    val seedCount: Int = 0,
    val peerCount: Int = 0,
    val uploadSpeedBytesPerSec: Long = 0L,
    val conversionStage: String? = null,
    val playlistId: String? = null,
    val playlistIndex: Int = 0,
    val mediaPayloadJson: String? = null,
    val secondaryAudioJson: String = "[]",
    val subtitlesJson: String = "[]",
    val subtitleMode: String = "external",
    val diagnosticLogPath: String? = null,
    val preserveTsOnFail: Boolean = true,
)

private val VIDEO_PLAYABLE_EXTS = setOf("mp4", "mkv", "ts", "m2ts", "webm", "mov", "m4v", "avi", "flv")
private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")

fun DownloadEntity.isApkFile(): Boolean {
    if (mimeType.equals("application/vnd.android.package-archive", ignoreCase = true)) return true
    val nameExt = fileName.substringAfterLast('.', "").lowercase()
    val outputExt = outputUri?.substringAfterLast('.', "")?.lowercase().orEmpty()
    return nameExt == "apk" || outputExt == "apk"
}

fun DownloadEntity.isAudioFile(): Boolean {
    if (!ytDlpAudioOnlyExt.isNullOrBlank()) return true
    if (mimeType?.startsWith("audio/", ignoreCase = true) == true) return true
    val nameExt = fileName.substringAfterLast('.', "").lowercase()
    val outputExt = outputUri?.substringAfterLast('.', "")?.lowercase().orEmpty()
    return nameExt in AUDIO_EXTS || outputExt in AUDIO_EXTS
}

fun DownloadEntity.detectedFormatBadge(): String {
    val ext = fileName.substringAfterLast('.', "")
        .takeIf { it.isNotBlank() && it != fileName && it.length in 2..5 }
        ?.uppercase()
    return ext ?: containerFormat.label
}

fun DownloadEntity.hasSubtitlesAttached(): Boolean =
    subtitlesJson.isNotBlank() && subtitlesJson != "[]"

fun DownloadEntity.isPlayableVideo(): Boolean {
    if (!ytDlpAudioOnlyExt.isNullOrBlank()) return false
    if (isApkFile()) return false
    if (streamKind == StreamKind.HLS_M3U8) return true
    if (mimeType?.startsWith("video/", ignoreCase = true) == true) return true
    val nameExt = fileName.substringAfterLast('.', "").lowercase()
    if (nameExt in VIDEO_PLAYABLE_EXTS) return true
    val partialExt = partialFilePath?.substringAfterLast('.', "")?.lowercase().orEmpty()
    if (partialExt in VIDEO_PLAYABLE_EXTS) return true
    val outputExt = outputUri?.substringAfterLast('.', "")?.lowercase().orEmpty()
    return outputExt in VIDEO_PLAYABLE_EXTS
}

fun DownloadEntity.hasPlayableLocalSource(): Boolean {
    if (status == DownloadStatus.COMPLETED && !outputUri.isNullOrBlank()) {
        if (outputUri.startsWith("content://")) return true
        if (runCatching { java.io.File(outputUri).let { it.exists() && it.length() > 0L } }.getOrDefault(false)) {
            return true
        }
    }
    val partial = partialFilePath
    return !partial.isNullOrBlank() &&
        runCatching { java.io.File(partial).let { it.exists() && it.length() > 0L } }.getOrDefault(false)
}

@Entity(
    tableName = "hls_segments",
    primaryKeys = ["downloadId", "segmentIndex"],
)
data class HlsSegmentEntity(
    val downloadId: String,
    val segmentIndex: Int,
    val segmentUrl: String,
    val durationSec: Double = 0.0,
    val byteRangeOffset: Long = -1L,
    val byteRangeLength: Long = -1L,
    val keyUrl: String? = null,
    val keyIvHex: String? = null,
    val initSegmentUrl: String? = null,
    val localPartPath: String,
    val bytesDownloaded: Long = 0L,
    val completed: Boolean = false,
)

@Entity(tableName = "queues")
data class QueueEntity(
    @PrimaryKey val id: String,
    val name: String,
    val maxConcurrent: Int = 3,
    val startEnabled: Boolean = false,
    val startHour: Int = 2,
    val startMinute: Int = 0,
    val stopEnabled: Boolean = false,
    val stopHour: Int = 7,
    val stopMinute: Int = 0,
    val nextStartEpochMs: Long = 0L,
    val nextStopEpochMs: Long = 0L,
    val isActive: Boolean = false,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val title: String,
    val sourceApp: String? = null,
    val totalItems: Int = 0,
    val completedItems: Int = 0,
    val failedItems: Int = 0,
    val isPaused: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

class VdmTypeConverters {
    @TypeConverter
    fun fromStatus(value: DownloadStatus): String = value.name

    @TypeConverter
    fun toStatus(value: String): DownloadStatus =
        runCatching { DownloadStatus.valueOf(value) }.getOrDefault(DownloadStatus.QUEUED)

    @TypeConverter
    fun fromStreamKind(value: StreamKind): String = value.name

    @TypeConverter
    fun toStreamKind(value: String): StreamKind =
        runCatching { StreamKind.valueOf(value) }.getOrDefault(StreamKind.DIRECT)

    @TypeConverter
    fun fromContainer(value: ContainerFormat): String = value.name

    @TypeConverter
    fun toContainer(value: String): ContainerFormat =
        runCatching { ContainerFormat.valueOf(value) }.getOrDefault(ContainerFormat.MP4)
}

object HeaderJsonCodec {
    fun encode(headers: Map<String, String>): String {
        if (headers.isEmpty()) return "{}"
        return runCatching {
            val obj = JSONObject()
            for ((k, v) in headers) {
                obj.put(k, v)
            }
            obj.toString()
        }.getOrDefault("{}")
    }

    fun decode(json: String?): Map<String, String> {
        if (json.isNullOrBlank() || json == "{}") return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val result = LinkedHashMap<String, String>(obj.length())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!obj.isNull(key)) {
                    result[key] = obj.optString(key, "")
                }
            }
            result
        }.getOrNull().orEmpty()
    }
}
