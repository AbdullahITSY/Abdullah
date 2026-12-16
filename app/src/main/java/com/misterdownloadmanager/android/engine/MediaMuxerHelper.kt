package com.misterdownloadmanager.android.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadCategory
import com.misterdownloadmanager.android.data.VdmStorage
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer

object MediaMuxerHelper {
    /**
     * Remuxes downloaded HLS segments inside [workDir] into [outputFile] using the bundled FFmpeg
     * executable (`libffmpeg.so` from `youtubedl-android:ffmpeg`), with an Android `MediaMuxer`
     * fallback for MP4 containers when FFmpeg isn't available.
     */
    fun muxHlsSegments(
        context: Context,
        segmentFiles: List<File>,
        initSegmentFile: File?,
        outputFile: File,
        container: ContainerFormat,
    ): Result<File> = runCatching {
        check(segmentFiles.isNotEmpty()) { "No HLS segments available to mux" }
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val workDir = segmentFiles.first().parentFile ?: outputFile.parentFile!!
        val combinedTs = File(workDir, "combined_stream.bin")

        // Concatenate init segment (if fMP4) + ordered media segments cleanly.
        FileOutputStream(combinedTs).use { out ->
            if (initSegmentFile != null && initSegmentFile.exists()) {
                FileInputStream(initSegmentFile).use { it.copyTo(out) }
            }
            segmentFiles.forEach { seg ->
                if (seg.exists() && seg.length() > 0) {
                    FileInputStream(seg).use { it.copyTo(out) }
                }
            }
        }

        val remuxed = remuxCombinedFile(context, combinedTs, outputFile, container).getOrThrow()
        combinedTs.delete()
        remuxed
    }

    /**
     * Remuxes an already concatenated progressive stream file (e.g. `<Title>.ts`) into [outputFile]
     * using FFmpeg (`-c copy -bsf:a aac_adtstoasc`) with an Android `MediaMuxer` fallback for MP4.
     * Leaves [combinedStreamFile] intact so the caller removes it only after verification.
     */
    fun remuxCombinedFile(
        context: Context,
        combinedStreamFile: File,
        outputFile: File,
        container: ContainerFormat,
    ): Result<File> = runCatching {
        check(combinedStreamFile.exists() && combinedStreamFile.length() > 0L) {
            "Combined stream file missing or empty"
        }
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        // 1. Try FFmpeg from nativeLibraryDir or youtubedl-android packages for MP4/MKV muxing.
        val ffmpegExe = findFfmpegExecutable(context)
        if (ffmpegExe != null) {
            val args = mutableListOf(
                ffmpegExe.absolutePath,
                "-y",
                "-i", combinedStreamFile.absolutePath,
                "-c", "copy",
            )
            if (container == ContainerFormat.MP4) {
                args += listOf("-bsf:a", "aac_adtstoasc", "-movflags", "+faststart")
            }
            args += outputFile.absolutePath

            val process = ProcessBuilder(args)
                .redirectErrorStream(true)
                .start()
            val ffmpegLog = runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("")
            val exitCode = process.waitFor()
            if (exitCode == 0 && outputFile.exists() && outputFile.length() > 0L) {
                VdmLogger.info(context, "FFMPEG", "Muxed ${outputFile.name} (${outputFile.length()} bytes)")
                return@runCatching outputFile
            }
            VdmLogger.warn(context, "FFMPEG", "FFmpeg primary mux exited ($exitCode): ${ffmpegLog.takeLast(500)}")

            // Retry without aac_adtstoasc if stream wasn't ADTS AAC
            if (container == ContainerFormat.MP4) {
                outputFile.delete()
                val fallbackArgs = listOf(
                    ffmpegExe.absolutePath,
                    "-y",
                    "-i", combinedStreamFile.absolutePath,
                    "-c", "copy",
                    "-movflags", "+faststart",
                    outputFile.absolutePath,
                )
                val retryProc = ProcessBuilder(fallbackArgs).redirectErrorStream(true).start()
                val retryLog = runCatching { retryProc.inputStream.bufferedReader().readText() }.getOrDefault("")
                val retryCode = retryProc.waitFor()
                if (retryCode == 0 && outputFile.exists() && outputFile.length() > 0L) {
                    VdmLogger.info(context, "FFMPEG", "Muxed ${outputFile.name} via fallback")
                    return@runCatching outputFile
                }
                VdmLogger.warn(context, "FFMPEG", "FFmpeg fallback mux exited ($retryCode): ${retryLog.takeLast(500)}")
            }
        }

        // 2. Built-in Android MediaExtractor + MediaMuxer remux (for MP4).
        if (container == ContainerFormat.MP4) {
            val muxOk = runCatching { remuxWithAndroidMediaMuxer(combinedStreamFile, outputFile) }
                .onFailure { VdmLogger.warn(context, "MUXER", "Android MediaMuxer fallback failed", it) }
                .getOrDefault(false)
            if (muxOk && outputFile.exists() && outputFile.length() > 0L) {
                return@runCatching outputFile
            }
        }

        // 3. Final safeguard: preserve combined stream cleanly if muxer tools were unavailable.
        combinedStreamFile.copyTo(outputFile, overwrite = true)
        outputFile
    }

