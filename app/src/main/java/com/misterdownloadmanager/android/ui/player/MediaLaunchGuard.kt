package com.misterdownloadmanager.android.ui.player

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

sealed interface MediaLaunchCheck {
    data class Allowed(val resolvedTarget: String) : MediaLaunchCheck
    data class Rejected(val reason: Reason) : MediaLaunchCheck

    enum class Reason {
        MISSING_FILE,
        UNREADABLE_OR_DENIED,
        NON_MEDIA_FILE,
    }
}

/**
 * Pure non-visual safety guard verifying a target file/URI exists, is readable,
 * and is actually a media file before launching ExoPlayer.
 */
object MediaLaunchGuard {
    private val NON_MEDIA_EXTENSIONS = setOf(
        "apk", "xapk", "apkm", "apks", "aab", "dex", "jar",
        "zip", "rar", "7z", "tar", "gz", "xz", "bz2", "iso",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "txt", "log", "json", "xml", "html", "htm", "csv",
        "exe", "msi", "dmg", "deb", "rpm", "sh", "bat",
    )

    private val MEDIA_EXTENSIONS = setOf(
        "mp4", "m4v", "mkv", "webm", "ts", "mts", "m2ts",
        "avi", "mov", "flv", "wmv", "3gp", "ogv", "m3u8",
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma",
    )

    fun isLikelyMediaFile(fileNameOrPath: String?, mimeType: String?): Boolean {
        val mime = mimeType?.lowercase(Locale.US)?.trim().orEmpty()
        if (mime.startsWith("video/") || mime.startsWith("audio/")) return true
        if (mime == "application/vnd.android.package-archive" ||
            mime.startsWith("text/") ||
            mime == "application/pdf" ||
            mime == "application/zip" ||
            mime == "application/json"
        ) {
            return false
        }
        val clean = fileNameOrPath?.substringBefore('?')?.substringBefore('#').orEmpty()
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in NON_MEDIA_EXTENSIONS) return false
        if (ext in MEDIA_EXTENSIONS) return true
        if (mime == "application/vnd.apple.mpegurl" || mime == "application/x-mpegurl") return true
        // Allow extensionless local files unless explicitly marked non-media MIME
        return ext.isEmpty() && !mime.contains("package-archive")
    }

    fun validateLocalOrRemote(
        context: Context,
        target: String?,
        fileName: String? = null,
        mimeType: String? = null,
    ): MediaLaunchCheck {
        val raw = target?.trim().orEmpty()
        if (raw.isEmpty()) return MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.MISSING_FILE)

        val candidateName = fileName?.takeIf { it.isNotBlank() } ?: raw
        if (!isLikelyMediaFile(candidateName, mimeType) || !isLikelyMediaFile(raw, mimeType)) {
            return MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.NON_MEDIA_FILE)
        }

        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            return MediaLaunchCheck.Allowed(raw)
        }

        if (raw.startsWith("content://", ignoreCase = true)) {
            return try {
                val uri = Uri.parse(raw)
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    val size = pfd.statSize
                    if (size == 0L) {
                        MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.MISSING_FILE)
                    } else {
                        MediaLaunchCheck.Allowed(raw)
                    }
                } ?: MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.MISSING_FILE)
            } catch (_: FileNotFoundException) {
                MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.MISSING_FILE)
            } catch (_: SecurityException) {
                MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.UNREADABLE_OR_DENIED)
            } catch (_: IllegalArgumentException) {
                MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.MISSING_FILE)
            } catch (_: Throwable) {
                MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.UNREADABLE_OR_DENIED)
            }
        }

        val file = try {
            if (raw.startsWith("file://", ignoreCase = true)) {
                val path = Uri.parse(raw).path
                if (path.isNullOrBlank()) return MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.MISSING_FILE)
                File(path)
            } else {
                File(raw)
            }
        } catch (_: Throwable) {
            return MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.MISSING_FILE)
        }

        return try {
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.MISSING_FILE)
            } else if (!file.canRead()) {
                MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.UNREADABLE_OR_DENIED)
            } else {
                MediaLaunchCheck.Allowed(file.absolutePath)
            }
        } catch (_: SecurityException) {
            MediaLaunchCheck.Rejected(MediaLaunchCheck.Reason.UNREADABLE_OR_DENIED)
        }
    }
}
