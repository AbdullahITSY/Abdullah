package com.misterdownloadmanager.android.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

enum class DownloadCategory(val folderName: String) {
    VIDEOS("Videos"),
    MUSIC("Music"),
    DOCUMENTS("Documents"),
    PROGRAMS("Programs"),
    COMPRESSED("Compressed"),
}

object VdmStorage {
    const val ROOT_FOLDER_NAME = "VDM"

    private val VIDEO_EXTS = setOf(
        "mp4", "mkv", "webm", "m3u8", "ts", "m4s", "avi", "mov", "flv", "wmv", "3gp", "mpeg", "mpg", "vob"
    )
    private val MUSIC_EXTS = setOf(
        "mp3", "m4a", "flac", "wav", "aac", "ogg", "opus", "wma", "alac", "mid", "midi"
    )
    private val PROGRAM_EXTS = setOf(
        "apk", "xapk", "apkm", "exe", "msi", "dmg", "deb", "rpm", "appimage", "bat", "sh"
    )
    private val COMPRESSED_EXTS = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "tgz", "iso", "cab"
    )

    fun categorize(
        fileName: String,
        mimeType: String? = null,
        streamKind: StreamKind = StreamKind.DIRECT,
    ): DownloadCategory {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val mime = mimeType?.lowercase().orEmpty()
        return when {
            ext in VIDEO_EXTS ||
                mime.startsWith("video/") ||
                streamKind == StreamKind.HLS_M3U8 ||
                streamKind == StreamKind.YTDLP -> DownloadCategory.VIDEOS
            ext in MUSIC_EXTS || mime.startsWith("audio/") -> DownloadCategory.MUSIC
            ext in PROGRAM_EXTS || mime == "application/vnd.android.package-archive" -> DownloadCategory.PROGRAMS
            ext in COMPRESSED_EXTS || mime in setOf("application/zip", "application/x-rar-compressed", "application/x-7z-compressed") ->
                DownloadCategory.COMPRESSED
            else -> DownloadCategory.DOCUMENTS
        }
    }

    fun defaultDisplayPathFor(category: DownloadCategory): String =
        "Downloads/$ROOT_FOLDER_NAME/${category.folderName}"

    fun hasStorageAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            true
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun needsAllFilesPrompt(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()

    fun createManageAllFilesIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val specific = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
            if (specific.resolveActivity(context.packageManager) != null) return specific
            return Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        }
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
    }

    @Suppress("DEPRECATION")
    fun publicVdmRootDir(): File {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(downloads, ROOT_FOLDER_NAME)
    }

    fun publicCategoryDir(category: DownloadCategory): File =
        File(publicVdmRootDir(), category.folderName)

    fun ensureVdmFoldersExist(context: Context): Boolean {
        if (!hasStorageAccess(context)) return false
        return runCatching {
            val root = publicVdmRootDir()
            if (!root.exists()) root.mkdirs()
            DownloadCategory.entries.forEach { cat ->
                val sub = File(root, cat.folderName)
                if (!sub.exists()) sub.mkdirs()
            }
            true
        }.getOrDefault(false)
    }
}