    private fun remuxWithAndroidMediaMuxer(inputFile: File, outputFile: File): Boolean {
        val extractor = MediaExtractor()
        extractor.setDataSource(inputFile.absolutePath)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val trackMap = mutableMapOf<Int, Int>()
        var maxSampleSize = 256 * 1024

        try {
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    trackMap[i] = muxer.addTrack(format)
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        val size = format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                        if (size > maxSampleSize) maxSampleSize = size
                    }
                }
            }
            if (trackMap.isEmpty()) return false

            muxer.start()
            val buffer = ByteBuffer.allocate(maxSampleSize)
            val info = android.media.MediaCodec.BufferInfo()

            while (true) {
                info.offset = 0
                info.size = extractor.readSampleData(buffer, 0)
                if (info.size < 0) break
                val trackIndex = extractor.sampleTrackIndex
                val muxTrack = trackMap[trackIndex]
                if (muxTrack != null) {
                    info.presentationTimeUs = extractor.sampleTime
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxTrack, buffer, info)
                }
                extractor.advance()
            }
            muxer.stop()
            return true
        } finally {
            runCatching { extractor.release() }
            runCatching { muxer.release() }
        }
    }

    private fun findFfmpegExecutable(context: Context): File? {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val candidates = listOf(
            File(nativeDir, "libffmpeg.so"),
            File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
            File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
        )
        return candidates.firstOrNull { it.exists() && it.canExecute() }
    }

    /**
     * Exports a finished download file to:
     * 1. User-selected SAF folder URI (if set)
     * 2. Public `Downloads/VDM/<category>/` directly (zero-copy rename if already `.part` in target folder)
     * 3. Public `Downloads/VDM/<category>/` via `MediaStore.Downloads` (`RELATIVE_PATH`) on Android 10+
     */
    fun exportToDestination(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String,
        saveFolderUri: String?,
        category: DownloadCategory = VdmStorage.categorize(fileName, mimeType),
    ): Result<String> = runCatching {
        check(sourceFile.exists() && sourceFile.length() > 0L) { "Source file missing or empty" }

        // 1. Custom SAF directory chosen by the user
        if (!saveFolderUri.isNullOrBlank()) {
            val treeUri = Uri.parse(saveFolderUri)
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            val targetUri = DocumentsContract.createDocument(context.contentResolver, parentDocUri, mimeType, fileName)
                ?: throw IllegalStateException("Could not create file in selected folder")
            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("Unable to open output stream for selected folder")
            return@runCatching targetUri.toString()
        }

        // 2. Direct Downloads/VDM/<Category> when All Files Access (Android 11+) or legacy storage is granted
        if (VdmStorage.canDirectWritePublicDownloads(context) && VdmStorage.ensureVdmFoldersExist(context)) {
            val destDir = VdmStorage.publicCategoryDir(category).apply { mkdirs() }
            val destFile = resolveUniqueFile(destDir, fileName)
            if (sourceFile.parentFile?.absolutePath == destDir.absolutePath && sourceFile.name.endsWith(".part")) {
                if (!sourceFile.renameTo(destFile)) {
                    FileInputStream(sourceFile).use { input ->
                        FileOutputStream(destFile).use { out -> input.copyTo(out) }
                    }
                    sourceFile.delete()
                }
            } else {
                FileInputStream(sourceFile).use { input ->
                    FileOutputStream(destFile).use { out -> input.copyTo(out) }
                }
            }
            MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mimeType), null)
            return@runCatching destFile.absolutePath
        }

        // 3. Android 10+ Scoped MediaStore Downloads/VDM/<Category>
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/${VdmStorage.ROOT_FOLDER_NAME}/${category.folderName}"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val itemUri = resolver.insert(collection, values)
                ?: throw IllegalStateException("MediaStore failed to allocate $relativePath/$fileName")
            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                } ?: throw IllegalStateException("Failed to open MediaStore output stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                return@runCatching itemUri.toString()
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        }

        // 4. Legacy fallback into app-scoped external Downloads/VDM/<Category>
        val fallbackDir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            "${VdmStorage.ROOT_FOLDER_NAME}/${category.folderName}",
        ).apply { mkdirs() }
        val fallbackFile = resolveUniqueFile(fallbackDir, fileName)
        FileInputStream(sourceFile).use { input ->
            FileOutputStream(fallbackFile).use { out -> input.copyTo(out) }
        }
        fallbackFile.absolutePath
    }

    fun resolveUniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val base = fileName.substringBeforeLast('.')
        val ext = fileName.substringAfterLast('.', "")
        var counter = 1
        while (candidate.exists()) {
            val nextName = if (ext.isNotEmpty()) "${base}_($counter).$ext" else "${base}_($counter)"
            candidate = File(dir, nextName)
            counter++
        }
        return candidate
    }
}
