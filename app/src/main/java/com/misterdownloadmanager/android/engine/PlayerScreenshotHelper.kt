package com.misterdownloadmanager.android.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

data class CapturedScreenshot(
    val displayName: String,
    val previewBitmap: Bitmap,
)

object PlayerScreenshotHelper {

    @OptIn(UnstableApi::class)
    suspend fun captureFrame(
        context: Context,
        playerView: PlayerView?,
        fallbackMediaPath: String?,
        positionMs: Long,
        titleHint: String,
    ): Result<CapturedScreenshot> {
        val rawBitmap = captureSurfaceBitmap(playerView)
            ?: captureRetrieverBitmap(context, fallbackMediaPath, positionMs)
            ?: return Result.failure(IllegalStateException("Unable to capture video frame"))

        val fileName = buildFileName(titleHint)
        val saved = withContext(Dispatchers.IO) {
            saveBitmapToPicturesVdm(context, rawBitmap, fileName)
        }
        return saved.map { name ->
            val thumbWidth = 160
            val thumbHeight = ((rawBitmap.height.toFloat() / rawBitmap.width.coerceAtLeast(1)) * thumbWidth)
                .toInt()
                .coerceIn(72, 160)
            val preview = Bitmap.createScaledBitmap(rawBitmap, thumbWidth, thumbHeight, true)
            if (preview !== rawBitmap) {
                rawBitmap.recycle()
            }
            CapturedScreenshot(displayName = name, previewBitmap = preview)
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun captureSurfaceBitmap(playerView: PlayerView?): Bitmap? {
        val surface = playerView?.videoSurfaceView ?: return null
        if (surface is TextureView) {
            return runCatching { surface.bitmap }.getOrNull()
        }
        if (surface is SurfaceView && surface.width > 0 && surface.height > 0 && surface.holder.surface.isValid) {
            return suspendCancellableCoroutine { cont ->
                val bmp = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
                try {
                    PixelCopy.request(
                        surface,
                        bmp,
                        { copyResult ->
                            if (cont.isActive) {
                                if (copyResult == PixelCopy.SUCCESS) {
                                    cont.resume(bmp)
                                } else {
                                    bmp.recycle()
                                    cont.resume(null)
                                }
                            } else {
                                bmp.recycle()
                            }
                        },
                        Handler(Looper.getMainLooper()),
                    )
                } catch (_: Throwable) {
                    bmp.recycle()
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        return null
    }

    private suspend fun captureRetrieverBitmap(
        context: Context,
        mediaPath: String?,
        positionMs: Long,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (mediaPath.isNullOrBlank()) return@withContext null
        val retriever = MediaMetadataRetriever()
        try {
            if (mediaPath.startsWith("content://")) {
                retriever.setDataSource(context, android.net.Uri.parse(mediaPath))
            } else {
                retriever.setDataSource(mediaPath)
            }
            retriever.getFrameAtTime(
                positionMs.coerceAtLeast(0L) * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun saveBitmapToPicturesVdm(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
    ): Result<String> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/VDM")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert returned null")
            resolver.openOutputStream(uri)?.use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                    error("JPEG compression failed")
                }
            } ?: error("Unable to open image output stream")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            fileName
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "VDM",
            ).apply { mkdirs() }
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                    error("JPEG compression failed")
                }
            }
            MediaScannerConnection.scanFile(
                context,
                arrayOf(outFile.absolutePath),
                arrayOf("image/jpeg"),
                null,
            )
            fileName
        }
    }

    private fun buildFileName(titleHint: String): String {
        val clean = titleHint
            .substringBeforeLast('.')
            .replace(Regex("""[^a-zA-Z0-9\u0600-\u06FF._-]+"""), "_")
            .trim('_')
            .take(36)
            .ifBlank { "VDM" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "${clean}_$stamp.jpg"
    }
}
