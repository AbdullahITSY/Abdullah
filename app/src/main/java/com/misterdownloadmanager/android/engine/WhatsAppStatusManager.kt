package com.misterdownloadmanager.android.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.core.content.FileProvider
import com.misterdownloadmanager.android.data.DownloadCategory
import com.misterdownloadmanager.android.data.VdmStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

enum class WhatsAppVariant(
    val prefKey: String,
    val scopedRelativePath: String,
    val legacyRelativePath: String,
) {
    STANDARD(
        prefKey = "wa_standard_tree_uri",
        scopedRelativePath = "Android/media/com.whatsapp/WhatsApp/Media/.Statuses",
        legacyRelativePath = "WhatsApp/Media/.Statuses",
    ),
    BUSINESS(
        prefKey = "wa_business_tree_uri",
        scopedRelativePath = "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses",
        legacyRelativePath = "WhatsApp Business/Media/.Statuses",
    ),
}

data class StatusMediaItem(
    val id: String,
    val uri: Uri,
    val name: String,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val variant: WhatsAppVariant,
)

data class StatusLoadResult(
    val hasAccess: Boolean,
    val items: List<StatusMediaItem>,
    val activeHintPath: String,
)

object WhatsAppStatusManager {
    private const val PREFS_NAME = "vdm_wa_prefs"
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp")
    private val VIDEO_EXTS = setOf("mp4", "3gp", "mkv", "webm")

    private val thumbCache = object : LruCache<String, Bitmap>(48) {}

    fun getSavedTreeUri(context: Context, variant: WhatsAppVariant): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(variant.prefKey, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val hasPersisted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
        return if (hasPersisted) uri else null
    }

    fun saveTreeUri(context: Context, variant: WhatsAppVariant, uri: Uri?) {
        if (uri == null) return
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }.onFailure {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(variant.prefKey, uri.toString())
            .apply()
    }

