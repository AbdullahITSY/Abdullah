package com.misterdownloadmanager.android.ui.player

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.misterdownloadmanager.android.R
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

data class SelectableTrackInfo(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
)

object PlayerHelper {
    val speedOptions = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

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
        return when {
            displayName.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            displayName.endsWith(".ass") || displayName.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            displayName.endsWith(".ttml") || displayName.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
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
