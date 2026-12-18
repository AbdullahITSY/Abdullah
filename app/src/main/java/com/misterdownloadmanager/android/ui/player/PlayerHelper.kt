package com.misterdownloadmanager.android.ui.player

import android.content.Context
import android.content.pm.ActivityInfo
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.ui.AspectRatioFrameLayout
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import java.io.File
import java.util.Locale

enum class PlayerResizeMode(
    @StringRes val labelRes: Int,
    @OptIn(UnstableApi::class) val media3Mode: Int,
) {
    FIT(R.string.player_aspect_fit, AspectRatioFrameLayout.RESIZE_MODE_FIT),
    FILL(R.string.player_aspect_fill, AspectRatioFrameLayout.RESIZE_MODE_FILL),
    ZOOM(R.string.player_aspect_zoom, AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    RATIO_16_9(R.string.player_aspect_16_9, AspectRatioFrameLayout.RESIZE_MODE_FILL),
    ;

    fun next(): PlayerResizeMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

enum class PlayerOrientationMode(
    @StringRes val labelRes: Int,
    val activityOrientation: Int,
) {
    AUTO(R.string.player_orient_auto, ActivityInfo.SCREEN_ORIENTATION_SENSOR),
    LANDSCAPE(R.string.player_orient_landscape, ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
    PORTRAIT(R.string.player_orient_portrait, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
    ;

    fun next(): PlayerOrientationMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

enum class SleepTimerOption(
    val minutes: Int,
    @StringRes val labelRes: Int,
) {
    OFF(0, R.string.player_sleep_off),
    MIN_15(15, R.string.player_sleep_15m),
    MIN_30(30, R.string.player_sleep_30m),
    MIN_45(45, R.string.player_sleep_45m),
    MIN_60(60, R.string.player_sleep_60m),
    END_OF_VIDEO(-1, R.string.player_sleep_end_of_video),
}

data class SelectableTrackInfo(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
)

data class MediaInfoData(
    val title: String,
    val containerLabel: String,
    val resolution: String,
    val videoCodec: String,
    val audioCodec: String,
    val fileSize: String,
    val durationText: String,
    val decoderMode: String,
    val filePath: String,
)

class VolumeBoostController {
    private var enhancer: LoudnessEnhancer? = null
    private var audioSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var boostPercent: Int = 100
    var isSupported: Boolean = true
        private set

    fun attachAudioSession(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return
        if (audioSessionId == sessionId && enhancer != null) {
            applyCurrentGain()
            return
        }
        releaseEnhancerOnly()
        audioSessionId = sessionId
        try {
            enhancer = LoudnessEnhancer(sessionId)
            isSupported = true
            applyCurrentGain()
        } catch (_: Throwable) {
            enhancer = null
            isSupported = false
        }
    }

    fun setBoostPercent(percent: Int): Boolean {
        boostPercent = percent.coerceIn(100, 200)
        if (boostPercent > 100 && enhancer == null && audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
            attachAudioSession(audioSessionId)
        }
        return applyCurrentGain()
    }

    private fun applyCurrentGain(): Boolean {
        val fx = enhancer ?: return boostPercent == 100
        return try {
            val gainMb = ((boostPercent - 100) * 15).coerceIn(0, 1500)
            fx.setTargetGain(gainMb)
            fx.enabled = boostPercent > 100
            true
        } catch (_: Throwable) {
            isSupported = false
            false
        }
    }

    private fun releaseEnhancerOnly() {
        runCatching {
            enhancer?.enabled = false
            enhancer?.release()
        }
        enhancer = null
    }

    fun release() {
        releaseEnhancerOnly()
        audioSessionId = C.AUDIO_SESSION_ID_UNSET
    }
}

object PlayerHelper {
    val speedOptions = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

    @OptIn(UnstableApi::class)
    fun buildRenderersFactory(
        context: Context,
        preferSoftwareDecoder: Boolean,
        audioProcessor: androidx.media3.common.audio.AudioProcessor? = null,
    ): DefaultRenderersFactory {
        val selector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val infos = MediaCodecUtil.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder,
            )
            if (preferSoftwareDecoder) {
                infos.sortedByDescending { info -> isSoftwareCodec(info) }
            } else {
                infos.sortedBy { info -> if (isSoftwareCodec(info)) 1 else 0 }
            }
        }
        return object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink? {
                return if (audioProcessor != null) {
                    androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(arrayOf(audioProcessor))
                        .build()
                } else {
                    super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
                }
            }
        }
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setMediaCodecSelector(selector)
    }

    @OptIn(UnstableApi::class)
    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.softwareOnly) {
            return true
        }
        val name = info.name.lowercase(Locale.US)
        return name.startsWith("c2.android.") ||
            name.startsWith("omx.google.") ||
            name.contains(".sw.") ||
            name.contains("ffmpeg")
    }

    fun isLikelyDecoderError(error: PlaybackException): Boolean {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> true
            else -> {
                var cur: Throwable? = error.cause
                while (cur != null) {
                    val name = cur.javaClass.name.lowercase(Locale.US)
                    val msg = cur.message?.lowercase(Locale.US).orEmpty()
                    if (name.contains("mediacodec") || name.contains("decoder") ||
                        msg.contains("mediacodec") || msg.contains("decoder")
                    ) {
                        return true
                    }
                    cur = cur.cause
                }
                false
            }
        }
    }

    fun resolveEffectiveTotalDurationMs(
        playerDurationMs: Long,
        download: DownloadEntity?,
    ): Long {
        val exoDur = if (playerDurationMs != C.TIME_UNSET && playerDurationMs > 0L) playerDurationMs else 0L
        val knownTotal = download?.totalDurationMs?.coerceAtLeast(0L) ?: 0L
        val downloadedEdge = download?.downloadedDurationMs?.coerceAtLeast(0L) ?: 0L
        return maxOf(exoDur, knownTotal, downloadedEdge)
    }

    fun resolveMaxSeekableEdgeMs(
        totalDurationMs: Long,
        playerBufferedMs: Long,
        download: DownloadEntity?,
    ): Long {
        if (download == null || download.status == DownloadStatus.COMPLETED) {
            return totalDurationMs
        }
        val fromDuration = download.downloadedDurationMs.coerceAtLeast(0L)
        if (fromDuration > 0L) {
            // Keep 1.5s margin inside the last flushed segment so ExoPlayer doesn't overshoot EOF
            return (fromDuration - 1500L).coerceAtLeast(0L)
        }
        if (totalDurationMs > 0L && download.totalBytes > 0L && download.bytesDownloaded > 0L) {
            val frac = (download.bytesDownloaded.toDouble() / download.totalBytes.toDouble()).coerceIn(0.0, 1.0)
            return ((totalDurationMs * frac).toLong() - 1500L).coerceAtLeast(0L)
        }
        return maxOf(playerBufferedMs, 0L)
    }

    fun formatTimestamp(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatSeekDelta(deltaMs: Long): String {
        val absSec = kotlin.math.abs(deltaMs) / 1000L
        val prefix = if (deltaMs >= 0L) "+" else "-"
        val min = absSec / 60L
        val sec = absSec % 60L
        return if (min > 0L) {
            String.format(Locale.US, "%s%d:%02d", prefix, min, sec)
        } else {
            String.format(Locale.US, "%s%ds", prefix, sec)
        }
    }

    fun formatSubtitleOffset(offsetMs: Long): String {
        val sec = offsetMs / 1000.0
        return when {
            offsetMs > 0L -> String.format(Locale.US, "+%.1fs", sec)
            offsetMs < 0L -> String.format(Locale.US, "%.1fs", sec)
            else -> "0.0s"
        }
    }

    fun extractTracks(tracks: Tracks, trackType: Int): List<SelectableTrackInfo> {
        val list = mutableListOf<SelectableTrackInfo>()
        tracks.groups.forEachIndexed { gIdx, group ->
            if (group.type != trackType) return@forEachIndexed
            for (tIdx in 0 until group.length) {
                if (!group.isTrackSupported(tIdx)) continue
                val format = group.getTrackFormat(tIdx)
                val langName = format.language
                    ?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
                    ?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
                val baseLabel = format.label?.takeIf { it.isNotBlank() } ?: langName
                val detail = when {
                    trackType == C.TRACK_TYPE_AUDIO && format.channelCount > 0 ->
                        "${format.channelCount}ch"
                    else -> null
                }
                val finalLabel = buildString {
                    append(baseLabel ?: "Track ${list.size + 1}")
                    if (!detail.isNullOrBlank()) append(" ($detail)")
                }
                list += SelectableTrackInfo(
                    groupIndex = gIdx,
                    trackIndex = tIdx,
                    label = finalLabel,
                    selected = group.isTrackSelected(tIdx),
                )
            }
        }
        return list
    }

    fun extractMediaInfo(
        player: Player,
        download: DownloadEntity?,
        fallbackTitle: String,
        activeTargetPath: String?,
        usingSoftwareDecoder: Boolean,
    ): MediaInfoData {
        var resolution = "—"
        var videoCodec = "—"
        var audioCodec = "—"

        for (group in player.currentTracks.groups) {
            for (i in 0 until group.length) {
                if (!group.isTrackSelected(i)) continue
                val fmt = group.getTrackFormat(i)
                if (group.type == C.TRACK_TYPE_VIDEO) {
                    if (fmt.width > 0 && fmt.height > 0) {
                        val fps = if (fmt.frameRate > 0f) String.format(Locale.US, " @ %.0f fps", fmt.frameRate) else ""
                        resolution = "${fmt.width}×${fmt.height}$fps"
                    }
                    videoCodec = listOfNotNull(fmt.sampleMimeType, fmt.codecs).joinToString(" • ").ifBlank { "—" }
                } else if (group.type == C.TRACK_TYPE_AUDIO) {
                    val ch = if (fmt.channelCount > 0) "${fmt.channelCount}ch" else null
                    val sr = if (fmt.sampleRate > 0) "${fmt.sampleRate / 1000}kHz" else null
                    audioCodec = listOfNotNull(fmt.sampleMimeType, ch, sr).joinToString(" • ").ifBlank { "—" }
                }
            }
        }

        val sizeBytes = when {
            download != null && download.status == DownloadStatus.COMPLETED && download.totalBytes > 0L -> download.totalBytes
            !activeTargetPath.isNullOrBlank() && !activeTargetPath.startsWith("content://") ->
                File(activeTargetPath).takeIf { it.exists() }?.length() ?: (download?.bytesDownloaded ?: 0L)
            else -> download?.bytesDownloaded ?: 0L
        }

        val totalDur = resolveEffectiveTotalDurationMs(player.duration, download)
        return MediaInfoData(
            title = download?.fileName ?: fallbackTitle,
            containerLabel = download?.containerFormat?.label ?: activeTargetPath?.substringAfterLast('.')?.uppercase(Locale.US).orEmpty().ifBlank { "MEDIA" },
            resolution = resolution,
            videoCodec = videoCodec,
            audioCodec = audioCodec,
            fileSize = if (sizeBytes > 0L) HttpHeaderClient.formatBytes(sizeBytes) else "—",
            durationText = if (totalDur > 0L) formatTimestamp(totalDur) else "—",
            decoderMode = if (usingSoftwareDecoder) "Software (SW)" else "Hardware (HW)",
            filePath = activeTargetPath ?: download?.outputUri ?: download?.partialFilePath ?: "—",
        )
    }

    fun selectTrack(player: Player, trackType: Int, groupIndex: Int, trackIndex: Int) {
        val group = player.currentTracks.groups.getOrNull(groupIndex) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(trackType, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex)))
            .build()
    }

    fun disableTrackType(player: Player, trackType: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(trackType, true)
            .build()
    }

    fun resolveSubtitleMimeType(context: Context, uri: Uri): String {
        val displayName = resolveDisplayName(context, uri).lowercase(Locale.US)
        return resolveSubtitleMimeTypeFromName(displayName)
    }

    fun resolveSubtitleMimeTypeFromName(fileName: String): String {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            lower.endsWith(".ass") || lower.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            lower.endsWith(".ttml") || lower.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = cursor.getString(idx)
                            if (!name.isNullOrBlank()) return name
                        }
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "subtitle.srt"
    }
}