    fun createOpenStatusesTreeIntent(variant: WhatsAppVariant): Intent {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val encodedDoc = Uri.encode("primary:${variant.scopedRelativePath}")
            val hintUri = Uri.parse("content://com.android.externalstorage.documents/document/$encodedDoc")
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, hintUri)
        }
        return intent
    }

    suspend fun loadStatuses(context: Context, variant: WhatsAppVariant): StatusLoadResult =
        withContext(Dispatchers.IO) {
            val savedTree = getSavedTreeUri(context, variant)
            if (savedTree != null) {
                val safItems = querySafStatuses(context, savedTree, variant)
                return@withContext StatusLoadResult(
                    hasAccess = true,
                    items = safItems,
                    activeHintPath = variant.scopedRelativePath,
                )
            }

            // Fallback: if All Files Access / storage read permission grants direct access to .Statuses
            val directDir = findDirectStatusDir(context, variant)
            if (directDir != null) {
                val directItems = directDir.listFiles()
                    ?.mapNotNull { f -> toStatusItem(f, variant) }
                    ?.sortedByDescending { it.lastModifiedMs }
                    .orEmpty()
                return@withContext StatusLoadResult(
                    hasAccess = true,
                    items = directItems,
                    activeHintPath = variant.scopedRelativePath,
                )
            }

            StatusLoadResult(
                hasAccess = false,
                items = emptyList(),
                activeHintPath = variant.scopedRelativePath,
            )
        }

    private fun querySafStatuses(
        context: Context,
        treeUri: Uri,
        variant: WhatsAppVariant,
    ): List<StatusMediaItem> {
        val out = mutableListOf<StatusMediaItem>()
        val childrenUri = runCatching {
            val treeId = DocumentsContract.getTreeDocumentId(treeUri)
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId)
        }.getOrNull() ?: return emptyList()

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)

                while (cursor.moveToNext()) {
                    val docId = if (idCol >= 0) cursor.getString(idCol) else continue
                    val name = if (nameCol >= 0) cursor.getString(nameCol) else continue
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (name.equals(".nomedia", ignoreCase = true) || name.startsWith(".")) continue
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val isVideo = when {
                        ext in VIDEO_EXTS -> true
                        ext in IMAGE_EXTS -> false
                        else -> continue
                    }
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    val mod = if (modCol >= 0) cursor.getLong(modCol) else 0L
                    out.add(
                        StatusMediaItem(
                            id = "${variant.name}:$docId",
                            uri = docUri,
                            name = name,
                            isVideo = isVideo,
                            sizeBytes = size,
                            lastModifiedMs = mod,
                            variant = variant,
                        ),
                    )
                }
            }
        }
        return out.sortedByDescending { it.lastModifiedMs }
    }

    private fun findDirectStatusDir(context: Context, variant: WhatsAppVariant): File? {
        if (!VdmStorage.hasStorageAccess(context)) return null
        val root = Environment.getExternalStorageDirectory() ?: return null
        return listOf(variant.scopedRelativePath, variant.legacyRelativePath)
            .map { File(root, it) }
            .firstOrNull { it.exists() && it.isDirectory && it.canRead() }
    }

    private fun toStatusItem(file: File, variant: WhatsAppVariant): StatusMediaItem? {
        if (!file.isFile || file.name.startsWith(".") || file.name.equals(".nomedia", ignoreCase = true)) {
            return null
        }
        val ext = file.extension.lowercase()
        val isVideo = when {
            ext in VIDEO_EXTS -> true
            ext in IMAGE_EXTS -> false
            else -> return null
        }
        return StatusMediaItem(
            id = "${variant.name}:${file.absolutePath}",
            uri = Uri.fromFile(file),
            name = file.name,
            isVideo = isVideo,
            sizeBytes = file.length(),
            lastModifiedMs = file.lastModified(),
            variant = variant,
        )
    }

    suspend fun loadThumbnail(context: Context, item: StatusMediaItem): Bitmap? = withContext(Dispatchers.IO) {
        thumbCache.get(item.id)?.let { return@withContext it }
        val bmp = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && item.uri.scheme == "content") {
                runCatching {
                    context.contentResolver.loadThumbnail(item.uri, Size(320, 320), null)
                }.getOrNull()
            } else {
                null
            } ?: if (item.isVideo) {
                val retriever = MediaMetadataRetriever()
                try {
                    if (item.uri.scheme == "file") {
                        retriever.setDataSource(item.uri.path)
                    } else {
                        retriever.setDataSource(context, item.uri)
                    }
                    retriever.getFrameAtTime(0L)
                } finally {
                    runCatching { retriever.release() }
                }
            } else {
                decodeSampledBitmap(context, item.uri, 320)
            }
        }.getOrNull()

        if (bmp != null) {
            thumbCache.put(item.id, bmp)
        }
        bmp
    }

    private fun decodeSampledBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStatusStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while ((w / sample) > maxDim * 2 || (h / sample) > maxDim * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return openStatusStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
    }

    suspend fun saveStatus(context: Context, item: StatusMediaItem): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val mime = guessMime(item.name, item.isVideo)
            if (VdmStorage.canDirectWritePublicDownloads(context) && VdmStorage.ensureVdmFoldersExist(context)) {
                val destDir = VdmStorage.publicCategoryDir(DownloadCategory.WHATSAPP_STATUS).apply { mkdirs() }
                val existingSame = File(destDir, item.name)
                val targetFile = if (existingSame.exists() && existingSame.length() == item.sizeBytes && item.sizeBytes > 0L) {
                    existingSame
                } else {
                    val out = MediaMuxerHelper.resolveUniqueFile(destDir, item.name)
                    openStatusStream(context, item.uri)?.use { input ->
                        FileOutputStream(out).use { fos -> input.copyTo(fos, 64 * 1024) }
                    } ?: throw IllegalStateException("Cannot read status source")
                    MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), arrayOf(mime), null)
                    out
                }
                return@runCatching "${VdmStorage.ROOT_FOLDER_NAME}/${DownloadCategory.WHATSAPP_STATUS.folderName}/${targetFile.name}"
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, item.name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/${VdmStorage.ROOT_FOLDER_NAME}/${DownloadCategory.WHATSAPP_STATUS.folderName}",
                    )
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val destUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore failed to allocate file")
                resolver.openOutputStream(destUri)?.use { out ->
                    openStatusStream(context, item.uri)?.use { input ->
                        input.copyTo(out, 64 * 1024)
                    } ?: throw IllegalStateException("Cannot read status source")
                } ?: throw IllegalStateException("Cannot write MediaStore stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(destUri, values, null, null)
                return@runCatching "${VdmStorage.ROOT_FOLDER_NAME}/${DownloadCategory.WHATSAPP_STATUS.folderName}/${item.name}"
            }

            val destDir = VdmStorage.publicCategoryDir(DownloadCategory.WHATSAPP_STATUS).apply { mkdirs() }
            val out = MediaMuxerHelper.resolveUniqueFile(destDir, item.name)
            openStatusStream(context, item.uri)?.use { input ->
                FileOutputStream(out).use { fos -> input.copyTo(fos, 64 * 1024) }
            } ?: throw IllegalStateException("Cannot read status source")
            MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), arrayOf(mime), null)
            "${VdmStorage.ROOT_FOLDER_NAME}/${DownloadCategory.WHATSAPP_STATUS.folderName}/${out.name}"
        }
    }

    suspend fun saveMultiple(context: Context, items: List<StatusMediaItem>): Int {
        var count = 0
        for (item in items) {
            if (saveStatus(context, item).isSuccess) count++
        }
        return count
    }

    fun createShareIntent(context: Context, item: StatusMediaItem): Intent {
        val shareUri = if (item.uri.scheme == "file") {
            val file = File(item.uri.path ?: "")
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        } else {
            item.uri
        }
        val mime = guessMime(item.name, item.isVideo)
        return Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun openStatusStream(context: Context, uri: Uri) =
        if (uri.scheme == "file") {
            uri.path?.let { FileInputStream(File(it)) }
        } else {
            context.contentResolver.openInputStream(uri)
        }

    private fun guessMime(name: String, isVideo: Boolean): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            else -> if (isVideo) "video/*" else "image/*"
        }
    }
}
